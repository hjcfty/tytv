package com.cfty.tv.lx;

import com.github.catvod.net.OkHttp;
import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

import java.net.URLEncoder;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * 五平台搜索，接口移植自官方 musicSdk（lyswhut/lx-music-mobile v1.9.4，Apache-2.0）。
 * 本刀已通：kw 酷我、kg 酷狗（简单 GET 接口，已实测）。
 * tx QQ / wy 网易 / mg 咪咕 接口需签名/加密，下一刀移植，当前返回空并由界面提示。
 */
public class LxSearch {

    public static final String[] SOURCES = {"kw", "kg", "tx", "wy", "mg"};
    public static final String[] SOURCE_NAMES = {"酷我", "酷狗", "QQ音乐", "网易云", "咪咕"};

    public static boolean isSupported(String source) {
        return "kw".equals(source) || "kg".equals(source);
    }

    /** 同步搜索，必须在子线程调用。 */
    public static List<LxSong> search(String source, String keyword, int page, int limit) throws Exception {
        if ("kw".equals(source)) return searchKw(keyword, page, limit);
        if ("kg".equals(source)) return searchKg(keyword, page, limit);
        return new ArrayList<>();
    }

    private static Map<String, String> headers() {
        Map<String, String> map = new HashMap<>();
        map.put("Referer", "https://www.kugou.com/");
        map.put("User-Agent", "Mozilla/5.0 (Linux; Android 13) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/126.0 Mobile Safari/537.36");
        return map;
    }

    // 官方 kw/musicSearch.js
    private static List<LxSong> searchKw(String keyword, int page, int limit) throws Exception {
        String url = "http://search.kuwo.cn/r.s?client=kt&all=" + URLEncoder.encode(keyword, "UTF-8")
                + "&pn=" + (page - 1) + "&rn=" + limit
                + "&uid=794762570&ver=kwplayer_ar_9.2.2.1&vipver=1&show_copyright_off=1&newver=1"
                + "&ft=music&cluster=0&strategy=2012&encoding=utf8&rformat=json&vermerge=1&mobi=1&issubtitle=1";
        String body = OkHttp.string(url, headers());
        List<LxSong> list = new ArrayList<>();
        JsonObject root = JsonParser.parseString(body).getAsJsonObject();
        JsonArray abs = root.has("abslist") && root.get("abslist").isJsonArray() ? root.getAsJsonArray("abslist") : new JsonArray();
        for (JsonElement el : abs) {
            JsonObject info = el.getAsJsonObject();
            LxSong song = new LxSong();
            song.source = "kw";
            song.name = decodeName(str(info, "SONGNAME"));
            song.singer = decodeName(str(info, "ARTIST")).replace("&", "、");
            song.albumName = decodeName(str(info, "ALBUM"));
            song.albumId = str(info, "ALBUMID");
            song.songmid = str(info, "MUSICRID").replace("MUSIC_", "");
            song.duration = parseInt(str(info, "DURATION"));
            list.add(song);
        }
        return list;
    }

    // 官方 kg/musicSearch.js
    private static List<LxSong> searchKg(String keyword, int page, int limit) throws Exception {
        String url = "https://songsearch.kugou.com/song_search_v2?keyword=" + URLEncoder.encode(keyword, "UTF-8")
                + "&page=" + page + "&pagesize=" + limit
                + "&userid=0&clientver=&platform=WebFilter&filter=2&iscorrection=1&privilege_filter=0&area_code=1";
        String body = OkHttp.string(url, headers());
        List<LxSong> list = new ArrayList<>();
        JsonObject root = JsonParser.parseString(body).getAsJsonObject();
        if (!root.has("data") || !root.get("data").isJsonObject()) return list;
        JsonObject data = root.getAsJsonObject("data");
        JsonArray lists = data.has("lists") && data.get("lists").isJsonArray() ? data.getAsJsonArray("lists") : new JsonArray();
        for (JsonElement el : lists) {
            addKg(list, el.getAsJsonObject());
            JsonObject item = el.getAsJsonObject();
            if (item.has("Grp") && item.get("Grp").isJsonArray()) {
                for (JsonElement child : item.getAsJsonArray("Grp")) addKg(list, child.getAsJsonObject());
            }
        }
        return list;
    }

    private static void addKg(List<LxSong> list, JsonObject info) {
        LxSong song = new LxSong();
        song.source = "kg";
        String suffix = str(info, "Suffix");
        song.name = decodeName(str(info, "OriSongName") + (suffix.isEmpty() ? "" : " " + suffix));
        StringBuilder singer = new StringBuilder();
        if (info.has("Singers") && info.get("Singers").isJsonArray()) {
            for (JsonElement el : info.getAsJsonArray("Singers")) {
                if (singer.length() > 0) singer.append("、");
                singer.append(str(el.getAsJsonObject(), "name"));
            }
        }
        song.singer = decodeName(singer.toString());
        song.albumName = decodeName(str(info, "AlbumName"));
        song.albumId = str(info, "AlbumID");
        song.songmid = str(info, "Audioid");
        song.hash = str(info, "FileHash");
        song.duration = parseInt(str(info, "Duration"));
        list.add(song);
    }

    private static String str(JsonObject obj, String key) {
        if (obj == null || !obj.has(key) || obj.get(key).isJsonNull()) return "";
        JsonElement el = obj.get(key);
        return el.isJsonPrimitive() ? el.getAsString() : "";
    }

    private static int parseInt(String s) {
        try {
            return (int) Double.parseDouble(s);
        } catch (Exception e) {
            return 0;
        }
    }

    /** 官方 decodeName：还原 HTML 实体。 */
    private static String decodeName(String s) {
        if (s == null) return "";
        return s.replace("&amp;", "&").replace("&lt;", "<").replace("&gt;", ">")
                .replace("&quot;", "\"").replace("&#39;", "'").replace("&nbsp;", " ");
    }
}
