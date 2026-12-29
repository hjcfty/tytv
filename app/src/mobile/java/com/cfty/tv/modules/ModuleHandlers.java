/* 从签名清单预解析路由。查找处理器无需创建模块实例或访问文件。 */
package com.cfty.tv.modules;

import org.json.JSONArray;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;

final class ModuleHandlers {
    static List<ContentRule> parse(ModuleManifest owner) throws Exception {
        if (owner.sdk < 11 || !owner.json.has("handlers")) return List.of();
        JSONArray declarations = owner.json.getJSONArray("handlers");
        if (owner.entry.isEmpty() || declarations.length() > 64) throw new IllegalArgumentException("处理器声明无效");
        List<ContentRule> out = new ArrayList<>();
        Set<String> ids = new HashSet<>();
        for (int i = 0; i < declarations.length(); i++) {
            JSONObject item = declarations.getJSONObject(i);
            String id = item.getString("id").trim();
            String route = item.optString("route", id).trim();
            if (!id.matches("[a-zA-Z0-9._-]{1,96}") || !ids.add(id.toLowerCase(Locale.ROOT))
                    || route.isEmpty() || route.length() > 160) throw new IllegalArgumentException("处理器 ID 重复或路由无效");
            Set<String> types = values(item, "types");
            Set<String> tags = values(item, "tags");
            for (String tag : tags) if (ContentRule.BUILTIN.contains(ContentRule.key(tag))) types.add(ContentRule.key(tag));
            String engine = item.optString("engine", "custom");
            if (!engine.equals("custom") && !engine.equals("music")) throw new IllegalArgumentException("未知处理器模式");
            var rule = new ContentRule(owner.id, id, route, types, tags, values(item, "extensions"),
                    values(item, "mimeTypes"), engine.equals("music"));
            if (!ContentRule.conflict(out, List.of(rule)).isEmpty())
                throw new IllegalArgumentException("同一模块重复声明内置类型");
            out.add(rule);
        }
        return List.copyOf(out);
    }

    private static Set<String> values(JSONObject item, String field) throws Exception {
        Set<String> out = new HashSet<>();
        if (!item.has(field)) return out;
        JSONArray array = item.getJSONArray(field);
        if (array.length() > 128) throw new IllegalArgumentException("处理器匹配项过多");
        for (int i = 0; i < array.length(); i++) {
            String value = array.getString(i).trim().toLowerCase(Locale.ROOT);
            if (field.equals("types")) value = ContentRule.key(value);
            if (field.equals("tags") && value.startsWith("[") && value.endsWith("]"))
                value = value.substring(1, value.length() - 1);
            if (field.equals("extensions") && value.startsWith(".")) value = value.substring(1);
            if (value.isEmpty() || value.length() > 160 || value.contains(":"))
                throw new IllegalArgumentException("处理器匹配项无效");
            out.add(value);
        }
        return out;
    }
}
