package com.cfty.tv.lx;

import android.os.Handler;
import android.os.Looper;
import android.util.Base64;

import com.github.catvod.net.OkHttp;
import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

import java.nio.charset.StandardCharsets;
import java.security.KeyFactory;
import java.security.MessageDigest;
import java.security.PublicKey;
import java.security.spec.X509EncodedKeySpec;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Date;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Random;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import javax.crypto.Cipher;
import javax.crypto.spec.IvParameterSpec;
import javax.crypto.spec.SecretKeySpec;

import okhttp3.FormBody;
import okhttp3.MediaType;
import okhttp3.RequestBody;
import okhttp3.Response;

/**
 * 落雪五平台歌曲评论：移植官方 musicSdk 各平台 comment.js
 * （lyswhut/lx-music-mobile v1.9.4，Apache-2.0）：
 * kw 酷我 ncomment、kg 酷狗 m.comment.service（signatureParams MD5 签名）、
 * tx QQ（先 musicInfo 换数字 songId 再 fcg_global_comment_h5 / GetHotCommentList）、
 * wy 网易 weapi（AES-CBC + RSA，游标分页照官方 cursorTools）、
 * mg 咪咕 app.c.nf.migu.cn（songmid 即 songId，lastCommentId 游标分页）。
 *
 * LxApi 的请求/签名工具是 private 且他人负责维护，这里按同一写法自带一份最小工具，
 * 不改 LxApi。异步入口 load() 回调统一切主线程；同步 fetch() 必须在子线程调用。
 *
 * 注意分页语义：page 从 1 开始。wy/mg 是游标分页，必须从第 1 页顺序往后翻，
 * 跳页（未先取前一页）会失败或结果错位，与官方行为一致。
 */
public class LxComments {

    /** 一条评论。time 为格式化文本（相对时间/日期），timeMs 为毫秒时间戳（未知为 0）。 */
    public static class Comment {
        public String id = "";
        public String user = "";
        public String avatar = "";
        public String content = "";
        public String time = "";
        public long timeMs = 0;
        public long like = 0;
        /** 回复数（平台不给时为 reply.size()）。 */
        public int replyNum = 0;
        /** 内嵌回复（官方 reply 子列表，可能为空）。 */
        public List<Comment> reply = new ArrayList<>();
    }

    /** 一页评论。 */
    public static class Page {
        public String source = "";
        public List<Comment> comments = new ArrayList<>();
        public long total = 0;
        public int page = 1;
        public int limit = 20;
        public int maxPage = 1;

        public boolean hasMore() {
            return page < maxPage && !comments.isEmpty();
        }
    }

    public interface Callback {
        void onResult(Page page);
        void onError(String message);
    }

    private static final String UA_PC = "Mozilla/5.0 (Windows NT 10.0; WOW64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/86.0.4240.198 Safari/537.36";
    private static final MediaType JSON_TYPE = MediaType.parse("application/json; charset=utf-8");
    private static final Random RANDOM = new Random();
    private static final Handler MAIN = new Handler(Looper.getMainLooper());
    private static final ExecutorService WORKER = Executors.newCachedThreadPool(r -> {
        Thread t = new Thread(r, "lx-comments");
        t.setDaemon(true);
        return t;
    });

    /** tx: songmid -> 数字 songId 缓存（官方 songIdMap）。 */
    private static final Map<String, String> TX_SONG_ID = new ConcurrentHashMap<>();
    /** mg: songmid|page -> 该页起始 commentId（官方 lastCommentIds，按歌隔离）。 */
    private static final Map<String, String> MG_LAST_ID = new ConcurrentHashMap<>();
    /** wy: songmid -> 游标状态（官方 cursorTools.cache）。 */
    private static final Map<String, WyCursor> WY_CURSOR = new ConcurrentHashMap<>();

    private LxComments() {
    }

    // ================= 公共入口 =================

    /** 异步取最新评论（主线程回调）。 */
    public static void load(LxSong song, int page, int limit, Callback callback) {
        load(song, page, limit, false, callback);
    }

    /** 异步取评论，hot=true 取热门评论（主线程回调）。 */
    public static void load(LxSong song, int page, int limit, boolean hot, Callback callback) {
        if (callback == null) return;
        WORKER.execute(() -> {
            try {
                Page result = fetch(song, page, limit, hot);
                MAIN.post(() -> callback.onResult(result));
            } catch (Exception e) {
                String msg = e.getMessage() == null || e.getMessage().isEmpty()
                        ? "获取评论失败" : e.getMessage();
                MAIN.post(() -> callback.onError(msg));
            }
        });
    }

    /** 同步取一页评论，必须在子线程调用，失败抛 Exception。 */
    public static Page fetch(LxSong song, int page, int limit, boolean hot) throws Exception {
        if (song == null || song.source == null) throw new Exception("暂无歌曲");
        if (page < 1) page = 1;
        if (limit < 1) limit = 20;
        if (limit > 100) limit = 100;
        Page result;
        if ("kw".equals(song.source)) result = fetchKw(song, page, limit, hot);
        else if ("kg".equals(song.source)) result = fetchKg(song, page, limit, hot);
        else if ("tx".equals(song.source)) result = fetchTx(song, page, limit, hot);
        else if ("wy".equals(song.source)) result = fetchWy(song, page, limit, hot);
        else if ("mg".equals(song.source)) result = fetchMg(song, page, limit, hot);
        else throw new Exception("该来源暂不支持评论");
        result.source = song.source;
        result.page = page;
        result.limit = limit;
        result.maxPage = result.total > 0 ? (int) Math.max(1, (result.total + limit - 1) / limit) : 1;
        if (result.comments == null) result.comments = new ArrayList<>();
        return result;
    }

    // ================= kw 酷我（官方 kw/comment.js） =================

    private static Page fetchKw(LxSong song, int page, int limit, boolean hot) throws Exception {
        requireId(song.songmid, "酷我歌曲 id 为空");
        String type = hot ? "get_rec_comment" : "get_comment";
        String url = "http://ncomment.kuwo.cn/com.s?f=web&type=" + type
                + "&aapiver=1&prod=kwplayer_ar_10.5.2.0&digest=15&sid=" + song.songmid
                + "&start=" + (limit * (page - 1)) + "&msgflag=1&count=" + limit
                + "&newver=3&uid=0";
        JsonObject root = parseObj(get(url, headers("User-Agent", "Dalvik/2.1.0 (Linux; U; Android 9;)")));
        if (!"200".equals(str(root, "code"))) throw new Exception(hot ? "获取热门评论失败" : "获取评论失败");
        Page result = new Page();
        result.total = lng(root, hot ? "hot_comments_counts" : "comments_counts");
        result.comments = filterKw(arr(root, hot ? "hot_comments" : "comments"));
        return result;
    }

    private static List<Comment> filterKw(JsonArray raw) {
        List<Comment> list = new ArrayList<>();
        if (raw == null) return list;
        for (JsonElement el : raw) {
            JsonObject item = obj(el);
            if (item == null) continue;
            Comment c = new Comment();
            c.id = str(item, "id");
            c.content = decodeName(str(item, "msg"));
            c.timeMs = lng(item, "time") * 1000L;
            c.time = formatTime(c.timeMs);
            c.user = str(item, "u_name");
            c.avatar = str(item, "u_pic");
            c.like = lng(item, "like_num");
            c.reply = filterKw(arr(item, "child_comments"));
            c.replyNum = c.reply.size();
            list.add(c);
        }
        return list;
    }

    // ================= kg 酷狗（官方 kg/comment.js + util signatureParams） =================

    private static Page fetchKg(LxSong song, int page, int limit, boolean hot) throws Exception {
        String hash = song.hash == null || song.hash.isEmpty() ? song.songmid : song.hash;
        requireId(hash, "酷狗歌曲 hash 为空");
        String params = "dfid=0&mid=16249512204336365674023395779019&clienttime=" + System.currentTimeMillis()
                + "&uuid=0&extdata=" + hash + "&appid=1005&code=fc4be23b4e972707f36b8a828a93ba8a"
                + "&schash=" + hash + "&clientver=11409&p=" + page + "&clienttoken=&pagesize=" + limit
                + "&ver=10&kugouid=0";
        String url = "http://m.comment.service.kugou.com/r/v1/rank/" + (hot ? "topliked" : "newest")
                + "?" + params + "&signature=" + kgSignature(params);
        JsonObject root = parseObj(get(url, headers("User-Agent",
                "Mozilla/5.0 (X11; Linux x86_64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/107.0.0.0 Safari/537.36 Edg/107.0.1418.24")));
        if (lng(root, "err_code") != 0) throw new Exception(hot ? "获取热门评论失败" : "获取评论失败");
        Page result = new Page();
        result.total = lng(root, "count");
        result.comments = filterKg(arr(root, "list"));
        return result;
    }

    /** 官方 kg/util signatureParams：参数串拆分排序拼接，前后夹固定 key 后 MD5。 */
    private static String kgSignature(String params) throws Exception {
        String key = "OIlwieks28dk2k092lksi2UIkp";
        String[] parts = params.split("&");
        Arrays.sort(parts);
        StringBuilder sb = new StringBuilder(key);
        for (String part : parts) sb.append(part);
        sb.append(key);
        return md5(sb.toString());
    }

    private static List<Comment> filterKg(JsonArray raw) {
        List<Comment> list = new ArrayList<>();
        if (raw == null) return list;
        for (JsonElement el : raw) {
            JsonObject item = obj(el);
            if (item == null) continue;
            Comment c = new Comment();
            c.id = str(item, "id");
            String content = str(item, "content");
            JsonArray atList = arr(item, "atlist");
            if (atList != null) {
                for (JsonElement atEl : atList) {
                    JsonObject at = obj(atEl);
                    if (at != null) content = content.replace("[at=" + str(at, "id") + "]", "@" + str(at, "name") + " ");
                }
            }
            c.content = decodeName(content);
            c.timeMs = parseDateMs(str(item, "addtime"));
            c.time = c.timeMs > 0 ? formatTime(c.timeMs) : str(item, "addtime");
            c.user = str(item, "user_name");
            c.avatar = str(item, "user_pic");
            JsonObject like = obj(item, "like");
            c.like = like == null ? 0 : lng(like, "likenum");
            c.replyNum = (int) lng(item, "reply_num");
            // 官方：带 pcontent 时外层是被回复的原评论，本条作为 reply
            String pcontent = str(item, "pcontent");
            if (!pcontent.isEmpty()) {
                Comment parent = new Comment();
                parent.id = c.id;
                parent.content = decodeName(pcontent);
                parent.user = str(item, "puser");
                parent.reply.add(c);
                parent.replyNum = 1;
                list.add(parent);
            } else {
                list.add(c);
            }
        }
        return list;
    }

    // ================= tx QQ（官方 tx/comment.js + tx/musicInfo.js） =================

    private static Page fetchTx(LxSong song, int page, int limit, boolean hot) throws Exception {
        requireId(song.songmid, "QQ 歌曲 id 为空");
        String songId = txSongId(song.songmid);
        return hot ? fetchTxHot(songId, page, limit) : fetchTxNew(songId, page, limit);
    }

    /** songmid 换数字 songId（官方 getMusicInfo 的 track_info.id），带缓存。 */
    private static String txSongId(String songmid) throws Exception {
        String cached = TX_SONG_ID.get(songmid);
        if (cached != null && !cached.isEmpty()) return cached;
        JsonObject comm = new JsonObject();
        comm.addProperty("ct", "19");
        comm.addProperty("cv", "1859");
        comm.addProperty("uin", "0");
        JsonObject param = new JsonObject();
        param.addProperty("song_type", 0);
        param.addProperty("song_mid", songmid);
        JsonObject req = new JsonObject();
        req.addProperty("module", "music.pf_song_detail_svr");
        req.addProperty("method", "get_song_detail_yqq");
        req.add("param", param);
        JsonObject data = new JsonObject();
        data.add("comm", comm);
        data.add("req", req);
        JsonObject root = parseObj(postJson("https://u.y.qq.com/cgi-bin/musicu.fcg",
                headers("User-Agent", "Mozilla/5.0 (compatible; MSIE 9.0; Windows NT 6.1; WOW64; Trident/5.0)"),
                data.toString()));
        JsonObject reqObj = obj(root, "req");
        JsonObject track = obj(obj(reqObj, "data"), "track_info");
        String id = track == null ? "" : str(track, "id");
        if (id.isEmpty() || "0".equals(id)) throw new Exception("获取 QQ 歌曲信息失败");
        TX_SONG_ID.put(songmid, id);
        return id;
    }

    private static Page fetchTxNew(String songId, int page, int limit) throws Exception {
        Map<String, String> form = new LinkedHashMap<>();
        form.put("uin", "0");
        form.put("format", "json");
        form.put("cid", "205360772");
        form.put("reqtype", "2");
        form.put("biztype", "1");
        form.put("topid", songId);
        form.put("cmd", "8");
        form.put("needmusiccrit", "1");
        form.put("pagenum", String.valueOf(page - 1));
        form.put("pagesize", String.valueOf(limit));
        JsonObject root = parseObj(postForm("http://c.y.qq.com/base/fcgi-bin/fcg_global_comment_h5.fcg",
                headers("User-Agent", "Mozilla/5.0 (compatible; MSIE 9.0; Windows NT 6.1; WOW64; Trident/5.0)"), form));
        if (lng(root, "code") != 0) throw new Exception("获取评论失败");
        JsonObject comment = obj(root, "comment");
        Page result = new Page();
        result.total = comment == null ? 0 : lng(comment, "commenttotal");
        result.comments = filterTxNew(comment == null ? null : arr(comment, "commentlist"));
        return result;
    }

    private static List<Comment> filterTxNew(JsonArray raw) {
        List<Comment> list = new ArrayList<>();
        if (raw == null) return list;
        for (JsonElement el : raw) {
            JsonObject item = obj(el);
            if (item == null) continue;
            long timeMs = txTimeMs(str(item, "time"));
            boolean root = str(item, "rootcommentid").equals(str(item, "commentid"));
            Comment c = new Comment();
            c.id = str(item, "rootcommentid") + "_" + str(item, "commentid");
            c.content = txEmoji(str(item, "rootcommentcontent")).replace("\\n", "\n");
            c.timeMs = root ? timeMs : 0;
            c.time = root ? formatTime(timeMs) : "";
            String nick = str(item, "rootcommentnick");
            c.user = nick.length() > 1 ? nick.substring(1) : nick;
            c.avatar = str(item, "avatarurl");
            c.like = lng(item, "praisenum");
            JsonArray middle = arr(item, "middlecommentcontent");
            if (middle != null) {
                for (JsonElement subEl : middle) {
                    JsonObject sub = obj(subEl);
                    if (sub == null) continue;
                    Comment r = new Comment();
                    r.id = "sub_" + str(item, "rootcommentid") + "_" + str(sub, "subcommentid");
                    r.content = txEmoji(str(sub, "subcommentcontent")).replace("\\n", "\n");
                    boolean same = str(sub, "subcommentid").equals(str(item, "commentid"));
                    r.timeMs = same ? timeMs : 0;
                    r.time = same ? formatTime(timeMs) : "";
                    String replyNick = str(sub, "replynick");
                    r.user = replyNick.length() > 1 ? replyNick.substring(1) : replyNick;
                    r.avatar = str(sub, "avatarurl");
                    r.like = lng(sub, "praisenum");
                    c.reply.add(r);
                }
            }
            c.replyNum = c.reply.size();
            list.add(c);
        }
        return list;
    }

    private static Page fetchTxHot(String songId, int page, int limit) throws Exception {
        JsonObject comm = new JsonObject();
        comm.addProperty("cv", 4747474);
        comm.addProperty("ct", 24);
        comm.addProperty("format", "json");
        comm.addProperty("inCharset", "utf-8");
        comm.addProperty("outCharset", "utf-8");
        comm.addProperty("notice", 0);
        comm.addProperty("platform", "yqq.json");
        comm.addProperty("needNewCode", 1);
        comm.addProperty("uin", 0);
        JsonObject param = new JsonObject();
        param.addProperty("BizType", 1);
        param.addProperty("BizId", songId);
        param.addProperty("LastCommentSeqNo", "");
        param.addProperty("PageSize", limit);
        param.addProperty("PageNum", page - 1);
        param.addProperty("HotType", 1);
        param.addProperty("WithAirborne", 0);
        param.addProperty("PicEnable", 1);
        JsonObject req = new JsonObject();
        req.addProperty("module", "music.globalComment.CommentRead");
        req.addProperty("method", "GetHotCommentList");
        req.add("param", param);
        JsonObject data = new JsonObject();
        data.add("comm", comm);
        data.add("req", req);
        JsonObject root = parseObj(postJson("https://u.y.qq.com/cgi-bin/musicu.fcg",
                headers("User-Agent", "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/113.0.0.0 Safari/537.36 Edg/113.0.0.0",
                        "Referer", "https://y.qq.com/", "Origin", "https://y.qq.com"),
                data.toString()));
        JsonObject reqObj = obj(root, "req");
        if (lng(root, "code") != 0 || reqObj == null || lng(reqObj, "code") != 0) {
            throw new Exception("获取热门评论失败");
        }
        JsonObject commentList = obj(obj(reqObj, "data"), "CommentList");
        Page result = new Page();
        result.total = commentList == null ? 0 : lng(commentList, "Total");
        result.comments = filterTxHot(commentList == null ? null : arr(commentList, "Comments"));
        return result;
    }

    private static List<Comment> filterTxHot(JsonArray raw) {
        List<Comment> list = new ArrayList<>();
        if (raw == null) return list;
        for (JsonElement el : raw) {
            JsonObject item = obj(el);
            if (item == null) continue;
            list.add(txHotComment(item, false));
        }
        return list;
    }

    private static Comment txHotComment(JsonObject item, boolean sub) {
        Comment c = new Comment();
        c.id = (sub ? "sub_" : "") + str(item, "SeqNo") + "_" + str(item, "CmId");
        c.content = txEmoji(str(item, "Content")).replace("\\n", "\n");
        c.timeMs = txTimeMs(str(item, "PubTime"));
        c.time = formatTime(c.timeMs);
        c.user = str(item, "Nick");
        c.avatar = str(item, "Avatar");
        c.like = lng(item, "PraiseNum");
        JsonArray subs = arr(item, "SubComments");
        if (subs != null) {
            for (JsonElement el : subs) {
                JsonObject s = obj(el);
                if (s != null) c.reply.add(txHotComment(s, true));
            }
        }
        c.replyNum = c.reply.size();
        return c;
    }

    private static long txTimeMs(String time) {
        if (time == null || time.length() < 10) return 0;
        long sec = parseLong(time);
        return sec > 0 ? sec * 1000L : 0;
    }

    // 官方 tx/comment.js 表情表子集（[em]eXXXXXX[/em] -> emoji）
    private static final Map<String, String> TX_EMOJI = new HashMap<>();
    static {
        String[][] pairs = {
                {"e400846", "😘"}, {"e400874", "😴"}, {"e400825", "😃"}, {"e400847", "😙"},
                {"e400835", "😍"}, {"e400873", "😳"}, {"e400836", "😎"}, {"e400867", "😭"},
                {"e400832", "😊"}, {"e400837", "😏"}, {"e400875", "😫"}, {"e400831", "😉"},
                {"e400855", "😡"}, {"e400823", "😄"}, {"e400862", "😨"}, {"e400844", "😖"},
                {"e400841", "😓"}, {"e400830", "😈"}, {"e400828", "😆"}, {"e400833", "😋"},
                {"e400822", "😀"}, {"e400843", "😕"}, {"e400829", "😇"}, {"e400824", "😂"},
                {"e400834", "😌"}, {"e400877", "😷"}, {"e400132", "🍉"}, {"e400181", "🍺"},
                {"e401067", "☕️"}, {"e400186", "🥧"}, {"e400343", "🐷"}, {"e400116", "🌹"},
                {"e400126", "🍃"}, {"e400613", "💋"}, {"e401236", "❤️"}, {"e400622", "💔"},
                {"e400637", "💣"}, {"e400643", "💩"}, {"e400773", "🔪"}, {"e400102", "🌛"},
                {"e401328", "🌞"}, {"e400420", "👏"}, {"e400914", "🙌"}, {"e400408", "👍"},
                {"e400414", "👎"}, {"e401121", "✋"}, {"e400396", "👋"}, {"e400384", "👉"},
                {"e401115", "✊"}, {"e400402", "👌"}, {"e400905", "🙈"}, {"e400906", "🙉"},
                {"e400907", "🙊"}, {"e400562", "👻"}, {"e400932", "🙏"}, {"e400644", "💪"},
                {"e400611", "💉"}, {"e400185", "🎁"}, {"e400655", "💰"}, {"e400325", "🐥"},
                {"e400612", "💊"}, {"e400198", "🎉"}, {"e401685", "⚡️"}, {"e400631", "💝"},
                {"e400768", "🔥"}, {"e400432", "👑"},
        };
        for (String[] pair : pairs) TX_EMOJI.put(pair[0], pair[1]);
    }

    private static String txEmoji(String msg) {
        if (msg == null || msg.isEmpty()) return "";
        Matcher m = Pattern.compile("\\[em\\](e\\d+)\\[/em\\]").matcher(msg);
        StringBuffer sb = new StringBuffer();
        while (m.find()) {
            String emoji = TX_EMOJI.get(m.group(1));
            m.appendReplacement(sb, Matcher.quoteReplacement(emoji == null ? "" : emoji));
        }
        m.appendTail(sb);
        return sb.toString();
    }

    // ================= wy 网易（官方 wy/comment.js + weapi） =================

    private static class WyCursor {
        int page = 0;
        long cursor = 0;
        long prevCursor = 0;
        long offset = 0;
        int orderType = 1;
    }

    private static Page fetchWy(LxSong song, int page, int limit, boolean hot) throws Exception {
        requireId(song.songmid, "网易歌曲 id 为空");
        String rid = "R_SO_4_" + song.songmid;
        Map<String, String> h = headers(
                "User-Agent", "Mozilla/5.0 (X11; Linux x86_64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/60.0.3112.90 Safari/537.36",
                "Origin", "https://music.163.com", "Referer", "http://music.163.com/");
        Page result = new Page();
        if (hot) {
            JsonObject param = new JsonObject();
            param.addProperty("rid", rid);
            param.addProperty("limit", limit);
            param.addProperty("offset", limit * (page - 1));
            param.addProperty("beforeTime", String.valueOf(System.currentTimeMillis()));
            JsonObject root = wyWeapi("https://music.163.com/weapi/v1/resource/hotcomments/" + rid, param, h);
            if (lng(root, "code") != 200) throw new Exception("获取热门评论失败");
            result.total = lng(root, "total");
            result.comments = filterWy(arr(root, "hotComments"));
            return result;
        }
        // 官方 cursorTools：游标分页状态机
        WyCursor state = WY_CURSOR.get(song.songmid);
        if (state == null) {
            state = new WyCursor();
            WY_CURSOR.put(song.songmid, state);
        }
        long cursor;
        long offset;
        int orderType;
        synchronized (state) {
            if (page == 1) {
                state.page = 1;
                cursor = state.cursor = state.prevCursor = System.currentTimeMillis();
                orderType = 1;
                offset = 0;
            } else if (state.page > 0) {
                cursor = state.cursor;
                if (page > state.page) {
                    orderType = 1;
                    offset = (long) (page - state.page - 1) * limit;
                } else if (page < state.page) {
                    orderType = 0;
                    offset = (long) (state.page - page - 1) * limit;
                } else {
                    cursor = state.cursor = state.prevCursor;
                    offset = state.offset;
                    orderType = state.orderType;
                }
            } else {
                // 未从第 1 页开始：按第 1 页游标尽力取（官方此时 orderType/cursor 为 undefined 会失败）
                cursor = System.currentTimeMillis();
                orderType = 1;
                offset = (long) (page - 1) * limit;
            }
        }
        JsonObject param = new JsonObject();
        param.addProperty("cursor", cursor);
        param.addProperty("offset", offset);
        param.addProperty("orderType", orderType);
        param.addProperty("pageNo", page);
        param.addProperty("pageSize", limit);
        param.addProperty("rid", rid);
        param.addProperty("threadId", rid);
        JsonObject root = wyWeapi("https://music.163.com/weapi/comment/resource/comments/get", param, h);
        if (lng(root, "code") != 200) throw new Exception("获取评论失败");
        JsonObject data = obj(root, "data");
        synchronized (state) {
            state.prevCursor = state.cursor;
            state.cursor = data == null ? cursor : lng(data, "cursor");
            state.offset = offset;
            state.orderType = orderType;
            state.page = page;
        }
        result.total = data == null ? 0 : lng(data, "totalCount");
        result.comments = filterWy(data == null ? null : arr(data, "comments"));
        return result;
    }

    private static List<Comment> filterWy(JsonArray raw) {
        List<Comment> list = new ArrayList<>();
        if (raw == null) return list;
        for (JsonElement el : raw) {
            JsonObject item = obj(el);
            if (item == null) continue;
            Comment c = wyComment(item);
            JsonArray beReplied = arr(item, "beReplied");
            JsonObject replyData = beReplied != null && beReplied.size() > 0 ? obj(beReplied.get(0)) : null;
            if (replyData != null && !str(replyData, "content").isEmpty()) {
                Comment parent = new Comment();
                parent.id = c.id;
                parent.content = wyEmoji(str(replyData, "content"));
                parent.timeMs = c.timeMs;
                JsonObject user = obj(replyData, "user");
                parent.user = user == null ? "" : str(user, "nickname");
                parent.avatar = user == null ? "" : str(user, "avatarUrl");
                parent.reply.add(c);
                parent.replyNum = 1;
                list.add(parent);
            } else {
                list.add(c);
            }
        }
        return list;
    }

    private static Comment wyComment(JsonObject item) {
        Comment c = new Comment();
        c.id = str(item, "commentId");
        c.content = wyEmoji(str(item, "content"));
        c.timeMs = lng(item, "time");
        c.time = formatTime(c.timeMs);
        JsonObject user = obj(item, "user");
        c.user = user == null ? "" : str(user, "nickname");
        c.avatar = user == null ? "" : str(user, "avatarUrl");
        c.like = lng(item, "likedCount");
        return c;
    }

    // 官方 wy/comment.js 表情表（[大笑] -> emoji）
    private static final String[][] WY_EMOJI = {
            {"大笑", "😃"}, {"可爱", "😊"}, {"憨笑", "☺️"}, {"色", "😍"}, {"亲亲", "😙"},
            {"惊恐", "😱"}, {"流泪", "😭"}, {"亲", "😚"}, {"呆", "😳"}, {"哀伤", "😔"},
            {"呲牙", "😁"}, {"吐舌", "😝"}, {"撇嘴", "😒"}, {"怒", "😡"}, {"奸笑", "😏"},
            {"汗", "😓"}, {"痛苦", "😖"}, {"惶恐", "😰"}, {"生病", "😨"}, {"口罩", "😷"},
            {"大哭", "😂"}, {"晕", "😵"}, {"发怒", "👿"}, {"开心", "😄"}, {"鬼脸", "😜"},
            {"皱眉", "😞"}, {"流感", "😢"}, {"爱心", "❤️"}, {"心碎", "💔"}, {"钟情", "💘"},
            {"星星", "⭐️"}, {"生气", "💢"}, {"便便", "💩"}, {"强", "👍"}, {"弱", "👎"},
            {"拜", "🙏"}, {"牵手", "👫"}, {"跳舞", "👯‍♀️"}, {"禁止", "🙅‍♀️"}, {"这边", "💁‍♀️"},
            {"爱意", "💏"}, {"示爱", "👩‍❤️‍👨"}, {"嘴唇", "👄"}, {"狗", "🐶"}, {"猫", "🐱"},
            {"猪", "🐷"}, {"兔子", "🐰"}, {"小鸡", "🐤"}, {"公鸡", "🐔"}, {"幽灵", "👻"},
            {"圣诞", "🎅"}, {"外星", "👽"}, {"钻石", "💎"}, {"礼物", "🎁"}, {"男孩", "👦"},
            {"女孩", "👧"}, {"蛋糕", "🎂"}, {"18", "🔞"}, {"圈", "⭕"}, {"叉", "❌"},
    };

    private static String wyEmoji(String text) {
        if (text == null || text.isEmpty()) return "";
        for (String[] pair : WY_EMOJI) text = text.replace("[" + pair[0] + "]", pair[1]);
        return text;
    }

    /** 官方 wy/utils/crypto.js weapi：AES-128-CBC 两层 + RSA(NoPadding)，与 LxApi 同写法。 */
    private static JsonObject wyWeapi(String url, JsonObject param, Map<String, String> h) throws Exception {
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
        Map<String, String> form = new LinkedHashMap<>();
        form.put("params", params);
        form.put("encSecKey", bytesToHex(cipher.doFinal(buffer)));
        return parseObj(postForm(url, h, form));
    }

    private static String aesCbcBase64(String text, String key) throws Exception {
        Cipher cipher = Cipher.getInstance("AES/CBC/PKCS5Padding");
        cipher.init(Cipher.ENCRYPT_MODE,
                new SecretKeySpec(key.getBytes(StandardCharsets.UTF_8), "AES"),
                new IvParameterSpec("0102030405060708".getBytes(StandardCharsets.UTF_8)));
        return Base64.encodeToString(cipher.doFinal(text.getBytes(StandardCharsets.UTF_8)), Base64.NO_WRAP);
    }

    // ================= mg 咪咕（官方 mg/comment.js） =================

    private static Page fetchMg(LxSong song, int page, int limit, boolean hot) throws Exception {
        // 本壳 LxSong.songmid 对咪咕即 songId（LxApi mgSongSearch 等均如此填），官方 getSongId 在此等价直用
        requireId(song.songmid, "咪咕歌曲 id 为空");
        String ua = "Mozilla/5.0 (iPhone; CPU iPhone OS 13_2_3 like Mac OS X) AppleWebKit/605.1.15 (KHTML, like Gecko) Version/13.0.3 Mobile/15E148 Safari/604.1";
        Page result = new Page();
        if (hot) {
            String url = "https://app.c.nf.migu.cn/MIGUM3.0/user/comment/stack/v1.0?pageSize=" + limit
                    + "&queryType=2&resourceId=" + song.songmid + "&resourceType=2&hotCommentStart=" + ((page - 1) * limit);
            JsonObject root = parseObj(get(url, headers("User-Agent", ua)));
            if (!"000000".equals(str(root, "code"))) throw new Exception("获取热门评论失败");
            JsonObject data = obj(root, "data");
            result.total = data == null ? 0 : parseLong(str(data, "cfgHotCount"));
            result.comments = filterMg(data == null ? null : arr(data, "hotComments"));
            return result;
        }
        if (page == 1) {
            // 官方 page==1 清游标；这里只清本歌的
            for (String key : new ArrayList<>(MG_LAST_ID.keySet())) {
                if (key.startsWith(song.songmid + "|")) MG_LAST_ID.remove(key);
            }
        }
        String lastId = MG_LAST_ID.getOrDefault(song.songmid + "|" + page, "");
        if (lastId.isEmpty() && page > 1) throw new Exception("获取评论失败（请从第一页顺序加载）");
        String url = "https://app.c.nf.migu.cn/MIGUM3.0/user/comment/stack/v1.0?pageSize=" + limit
                + "&queryType=1&resourceId=" + song.songmid + "&resourceType=2&commentId=" + lastId;
        JsonObject root = parseObj(get(url, headers("User-Agent", ua)));
        if (!"000000".equals(str(root, "code"))) throw new Exception("获取评论失败");
        JsonObject data = obj(root, "data");
        result.total = data == null ? 0 : parseLong(str(data, "commentNums"));
        result.comments = filterMg(data == null ? null : arr(data, "comments"));
        MG_LAST_ID.put(song.songmid + "|" + (page + 1),
                result.comments.isEmpty() ? "" : result.comments.get(result.comments.size() - 1).id);
        return result;
    }

    private static List<Comment> filterMg(JsonArray raw) {
        List<Comment> list = new ArrayList<>();
        if (raw == null) return list;
        for (JsonElement el : raw) {
            JsonObject item = obj(el);
            if (item == null) continue;
            Comment c = new Comment();
            c.id = str(item, "commentId");
            c.content = str(item, "commentInfo");
            c.timeMs = parseDateMs(str(item, "commentTime"));
            c.time = c.timeMs > 0 ? formatTime(c.timeMs) : str(item, "commentTime");
            JsonObject user = obj(item, "user");
            c.user = user == null ? "" : str(user, "nickName");
            c.avatar = user == null ? "" : firstNonEmpty(str(user, "middleIcon"), str(user, "bigIcon"), str(user, "smallIcon"));
            JsonObject op = obj(item, "opNumItem");
            c.like = op == null ? 0 : lng(op, "thumbNum");
            c.replyNum = (int) lng(item, "replyTotalCount");
            JsonArray replies = arr(item, "replyComments");
            if (replies != null) {
                for (JsonElement rEl : replies) {
                    JsonObject rItem = obj(rEl);
                    if (rItem == null) continue;
                    Comment r = new Comment();
                    r.id = str(rItem, "replyId");
                    r.content = str(rItem, "replyInfo");
                    r.timeMs = parseDateMs(str(rItem, "replyTime"));
                    r.time = r.timeMs > 0 ? formatTime(r.timeMs) : str(rItem, "replyTime");
                    JsonObject rUser = obj(rItem, "user");
                    r.user = rUser == null ? "" : str(rUser, "nickName");
                    r.avatar = rUser == null ? "" : firstNonEmpty(str(rUser, "middleIcon"), str(rUser, "bigIcon"), str(rUser, "smallIcon"));
                    c.reply.add(r);
                }
            }
            list.add(c);
        }
        return list;
    }

    // ================= 工具（与 LxApi 同写法） =================

    private static void requireId(String id, String message) throws Exception {
        if (id == null || id.trim().isEmpty()) throw new Exception(message);
    }

    private static String firstNonEmpty(String... values) {
        for (String v : values) if (v != null && !v.isEmpty()) return v;
        return "";
    }

    /** 官方 dateFormat2：1 分钟内 x秒前、1 小时内 x分钟前、1 天内 x小时前、其余日期。 */
    static String formatTime(long timeMs) {
        if (timeMs <= 0) return "";
        long differ = (System.currentTimeMillis() - timeMs) / 1000;
        if (differ < 0) differ = 0;
        if (differ < 60) return differ + "秒前";
        if (differ < 3600) return (differ / 60) + "分钟前";
        if (differ < 86400) return (differ / 3600) + "小时前";
        return new SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.CHINA).format(new Date(timeMs));
    }

    private static long parseDateMs(String text) {
        if (text == null || text.trim().isEmpty()) return 0;
        String value = text.trim();
        long num = parseLong(value);
        if (num > 0 && value.matches("\\d+")) return value.length() <= 10 ? num * 1000L : num;
        for (String pattern : new String[]{"yyyy-MM-dd HH:mm:ss", "yyyy-MM-dd HH:mm", "yyyy/MM/dd HH:mm:ss"}) {
            try {
                Date date = new SimpleDateFormat(pattern, Locale.CHINA).parse(value);
                if (date != null) return date.getTime();
            } catch (Exception ignored) {
            }
        }
        return 0;
    }

    private static String get(String url, Map<String, String> headers) throws Exception {
        try (Response resp = OkHttp.newCall(url, headers).execute()) {
            return resp.body() == null ? "" : resp.body().string();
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

    private static JsonObject parseObj(String body) {
        if (body == null || body.trim().isEmpty()) return new JsonObject();
        try {
            JsonElement el = JsonParser.parseString(body.trim());
            return el != null && el.isJsonObject() ? el.getAsJsonObject() : new JsonObject();
        } catch (Exception e) {
            return new JsonObject();
        }
    }

    private static JsonObject obj(JsonElement el) {
        return el != null && el.isJsonObject() ? el.getAsJsonObject() : null;
    }

    private static JsonObject obj(JsonObject parent, String key) {
        if (parent == null || !parent.has(key)) return null;
        return obj(parent.get(key));
    }

    private static JsonArray arr(JsonObject parent, String key) {
        if (parent == null || !parent.has(key) || !parent.get(key).isJsonArray()) return null;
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

    private static long parseLong(String s) {
        try {
            return (long) Double.parseDouble(s);
        } catch (Exception e) {
            return 0;
        }
    }

    private static String md5(String text) throws Exception {
        return bytesToHex(MessageDigest.getInstance("MD5").digest(text.getBytes(StandardCharsets.UTF_8)));
    }

    private static String bytesToHex(byte[] bytes) {
        StringBuilder sb = new StringBuilder(bytes.length * 2);
        for (byte b : bytes) sb.append(String.format("%02x", b & 0xFF));
        return sb.toString();
    }

    /** 官方 decodeName 常用实体子集。 */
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
}
