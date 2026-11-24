package com.yjx.launcher.util;

import com.google.gson.Gson;
import com.google.gson.JsonArray;
import com.yjx.launcher.model.Rule;

import java.util.Arrays;
import java.util.List;

public final class Json {

    private static final Gson GSON = new Gson();

    private Json() {
    }

    /** 把 arguments 里的 rules 数组还原成 Rule 对象列表。 */
    public static List<Rule> simpleRules(JsonArray arr) {
        if (arr == null) {
            return null;
        }
        Rule[] rules = GSON.fromJson(arr, Rule[].class);
        return rules == null ? null : Arrays.asList(rules);
    }
}
