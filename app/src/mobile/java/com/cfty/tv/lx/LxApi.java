package com.cfty.tv.lx;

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
import java.util.regex.Pattern;
import java.util.zip.InflaterInputStream;

import javax.crypto.Cipher;
import javax.crypto.spec.IvParameterSpec;
import javax.crypto.spec.SecretKeySpec;

import okhttp3.FormBody;
import okhttp3.MediaType;
import okhttp3.RequestBody;
import okhttp3.Response;

/**
 * 落雪五平台 API 层：搜索 / 歌单广场 / 歌单详情 / 排行榜 / 歌词 / 封面。
 * 接口与签名加密移植自官方 musicSdk（lyswhut/lx-music-mobile v1.9.4，Apache-2.0）：
 * kw 酷我、kg 酷狗、tx QQ（zzcSign SHA1 签名）、wy 网易（eapi AES-ECB + weapi AES-CBC/RSA）、
 * mg 咪咕（MD5 签名）。全部为同步方法，必须在子线程调用，失败抛 Exception。
 *
 * 约定：
 * - LxSong.types 为斜杠分隔的可用音质，如 "128k/320k/flac/flac24bit"，无信息时为空串。
 * - LxSong.img 能从列表结果直接拿到的已填好；kw/kg 搜索结果无封面，为空串，用 pic() 补。
 * - boards() 返回的 LxPlaylist.id 是纯数字 bangid，boardDetail 也接受官方的 "kw__93" 形式。
 * - songLists() 返回的 id 原样传给 songListDetail()（kw 为 "digest-8__123"、kg 为 "id_123" 形式）。
 * - lyric() 返回 LRC 原文（[mm:ss.xx]行），无歌词时返回空串。
 */
public class LxApi {

    private static final String UA_MOBILE = "Mozilla/5.0 (Linux; Android 13) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/126.0 Mobile Safari/537.36";
    private static final String UA_PC = "Mozilla/5.0 (Windows NT 10.0; WOW64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/86.0.4240.198 Safari/537.36";
    private static final MediaType JSON_TYPE = MediaType.parse("application/json; charset=utf-8");
    private static final Random RANDOM = new Random();

    // ================= 公共入口 =================

    /** 五平台搜索。page 从 1 开始。 */
    public static List<LxSong> search(String source, String keyword, int page, int limit) throws Exception {
        if (page < 1) page = 1;
        if (limit < 1) limit = 30;
        if ("kw".equals(source)) return searchKw(keyword, page, limit);
        if ("kg".equals(source)) return searchKg(keyword, page, limit);
        if ("tx".equals(source)) return searchTx(keyword, page, limit);
        if ("wy".equals(source)) return searchWy(keyword, page, limit);
        if ("mg".equals(source)) return searchMg(keyword, page, limit);
        return new ArrayList<>();
    }

    /** 歌单广场（推荐/最热）。page 从 1 开始。 */
    public static List<LxPlaylist> songLists(String source, int page) throws Exception {
        if (page < 1) page = 1;
        if ("kw".equals(source)) return songListsKw(page);
        if ("kg".equals(source)) return songListsKg(page);
        if ("tx".equals(source)) return songListsTx(page);
        if ("wy".equals(source)) return songListsWy(page);
        if ("mg".equals(source)) return songListsMg(page);
        return new ArrayList<>();
    }

    /** 歌单详情歌曲（尽量一次取全，上限约 3000 首）。id 用 songLists 返回的 id。 */
    public static List<LxSong> songListDetail(String source, String id) throws Exception {
        if (id == null || id.isEmpty()) return new ArrayList<>();
        if ("kw".equals(source)) return songListDetailKw(id);
        if ("kg".equals(source)) return songListDetailKg(id);
        if ("tx".equals(source)) return songListDetailTx(id);
        if ("wy".equals(source)) return songListDetailWy(id);
        if ("mg".equals(source)) return songListDetailMg(id);
        return new ArrayList<>();
    }

    /** 排行榜列表（官方内置榜单表，与官方 getBoards 一致，不发网络请求）。 */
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
        if ("kw".equals(source)) return boardDetailKw(bangid, page);
        if ("kg".equals(source)) return boardDetailKg(bangid, page);
        if ("tx".equals(source)) return boardDetailTx(bangid, page);
        if ("wy".equals(source)) return slice(songListDetailWy(bangid), page, 100);
        if ("mg".equals(source)) return slice(boardDetailMg(bangid), page, 100);
        return new ArrayList<>();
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

    /** 封面 URL。song.img 已有则直接返回，否则按平台补查；查不到返回空串。 */
    public static String pic(LxSong song) throws Exception {
        if (song == null) return "";
        if (song.img != null && !song.img.isEmpty()) return song.img;
        if (song.source == null) return "";
        String img = "";
        if ("kw".equals(song.source)) img = picKw(song);
        else if ("kg".equals(song.source)) img = picKg(song);
        else if ("tx".equals(song.source)) img = txImg(song.albumId, "");
        else if ("wy".equals(song.source)) img = picWy(song);
        else if ("mg".equals(song.source)) img = picMg(song);
        if (img != null && !img.isEmpty()) song.img = img;
        return img == null ? "" : img;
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
        song.duration = parseInt(str(info, "Duration"));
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
        param.addProperty("search_type", 0);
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
        JsonObject songObj = obj(bodyObj, "song");
        return txSongs(arr(songObj, "list"));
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
            if (img != null && !img.isEmpty()) {
                return img.startsWith("http") ? img : "http://d.musicapp.migu.cn" + img;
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

    // 官方 kw/songList.js getList（无标签、最热）
    private static List<LxPlaylist> songListsKw(int page) throws Exception {
        String url = "http://wapi.kuwo.cn/api/pc/classify/playlist/getRcmPlayList?loginUid=0&loginSid=0&appUid=76039576&&pn="
                + page + "&rn=36&order=hot";
        JsonObject root = parseObj(get(url, headers("User-Agent", UA_MOBILE)));
        JsonObject data = obj(root, "data");
        List<LxPlaylist> list = new ArrayList<>();
        for (JsonElement el : arr(data, "data")) {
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

    // 官方 kg/songList.js getSongList（推荐 t=5）
    private static List<LxPlaylist> songListsKg(int page) throws Exception {
        String url = "http://www2.kugou.kugou.com/yueku/v9/special/getSpecial?is_ajax=1&cdn=cdn&t=5&c=&p=" + page;
        JsonObject root = parseObj(get(url, headers("User-Agent", UA_PC)));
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

    // 官方 tx/songList.js getRecommendList
    private static List<LxPlaylist> songListsTx(int page) throws Exception {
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
        JsonObject root = parseObj(get(url, headers("User-Agent", UA_PC)));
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

    // 官方 wy/songList.js getList（weapi，全部/最热）
    private static List<LxPlaylist> songListsWy(int page) throws Exception {
        JsonObject param = new JsonObject();
        param.addProperty("cat", "全部");
        param.addProperty("order", "hot");
        param.addProperty("limit", 30);
        param.addProperty("offset", 30 * (page - 1));
        param.addProperty("total", true);
        JsonObject root = wyWeapi("https://music.163.com/weapi/playlist/list", param);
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

    // 官方 mg/songList.js getList（推荐广场，递归 contents 中 resType=2021）
    private static List<LxPlaylist> songListsMg(int page) throws Exception {
        String url = "https://app.c.nf.migu.cn/pc/bmw/page-data/playlist-square-recommend/v1.0?templateVersion=2&pageNo=" + page;
        JsonObject root = parseObj(get(url, mgHeaders()));
        List<LxPlaylist> list = new ArrayList<>();
        Set<String> ids = new HashSet<>();
        mgCollectPlaylists(arr(obj(root, "data"), "contents"), list, ids);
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
            song.img = str(item, "pic");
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
            song.duration = parseInt(str(item, "duration"));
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
                song.img = str(obj(imgs.get(0)), "img");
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

    // QQ 歌词：官方现行 QRC 需非标准 3DES 解密，这里用官方注释保留的旧接口（songmid 直查，base64 LRC，实测可用）
    private static String lyricTx(LxSong song) throws Exception {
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

    // ================= 封面 =================

    // 官方 kw/pic.js
    private static String picKw(LxSong song) throws Exception {
        String url = "http://artistpicserver.kuwo.cn/pic.web?corp=kuwo&type=rid_pic&pictype=500&size=500&rid=" + song.songmid;
        String body = get(url, headers("User-Agent", UA_MOBILE)).trim();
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
