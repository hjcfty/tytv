package com.cfty.tv.lx;

import android.content.Context;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.nio.charset.StandardCharsets;

/**
 * 落雪独立数据目录：filesDir/lx/ 下 JSON 文件。
 * playlists.json 歌单（含收藏歌单由上层约定结构）/ favorites.json 收藏歌曲 /
 * sources.json 音源脚本 / settings.json 设置。
 * 本地全量备份 = exportBackup() 打包以上文件；坚果云 WebDAV 同步只需搬运该字符串。
 */
public class LxStore {

    public static final String PLAYLISTS = "playlists.json";
    public static final String FAVORITES = "favorites.json";
    public static final String SOURCES = "sources.json";
    public static final String SETTINGS = "settings.json";

    /** 备份格式版本，importBackup 据此校验。 */
    public static final int BACKUP_VERSION = 1;

    private final File dir;

    public LxStore(Context context) {
        dir = new File(context.getFilesDir(), "lx");
        if (!dir.exists()) dir.mkdirs();
    }

    public File dir() {
        return dir;
    }

    public synchronized String read(String name, String def) {
        File file = new File(dir, name);
        if (!file.exists()) return def;
        try (FileInputStream in = new FileInputStream(file)) {
            byte[] buf = new byte[(int) file.length()];
            int off = 0;
            while (off < buf.length) {
                int n = in.read(buf, off, buf.length - off);
                if (n < 0) break;
                off += n;
            }
            return new String(buf, 0, off, StandardCharsets.UTF_8);
        } catch (Exception e) {
            return def;
        }
    }

    /** 原子写：先写 .tmp 再 rename，避免写一半被杀导致 JSON 损坏。 */
    public synchronized boolean write(String name, String content) {
        File file = new File(dir, name);
        File tmp = new File(dir, name + ".tmp");
        try (FileOutputStream out = new FileOutputStream(tmp)) {
            out.write((content == null ? "" : content).getBytes(StandardCharsets.UTF_8));
            out.flush();
        } catch (Exception e) {
            return false;
        }
        if (tmp.renameTo(file)) return true;
        // 个别文件系统 rename 覆盖已存在文件会失败，退回直写。
        try (FileOutputStream out = new FileOutputStream(file)) {
            out.write((content == null ? "" : content).getBytes(StandardCharsets.UTF_8));
            return true;
        } catch (Exception e) {
            return false;
        } finally {
            tmp.delete();
        }
    }

    // ---------- 歌单 / 收藏 ----------

    /** 歌单列表，结构由上层约定（建议 [{id,name,songs:[...]}]），损坏/不存在返回空数组。 */
    public JsonArray loadPlaylists() {
        return readArray(PLAYLISTS);
    }

    public boolean savePlaylists(JsonArray playlists) {
        return write(PLAYLISTS, playlists == null ? "[]" : playlists.toString());
    }

    /** 收藏歌曲列表（歌曲对象数组，字段与 LxSong 对应）。 */
    public JsonArray loadFavorites() {
        return readArray(FAVORITES);
    }

    public boolean saveFavorites(JsonArray favorites) {
        return write(FAVORITES, favorites == null ? "[]" : favorites.toString());
    }

    // ---------- 音源 / 设置 ----------

    public JsonArray loadSources() {
        return readArray(SOURCES);
    }

    public boolean saveSources(JsonArray sources) {
        return write(SOURCES, sources == null ? "[]" : sources.toString());
    }

    public JsonObject loadSettings() {
        try {
            JsonElement el = JsonParser.parseString(read(SETTINGS, "{}"));
            return el.isJsonObject() ? el.getAsJsonObject() : new JsonObject();
        } catch (Exception e) {
            return new JsonObject();
        }
    }

    public boolean saveSettings(JsonObject settings) {
        return write(SETTINGS, settings == null ? "{}" : settings.toString());
    }

    private JsonArray readArray(String name) {
        try {
            JsonElement el = JsonParser.parseString(read(name, "[]"));
            return el.isJsonArray() ? el.getAsJsonArray() : new JsonArray();
        } catch (Exception e) {
            return new JsonArray();
        }
    }

    // ---------- 全量备份 ----------

    /**
     * 导出全量备份 JSON 字符串：
     * {"version":1,"exportedAt":毫秒,"sources":[...],"playlists":[...],
     *  "favorites":[...],"settings":{...}}
     * 各段为内嵌 JSON（非字符串），便于人工查看与 WebDAV 同步。
     */
    public String exportBackup() {
        JsonObject root = new JsonObject();
        root.addProperty("version", BACKUP_VERSION);
        root.addProperty("exportedAt", System.currentTimeMillis());
        root.add("sources", loadSources());
        root.add("playlists", loadPlaylists());
        root.add("favorites", loadFavorites());
        root.add("settings", loadSettings());
        return root.toString();
    }

    /**
     * 导入全量备份。只覆盖备份中实际存在且类型正确的段；
     * 至少成功写入一段才返回 true。格式不对（非 JSON 对象/无有效段）返回 false 且不改数据。
     * 注意：导入音源后调用方应重建/刷新 LxScriptEngine（旧会话缓存不会自动失效到新脚本内容，
     * 引擎按脚本内容哈希判失效，同名同内容复用、同名异内容自动重载）。
     */
    public boolean importBackup(String json) {
        if (json == null || json.trim().isEmpty()) return false;
        JsonObject root;
        try {
            JsonElement el = JsonParser.parseString(json);
            if (!el.isJsonObject()) return false;
            root = el.getAsJsonObject();
        } catch (Exception e) {
            return false;
        }
        boolean any = false;
        boolean ok = true;
        if (root.has("sources") && root.get("sources").isJsonArray()) {
            any = true;
            ok &= saveSources(root.getAsJsonArray("sources"));
        }
        if (root.has("playlists") && root.get("playlists").isJsonArray()) {
            any = true;
            ok &= savePlaylists(root.getAsJsonArray("playlists"));
        }
        if (root.has("favorites") && root.get("favorites").isJsonArray()) {
            any = true;
            ok &= saveFavorites(root.getAsJsonArray("favorites"));
        }
        if (root.has("settings") && root.get("settings").isJsonObject()) {
            any = true;
            ok &= saveSettings(root.getAsJsonObject("settings"));
        }
        return any && ok;
    }
}
