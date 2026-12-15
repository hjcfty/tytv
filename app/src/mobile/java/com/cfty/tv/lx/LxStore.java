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
import java.util.Collection;
import java.util.LinkedHashSet;
import java.util.Set;

/**
 * 落雪独立数据目录：filesDir/lx/ 下 JSON 文件。
 * playlists.json 歌单对象结构 {"favorites":[...]}（收藏由上层约定，备份按对象原样进出）/
 * favorites.json 收藏歌曲（旧格式兼容）/ sources.json 音源脚本 / settings.json 设置。
 * 本地全量备份 = exportBackup() 打包以上文件，并含坚果云同步账号
 * （changes34 老楚定版：换机导入即恢复账号密码）；云端同步文件走
 * exportSyncBackup()，不含账号密码——新机须先填账号才能拉云端，
 * 云端文件带密码无用，还可能把本机新密码冲回旧的。
 */
public class LxStore {

    public static final String PLAYLISTS = "playlists.json";
    public static final String FAVORITES = "favorites.json";
    public static final String SOURCES = "sources.json";
    public static final String SETTINGS = "settings.json";

    /** 备份格式版本，importBackup 据此校验。 */
    public static final int BACKUP_VERSION = 1;

    private final File dir;

    // changes33：全量备份数据（歌单/收藏/音源/设置）变更监听，供坚果云
    // 自动同步「本地一变、延时上传」。静态单监听：LxWebDav 构造时注册，
    // 多个 LxStore 实例（界面/播放器/引擎）写盘都汇到同一处。
    private static volatile Runnable dataChangeListener;
    private static int suppressDataChangeDepth;

    public static void setDataChangeListener(Runnable listener) {
        dataChangeListener = listener;
    }

    /** 抑制变更通知（云端下载导入、播放进度等瞬态落盘用），须成对调用。 */
    public static synchronized void beginSuppressDataChange() {
        suppressDataChangeDepth++;
    }

    public static synchronized void endSuppressDataChange() {
        if (suppressDataChangeDepth > 0) suppressDataChangeDepth--;
    }

    private static void notifyDataChanged(String name) {
        if (!PLAYLISTS.equals(name) && !FAVORITES.equals(name)
                && !SOURCES.equals(name) && !SETTINGS.equals(name)) return;
        synchronized (LxStore.class) {
            if (suppressDataChangeDepth > 0) return;
        }
        Runnable listener = dataChangeListener;
        if (listener != null) {
            try { listener.run(); } catch (Exception ignored) { }
        }
    }

    /** 瞬态设置键（播放进度/上次队列）：落盘不算数据变更，不触发云同步上传。 */
    private static boolean isTransientSetting(String key) {
        return "player.savedSong".equals(key) || "player.savedPosition".equals(key)
                || "player.lastQueue".equals(key) || "player.lastIndex".equals(key)
                || "player.lastSong".equals(key);
    }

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
        if (tmp.renameTo(file)) {
            notifyDataChanged(name);
            return true;
        }
        // 个别文件系统 rename 覆盖已存在文件会失败，退回直写。
        boolean ok;
        try (FileOutputStream out = new FileOutputStream(file)) {
            out.write((content == null ? "" : content).getBytes(StandardCharsets.UTF_8));
            ok = true;
        } catch (Exception e) {
            ok = false;
        } finally {
            tmp.delete();
        }
        if (ok) notifyDataChanged(name);
        return ok;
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

    // ---------- settings 通用读写 ----------
    // 约定 key 用官方风格的点分名，如 "theme.id"、"quality"。
    // 每次读改写都重新 loadSettings 再整表 saveSettings，保留其它 key 不动；
    // SETTINGS_LOCK 为静态锁，多个 LxStore 实例（界面/播放器/WebDAV）并发写也不互相覆盖。

    private static final Object SETTINGS_LOCK = new Object();

    /** settings 中不喜欢歌曲 id 数组的 key（随 settings 一起进全量备份/WebDAV 同步）。 */
    public static final String KEY_DISLIKE = "dislike";

    public String getSettingString(String key, String def) {
        synchronized (SETTINGS_LOCK) {
            try {
                JsonObject settings = loadSettings();
                if (key != null && settings.has(key) && !settings.get(key).isJsonNull()) {
                    return settings.get(key).getAsString();
                }
            } catch (Exception ignored) {
            }
            return def;
        }
    }

    public boolean getSettingBoolean(String key, boolean def) {
        synchronized (SETTINGS_LOCK) {
            try {
                JsonObject settings = loadSettings();
                if (key != null && settings.has(key) && !settings.get(key).isJsonNull()) {
                    return settings.get(key).getAsBoolean();
                }
            } catch (Exception ignored) {
            }
            return def;
        }
    }

    public int getSettingInt(String key, int def) {
        return (int) getSettingLong(key, def);
    }

    public long getSettingLong(String key, long def) {
        synchronized (SETTINGS_LOCK) {
            try {
                JsonObject settings = loadSettings();
                if (key != null && settings.has(key) && !settings.get(key).isJsonNull()) {
                    return settings.get(key).getAsLong();
                }
            } catch (Exception ignored) {
            }
            return def;
        }
    }

    public boolean putSetting(String key, String value) {
        if (key == null || key.isEmpty()) return false;
        synchronized (SETTINGS_LOCK) {
            JsonObject settings = loadSettings();
            if (value == null) settings.remove(key);
            else settings.addProperty(key, value);
            if (!isTransientSetting(key)) return saveSettings(settings);
            beginSuppressDataChange();
            try {
                return saveSettings(settings);
            } finally {
                endSuppressDataChange();
            }
        }
    }

    public boolean putSetting(String key, boolean value) {
        if (key == null || key.isEmpty()) return false;
        synchronized (SETTINGS_LOCK) {
            JsonObject settings = loadSettings();
            settings.addProperty(key, value);
            if (!isTransientSetting(key)) return saveSettings(settings);
            beginSuppressDataChange();
            try {
                return saveSettings(settings);
            } finally {
                endSuppressDataChange();
            }
        }
    }

    /** int 传参会自动宽化到此重载，JSON 里同为数字，getSettingInt 可读回。 */
    public boolean putSetting(String key, long value) {
        if (key == null || key.isEmpty()) return false;
        synchronized (SETTINGS_LOCK) {
            JsonObject settings = loadSettings();
            settings.addProperty(key, value);
            if (!isTransientSetting(key)) return saveSettings(settings);
            beginSuppressDataChange();
            try {
                return saveSettings(settings);
            } finally {
                endSuppressDataChange();
            }
        }
    }

    /** double 设置（如 fontSize 倍率）；JSON 里为数字，getSettingDouble 可读回。 */
    public boolean putSetting(String key, double value) {
        if (key == null || key.isEmpty()) return false;
        synchronized (SETTINGS_LOCK) {
            JsonObject settings = loadSettings();
            settings.addProperty(key, value);
            if (!isTransientSetting(key)) return saveSettings(settings);
            beginSuppressDataChange();
            try {
                return saveSettings(settings);
            } finally {
                endSuppressDataChange();
            }
        }
    }

    public double getSettingDouble(String key, double def) {
        synchronized (SETTINGS_LOCK) {
            try {
                JsonObject settings = loadSettings();
                if (key != null && settings.has(key) && !settings.get(key).isJsonNull()) {
                    return settings.get(key).getAsDouble();
                }
            } catch (Exception ignored) {
            }
            return def;
        }
    }

    /** 两键一次读改写（记住进度周期落盘用：savedSong+savedPosition 同步更新，
     *  不出现新歌配旧进度的中间态，也少一半整表读写）。 */
    public boolean putSettingPair(String key1, String value1, String key2, long value2) {
        if (key1 == null || key1.isEmpty() || key2 == null || key2.isEmpty()) return false;
        synchronized (SETTINGS_LOCK) {
            JsonObject settings = loadSettings();
            if (value1 == null) settings.remove(key1);
            else settings.addProperty(key1, value1);
            settings.addProperty(key2, value2);
            if (!isTransientSetting(key1)) return saveSettings(settings);
            beginSuppressDataChange();
            try {
                return saveSettings(settings);
            } finally {
                endSuppressDataChange();
            }
        }
    }

    public boolean removeSetting(String key) {
        if (key == null || key.isEmpty()) return false;
        synchronized (SETTINGS_LOCK) {
            JsonObject settings = loadSettings();
            settings.remove(key);
            if (!isTransientSetting(key)) return saveSettings(settings);
            beginSuppressDataChange();
            try {
                return saveSettings(settings);
            } finally {
                endSuppressDataChange();
            }
        }
    }

    // ---------- 不喜欢列表 ----------
    // id 与界面收藏的 songKey 同一约定：source|songmid|hash，保证两边对同一首歌认同一个 id。

    /** 歌曲唯一 id；songmid 与 hash 都为空时无法区分歌曲，返回空串（这类歌不能加不喜欢）。 */
    public static String songId(LxSong song) {
        if (song == null) return "";
        String mid = song.songmid == null ? "" : song.songmid.trim();
        String hash = song.hash == null ? "" : song.hash.trim();
        if (mid.isEmpty() && hash.isEmpty()) return "";
        String source = song.source == null ? "" : song.source.trim();
        return source + "|" + mid + "|" + hash;
    }

    /** 全部不喜欢歌曲 id（保持加入顺序）。 */
    public Set<String> loadDislikeIds() {
        synchronized (SETTINGS_LOCK) {
            Set<String> ids = new LinkedHashSet<>();
            try {
                JsonObject settings = loadSettings();
                if (settings.has(KEY_DISLIKE) && settings.get(KEY_DISLIKE).isJsonArray()) {
                    for (JsonElement el : settings.getAsJsonArray(KEY_DISLIKE)) {
                        if (el.isJsonPrimitive()) {
                            String id = el.getAsString();
                            if (id != null && !id.isEmpty()) ids.add(id);
                        }
                    }
                }
            } catch (Exception ignored) {
            }
            return ids;
        }
    }

    public boolean saveDislikeIds(Collection<String> ids) {
        synchronized (SETTINGS_LOCK) {
            JsonArray arr = new JsonArray();
            if (ids != null) {
                for (String id : ids) if (id != null && !id.isEmpty()) arr.add(id);
            }
            JsonObject settings = loadSettings();
            settings.add(KEY_DISLIKE, arr);
            return saveSettings(settings);
        }
    }

    public boolean isDisliked(String songId) {
        return songId != null && !songId.isEmpty() && loadDislikeIds().contains(songId);
    }

    public boolean isDisliked(LxSong song) {
        return isDisliked(songId(song));
    }

    /** 设置/取消不喜欢，返回操作后是否处于不喜欢状态。 */
    public boolean setDisliked(LxSong song, boolean disliked) {
        String id = songId(song);
        if (id.isEmpty()) return false;
        synchronized (SETTINGS_LOCK) {
            Set<String> ids = loadDislikeIds();
            if (disliked) ids.add(id);
            else ids.remove(id);
            saveDislikeIds(ids);
            return disliked;
        }
    }

    /** 切换不喜欢状态，返回切换后是否已不喜欢。 */
    public boolean toggleDislike(LxSong song) {
        String id = songId(song);
        if (id.isEmpty()) return false;
        synchronized (SETTINGS_LOCK) {
            Set<String> ids = loadDislikeIds();
            boolean now = !ids.contains(id);
            if (now) ids.add(id);
            else ids.remove(id);
            saveDislikeIds(ids);
            return now;
        }
    }

    public boolean clearDislikes() {
        return saveDislikeIds(null);
    }

    /**
     * 本地数据最后修改时间（毫秒）：歌单/收藏/音源/设置四个文件 mtime 的最大值，
     * 无任何文件返回 0。供 LxWebDav 与云端 Last-Modified 比新旧。
     * 注意 WebDAV 自身配置存在独立文件里，不计入，避免改同步开关被误判为本地数据变更。
     */
    public long lastModified() {
        long max = 0;
        String[] names = {PLAYLISTS, FAVORITES, SOURCES, SETTINGS};
        for (String name : names) {
            File file = new File(dir, name);
            if (file.exists()) max = Math.max(max, file.lastModified());
        }
        return max;
    }

    private JsonArray readArray(String name) {
        try {
            JsonElement el = JsonParser.parseString(read(name, "[]"));
            return el.isJsonArray() ? el.getAsJsonArray() : new JsonArray();
        } catch (Exception e) {
            return new JsonArray();
        }
    }

    // ---------- 全量备份 / 列表备份 ----------

    /**
     * playlists.json 的原始结构：上层约定为对象 {"favorites":[...]}，
     * 备份必须按对象原样进出，绝不能按数组读（读成 [] 再恢复会冲掉收藏）。
     * 文件不存在/损坏返回空对象；旧数据若是数组则原样返回数组。
     */
    public JsonElement loadPlaylistsRaw() {
        try {
            JsonElement el = JsonParser.parseString(read(PLAYLISTS, "{}"));
            if (el.isJsonObject() || el.isJsonArray()) return el;
        } catch (Exception ignored) {
        }
        return new JsonObject();
    }

    /** 收藏数组：优先 playlists.json 对象里的 favorites，其次旧 favorites.json。 */
    public JsonArray loadFavoritesArray() {
        JsonElement raw = loadPlaylistsRaw();
        if (raw.isJsonObject()) {
            JsonObject obj = raw.getAsJsonObject();
            if (obj.has("favorites") && obj.get("favorites").isJsonArray()) {
                return obj.getAsJsonArray("favorites");
            }
        }
        return loadFavorites();
    }

    /**
     * 导出全量备份 JSON 字符串（本地备份文件）：
     * {"version":1,"exportedAt":毫秒,"sources":[...],"playlists":{...},
     *  "favorites":[...],"settings":{...},"webdav":{url,username,password,autoSync}}
     * playlists 为 playlists.json 的对象结构原样（收藏在其中），
     * favorites 段为同一份收藏数组的副本（兼容旧版恢复/人工查看）。
     * webdav 段含同步账号与应用密码（changes34），备份文件请妥善保管；
     * 未配置账号时无此段。
     */
    public String exportBackup() {
        return exportBackup(true);
    }

    /** 云端同步专用导出：与全量备份同构，但不含同步账号密码（理由见类头）。 */
    public String exportSyncBackup() {
        return exportBackup(false);
    }

    private String exportBackup(boolean includeWebDavAccount) {
        JsonObject root = new JsonObject();
        root.addProperty("version", BACKUP_VERSION);
        root.addProperty("exportedAt", System.currentTimeMillis());
        root.add("sources", loadSources());
        root.add("playlists", loadPlaylistsRaw());
        root.add("favorites", loadFavoritesArray());
        root.add("settings", loadSettings());
        if (includeWebDavAccount) {
            JsonObject account = loadWebDavAccount();
            if (account != null) root.add("webdav", account);
        }
        return root.toString();
    }

    /** 同步账号段：只取地址/账号/应用密码/自动同步开关，不带同步基线（换机无意义）。 */
    private JsonObject loadWebDavAccount() {
        JsonObject config = parseObject(read(LxWebDav.CONFIG_FILE, "{}"));
        if (config == null) return null;
        String url = strOf(config, "url");
        String username = strOf(config, "username");
        String password = strOf(config, "password");
        if (url.isEmpty() && username.isEmpty() && password.isEmpty()) return null;
        JsonObject account = new JsonObject();
        account.addProperty("url", url);
        account.addProperty("username", username);
        account.addProperty("password", password);
        if (config.has("autoSync") && config.get("autoSync").isJsonPrimitive()) {
            try {
                account.addProperty("autoSync", config.get("autoSync").getAsBoolean());
            } catch (Exception ignored) {
            }
        }
        return account;
    }

    /**
     * 恢复同步账号段到 webdav.json：只覆盖账号四项，本机同步基线
     * （lastSyncAt/lastCloudModified/lastLocalModified）同账号时保留、
     * 换了账号/地址时清除（旧基线对应旧账号云端文件，留着会误判同步方向）。
     * 段无效/全空返回 false，不动现有配置。
     */
    private boolean importWebDavAccount(JsonObject account) {
        if (account == null) return false;
        boolean hasUrl = account.has("url") && account.get("url").isJsonPrimitive();
        boolean hasUser = account.has("username") && account.get("username").isJsonPrimitive();
        boolean hasPass = account.has("password") && account.get("password").isJsonPrimitive();
        if (!hasUrl && !hasUser && !hasPass) return false;
        String url = strOf(account, "url");
        String username = strOf(account, "username");
        if (url.isEmpty() && username.isEmpty() && strOf(account, "password").isEmpty()) {
            return false;
        }
        JsonObject config = parseObject(read(LxWebDav.CONFIG_FILE, "{}"));
        if (config == null) config = new JsonObject();
        String oldUrl = strOf(config, "url");
        String oldUser = strOf(config, "username");
        boolean sameAccount = username.equals(oldUser)
                && (url.isEmpty() || oldUrl.isEmpty() || url.equals(oldUrl));
        if (hasUrl && !url.isEmpty()) config.addProperty("url", url);
        if (hasUser) config.addProperty("username", username);
        if (hasPass) config.addProperty("password", strOf(account, "password"));
        if (account.has("autoSync") && account.get("autoSync").isJsonPrimitive()) {
            try {
                config.addProperty("autoSync", account.get("autoSync").getAsBoolean());
            } catch (Exception ignored) {
            }
        }
        if (!sameAccount) {
            config.remove("lastSyncAt");
            config.remove("lastCloudModified");
            config.remove("lastLocalModified");
        }
        return write(LxWebDav.CONFIG_FILE, config.toString());
    }

    /** 导出列表备份（官方「导出列表」）：只含歌单/收藏，不含音源与设置。 */
    public String exportListBackup() {
        JsonObject root = new JsonObject();
        root.addProperty("version", BACKUP_VERSION);
        root.addProperty("type", "lx_list");
        root.addProperty("exportedAt", System.currentTimeMillis());
        root.add("playlists", loadPlaylistsRaw());
        root.add("favorites", loadFavoritesArray());
        return root.toString();
    }

    /**
     * 导入全量备份。只覆盖备份中实际存在且类型正确的段；
     * 至少成功写入一段才返回 true。格式不对（非 JSON 对象/无有效段）返回 false 且不改数据。
     * 注意：导入音源后调用方应重建/刷新 LxScriptEngine（旧会话缓存不会自动失效到新脚本内容，
     * 引擎按脚本内容哈希判失效，同名同内容复用、同名异内容自动重载）。
     */
    public boolean importBackup(String json) {
        // 只含列表的文件（官方 lx_list / 桌面版列表备份）自动识别，只导入列表段
        JsonArray officialLists = officialListsOf(json);
        if (officialLists != null) return importOfficialLists(officialLists);
        JsonObject root = parseObject(json);
        if (root == null) return false;
        boolean any = false;
        boolean ok = true;
        if (root.has("sources") && root.get("sources").isJsonArray()) {
            any = true;
            ok &= saveSources(root.getAsJsonArray("sources"));
        }
        // 旧备份空歌单段被 importPlaylists 主动跳过（防冲收藏），不算失败
        if (importPlaylists(root)) any = true;
        if (root.has("settings") && root.get("settings").isJsonObject()) {
            any = true;
            ok &= saveSettings(root.getAsJsonObject("settings"));
        }
        // 同步账号段（changes34 本地全量备份才有；云端同步文件无此段，不冲本机账号）
        if (root.has("webdav") && root.get("webdav").isJsonObject()) {
            if (importWebDavAccount(root.getAsJsonObject("webdav"))) any = true;
        }
        return any && ok;
    }

    /**
     * 导入列表备份（官方「导入列表」）：只恢复歌单/收藏段，
     * 接受 exportListBackup 的格式，也接受全量备份（只取列表段）。
     */
    public boolean importListBackup(String json) {
        JsonArray officialLists = officialListsOf(json);
        if (officialLists != null) return importOfficialLists(officialLists);
        JsonObject root = parseObject(json);
        if (root == null) return false;
        return importPlaylists(root);
    }

    /**
     * 官方/桌面版列表备份识别（lx-music-mobile Backup/actions.ts 格式）：
     * playList_v2 / playList 的 data 为歌单数组 [{id,name,list:[歌曲]}]（首 default、次 love）；
     * playListPart / playListPart_v2 的 data 为单个歌单；defautlList 的 data 为默认列表；
     * allData / allData_v2 的 playList 为歌单数组；裸歌单数组同样接受。
     * 不是列表文件返回 null（全量备份含 sources/settings 段时不走这里）。
     */
    private static JsonArray officialListsOf(String json) {
        if (json == null || json.trim().isEmpty()) return null;
        JsonElement el;
        try {
            el = JsonParser.parseString(json);
        } catch (Exception e) {
            return null;
        }
        if (el.isJsonArray()) {
            JsonArray arr = el.getAsJsonArray();
            return arr.size() > 0 && arr.get(0).isJsonObject()
                    && arr.get(0).getAsJsonObject().has("list") ? arr : null;
        }
        if (!el.isJsonObject()) return null;
        JsonObject root = el.getAsJsonObject();
        String type = strOf(root, "type");
        if ("playList_v2".equals(type) || "playList".equals(type)) {
            return root.has("data") && root.get("data").isJsonArray()
                    ? root.getAsJsonArray("data") : null;
        }
        if ("playListPart".equals(type) || "playListPart_v2".equals(type)
                || "defautlList".equals(type)) {
            if (!root.has("data") || !root.get("data").isJsonObject()) return null;
            JsonObject data = root.getAsJsonObject("data");
            if ("defautlList".equals(type) && !data.has("id")) data.addProperty("id", "default");
            JsonArray arr = new JsonArray();
            arr.add(data);
            return arr;
        }
        if (("allData".equals(type) || "allData_v2".equals(type))
                && root.has("playList") && root.get("playList").isJsonArray()) {
            return root.getAsJsonArray("playList");
        }
        return null;
    }

    /**
     * 导入官方歌单数组：转换后整表存 playlists.json 的 lists 键（不丢用户歌单/默认列表），
     * id=love 的歌单同步为 favorites（本壳收藏）；单歌单（playListPart）按 id 合并进现有
     * lists、不动其它歌单。歌曲字段转本壳结构（meta.songId/picUrl/hash 等摊平）。
     */
    private boolean importOfficialLists(JsonArray lists) {
        JsonArray converted = new JsonArray();
        JsonArray love = null;
        for (JsonElement el : lists) {
            if (el == null || !el.isJsonObject()) continue;
            JsonObject list = el.getAsJsonObject();
            JsonObject out = new JsonObject();
            String id = strOf(list, "id");
            out.addProperty("id", id);
            out.addProperty("name", strOf(list, "name"));
            if (list.has("source")) out.add("source", list.get("source"));
            if (list.has("sourceListId")) out.add("sourceListId", list.get("sourceListId"));
            JsonArray songs = new JsonArray();
            if (list.has("list") && list.get("list").isJsonArray()) {
                for (JsonElement songEl : list.getAsJsonArray("list")) {
                    if (songEl != null && songEl.isJsonObject()) {
                        songs.add(convertOfficialSong(songEl.getAsJsonObject()));
                    }
                }
            }
            out.add("list", songs);
            converted.add(out);
            if ("love".equals(id)) love = songs;
        }
        if (converted.size() == 0) return false;
        JsonElement raw = loadPlaylistsRaw();
        JsonObject obj = raw.isJsonObject() ? raw.getAsJsonObject() : new JsonObject();
        if (converted.size() == 1 && lists.size() == 1
                && obj.has("lists") && obj.get("lists").isJsonArray()) {
            // 单歌单导入：按 id 替换/追加，保留其它歌单与收藏
            JsonArray existing = obj.getAsJsonArray("lists");
            String id = strOf(converted.get(0).getAsJsonObject(), "id");
            JsonArray merged = new JsonArray();
            boolean replaced = false;
            for (JsonElement el : existing) {
                if (el.isJsonObject() && id.equals(strOf(el.getAsJsonObject(), "id"))) {
                    merged.add(converted.get(0));
                    replaced = true;
                } else {
                    merged.add(el);
                }
            }
            if (!replaced) merged.add(converted.get(0));
            obj.add("lists", merged);
        } else {
            obj.add("lists", converted);
        }
        if (love != null) obj.add("favorites", love);
        boolean ok = write(PLAYLISTS, obj.toString());
        if (ok && love != null) saveFavorites(love);
        return ok;
    }

    /** 官方歌曲（新版 meta 结构 / 旧版扁平结构）转本壳歌曲 JSON。 */
    private static JsonObject convertOfficialSong(JsonObject song) {
        JsonObject meta = song.has("meta") && song.get("meta").isJsonObject()
                ? song.getAsJsonObject("meta") : new JsonObject();
        JsonObject out = new JsonObject();
        out.addProperty("name", strOf(song, "name"));
        out.addProperty("singer", strOf(song, "singer"));
        out.addProperty("source", strOf(song, "source"));
        out.addProperty("albumName", firstNonEmpty(strOf(meta, "albumName"), strOf(song, "albumName")));
        out.addProperty("albumId", firstNonEmpty(strOf(meta, "albumId"), strOf(song, "albumId")));
        out.addProperty("songmid", firstNonEmpty(strOf(meta, "songId"), strOf(song, "songmid")));
        out.addProperty("hash", firstNonEmpty(strOf(meta, "hash"), strOf(song, "hash")));
        out.addProperty("img", firstNonEmpty(strOf(meta, "picUrl"), strOf(song, "img")));
        out.addProperty("duration", durationOf(song));
        out.addProperty("types", typesOf(song, meta));
        return out;
    }

    private static String typesOf(JsonObject song, JsonObject meta) {
        JsonElement types = meta.has("qualitys") ? meta.get("qualitys")
                : song.has("types") ? song.get("types") : null;
        if (types == null || types.isJsonNull()) return "";
        if (types.isJsonPrimitive()) return types.getAsString();
        if (types.isJsonArray()) {
            StringBuilder sb = new StringBuilder();
            for (JsonElement el : types.getAsJsonArray()) {
                String type = el.isJsonObject() ? strOf(el.getAsJsonObject(), "type")
                        : el.isJsonPrimitive() ? el.getAsString() : "";
                if (!type.isEmpty()) {
                    if (sb.length() > 0) sb.append(',');
                    sb.append(type);
                }
            }
            return sb.toString();
        }
        return "";
    }

    /** 官方 interval 为 "mm:ss" 字符串（旧版亦然），本壳 duration 为秒数。 */
    private static int durationOf(JsonObject song) {
        if (song.has("duration") && song.get("duration").isJsonPrimitive()) {
            try {
                return song.get("duration").getAsInt();
            } catch (Exception ignored) {
            }
        }
        String interval = strOf(song, "interval");
        if (interval.isEmpty()) return 0;
        try {
            int seconds = 0;
            for (String part : interval.split(":")) seconds = seconds * 60 + Integer.parseInt(part.trim());
            return seconds;
        } catch (Exception e) {
            return 0;
        }
    }

    private static String firstNonEmpty(String a, String b) {
        return a != null && !a.isEmpty() ? a : b == null ? "" : b;
    }

    private static String strOf(JsonObject obj, String key) {
        if (obj == null || !obj.has(key) || obj.get(key).isJsonNull()) return "";
        JsonElement el = obj.get(key);
        return el.isJsonPrimitive() ? el.getAsString() : "";
    }

    private static JsonObject parseObject(String json) {
        if (json == null || json.trim().isEmpty()) return null;
        try {
            JsonElement el = JsonParser.parseString(json);
            return el.isJsonObject() ? el.getAsJsonObject() : null;
        } catch (Exception e) {
            return null;
        }
    }

    /**
     * 恢复歌单/收藏段，返回是否实际写入。
     * - 新格式 playlists 为对象：原样写回 playlists.json（收藏在其中，不冲掉）；
     *   对象里没有 favorites 但备份另有 favorites 段时，把 favorites 段并入对象。
     * - 旧格式 playlists 为数组：与 favorites 段一起组装成对象结构写入；
     *   两段都为空数组的旧备份（旧版导出 bug 的产物）直接跳过，避免冲掉现有收藏。
     * - 只有 favorites 段：并入现有 playlists.json 对象的 favorites 键（保留其它键），
     *   空数组同样跳过（防旧备份冲收藏），同时同步写 favorites.json 兼容旧读者。
     */
    private boolean importPlaylists(JsonObject root) {
        JsonElement playlists = root.has("playlists") ? root.get("playlists") : null;
        JsonArray favorites = root.has("favorites") && root.get("favorites").isJsonArray()
                ? root.getAsJsonArray("favorites") : null;
        if (playlists != null && playlists.isJsonObject()) {
            JsonObject obj = playlists.getAsJsonObject();
            if (!obj.has("favorites") && favorites != null) obj.add("favorites", favorites);
            boolean ok = write(PLAYLISTS, obj.toString());
            if (obj.has("favorites") && obj.get("favorites").isJsonArray()) {
                saveFavorites(obj.getAsJsonArray("favorites"));
            }
            return ok;
        }
        if (playlists != null && playlists.isJsonArray()) {
            JsonArray arr = playlists.getAsJsonArray();
            if (arr.size() == 0 && (favorites == null || favorites.size() == 0)) return false;
            JsonObject obj = new JsonObject();
            obj.add("favorites", favorites == null ? new JsonArray() : favorites);
            if (arr.size() > 0) obj.add("playlists", arr);
            boolean ok = write(PLAYLISTS, obj.toString());
            if (favorites != null) saveFavorites(favorites);
            return ok;
        }
        if (favorites != null && favorites.size() > 0) {
            JsonElement raw = loadPlaylistsRaw();
            JsonObject obj = raw.isJsonObject() ? raw.getAsJsonObject() : new JsonObject();
            obj.add("favorites", favorites);
            boolean ok = write(PLAYLISTS, obj.toString());
            saveFavorites(favorites);
            return ok;
        }
        return false;
    }
}
