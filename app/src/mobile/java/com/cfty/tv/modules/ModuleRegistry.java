package com.cfty.tv.modules;

import android.content.Context;
import org.json.JSONArray;
import org.json.JSONObject;

import java.io.*;
import java.nio.charset.StandardCharsets;
import java.util.*;

/** 第九十七刀：模块注册表，已装索引/指纹/启停/数据目录，存应用私有目录。
 *  第九十九刀：持久化 lifecycle 声明；卸载连同隔离偏好一起删（数据语义不变）。
 *  第一百零二刀：持久化 declarations（detailSlots+handlers），内容分发免读包。
 *  第一百零三刀：持久化 homeRoute/skinExclusive/icon/sdk/tabs 开关与
 *  tabs 声明，旧装模块由 ModuleHost103.ensure 读包 manifest 兜底回填。 */
final class ModuleRegistry {
    static final class Item {
        String id, name, version, kind, entry, desktopRoute, signer, digest;
        /** 第一百零二刀：清单 detailSlots+handlers 声明的 JSON 字符串，安装时写入。 */
        String declarations = "";
        /** 第一百零三刀：完整皮肤首页路由与互斥标记（homeRoute 非空占名额）。 */
        String homeRoute = "";
        boolean skinExclusive;
        /** 第一百零三刀：模块图标（包内 assets 路径或 URL），桌面快捷用。 */
        String icon = "";
        int sdk;
        /** 第一百零三刀：用户在详情开启的底栏标签开关与 tabs() 声明缓存。 */
        boolean tabsEnabled;
        String tabsJson = "";
        /** 第一百零三刀字段是否已回填/写入，旧注册表为 false 触发兜底。 */
        boolean host103;
        /** 第一百零四刀：详情展示字段与入口位置。entryPos 空=自动
         *  （引擎进点播站源、其余进更多菜单），显式值 hidden/more/vod/bottom。 */
        String description = "", developer = "", abi = "", website = "", source = "";
        String entryPos = "";
        boolean tabsKnown, host104;
        /** 第一百零五刀：manifest categories/tags 原始声明（逗号拼接），
         *  分类标签跟随已装模块动态生成；旧装由 ensure 读包回填。 */
        String categories = "";
        boolean host105;
        String effectiveEntryPos() {
            if (entryPos != null && !entryPos.isEmpty()) return entryPos;
            if (tabsEnabled) return "bottom";
            return isEngine() ? "vod" : "more";
        }
        int versionCode;
        boolean enabled = true;
        boolean lifecycle;

        boolean isEngine() {
            if (kind == null) return false;
            for (String part : kind.split(",")) if ("engine".equals(part.trim())) return true;
            return false;
        }

        JSONObject toJson() throws Exception {
            JSONObject o = new JSONObject();
            o.put("id", id); o.put("name", name); o.put("version", version);
            o.put("versionCode", versionCode); o.put("kind", kind); o.put("entry", entry);
            o.put("desktopRoute", desktopRoute); o.put("signer", signer);
            o.put("digest", digest); o.put("enabled", enabled); o.put("lifecycle", lifecycle);
            o.put("declarations", declarations == null ? "" : declarations);
            o.put("homeRoute", homeRoute == null ? "" : homeRoute);
            o.put("skinExclusive", skinExclusive);
            o.put("icon", icon == null ? "" : icon);
            o.put("sdk", sdk);
            o.put("tabsEnabled", tabsEnabled);
            o.put("tabsJson", tabsJson == null ? "" : tabsJson);
            o.put("host103", host103);
            o.put("description", description == null ? "" : description);
            o.put("developer", developer == null ? "" : developer);
            o.put("abi", abi == null ? "" : abi);
            o.put("website", website == null ? "" : website);
            o.put("source", source == null ? "" : source);
            o.put("entryPos", entryPos == null ? "" : entryPos);
            o.put("tabsKnown", tabsKnown);
            o.put("host104", host104);
            o.put("categories", categories == null ? "" : categories);
            o.put("host105", host105);
            return o;
        }

        static Item from(JSONObject o) {
            Item i = new Item();
            i.id = o.optString("id"); i.name = o.optString("name");
            i.version = o.optString("version"); i.versionCode = o.optInt("versionCode");
            i.kind = o.optString("kind"); i.entry = o.optString("entry");
            i.desktopRoute = o.optString("desktopRoute"); i.signer = o.optString("signer");
            i.digest = o.optString("digest"); i.enabled = o.optBoolean("enabled", true);
            i.lifecycle = o.optBoolean("lifecycle", false);
            i.declarations = o.optString("declarations");
            i.homeRoute = o.optString("homeRoute");
            i.skinExclusive = o.optBoolean("skinExclusive", false);
            i.icon = o.optString("icon");
            i.sdk = o.optInt("sdk");
            i.tabsEnabled = o.optBoolean("tabsEnabled", false);
            i.tabsJson = o.optString("tabsJson");
            i.host103 = o.optBoolean("host103", false);
            i.description = o.optString("description");
            i.developer = o.optString("developer");
            i.abi = o.optString("abi");
            i.website = o.optString("website");
            i.source = o.optString("source");
            i.entryPos = o.optString("entryPos");
            i.tabsKnown = o.optBoolean("tabsKnown", false);
            i.host104 = o.optBoolean("host104", false);
            i.categories = o.optString("categories");
            i.host105 = o.optBoolean("host105", false);
            return i;
        }
    }

    private final Context app;
    private final File dir, file;
    private final List<Item> items = new ArrayList<>();

    ModuleRegistry(Context c) {
        app = c.getApplicationContext();
        dir = new File(app.getFilesDir(), "modules");
        dir.mkdirs();
        file = new File(dir, "registry.json");
        load();
    }

    File dir() { return dir; }
    File registryFile() { return file; }

    File moduleDir(String id) { File f = new File(dir, id); f.mkdirs(); return f; }
    File archive(Item i) { return new File(moduleDir(i.id), i.digest + ".vpm"); }
    File root(Item i) { return new File(moduleDir(i.id), "root-" + i.digest); }

    /** 每模块私有数据目录：文件/缓存/数据库/外部文件都收在这里，卸载整目录删。 */
    File data(String id) { File f = new File(moduleDir(id), "data"); f.mkdirs(); return f; }
    File cache(String id) { File f = new File(data(id), "cache"); f.mkdirs(); return f; }

    List<Item> items() { return items; }
    Item find(String id) {
        if (id == null) return null;
        for (Item i : items) if (id.equals(i.id)) return i;
        return null;
    }

    private void load() {
        try {
            if (!file.isFile()) return;
            JSONArray a = new JSONArray(new String(read(file), StandardCharsets.UTF_8));
            for (int k = 0; k < a.length(); k++) items.add(Item.from(a.getJSONObject(k)));
        } catch (Exception ignored) {
        }
    }

    void save() {
        try {
            JSONArray a = new JSONArray();
            for (Item i : items) a.put(i.toJson());
            File tmp = new File(dir, "registry.tmp");
            try (FileOutputStream o = new FileOutputStream(tmp)) {
                o.write(a.toString().getBytes(StandardCharsets.UTF_8));
            }
            if (!tmp.renameTo(file)) {
                try (FileOutputStream o = new FileOutputStream(file)) {
                    o.write(a.toString().getBytes(StandardCharsets.UTF_8));
                }
                tmp.delete();
            }
        } catch (Exception ignored) {
        }
    }

    void put(Item i) {
        Item old = find(i.id);
        if (old != null) items.remove(old);
        items.add(i);
        save();
    }

    /** 卸载：删注册、整模块目录（含 data）与该模块的隔离偏好文件。 */
    void remove(Item i) {
        items.remove(i);
        save();
        delete(moduleDir(i.id));
        File prefs = new File(app.getFilesDir().getParentFile(), "shared_prefs");
        File[] files = prefs.listFiles((d, name) ->
                name.startsWith(ModuleContext.prefsPrefix(i.id)) && name.endsWith(".xml"));
        if (files != null) for (File f : files) delete(f);
    }

    static byte[] read(File f) throws Exception {
        try (FileInputStream in = new FileInputStream(f);
             ByteArrayOutputStream o = new ByteArrayOutputStream()) {
            byte[] b = new byte[8192];
            for (int n; (n = in.read(b)) >= 0; ) o.write(b, 0, n);
            return o.toByteArray();
        }
    }

    static void delete(File f) {
        if (f.isDirectory()) {
            File[] c = f.listFiles();
            if (c != null) for (File x : c) delete(x);
        }
        f.setWritable(true);
        f.delete();
    }
}
