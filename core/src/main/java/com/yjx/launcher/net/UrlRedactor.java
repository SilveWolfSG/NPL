package com.yjx.launcher.net;

import java.io.IOException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Set;

/**
 * URL 脱敏工具：日志和异常消息里只保留 scheme / host / port / path，
 * 去掉 userinfo、query 和 fragment，避免签名、token 之类的查询参数写进日志或错误提示。
 *
 * <p>这里只负责生成可展示的文本，真正的请求仍然使用原始 URL，缓存与请求行为都不受影响。</p>
 */
public final class UrlRedactor {

    private UrlRedactor() {
    }

    /**
     * 返回可安全展示的 URL：保留 {@code scheme://host:port/path}，丢弃 userinfo、{@code ?query} 与 {@code #fragment}。
     *
     * <p>对畸形地址（含空格、中文等 {@code URI.create} 解析不了的）也按字符位置手工截断，
     * 不依赖 URI 解析，所以不会把敏感部分原样回显。null / 空白返回空串。</p>
     */
    public static String redact(String rawUrl) {
        if (rawUrl == null) {
            return "";
        }
        String s = rawUrl.strip();
        if (s.isEmpty()) {
            return "";
        }
        // '?' 之后是查询串、'#' 之后是片段，两者都直接截掉
        int cut = s.length();
        int query = s.indexOf('?');
        if (query >= 0) {
            cut = query;
        }
        int fragment = s.indexOf('#');
        if (fragment >= 0 && fragment < cut) {
            cut = fragment;
        }
        s = s.substring(0, cut);
        // authority 里最后一个 '@' 之前是 userinfo（可能含用户名/密码），直接剥掉
        int authorityStart = authorityStart(s);
        int pathStart = s.indexOf('/', authorityStart);
        int authorityEnd = pathStart < 0 ? s.length() : pathStart;
        int at = s.lastIndexOf('@', authorityEnd - 1);
        if (at >= authorityStart) {
            s = s.substring(0, authorityStart) + s.substring(at + 1);
        }
        return s;
    }

    /**
     * 统一找出 authority（userinfo@host:port）的起始下标：支持标准 {@code scheme://host}、
     * 协议相对 {@code //host}，以及少写一个斜杠的畸形写法 {@code scheme:/host}。
     * 认不出 scheme 时从字符串开头算起，让 {@code user:pass@host/path} 这类写法也能剥掉 userinfo。
     */
    private static int authorityStart(String s) {
        if (s.startsWith("//")) {
            return 2;
        }
        int colon = schemeColon(s);
        if (colon >= 0) {
            if (s.startsWith("//", colon + 1)) {
                return colon + 3;
            }
            if (s.startsWith("/", colon + 1)) {
                return colon + 2;
            }
        }
        return 0;
    }

    /** 返回合法 scheme 后冒号的下标（scheme 由字母开头，后跟字母/数字/+/-/.）；没有则返回 -1。 */
    private static int schemeColon(String s) {
        if (s.isEmpty() || !isAsciiAlpha(s.charAt(0))) {
            return -1;
        }
        for (int i = 1; i < s.length(); i++) {
            char c = s.charAt(i);
            if (c == ':') {
                return i;
            }
            if (!isAsciiAlpha(c) && !(c >= '0' && c <= '9') && c != '+' && c != '-' && c != '.') {
                return -1;
            }
        }
        return -1;
    }

    private static boolean isAsciiAlpha(char c) {
        return (c >= 'a' && c <= 'z') || (c >= 'A' && c <= 'Z');
    }

    /**
     * 从原始 URL 里挑出不能出现在异常文本中的片段：完整地址、查询串及其参数值、fragment、
     * userinfo（以及其中的用户名 / 密码部分）。
     */
    private static List<String> sensitiveParts(String rawUrl) {
        if (rawUrl == null || rawUrl.isBlank()) {
            return List.of();
        }
        List<String> parts = new ArrayList<>();
        parts.add(rawUrl);
        int query = rawUrl.indexOf('?');
        int fragment = rawUrl.indexOf('#');
        if (query >= 0) {
            String q = rawUrl.substring(query + 1, fragment > query ? fragment : rawUrl.length());
            addPart(parts, q);
            for (String pair : q.split("&")) {
                int eq = pair.indexOf('=');
                addPart(parts, eq >= 0 ? pair.substring(eq + 1) : pair);
            }
        }
        if (fragment >= 0) {
            addPart(parts, rawUrl.substring(fragment + 1));
        }
        int authorityStart = authorityStart(rawUrl);
        int end = rawUrl.length();
        int slash = rawUrl.indexOf('/', authorityStart);
        if (slash >= 0) {
            end = Math.min(end, slash);
        }
        if (query >= 0) {
            end = Math.min(end, query);
        }
        if (fragment >= 0) {
            end = Math.min(end, fragment);
        }
        int at = rawUrl.lastIndexOf('@', end - 1);
        if (at >= authorityStart) {
            String userInfo = rawUrl.substring(authorityStart, at);
            addPart(parts, userInfo);
            int colon = userInfo.indexOf(':');
            if (colon >= 0) {
                addPart(parts, userInfo.substring(0, colon));
                addPart(parts, userInfo.substring(colon + 1));
            }
        }
        return parts;
    }

    private static void addPart(List<String> parts, String value) {
        if (value != null && !value.isEmpty()) {
            parts.add(value);
        }
    }

    /** 异常自身或其 cause / suppressed 链里是否出现了原始地址的敏感片段。 */
    static boolean leaks(String rawUrl, Throwable t) {
        if (t == null) {
            return false;
        }
        List<String> parts = sensitiveParts(rawUrl);
        if (parts.isEmpty()) {
            return false;
        }
        Set<Throwable> seen = Collections.newSetFromMap(new IdentityHashMap<>());
        return leaks(t, parts, seen);
    }

    private static boolean leaks(Throwable t, List<String> parts, Set<Throwable> seen) {
        if (t == null || !seen.add(t)) {
            return false;
        }
        String message = t.getMessage();
        if (message != null) {
            for (String part : parts) {
                if (message.contains(part)) {
                    return true;
                }
            }
        }
        if (leaks(t.getCause(), parts, seen)) {
            return true;
        }
        for (Throwable suppressed : t.getSuppressed()) {
            if (leaks(suppressed, parts, seen)) {
                return true;
            }
        }
        return false;
    }

    /**
     * 仅当 cause 及其整条 cause 链都不会泄漏原始地址的敏感部分时才保留，否则丢弃。
     * 用于包装异常时避免「消息已脱敏、cause 却把原始 URL 打了出来」。
     */
    public static Throwable safeCause(String rawUrl, Throwable cause) {
        if (cause == null || leaks(rawUrl, cause)) {
            return null;
        }
        return cause;
    }

    /**
     * 网络 IOException 的脱敏包装：本身和 cause 链都干净就原样返回；
     * 只要消息里带原始 URL / 查询串等敏感片段，就换成只含脱敏地址和异常类型名的新异常，不挂原 cause。
     */
    public static IOException sanitize(IOException e, String rawUrl) {
        if (e == null || !leaks(rawUrl, e)) {
            return e;
        }
        return new IOException("请求失败: " + redact(rawUrl) + " (" + e.getClass().getSimpleName() + ")");
    }
}
