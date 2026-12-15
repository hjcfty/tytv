package com.cfty.tv.lx;

import android.os.Handler;
import android.os.Looper;
import android.util.Base64;

import com.github.catvod.net.OkHttp;
import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.security.KeyFactory;
import java.security.MessageDigest;
import java.security.PublicKey;
import java.security.spec.X509EncodedKeySpec;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.regex.Pattern;
import java.util.zip.InflaterInputStream;

import javax.crypto.Cipher;
import javax.crypto.spec.IvParameterSpec;
import javax.crypto.spec.SecretKeySpec;

import org.json.JSONArray;
import org.json.JSONObject;

import okhttp3.FormBody;
import okhttp3.MediaType;
import okhttp3.RequestBody;
import okhttp3.Response;

/**
 * 落雪五平台 API 层：搜索（歌曲/专辑/歌手/歌单）/ 热搜 / 搜索建议 / 歌单广场 / 歌单详情 /
 * 排行榜 / 歌词（QQ QRC 解密）/ 封面。酷狗各音质 hash 填入 LxSong.hashes。
 * 接口与签名加密移植自官方 musicSdk（lyswhut/lx-music-mobile v1.9.4，Apache-2.0）：
 * kw 酷我、kg 酷狗、tx QQ（zzcSign SHA1 签名）、wy 网易（eapi AES-ECB + weapi AES-CBC/RSA）、
 * mg 咪咕（MD5 签名）。全部为同步方法，必须在子线程调用，失败抛 Exception。
 *
 * 约定：
 * - LxSong.types 为斜杠分隔的可用音质，如 "128k/320k/flac/flac24bit"，无信息时为空串。
 * - LxSong.img 能从列表结果直接拿到的已填好；kw 歌单详情/搜索、kg 榜单/搜索等
 *   接口本身不带封面时为空串，用 pic() 逐首补查。所有出口的 img 都经
 *   normalizeImgUrl 归一化（协议相对 // 补 https、http 明文升 https、{size} 换 200（小图，列表不卡））。
 * - boards() 返回的 LxPlaylist.id 是纯数字 bangid，boardDetail 也接受官方的 "kw__93" 形式。
 * - songLists() 返回的 id 原样传给 songListDetail()（kw 为 "digest-8__123"、kg 为 "id_123" 形式）。
 * - songListTags()/songList() 为歌单广场分类筛选接口（Callback 主线程回调，JSONObject）；
 *   同步版 songListTags(source)/songLists(source, tagId, sortId, page) 须在子线程调用。
 * - lyric() 返回 LRC 原文（[mm:ss.xx]行），无歌词时返回空串。
 */
public class LxApi {

    private static final String UA_MOBILE = "Mozilla/5.0 (Linux; Android 13) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/126.0 Mobile Safari/537.36";
    private static final String UA_PC = "Mozilla/5.0 (Windows NT 10.0; WOW64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/86.0.4240.198 Safari/537.36";
    private static final MediaType JSON_TYPE = MediaType.parse("application/json; charset=utf-8");
    private static final Random RANDOM = new Random();
    private static volatile Handler mainHandler;
    private static final ExecutorService WORKER = Executors.newCachedThreadPool(r -> {
        Thread t = new Thread(r, "lx-api");
        t.setDaemon(true);
        return t;
    });

    /** 歌单分类/列表异步回调，统一切回主线程，界面可直接更新 UI。 */
    public interface Callback {
        void onResult(JSONObject result);
        void onError(String message);
    }

    // 官方各平台 songList.js sortList（顺序即官方顺序）：{id, tid, name}，id 为传给接口的官方值
    private static final String[][] SORTS_KW = {{"new", "new", "最新"}, {"hot", "hot", "最热"}};
    private static final String[][] SORTS_KG = {{"5", "recommend", "推荐"}, {"6", "hot", "最热"},
            {"7", "new", "最新"}, {"3", "hot_collect", "热藏"}, {"8", "rise", "飙升"}};
    private static final String[][] SORTS_TX = {{"-1", "recommend", "推荐"}, {"3", "hot", "最热"}, {"2", "new", "最新"}};
    private static final String[][] SORTS_WY = {{"hot", "hot", "最热"}};
    private static final String[][] SORTS_MG = {{"15127315", "recommend", "推荐"}};

    private static String[][] sortsOf(String source) {
        if ("kw".equals(source)) return SORTS_KW;
        if ("kg".equals(source)) return SORTS_KG;
        if ("tx".equals(source)) return SORTS_TX;
        if ("wy".equals(source)) return SORTS_WY;
        if ("mg".equals(source)) return SORTS_MG;
        return new String[0][];
    }

    /** 各平台默认排序 id（与既有 songLists(source, page) 行为一致；kw 官方 sortList 首项为 new，既有广场用 hot）。 */
    public static String defaultSortId(String source) {
        if ("kw".equals(source)) return "hot";
        if ("kg".equals(source)) return "5";
        if ("tx".equals(source)) return "-1";
        if ("wy".equals(source)) return "hot";
        if ("mg".equals(source)) return "15127315";
        return "";
    }

    /** 官方排序表（不发网络请求）：[{id, tid, name}]，id 原样传给 songList 的 sortId。 */
    public static JSONArray songListSortList(String source) {
        JSONArray arr = new JSONArray();
        for (String[] row : sortsOf(source)) {
            JSONObject item = new JSONObject();
            try {
                item.put("id", row[0]);
                item.put("tid", row[1]);
                item.put("name", row[2]);
            } catch (Exception ignored) {
            }
            arr.put(item);
        }
        return arr;
    }

    /** sortId 归一化：接受官方 id 或 tid 别名（如 kg 的 hot/new），空/非法回退平台默认。 */
    private static String normalizeSortId(String source, String sortId) {
        if (sortId != null && !sortId.trim().isEmpty()) {
            String v = sortId.trim();
            for (String[] row : sortsOf(source)) {
                if (row[0].equals(v) || row[1].equals(v)) return row[0];
            }
        }
        return defaultSortId(source);
    }

    private static String normalizeTagId(String source, String tagId) {
        if (tagId == null) return "";
        String v = tagId.trim();
        if ("wy".equals(source) && "全部".equals(v)) return "";
        return v;
    }

    // ================= 公共入口 =================

    /** 五平台搜索。page 从 1 开始。 */
    public static List<LxSong> search(String source, String keyword, int page, int limit) throws Exception {
        if (page < 1) page = 1;
        if (limit < 1) limit = 30;
        List<LxSong> list;
        if ("kw".equals(source)) list = searchKw(keyword, page, limit);
        else if ("kg".equals(source)) list = searchKg(keyword, page, limit);
        else if ("tx".equals(source)) list = searchTx(keyword, page, limit);
        else if ("wy".equals(source)) list = searchWy(keyword, page, limit);
        else if ("mg".equals(source)) list = searchMg(keyword, page, limit);
        else return new ArrayList<>();
        return normalizeSongs(list);
    }

    /** 歌单广场（推荐/最热）。page 从 1 开始。 */
    public static List<LxPlaylist> songLists(String source, int page) throws Exception {
        return songLists(source, "", "", page);
    }

    /**
     * 歌单广场分类+排序（同步，子线程调用）。tagId 用 songListTags 返回的 id，空串=全部；
     * sortId 用官方值（见 songListSortList，也接受 tid 别名），空串=平台默认。page 从 1 开始。
     * 平台能力（官方 songList.js）：kw 选分类后排序不生效；tx 选分类后排序不生效、无分类时
     * 排序即分类（-1 推荐/3 最热/2 最新）；wy 只有最热（官方最新已注释，实测 order=new 返回空，
     * 故归一化为 hot）；mg 只有推荐、排序不生效；kg 分类与排序可叠加。
     */
    public static List<LxPlaylist> songLists(String source, String tagId, String sortId, int page) throws Exception {
        if (page < 1) page = 1;
        String tag = normalizeTagId(source, tagId);
        String sort = normalizeSortId(source, sortId);
        List<LxPlaylist> list;
        if ("kw".equals(source)) list = songListsKw(tag, sort, page);
        else if ("kg".equals(source)) list = songListsKg(tag, sort, page);
        else if ("tx".equals(source)) list = songListsTx(tag, sort, page);
        else if ("wy".equals(source)) list = songListsWy(tag, sort, page);
        else if ("mg".equals(source)) list = songListsMg(tag, sort, page);
        else return new ArrayList<>();
        return normalizePlaylists(list);
    }

    /**
     * 歌单广场分类+排序（异步，主线程回调）。结果 JSONObject：
     * {source, tagId, sortId, page, list:[{id, name, img, desc, source, total, playCount, play_count}]}
     * list 项字段与既有 LxPlaylist 一致（play_count 为官方字段名别名），id 原样传 songListDetail。
     */
    public static void songList(String source, String tagId, String sortId, int page, Callback cb) {
        if (cb == null) return;
        final int p = Math.max(1, page);
        runAsync(cb, () -> {
            List<LxPlaylist> list = songLists(source, tagId, sortId, p);
            JSONObject result = new JSONObject();
            result.put("source", source == null ? "" : source);
            result.put("tagId", normalizeTagId(source, tagId));
            result.put("sortId", normalizeSortId(source, sortId));
            result.put("page", p);
            JSONArray arr = new JSONArray();
            for (LxPlaylist item : list) arr.put(playlistToJson(item));
            result.put("list", arr);
            return result;
        }, "获取歌单失败");
    }

    /**
     * 歌单分类标签（异步，主线程回调）。结果 JSONObject：
     * {source, tags:[{id, name, group, source}], hotTags:[{id, name, source}], hotTag: 同 hotTags,
     *  groups:[{name, list:[同 tags 项]}], sorts:[{id, tid, name}], defaultSortId}
     * tags 为扁平数组、group 为官方分组名（无分组时为空串）；groups 为官方分组形状。
     * 热门标签请求失败时降级为空数组，不拖垮全部分类（官方 Promise.all 会整体失败）。
     */
    public static void songListTags(String source, Callback cb) {
        if (cb == null) return;
        runAsync(cb, () -> songListTags(source), "获取歌单分类失败");
    }

    /** 歌单分类标签（同步，子线程调用），结构同 songListTags(source, Callback)。未知平台抛 Exception。 */
    public static JSONObject songListTags(String source) throws Exception {
        if ("kw".equals(source)) return songListTagsKw();
        if ("kg".equals(source)) return songListTagsKg();
        if ("tx".equals(source)) return songListTagsTx();
        if ("wy".equals(source)) return songListTagsWy();
        if ("mg".equals(source)) return songListTagsMg();
        throw new Exception("未知平台: " + source);
    }

    private interface JsonTask {
        JSONObject run() throws Exception;
    }

    private static void runAsync(Callback cb, JsonTask task, String errText) {
        WORKER.execute(() -> {
            try {
                JSONObject result = task.run();
                postMain(() -> cb.onResult(result));
            } catch (Exception e) {
                String msg = e.getMessage() == null || e.getMessage().isEmpty() ? errText : e.getMessage();
                postMain(() -> cb.onError(msg));
            }
        });
    }

    private static void postMain(Runnable r) {
        Handler h = mainHandler;
        if (h == null) {
            synchronized (LxApi.class) {
                h = mainHandler;
                if (h == null) {
                    h = new Handler(Looper.getMainLooper());
                    mainHandler = h;
                }
            }
        }
        h.post(r);
    }

    private static JSONObject playlistToJson(LxPlaylist p) throws Exception {
        JSONObject item = new JSONObject();
        item.put("id", p.id == null ? "" : p.id);
        item.put("name", p.name == null ? "" : p.name);
        item.put("img", p.img == null ? "" : p.img);
        item.put("desc", p.desc == null ? "" : p.desc);
        item.put("source", p.source == null ? "" : p.source);
        item.put("total", p.total);
        item.put("playCount", p.playCount == null ? "" : p.playCount);
        item.put("play_count", p.playCount == null ? "" : p.playCount);
        return item;
    }

    /** 歌单详情歌曲（尽量一次取全，上限约 3000 首）。id 用 songLists 返回的 id。 */
    public static List<LxSong> songListDetail(String source, String id) throws Exception {
        if (id == null || id.isEmpty()) return new ArrayList<>();
        List<LxSong> list;
        if ("kw".equals(source)) list = songListDetailKw(id);
        else if ("kg".equals(source)) list = songListDetailKg(id);
        else if ("tx".equals(source)) list = songListDetailTx(id);
        else if ("wy".equals(source)) list = songListDetailWy(id);
        else if ("mg".equals(source)) list = songListDetailMg(id);
        else return new ArrayList<>();
        return normalizeSongs(list);
    }

    /**
     * 排行榜列表（官方内置榜单表，与官方 getBoards 一致，不发网络请求）。
     * 内置表无封面字段，img 恒为空串；榜单封面由界面可视行异步调
     * {@link #boardPic(String, String)} 补（榜单首曲封面），结果回填 img 缓存。
     */
    public static List<LxPlaylist> boards(String source) {
        String[] raw;
        if ("kw".equals(source)) raw = BOARDS_KW;
        else if ("kg".equals(source)) raw = BOARDS_KG;
        else if ("tx".equals(source)) raw = BOARDS_TX;
        else if ("wy".equals(source)) raw = BOARDS_WY;
        else if ("mg".equals(source)) raw = BOARDS_MG;
        else return new ArrayList<>();
        List<LxPlaylist> list = new ArrayList<>();
        for (String item : raw) {
            int i = item.indexOf('|');
            LxPlaylist p = new LxPlaylist();
            p.id = item.substring(0, i);
            p.name = item.substring(i + 1);
            p.img = "";
            p.desc = "";
            p.source = source;
            p.total = 0;
            p.playCount = "";
            list.add(p);
        }
        return list;
    }

    /** 排行榜歌曲。id 用 boards 返回的 id，page 从 1 开始，每页约 100 首。 */
    public static List<LxSong> boardDetail(String source, String id, int page) throws Exception {
        if (page < 1) page = 1;
        String bangid = stripBoardPrefix(id);
        List<LxSong> list;
        if ("kw".equals(source)) list = boardDetailKw(bangid, page);
        else if ("kg".equals(source)) list = boardDetailKg(bangid, page);
        else if ("tx".equals(source)) list = boardDetailTx(bangid, page);
        else if ("wy".equals(source)) list = slice(songListDetailWy(bangid), page, 100);
        else if ("mg".equals(source)) list = slice(boardDetailMg(bangid), page, 100);
        else return new ArrayList<>();
        return normalizeSongs(list);
    }

    /** 歌词 LRC 原文，五平台尽力，无歌词返回空串。 */
    public static String lyric(LxSong song) throws Exception {
        if (song == null || song.source == null) return "";
        if ("kw".equals(song.source)) return lyricKw(song);
        if ("kg".equals(song.source)) return lyricKg(song);
        if ("tx".equals(song.source)) return lyricTx(song);
        if ("wy".equals(song.source)) return lyricWy(song);
        if ("mg".equals(song.source)) return lyricMg(song);
        return "";
    }

    /** 封面 URL。song.img 已有且归一化后有效则返回，否则按平台补查；查不到返回空串。 */
    public static String pic(LxSong song) throws Exception {
        if (song == null) return "";
        if (song.img != null && !song.img.trim().isEmpty()) {
            String normalized = normalizeImgUrl(song.img);
            if (!normalized.isEmpty()) {
                song.img = normalized;
                return song.img;
            }
            // img 是相对路径/坏值：清掉后走平台补查，不能直接返回空把封面堵死
            song.img = "";
        }
        if (song.source == null) return "";
        String img = "";
        if ("kw".equals(song.source)) img = picKw(song);
        else if ("kg".equals(song.source)) img = picKg(song);
        else if ("tx".equals(song.source)) img = txImg(song.albumId, "");
        else if ("wy".equals(song.source)) img = picWy(song);
        else if ("mg".equals(song.source)) img = picMg(song);
        img = normalizeImgUrl(img);
        if (!img.isEmpty()) song.img = img;
        return img;
    }

    /**
     * 榜单封面（同步，子线程调用）：boards() 内置表无图，这里尽力补一张。
     * wy 先走歌单详情轻量请求拿 playlist.coverImgUrl（榜单本身即歌单）；
     * 其余平台取榜单第一页前几首里第一张已有封面，都没有再逐首 pic() 补查
     * （最多试 3 首，如 kg 榜单歌曲无 img）。查不到返回空串，界面走占位图。
     * 调用方应只对可视行触发并缓存结果，避免整表逐榜发请求。
     */
    public static String boardPic(String source, String id) throws Exception {
        if (source == null || id == null || id.isEmpty()) return "";
        String bangid = stripBoardPrefix(id);
        if ("wy".equals(source)) {
            try {
                JsonObject param = new JsonObject();
                param.addProperty("id", bangid);
                param.addProperty("n", 1);
                param.addProperty("s", 8);
                JsonObject root = wyEapi("/api/v3/playlist/detail", param);
                String cover = normalizeImgUrl(str(obj(root, "playlist"), "coverImgUrl"));
                if (!cover.isEmpty()) return cover;
            } catch (Exception ignored) {
                // 落到首曲封面兜底
            }
        }
        List<LxSong> songs = boardDetail(source, bangid, 1);
        if (songs == null) return "";
        int checked = 0;
        for (LxSong song : songs) {
            if (song == null || checked >= 5) break;
            checked++;
            String img = normalizeImgUrl(song.img);
            if (!img.isEmpty()) return img;
        }
        checked = 0;
        for (LxSong song : songs) {
            if (song == null || checked >= 3) break;
            checked++;
            try {
                String img = pic(song);
                if (!img.isEmpty()) return img;
            } catch (Exception ignored) {
                // 试下一首
            }
        }
        return "";
    }

    /**
     * 封面 URL 归一化：去空白、协议相对 // 补 https、http 明文升 https
     * （避免壳子 cleartext 策略拦截导致整片占位）、酷狗 {size} 占位换 200
     * （双列大封面不糊，小图 Glide 自行降采样）。
     * 例外（changes18 实测根源）：酷我 pic 接口返回的 imgN.kwcdn.kuwo.cn
     * 主机不支持 TLS，https 直接断连（RemoteDisconnected），一律升 https
     * 等于把酷我封面全军覆没；同一路径在 imgN.kuwo.cn 上 https 正常，
     * 故把 *.kwcdn.kuwo.cn 主机改写为同序号 imgN.kuwo.cn 再升 https。
     * 旧版本已存进收藏/历史的 https://imgN.kwcdn... 坏地址也一并改写救回。
     * 非 http(s) 的相对路径返回空串，由调用方走 pic() 补查/占位。
     */
    static String normalizeImgUrl(String url) {
        if (url == null) return "";
        String img = url.trim().replace("{size}", "200");
        if (img.isEmpty() || "null".equals(img) || "NO_PIC".equals(img)) return "";
        if (img.startsWith("//")) img = "https:" + img;
        else if (img.startsWith("http://")) img = "https://" + img.substring(7);
        if (!img.startsWith("https://") && !img.startsWith("http://")) return "";
        int hostStart = img.indexOf("://") + 3;
        int hostEnd = img.indexOf('/', hostStart);
        if (hostEnd > hostStart) {
            String host = img.substring(hostStart, hostEnd);
            if (host.endsWith(".kwcdn.kuwo.cn")) {
                String first = host.substring(0, host.indexOf('.'));
                String replacement = first.startsWith("img") ? first + ".kuwo.cn" : "img1.kuwo.cn";
                img = img.substring(0, hostStart) + replacement + img.substring(hostEnd);
            }
        }
        return img;
    }

    /**
     * 酷我封面字段归一：完整 http(s) 地址原样（出口 normalizeImgUrl 再处理
     * kwcdn 改写）；"120/s3s94/93/xxx.jpg" 这类 web_albumpic_short 短路径
     * 拼成 500 尺寸专辑封面（与 pic 接口返回的 500 路径同构，实测可达）；
     * 其余相对值返回空串，靠 pic() 补查。
     */
    private static String kwImg(String value) {
        if (value == null) return "";
        String img = value.trim();
        if (img.isEmpty() || "null".equals(img) || "NO_PIC".equals(img)) return "";
        if (img.startsWith("http://") || img.startsWith("https://") || img.startsWith("//")) return img;
        int slash = img.indexOf('/');
        if (slash > 0 && img.substring(0, slash).matches("\\d+")
                && (img.endsWith(".jpg") || img.endsWith(".png"))) {
            return "https://img1.kuwo.cn/star/albumcover/500" + img.substring(slash);
        }
        return "";
    }

    private static List<LxSong> normalizeSongs(List<LxSong> list) {
        if (list == null) return new ArrayList<>();
        for (LxSong song : list) {
            if (song != null) song.img = normalizeImgUrl(song.img);
        }
        return list;
    }

    private static List<LxPlaylist> normalizePlaylists(List<LxPlaylist> list) {
        if (list == null) return new ArrayList<>();
        for (LxPlaylist playlist : list) {
            if (playlist != null) playlist.img = normalizeImgUrl(playlist.img);
        }
        return list;
    }

    /** 专辑搜索结果（searchAlbum 返回，albumDetail 入参）。id 为平台专辑 id/mid。 */
    public static class Album {
        public String id = "";
        public String name = "";
        public String singer = "";
        public String img = "";
        public String source = "";
        /** 歌曲数，未知为 0 */
        public int total;
        public String desc = "";

        @Override
        public String toString() {
            return name + (singer.isEmpty() ? "" : " - " + singer);
        }
    }

    /** 歌手搜索结果（searchSinger 返回，singerSongs 入参）。id 为平台歌手 id/mid。 */
    public static class Singer {
        public String id = "";
        public String name = "";
        public String img = "";
        public String source = "";
        public String desc = "";
        /** 歌曲数/专辑数，未知为 0 */
        public int songCount;
        public int albumCount;

        @Override
        public String toString() {
            return name;
        }
    }

    /** 完整歌词：原文/翻译/罗马音（tx QRC 三路，其它平台只有 lyric）。均为 LRC 文本。 */
    public static class Lyric {
        public String lyric = "";
        public String tlyric = "";
        public String rlyric = "";
    }

    /** 热搜词（官方各平台 hotSearch.js），五平台均支持。 */
    public static List<String> hotSearch(String source) throws Exception {
        if ("kw".equals(source)) return hotSearchKw();
        if ("kg".equals(source)) return hotSearchKg();
        if ("tx".equals(source)) return hotSearchTx();
        if ("wy".equals(source)) return hotSearchWy();
        if ("mg".equals(source)) return hotSearchMg();
        return new ArrayList<>();
    }

    /** 搜索建议词（官方各平台 tipSearch.js），五平台均支持；keyword 为空返回空表。 */
    public static List<String> tipSearch(String source, String keyword) throws Exception {
        if (keyword == null || keyword.trim().isEmpty()) return new ArrayList<>();
        if ("kw".equals(source)) return tipSearchKw(keyword);
        if ("kg".equals(source)) return tipSearchKg(keyword);
        if ("tx".equals(source)) return tipSearchTx(keyword);
        if ("wy".equals(source)) return tipSearchWy(keyword);
        if ("mg".equals(source)) return tipSearchMg(keyword);
        return new ArrayList<>();
    }

    /** 专辑搜索分类。page 从 1 开始。 */
    public static List<Album> searchAlbum(String source, String keyword, int page, int limit) throws Exception {
        if (page < 1) page = 1;
        if (limit < 1) limit = 30;
        List<Album> list;
        if ("kw".equals(source)) list = searchAlbumKw(keyword, page, limit);
        else if ("kg".equals(source)) list = searchAlbumKg(keyword, page, limit);
        else if ("tx".equals(source)) list = searchAlbumTx(keyword, page, limit);
        else if ("wy".equals(source)) list = searchAlbumWy(keyword, page, limit);
        else if ("mg".equals(source)) list = searchAlbumMg(keyword, page, limit);
        else return new ArrayList<>();
        for (Album album : list) album.img = normalizeImgUrl(album.img);
        return list;
    }

    /** 歌手搜索分类。page 从 1 开始。 */
    public static List<Singer> searchSinger(String source, String keyword, int page, int limit) throws Exception {
        if (page < 1) page = 1;
        if (limit < 1) limit = 30;
        List<Singer> list;
        if ("kw".equals(source)) list = searchSingerKw(keyword, page, limit);
        else if ("kg".equals(source)) list = searchSingerKg(keyword, page, limit);
        else if ("tx".equals(source)) list = searchSingerTx(keyword, page, limit);
        else if ("wy".equals(source)) list = searchSingerWy(keyword, page, limit);
        else if ("mg".equals(source)) list = searchSingerMg(keyword, page, limit);
        else return new ArrayList<>();
        for (Singer singer : list) singer.img = normalizeImgUrl(singer.img);
        return list;
    }

    /**
     * 歌单搜索分类（官方各平台 songList.search）。page 从 1 开始；
     * 返回 id 原样传给 songListDetail（kw 为纯 playlistid、kg 为 id_ 前缀形式）。
     * 五平台均有官方接口；未知平台返回空表。
     */
    public static List<LxPlaylist> searchSongList(String source, String keyword,
                                                  int page, int limit) throws Exception {
        if (page < 1) page = 1;
        if (limit < 1) limit = 30;
        List<LxPlaylist> list;
        if ("kw".equals(source)) list = searchSongListKw(keyword, page, limit);
        else if ("kg".equals(source)) list = searchSongListKg(keyword, page, limit);
        else if ("tx".equals(source)) list = searchSongListTx(keyword, page, limit);
        else if ("wy".equals(source)) list = searchSongListWy(keyword, page, limit);
        else if ("mg".equals(source)) list = searchSongListMg(keyword, page, limit);
        else return new ArrayList<>();
        return normalizePlaylists(list);
    }

    /** 专辑内歌曲（尽量一次取全）。 */
    public static List<LxSong> albumDetail(Album album) throws Exception {
        if (album == null) return new ArrayList<>();
        return albumDetail(album.source, album.id);
    }

    /** 专辑内歌曲。id 用 searchAlbum 返回的 Album.id（或歌曲的 albumId）。 */
    public static List<LxSong> albumDetail(String source, String albumId) throws Exception {
        if (albumId == null || albumId.isEmpty()) return new ArrayList<>();
        List<LxSong> list;
        if ("kw".equals(source)) list = albumDetailKw(albumId);
        else if ("kg".equals(source)) list = albumDetailKg(albumId);
        else if ("tx".equals(source)) list = albumDetailTx(albumId);
        else if ("wy".equals(source)) list = albumDetailWy(albumId);
        else if ("mg".equals(source)) list = albumDetailMg(albumId);
        else return new ArrayList<>();
        return normalizeSongs(list);
    }

    /**
     * 歌手歌曲。优先用 Singer 模型版：tx/mg 无公开的按歌手 id 取歌接口，
     * 需要歌手名走搜索兜底；只有 id 时这两平台返回空表。
     */
    public static List<LxSong> singerSongs(Singer singer, int page, int limit) throws Exception {
        if (singer == null) return new ArrayList<>();
        if (page < 1) page = 1;
        if (limit < 1) limit = 30;
        if ("tx".equals(singer.source) || "mg".equals(singer.source)) {
            return search(singer.source, singer.name, page, limit);
        }
        return singerSongs(singer.source, singer.id, page, limit);
    }

    /** 歌手歌曲（kw/kg/wy 按歌手 id；tx/mg 请用 Singer 模型版）。page 从 1 开始。 */
    public static List<LxSong> singerSongs(String source, String singerId, int page, int limit) throws Exception {
        if (singerId == null || singerId.isEmpty()) return new ArrayList<>();
        if (page < 1) page = 1;
        if (limit < 1) limit = 30;
        List<LxSong> list;
        if ("kw".equals(source)) list = singerSongsKw(singerId, page, limit);
        else if ("kg".equals(source)) list = singerSongsKg(singerId, page, limit);
        else if ("wy".equals(source)) list = singerSongsWy(singerId, page, limit);
        else return new ArrayList<>();
        return normalizeSongs(list);
    }

    /** 完整歌词（原文+翻译+罗马音）。tx 走 QRC 解密，其它平台只有原文。 */
    public static Lyric lyricFull(LxSong song) throws Exception {
        Lyric result = new Lyric();
        if (song == null || song.source == null) return result;
        if ("tx".equals(song.source)) {
            Lyric qrc = lyricTxQrc(song);
            if (qrc != null && !qrc.lyric.isEmpty()) return qrc;
            result.lyric = lyricTxLegacy(song);
            return result;
        }
        result.lyric = lyric(song);
        return result;
    }

    // ================= 搜索 =================

    // 官方 kw/musicSearch.js
    private static List<LxSong> searchKw(String keyword, int page, int limit) throws Exception {
        String url = "http://search.kuwo.cn/r.s?client=kt&all=" + enc(keyword)
                + "&pn=" + (page - 1) + "&rn=" + limit
                + "&uid=794762570&ver=kwplayer_ar_9.2.2.1&vipver=1&show_copyright_off=1&newver=1"
                + "&ft=music&cluster=0&strategy=2012&encoding=utf8&rformat=json&vermerge=1&mobi=1&issubtitle=1";
        JsonObject root = parseObj(get(url, headers("User-Agent", UA_MOBILE)));
        List<LxSong> list = new ArrayList<>();
        for (JsonElement el : arr(root, "abslist")) {
            JsonObject info = obj(el);
            if (info == null) continue;
            LxSong song = newSong("kw");
            song.name = decodeName(str(info, "SONGNAME"));
            song.singer = decodeName(str(info, "ARTIST")).replace("&", "、");
            song.albumName = decodeName(str(info, "ALBUM"));
            song.albumId = str(info, "ALBUMID");
            song.songmid = str(info, "MUSICRID").replace("MUSIC_", "");
            song.duration = parseInt(str(info, "DURATION"));
            // 搜索项带 web_albumpic_short 专辑封面短路径，直接拼 500 图，
            // 不再等播放页 pic 补查（官方 img=null 是其界面逐首补查的取舍）
            song.img = kwImg(str(info, "web_albumpic_short"));
            if (song.img.isEmpty()) song.img = kwImg(str(info, "hts_MVPIC"));
            song.types = kwTypes(str(info, "N_MINFO"));
            list.add(song);
        }
        return list;
    }

    // 官方 kg/musicSearch.js
    private static List<LxSong> searchKg(String keyword, int page, int limit) throws Exception {
        String url = "https://songsearch.kugou.com/song_search_v2?keyword=" + enc(keyword)
                + "&page=" + page + "&pagesize=" + limit
                + "&userid=0&clientver=&platform=WebFilter&filter=2&iscorrection=1&privilege_filter=0&area_code=1";
        JsonObject root = parseObj(get(url, headers("User-Agent", UA_PC, "Referer", "https://www.kugou.com/")));
        List<LxSong> list = new ArrayList<>();
        JsonObject data = obj(root, "data");
        Set<String> ids = new HashSet<>();
        for (JsonElement el : arr(data, "lists")) {
            JsonObject item = obj(el);
            if (item == null) continue;
            addKgSearch(list, ids, item);
            for (JsonElement child : arr(item, "Grp")) {
                JsonObject c = obj(child);
                if (c != null) addKgSearch(list, ids, c);
            }
        }
        return list;
    }

    private static void addKgSearch(List<LxSong> list, Set<String> ids, JsonObject info) {
        String key = str(info, "Audioid") + str(info, "FileHash");
        if (!ids.add(key)) return;
        LxSong song = newSong("kg");
        String suffix = str(info, "Suffix");
        song.name = decodeName(str(info, "OriSongName") + (suffix.isEmpty() ? "" : " " + suffix));
        song.singer = decodeName(joinNames(arr(info, "Singers"), "name"));
        song.albumName = decodeName(str(info, "AlbumName"));
        song.albumId = str(info, "AlbumID");
        song.songmid = str(info, "Audioid");
        song.hash = str(info, "FileHash");
        // 搜索结果项带 Image（{size} 占位，出口归一化换 200）；无则靠 pic() 补
        song.img = firstStr(info, "Image", "imgurl", "img");
        song.duration = parseInt(str(info, "Duration"));
        // 官方 kg/musicSearch.js：各音质独立 hash，取链必须按音质取
        song.putHash("128k", str(info, "FileHash"));
        song.putHash("320k", str(info, "HQFileHash"));
        song.putHash("flac", str(info, "SQFileHash"));
        song.putHash("flac24bit", str(info, "ResFileHash"));
        List<String> types = new ArrayList<>();
        if (lng(info, "FileSize") != 0) types.add("128k");
        if (lng(info, "HQFileSize") != 0) types.add("320k");
        if (lng(info, "SQFileSize") != 0) types.add("flac");
        if (lng(info, "ResFileSize") != 0) types.add("flac24bit");
        song.types = joinTypes(types);
        list.add(song);
    }

    // 官方 tx/musicSearch.js + tx/utils zzcSign
    private static List<LxSong> searchTx(String keyword, int page, int limit) throws Exception {
        JsonObject bodyObj = txSearchBody(keyword, page, limit, 0);
        JsonObject songObj = obj(bodyObj, "song");
        return txSongs(arr(songObj, "list"));
    }

    /**
     * QQ 搜索原始 body（search_type：0 单曲 / 1 歌手 / 2 专辑 / 3 歌单），
     * 返回 data.body，内含 song/singer/album 等分类对象（各带 list）。
     */
    private static JsonObject txSearchBody(String keyword, int page, int limit, int searchType) throws Exception {
        JsonObject comm = new JsonObject();
        comm.addProperty("_channelid", "0");
        comm.addProperty("_os_version", "6.2.9200-2");
        comm.addProperty("ct", "19");
        comm.addProperty("cv", "2151");
        comm.addProperty("guid", "1F70E520B2EAA7D25E11760783C53CA9");
        comm.addProperty("patch", "118");
        comm.addProperty("psrf_access_token_expiresAt", 0);
        comm.addProperty("psrf_qqaccess_token", "");
        comm.addProperty("psrf_qqopenid", "");
        comm.addProperty("psrf_qqunionid", "");
        comm.addProperty("tmeAppID", "qqmusic");
        comm.addProperty("tmeLoginType", 0);
        comm.addProperty("uin", "0");
        comm.addProperty("wid", "7223299733393904640");
        JsonObject param = new JsonObject();
        param.addProperty("grp", 1);
        param.addProperty("num_per_page", limit);
        param.addProperty("page_num", page);
        param.addProperty("query", keyword);
        param.addProperty("remoteplace", "txt.newclient.top");
        param.addProperty("search_type", searchType);
        param.addProperty("searchid", txSearchId());
        JsonObject req = new JsonObject();
        req.addProperty("module", "music.search.SearchCgiService");
        req.addProperty("method", "DoSearchForQQMusicDesktop");
        req.add("param", param);
        JsonObject data = new JsonObject();
        data.add("comm", comm);
        data.add("music.search.SearchCgiService", req);
        String body = data.toString();
        String url = "https://u.y.qq.com/cgi-bin/musics.fcg?sign=" + zzcSign(body);
        JsonObject root = parseObj(postJson(url, headers("User-Agent", "QQMusic 14090508(android 12)"), body));
        JsonObject service = obj(root, "music.search.SearchCgiService");
        if (service == null) service = obj(root, "req");
        JsonObject dataObj = obj(service, "data");
        JsonObject bodyObj = obj(dataObj, "body");
        return bodyObj == null ? new JsonObject() : bodyObj;
    }

    private static String txSearchId() {
        StringBuilder sb = new StringBuilder();
        String hex = "0123456789ABCDEF";
        for (int i = 0; i < 32; i++) sb.append(hex.charAt(RANDOM.nextInt(16)));
        sb.append(String.format("%05d", RANDOM.nextInt(100000)));
        return sb.toString();
    }

    /** QQ 歌曲列表通用解析（搜索/歌单详情/排行榜字段一致）。 */
    private static List<LxSong> txSongs(JsonArray rawList) {
        List<LxSong> list = new ArrayList<>();
        if (rawList == null) return list;
        for (JsonElement el : rawList) {
            JsonObject item = obj(el);
            if (item == null) continue;
            JsonObject file = obj(item, "file");
            if (file == null || str(file, "media_mid").isEmpty()) continue;
            LxSong song = newSong("tx");
            song.name = str(item, "title");
            song.singer = joinNames(arr(item, "singer"), "name");
            JsonObject album = obj(item, "album");
            song.albumName = album == null ? "" : str(album, "name");
            song.albumId = album == null ? "" : str(album, "mid");
            song.songmid = str(item, "mid");
            song.duration = parseInt(str(item, "interval"));
            String singerMid = "";
            JsonArray singers = arr(item, "singer");
            if (singers != null && singers.size() > 0 && obj(singers.get(0)) != null) {
                singerMid = str(obj(singers.get(0)), "mid");
            }
            song.img = txImg(song.albumName.isEmpty() || "空".equals(song.albumName) ? "" : song.albumId, singerMid);
            List<String> types = new ArrayList<>();
            if (lng(file, "size_128mp3") != 0) types.add("128k");
            if (lng(file, "size_320mp3") != 0) types.add("320k");
            if (lng(file, "size_flac") != 0) types.add("flac");
            if (lng(file, "size_hires") != 0) types.add("flac24bit");
            song.types = joinTypes(types);
            list.add(song);
        }
        return list;
    }

    private static String txImg(String albumMid, String singerMid) {
        if (albumMid != null && !albumMid.isEmpty()) {
            return "https://y.gtimg.cn/music/photo_new/T002R500x500M000" + albumMid + ".jpg";
        }
        if (singerMid != null && !singerMid.isEmpty()) {
            return "https://y.gtimg.cn/music/photo_new/T001R500x500M000" + singerMid + ".jpg";
        }
        return "";
    }

    // 官方 wy/musicSearch.js（eapi 新接口，失败时回退官方注释里的 cloudsearch 旧接口）
    private static List<LxSong> searchWy(String keyword, int page, int limit) throws Exception {
        JsonObject param = new JsonObject();
        param.addProperty("keyword", keyword);
        param.addProperty("needCorrect", "1");
        param.addProperty("channel", "typing");
        param.addProperty("offset", limit * (page - 1));
        param.addProperty("scene", "normal");
        param.addProperty("total", page == 1);
        param.addProperty("limit", limit);
        try {
            JsonObject root = wyEapi("/api/search/song/list/page", param);
            if (parseInt(str(root, "code")) == 200) {
                JsonObject data = obj(root, "data");
                List<LxSong> list = new ArrayList<>();
                for (JsonElement el : arr(data, "resources")) {
                    JsonObject base = obj(obj(el), "baseInfo");
                    JsonObject item = obj(base, "simpleSongData");
                    if (item != null) list.add(wySong(item, obj(item, "privilege")));
                }
                if (!list.isEmpty()) return list;
            }
        } catch (Exception ignored) {
            // 走下面的 cloudsearch 回退
        }
        JsonObject param2 = new JsonObject();
        param2.addProperty("s", keyword);
        param2.addProperty("type", 1);
        param2.addProperty("limit", limit);
        param2.addProperty("total", page == 1);
        param2.addProperty("offset", limit * (page - 1));
        JsonObject root = wyEapi("/api/cloudsearch/pc", param2);
        JsonObject result = obj(root, "result");
        List<LxSong> list = new ArrayList<>();
        for (JsonElement el : arr(result, "songs")) {
            JsonObject item = obj(el);
            if (item != null) list.add(wySong(item, obj(item, "privilege")));
        }
        return list;
    }

    /** 网易歌曲通用解析（搜索/歌单详情/歌曲详情字段一致）。 */
    private static LxSong wySong(JsonObject item, JsonObject privilege) {
        LxSong song = newSong("wy");
        song.name = str(item, "name");
        JsonObject pc = obj(item, "pc");
        JsonObject al = obj(item, "al");
        if (pc != null) {
            song.singer = str(pc, "ar");
            if (!str(pc, "sn").isEmpty()) song.name = str(pc, "sn");
            song.albumName = str(pc, "alb");
        } else {
            song.singer = joinNames(arr(item, "ar"), "name");
            song.albumName = al == null ? "" : str(al, "name");
        }
        song.albumId = al == null ? "" : str(al, "id");
        song.songmid = str(item, "id");
        song.duration = (int) (lng(item, "dt") / 1000);
        song.img = al == null ? "" : str(al, "picUrl");
        List<String> types = new ArrayList<>();
        if (privilege != null) {
            long maxbr = lng(privilege, "maxbr");
            if ("hires".equals(str(privilege, "maxBrLevel"))) types.add("flac24bit");
            if (maxbr >= 999000) types.add("flac");
            if (maxbr >= 320000) types.add("320k");
            if (maxbr >= 128000) types.add("128k");
            // types 按 128k->flac24bit 升序排列
            List<String> sorted = new ArrayList<>();
            for (String t : new String[]{"128k", "320k", "flac", "flac24bit"}) {
                if (types.contains(t)) sorted.add(t);
            }
            types = sorted;
        }
        song.types = joinTypes(types);
        return song;
    }

    // 官方 mg/musicSearch.js（MD5 签名）
    private static List<LxSong> searchMg(String keyword, int page, int limit) throws Exception {
        JsonObject root = mgSearchRaw(keyword, page, limit,
                "{\"song\":1,\"album\":0,\"singer\":0,\"tagSong\":1,\"mvSong\":0,\"bestShow\":1,\"songlist\":0,\"lyricSong\":0}");
        if (!"000000".equals(str(root, "code"))) throw new Exception("mg search failed: " + str(root, "info"));
        JsonObject data = obj(root, "songResultData");
        List<LxSong> list = new ArrayList<>();
        Set<String> ids = new HashSet<>();
        for (JsonElement group : arr(data, "resultList")) {
            if (group == null || !group.isJsonArray()) continue;
            for (JsonElement el : group.getAsJsonArray()) {
                JsonObject item = obj(el);
                if (item == null) continue;
                LxSong song = mgSongSearch(item);
                if (song == null || !ids.add(str(item, "copyrightId"))) continue;
                list.add(song);
            }
        }
        return list;
    }

    private static JsonObject mgSearchRaw(String keyword, int page, int limit, String searchSwitch) throws Exception {
        String time = String.valueOf(System.currentTimeMillis());
        String deviceId = "963B7AA0D21511ED807EE5846EC87D20";
        String sign = md5(keyword + "6cdc72a439cef99a3418d2a78aa28c73"
                + "yyapp2d16148780a1dcc7408e06336b98cfd50" + deviceId + time);
        String url = "https://jadeite.migu.cn/music_search/v3/search/searchAll?isCorrect=0&isCopyright=1"
                + "&searchSwitch=" + enc(searchSwitch)
                + "&pageSize=" + limit + "&text=" + enc(keyword) + "&pageNo=" + page + "&sort=0&sid=USS";
        Map<String, String> h = headers(
                "uiVersion", "A_music_3.6.1",
                "deviceId", deviceId,
                "timestamp", time,
                "sign", sign,
                "channel", "0146921",
                "User-Agent", "Mozilla/5.0 (Linux; U; Android 11.0.0; zh-cn; MI 11 Build/OPR1.170623.032) AppleWebKit/534.30 (KHTML, like Gecko) Version/4.0 Mobile Safari/534.30");
        return parseObj(get(url, h));
    }

    /** 咪咕搜索结果项解析。 */
    private static LxSong mgSongSearch(JsonObject item) {
        if (str(item, "songId").isEmpty() || str(item, "copyrightId").isEmpty()) return null;
        LxSong song = newSong("mg");
        song.name = str(item, "name");
        song.singer = joinNames(arr(item, "singerList"), "name");
        song.albumName = str(item, "album");
        song.albumId = str(item, "albumId");
        song.songmid = str(item, "songId");
        song.duration = parseInt(str(item, "duration"));
        song.img = mgImg(str(item, "img3"), str(item, "img2"), str(item, "img1"));
        song.types = mgTypes(arr(item, "audioFormats"));
        return song;
    }

    private static String mgImg(String... candidates) {
        for (String img : candidates) {
            if (img != null && !img.trim().isEmpty()) {
                String value = img.trim();
                if (value.startsWith("http")) return value;
                if (value.startsWith("//")) return "https:" + value;
                return "https://d.musicapp.migu.cn" + (value.startsWith("/") ? value : "/" + value);
            }
        }
        return "";
    }

    private static String mgTypes(JsonArray formats) {
        List<String> types = new ArrayList<>();
        if (formats != null) {
            for (JsonElement el : formats) {
                JsonObject f = obj(el);
                if (f == null) continue;
                String t = str(f, "formatType");
                if ("PQ".equals(t)) types.add("128k");
                else if ("HQ".equals(t)) types.add("320k");
                else if ("SQ".equals(t)) types.add("flac");
                else if ("ZQ".equals(t) || "ZQ24".equals(t)) types.add("flac24bit");
            }
        }
        List<String> sorted = new ArrayList<>();
        for (String t : new String[]{"128k", "320k", "flac", "flac24bit"}) {
            if (types.contains(t)) sorted.add(t);
        }
        return joinTypes(sorted);
    }

    // ================= 歌单广场 =================

    /** 分类收集器：扁平 tags（带 group）+ hotTags + 官方分组 groups，统一组装结果。 */
    private static class TagCollector {
        final String source;
        final JSONArray tags = new JSONArray();
        final JSONArray hotTags = new JSONArray();
        final LinkedHashMap<String, JSONArray> groups = new LinkedHashMap<>();

        TagCollector(String source) {
            this.source = source;
        }

        void add(String id, String name, String group) throws Exception {
            if (id == null || id.isEmpty() || name == null || name.isEmpty()) return;
            JSONObject item = new JSONObject();
            item.put("id", id);
            item.put("name", name);
            item.put("group", group == null ? "" : group);
            item.put("source", source);
            tags.put(item);
            String g = group == null ? "" : group;
            JSONArray list = groups.get(g);
            if (list == null) {
                list = new JSONArray();
                groups.put(g, list);
            }
            list.put(item);
        }

        void addHot(String id, String name) throws Exception {
            if (id == null || id.isEmpty() || name == null || name.isEmpty()) return;
            JSONObject item = new JSONObject();
            item.put("id", id);
            item.put("name", name);
            item.put("source", source);
            hotTags.put(item);
        }

        JSONObject build() throws Exception {
            JSONObject result = new JSONObject();
            result.put("source", source);
            result.put("tags", tags);
            result.put("hotTags", hotTags);
            result.put("hotTag", hotTags);
            JSONArray groupArr = new JSONArray();
            for (Map.Entry<String, JSONArray> e : groups.entrySet()) {
                JSONObject g = new JSONObject();
                g.put("name", e.getKey());
                g.put("list", e.getValue());
                groupArr.put(g);
            }
            result.put("groups", groupArr);
            result.put("sorts", songListSortList(source));
            result.put("defaultSortId", defaultSortId(source));
            return result;
        }
    }

    private interface JsonCall {
        JsonObject run() throws Exception;
    }

    /** 官方 tryNum 重试：业务 code 不符时最多请求 3 次，仍不符抛 Exception（既有列表原不校验 code）。 */
    private static JsonObject retryCode(JsonCall call, String key, String ok, String what) throws Exception {
        JsonObject root = null;
        for (int i = 0; i < 3; i++) {
            root = call.run();
            if (ok.equals(str(root, key))) return root;
        }
        throw new Exception(what + "失败（" + key + "=" + str(root, key) + "）");
    }

    // ---- kw 酷我：官方 kw/songList.js getTag/getHotTag/getList，sortList 最新 new/最热 hot ----

    private static JSONObject songListTagsKw() throws Exception {
        TagCollector collector = new TagCollector("kw");
        String tagsUrl = "http://wapi.kuwo.cn/api/pc/classify/playlist/getTagList?cmd=rcm_keyword_playlist&user=0&prod=kwplayer_pc_9.0.5.0&vipver=9.0.5.0&source=kwplayer_pc_9.0.5.0&loginUid=0&loginSid=0&appUid=76039576";
        JsonObject root = retryCode(() -> parseObj(get(tagsUrl, headers("User-Agent", UA_MOBILE))),
                "code", "200", "酷我歌单分类");
        for (JsonElement el : arr(root, "data")) {
            JsonObject type = obj(el);
            if (type == null) continue;
            for (JsonElement sub : arr(type, "data")) {
                JsonObject item = obj(sub);
                if (item == null) continue;
                collector.add(str(item, "id") + "-" + str(item, "digest"),
                        decodeName(str(item, "name")), decodeName(str(type, "name")));
            }
        }
        try {
            String hotUrl = "http://wapi.kuwo.cn/api/pc/classify/playlist/getRcmTagList?loginUid=0&loginSid=0&appUid=76039576";
            JsonObject hotRoot = retryCode(() -> parseObj(get(hotUrl, headers("User-Agent", UA_MOBILE))),
                    "code", "200", "酷我热门标签");
            JsonArray data = arr(hotRoot, "data");
            JsonObject first = data.size() > 0 ? obj(data.get(0)) : null;
            for (JsonElement el : arr(first, "data")) {
                JsonObject item = obj(el);
                if (item == null) continue;
                collector.addHot(str(item, "id") + "-" + str(item, "digest"), decodeName(str(item, "name")));
            }
        } catch (Exception ignored) {
            // 热门标签降级为空，不拖垮全部分类
        }
        return collector.build();
    }

    // 官方 kw getList：无标签 order=sortId；标签 id-digest 中 digest=10000 走 getTagPlayList、
    // digest=43（专区）走 er.s 且无分页（官方 total/limit 固定 1000，page 不生效）；选分类后排序不生效
    private static List<LxPlaylist> songListsKw(String tagId, String sortId, int page) throws Exception {
        if (tagId.isEmpty()) {
            String url = "http://wapi.kuwo.cn/api/pc/classify/playlist/getRcmPlayList?loginUid=0&loginSid=0&appUid=76039576&&pn="
                    + page + "&rn=36&order=" + sortId;
            JsonObject root = retryCode(() -> parseObj(get(url, headers("User-Agent", UA_MOBILE))),
                    "code", "200", "酷我歌单");
            return kwPlaylists(arr(obj(root, "data"), "data"));
        }
        int dash = tagId.lastIndexOf('-');
        String id = dash > 0 ? tagId.substring(0, dash) : tagId;
        String type = dash > 0 ? tagId.substring(dash + 1) : "10000";
        if ("10000".equals(type)) {
            String url = "http://wapi.kuwo.cn/api/pc/classify/playlist/getTagPlayList?loginUid=0&loginSid=0&appUid=76039576&pn="
                    + page + "&id=" + enc(id) + "&rn=36";
            JsonObject root = retryCode(() -> parseObj(get(url, headers("User-Agent", UA_MOBILE))),
                    "code", "200", "酷我分类歌单");
            return kwPlaylists(arr(obj(root, "data"), "data"));
        }
        if ("43".equals(type)) {
            String url = "http://mobileinterfaces.kuwo.cn/er.s?type=get_pc_qz_data&f=web&id=" + enc(id) + "&prod=pc";
            String body = "";
            for (int i = 0; i < 3 && (body == null || body.trim().isEmpty() || "[]".equals(body.trim())); i++) {
                body = get(url, headers("User-Agent", UA_MOBILE));
            }
            return kwPlaylists43(body);
        }
        throw new Exception("酷我分类类型不支持: " + type);
    }

    // 官方 kw filterList
    private static List<LxPlaylist> kwPlaylists(JsonArray raw) {
        List<LxPlaylist> list = new ArrayList<>();
        if (raw == null) return list;
        for (JsonElement el : raw) {
            JsonObject item = obj(el);
            if (item == null) continue;
            LxPlaylist p = newPlaylist("kw");
            p.id = "digest-" + str(item, "digest") + "__" + str(item, "id");
            p.name = decodeName(str(item, "name"));
            p.img = str(item, "img");
            p.desc = decodeName(str(item, "desc"));
            p.total = parseInt(str(item, "total"));
            p.playCount = formatPlayCount(lng(item, "listencnt"));
            list.add(p);
        }
        return list;
    }

    // 官方 kw filterList2（专区数组）；官方还收 album，本壳歌单详情不支持 digest-13 专辑，故只收 songlist/list
    private static List<LxPlaylist> kwPlaylists43(String body) {
        List<LxPlaylist> list = new ArrayList<>();
        if (body == null || body.trim().isEmpty()) return list;
        JsonElement root = JsonParser.parseString(body.trim());
        if (root == null || !root.isJsonArray()) return list;
        for (JsonElement sectionEl : root.getAsJsonArray()) {
            JsonObject section = obj(sectionEl);
            if (section == null) continue;
            for (JsonElement el : arr(section, "list")) {
                JsonObject item = obj(el);
                if (item == null) continue;
                String type = str(item, "type");
                if (!"songlist".equals(type) && !"list".equals(type)) continue;
                LxPlaylist p = newPlaylist("kw");
                p.id = "digest-" + str(item, "digest") + "__" + str(item, "id");
                p.name = decodeName(str(item, "name"));
                p.img = str(item, "img");
                p.desc = decodeName(str(item, "desc"));
                p.total = parseInt(str(item, "total"));
                long listen = lng(item, "listencnt");
                p.playCount = listen > 0 ? formatPlayCount(listen) : str(item, "play_count");
                list.add(p);
            }
        }
        return list;
    }

    // ---- kg 酷狗：官方 kg/songList.js getTags/getSongList，sortList 5推荐/6最热/7最新/3热藏/8飙升 ----

    private static JSONObject songListTagsKg() throws Exception {
        TagCollector collector = new TagCollector("kg");
        String url = "http://www2.kugou.kugou.com/yueku/v9/special/getSpecial?is_smarty=1&";
        JsonObject root = retryCode(() -> parseObj(get(url, headers("User-Agent", UA_PC))),
                "status", "1", "酷狗歌单分类");
        JsonObject data = obj(root, "data");
        JsonObject tagids = obj(data, "tagids");
        if (tagids != null) {
            for (Map.Entry<String, JsonElement> entry : tagids.entrySet()) {
                JsonObject group = obj(entry.getValue());
                for (JsonElement el : arr(group, "data")) {
                    JsonObject item = obj(el);
                    if (item == null) continue;
                    collector.add(str(item, "id"), decodeName(str(item, "name")), entry.getKey());
                }
            }
        }
        JsonObject hotTag = obj(data, "hotTag");
        if (hotTag != null && "1".equals(str(hotTag, "status"))) {
            JsonObject hotData = obj(hotTag, "data");
            if (hotData != null) {
                for (Map.Entry<String, JsonElement> entry : hotData.entrySet()) {
                    JsonObject item = obj(entry.getValue());
                    if (item == null) continue;
                    collector.addHot(str(item, "special_id"), decodeName(str(item, "special_name")));
                }
            }
        }
        return collector.build();
    }

    // 官方 kg getSongList：t=sortId、c=tagId 可叠加。官方 getList 在无分类/第1页/推荐时还会
    // 前置 guess_special_recommend 推荐列表，既有广场未做此事，为保持旧方法行为一致此处不前置
    private static List<LxPlaylist> songListsKg(String tagId, String sortId, int page) throws Exception {
        String url = "http://www2.kugou.kugou.com/yueku/v9/special/getSpecial?is_ajax=1&cdn=cdn&t="
                + sortId + "&c=" + enc(tagId) + "&p=" + page;
        JsonObject root = retryCode(() -> parseObj(get(url, headers("User-Agent", UA_PC))),
                "status", "1", "酷狗歌单");
        List<LxPlaylist> list = new ArrayList<>();
        for (JsonElement el : arr(root, "special_db")) {
            JsonObject item = obj(el);
            if (item == null) continue;
            LxPlaylist p = newPlaylist("kg");
            p.id = "id_" + str(item, "specialid");
            p.name = decodeName(str(item, "specialname"));
            p.img = str(item, "img");
            if (p.img.isEmpty()) p.img = str(item, "imgurl");
            p.img = p.img.replace("{size}", "240");
            p.desc = decodeName(str(item, "intro"));
            p.total = parseInt(str(item, "songcount"));
            p.playCount = str(item, "total_play_count");
            if (p.playCount.isEmpty()) p.playCount = formatPlayCount(lng(item, "play_count"));
            list.add(p);
        }
        return list;
    }

    // ---- tx QQ：官方 tx/songList.js getTag/getHotTag/getList，sortList -1推荐/3最热/2最新 ----

    private static JSONObject songListTagsTx() throws Exception {
        TagCollector collector = new TagCollector("tx");
        String tagsUrl = "https://u.y.qq.com/cgi-bin/musicu.fcg?loginUin=0&hostUin=0&format=json&inCharset=utf-8&outCharset=utf-8&notice=0&platform=wk_v15.json&needNewCode=0&data=%7B%22tags%22%3A%7B%22method%22%3A%22get_all_categories%22%2C%22param%22%3A%7B%22qq%22%3A%22%22%7D%2C%22module%22%3A%22playlist.PlaylistAllCategoriesServer%22%7D%7D";
        JsonObject root = retryCode(() -> parseObj(get(tagsUrl, headers("User-Agent", UA_PC))),
                "code", "0", "QQ歌单分类");
        JsonObject data = obj(obj(root, "tags"), "data");
        for (JsonElement el : arr(data, "v_group")) {
            JsonObject group = obj(el);
            if (group == null) continue;
            for (JsonElement sub : arr(group, "v_item")) {
                JsonObject item = obj(sub);
                if (item == null) continue;
                collector.add(str(item, "id"), decodeName(str(item, "name")),
                        decodeName(str(group, "group_name")));
            }
        }
        try {
            // 官方 getHotTag：抓 category_playlist.html 里的 js_tag_item
            String html = get("https://c.y.qq.com/node/pc/wk_v15/category_playlist.html",
                    headers("User-Agent", UA_PC));
            Matcher m = Pattern.compile("class=\"c_bg_link js_tag_item\" data-id=\"(\\w+)\">(.+?)</a>")
                    .matcher(html == null ? "" : html);
            while (m.find()) {
                collector.addHot(m.group(1), decodeName(m.group(2).replaceAll("<[^>]+>", "")).trim());
            }
        } catch (Exception ignored) {
            // 热门标签降级为空，不拖垮全部分类
        }
        return collector.build();
    }

    // 官方 tx getList：无分类且 sort=-1 走推荐流；无分类 sort=3/2 时把 sortId 当分类 id；
    // 有分类时按分类取列表、排序不生效
    private static List<LxPlaylist> songListsTx(String tagId, String sortId, int page) throws Exception {
        if (tagId.isEmpty() && "-1".equals(sortId)) return songListsTxRecommend(page);
        String categoryId = tagId.isEmpty() ? sortId : tagId;
        int id;
        try {
            id = Integer.parseInt(categoryId);
        } catch (Exception e) {
            throw new Exception("QQ分类 id 不合法: " + categoryId);
        }
        JsonObject param = new JsonObject();
        param.addProperty("titleid", id);
        param.addProperty("caller", "0");
        param.addProperty("category_id", id);
        param.addProperty("size", 36);
        param.addProperty("page", page - 1);
        param.addProperty("use_page", 1);
        JsonObject playlist = new JsonObject();
        playlist.addProperty("method", "get_category_content");
        playlist.add("param", param);
        playlist.addProperty("module", "playlist.PlayListCategoryServer");
        JsonObject comm = new JsonObject();
        comm.addProperty("cv", 1602);
        comm.addProperty("ct", 20);
        JsonObject data = new JsonObject();
        data.add("comm", comm);
        data.add("playlist", playlist);
        String url = "https://u.y.qq.com/cgi-bin/musicu.fcg?loginUin=0&hostUin=0&format=json&inCharset=utf-8&outCharset=utf-8&notice=0&platform=wk_v15.json&needNewCode=0&data="
                + enc(data.toString());
        JsonObject root = retryCode(() -> parseObj(get(url, headers("User-Agent", UA_PC))),
                "code", "0", "QQ分类歌单");
        JsonObject content = obj(obj(obj(root, "playlist"), "data"), "content");
        List<LxPlaylist> list = new ArrayList<>();
        for (JsonElement el : arr(content, "v_item")) {
            JsonObject basic = obj(obj(el), "basic");
            if (basic == null) continue;
            LxPlaylist p = newPlaylist("tx");
            p.id = str(basic, "tid");
            p.name = decodeName(str(basic, "title"));
            JsonObject cover = obj(basic, "cover");
            p.img = cover == null ? "" : str(cover, "medium_url");
            if (p.img.isEmpty() && cover != null) p.img = str(cover, "default_url");
            p.desc = decodeName(str(basic, "desc")).replace("<br>", "\n");
            p.total = parseInt(str(basic, "song_cnt"));
            p.playCount = formatPlayCount(lng(basic, "play_cnt"));
            list.add(p);
        }
        return list;
    }

    // 官方 tx/songList.js getRecommendList
    private static List<LxPlaylist> songListsTxRecommend(int page) throws Exception {
        JsonObject feedReq = new JsonObject();
        feedReq.addProperty("From", (page - 1) * 36);
        feedReq.addProperty("Size", 36);
        JsonObject param = new JsonObject();
        param.addProperty("IsReqFeed", true);
        param.add("FeedReq", feedReq);
        JsonObject playlist = new JsonObject();
        playlist.addProperty("module", "music.playlist.PlaylistSquare");
        playlist.addProperty("method", "GetRecommendWhole");
        playlist.add("param", param);
        JsonObject comm = new JsonObject();
        comm.addProperty("cv", 1602);
        comm.addProperty("ct", 20);
        JsonObject data = new JsonObject();
        data.add("comm", comm);
        data.add("playlist", playlist);
        String url = "https://u.y.qq.com/cgi-bin/musicu.fcg?loginUin=0&hostUin=0&format=json&inCharset=utf-8&outCharset=utf-8&notice=0&platform=wk_v15.json&needNewCode=0&data="
                + enc(data.toString());
        JsonObject root = retryCode(() -> parseObj(get(url, headers("User-Agent", UA_PC))),
                "code", "0", "QQ推荐歌单");
        JsonObject feedRsp = obj(obj(obj(root, "playlist"), "data"), "FeedRsp");
        List<LxPlaylist> list = new ArrayList<>();
        for (JsonElement el : arr(feedRsp, "List")) {
            JsonObject basic = obj(obj(obj(el), "Playlist"), "basic");
            if (basic == null) continue;
            LxPlaylist p = newPlaylist("tx");
            p.id = str(basic, "tid");
            p.name = decodeName(str(basic, "title"));
            JsonObject cover = obj(basic, "cover");
            p.img = cover == null ? "" : str(cover, "medium_url");
            if (p.img.isEmpty() && cover != null) p.img = str(cover, "default_url");
            p.desc = decodeName(str(basic, "desc")).replace("<br>", "\n");
            p.total = parseInt(str(basic, "song_cnt"));
            p.playCount = formatPlayCount(lng(basic, "play_cnt"));
            list.add(p);
        }
        return list;
    }

    // ---- wy 网易：官方 wy/songList.js getTag/getHotTag/getList，sortList 只有最热 hot ----

    private static JSONObject songListTagsWy() throws Exception {
        TagCollector collector = new TagCollector("wy");
        JsonObject root = retryCode(
                () -> wyWeapi("https://music.163.com/weapi/playlist/catalogue", new JsonObject()),
                "code", "200", "网易歌单分类");
        JsonObject categories = obj(root, "categories");
        JsonArray sub = arr(root, "sub");
        if (categories != null) {
            // 官方 filterTagInfo：按 categories 分组，标签 id 即分类名（cat 参数）
            for (Map.Entry<String, JsonElement> entry : categories.entrySet()) {
                String groupName = entry.getValue().isJsonPrimitive()
                        ? entry.getValue().getAsString() : "";
                for (JsonElement el : sub) {
                    JsonObject item = obj(el);
                    if (item == null || !entry.getKey().equals(str(item, "category"))) continue;
                    collector.add(str(item, "name"), str(item, "name"), groupName);
                }
            }
        }
        try {
            JsonObject hotRoot = retryCode(
                    () -> wyWeapi("https://music.163.com/weapi/playlist/hottags", new JsonObject()),
                    "code", "200", "网易热门标签");
            for (JsonElement el : arr(hotRoot, "tags")) {
                JsonObject tag = obj(obj(el), "playlistTag");
                if (tag == null) continue;
                collector.addHot(str(tag, "name"), str(tag, "name"));
            }
        } catch (Exception ignored) {
            // 热门标签降级为空，不拖垮全部分类
        }
        return collector.build();
    }

    // 官方 wy getList（weapi）：cat=分类名（空=全部）、order=sortId；官方 sortList 只有 hot，
    // new 已被官方注释且实测返回空列表，normalizeSortId 已把非法排序归一化为 hot
    private static List<LxPlaylist> songListsWy(String tagId, String sortId, int page) throws Exception {
        JsonObject param = new JsonObject();
        param.addProperty("cat", tagId.isEmpty() ? "全部" : tagId);
        param.addProperty("order", sortId);
        param.addProperty("limit", 30);
        param.addProperty("offset", 30 * (page - 1));
        param.addProperty("total", true);
        JsonObject root = retryCode(
                () -> wyWeapi("https://music.163.com/weapi/playlist/list", param),
                "code", "200", "网易歌单");
        List<LxPlaylist> list = new ArrayList<>();
        for (JsonElement el : arr(root, "playlists")) {
            JsonObject item = obj(el);
            if (item == null) continue;
            LxPlaylist p = newPlaylist("wy");
            p.id = str(item, "id");
            p.name = str(item, "name");
            p.img = str(item, "coverImgUrl");
            p.desc = str(item, "description");
            p.total = parseInt(str(item, "trackCount"));
            p.playCount = formatPlayCount(lng(item, "playCount"));
            list.add(p);
        }
        return list;
    }

    // ---- mg 咪咕：官方 mg/songList.js getTag/getList，sortList 只有推荐 15127315 ----

    private static JSONObject songListTagsMg() throws Exception {
        TagCollector collector = new TagCollector("mg");
        String url = "https://app.c.nf.migu.cn/pc/v1.0/template/musiclistplaza-taglist/release";
        JsonObject root = retryCode(() -> parseObj(get(url, mgHeaders())),
                "code", "000000", "咪咕歌单分类");
        // 官方 filterTagInfo：data[0] 为热门，其余为分组，content[].texts=[name, id]
        JsonArray data = arr(root, "data");
        for (int i = 0; i < data.size(); i++) {
            JsonObject section = obj(data.get(i));
            if (section == null) continue;
            String group = i == 0 ? "" : str(obj(section, "header"), "title");
            for (JsonElement el : arr(section, "content")) {
                JsonArray texts = arr(obj(el), "texts");
                if (texts.size() < 2) continue;
                String name = texts.get(0).isJsonPrimitive() ? texts.get(0).getAsString() : "";
                String id = texts.get(1).isJsonPrimitive() ? texts.get(1).getAsString() : "";
                if (i == 0) collector.addHot(id, name);
                else collector.add(id, name, group);
            }
        }
        return collector.build();
    }

    // 官方 mg getList：无分类走推荐广场 contents（resType=2021），有分类走 listbytag；
    // 排序 sortId 不进 URL（官方只有推荐一项）。有分类返回 contents 走 filterList2 递归，
    // 否则取 contentItemList[1].itemList 走 filterList
    private static List<LxPlaylist> songListsMg(String tagId, String sortId, int page) throws Exception {
        String url = tagId.isEmpty()
                ? "https://app.c.nf.migu.cn/pc/bmw/page-data/playlist-square-recommend/v1.0?templateVersion=2&pageNo=" + page
                : "https://app.c.nf.migu.cn/pc/v1.0/template/musiclistplaza-listbytag/release?pageNumber="
                        + page + "&templateVersion=2&tagId=" + enc(tagId);
        JsonObject root = retryCode(() -> parseObj(get(url, mgHeaders())),
                "code", "000000", "咪咕歌单");
        JsonObject data = obj(root, "data");
        List<LxPlaylist> list = new ArrayList<>();
        JsonArray contents = arr(data, "contents");
        if (contents.size() > 0) {
            mgCollectPlaylists(contents, list, new HashSet<>());
            return list;
        }
        JsonArray contentItemList = arr(data, "contentItemList");
        JsonObject section = contentItemList.size() > 1 ? obj(contentItemList.get(1)) : null;
        if (section == null || arr(section, "itemList").size() == 0) {
            for (JsonElement el : contentItemList) {
                JsonObject candidate = obj(el);
                if (candidate != null && arr(candidate, "itemList").size() > 0) {
                    section = candidate;
                    break;
                }
            }
        }
        for (JsonElement el : arr(section, "itemList")) {
            JsonObject item = obj(el);
            if (item == null) continue;
            LxPlaylist p = newPlaylist("mg");
            p.id = str(obj(item, "logEvent"), "contentId");
            if (p.id.isEmpty()) continue;
            p.name = str(item, "title");
            p.img = str(item, "imageUrl");
            p.desc = "";
            JsonArray barList = arr(item, "barList");
            p.playCount = barList.size() > 0 ? str(obj(barList.get(0)), "title") : "";
            list.add(p);
        }
        return list;
    }

    private static void mgCollectPlaylists(JsonArray contents, List<LxPlaylist> list, Set<String> ids) {
        if (contents == null) return;
        for (JsonElement el : contents) {
            JsonObject item = obj(el);
            if (item == null) continue;
            JsonArray sub = arr(item, "contents");
            if (sub != null && sub.size() > 0) {
                mgCollectPlaylists(sub, list, ids);
            } else if ("2021".equals(str(item, "resType")) && ids.add(str(item, "resId"))) {
                LxPlaylist p = newPlaylist("mg");
                p.id = str(item, "resId");
                p.name = str(item, "txt");
                p.img = str(item, "img");
                p.desc = str(item, "txt2");
                list.add(p);
            }
        }
    }

    private static Map<String, String> mgHeaders() {
        return headers(
                "User-Agent", "Mozilla/5.0 (iPhone; CPU iPhone OS 13_2_3 like Mac OS X) AppleWebKit/605.1.15 (KHTML, like Gecko) Version/13.0.3 Mobile/15E148 Safari/604.1",
                "Referer", "https://m.music.migu.cn/");
    }

    // ================= 歌单详情 =================

    // 官方 kw/songList.js getListDetail（digest 8 直取，digest 5 先查 sourceid）
    private static List<LxSong> songListDetailKw(String id) throws Exception {
        String pid = id;
        if (id.startsWith("digest-")) {
            String[] parts = id.split("__", 2);
            String digest = parts[0].replace("digest-", "");
            pid = parts.length > 1 ? parts[1] : "";
            if ("5".equals(digest)) {
                String url = "http://qukudata.kuwo.cn/q.k?op=query&cont=ninfo&node=" + pid + "&pn=0&rn=1&fmt=json&src=mbox&level=2";
                JsonObject root = parseObj(get(url, headers("User-Agent", UA_MOBILE)));
                JsonArray child = arr(root, "child");
                if (child != null && child.size() > 0 && obj(child.get(0)) != null) {
                    pid = str(obj(child.get(0)), "sourceid");
                }
            }
        } else {
            Matcher m = Pattern.compile("/playlist(?:_detail)?/(\\d+)").matcher(id);
            if (m.find()) pid = m.group(1);
        }
        List<LxSong> list = new ArrayList<>();
        for (int pn = 0; pn < 3; pn++) {
            String url = "http://nplserver.kuwo.cn/pl.svc?op=getlistinfo&pid=" + pid + "&pn=" + pn
                    + "&rn=1000&encode=utf8&keyset=pl2012&identity=kuwo&pcmp4=1&vipver=MUSIC_9.0.5.0_W1&newver=1";
            JsonObject root = parseObj(get(url, headers("User-Agent", UA_MOBILE)));
            JsonArray musiclist = arr(root, "musiclist");
            if (musiclist == null || musiclist.size() == 0) break;
            for (JsonElement el : musiclist) {
                JsonObject item = obj(el);
                if (item == null) continue;
                LxSong song = newSong("kw");
                song.name = decodeName(str(item, "name"));
                song.singer = decodeName(str(item, "artist")).replace("&", "、");
                song.albumName = decodeName(str(item, "album"));
                song.albumId = str(item, "albumid");
                song.songmid = str(item, "id");
                song.duration = parseInt(str(item, "duration"));
                // 官方 kw 歌单详情 img=null（封面靠 pic 接口逐首补）；项里偶带
                // pic/pic120 时先映射，省一轮补查
                song.img = kwImg(firstStr(item, "pic", "pic120", "img", "web_albumpic_short"));
                song.types = kwTypes(str(item, "N_MINFO"));
                list.add(song);
            }
            if (musiclist.size() < 1000) break;
        }
        return list;
    }

    /** 酷我 N_MINFO 解析音质（官方 mInfo 正则）。 */
    private static String kwTypes(String nMinfo) {
        List<String> types = new ArrayList<>();
        if (nMinfo != null) {
            Matcher m = Pattern.compile("level:(\\w+),bitrate:(\\d+),format:(\\w+),size:([\\w.]+)").matcher(nMinfo);
            Set<String> seen = new HashSet<>();
            while (m.find()) {
                String quality = m.group(2);
                if (!seen.add(quality)) continue;
                if ("4000".equals(quality)) types.add("flac24bit");
                else if ("2000".equals(quality)) types.add("flac");
                else if ("320".equals(quality)) types.add("320k");
                else if ("128".equals(quality)) types.add("128k");
            }
        }
        List<String> sorted = new ArrayList<>();
        for (String t : new String[]{"128k", "320k", "flac", "flac24bit"}) {
            if (types.contains(t)) sorted.add(t);
        }
        return joinTypes(sorted);
    }

    // 官方 kg/songList.js getListDetailBySpecialId（网页 global.data，字段与 filterData 一致）
    private static List<LxSong> songListDetailKg(String id) throws Exception {
        String sid = id.replace("id_", "");
        Matcher m = Pattern.compile("/(\\d+)\\.html").matcher(sid);
        if (m.find()) sid = m.group(1);
        String url = "http://www2.kugou.kugou.com/yueku/v9/special/single/" + sid + "-5-9999.html";
        String html = get(url, headers("User-Agent", UA_PC));
        String json = extractJsArray(html, "global.data = ");
        List<LxSong> list = new ArrayList<>();
        if (json.isEmpty()) return list;
        JsonElement parsed = JsonParser.parseString(json);
        if (!parsed.isJsonArray()) return list;
        for (JsonElement el : parsed.getAsJsonArray()) {
            JsonObject item = obj(el);
            if (item == null) continue;
            LxSong song = newSong("kg");
            song.name = decodeName(str(item, "songname"));
            song.singer = decodeName(str(item, "singername"));
            song.albumName = decodeName(str(item, "album_name"));
            song.albumId = str(item, "album_id");
            song.songmid = str(item, "audio_id");
            if (song.songmid.isEmpty()) song.songmid = str(item, "album_audio_id");
            song.hash = str(item, "hash");
            // 官方 kg/songList.js filterData：hash/hash_320/hash_flac（高品 hash_high 尽力）
            song.putHash("128k", str(item, "hash"));
            song.putHash("320k", str(item, "hash_320"));
            song.putHash("flac", str(item, "hash_flac"));
            song.putHash("flac24bit", str(item, "hash_high"));
            song.duration = (int) (lng(item, "duration") / 1000);
            JsonObject trans = obj(item, "trans_param");
            if (trans != null) song.img = str(trans, "union_cover").replace("{size}", "240");
            List<String> types = new ArrayList<>();
            if (lng(item, "filesize") != 0) types.add("128k");
            if (lng(item, "filesize_320") != 0) types.add("320k");
            if (lng(item, "filesize_flac") != 0) types.add("flac");
            if (lng(item, "filesize_high") != 0) types.add("flac24bit");
            song.types = joinTypes(types);
            list.add(song);
        }
        return list;
    }

    /** 从网页里按括号配平抽出 JS 数组字面量（跳过字符串内括号）。 */
    private static String extractJsArray(String html, String marker) {
        if (html == null) return "";
        int start = html.indexOf(marker);
        if (start < 0) return "";
        start = html.indexOf('[', start + marker.length());
        if (start < 0) return "";
        int depth = 0;
        boolean inStr = false;
        char quote = 0;
        for (int i = start; i < html.length(); i++) {
            char c = html.charAt(i);
            if (inStr) {
                if (c == '\\') i++;
                else if (c == quote) inStr = false;
            } else if (c == '"' || c == '\'') {
                inStr = true;
                quote = c;
            } else if (c == '[' || c == '{') {
                depth++;
            } else if (c == ']' || c == '}') {
                depth--;
                if (depth == 0) return html.substring(start, i + 1);
            }
        }
        return "";
    }

    // 官方 tx/songList.js getListDetail，失败回退 getListDetail2
    private static List<LxSong> songListDetailTx(String id) throws Exception {
        String disstid = id;
        Matcher m = Pattern.compile("/playlist/(\\d+)").matcher(id);
        if (m.find()) disstid = m.group(1);
        else {
            Matcher m2 = Pattern.compile("id=(\\d+)").matcher(id);
            if (m2.find() && id.contains("?")) disstid = m2.group(1);
        }
        String url = "https://c.y.qq.com/qzone/fcg-bin/fcg_ucc_getcdinfo_byids_cp.fcg?type=1&json=1&utf8=1&onlysong=0&new_format=1&disstid="
                + disstid + "&loginUin=0&hostUin=0&format=json&inCharset=utf8&outCharset=utf-8&notice=0&platform=yqq.json&needNewCode=0";
        Map<String, String> h = headers("User-Agent", UA_PC, "Origin", "https://y.qq.com",
                "Referer", "https://y.qq.com/n/yqq/playsquare/" + disstid + ".html");
        JsonObject root = parseObj(get(url, h));
        JsonArray cdlist = arr(root, "cdlist");
        if (parseInt(str(root, "code")) == 0 && parseInt(str(root, "subcode")) == 0
                && cdlist != null && cdlist.size() > 0 && obj(cdlist.get(0)) != null) {
            return txSongs(arr(obj(cdlist.get(0)), "songlist"));
        }
        // 回退：uniform_get_Dissinfo
        JsonObject param = new JsonObject();
        param.addProperty("disstid", parseLong(disstid));
        param.addProperty("userinfo", 1);
        param.addProperty("tag", 1);
        param.addProperty("orderlist", 1);
        param.addProperty("song_begin", 0);
        param.addProperty("song_num", 100000);
        param.addProperty("onlysonglist", 0);
        param.addProperty("enc_host_uin", "");
        JsonObject req1 = new JsonObject();
        req1.addProperty("module", "music.srfDissInfo.aiDissInfo");
        req1.addProperty("method", "uniform_get_Dissinfo");
        req1.add("param", param);
        JsonObject comm = new JsonObject();
        comm.addProperty("cv", 4747474);
        comm.addProperty("ct", 24);
        comm.addProperty("format", "json");
        comm.addProperty("inCharset", "utf-8");
        comm.addProperty("outCharset", "utf-8");
        comm.addProperty("platform", "yqq.json");
        comm.addProperty("needNewCode", 1);
        comm.addProperty("uin", 0);
        JsonObject data = new JsonObject();
        data.add("comm", comm);
        data.add("req_1", req1);
        JsonObject root2 = parseObj(postJson("https://u.y.qq.com/cgi-bin/musicu.fcg", h, data.toString()));
        JsonObject result = obj(obj(root2, "req_1"), "data");
        return txSongs(arr(result, "songlist"));
    }

    // 官方 wy/songList.js getListDetail（eapi），tracks 不全时用 weapi 歌曲详情补齐
    private static List<LxSong> songListDetailWy(String id) throws Exception {
        String pid = id;
        Matcher m = Pattern.compile("[?&]id=(\\d+)").matcher(id);
        if (m.find()) pid = m.group(1);
        JsonObject param = new JsonObject();
        param.addProperty("id", pid);
        param.addProperty("n", 100000);
        param.addProperty("s", 8);
        JsonObject root = wyEapi("/api/v3/playlist/detail", param);
        JsonObject playlist = obj(root, "playlist");
        JsonArray tracks = arr(playlist, "tracks");
        JsonArray trackIds = arr(playlist, "trackIds");
        JsonArray privileges = arr(root, "privileges");
        List<LxSong> list = new ArrayList<>();
        if (tracks != null && trackIds != null && tracks.size() >= trackIds.size()) {
            Map<String, JsonObject> privMap = new HashMap<>();
            if (privileges != null) {
                for (JsonElement el : privileges) {
                    JsonObject p = obj(el);
                    if (p != null) privMap.put(str(p, "id"), p);
                }
            }
            for (JsonElement el : tracks) {
                JsonObject item = obj(el);
                if (item != null) list.add(wySong(item, privMap.get(str(item, "id"))));
            }
            return list;
        }
        // tracks 被截断：按 trackIds 分批拉歌曲详情（官方 musicDetailApi.getList）
        List<String> ids = new ArrayList<>();
        if (trackIds != null) {
            for (JsonElement el : trackIds) {
                JsonObject t = obj(el);
                if (t != null) ids.add(str(t, "id"));
                if (ids.size() >= 3000) break;
            }
        }
        for (int i = 0; i < ids.size(); i += 500) {
            List<String> batch = ids.subList(i, Math.min(i + 500, ids.size()));
            StringBuilder c = new StringBuilder("[");
            StringBuilder idsStr = new StringBuilder("[");
            for (int j = 0; j < batch.size(); j++) {
                if (j > 0) { c.append(','); idsStr.append(','); }
                c.append("{\"id\":").append(batch.get(j)).append('}');
                idsStr.append(batch.get(j));
            }
            c.append(']');
            idsStr.append(']');
            JsonObject p2 = new JsonObject();
            p2.addProperty("c", c.toString());
            p2.addProperty("ids", idsStr.toString());
            JsonObject detail = wyWeapi("https://music.163.com/weapi/v3/song/detail", p2);
            JsonArray songs = arr(detail, "songs");
            JsonArray privs = arr(detail, "privileges");
            Map<String, JsonObject> privMap = new HashMap<>();
            if (privs != null) {
                for (JsonElement el : privs) {
                    JsonObject p = obj(el);
                    if (p != null) privMap.put(str(p, "id"), p);
                }
            }
            if (songs != null) {
                for (JsonElement el : songs) {
                    JsonObject item = obj(el);
                    if (item != null) list.add(wySong(item, privMap.get(str(item, "id"))));
                }
            }
        }
        return list;
    }

    // 官方 mg/songList.js getListDetailList（分页取全，上限 1000 首）
    private static List<LxSong> songListDetailMg(String id) throws Exception {
        String pid = id;
        Matcher m = Pattern.compile("(?:playlistId|id)=(\\d+)").matcher(id);
        if (m.find()) pid = m.group(1);
        else {
            Matcher m2 = Pattern.compile("/playlist/(\\d+)").matcher(id);
            if (m2.find()) pid = m2.group(1);
        }
        List<LxSong> list = new ArrayList<>();
        int pageSize = 100;
        for (int page = 1; page <= 10; page++) {
            String url = "https://app.c.nf.migu.cn/MIGUM3.0/resource/playlist/song/v2.0?pageNo=" + page
                    + "&pageSize=" + pageSize + "&playlistId=" + pid;
            JsonObject root = parseObj(get(url, mgHeaders()));
            if (!"000000".equals(str(root, "code"))) {
                if (page == 1 && pageSize == 100) { pageSize = 30; page = 0; continue; }
                break;
            }
            JsonObject data = obj(root, "data");
            JsonArray songs = arr(data, "songList");
            if (songs == null || songs.size() == 0) break;
            for (JsonElement el : songs) {
                JsonObject item = obj(el);
                if (item == null || str(item, "songId").isEmpty()) continue;
                LxSong song = newSong("mg");
                song.name = str(item, "songName");
                song.singer = joinNames(arr(item, "singerList"), "name");
                song.albumName = str(item, "album");
                song.albumId = str(item, "albumId");
                song.songmid = str(item, "songId");
                song.duration = parseInt(str(item, "duration"));
                song.img = mgImg(str(item, "img3"), str(item, "img2"), str(item, "img1"));
                song.types = mgTypes(arr(item, "audioFormats"));
                list.add(song);
            }
            int total = parseInt(str(data, "totalCount"));
            if (songs.size() < pageSize || (total > 0 && list.size() >= total)) break;
        }
        return list;
    }

    // ================= 排行榜 =================

    // 官方各平台 leaderboard.js 内置榜单表（id|名称）
    private static final String[] BOARDS_KW = {"93|飙升榜","17|新歌榜","16|热歌榜","158|抖音热歌榜","292|铃声榜","284|热评榜","290|ACG新歌榜","286|台湾KKBOX榜","279|冬日暖心榜","281|巴士随身听榜","255|KTV点唱榜","280|家务进行曲榜","282|熬夜修仙榜","283|枕边轻音乐榜","278|古风音乐榜","264|Vlog音乐榜","242|电音榜","187|流行趋势榜","204|现场音乐榜","186|ACG神曲榜","185|最强翻唱榜","26|经典怀旧榜","104|华语榜","182|粤语榜","22|欧美榜","184|韩语榜","183|日语榜","145|会员畅听榜","153|网红新歌榜","64|影视金曲榜","176|DJ嗨歌榜","106|真声音","12|Billboard榜","49|iTunes音乐榜","180|beatport电音榜","13|英国UK榜","164|百大DJ榜","246|YouTube音乐排行榜","265|韩国Genie榜","14|韩国M-net榜","8|香港电台榜","15|日本公信榜","151|腾讯音乐人原创榜"}; // 43
    private static final String[] BOARDS_WY = {"19723756|飙升榜","3779629|新歌榜","2884035|原创榜","3778678|热歌榜","991319590|说唱榜","71384707|古典榜","1978921795|电音榜","5453912201|黑胶VIP爱听榜","71385702|ACG榜","745956260|韩语榜","10520166|国电榜","180106|UK排行榜周榜","60198|美国Billboard榜","3812895|Beatport全球电子舞曲榜","21845217|KTV唛榜","60131|日本Oricon榜","2809513713|欧美热歌榜","2809577409|欧美新歌榜","27135204|法国 NRJ Vos Hits 周榜","3001835560|ACG动画榜","3001795926|ACG游戏榜","3001890046|ACG VOCALOID榜","3112516681|中国新乡村音乐排行榜","5059644681|日语榜","5059633707|摇滚榜","5059642708|国风榜","5338990334|潜力爆款榜","5059661515|民谣榜","6688069460|听歌识曲榜","6723173524|网络热歌榜","6732051320|俄语榜","6732014811|越南语榜","6886768100|中文DJ榜","6939992364|俄罗斯top hit流行音乐榜","7095271308|泰语榜","7356827205|BEAT排行榜","7325478166|编辑推荐榜VOL.44 天才女子摇滚乐队boygenius剖白卑微心迹","7603212484|LOOK直播歌曲榜","7775163417|赏音榜","7785123708|黑胶VIP新歌榜","7785066739|黑胶VIP热歌榜","7785091694|黑胶VIP爱搜榜"}; // 42
    private static final String[] BOARDS_TX = {"4|流行指数榜","26|热歌榜","27|新歌榜","62|飙升榜","58|说唱榜","57|喜力电音榜","28|网络歌曲榜","5|内地榜","3|欧美榜","59|香港地区榜","16|韩国榜","60|抖快榜","29|影视金曲榜","17|日本榜","52|腾讯音乐人原创榜","36|K歌金曲榜","61|台湾地区榜","63|DJ舞曲榜","64|综艺新歌榜","65|国风热歌榜","67|听歌识曲榜","72|动漫音乐榜","73|游戏音乐榜","75|有声榜","131|校园音乐人排行榜"}; // 25
    private static final String[] BOARDS_KG = {"8888|TOP500","6666|飙升榜","59703|蜂鸟流行音乐榜","52144|抖音热歌榜","52767|快手热歌榜","24971|DJ热歌榜","23784|网络红歌榜","44412|说唱先锋榜","31308|内地榜","33160|电音榜","31313|香港地区榜","51341|民谣榜","54848|台湾地区榜","31310|欧美榜","33162|ACG新歌榜","31311|韩国榜","31312|日本榜","49225|80后热歌榜","49223|90后热歌榜","49224|00后热歌榜","33165|粤语金曲榜","33166|欧美金曲榜","33163|影视金曲榜","51340|伤感榜","35811|会员专享榜","37361|雷达榜","21101|分享榜","46910|综艺新歌榜","30972|酷狗音乐人原创榜","60170|闽南语榜","65234|儿歌榜","4681|美国BillBoard榜","25028|Beatport电子舞曲榜","4680|英国单曲榜","38623|韩国Melon音乐榜","42807|joox本地热歌榜","36107|小语种热歌榜","4673|日本公信榜","46868|日本SPACE SHOWER榜","42808|KKBOX风云榜","60171|越南语榜","60172|泰语榜","59895|R&B榜","59896|摇滚榜","59897|爵士榜","59898|乡村音乐榜","59900|纯音乐榜","59899|古典榜","22603|5sing音乐榜","21335|繁星音乐榜","33161|古风新歌榜"}; // 51
    private static final String[] BOARDS_MG = {"27553319|新歌榜","27186466|热歌榜","27553408|原创榜","75959118|音乐风向榜","76557036|彩铃分贝榜","76557745|会员臻爱榜","23189800|港台榜","23189399|内地榜","19190036|欧美榜","83176390|国风金曲榜"}; // 10

    private static String stripBoardPrefix(String id) {
        if (id == null) return "";
        int i = id.indexOf("__");
        return i >= 0 ? id.substring(i + 2) : id;
    }

    private static List<LxSong> slice(List<LxSong> list, int page, int limit) {
        int from = (page - 1) * limit;
        if (from >= list.size()) return new ArrayList<>();
        return new ArrayList<>(list.subList(from, Math.min(from + limit, list.size())));
    }

    // 官方 kw/leaderboard.js getList（wbd AES-ECB 签名参数）
    private static List<LxSong> boardDetailKw(String bangid, int page) throws Exception {
        JsonObject body = new JsonObject();
        body.addProperty("uid", "");
        body.addProperty("devId", "");
        body.addProperty("sFrom", "kuwo_sdk");
        body.addProperty("user_type", "AP");
        body.addProperty("carSource", "kwplayercar_ar_6.0.1.0_apk_keluze.apk");
        body.addProperty("id", bangid);
        body.addProperty("pn", page - 1);
        body.addProperty("rn", 100);
        byte[] key = Base64.decode("cFcnPcf6Kb85RC1y3V6M5A==", Base64.DEFAULT);
        String encodeData = aesEcbEncryptBase64(key, body.toString());
        long time = System.currentTimeMillis();
        String sign = md5("y67sprxhhpws" + encodeData + time).toUpperCase();
        String url = "https://wbd.kuwo.cn/api/bd/bang/bang_info?data=" + enc(encodeData)
                + "&time=" + time + "&appId=y67sprxhhpws&sign=" + sign;
        String resp = get(url, headers("User-Agent", UA_MOBILE));
        String decoded = aesEcbDecryptBase64(key, java.net.URLDecoder.decode(resp.trim(), "UTF-8"));
        JsonObject root = parseObj(decoded);
        JsonObject data = obj(root, "data");
        List<LxSong> list = new ArrayList<>();
        for (JsonElement el : arr(data, "musiclist")) {
            JsonObject item = obj(el);
            if (item == null) continue;
            LxSong song = newSong("kw");
            song.name = decodeName(str(item, "name"));
            song.singer = decodeName(str(item, "artist")).replace("&", "、");
            song.albumName = decodeName(str(item, "album"));
            song.albumId = str(item, "albumId");
            song.songmid = str(item, "id");
            song.duration = parseInt(str(item, "duration"));
            song.img = kwImg(firstStr(item, "pic", "pic120", "web_albumpic_short"));
            song.types = kwTypes(str(item, "n_minfo"));
            list.add(song);
        }
        return list;
    }

    // 官方 kg/leaderboard.js getList
    private static List<LxSong> boardDetailKg(String bangid, int page) throws Exception {
        String url = "http://mobilecdnbj.kugou.com/api/v3/rank/song?version=9108&ranktype=1&plat=0&pagesize=100&area_code=1&page="
                + page + "&rankid=" + bangid + "&with_res_tag=0&show_portrait_mv=1";
        JsonObject root = parseObj(get(url, headers("User-Agent", UA_MOBILE)));
        JsonObject data = obj(root, "data");
        List<LxSong> list = new ArrayList<>();
        for (JsonElement el : arr(data, "info")) {
            JsonObject item = obj(el);
            if (item == null) continue;
            LxSong song = newSong("kg");
            song.name = decodeName(str(item, "songname"));
            song.singer = decodeName(joinNames(arr(item, "authors"), "author_name"));
            song.albumName = decodeName(str(item, "remark"));
            song.albumId = str(item, "album_id");
            song.songmid = str(item, "audio_id");
            song.hash = str(item, "hash");
            // 官方 kg/leaderboard.js：hash/320hash/sqhash/hash_high
            song.putHash("128k", str(item, "hash"));
            song.putHash("320k", str(item, "320hash"));
            song.putHash("flac", str(item, "sqhash"));
            song.putHash("flac24bit", str(item, "hash_high"));
            song.duration = parseInt(str(item, "duration"));
            // 榜单项封面字段各版本不一，尽力映射；都没有靠 pic() 逐首补
            song.img = firstStr(item, "album_img", "imgurl", "img");
            if (song.img.isEmpty()) {
                JsonObject trans = obj(item, "trans_param");
                if (trans != null) song.img = str(trans, "union_cover");
            }
            List<String> types = new ArrayList<>();
            if (lng(item, "filesize") != 0) types.add("128k");
            if (lng(item, "320filesize") != 0) types.add("320k");
            if (lng(item, "sqfilesize") != 0) types.add("flac");
            if (lng(item, "filesize_high") != 0) types.add("flac24bit");
            song.types = joinTypes(types);
            list.add(song);
        }
        return list;
    }

    // 官方 tx/leaderboard.js listDetailRequest（period 传空取最新一期，实测可用，省去抓 top.html）
    private static List<LxSong> boardDetailTx(String bangid, int page) throws Exception {
        JsonObject param = new JsonObject();
        param.addProperty("topid", parseInt(bangid));
        param.addProperty("num", 300);
        param.addProperty("period", "");
        JsonObject toplist = new JsonObject();
        toplist.addProperty("module", "musicToplist.ToplistInfoServer");
        toplist.addProperty("method", "GetDetail");
        toplist.add("param", param);
        JsonObject comm = new JsonObject();
        comm.addProperty("uin", 0);
        comm.addProperty("format", "json");
        comm.addProperty("ct", 20);
        comm.addProperty("cv", 1859);
        JsonObject data = new JsonObject();
        data.add("toplist", toplist);
        data.add("comm", comm);
        JsonObject root = parseObj(postJson("https://u.y.qq.com/cgi-bin/musicu.fcg",
                headers("User-Agent", "Mozilla/5.0 (compatible; MSIE 9.0; Windows NT 6.1; WOW64; Trident/5.0)"),
                data.toString()));
        JsonObject dataObj = obj(obj(root, "toplist"), "data");
        return slice(txSongs(arr(dataObj, "songInfoList")), page, 100);
    }

    // 官方 mg/leaderboard.js getList
    private static List<LxSong> boardDetailMg(String bangid) throws Exception {
        String url = "https://app.c.nf.migu.cn/MIGUM2.0/v1.0/content/querycontentbyId.do?columnId=" + bangid + "&needAll=0";
        JsonObject root = parseObj(get(url, mgHeaders()));
        JsonObject columnInfo = obj(root, "columnInfo");
        List<LxSong> list = new ArrayList<>();
        Set<String> ids = new HashSet<>();
        for (JsonElement el : arr(columnInfo, "contents")) {
            JsonObject item = obj(obj(el), "objectInfo");
            if (item == null || str(item, "songId").isEmpty() || !ids.add(str(item, "songId"))) continue;
            LxSong song = newSong("mg");
            song.name = str(item, "songName");
            song.singer = joinNames(arr(item, "artists"), "name");
            song.albumName = str(item, "album");
            song.albumId = str(item, "albumId");
            song.songmid = str(item, "songId");
            song.duration = parseDuration(str(item, "length"));
            JsonArray imgs = arr(item, "albumImgs");
            if (imgs != null && imgs.size() > 0 && obj(imgs.get(0)) != null) {
                song.img = mgImg(str(obj(imgs.get(0)), "img"));
            }
            song.types = mgTypes(arr(item, "newRateFormats"));
            list.add(song);
        }
        return list;
    }

    /** "00:04:19" / "04:19" 转秒。 */
    private static int parseDuration(String s) {
        if (s == null || s.isEmpty()) return 0;
        String[] parts = s.split(":");
        int sec = 0;
        for (String p : parts) sec = sec * 60 + parseInt(p);
        return sec;
    }

    // ================= 歌词 =================

    // 官方 kw/lyric.js + decodeLyric.js（二进制：TP=content 头 + zlib + base64 + yeelion 异或）
    private static String lyricKw(LxSong song) throws Exception {
        String url = "http://mlyric.kuwo.cn/mobi.s?f=web&type=lyric&lrcx=1&rid=" + song.songmid + "&encode=utf8";
        byte[] buf = getBytes(url, headers("User-Agent", UA_MOBILE));
        if (buf.length < 10) return "";
        String head = new String(buf, 0, Math.min(10, buf.length), StandardCharsets.UTF_8);
        if (!head.toLowerCase().startsWith("tp=content")) return "";
        int idx = indexOf(buf, "\r\n\r\n".getBytes(StandardCharsets.UTF_8));
        if (idx < 0) return "";
        String inflated = inflateToString(buf, idx + 4, buf.length - idx - 4);
        byte[] raw = Base64.decode(inflated.trim(), Base64.DEFAULT);
        byte[] key = "yeelion".getBytes(StandardCharsets.UTF_8);
        for (int i = 0; i < raw.length; i++) raw[i] = (byte) (raw[i] ^ key[i % key.length]);
        String lrc = new String(raw, StandardCharsets.UTF_8);
        // 去掉逐字时间 <开始,时长> 与 [kuwo:...] 标签，保留标准 LRC
        lrc = lrc.replaceAll("<-?\\d+,-?\\d+>", "");
        StringBuilder sb = new StringBuilder();
        for (String line : lrc.split("\\r?\\n")) {
            if (line.startsWith("[kuwo:")) continue;
            sb.append(line).append('\n');
        }
        return decodeName(sb.toString().trim());
    }

    // 官方 kg/lyric.js + util decodeLyric（krc：base64 去头 4 字节 + 异或 + zlib）
    private static String lyricKg(LxSong song) throws Exception {
        Map<String, String> h = headers(
                "KG-RC", "1",
                "KG-THash", "expand_search_manager.cpp:852736169:451",
                "User-Agent", "KuGou2012-9020-ExpandSearchManager");
        String searchUrl = "http://lyrics.kugou.com/search?ver=1&man=yes&client=pc&keyword=" + enc(song.name)
                + "&hash=" + song.hash + "&timelength=" + song.duration + "&lrctxt=1";
        JsonObject root = parseObj(get(searchUrl, h));
        JsonArray candidates = arr(root, "candidates");
        if (candidates == null || candidates.size() == 0 || obj(candidates.get(0)) == null) return "";
        JsonObject cand = obj(candidates.get(0));
        String fmt = (parseInt(str(cand, "krctype")) == 1 && parseInt(str(cand, "contenttype")) != 1) ? "krc" : "lrc";
        String dlUrl = "http://lyrics.kugou.com/download?ver=1&client=pc&id=" + str(cand, "id")
                + "&accesskey=" + str(cand, "accesskey") + "&fmt=" + fmt + "&charset=utf8";
        JsonObject dl = parseObj(get(dlUrl, h));
        String content = str(dl, "content");
        if (content.isEmpty()) return "";
        if ("lrc".equals(str(dl, "fmt"))) {
            return new String(Base64.decode(content, Base64.DEFAULT), StandardCharsets.UTF_8);
        }
        byte[] buf = Base64.decode(content, Base64.DEFAULT);
        if (buf.length <= 4) return "";
        byte[] key = {0x40, 0x47, 0x61, 0x77, 0x5e, 0x32, 0x74, 0x47, 0x51, 0x36, 0x31, 0x2d,
                (byte) 0xce, (byte) 0xd2, 0x6e, 0x69};
        byte[] xored = new byte[buf.length - 4];
        for (int i = 0; i < xored.length; i++) xored[i] = (byte) (buf[i + 4] ^ key[i % 16]);
        String krc = inflateToString(xored, 0, xored.length);
        return krcToLrc(krc);
    }

    /** KRC/MRC 逐字格式 [毫秒,时长]字<偏移,时长> 转标准 LRC。 */
    private static String krcToLrc(String text) {
        StringBuilder sb = new StringBuilder();
        Pattern lineTime = Pattern.compile("^\\[(\\d+),\\d+\\](.*)$");
        for (String line : text.replace("\r", "").split("\n")) {
            if (line.startsWith("[id:") || line.startsWith("[language:")) continue;
            Matcher m = lineTime.matcher(line);
            if (m.matches()) {
                long ms = parseLong(m.group(1));
                String words = m.group(2).replaceAll("<\\d+,\\d+,?\\d*>", "").replaceAll("\\(\\d+,\\d+\\)", "");
                sb.append(String.format("[%02d:%02d.%03d]", ms / 60000, (ms / 1000) % 60, ms % 1000))
                        .append(words).append('\n');
            } else if (line.startsWith("[")) {
                sb.append(line).append('\n');
            }
        }
        return decodeName(sb.toString().trim());
    }

    // QQ 歌词：官方现行 QRC（GetPlayLyricInfo + 非标准 3DES 解密）首选，失败回退旧接口
    private static String lyricTx(LxSong song) throws Exception {
        Lyric qrc = lyricTxQrc(song);
        if (qrc != null && !qrc.lyric.isEmpty()) return qrc.lyric;
        return lyricTxLegacy(song);
    }

    /** 官方 tx/lyric.js getLyric：先 songmid 查数字 songId，再取 QRC 三路歌词解密。失败返回 null。 */
    private static Lyric lyricTxQrc(LxSong song) {
        try {
            long songId = txSongId(song.songmid);
            if (songId <= 0) return null;
            JsonObject param = new JsonObject();
            param.addProperty("format", "json");
            param.addProperty("crypt", 1);
            param.addProperty("ct", 19);
            param.addProperty("cv", 1873);
            param.addProperty("interval", 0);
            param.addProperty("lrc_t", 0);
            param.addProperty("qrc", 1);
            param.addProperty("qrc_t", 0);
            param.addProperty("roma", 1);
            param.addProperty("roma_t", 0);
            param.addProperty("songID", songId);
            param.addProperty("trans", 1);
            param.addProperty("trans_t", 0);
            param.addProperty("type", -1);
            JsonObject req = new JsonObject();
            req.addProperty("module", "music.musichallSong.PlayLyricInfo");
            req.addProperty("method", "GetPlayLyricInfo");
            req.add("param", param);
            JsonObject comm = new JsonObject();
            comm.addProperty("ct", "19");
            comm.addProperty("cv", "1859");
            comm.addProperty("uin", "0");
            JsonObject data = new JsonObject();
            data.add("comm", comm);
            data.add("req", req);
            JsonObject root = parseObj(postJson("https://u.y.qq.com/cgi-bin/musicu.fcg",
                    headers("User-Agent", UA_PC, "Referer", "https://y.qq.com"), data.toString()));
            JsonObject reqObj = obj(root, "req");
            if (parseInt(str(root, "code")) != 0 || parseInt(str(reqObj, "code")) != 0) return null;
            JsonObject body = obj(reqObj, "data");
            if (body == null) return null;
            Lyric lyric = new Lyric();
            lyric.lyric = qrcToLrc(decodeQrc(str(body, "lyric")));
            lyric.tlyric = qrcToLrc(decodeQrc(str(body, "trans")));
            lyric.rlyric = qrcToLrc(decodeQrc(str(body, "roma")));
            return lyric;
        } catch (Exception e) {
            return null;
        }
    }

    private static final Map<String, Long> TX_SONG_ID_CACHE = new HashMap<>();

    /** 官方 tx/musicInfo.js：songmid -> 数字 songId（track_info.id），带缓存。 */
    private static long txSongId(String songmid) throws Exception {
        if (songmid == null || songmid.isEmpty()) return 0;
        synchronized (TX_SONG_ID_CACHE) {
            Long cached = TX_SONG_ID_CACHE.get(songmid);
            if (cached != null) return cached;
        }
        JsonObject param = new JsonObject();
        param.addProperty("song_type", 0);
        param.addProperty("song_mid", songmid);
        JsonObject req = new JsonObject();
        req.addProperty("module", "music.pf_song_detail_svr");
        req.addProperty("method", "get_song_detail_yqq");
        req.add("param", param);
        JsonObject comm = new JsonObject();
        comm.addProperty("ct", "19");
        comm.addProperty("cv", "1859");
        comm.addProperty("uin", "0");
        JsonObject data = new JsonObject();
        data.add("comm", comm);
        data.add("req", req);
        JsonObject root = parseObj(postJson("https://u.y.qq.com/cgi-bin/musicu.fcg",
                headers("User-Agent", "Mozilla/5.0 (compatible; MSIE 9.0; Windows NT 6.1; WOW64; Trident/5.0)"),
                data.toString()));
        JsonObject track = obj(obj(obj(root, "req"), "data"), "track_info");
        long id = track == null ? 0 : lng(track, "id");
        if (id > 0) {
            synchronized (TX_SONG_ID_CACHE) {
                if (TX_SONG_ID_CACHE.size() > 512) TX_SONG_ID_CACHE.clear();
                TX_SONG_ID_CACHE.put(songmid, id);
            }
        }
        return id;
    }

    /** QRC 解密后文本（XML 包裹 + [毫秒,时长]字(偏移,时长)）转标准 LRC。官方 tx/lyric.js parseTools。 */
    private static String qrcToLrc(String text) {
        if (text == null || text.trim().isEmpty()) return "";
        // removeTag：剥掉 LyricContent="..." 外壳
        int start = text.indexOf("LyricContent=\"");
        if (start >= 0) {
            text = text.substring(start + "LyricContent=\"".length());
            int end = text.lastIndexOf("\"/>");
            if (end >= 0) text = text.substring(0, end);
        }
        StringBuilder sb = new StringBuilder();
        Pattern lineTime = Pattern.compile("^\\[(\\d+),\\d+\\](.*)$");
        for (String line : text.replace("\r", "").split("\n")) {
            line = line.trim();
            Matcher m = lineTime.matcher(line);
            if (m.matches()) {
                long ms = parseLong(m.group(1));
                String words = m.group(2).replaceAll("\\(\\d+,\\d+\\)", "");
                sb.append(String.format("[%02d:%02d.%03d]", ms / 60000, (ms / 1000) % 60, ms % 1000))
                        .append(words).append('\n');
            } else if (line.startsWith("[offset") || line.matches("^\\[[\\d:.]+\\].*")) {
                sb.append(line).append('\n');
            }
        }
        return decodeName(sb.toString().trim());
    }

    // 官方注释保留的旧接口（songmid 直查，base64 LRC），QRC 失败时回退
    private static String lyricTxLegacy(LxSong song) throws Exception {
        String url = "https://c.y.qq.com/lyric/fcgi-bin/fcg_query_lyric_new.fcg?songmid=" + song.songmid
                + "&g_tk=5381&loginUin=0&hostUin=0&format=json&inCharset=utf8&outCharset=utf-8&platform=yqq";
        JsonObject root = parseObj(get(url, headers("User-Agent", UA_PC,
                "Referer", "https://y.qq.com/portal/player.html")));
        String lyric = str(root, "lyric");
        if (lyric.isEmpty()) return "";
        return decodeName(new String(Base64.decode(lyric, Base64.DEFAULT), StandardCharsets.UTF_8));
    }

    // 官方 wy/lyric.js（eapi /api/song/lyric/v1，取 lrc 原文）
    private static String lyricWy(LxSong song) throws Exception {
        JsonObject param = new JsonObject();
        param.addProperty("id", parseLong(song.songmid));
        param.addProperty("cp", false);
        param.addProperty("tv", 0);
        param.addProperty("lv", 0);
        param.addProperty("rv", 0);
        param.addProperty("kv", 0);
        param.addProperty("yv", 0);
        param.addProperty("ytv", 0);
        param.addProperty("yrv", 0);
        Map<String, String> form = new LinkedHashMap<>();
        form.put("params", eapiParams("/api/song/lyric/v1", param.toString()));
        JsonObject root = parseObj(postForm("https://interface3.music.163.com/eapi/song/lyric/v1",
                headers("User-Agent", "Mozilla/5.0 (X11; Linux x86_64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/60.0.3112.90 Safari/537.36",
                        "origin", "https://music.163.com"), form));
        JsonObject lrc = obj(root, "lrc");
        String lyric = lrc == null ? "" : str(lrc, "lyric");
        // 官方 fixTimeLabel：[mm:ss:xx] -> [mm:ss.xx]
        return lyric.replaceAll("\\[(\\d{2}:\\d{2}):(\\d{2})\\]", "[$1.$2]");
    }

    // 官方 mg/lyric.js：LxSong 不存 lrcUrl/mrcUrl，先按歌名搜索匹配 songId 再取歌词文件
    private static String lyricMg(LxSong song) throws Exception {
        JsonObject item = mgLookup(song);
        if (item == null) return "";
        Map<String, String> h = headers(
                "Referer", "https://app.c.nf.migu.cn/",
                "User-Agent", "Mozilla/5.0 (Linux; Android 5.1.1; Nexus 6 Build/LYZ28E) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/59.0.3071.115 Mobile Safari/537.36",
                "channel", "0146921");
        String lrcUrl = str(item, "lrcUrl");
        if (!lrcUrl.isEmpty()) {
            String text = get(lrcUrl, h);
            if (text.contains("[")) return text.trim();
        }
        String mrcUrl = str(item, "mrcUrl");
        if (!mrcUrl.isEmpty()) {
            String text = get(mrcUrl, h);
            return krcToLrc(mrcDecrypt(text.trim()));
        }
        return "";
    }

    /** 咪咕按歌名+歌手搜索，匹配 songId 的原始结果项（拿 lrcUrl/mrcUrl/img）。 */
    private static JsonObject mgLookup(LxSong song) throws Exception {
        String keyword = song.name == null ? "" : song.name;
        JsonObject root = mgSearchRaw(keyword, 1, 20,
                "{\"song\":1,\"album\":0,\"singer\":0,\"tagSong\":1,\"mvSong\":0,\"bestShow\":1,\"songlist\":0,\"lyricSong\":0}");
        JsonObject data = obj(root, "songResultData");
        JsonObject first = null;
        for (JsonElement group : arr(data, "resultList")) {
            if (group == null || !group.isJsonArray()) continue;
            for (JsonElement el : group.getAsJsonArray()) {
                JsonObject item = obj(el);
                if (item == null) continue;
                if (first == null) first = item;
                if (str(item, "songId").equals(song.songmid)) return item;
            }
        }
        return first;
    }

    /** 16 位十六进制转 long（溢出回绕，等价 Long.parseUnsignedLong(s,16)，兼容 minSdk 24）。 */
    private static long parseHexLong(String data, int offset) {
        long value = 0;
        for (int i = 0; i < 16; i++) {
            int digit = Character.digit(data.charAt(offset + i), 16);
            value = (value << 4) | (digit & 0xFL);
        }
        return value;
    }

    // 官方 mg/utils/mrc.js TEA 解密（64 位长整型版，Java long 溢出语义与官方 toLong 一致）
    private static String mrcDecrypt(String data) {
        if (data == null || data.length() < 32) return data == null ? "" : data;
        long[] key = {27303562373562475L, 18014862372307051L, 22799692160172081L,
                34058940340699235L, 30962724186095721L, 27303523720101991L,
                27303523720101998L, 31244139033526382L, 28992395054481524L};
        int len = data.length() / 16;
        long[] arr = new long[len];
        for (int i = 0; i < len; i++) {
            arr[i] = parseHexLong(data, i * 16);
        }
        long delta = 2654435769L;
        if (len >= 1) {
            long j2 = arr[0];
            long j3 = (6 + 52 / len) * delta;
            while (j3 != 0) {
                long j4 = j3;
                long j5 = 3 & (j4 >> 2);
                int j6 = len;
                while (true) {
                    j6--;
                    if (j6 > 0) {
                        long j7 = arr[j6 - 1];
                        j2 = arr[j6] - (((j2 ^ j4) + (j7 ^ key[(int) ((3 & j6) ^ j5)]))
                                ^ (((j7 >> 5) ^ (j2 << 2)) + ((j2 >> 3) ^ (j7 << 4))));
                        arr[j6] = j2;
                    } else break;
                }
                long j8 = arr[len - 1];
                j2 = arr[0] - (((key[(int) ((j6 & 3) ^ j5)] ^ j8) + (j2 ^ j4))
                        ^ (((j8 >> 5) ^ (j2 << 2)) + ((j2 >> 3) ^ (j8 << 4))));
                arr[0] = j2;
                j3 = j4 - delta;
            }
        }
        StringBuilder sb = new StringBuilder();
        for (long v : arr) {
            byte[] bytes = new byte[8];
            long t = v;
            for (int i = 0; i < 8; i++) {
                bytes[i] = (byte) (t & 0xFF);
                t >>= 8;
            }
            sb.append(new String(bytes, StandardCharsets.UTF_16LE));
        }
        return sb.toString();
    }


    // ================= QQ QRC 解密 =================
    // 移植自官方 tx/qrcDecode.js（原 C++ native 插件 1:1 纯 JS 版）：
    // hex -> 字节 -> 3DES-EDE3-ECB 解密（非标准 S-box）-> zlib inflate -> UTF-8。
    // Java int 即 32 位，>>> 保证与 JS >>>0 / C++ uint32_t 溢出语义一致。

    // 官方 tx/qrcDecode.js：非标准 DES 变体（S2[23]=15、S4[53]=10 与标准 DES 不同，不可改标准值）
    private static final int[][] QRC_SBOX = {
            {14, 4, 13, 1, 2, 15, 11, 8, 3, 10, 6, 12, 5, 9, 0, 7, 0, 15, 7, 4, 14, 2, 13, 1, 10, 6, 12, 11, 9, 5, 3, 8, 4, 1, 14, 8, 13, 6, 2, 11, 15, 12, 9, 7, 3, 10, 5, 0, 15, 12, 8, 2, 4, 9, 1, 7, 5, 11, 3, 14, 10, 0, 6, 13},
            {15, 1, 8, 14, 6, 11, 3, 4, 9, 7, 2, 13, 12, 0, 5, 10, 3, 13, 4, 7, 15, 2, 8, 15, 12, 0, 1, 10, 6, 9, 11, 5, 0, 14, 7, 11, 10, 4, 13, 1, 5, 8, 12, 6, 9, 3, 2, 15, 13, 8, 10, 1, 3, 15, 4, 2, 11, 6, 7, 12, 0, 5, 14, 9},
            {10, 0, 9, 14, 6, 3, 15, 5, 1, 13, 12, 7, 11, 4, 2, 8, 13, 7, 0, 9, 3, 4, 6, 10, 2, 8, 5, 14, 12, 11, 15, 1, 13, 6, 4, 9, 8, 15, 3, 0, 11, 1, 2, 12, 5, 10, 14, 7, 1, 10, 13, 0, 6, 9, 8, 7, 4, 15, 14, 3, 11, 5, 2, 12},
            {7, 13, 14, 3, 0, 6, 9, 10, 1, 2, 8, 5, 11, 12, 4, 15, 13, 8, 11, 5, 6, 15, 0, 3, 4, 7, 2, 12, 1, 10, 14, 9, 10, 6, 9, 0, 12, 11, 7, 13, 15, 1, 3, 14, 5, 2, 8, 4, 3, 15, 0, 6, 10, 10, 13, 8, 9, 4, 5, 11, 12, 7, 2, 14},
            {2, 12, 4, 1, 7, 10, 11, 6, 8, 5, 3, 15, 13, 0, 14, 9, 14, 11, 2, 12, 4, 7, 13, 1, 5, 0, 15, 10, 3, 9, 8, 6, 4, 2, 1, 11, 10, 13, 7, 8, 15, 9, 12, 5, 6, 3, 0, 14, 11, 8, 12, 7, 1, 14, 2, 13, 6, 15, 0, 9, 10, 4, 5, 3},
            {12, 1, 10, 15, 9, 2, 6, 8, 0, 13, 3, 4, 14, 7, 5, 11, 10, 15, 4, 2, 7, 12, 9, 5, 6, 1, 13, 14, 0, 11, 3, 8, 9, 14, 15, 5, 2, 8, 12, 3, 7, 0, 4, 10, 1, 13, 11, 6, 4, 3, 2, 12, 9, 5, 15, 10, 11, 14, 1, 7, 6, 0, 8, 13},
            {4, 11, 2, 14, 15, 0, 8, 13, 3, 12, 9, 7, 5, 10, 6, 1, 13, 0, 11, 7, 4, 9, 1, 10, 14, 3, 5, 12, 2, 15, 8, 6, 1, 4, 11, 13, 12, 3, 7, 14, 10, 15, 6, 8, 0, 5, 9, 2, 6, 11, 13, 8, 1, 4, 10, 7, 9, 5, 0, 15, 14, 2, 3, 12},
            {13, 2, 8, 4, 6, 15, 11, 1, 10, 9, 3, 14, 5, 0, 12, 7, 1, 15, 13, 8, 10, 3, 7, 4, 12, 5, 6, 11, 0, 14, 9, 2, 7, 11, 4, 1, 9, 12, 14, 2, 0, 6, 10, 13, 15, 3, 5, 8, 2, 1, 14, 7, 4, 10, 8, 13, 15, 12, 9, 0, 3, 5, 6, 11},
    };
    private static final int[] QRC_KEY_RND_SHIFT = {1, 1, 2, 2, 2, 2, 2, 2, 1, 2, 2, 2, 2, 2, 2, 1};
    private static final int[] QRC_KEY_PERM_C = {56, 48, 40, 32, 24, 16, 8, 0, 57, 49, 41, 33, 25, 17, 9, 1, 58, 50, 42, 34, 26, 18, 10, 2, 59, 51, 43, 35};
    private static final int[] QRC_KEY_PERM_D = {62, 54, 46, 38, 30, 22, 14, 6, 61, 53, 45, 37, 29, 21, 13, 5, 60, 52, 44, 36, 28, 20, 12, 4, 27, 19, 11, 3};
    private static final int[] QRC_KEY_COMPRESSION = {13, 16, 10, 23, 0, 4, 2, 27, 14, 5, 20, 9, 22, 18, 11, 3, 25, 7, 15, 6, 26, 19, 12, 1, 40, 51, 30, 36, 46, 54, 29, 39, 50, 44, 32, 47, 43, 48, 38, 55, 33, 52, 45, 41, 49, 35, 28, 31};
    // QRC 固定密钥：!@#)(*$%123ZXC!@!@#)(NHL
    private static final byte[] QRC_KEY = {
            0x21, 0x40, 0x23, 0x29, 0x28, 0x2a, 0x24, 0x25, 0x31, 0x32, 0x33, 0x5a,
            0x58, 0x43, 0x21, 0x40, 0x21, 0x40, 0x23, 0x29, 0x28, 0x4e, 0x48, 0x4c,
    };

    /**
     * 解密 QQ QRC 歌词 hex 串，返回解密解压后的原文（XML 包裹的逐字歌词）；
     * 输入为空/奇数长/解压失败返回空串。
     */
    public static String decodeQrc(String hexData) {
        if (hexData == null || hexData.isEmpty() || hexData.length() % 2 != 0) return "";
        byte[] encrypted = new byte[hexData.length() / 2];
        for (int i = 0; i < encrypted.length; i++) {
            int hi = Character.digit(hexData.charAt(i * 2), 16);
            int lo = Character.digit(hexData.charAt(i * 2 + 1), 16);
            if (hi < 0 || lo < 0) return "";
            encrypted[i] = (byte) ((hi << 4) | lo);
        }
        byte[][][] schedule = qrcTripleDesKeySetup(QRC_KEY);
        byte[] block = new byte[8];
        byte[] input = new byte[8];
        for (int i = 0; i + 8 <= encrypted.length; i += 8) {
            System.arraycopy(encrypted, i, input, 0, 8);
            qrcTripleDesCrypt(input, schedule, block);
            System.arraycopy(block, 0, encrypted, i, 8);
        }
        try {
            // 尾部可能有不完整块残留，InflaterInputStream 读到流尾即止（对应官方 Z_SYNC_FLUSH 容忍）
            return inflateToString(encrypted, 0, encrypted.length);
        } catch (Exception e) {
            return "";
        }
    }

    private static int qrcBitnum(byte[] a, int b, int c) {
        return ((a[(b / 32) * 4 + 3 - ((b % 32) / 8)] >>> (7 - (b % 8))) & 1) << c;
    }

    private static int qrcBitnumIntr(int a, int b, int c) {
        return ((a >>> (31 - b)) & 1) << c;
    }

    private static int qrcBitnumIntl(int a, int b, int c) {
        return ((a << b) & 0x80000000) >>> c;
    }

    private static int qrcSboxBit(int a) {
        return (a & 32) | ((a & 31) >>> 1) | ((a & 1) << 4);
    }

    /** 初始置换，返回 [s0, s1]。 */
    private static int[] qrcInitialPermutation(byte[] input) {
        int s0 = qrcBitnum(input, 57, 31) | qrcBitnum(input, 49, 30) | qrcBitnum(input, 41, 29) | qrcBitnum(input, 33, 28)
                | qrcBitnum(input, 25, 27) | qrcBitnum(input, 17, 26) | qrcBitnum(input, 9, 25) | qrcBitnum(input, 1, 24)
                | qrcBitnum(input, 59, 23) | qrcBitnum(input, 51, 22) | qrcBitnum(input, 43, 21) | qrcBitnum(input, 35, 20)
                | qrcBitnum(input, 27, 19) | qrcBitnum(input, 19, 18) | qrcBitnum(input, 11, 17) | qrcBitnum(input, 3, 16)
                | qrcBitnum(input, 61, 15) | qrcBitnum(input, 53, 14) | qrcBitnum(input, 45, 13) | qrcBitnum(input, 37, 12)
                | qrcBitnum(input, 29, 11) | qrcBitnum(input, 21, 10) | qrcBitnum(input, 13, 9) | qrcBitnum(input, 5, 8)
                | qrcBitnum(input, 63, 7) | qrcBitnum(input, 55, 6) | qrcBitnum(input, 47, 5) | qrcBitnum(input, 39, 4)
                | qrcBitnum(input, 31, 3) | qrcBitnum(input, 23, 2) | qrcBitnum(input, 15, 1) | qrcBitnum(input, 7, 0);
        int s1 = qrcBitnum(input, 56, 31) | qrcBitnum(input, 48, 30) | qrcBitnum(input, 40, 29) | qrcBitnum(input, 32, 28)
                | qrcBitnum(input, 24, 27) | qrcBitnum(input, 16, 26) | qrcBitnum(input, 8, 25) | qrcBitnum(input, 0, 24)
                | qrcBitnum(input, 58, 23) | qrcBitnum(input, 50, 22) | qrcBitnum(input, 42, 21) | qrcBitnum(input, 34, 20)
                | qrcBitnum(input, 26, 19) | qrcBitnum(input, 18, 18) | qrcBitnum(input, 10, 17) | qrcBitnum(input, 2, 16)
                | qrcBitnum(input, 60, 15) | qrcBitnum(input, 52, 14) | qrcBitnum(input, 44, 13) | qrcBitnum(input, 36, 12)
                | qrcBitnum(input, 28, 11) | qrcBitnum(input, 20, 10) | qrcBitnum(input, 12, 9) | qrcBitnum(input, 4, 8)
                | qrcBitnum(input, 62, 7) | qrcBitnum(input, 54, 6) | qrcBitnum(input, 46, 5) | qrcBitnum(input, 38, 4)
                | qrcBitnum(input, 30, 3) | qrcBitnum(input, 22, 2) | qrcBitnum(input, 14, 1) | qrcBitnum(input, 6, 0);
        return new int[]{s0, s1};
    }

    /** 逆置换：将 s0/s1 写回 8 字节 out。 */
    private static void qrcInversePermutation(int s0, int s1, byte[] out) {
        out[3] = (byte) (qrcBitnumIntr(s1, 7, 7) | qrcBitnumIntr(s0, 7, 6) | qrcBitnumIntr(s1, 15, 5) | qrcBitnumIntr(s0, 15, 4)
                | qrcBitnumIntr(s1, 23, 3) | qrcBitnumIntr(s0, 23, 2) | qrcBitnumIntr(s1, 31, 1) | qrcBitnumIntr(s0, 31, 0));
        out[2] = (byte) (qrcBitnumIntr(s1, 6, 7) | qrcBitnumIntr(s0, 6, 6) | qrcBitnumIntr(s1, 14, 5) | qrcBitnumIntr(s0, 14, 4)
                | qrcBitnumIntr(s1, 22, 3) | qrcBitnumIntr(s0, 22, 2) | qrcBitnumIntr(s1, 30, 1) | qrcBitnumIntr(s0, 30, 0));
        out[1] = (byte) (qrcBitnumIntr(s1, 5, 7) | qrcBitnumIntr(s0, 5, 6) | qrcBitnumIntr(s1, 13, 5) | qrcBitnumIntr(s0, 13, 4)
                | qrcBitnumIntr(s1, 21, 3) | qrcBitnumIntr(s0, 21, 2) | qrcBitnumIntr(s1, 29, 1) | qrcBitnumIntr(s0, 29, 0));
        out[0] = (byte) (qrcBitnumIntr(s1, 4, 7) | qrcBitnumIntr(s0, 4, 6) | qrcBitnumIntr(s1, 12, 5) | qrcBitnumIntr(s0, 12, 4)
                | qrcBitnumIntr(s1, 20, 3) | qrcBitnumIntr(s0, 20, 2) | qrcBitnumIntr(s1, 28, 1) | qrcBitnumIntr(s0, 28, 0));
        out[7] = (byte) (qrcBitnumIntr(s1, 3, 7) | qrcBitnumIntr(s0, 3, 6) | qrcBitnumIntr(s1, 11, 5) | qrcBitnumIntr(s0, 11, 4)
                | qrcBitnumIntr(s1, 19, 3) | qrcBitnumIntr(s0, 19, 2) | qrcBitnumIntr(s1, 27, 1) | qrcBitnumIntr(s0, 27, 0));
        out[6] = (byte) (qrcBitnumIntr(s1, 2, 7) | qrcBitnumIntr(s0, 2, 6) | qrcBitnumIntr(s1, 10, 5) | qrcBitnumIntr(s0, 10, 4)
                | qrcBitnumIntr(s1, 18, 3) | qrcBitnumIntr(s0, 18, 2) | qrcBitnumIntr(s1, 26, 1) | qrcBitnumIntr(s0, 26, 0));
        out[5] = (byte) (qrcBitnumIntr(s1, 1, 7) | qrcBitnumIntr(s0, 1, 6) | qrcBitnumIntr(s1, 9, 5) | qrcBitnumIntr(s0, 9, 4)
                | qrcBitnumIntr(s1, 17, 3) | qrcBitnumIntr(s0, 17, 2) | qrcBitnumIntr(s1, 25, 1) | qrcBitnumIntr(s0, 25, 0));
        out[4] = (byte) (qrcBitnumIntr(s1, 0, 7) | qrcBitnumIntr(s0, 0, 6) | qrcBitnumIntr(s1, 8, 5) | qrcBitnumIntr(s0, 8, 4)
                | qrcBitnumIntr(s1, 16, 3) | qrcBitnumIntr(s0, 16, 2) | qrcBitnumIntr(s1, 24, 1) | qrcBitnumIntr(s0, 24, 0));
    }

    /** Feistel 轮函数 f(state, key)。 */
    private static int qrcDesF(int state, byte[] key) {
        int t1 = qrcBitnumIntl(state, 31, 0) | ((state & 0xF0000000) >>> 1) | qrcBitnumIntl(state, 4, 5)
                | qrcBitnumIntl(state, 3, 6) | ((state & 0x0F000000) >>> 3) | qrcBitnumIntl(state, 8, 11)
                | qrcBitnumIntl(state, 7, 12) | ((state & 0x00F00000) >>> 5) | qrcBitnumIntl(state, 12, 17)
                | qrcBitnumIntl(state, 11, 18) | ((state & 0x000F0000) >>> 7) | qrcBitnumIntl(state, 16, 23);
        int t2 = qrcBitnumIntl(state, 15, 0) | ((state & 0x0000F000) << 15) | qrcBitnumIntl(state, 20, 5)
                | qrcBitnumIntl(state, 19, 6) | ((state & 0x00000F00) << 13) | qrcBitnumIntl(state, 24, 11)
                | qrcBitnumIntl(state, 23, 12) | ((state & 0x000000F0) << 11) | qrcBitnumIntl(state, 28, 17)
                | qrcBitnumIntl(state, 27, 18) | ((state & 0x0000000F) << 9) | qrcBitnumIntl(state, 0, 23);
        int[] lrg = {(t1 >>> 24) & 0xFF, (t1 >>> 16) & 0xFF, (t1 >>> 8) & 0xFF,
                (t2 >>> 24) & 0xFF, (t2 >>> 16) & 0xFF, (t2 >>> 8) & 0xFF};
        for (int i = 0; i < 6; i++) lrg[i] ^= key[i] & 0xFF;
        int s = (QRC_SBOX[0][qrcSboxBit(lrg[0] >>> 2)] << 28)
                | (QRC_SBOX[1][qrcSboxBit(((lrg[0] & 0x03) << 4) | (lrg[1] >>> 4))] << 24)
                | (QRC_SBOX[2][qrcSboxBit(((lrg[1] & 0x0F) << 2) | (lrg[2] >>> 6))] << 20)
                | (QRC_SBOX[3][qrcSboxBit(lrg[2] & 0x3F)] << 16)
                | (QRC_SBOX[4][qrcSboxBit(lrg[3] >>> 2)] << 12)
                | (QRC_SBOX[5][qrcSboxBit(((lrg[3] & 0x03) << 4) | (lrg[4] >>> 4))] << 8)
                | (QRC_SBOX[6][qrcSboxBit(((lrg[4] & 0x0F) << 2) | (lrg[5] >>> 6))] << 4)
                | QRC_SBOX[7][qrcSboxBit(lrg[5] & 0x3F)];
        return qrcBitnumIntl(s, 15, 0) | qrcBitnumIntl(s, 6, 1) | qrcBitnumIntl(s, 19, 2) | qrcBitnumIntl(s, 20, 3)
                | qrcBitnumIntl(s, 28, 4) | qrcBitnumIntl(s, 11, 5) | qrcBitnumIntl(s, 27, 6) | qrcBitnumIntl(s, 16, 7)
                | qrcBitnumIntl(s, 0, 8) | qrcBitnumIntl(s, 14, 9) | qrcBitnumIntl(s, 22, 10) | qrcBitnumIntl(s, 25, 11)
                | qrcBitnumIntl(s, 4, 12) | qrcBitnumIntl(s, 17, 13) | qrcBitnumIntl(s, 30, 14) | qrcBitnumIntl(s, 9, 15)
                | qrcBitnumIntl(s, 1, 16) | qrcBitnumIntl(s, 7, 17) | qrcBitnumIntl(s, 23, 18) | qrcBitnumIntl(s, 13, 19)
                | qrcBitnumIntl(s, 31, 20) | qrcBitnumIntl(s, 26, 21) | qrcBitnumIntl(s, 2, 22) | qrcBitnumIntl(s, 8, 23)
                | qrcBitnumIntl(s, 18, 24) | qrcBitnumIntl(s, 12, 25) | qrcBitnumIntl(s, 29, 26) | qrcBitnumIntl(s, 5, 27)
                | qrcBitnumIntl(s, 21, 28) | qrcBitnumIntl(s, 10, 29) | qrcBitnumIntl(s, 3, 30) | qrcBitnumIntl(s, 24, 31);
    }

    /** 单次 DES 加/解密一个 8 字节分组（schedule 为 16x6 轮密钥）。 */
    private static void qrcDesCrypt(byte[] input, byte[][] schedule, byte[] output) {
        int[] state = qrcInitialPermutation(input);
        int s0 = state[0];
        int s1 = state[1];
        for (int i = 0; i < 15; i++) {
            int prev = s1;
            s1 = qrcDesF(s1, schedule[i]) ^ s0;
            s0 = prev;
        }
        s0 = qrcDesF(s1, schedule[15]) ^ s0;
        qrcInversePermutation(s0, s1, output);
    }

    /** 生成 16 轮子密钥；decrypt=true 时轮序逆排。key 为 8 字节切片（offset 起）。 */
    private static byte[][] qrcKeySchedule(byte[] key, int offset, boolean decrypt) {
        byte[][] schedule = new byte[16][6];
        byte[] slice = new byte[8];
        System.arraycopy(key, offset, slice, 0, 8);
        int c = 0;
        int d = 0;
        for (int i = 0; i < 28; i++) {
            c |= qrcBitnum(slice, QRC_KEY_PERM_C[i], 31 - i);
            d |= qrcBitnum(slice, QRC_KEY_PERM_D[i], 31 - i);
        }
        for (int i = 0; i < 16; i++) {
            int shift = QRC_KEY_RND_SHIFT[i];
            c = ((c << shift) | (c >>> (28 - shift))) & 0xFFFFFFF0;
            d = ((d << shift) | (d >>> (28 - shift))) & 0xFFFFFFF0;
            int togen = decrypt ? 15 - i : i;
            for (int j = 0; j < 24; j++) {
                schedule[togen][j / 8] |= (byte) qrcBitnumIntr(c, QRC_KEY_COMPRESSION[j], 7 - (j % 8));
            }
            for (int j = 24; j < 48; j++) {
                schedule[togen][j / 8] |= (byte) qrcBitnumIntr(d, QRC_KEY_COMPRESSION[j] - 27, 7 - (j % 8));
            }
        }
        return schedule;
    }

    /** 3DES（EDE3）解密密钥编排，返回 3 组 schedule。 */
    private static byte[][][] qrcTripleDesKeySetup(byte[] key) {
        return new byte[][][]{
                qrcKeySchedule(key, 16, true),
                qrcKeySchedule(key, 8, false),
                qrcKeySchedule(key, 0, true),
        };
    }

    private static void qrcTripleDesCrypt(byte[] input, byte[][][] schedule, byte[] output) {
        byte[] buf = new byte[8];
        qrcDesCrypt(input, schedule[0], buf);
        qrcDesCrypt(buf, schedule[1], output);
        qrcDesCrypt(output, schedule[2], buf);
        System.arraycopy(buf, 0, output, 0, 8);
    }

    // ================= 封面 =================

    // 官方 kw/pic.js（changes18 实测：https 可用；rid 带 MUSIC_ 前缀返回
    // NO_PIC 必须剥掉；返回的 http://imgN.kwcdn... 由 normalizeImgUrl
    // 改写到 imgN.kuwo.cn 的 https 同路径，kwcdn 本身不支持 TLS）
    private static String picKw(LxSong song) throws Exception {
        String rid = song.songmid == null ? "" : song.songmid.trim().replace("MUSIC_", "");
        if (rid.isEmpty()) return "";
        String url = "https://artistpicserver.kuwo.cn/pic.web?corp=kuwo&type=rid_pic&pictype=500&size=500&rid=" + rid;
        String body = get(url, headers("User-Agent", UA_MOBILE)).trim();
        int newline = body.indexOf('\n');
        if (newline > 0) body = body.substring(0, newline).trim();
        return body.startsWith("http") ? body : "";
    }

    // 官方 kg/pic.js（官方带固定 token，这里不带尽力而为，失败返回空串）
    private static String picKg(LxSong song) {
        try {
            JsonObject resource = new JsonObject();
            resource.addProperty("album_audio_id", parseLong(song.songmid));
            resource.addProperty("album_id", song.albumId);
            resource.addProperty("hash", song.hash);
            resource.addProperty("id", 0);
            resource.addProperty("name", song.singer + " - " + song.name + ".mp3");
            resource.addProperty("type", "audio");
            JsonArray resources = new JsonArray();
            resources.add(resource);
            JsonObject body = new JsonObject();
            body.addProperty("appid", 1001);
            body.addProperty("area_code", "1");
            body.addProperty("behavior", "play");
            body.addProperty("clientver", "9020");
            body.addProperty("need_hash_offset", 1);
            body.addProperty("relate", 1);
            body.add("resource", resources);
            body.addProperty("userid", 2626431536L);
            body.addProperty("vip", 1);
            Map<String, String> h = headers(
                    "KG-RC", "1",
                    "KG-THash", "expand_search_manager.cpp:852736169:451",
                    "User-Agent", "KuGou2012-9020-ExpandSearchManager");
            JsonObject root = parseObj(postJson("http://media.store.kugou.com/v1/get_res_privilege", h, body.toString()));
            JsonArray data = arr(root, "data");
            if (data == null || data.size() == 0 || obj(data.get(0)) == null) return "";
            JsonObject info = obj(obj(data.get(0)), "info");
            if (info == null) return "";
            String img = str(info, "image");
            JsonArray imgsize = arr(info, "imgsize");
            if (imgsize != null && imgsize.size() > 0) {
                img = img.replace("{size}", imgsize.get(0).getAsString());
            } else {
                img = img.replace("{size}", "200");
            }
            return img;
        } catch (Exception e) {
            return "";
        }
    }

    private static String picWy(LxSong song) throws Exception {
        JsonObject param = new JsonObject();
        param.addProperty("c", "[{\"id\":" + song.songmid + "}]");
        param.addProperty("ids", "[" + song.songmid + "]");
        JsonObject root = wyWeapi("https://music.163.com/weapi/v3/song/detail", param);
        JsonArray songs = arr(root, "songs");
        if (songs == null || songs.size() == 0 || obj(songs.get(0)) == null) return "";
        JsonObject al = obj(obj(songs.get(0)), "al");
        return al == null ? "" : str(al, "picUrl");
    }

    private static String picMg(LxSong song) throws Exception {
        JsonObject item = mgLookup(song);
        if (item == null) return "";
        return mgImg(str(item, "img3"), str(item, "img2"), str(item, "img1"));
    }

    // ================= 热搜 / 搜索建议 =================

    // 官方 kw/hotSearch.js
    private static List<String> hotSearchKw() throws Exception {
        String url = "http://hotword.kuwo.cn/hotword.s?prod=kwplayer_ar_9.3.0.1&corp=kuwo&newver=2&vipver=9.3.0.1"
                + "&source=kwplayer_ar_9.3.0.1_40.apk&p2p=1&notrace=0&uid=0&plat=kwplayer_ar&rformat=json&encoding=utf8&tabid=1";
        JsonObject root = parseObj(get(url, headers("User-Agent", "Dalvik/2.1.0 (Linux; U; Android 9;)")));
        List<String> list = new ArrayList<>();
        for (JsonElement el : arr(root, "tagvalue")) {
            String key = str(obj(el), "key");
            if (!key.isEmpty()) list.add(decodeName(key));
        }
        return list;
    }

    // 官方 kg/hotSearch.js
    private static List<String> hotSearchKg() throws Exception {
        String url = "http://gateway.kugou.com/api/v3/search/hot_tab?signature=ee44edb9d7155821412d220bcaf509dd&appid=1005&clientver=10026&plat=0";
        Map<String, String> h = headers(
                "dfid", "1ssiv93oVqMp27cirf2CvoF1",
                "mid", "156798703528610303473757548878786007104",
                "clienttime", "1584257267",
                "x-router", "msearch.kugou.com",
                "User-Agent", "Android9-AndroidPhone-10020-130-0-searchrecommendprotocol-wifi",
                "kg-rc", "1");
        JsonObject root = parseObj(get(url, h));
        List<String> list = new ArrayList<>();
        for (JsonElement el : arr(obj(root, "data"), "list")) {
            for (JsonElement k : arr(obj(el), "keywords")) {
                String word = str(obj(k), "keyword");
                if (!word.isEmpty()) list.add(decodeName(word));
            }
        }
        return list;
    }

    // 官方 tx/hotSearch.js
    private static List<String> hotSearchTx() throws Exception {
        JsonObject param = new JsonObject();
        param.addProperty("search_id", "");
        param.addProperty("uin", 0);
        JsonObject hotkey = new JsonObject();
        hotkey.addProperty("method", "GetHotkeyForQQMusicPC");
        hotkey.addProperty("module", "tencent_musicsoso_hotkey.HotkeyService");
        hotkey.add("param", param);
        JsonObject comm = new JsonObject();
        comm.addProperty("ct", "19");
        comm.addProperty("cv", "1803");
        comm.addProperty("guid", "0");
        comm.addProperty("patch", "118");
        comm.addProperty("psrf_access_token_expiresAt", 0);
        comm.addProperty("psrf_qqaccess_token", "");
        comm.addProperty("psrf_qqopenid", "");
        comm.addProperty("psrf_qqunionid", "");
        comm.addProperty("tmeAppID", "qqmusic");
        comm.addProperty("tmeLoginType", 0);
        comm.addProperty("uin", "0");
        comm.addProperty("wid", "0");
        JsonObject data = new JsonObject();
        data.add("comm", comm);
        data.add("hotkey", hotkey);
        JsonObject root = parseObj(postJson("https://u.y.qq.com/cgi-bin/musicu.fcg",
                headers("User-Agent", UA_PC, "Referer", "https://y.qq.com/portal/player.html"), data.toString()));
        List<String> list = new ArrayList<>();
        for (JsonElement el : arr(obj(obj(root, "hotkey"), "data"), "vec_hotkey")) {
            String query = str(obj(el), "query");
            if (!query.isEmpty()) list.add(decodeName(query));
        }
        return list;
    }

    // 官方 wy/hotSearch.js（eapi）
    private static List<String> hotSearchWy() throws Exception {
        JsonObject param = new JsonObject();
        param.addProperty("id", "HOT_SEARCH_SONG#@#");
        JsonObject root = wyEapi("/api/search/chart/detail", param);
        List<String> list = new ArrayList<>();
        for (JsonElement el : arr(obj(root, "data"), "itemList")) {
            String word = str(obj(el), "searchWord");
            if (!word.isEmpty()) list.add(word);
        }
        return list;
    }

    // 官方 mg/hotSearch.js
    private static List<String> hotSearchMg() throws Exception {
        JsonObject root = parseObj(get("http://jadeite.migu.cn:7090/music_search/v3/search/hotword",
                headers("User-Agent", UA_MOBILE)));
        List<String> list = new ArrayList<>();
        JsonArray hotwords = arr(obj(root, "data"), "hotwords");
        if (hotwords.size() > 0) {
            for (JsonElement el : arr(obj(hotwords.get(0)), "hotwordList")) {
                JsonObject item = obj(el);
                if (item != null && "song".equals(str(item, "resourceType"))) {
                    String word = str(item, "word");
                    if (!word.isEmpty()) list.add(word);
                }
            }
        }
        return list;
    }

    // 官方 kw/tipSearch.js
    private static List<String> tipSearchKw(String keyword) throws Exception {
        // https 证书链在部分环境校验失败，http 与酷我其它接口一致可用
        String url = "http://tips.kuwo.cn/t.s?corp=kuwo&newver=3&p2p=1&notrace=0&c=mbox&w=" + enc(keyword)
                + "&encoding=utf8&rformat=json";
        JsonObject root = parseObj(get(url, headers("User-Agent", UA_MOBILE, "Referer", "http://www.kuwo.cn/")));
        List<String> list = new ArrayList<>();
        for (JsonElement el : arr(root, "WORDITEMS")) {
            String word = str(obj(el), "RELWORD");
            if (!word.isEmpty()) list.add(decodeName(word));
        }
        return list;
    }

    // 官方 kg/tipSearch.js（官方 createHttpFetch 返回 body.data，故取 data[0]）
    private static List<String> tipSearchKg(String keyword) throws Exception {
        String url = "https://searchtip.kugou.com/getSearchTip?MusicTipCount=10&keyword=" + enc(keyword);
        JsonObject root = parseObj(get(url, headers("User-Agent", UA_PC, "Referer", "https://www.kugou.com/")));
        List<String> list = new ArrayList<>();
        JsonArray data = arr(root, "data");
        if (data.size() > 0) {
            for (JsonElement el : arr(obj(data.get(0)), "RecordDatas")) {
                String word = str(obj(el), "HintInfo");
                if (!word.isEmpty()) list.add(decodeName(word));
            }
        }
        return list;
    }

    // 官方 tx/tipSearch.js（smartbox，取歌曲建议拼 "歌名 - 歌手"）
    private static List<String> tipSearchTx(String keyword) throws Exception {
        String url = "https://c.y.qq.com/splcloud/fcgi-bin/smartbox_new.fcg?is_xml=0&format=json&key=" + enc(keyword)
                + "&loginUin=0&hostUin=0&inCharset=utf8&outCharset=utf-8&notice=0&platform=yqq&needNewCode=0";
        JsonObject root = parseObj(get(url, headers("User-Agent", UA_PC,
                "Referer", "https://y.qq.com/portal/player.html")));
        List<String> list = new ArrayList<>();
        JsonObject song = obj(obj(root, "data"), "song");
        for (JsonElement el : arr(song, "itemlist")) {
            JsonObject item = obj(el);
            if (item == null || str(item, "name").isEmpty()) continue;
            String singer = str(item, "singer");
            list.add(decodeName(str(item, "name")) + (singer.isEmpty() ? "" : " - " + decodeName(singer)));
        }
        return list;
    }

    // 官方 wy/tipSearch.js（weapi suggest/web）
    private static List<String> tipSearchWy(String keyword) throws Exception {
        JsonObject param = new JsonObject();
        param.addProperty("s", keyword);
        JsonObject root = wyWeapi("https://music.163.com/weapi/search/suggest/web", param);
        List<String> list = new ArrayList<>();
        for (JsonElement el : arr(obj(root, "result"), "songs")) {
            JsonObject item = obj(el);
            if (item == null || str(item, "name").isEmpty()) continue;
            String singer = joinNames(arr(item, "artists"), "name");
            list.add(str(item, "name") + (singer.isEmpty() ? "" : " - " + singer));
        }
        return list;
    }

    // 官方 mg/tipSearch.js 的 music.migu.cn/v3/api/search/suggest 已下线（返回网页），
    // 改用咪咕搜索接口取歌曲拼 "歌名 - 歌手" 作建议。
    private static List<String> tipSearchMg(String keyword) throws Exception {
        List<String> list = new ArrayList<>();
        for (LxSong song : searchMg(keyword, 1, 10)) {
            list.add(song.name + (song.singer.isEmpty() ? "" : " - " + song.singer));
            if (list.size() >= 10) break;
        }
        return list;
    }

    // ================= 专辑 / 歌手搜索 =================

    private static Album newAlbum(String source) {
        Album album = new Album();
        album.source = source;
        return album;
    }

    private static Singer newSinger(String source) {
        Singer singer = new Singer();
        singer.source = source;
        return singer;
    }

    /** 去掉 QQ 搜索高亮标签 <em>...</em> 并解实体。 */
    private static String stripTags(String s) {
        return decodeName(s == null ? "" : s.replaceAll("<[^>]+>", ""));
    }

    // 酷我专辑搜索：r.s ft=album&stype=albumlist（单引号伪 JSON，albumlist 数组）
    private static List<Album> searchAlbumKw(String keyword, int page, int limit) throws Exception {
        String url = "http://search.kuwo.cn/r.s?all=" + enc(keyword) + "&pn=" + (page - 1) + "&rn=" + limit
                + "&encoding=utf8&rformat=json&ft=album&stype=albumlist";
        JsonObject root = parseKwObj(get(url, headers("User-Agent", UA_MOBILE)));
        List<Album> list = new ArrayList<>();
        for (JsonElement el : arr(root, "albumlist")) {
            JsonObject item = obj(el);
            if (item == null) continue;
            Album album = newAlbum("kw");
            album.id = str(item, "albumid");
            if (album.id.isEmpty()) album.id = str(item, "id");
            album.name = decodeName(str(item, "name"));
            album.singer = decodeName(str(item, "artist")).replace("&", "、");
            album.img = str(item, "hts_img");
            if (album.img.isEmpty()) album.img = str(item, "img");
            album.total = parseInt(str(item, "songnum"));
            album.desc = decodeName(str(item, "info"));
            if (!album.id.isEmpty()) list.add(album);
        }
        return list;
    }

    // 酷我歌手搜索：r.s ft=artist（abslist，封面 BASEPICPATH+PICPATH）
    private static List<Singer> searchSingerKw(String keyword, int page, int limit) throws Exception {
        String url = "http://search.kuwo.cn/r.s?client=kt&all=" + enc(keyword) + "&pn=" + (page - 1) + "&rn=" + limit
                + "&uid=794762570&ver=kwplayer_ar_9.2.2.1&vipver=1&show_copyright_off=1&newver=1"
                + "&ft=artist&cluster=0&strategy=2012&encoding=utf8&rformat=json&vermerge=1&mobi=1&issubtitle=1";
        JsonObject root = parseObj(get(url, headers("User-Agent", UA_MOBILE)));
        String basePic = str(root, "BASEPICPATH");
        List<Singer> list = new ArrayList<>();
        for (JsonElement el : arr(root, "abslist")) {
            JsonObject item = obj(el);
            if (item == null) continue;
            Singer singer = newSinger("kw");
            singer.id = str(item, "ARTISTID");
            singer.name = decodeName(str(item, "ARTIST"));
            String pic = str(item, "PICPATH");
            singer.img = pic.isEmpty() ? "" : (pic.startsWith("http") ? pic : basePic + pic);
            singer.songCount = parseInt(str(item, "SONGNUM"));
            singer.albumCount = parseInt(str(item, "ALBUMNUM"));
            singer.desc = decodeName(str(item, "desc"));
            if (!singer.id.isEmpty()) list.add(singer);
        }
        return list;
    }

    // 酷狗专辑搜索：mobilecdn api/v3/search/album
    private static List<Album> searchAlbumKg(String keyword, int page, int limit) throws Exception {
        String url = "http://mobilecdn.kugou.com/api/v3/search/album?format=json&keyword=" + enc(keyword)
                + "&page=" + page + "&pagesize=" + limit + "&showtype=1";
        JsonObject root = parseObj(get(url, headers("User-Agent", UA_MOBILE)));
        List<Album> list = new ArrayList<>();
        for (JsonElement el : arr(obj(root, "data"), "info")) {
            JsonObject item = obj(el);
            if (item == null) continue;
            Album album = newAlbum("kg");
            album.id = str(item, "albumid");
            album.name = decodeName(str(item, "albumname"));
            album.singer = decodeName(str(item, "singername"));
            album.img = str(item, "imgurl").replace("{size}", "240");
            album.total = parseInt(str(item, "songcount"));
            album.desc = decodeName(str(item, "intro"));
            if (!album.id.isEmpty()) list.add(album);
        }
        return list;
    }

    // 酷狗歌手搜索：mobilecdn api/v3/search/singer（只有 id+名，无封面/计数）
    private static List<Singer> searchSingerKg(String keyword, int page, int limit) throws Exception {
        String url = "http://mobilecdn.kugou.com/api/v3/search/singer?format=json&keyword=" + enc(keyword)
                + "&page=" + page + "&pagesize=" + limit + "&showtype=1";
        JsonObject root = parseObj(get(url, headers("User-Agent", UA_MOBILE)));
        List<Singer> list = new ArrayList<>();
        JsonElement data = root.get("data");
        if (data != null && data.isJsonArray()) {
            for (JsonElement el : data.getAsJsonArray()) {
                JsonObject item = obj(el);
                if (item == null) continue;
                Singer singer = newSinger("kg");
                singer.id = str(item, "singerid");
                singer.name = decodeName(str(item, "singername"));
                if (!singer.id.isEmpty() && !"0".equals(singer.id)) list.add(singer);
                if (list.size() >= limit) break;
            }
        }
        return list;
    }

    // QQ 专辑搜索：DoSearchForQQMusicDesktop search_type=2
    private static List<Album> searchAlbumTx(String keyword, int page, int limit) throws Exception {
        JsonObject body = txSearchBody(keyword, page, limit, 2);
        List<Album> list = new ArrayList<>();
        for (JsonElement el : arr(obj(body, "album"), "list")) {
            JsonObject item = obj(el);
            if (item == null) continue;
            Album album = newAlbum("tx");
            album.id = str(item, "albumMID");
            album.name = stripTags(str(item, "albumName"));
            album.singer = stripTags(str(item, "singerName"));
            album.img = str(item, "albumPic");
            if (album.img.isEmpty()) album.img = txImg(album.id, "");
            album.desc = str(item, "publicTime");
            if (!album.id.isEmpty()) list.add(album);
        }
        return list;
    }

    // QQ 歌手搜索：search_type=1
    private static List<Singer> searchSingerTx(String keyword, int page, int limit) throws Exception {
        JsonObject body = txSearchBody(keyword, page, limit, 1);
        List<Singer> list = new ArrayList<>();
        for (JsonElement el : arr(obj(body, "singer"), "list")) {
            JsonObject item = obj(el);
            if (item == null) continue;
            Singer singer = newSinger("tx");
            singer.id = str(item, "singerMID");
            singer.name = stripTags(str(item, "singerName"));
            singer.img = str(item, "singerPic");
            singer.songCount = parseInt(str(item, "songNum"));
            singer.albumCount = parseInt(str(item, "albumNum"));
            if (!singer.id.isEmpty()) list.add(singer);
        }
        return list;
    }

    // 网易专辑搜索：cloudsearch type=10
    private static List<Album> searchAlbumWy(String keyword, int page, int limit) throws Exception {
        JsonObject root = wyCloudSearch(keyword, 10, page, limit);
        List<Album> list = new ArrayList<>();
        for (JsonElement el : arr(obj(root, "result"), "albums")) {
            JsonObject item = obj(el);
            if (item == null) continue;
            Album album = newAlbum("wy");
            album.id = str(item, "id");
            album.name = str(item, "name");
            JsonObject artist = obj(item, "artist");
            album.singer = artist == null ? "" : str(artist, "name");
            album.img = str(item, "picUrl");
            album.total = parseInt(str(item, "size"));
            album.desc = str(item, "description");
            if (!album.id.isEmpty()) list.add(album);
        }
        return list;
    }

    // 网易歌手搜索：cloudsearch type=100
    private static List<Singer> searchSingerWy(String keyword, int page, int limit) throws Exception {
        JsonObject root = wyCloudSearch(keyword, 100, page, limit);
        List<Singer> list = new ArrayList<>();
        for (JsonElement el : arr(obj(root, "result"), "artists")) {
            JsonObject item = obj(el);
            if (item == null) continue;
            Singer singer = newSinger("wy");
            singer.id = str(item, "id");
            singer.name = str(item, "name");
            singer.img = str(item, "picUrl");
            singer.songCount = parseInt(str(item, "musicSize"));
            singer.albumCount = parseInt(str(item, "albumSize"));
            singer.desc = str(item, "briefDesc");
            if (!singer.id.isEmpty()) list.add(singer);
        }
        return list;
    }

    private static JsonObject wyCloudSearch(String keyword, int type, int page, int limit) throws Exception {
        JsonObject param = new JsonObject();
        param.addProperty("s", keyword);
        param.addProperty("type", type);
        param.addProperty("limit", limit);
        param.addProperty("total", page == 1);
        param.addProperty("offset", limit * (page - 1));
        return wyEapi("/api/cloudsearch/pc", param);
    }

    // 咪咕专辑搜索：searchSwitch album=1
    private static List<Album> searchAlbumMg(String keyword, int page, int limit) throws Exception {
        JsonObject root = mgSearchRaw(keyword, page, limit,
                "{\"song\":0,\"album\":1,\"singer\":0,\"tagSong\":0,\"mvSong\":0,\"bestShow\":0,\"songlist\":0,\"lyricSong\":0}");
        List<Album> list = new ArrayList<>();
        for (JsonElement el : arr(obj(root, "albumResultData"), "result")) {
            JsonObject item = obj(el);
            if (item == null) continue;
            Album album = newAlbum("mg");
            album.id = str(item, "id");
            album.name = str(item, "name");
            album.singer = str(item, "singer");
            album.img = mgFirstImg(arr(item, "imgItems"));
            album.desc = str(item, "desc");
            if (!album.id.isEmpty()) list.add(album);
        }
        return list;
    }

    // 咪咕歌手搜索：searchSwitch singer=1
    private static List<Singer> searchSingerMg(String keyword, int page, int limit) throws Exception {
        JsonObject root = mgSearchRaw(keyword, page, limit,
                "{\"song\":0,\"album\":0,\"singer\":1,\"tagSong\":0,\"mvSong\":0,\"bestShow\":0,\"songlist\":0,\"lyricSong\":0}");
        List<Singer> list = new ArrayList<>();
        for (JsonElement el : arr(obj(root, "singerResultData"), "result")) {
            JsonObject item = obj(el);
            if (item == null) continue;
            Singer singer = newSinger("mg");
            singer.id = str(item, "id");
            singer.name = str(item, "name");
            singer.img = mgFirstImg(arr(item, "singerPicUrl"));
            singer.songCount = parseInt(str(item, "songCount"));
            singer.albumCount = parseInt(str(item, "albumCount"));
            if (!singer.id.isEmpty()) list.add(singer);
        }
        return list;
    }

    private static String mgFirstImg(JsonArray imgs) {
        if (imgs != null && imgs.size() > 0 && obj(imgs.get(0)) != null) {
            return mgImg(str(obj(imgs.get(0)), "img"));
        }
        return "";
    }


    // ================= 歌单搜索（官方各平台 songList.search） =================

    // 酷我歌单搜索：r.s ft=playlist（abslist，伪 JSON 同专辑搜索走 parseKwObj）
    private static List<LxPlaylist> searchSongListKw(String keyword, int page, int limit) throws Exception {
        String url = "http://search.kuwo.cn/r.s?all=" + enc(keyword) + "&pn=" + (page - 1) + "&rn=" + limit
                + "&rformat=json&encoding=utf8&ver=mbox&vipver=MUSIC_8.7.7.0_BCS37&plat=pc"
                + "&devid=28156413&ft=playlist&pay=0&needliveshow=0";
        JsonObject root = parseKwObj(get(url, headers("User-Agent", UA_MOBILE)));
        List<LxPlaylist> list = new ArrayList<>();
        for (JsonElement el : arr(root, "abslist")) {
            JsonObject item = obj(el);
            if (item == null) continue;
            LxPlaylist p = newPlaylist("kw");
            p.id = str(item, "playlistid");
            if (p.id.isEmpty()) p.id = str(item, "id");
            p.name = decodeName(str(item, "name"));
            p.img = str(item, "pic");
            String author = decodeName(str(item, "nickname"));
            String intro = decodeName(str(item, "intro"));
            p.desc = author.isEmpty() ? intro
                    : (intro.isEmpty() ? author : author + " · " + intro);
            p.total = parseInt(str(item, "songnum"));
            p.playCount = formatPlayCount(lng(item, "playcnt"));
            if (!p.id.isEmpty()) list.add(p);
        }
        return list;
    }

    // 酷狗歌单搜索：msearchretry api/v3/search/special（errcode=0，data.info）
    private static List<LxPlaylist> searchSongListKg(String keyword, int page, int limit) throws Exception {
        String url = "http://msearchretry.kugou.com/api/v3/search/special?keyword=" + enc(keyword)
                + "&page=" + page + "&pagesize=" + limit + "&showtype=10&filter=0&version=7910&sver=2";
        JsonObject root = parseObj(get(url, headers("User-Agent", UA_MOBILE)));
        if (!"0".equals(str(root, "errcode"))) {
            throw new Exception("酷狗歌单搜索失败（errcode=" + str(root, "errcode") + "）");
        }
        List<LxPlaylist> list = new ArrayList<>();
        for (JsonElement el : arr(obj(root, "data"), "info")) {
            JsonObject item = obj(el);
            if (item == null) continue;
            LxPlaylist p = newPlaylist("kg");
            String sid = str(item, "specialid");
            p.id = sid.isEmpty() ? "" : "id_" + sid;
            p.name = decodeName(str(item, "specialname"));
            p.img = str(item, "imgurl").replace("{size}", "240");
            String author = decodeName(str(item, "nickname"));
            String intro = decodeName(str(item, "intro"));
            p.desc = author.isEmpty() ? intro
                    : (intro.isEmpty() ? author : author + " · " + intro);
            p.total = parseInt(str(item, "songcount"));
            p.playCount = formatPlayCount(lng(item, "playcount"));
            if (!p.id.isEmpty()) list.add(p);
        }
        return list;
    }

    // QQ 歌单搜索：c.y.qq.com client_music_search_songlist（code 非 0 时官方重试 5 次）
    private static List<LxPlaylist> searchSongListTx(String keyword, int page, int limit) throws Exception {
        String url = "http://c.y.qq.com/soso/fcgi-bin/client_music_search_songlist?page_no=" + (page - 1)
                + "&num_per_page=" + limit + "&format=json&query=" + enc(keyword)
                + "&remoteplace=txt.yqq.playlist&inCharset=utf8&outCharset=utf-8";
        JsonObject root = null;
        for (int i = 0; i < 3; i++) {
            root = parseObj(get(url, headers(
                    "User-Agent", "Mozilla/5.0 (compatible; MSIE 9.0; Windows NT 6.1; WOW64; Trident/5.0)",
                    "Referer", "http://y.qq.com/portal/search.html")));
            if ("0".equals(str(root, "code"))) break;
        }
        if (root == null || !"0".equals(str(root, "code"))) {
            throw new Exception("QQ歌单搜索失败（code=" + str(root, "code") + "）");
        }
        List<LxPlaylist> list = new ArrayList<>();
        for (JsonElement el : arr(obj(root, "data"), "list")) {
            JsonObject item = obj(el);
            if (item == null) continue;
            LxPlaylist p = newPlaylist("tx");
            p.id = str(item, "dissid");
            p.name = decodeName(stripTags(str(item, "dissname")));
            p.img = str(item, "imgurl");
            JsonObject creator = obj(item, "creator");
            String author = creator == null ? "" : decodeName(str(creator, "name"));
            String intro = decodeName(decodeName(str(item, "introduction")))
                    .replace("<br>", "\n");
            p.desc = author.isEmpty() ? intro
                    : (intro.isEmpty() ? author : author + " · " + intro);
            p.total = parseInt(str(item, "song_count"));
            p.playCount = formatPlayCount(lng(item, "listennum"));
            if (!p.id.isEmpty() && !"0".equals(p.id)) list.add(p);
        }
        return list;
    }

    // 网易歌单搜索：cloudsearch type=1000（result.playlists，字段同歌单广场）
    private static List<LxPlaylist> searchSongListWy(String keyword, int page, int limit) throws Exception {
        JsonObject root = wyCloudSearch(keyword, 1000, page, limit);
        if (!"200".equals(str(root, "code"))) {
            throw new Exception("网易歌单搜索失败（code=" + str(root, "code") + "）");
        }
        List<LxPlaylist> list = new ArrayList<>();
        for (JsonElement el : arr(obj(root, "result"), "playlists")) {
            JsonObject item = obj(el);
            if (item == null) continue;
            LxPlaylist p = newPlaylist("wy");
            p.id = str(item, "id");
            p.name = str(item, "name");
            p.img = str(item, "coverImgUrl");
            JsonObject creator = obj(item, "creator");
            String author = creator == null ? "" : str(creator, "nickname");
            String intro = str(item, "description");
            p.desc = author.isEmpty() ? intro
                    : (intro.isEmpty() ? author : author + " · " + intro);
            p.total = parseInt(str(item, "trackCount"));
            p.playCount = formatPlayCount(lng(item, "playCount"));
            if (!p.id.isEmpty()) list.add(p);
        }
        return list;
    }

    // 咪咕歌单搜索：searchSwitch songlist=1（songListResultData.result，官方 filterSongListResult）
    private static List<LxPlaylist> searchSongListMg(String keyword, int page, int limit) throws Exception {
        JsonObject root = mgSearchRaw(keyword, page, limit,
                "{\"song\":0,\"album\":0,\"singer\":0,\"tagSong\":0,\"mvSong\":0,\"bestShow\":0,\"songlist\":1,\"lyricSong\":0}");
        JsonObject data = obj(root, "songListResultData");
        if (data == null) throw new Exception("咪咕歌单搜索失败（无 songListResultData）");
        List<LxPlaylist> list = new ArrayList<>();
        for (JsonElement el : arr(data, "result")) {
            JsonObject item = obj(el);
            if (item == null) continue;
            LxPlaylist p = newPlaylist("mg");
            p.id = str(item, "id");
            p.name = str(item, "name");
            p.img = mgImg(str(item, "musicListPicUrl"));
            p.desc = str(item, "userName");
            p.total = parseInt(str(item, "musicNum"));
            p.playCount = formatPlayCount(lng(item, "playNum"));
            if (!p.id.isEmpty()) list.add(p);
        }
        return list;
    }

    // ================= 专辑详情 / 歌手歌曲 =================

    // 官方 kw/album.js getAlbumListDetail（stype=albuminfo，伪 JSON）
    private static List<LxSong> albumDetailKw(String albumId) throws Exception {
        String url = "http://search.kuwo.cn/r.s?pn=0&rn=1000&stype=albuminfo&albumid=" + albumId
                + "&show_copyright_off=0&encoding=utf&vipver=MUSIC_9.1.0";
        JsonObject root = parseKwObj(get(url, headers("User-Agent", UA_MOBILE)));
        String albumName = decodeName(str(root, "name"));
        String img = str(root, "hts_img");
        if (img.isEmpty()) img = str(root, "img");
        List<LxSong> list = new ArrayList<>();
        for (JsonElement el : arr(root, "musiclist")) {
            JsonObject item = obj(el);
            if (item == null) continue;
            LxSong song = kwMusicItem(item);
            song.albumName = albumName;
            song.albumId = albumId;
            if (song.img.isEmpty()) song.img = img;
            list.add(song);
        }
        return list;
    }

    // 酷我歌手歌曲：stype=artist2music
    private static List<LxSong> singerSongsKw(String singerId, int page, int limit) throws Exception {
        String url = "http://search.kuwo.cn/r.s?pn=" + (page - 1) + "&rn=" + limit
                + "&stype=artist2music&artistid=" + singerId
                + "&show_copyright_off=0&encoding=utf8&rformat=json&vermerge=1&mobi=1&client=kt";
        JsonObject root = parseObj(get(url, headers("User-Agent", UA_MOBILE)));
        List<LxSong> list = new ArrayList<>();
        for (JsonElement el : arr(root, "musiclist")) {
            JsonObject item = obj(el);
            if (item != null) list.add(kwMusicItem(item));
        }
        return list;
    }

    /** 酷我 musiclist 项（专辑详情/歌手歌曲字段一致，大小写两套键名都认）。 */
    private static LxSong kwMusicItem(JsonObject item) {
        LxSong song = newSong("kw");
        song.name = decodeName(firstStr(item, "name", "SONGNAME"));
        song.singer = decodeName(firstStr(item, "artist", "ARTIST")).replace("&", "、");
        song.albumName = decodeName(firstStr(item, "album", "ALBUM"));
        song.albumId = firstStr(item, "albumid", "ALBUMID");
        song.songmid = firstStr(item, "id", "MUSICRID").replace("MUSIC_", "");
        song.duration = parseInt(firstStr(item, "duration", "DURATION"));
        song.img = kwImg(firstStr(item, "pic", "pic120", "web_albumpic_short", "hts_MVPIC"));
        String formats = str(item, "formats");
        if (!formats.isEmpty()) {
            List<String> types = new ArrayList<>();
            if (formats.contains("MP3128")) types.add("128k");
            if (formats.contains("MP3H")) types.add("320k");
            if (formats.contains("ALFLAC")) types.add("flac");
            if (formats.contains("HIRFLAC")) types.add("flac24bit");
            song.types = joinTypes(types);
        } else {
            song.types = kwTypes(firstStr(item, "N_MINFO", "MINFO"));
        }
        return song;
    }

    private static String firstStr(JsonObject item, String... keys) {
        for (String key : keys) {
            String value = str(item, key);
            if (!value.isEmpty()) return value;
        }
        return "";
    }

    // 官方 kg/album.js getAlbumDetail（mobiles api/v3/album/song，分页取全）
    private static List<LxSong> albumDetailKg(String albumId) throws Exception {
        List<LxSong> list = new ArrayList<>();
        for (int page = 1; page <= 10; page++) {
            String url = "http://mobiles.kugou.com/api/v3/album/song?version=9108&albumid=" + albumId
                    + "&plat=0&pagesize=200&area_code=0&page=" + page + "&with_res_tag=0";
            JsonObject root = parseObj(get(url, headers("User-Agent", UA_MOBILE)));
            JsonObject data = obj(root, "data");
            JsonArray info = arr(data, "info");
            if (info.size() == 0) break;
            for (JsonElement el : info) {
                JsonObject item = obj(el);
                if (item != null) list.add(kgMobileSong(item));
            }
            int total = parseInt(str(data, "total"));
            if (info.size() < 200 || (total > 0 && list.size() >= total)) break;
        }
        return list;
    }

    // 官方 kg/singer.js getSingerSongList（mobiles api/v5/singer/song）
    private static List<LxSong> singerSongsKg(String singerId, int page, int limit) throws Exception {
        String url = "http://mobiles.kugou.com/api/v5/singer/song?singerid=" + singerId
                + "&page=" + page + "&pagesize=" + limit;
        JsonObject root = parseObj(get(url, headers("User-Agent", UA_MOBILE)));
        List<LxSong> list = new ArrayList<>();
        for (JsonElement el : arr(obj(root, "data"), "info")) {
            JsonObject item = obj(el);
            if (item != null) list.add(kgMobileSong(item));
        }
        return list;
    }

    /** 酷狗 mobiles 接口歌曲项（专辑详情/歌手歌曲）：filename="歌手 - 歌名"，各音质 hash 齐全。 */
    private static LxSong kgMobileSong(JsonObject item) {
        LxSong song = newSong("kg");
        String filename = decodeName(str(item, "filename"));
        int sep = filename.indexOf(" - ");
        if (sep > 0) {
            song.singer = filename.substring(0, sep).trim();
            song.name = filename.substring(sep + 3).trim();
        } else {
            song.name = filename;
        }
        if (!str(item, "songname").isEmpty()) song.name = decodeName(str(item, "songname"));
        if (!str(item, "singername").isEmpty()) song.singer = decodeName(str(item, "singername"));
        song.albumName = decodeName(str(item, "album_name"));
        song.albumId = str(item, "album_id");
        song.songmid = str(item, "audio_id");
        if (song.songmid.isEmpty()) song.songmid = str(item, "album_audio_id");
        song.hash = str(item, "hash");
        song.putHash("128k", str(item, "hash"));
        song.putHash("320k", str(item, "320hash"));
        song.putHash("flac", str(item, "sqhash"));
        song.putHash("flac24bit", str(item, "hash_high"));
        song.duration = parseInt(str(item, "duration"));
        JsonObject trans = obj(item, "trans_param");
        if (trans != null) song.img = str(trans, "union_cover").replace("{size}", "240");
        List<String> types = new ArrayList<>();
        if (lng(item, "filesize") != 0) types.add("128k");
        if (lng(item, "320filesize") != 0) types.add("320k");
        if (lng(item, "sqfilesize") != 0) types.add("flac");
        if (lng(item, "filesize_high") != 0) types.add("flac24bit");
        song.types = joinTypes(types);
        return song;
    }

    // QQ 专辑详情：c.y.qq.com fcg_v8_album_info_cp（data.list）
    private static List<LxSong> albumDetailTx(String albumMid) throws Exception {
        String url = "https://c.y.qq.com/v8/fcg-bin/fcg_v8_album_info_cp.fcg?albummid=" + albumMid
                + "&g_tk=5381&loginUin=0&hostUin=0&format=json&inCharset=utf8&outCharset=utf-8&notice=0&platform=yqq.json&needNewCode=0";
        JsonObject root = parseObj(get(url, headers("User-Agent", UA_PC, "Referer", "https://y.qq.com/")));
        JsonObject data = obj(root, "data");
        List<LxSong> list = new ArrayList<>();
        for (JsonElement el : arr(data, "list")) {
            JsonObject item = obj(el);
            if (item == null || str(item, "songmid").isEmpty()) continue;
            LxSong song = newSong("tx");
            song.name = decodeName(str(item, "songname"));
            song.singer = joinNames(arr(item, "singer"), "name");
            song.albumName = decodeName(str(item, "albumname"));
            song.albumId = str(item, "albummid");
            song.songmid = str(item, "songmid");
            song.duration = parseInt(str(item, "interval"));
            song.img = txImg(song.albumId, "");
            List<String> types = new ArrayList<>();
            if (lng(item, "size128") != 0) types.add("128k");
            if (lng(item, "size320") != 0) types.add("320k");
            if (lng(item, "sizeflac") != 0) types.add("flac");
            song.types = joinTypes(types);
            list.add(song);
        }
        return list;
    }

    // 网易专辑详情：eapi /api/v1/album/{id}（songs 无 privilege，types 为空）
    private static List<LxSong> albumDetailWy(String albumId) throws Exception {
        JsonObject param = new JsonObject();
        param.addProperty("id", parseLong(albumId));
        JsonObject root = wyEapi("/api/v1/album/" + albumId, param);
        List<LxSong> list = new ArrayList<>();
        for (JsonElement el : arr(root, "songs")) {
            JsonObject item = obj(el);
            if (item != null) list.add(wySong(item, obj(item, "privilege")));
        }
        return list;
    }

    // 网易歌手热门歌曲：eapi /api/artist/top/song（约 50 首，本地分页）
    private static List<LxSong> singerSongsWy(String singerId, int page, int limit) throws Exception {
        JsonObject param = new JsonObject();
        param.addProperty("id", parseLong(singerId));
        JsonObject root = wyEapi("/api/artist/top/song", param);
        List<LxSong> list = new ArrayList<>();
        for (JsonElement el : arr(root, "songs")) {
            JsonObject item = obj(el);
            if (item != null) list.add(wySong(item, obj(item, "privilege")));
        }
        return slice(list, page, limit);
    }

    // 官方 mg/album.js getAlbumDetail（queryAlbumSong，分页取全上限 5 页）
    private static List<LxSong> albumDetailMg(String albumId) throws Exception {
        List<LxSong> list = new ArrayList<>();
        Set<String> ids = new HashSet<>();
        for (int page = 1; page <= 5; page++) {
            String url = "http://app.c.nf.migu.cn/MIGUM2.0/v1.0/content/queryAlbumSong?albumId=" + albumId
                    + "&pageNo=" + page;
            JsonObject root = parseObj(get(url, mgHeaders()));
            JsonArray songs = arr(root, "songList");
            if (songs.size() == 0) songs = arr(obj(root, "data"), "songList");
            if (songs.size() == 0) break;
            int before = list.size();
            for (JsonElement el : songs) {
                JsonObject item = obj(el);
                if (item == null || str(item, "songId").isEmpty() || !ids.add(str(item, "songId"))) continue;
                LxSong song = newSong("mg");
                song.name = str(item, "songName");
                song.singer = joinNames(arr(item, "artists"), "name");
                song.albumName = str(item, "album");
                song.albumId = str(item, "albumId");
                song.songmid = str(item, "songId");
                song.duration = parseDuration(str(item, "length"));
                JsonArray imgs = arr(item, "albumImgs");
                if (imgs.size() > 0 && obj(imgs.get(0)) != null) {
                    song.img = mgImg(str(obj(imgs.get(0)), "img"));
                }
                song.types = mgTypes(arr(item, "newRateFormats"));
                list.add(song);
            }
            if (list.size() == before) break;
        }
        return list;
    }

    /**
     * 酷我单引号伪 JSON 转标准 JSON（官方 kw/util objStr2JSON 的等价实现）：
     * 扫描器处理字符串内撇号（后跟 , } ] : 才算结束）、双引号转义与 \'。
     */
    private static JsonObject parseKwObj(String body) {
        if (body == null || body.trim().isEmpty()) return new JsonObject();
        String text = body.trim();
        if (!text.startsWith("{'") && !text.startsWith("[{'")) return parseObj(text);
        StringBuilder sb = new StringBuilder(text.length() + 64);
        boolean inStr = false;
        for (int i = 0; i < text.length(); i++) {
            char c = text.charAt(i);
            if (!inStr) {
                if (c == '\'') {
                    inStr = true;
                    sb.append('"');
                } else {
                    sb.append(c);
                }
            } else if (c == '\\' && i + 1 < text.length()) {
                char next = text.charAt(i + 1);
                if (next == '\'') {
                    sb.append('\'');
                    i++;
                } else {
                    sb.append(c).append(next);
                    i++;
                }
            } else if (c == '\'') {
                int j = i + 1;
                while (j < text.length() && Character.isWhitespace(text.charAt(j))) j++;
                if (j >= text.length() || ",}]:".indexOf(text.charAt(j)) >= 0) {
                    inStr = false;
                    sb.append('"');
                } else {
                    sb.append(c);
                }
            } else if (c == '"') {
                sb.append("\\\"");
            } else if (c == '\n') {
                sb.append("\\n");
            } else if (c == '\r') {
                sb.append("\\r");
            } else {
                sb.append(c);
            }
        }
        return parseObj(sb.toString());
    }

    // ================= 签名 / 加密 =================

    // 官方 tx/utils/crypto.js zzcSign（下标 40 越界是官方原样行为，JS join 自动丢弃，这里跳过）
    private static String zzcSign(String text) throws Exception {
        String hash = sha1(text);
        int[] part1Idx = {23, 14, 6, 36, 16, 40, 7, 19};
        int[] part2Idx = {16, 1, 32, 12, 19, 27, 8, 5};
        int[] scramble = {89, 39, 179, 150, 218, 82, 58, 252, 177, 52, 186, 123, 120, 64, 242, 133, 143, 161, 121, 179};
        StringBuilder part1 = new StringBuilder();
        for (int i : part1Idx) if (i < hash.length()) part1.append(hash.charAt(i));
        StringBuilder part2 = new StringBuilder();
        for (int i : part2Idx) if (i < hash.length()) part2.append(hash.charAt(i));
        byte[] part3 = new byte[scramble.length];
        for (int i = 0; i < scramble.length; i++) {
            part3[i] = (byte) (scramble[i] ^ Integer.parseInt(hash.substring(i * 2, i * 2 + 2), 16));
        }
        String b64 = Base64.encodeToString(part3, Base64.NO_WRAP)
                .replace("\\", "").replace("/", "").replace("+", "").replace("=", "");
        return ("zzc" + part1 + b64 + part2).toLowerCase();
    }

    // 官方 wy/utils eapiRequest：POST http://interface.music.163.com/eapi/batch，form=params
    private static JsonObject wyEapi(String apiPath, JsonObject param) throws Exception {
        Map<String, String> form = new LinkedHashMap<>();
        form.put("params", eapiParams(apiPath, param.toString()));
        String body = postForm("http://interface.music.163.com/eapi/batch",
                headers("User-Agent", "Mozilla/5.0 (X11; Linux x86_64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/60.0.3112.90 Safari/537.36",
                        "origin", "https://music.163.com"), form);
        return parseObj(body);
    }

    // 官方 wy/utils/crypto.js eapi：AES-128-ECB，key=e82ckenh8dichen8，结果转大写 hex
    private static String eapiParams(String apiPath, String json) throws Exception {
        String digest = md5("nobody" + apiPath + "use" + json + "md5forencrypt");
        String data = apiPath + "-36cd479b6b5-" + json + "-36cd479b6b5-" + digest;
        Cipher cipher = Cipher.getInstance("AES/ECB/PKCS5Padding");
        cipher.init(Cipher.ENCRYPT_MODE, new SecretKeySpec("e82ckenh8dichen8".getBytes(StandardCharsets.UTF_8), "AES"));
        return bytesToHex(cipher.doFinal(data.getBytes(StandardCharsets.UTF_8))).toUpperCase();
    }

    // 官方 wy/utils/crypto.js weapi：AES-128-CBC 两层 + RSA(NoPadding) 加密随机 secretKey
    private static JsonObject wyWeapi(String url, JsonObject param) throws Exception {
        String secretKey = String.valueOf(RANDOM.nextDouble()).substring(2, 18);
        String params = aesCbcBase64(aesCbcBase64(param.toString(), "0CoJUm6Qyw8W8jud"), secretKey);
        String reversed = new StringBuilder(secretKey).reverse().toString();
        byte[] buffer = new byte[128];
        byte[] secretBytes = reversed.getBytes(StandardCharsets.UTF_8);
        System.arraycopy(secretBytes, 0, buffer, 128 - secretBytes.length, secretBytes.length);
        String pubKey = "MIGfMA0GCSqGSIb3DQEBAQUAA4GNADCBiQKBgQDgtQn2JZ34ZC28NWYpAUd98iZ37BUrX/aKzmFbt7clFSs6sXqHauqKWqdtLkF2KexO40H1YTX8z2lSgBBOAxLsvaklV8k4cBFK9snQXE9/DDaFt6Rr7iVZMldczhC0JNgTz+SHXT6CBHuX3e9SdB1Ua44oncaTWz7OBGLbCiK45wIDAQAB";
        PublicKey key = KeyFactory.getInstance("RSA")
                .generatePublic(new X509EncodedKeySpec(Base64.decode(pubKey, Base64.DEFAULT)));
        Cipher cipher = Cipher.getInstance("RSA/ECB/NoPadding");
        cipher.init(Cipher.ENCRYPT_MODE, key);
        String encSecKey = bytesToHex(cipher.doFinal(buffer));
        Map<String, String> form = new LinkedHashMap<>();
        form.put("params", params);
        form.put("encSecKey", encSecKey);
        String body = postForm(url, headers("User-Agent", UA_PC, "Referer", "https://music.163.com"), form);
        return parseObj(body);
    }

    private static String aesCbcBase64(String text, String key) throws Exception {
        Cipher cipher = Cipher.getInstance("AES/CBC/PKCS5Padding");
        cipher.init(Cipher.ENCRYPT_MODE,
                new SecretKeySpec(key.getBytes(StandardCharsets.UTF_8), "AES"),
                new IvParameterSpec("0102030405060708".getBytes(StandardCharsets.UTF_8)));
        return Base64.encodeToString(cipher.doFinal(text.getBytes(StandardCharsets.UTF_8)), Base64.NO_WRAP);
    }

    private static String aesEcbEncryptBase64(byte[] key, String text) throws Exception {
        Cipher cipher = Cipher.getInstance("AES/ECB/PKCS5Padding");
        cipher.init(Cipher.ENCRYPT_MODE, new SecretKeySpec(key, "AES"));
        return Base64.encodeToString(cipher.doFinal(text.getBytes(StandardCharsets.UTF_8)), Base64.NO_WRAP);
    }

    private static String aesEcbDecryptBase64(byte[] key, String base64) throws Exception {
        Cipher cipher = Cipher.getInstance("AES/ECB/PKCS5Padding");
        cipher.init(Cipher.DECRYPT_MODE, new SecretKeySpec(key, "AES"));
        return new String(cipher.doFinal(Base64.decode(base64, Base64.DEFAULT)), StandardCharsets.UTF_8);
    }

    private static String md5(String text) throws Exception {
        return bytesToHex(MessageDigest.getInstance("MD5").digest(text.getBytes(StandardCharsets.UTF_8)));
    }

    private static String sha1(String text) throws Exception {
        return bytesToHex(MessageDigest.getInstance("SHA-1").digest(text.getBytes(StandardCharsets.UTF_8)));
    }

    private static String bytesToHex(byte[] bytes) {
        StringBuilder sb = new StringBuilder(bytes.length * 2);
        for (byte b : bytes) sb.append(String.format("%02x", b & 0xFF));
        return sb.toString();
    }

    // ================= HTTP =================

    private static String get(String url, Map<String, String> headers) throws Exception {
        try (Response resp = OkHttp.newCall(url, headers).execute()) {
            return resp.body() == null ? "" : resp.body().string();
        }
    }

    private static byte[] getBytes(String url, Map<String, String> headers) throws Exception {
        try (Response resp = OkHttp.newCall(url, headers).execute()) {
            return resp.body() == null ? new byte[0] : resp.body().bytes();
        }
    }

    private static String postJson(String url, Map<String, String> headers, String json) throws Exception {
        RequestBody body = RequestBody.create(json, JSON_TYPE);
        try (Response resp = OkHttp.newCall(url, headers, body).execute()) {
            return resp.body() == null ? "" : resp.body().string();
        }
    }

    private static String postForm(String url, Map<String, String> headers, Map<String, String> form) throws Exception {
        FormBody.Builder builder = new FormBody.Builder();
        for (Map.Entry<String, String> e : form.entrySet()) builder.add(e.getKey(), e.getValue());
        try (Response resp = OkHttp.newCall(url, headers, builder.build()).execute()) {
            return resp.body() == null ? "" : resp.body().string();
        }
    }

    private static Map<String, String> headers(String... kv) {
        Map<String, String> map = new HashMap<>();
        for (int i = 0; i + 1 < kv.length; i += 2) map.put(kv[i], kv[i + 1]);
        return map;
    }

    private static String enc(String s) throws Exception {
        return URLEncoder.encode(s == null ? "" : s, "UTF-8");
    }

    // ================= JSON / 文本工具 =================

    private static JsonObject parseObj(String body) {
        if (body == null || body.trim().isEmpty()) return new JsonObject();
        JsonElement el = JsonParser.parseString(body.trim());
        return el != null && el.isJsonObject() ? el.getAsJsonObject() : new JsonObject();
    }

    private static JsonObject obj(JsonElement el) {
        return el != null && el.isJsonObject() ? el.getAsJsonObject() : null;
    }

    private static JsonObject obj(JsonObject parent, String key) {
        if (parent == null || !parent.has(key)) return null;
        return obj(parent.get(key));
    }

    private static JsonArray arr(JsonObject parent, String key) {
        if (parent == null || !parent.has(key) || !parent.get(key).isJsonArray()) return new JsonArray();
        return parent.getAsJsonArray(key);
    }

    private static String str(JsonObject parent, String key) {
        if (parent == null || !parent.has(key) || parent.get(key).isJsonNull()) return "";
        JsonElement el = parent.get(key);
        return el.isJsonPrimitive() ? el.getAsString() : "";
    }

    private static long lng(JsonObject parent, String key) {
        return parseLong(str(parent, key));
    }

    private static int parseInt(String s) {
        try {
            return (int) Double.parseDouble(s);
        } catch (Exception e) {
            return 0;
        }
    }

    private static long parseLong(String s) {
        try {
            return (long) Double.parseDouble(s);
        } catch (Exception e) {
            return 0;
        }
    }

    private static String joinNames(JsonArray arr, String nameKey) {
        StringBuilder sb = new StringBuilder();
        if (arr != null) {
            for (JsonElement el : arr) {
                JsonObject item = obj(el);
                if (item == null) continue;
                String name = str(item, nameKey);
                if (name.isEmpty()) continue;
                if (sb.length() > 0) sb.append("、");
                sb.append(name);
            }
        }
        return sb.toString();
    }

    private static String joinTypes(List<String> types) {
        StringBuilder sb = new StringBuilder();
        for (String t : types) {
            if (sb.length() > 0) sb.append('/');
            sb.append(t);
        }
        return sb.toString();
    }

    private static LxSong newSong(String source) {
        LxSong song = new LxSong();
        song.name = "";
        song.singer = "";
        song.albumName = "";
        song.albumId = "";
        song.source = source;
        song.songmid = "";
        song.hash = "";
        song.duration = 0;
        song.img = "";
        song.types = "";
        return song;
    }

    private static LxPlaylist newPlaylist(String source) {
        LxPlaylist p = new LxPlaylist();
        p.id = "";
        p.name = "";
        p.img = "";
        p.desc = "";
        p.source = source;
        p.total = 0;
        p.playCount = "";
        return p;
    }

    /** 官方 formatPlayCount。 */
    private static String formatPlayCount(long num) {
        if (num > 100000000) return trimDecimal((num / 10000000) / 10.0) + "亿";
        if (num > 10000) return trimDecimal((num / 1000) / 10.0) + "万";
        return String.valueOf(num);
    }

    private static String trimDecimal(double v) {
        return v == Math.floor(v) ? String.valueOf((long) v) : String.valueOf(v);
    }

    /** 官方 decodeName 的常用实体子集。 */
    private static String decodeName(String s) {
        if (s == null) return "";
        String result = s.replace("&amp;", "&").replace("&lt;", "<").replace("&gt;", ">")
                .replace("&quot;", "\"").replace("&#39;", "'").replace("&apos;", "'")
                .replace("&nbsp;", " ");
        Matcher m = Pattern.compile("&#(x?[0-9a-fA-F]+);").matcher(result);
        StringBuffer sb = new StringBuffer();
        while (m.find()) {
            String code = m.group(1);
            int cp;
            try {
                cp = code.startsWith("x") ? Integer.parseInt(code.substring(1), 16) : Integer.parseInt(code);
            } catch (Exception e) {
                cp = -1;
            }
            m.appendReplacement(sb, Matcher.quoteReplacement(cp > 0 ? String.valueOf((char) cp) : m.group(0)));
        }
        m.appendTail(sb);
        return sb.toString();
    }

    private static int indexOf(byte[] data, byte[] target) {
        outer:
        for (int i = 0; i <= data.length - target.length; i++) {
            for (int j = 0; j < target.length; j++) {
                if (data[i + j] != target[j]) continue outer;
            }
            return i;
        }
        return -1;
    }

    private static String inflateToString(byte[] data, int offset, int length) throws Exception {
        try (InflaterInputStream in = new InflaterInputStream(new ByteArrayInputStream(data, offset, length));
             ByteArrayOutputStream out = new ByteArrayOutputStream()) {
            byte[] buffer = new byte[8192];
            int n;
            while ((n = in.read(buffer)) > 0) out.write(buffer, 0, n);
            return out.toString("UTF-8");
        }
    }
}
