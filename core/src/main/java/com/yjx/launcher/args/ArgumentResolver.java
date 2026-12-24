package com.yjx.launcher.args;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.yjx.launcher.env.FeatureSet;
import com.yjx.launcher.env.SystemEnvironment;
import com.yjx.launcher.model.Rule;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/**
 * 解析 arguments.game / arguments.jvm 这种 "字符串 + {rules,value}" 混合数组，
 * 并完成 ${placeholder} 变量替换。
 */
public final class ArgumentResolver {

    private ArgumentResolver() {
    }

    public static List<String> resolve(List<JsonElement> elements,
                                       SystemEnvironment env,
                                       FeatureSet features,
                                       Map<String, String> vars) {
        List<String> out = new ArrayList<>();
        if (elements == null) {
            return out;
        }
        for (JsonElement el : elements) {
            if (el == null || el.isJsonNull()) {
                continue;
            }
            if (el.isJsonPrimitive()) {
                addValue(out, el.getAsString(), vars);
                continue;
            }
            if (!el.isJsonObject()) {
                continue;
            }
            JsonObject obj = el.getAsJsonObject();
            List<Rule> rules = parseRules(obj);
            if (!com.yjx.launcher.env.RuleEngine.isAllowed(rules, env, features)) {
                continue;
            }
            if (!obj.has("value")) {
                continue;
            }
            JsonElement value = obj.get("value");
            if (value == null || value.isJsonNull()) {
                continue;
            }
            if (value.isJsonArray()) {
                JsonArray arr = value.getAsJsonArray();
                for (JsonElement v : arr) {
                    if (v != null && v.isJsonPrimitive()) {
                        addValue(out, v.getAsString(), vars);
                    }
                }
            } else if (value.isJsonPrimitive()) {
                addValue(out, value.getAsString(), vars);
            }
        }
        return out;
    }

    private static void addValue(List<String> out, String raw, Map<String, String> vars) {
        String v = substitute(raw, vars);
        if (v != null && !v.isEmpty()) {
            out.add(v);
        }
    }

    /** 替换 ${key}；未知 key 直接移除占位符避免把垃圾传给游戏。 */
    public static String substitute(String input, Map<String, String> vars) {
        if (input == null || !input.contains("${")) {
            return input;
        }
        StringBuilder sb = new StringBuilder(input.length());
        int i = 0;
        while (true) {
            int start = input.indexOf("${", i);
            if (start < 0) {
                sb.append(input, i, input.length());
                break;
            }
            int end = input.indexOf('}', start + 2);
            if (end < 0) {
                sb.append(input, i, input.length());
                break;
            }
            sb.append(input, i, start);
            String key = input.substring(start + 2, end);
            String val = vars.get(key);
            if (val != null) {
                sb.append(val);
            }
            i = end + 1;
        }
        return sb.toString();
    }

    /** 从 {rules:[...]} 里还原 Rule 列表（Gson 泛型反序列化）。 */
    private static List<Rule> parseRules(JsonObject obj) {
        if (!obj.has("rules") || !obj.get("rules").isJsonArray()) {
            return null;
        }
        return com.yjx.launcher.util.Json.simpleRules(obj.getAsJsonArray("rules"));
    }
}
