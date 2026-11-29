package com.yjx.launcher.loader;

import com.google.gson.JsonElement;
import com.yjx.launcher.model.VersionJson;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 合并带 inheritsFrom 的版本 JSON（加载器版本 → 原版父版本）。
 *
 * 合并规则与主流启动器一致：
 * - mainClass / id / type 取子版本
 * - assetIndex / assets / downloads / logging 取父版本（子版本一般不覆盖）
 * - libraries 子在前父在后，按 name 去重（子覆盖父）
 * - arguments.game 父在前子在后（父提供基础参数，子追加运行加载器所需参数）
 * - arguments.jvm 子在前父在后（子先注入 -D 之类，父补齐 -cp 等基础项）
 */
public final class VersionMerger {

    private VersionMerger() {
    }

    public static VersionJson merge(VersionJson child, VersionJson parent) {
        VersionJson out = new VersionJson();

        out.id = child.id;
        out.type = child.type != null ? child.type : parent.type;
        out.mainClass = child.mainClass != null ? child.mainClass : parent.mainClass;
        out.inheritsFrom = null;

        out.assets = parent.assets;
        out.assetIndex = parent.assetIndex;
        out.downloads = parent.downloads;
        out.logging = parent.logging != null ? parent.logging : child.logging;
        out.clientVersion = parent.clientVersion;
        out.releaseTime = parent.releaseTime;
        out.time = parent.time != null ? parent.time : child.time;
        out.minimumLauncherVersion = Math.max(child.minimumLauncherVersion, parent.minimumLauncherVersion);

        // Java 版本：取两边的较大值，避免加载器要求更高 Java 时被父版本压低
        out.javaVersion = pickHigherJava(child.javaVersion, parent.javaVersion);

        out.libraries = mergeLibraries(child.libraries, parent.libraries);

        VersionJson.Arguments merged = new VersionJson.Arguments();
        merged.game = concat(argOf(parent, true), argOf(child, true));
        merged.jvm = concat(argOf(child, false), argOf(parent, false));
        merged.defaultUserJvm = pickDefaultUserJvm(child, parent);
        out.arguments = merged;

        // 老版本（1.12.2 及更早）没有 arguments，启动参数在 minecraftArguments 字符串里：
        // 子版本没覆盖时继承父版本的。
        out.minecraftArguments = child.minecraftArguments != null && !child.minecraftArguments.isBlank()
                ? child.minecraftArguments : parent.minecraftArguments;

        return out;
    }

    private static VersionJson.JavaVersionInfo pickHigherJava(VersionJson.JavaVersionInfo a,
                                                              VersionJson.JavaVersionInfo b) {
        if (a == null) {
            return b;
        }
        if (b == null) {
            return a;
        }
        return a.majorVersion >= b.majorVersion ? a : b;
    }

    private static List<JsonElement> argOf(VersionJson v, boolean game) {
        if (v == null || v.arguments == null) {
            return null;
        }
        return game ? v.arguments.game : v.arguments.jvm;
    }

    private static List<JsonElement> pickDefaultUserJvm(VersionJson child, VersionJson parent) {
        if (child.arguments != null && child.arguments.defaultUserJvm != null) {
            return child.arguments.defaultUserJvm;
        }
        if (parent.arguments != null) {
            return parent.arguments.defaultUserJvm;
        }
        return null;
    }

    private static List<JsonElement> concat(List<JsonElement> a, List<JsonElement> b) {
        List<JsonElement> out = new ArrayList<>();
        if (a != null) {
            out.addAll(a);
        }
        if (b != null) {
            out.addAll(b);
        }
        return out;
    }

    private static List<com.yjx.launcher.model.Library> mergeLibraries(
            List<com.yjx.launcher.model.Library> child,
            List<com.yjx.launcher.model.Library> parent) {
        Map<String, com.yjx.launcher.model.Library> byName = new LinkedHashMap<>();
        if (child != null) {
            for (var lib : child) {
                byName.put(keyOf(lib), lib);
            }
        }
        if (parent != null) {
            for (var lib : parent) {
                // 子版本已有的同名库优先（加载器通常覆盖 lwjgl / asm 等版本）
                byName.putIfAbsent(keyOf(lib), lib);
            }
        }
        return new ArrayList<>(byName.values());
    }

    /**
     * 去重 key：group:artifact:classifier。
     * 必须带上 classifier —— 否则 org.lwjgl:lwjgl:3.3.1 和
     * org.lwjgl:lwjgl:3.3.1:natives-windows 会被误判为同一个库，
     * 导致合并后 natives 全被吃掉，启动时报 LWJGL 加载本地库失败。
     */
    private static String keyOf(com.yjx.launcher.model.Library lib) {
        String name = lib.name == null ? "" : lib.name;
        // name 形如 group:artifact:version[:classifier]
        String[] parts = name.split(":");
        if (parts.length >= 4) {
            return parts[0] + ":" + parts[1] + ":" + parts[3];
        }
        if (parts.length >= 2) {
            return parts[0] + ":" + parts[1] + ":";
        }
        return name;
    }
}
