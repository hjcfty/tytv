package com.cfty.tv.lx;

import android.content.Context;
import android.os.Handler;
import android.os.Looper;
import android.util.Base64;
import android.util.Log;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.whl.quickjs.android.QuickJSLoader;
import com.whl.quickjs.wrapper.JSFunction;
import com.whl.quickjs.wrapper.QuickJSContext;

import java.io.InputStream;
import java.lang.reflect.Array;
import java.lang.reflect.Field;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.security.Key;
import java.security.KeyFactory;
import java.security.MessageDigest;
import java.security.spec.KeySpec;
import java.security.spec.X509EncodedKeySpec;
import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import javax.crypto.Cipher;
import javax.crypto.spec.IvParameterSpec;
import javax.crypto.spec.SecretKeySpec;

import okhttp3.Call;
import okhttp3.FormBody;
import okhttp3.Headers;
import okhttp3.MediaType;
import okhttp3.MultipartBody;
import okhttp3.OkHttpClient;
import okhttp3.Request;
import okhttp3.RequestBody;
import okhttp3.Response;
import okhttp3.ResponseBody;

/**
 * LX 自定义源脚本引擎：官方 preload 协议的原生宿主实现。
 *
 * 协议对照 lyswhut/lx-music-mobile v1.9.4（Apache-2.0）：
 *  - preload 脚本随包 assets/lx/user-api-preload.js，定义 globalThis.lx_setup 与 lx 对象；
 *  - 宿主注入 __lx_native_call__ + 6 个原生函数
 *    (__lx_native_call__set_timeout / __utils_str2b64 / __utils_b642buf /
 *     __utils_str2md5 / __utils_aes_encrypt / __utils_rsa_encrypt)，
 *    实现照官方 userApi/QuickJS.java + crypto/AES.java + crypto/RSA.java 翻译；
 *  - 调 lx_setup(key,id,name,description,version,author,homepage,rawScript) 后 evaluate 用户脚本；
 *  - 脚本 lx.send('inited',{sources}) -> nativeCall('init',{info:{sources},status})，
 *    sources 形如 {kw:{type:'music',actions:['musicUrl'],qualitys:['128k',...]}}；
 *  - 宿主派发 __lx_native__(key,'request',JSON{requestKey,data:{source,action,info}})，
 *    脚本 lx.on('request') 处理后 nativeCall('response',{requestKey,status,result|errorMessage})；
 *  - 脚本 lx.request(url,options,cb) -> nativeCall('request',{requestKey,url,options})，
 *    宿主用 OkHttp 代发（语义照官方 core/init/userApi/request.js），
 *    回 __lx_native__(key,'response',JSON{requestKey,error,response})；
 *    lx.request 返回的取消函数 -> nativeCall('cancelRequest', requestKey)。
 *
 * 线程模型：每个启用脚本一个独立 QuickJSContext + 一条专用单线程，
 * 上下文的创建/evaluate/调用/销毁全部在该线程（QuickJS 无跨线程保护，跨线程 destroy 会崩）。
 * 原生函数在 JS 线程被同步调用；set_timeout 到期、HTTP 响应、request 派发都投递回 JS 线程。
 * 取链流程（多脚本按启用顺序逐个尝试、单脚本 20s 超时）在引擎后台线程串行执行，
 * Callback 统一切回主线程回调，界面可直接 Toast/更新 UI。
 */
public class LxScriptEngine {

    public interface Callback {
        void onResult(String result);
        void onError(String message);
    }

    private static final String TAG = "LxScriptEngine";
    /** 单脚本请求超时，照官方 sendUserApiRequest 的 20_000。 */
    private static final long REQUEST_TIMEOUT_MS = 20_000;
    /** 脚本加载后等 inited 的上限（官方无此超时，这里防脚本永不 inited 卡住整条链）。 */
    private static final long INIT_TIMEOUT_MS = 10_000;
    /** lx.request 默认超时，照官方 request.js 的 13_000。 */
    private static final long HTTP_DEFAULT_TIMEOUT_MS = 13_000;
    private static final String[] QUALITY_ORDER = {"128k", "320k", "flac", "flac24bit"};

    private final Context context;
    private final LxStore store;
    private final Handler mainHandler = new Handler(Looper.getMainLooper());
    /** 取链串行队列：同一时刻只跑一条多脚本尝试链，避免并发请求互相抢脚本。 */
    private final ExecutorService worker = Executors.newSingleThreadExecutor(r -> daemon(r, "lx-engine"));
    private final ScheduledExecutorService scheduler =
            Executors.newScheduledThreadPool(1, r -> daemon(r, "lx-timer"));
    private final OkHttpClient http = new OkHttpClient.Builder()
            .connectTimeout(15, TimeUnit.SECONDS)
            .readTimeout(30, TimeUnit.SECONDS)
            .writeTimeout(15, TimeUnit.SECONDS)
            .build();
    /** name -> 已加载会话；脚本内容变化/删除/禁用时失效。 */
    private final Map<String, Session> sessions = new ConcurrentHashMap<>();

    private static volatile boolean nativeLoaded;

    public LxScriptEngine(Context context) {
        this.context = context.getApplicationContext();
        this.store = new LxStore(context);
    }

    private static Thread daemon(Runnable r, String name) {
        Thread t = new Thread(r, name);
        t.setDaemon(true);
        return t;
    }

    private static synchronized void ensureNativeLoaded() {
        if (nativeLoaded) return;
        // QuickJSContext.create() 前必须显式加载 .so（壳子 quickjs Loader / QuickJsPluginRuntime 同此做法）。
        QuickJSLoader.init();
        nativeLoaded = true;
    }

    /** 读取随包的官方 preload 协议脚本。 */
    public String preloadScript() {
        try (InputStream in = context.getAssets().open("lx/user-api-preload.js")) {
            byte[] buf = new byte[in.available()];
            int off = 0;
            while (off < buf.length) {
                int n = in.read(buf, off, buf.length - off);
                if (n < 0) break;
                off += n;
            }
            return new String(buf, 0, off, StandardCharsets.UTF_8);
        } catch (Exception e) {
            return "";
        }
    }

    // ---------- 脚本管理（存 LxStore.SOURCES：[{name,script,enabled}]，顺序即尝试顺序） ----------

    /** 已导入的音源脚本名称列表（含禁用，按存储顺序）。 */
    public List<String> scriptNames() {
        List<String> names = new ArrayList<>();
        for (JsonElement el : store.loadSources()) {
            if (!el.isJsonObject()) continue;
            JsonObject item = el.getAsJsonObject();
            if (item.has("name")) names.add(item.get("name").getAsString());
        }
        return names;
    }

    /**
     * 导入一个音源脚本（名称 + 脚本全文），同名覆盖且保持原顺序位置，新脚本追加到末尾。
     * 导入即启用；旧会话立即失效，下次请求按新内容重载。
     */
    public boolean importScript(String name, String script) {
        if (name == null || name.trim().isEmpty() || script == null) return false;
        JsonArray arr = store.loadSources();
        boolean replaced = false;
        for (JsonElement el : arr) {
            if (!el.isJsonObject()) continue;
            JsonObject item = el.getAsJsonObject();
            if (name.equals(str(item, "name"))) {
                item.addProperty("script", script);
                item.addProperty("enabled", true);
                replaced = true;
                break;
            }
        }
        if (!replaced) {
            JsonObject item = new JsonObject();
            item.addProperty("name", name);
            item.addProperty("script", script);
            item.addProperty("enabled", true);
            arr.add(item);
        }
        boolean ok = store.saveSources(arr);
        if (ok) invalidateSession(name);
        return ok;
    }

    /** 删除脚本并销毁其会话。 */
    public boolean deleteScript(String name) {
        JsonArray arr = store.loadSources();
        JsonArray next = new JsonArray();
        boolean removed = false;
        for (JsonElement el : arr) {
            if (el.isJsonObject() && name != null && name.equals(str(el.getAsJsonObject(), "name"))) {
                removed = true;
                continue;
            }
            next.add(el);
        }
        boolean ok = removed && store.saveSources(next);
        if (ok) invalidateSession(name);
        return ok;
    }

    /** 启用/禁用脚本；禁用立即销毁会话，启用后下次请求才加载。旧数据无 enabled 字段视为启用。 */
    public boolean setEnabled(String name, boolean enabled) {
        JsonArray arr = store.loadSources();
        boolean found = false;
        for (JsonElement el : arr) {
            if (!el.isJsonObject()) continue;
            JsonObject item = el.getAsJsonObject();
            if (name != null && name.equals(str(item, "name"))) {
                item.addProperty("enabled", enabled);
                found = true;
                break;
            }
        }
        boolean ok = found && store.saveSources(arr);
        if (ok && !enabled) invalidateSession(name);
        return ok;
    }

    /**
     * 按给定名称顺序整体重排音源（changes33 长按拖动调序落盘）：
     * 顺序即轮询尝试顺序；名单外的源（拖动期间新导入的）保持原相对序附在尾部。
     */
    public boolean reorderScripts(java.util.List<String> namesInOrder) {
        if (namesInOrder == null || namesInOrder.isEmpty()) return false;
        JsonArray arr = store.loadSources();
        java.util.Map<String, JsonElement> byName = new java.util.LinkedHashMap<>();
        for (JsonElement el : arr) {
            if (el.isJsonObject()) byName.put(str(el.getAsJsonObject(), "name"), el);
        }
        JsonArray next = new JsonArray();
        for (String name : namesInOrder) {
            JsonElement el = byName.remove(name);
            if (el != null) next.add(el);
        }
        for (JsonElement el : byName.values()) next.add(el);
        if (next.size() != arr.size()) return false;
        return store.saveSources(next);
    }

    /** 已导入音源名 -> 脚本头 @version（无版本号为空串），一次读 sources.json，供音源市场标记已安装/可更新。 */
    public Map<String, String> scriptVersions() {
        Map<String, String> result = new java.util.LinkedHashMap<>();
        for (JsonElement el : store.loadSources()) {
            if (!el.isJsonObject()) continue;
            JsonObject item = el.getAsJsonObject();
            String name = str(item, "name");
            if (name.isEmpty()) continue;
            String script = str(item, "script");
            String head = script.length() > 4000 ? script.substring(0, 4000) : script;
            result.put(name, scriptMeta(head, "version"));
        }
        return result;
    }

    public boolean isEnabled(String name) {
        for (JsonElement el : store.loadSources()) {
            if (!el.isJsonObject()) continue;
            JsonObject item = el.getAsJsonObject();
            if (name != null && name.equals(str(item, "name"))) return enabledOf(item);
        }
        return false;
    }

    private static boolean enabledOf(JsonObject item) {
        return !item.has("enabled") || !item.get("enabled").isJsonPrimitive()
                || item.get("enabled").getAsBoolean();
    }

    private void invalidateSession(String name) {
        Session session = sessions.remove(name);
        if (session != null) session.destroy();
    }

    /** 销毁全部脚本会话与后台线程；引擎用完（如界面退出且不再取链）时调用，之后不可再用。 */
    public void destroy() {
        for (Session session : sessions.values()) session.destroy();
        sessions.clear();
        worker.shutdownNow();
        scheduler.shutdownNow();
    }

    // ---------- 请求派发 ----------

    /** 请求播放链接。quality 如 128k/320k/flac/flac24bit；多脚本按启用顺序尝试，首个成功即返回。 */
    public void requestMusicUrl(LxSong song, String quality, Callback callback) {
        dispatch(song, "musicUrl", quality == null || quality.isEmpty() ? "320k" : quality, callback);
    }

    /** 请求歌词，结果为歌词文本（脚本返回的 lyric 字段）。注意 preload 只允许 local 源声明 lyric，
     *  在线源脚本通常不提供，全部不支持时回调 onError。 */
    public void requestLyric(LxSong song, Callback callback) {
        dispatch(song, "lyric", null, callback);
    }

    /** 请求封面图 URL（同 lyric，preload 只允许 local 源声明 pic）。 */
    public void requestPic(LxSong song, Callback callback) {
        dispatch(song, "pic", null, callback);
    }

    private void dispatch(LxSong song, String action, String quality, Callback callback) {
        if (song == null || callback == null) return;
        worker.execute(() -> {
            String result = null;
            String lastError = null;
            List<JsonObject> candidates = enabledScripts();
            if (candidates.isEmpty()) {
                postError(callback, "未导入音源脚本，落雪官方不提供取链，请先导入 LX 音源");
                return;
            }
            boolean anyDeclared = false;
            for (JsonObject item : candidates) {
                String name = str(item, "name");
                try {
                    Session session = sessionFor(item);
                    session.ensureInit();
                    if (!session.supports(song.source, action)) continue;
                    anyDeclared = true;
                    result = session.request(song, action, quality);
                    if (result != null && !result.isEmpty()) break;
                    lastError = name + " 返回空结果";
                } catch (Exception e) {
                    lastError = name + "：" + messageOf(e);
                    Log.w(TAG, "script " + name + " " + action + " failed: " + lastError);
                }
            }
            if (result != null && !result.isEmpty()) {
                String value = result;
                mainHandler.post(() -> callback.onResult(value));
            } else if (!anyDeclared) {
                postError(callback, "已启用的音源均不支持 " + song.source + " 的 " + action + "，请导入/启用对应音源");
            } else {
                postError(callback, lastError == null ? "取链失败" : lastError);
            }
        });
    }

    private void postError(Callback callback, String message) {
        mainHandler.post(() -> callback.onError(message));
    }

    private List<JsonObject> enabledScripts() {
        List<JsonObject> list = new ArrayList<>();
        for (JsonElement el : store.loadSources()) {
            if (!el.isJsonObject()) continue;
            JsonObject item = el.getAsJsonObject();
            if (enabledOf(item) && !str(item, "script").isEmpty()) list.add(item);
        }
        return list;
    }

    private Session sessionFor(JsonObject item) {
        String name = str(item, "name");
        String script = str(item, "script");
        Session session = sessions.get(name);
        if (session != null && session.scriptHash == script.hashCode()) return session;
        if (session != null) invalidateSession(name);
        session = new Session(name, script);
        sessions.put(name, session);
        return session;
    }

    private static String messageOf(Throwable e) {
        String msg = e.getMessage();
        return msg == null || msg.isEmpty() ? e.getClass().getSimpleName() : msg;
    }

    private static String str(JsonObject obj, String key) {
        if (obj == null || !obj.has(key) || obj.get(key).isJsonNull()) return "";
        JsonElement el = obj.get(key);
        return el.isJsonPrimitive() ? el.getAsString() : "";
    }

    // ---------- musicInfo 构建 ----------

    /**
     * 按 LX 脚本生态的扁平字段构建 musicInfo（脚本实际读取的形态），
     * 同时附官方新版 meta 嵌套结构，两边脚本都能用：
     * {id,name,singer,albumName,albumId,source,songmid,hash,interval,img,
     *  types:[{type,size,hash?}],_types:{128k:{size,hash?}},picUrl,songId,
     *  meta:{songId,albumName,albumId,picUrl,qualitys,_qualitys,hash,strMediaMid,copyrightId}}
     * LxSong.img / types 若存在则反射读取（兼容字段类型 String / 集合 / 数组 / 带 type,size,hash 的对象），
     * 旧版 LxSong 无此二字段时 img=null、types=[]，不影响编译与取链。
     */
    static JsonObject buildMusicInfo(LxSong song) {
        JsonObject info = new JsonObject();
        String img = readStringField(song, "img");
        JsonArray types = readTypes(song);
        fillTypeHashes(song, types);
        JsonObject typesMap = new JsonObject();
        for (JsonElement el : types) {
            if (!el.isJsonObject()) continue;
            JsonObject t = el.getAsJsonObject();
            JsonObject entry = new JsonObject();
            if (t.has("size")) entry.add("size", t.get("size"));
            else entry.add("size", null);
            if (t.has("hash")) entry.add("hash", t.get("hash"));
            typesMap.add(str(t, "type"), entry);
        }
        String interval = song.intervalText();
        info.addProperty("id", song.source + "_" + song.songmid);
        info.addProperty("name", nullToEmpty(song.name));
        info.addProperty("singer", nullToEmpty(song.singer));
        info.addProperty("albumName", nullToEmpty(song.albumName));
        info.addProperty("albumId", nullToEmpty(song.albumId));
        info.addProperty("source", nullToEmpty(song.source));
        info.addProperty("songmid", nullToEmpty(song.songmid));
        info.addProperty("hash", nullToEmpty(song.hash));
        if (interval == null || interval.isEmpty()) info.add("interval", null);
        else info.addProperty("interval", interval);
        if (img == null) info.add("img", null);
        else info.addProperty("img", img);
        info.add("types", types);
        info.add("_types", typesMap);
        if (img == null) info.add("picUrl", null);
        else info.addProperty("picUrl", img);
        info.addProperty("songId", nullToEmpty(song.songmid));

        JsonObject meta = new JsonObject();
        meta.addProperty("songId", nullToEmpty(song.songmid));
        meta.addProperty("albumName", nullToEmpty(song.albumName));
        meta.addProperty("albumId", nullToEmpty(song.albumId));
        if (img == null) meta.add("picUrl", null);
        else meta.addProperty("picUrl", img);
        meta.add("qualitys", types.deepCopy());
        meta.add("_qualitys", typesMap.deepCopy());
        meta.addProperty("hash", nullToEmpty(song.hash));
        meta.addProperty("strMediaMid", nullToEmpty(song.songmid));
        meta.addProperty("copyrightId", nullToEmpty(song.songmid));
        info.add("meta", meta);
        return info;
    }

    private static String nullToEmpty(String s) {
        return s == null ? "" : s;
    }

    private static String readStringField(Object target, String field) {
        try {
            Field f = target.getClass().getField(field);
            Object value = f.get(target);
            return value == null ? null : String.valueOf(value);
        } catch (Exception e) {
            return null;
        }
    }

    /** types 兼容：List<String> / String[] / List<带 type,size,hash 字段或 getter 的对象> / JsonArray。 */
    private static JsonArray readTypes(LxSong song) {
        JsonArray result = new JsonArray();
        Object raw;
        try {
            raw = song.getClass().getField("types").get(song);
        } catch (Exception e) {
            return result;
        }
        if (raw == null) return result;
        if (raw instanceof JsonArray) return ((JsonArray) raw).deepCopy();
        List<Object> items = new ArrayList<>();
        if (raw instanceof Collection) items.addAll((Collection<?>) raw);
        else if (raw.getClass().isArray()) {
            for (int i = 0; i < Array.getLength(raw); i++) items.add(Array.get(raw, i));
        } else if (raw instanceof String && !((String) raw).isEmpty()) {
            // LxApi 约定 types 为斜杠分隔（"128k/320k/flac/flac24bit"），
            // 同时兼容逗号/竖线/空白分隔的旧数据
            for (String part : ((String) raw).split("[/,|\\s]+")) {
                String type = part.trim();
                if (!type.isEmpty()) items.add(type);
            }
        }
        for (Object item : items) {
            if (item == null) continue;
            JsonObject t = new JsonObject();
            if (item instanceof String) {
                t.addProperty("type", (String) item);
                t.add("size", null);
            } else if (item instanceof JsonObject) {
                t = ((JsonObject) item).deepCopy();
                if (!t.has("size")) t.add("size", null);
            } else {
                String type = readStringField(item, "type");
                if (type == null || type.isEmpty()) continue;
                t.addProperty("type", type);
                String size = readStringField(item, "size");
                if (size == null) t.add("size", null);
                else t.addProperty("size", size);
                String hash = readStringField(item, "hash");
                if (hash != null && !hash.isEmpty()) t.addProperty("hash", hash);
            }
            if (!str(t, "type").isEmpty()) result.add(t);
        }
        return result;
    }

    /**
     * 把酷狗各音质 hash（LxSong.hashes）填进 types[] 各音质的 hash，
     * buildMusicInfo 随后据此生成 _types[type].hash 与 meta.qualitys/_qualitys，
     * 脚本按音质取 hash（官方 kg 取链必需）时才拿得到对应音质的文件 hash。
     * 已有 hash 的条目不覆盖；128k 缺失时用 song.hash（即 128k 的 hash）补；
     * types 里没有、但 hashes 里有的音质补一条 {type,size:null,hash}，
     * 避免 types 为空时脚本完全拿不到音质/hash 信息。
     * 注意不能用 song.hashFor(quality)：它无记录时回退 128k hash，
     * 会把 128k 的 hash 错填到 flac 等音质上。
     */
    private static void fillTypeHashes(LxSong song, JsonArray types) {
        if (song == null || types == null) return;
        Map<String, String> hashes = song.hashes;
        java.util.Set<String> present = new java.util.HashSet<>();
        for (JsonElement el : types) {
            if (!el.isJsonObject()) continue;
            JsonObject t = el.getAsJsonObject();
            String type = str(t, "type");
            if (type.isEmpty()) continue;
            present.add(type);
            if (!str(t, "hash").isEmpty()) continue;
            String hash = hashes == null ? null : hashes.get(type);
            if ((hash == null || hash.isEmpty()) && "128k".equals(type)) hash = song.hash;
            if (hash != null && !hash.isEmpty()) t.addProperty("hash", hash);
        }
        if (hashes != null) {
            for (Map.Entry<String, String> entry : hashes.entrySet()) {
                String type = entry.getKey();
                String hash = entry.getValue();
                if (type == null || type.isEmpty() || present.contains(type)) continue;
                if (hash == null || hash.isEmpty()) continue;
                JsonObject t = new JsonObject();
                t.addProperty("type", type);
                t.add("size", null);
                t.addProperty("hash", hash);
                types.add(t);
                present.add(type);
            }
        }
    }

    /** 脚本头部注释元信息（@name/@description/@version/@author/@homepage），照官方 parseScriptInfo。 */
    private static String scriptMeta(String script, String key) {
        Matcher m = Pattern.compile("@\\s*" + key + "\\s+(.+)", Pattern.CASE_INSENSITIVE).matcher(script);
        if (!m.find()) return "";
        String value = m.group(1).trim();
        if (value.endsWith("*/")) value = value.substring(0, value.length() - 2).trim();
        return value;
    }

    // ---------- 单脚本会话 ----------

    private class Session {
        final String name;
        final String script;
        final int scriptHash;
        final String key = UUID.randomUUID().toString();
        final ExecutorService jsThread;
        final CountDownLatch initLatch = new CountDownLatch(1);
        /** requestKey -> 等待中的宿主请求（musicUrl/lyric/pic）。 */
        final Map<String, Pending> pending = new ConcurrentHashMap<>();
        /** requestKey -> 脚本发起的 HTTP 请求（lx.request），供 cancelRequest 取消。 */
        final Map<String, Call> httpCalls = new ConcurrentHashMap<>();

        volatile QuickJSContext ctx;
        volatile boolean destroyed;
        volatile boolean loadStarted;
        volatile String initError;
        /** inited 声明的 sources：{kw:{actions:[...],qualitys:[...]}}，未 init 时为 null。 */
        volatile JsonObject declaredSources;

        Session(String name, String script) {
            this.name = name;
            this.script = script;
            this.scriptHash = script.hashCode();
            this.jsThread = Executors.newSingleThreadExecutor(r -> daemon(r, "lx-js-" + name));
        }

        /** 首次调用时在 JS 线程建上下文、注入原生函数、跑 preload + lx_setup + 用户脚本，并等 inited。
         *  脚本可能异步初始化（先 lx.request 拉配置再 send('inited')），故等的是 init 事件本身，
         *  不是 evaluate 返回；超时后记失败快速返回，但迟到的 inited 仍可让后续请求恢复可用。 */
        void ensureInit() throws Exception {
            if (declaredSources != null) return;
            if (!loadStarted) {
                loadStarted = true;
                jsThread.execute(this::load);
            }
            if (!initLatch.await(INIT_TIMEOUT_MS, TimeUnit.MILLISECONDS)) {
                if (initError == null) initError = "脚本初始化超时（未调用 lx.send('inited')）";
                initLatch.countDown();
            }
            if (declaredSources == null) {
                throw new Exception(initError == null ? "脚本初始化失败" : initError);
            }
        }

        private void load() {
            try {
                ensureNativeLoaded();
                ctx = QuickJSContext.create();
                ctx.setConsole(new QuickJSContext.Console() {
                    @Override public void log(String info) { Log.d(TAG, "[" + name + "] " + info); }
                    @Override public void info(String info) { Log.i(TAG, "[" + name + "] " + info); }
                    @Override public void warn(String info) { Log.w(TAG, "[" + name + "] " + info); }
                    @Override public void error(String info) { Log.e(TAG, "[" + name + "] " + info); }
                });
                injectNativeFunctions();
                String preload = preloadScript();
                if (preload.isEmpty()) throw new Exception("preload 脚本缺失（assets/lx/user-api-preload.js）");
                ctx.evaluate(preload);
                JSFunction setup = ctx.getGlobalObject().getJSFunction("lx_setup");
                if (setup == null) throw new Exception("preload 未定义 lx_setup");
                try {
                    String metaName = scriptMeta(script, "name");
                    setup.call(key, name,
                            metaName.isEmpty() ? name : metaName,
                            scriptMeta(script, "description"),
                            scriptMeta(script, "version"),
                            scriptMeta(script, "author"),
                            scriptMeta(script, "homepage"),
                            script);
                } finally {
                    setup.release();
                }
                ctx.evaluate(script);
            } catch (Throwable e) {
                // 官方语义：脚本已 inited 后再抛错仍可用；未 inited 才算初始化失败。
                if (declaredSources == null) {
                    initError = messageOf(e);
                    Log.w(TAG, "load script " + name + " failed: " + initError);
                    try {
                        callJs("__run_error__", null);
                    } catch (Throwable ignored) {
                    }
                    initLatch.countDown();
                }
            }
            // evaluate 正常返回但脚本尚未 inited（异步初始化）时不在此放行，
            // 由 onNativeCall('init') 放行，ensureInit 超时兜底。
        }

        boolean supports(String source, String action) {
            JsonObject sources = declaredSources;
            if (sources == null || source == null || !sources.has(source)) return false;
            JsonElement el = sources.get(source);
            if (!el.isJsonObject()) return false;
            JsonObject declared = el.getAsJsonObject();
            if (!declared.has("actions") || !declared.get("actions").isJsonArray()) return false;
            for (JsonElement a : declared.getAsJsonArray("actions")) {
                if (action.equals(a.getAsString())) return true;
            }
            return false;
        }

        /** 请求音质不在脚本声明内时降到不高于请求值的最高声明音质；全高于请求值则取最低声明值。 */
        private String pickQuality(String source, String quality) {
            if (quality == null) return null;
            JsonObject sources = declaredSources;
            if (sources == null || !sources.has(source) || !sources.get(source).isJsonObject()) return quality;
            JsonObject declared = sources.getAsJsonObject(source);
            if (!declared.has("qualitys") || !declared.get("qualitys").isJsonArray()) return quality;
            List<String> qualitys = new ArrayList<>();
            for (JsonElement q : declared.getAsJsonArray("qualitys")) qualitys.add(q.getAsString());
            if (qualitys.isEmpty() || qualitys.contains(quality)) return quality;
            int want = indexOfQuality(quality);
            String best = null;
            for (String q : qualitys) {
                int idx = indexOfQuality(q);
                if (idx >= 0 && idx <= want && (best == null || idx > indexOfQuality(best))) best = q;
            }
            if (best != null) return best;
            for (String q : QUALITY_ORDER) if (qualitys.contains(q)) return q;
            return quality;
        }

        private int indexOfQuality(String quality) {
            for (int i = 0; i < QUALITY_ORDER.length; i++) if (QUALITY_ORDER[i].equals(quality)) return i;
            return -1;
        }

        /**
         * 派发一次 request 并等 response，20s 超时抛错（调用方转下一个脚本）。
         * 在引擎 worker 线程调用；派发动作投递到 JS 线程执行。
         */
        String request(LxSong song, String action, String quality) throws Exception {
            String requestKey = "request__" + UUID.randomUUID();
            Pending wait = new Pending();
            pending.put(requestKey, wait);
            JsonObject info = new JsonObject();
            if ("musicUrl".equals(action)) info.addProperty("type", pickQuality(song.source, quality));
            info.add("musicInfo", buildMusicInfo(song));
            JsonObject data = new JsonObject();
            data.addProperty("source", song.source);
            data.addProperty("action", action);
            data.add("info", info);
            JsonObject payload = new JsonObject();
            payload.addProperty("requestKey", requestKey);
            payload.add("data", data);
            jsThread.execute(() -> {
                try {
                    callJs("request", payload.toString());
                } catch (Throwable e) {
                    Pending p = pending.remove(requestKey);
                    if (p != null) p.fail(messageOf(e));
                }
            });
            try {
                if (!wait.latch.await(REQUEST_TIMEOUT_MS, TimeUnit.MILLISECONDS)) {
                    throw new Exception("请求超时（20s）");
                }
            } finally {
                pending.remove(requestKey);
            }
            if (wait.error != null) throw new Exception(wait.error);
            return wait.result;
        }

        /** __lx_native__(key, action, dataJson)；只能在 JS 线程调用。dataJson 为 null 时只传两参。 */
        private void callJs(String action, String dataJson) {
            QuickJSContext current = ctx;
            if (current == null || destroyed) return;
            JSFunction fn = current.getGlobalObject().getJSFunction("__lx_native__");
            if (fn == null) return;
            try {
                if (dataJson == null) fn.call(key, action);
                else fn.call(key, action, dataJson);
            } finally {
                fn.release();
            }
        }

        private void postToJs(String action, String dataJson) {
            if (destroyed) return;
            try {
                jsThread.execute(() -> {
                    try {
                        callJs(action, dataJson);
                    } catch (Throwable e) {
                        Log.w(TAG, "[" + name + "] callJs " + action + " failed: " + messageOf(e));
                    }
                });
            } catch (Exception ignored) {
                // 线程已关（destroy 后迟到的 HTTP 响应等），直接丢弃。
            }
        }

        void destroy() {
            destroyed = true;
            for (Call call : httpCalls.values()) call.cancel();
            httpCalls.clear();
            for (Pending p : pending.values()) p.fail("脚本已卸载");
            pending.clear();
            try {
                // 上下文只能在 JS 线程销毁，绝不能在调用线程 destroy（跨线程 use-after-free）。
                jsThread.execute(() -> {
                    if (ctx != null) {
                        try {
                            ctx.destroy();
                        } catch (Throwable ignored) {
                        }
                        ctx = null;
                    }
                });
            } catch (Exception ignored) {
            }
            jsThread.shutdown();
        }

        // ----- 原生函数注入（在 JS 线程、evaluate(preload) 之前） -----

        private void injectNativeFunctions() {
            // 脚本 -> 宿主的统一通道：__lx_native_call__(key, action, dataJson)
            ctx.getGlobalObject().setProperty("__lx_native_call__", args -> {
                if (args != null && args.length >= 3 && key.equals(String.valueOf(args[0]))) {
                    onNativeCall(String.valueOf(args[1]), String.valueOf(args[2]));
                }
                return null;
            });
            ctx.getGlobalObject().setProperty("__lx_native_call__set_timeout", args -> {
                // (id, timeoutMs)：到期回 __lx_native__(key,'__set_timeout__', id)
                if (args != null && args.length >= 2 && args[0] instanceof Number && args[1] instanceof Number) {
                    long id = ((Number) args[0]).longValue();
                    long delay = Math.max(0, ((Number) args[1]).longValue());
                    scheduler.schedule(() -> postToJs("__set_timeout__", String.valueOf(id)),
                            delay, TimeUnit.MILLISECONDS);
                }
                return null;
            });
            ctx.getGlobalObject().setProperty("__lx_native_call__utils_str2b64", args -> {
                try {
                    return new String(Base64.encode(argString(args, 0).getBytes(StandardCharsets.UTF_8),
                            Base64.NO_WRAP), StandardCharsets.UTF_8);
                } catch (Exception e) {
                    Log.e(TAG, "utils_str2b64 error: " + e.getMessage());
                    return "";
                }
            });
            ctx.getGlobalObject().setProperty("__lx_native_call__utils_b642buf", args -> {
                try {
                    // 官方返回有符号字节的 JSON 数组字符串，preload 里 JSON.parse 后转 Uint8Array。
                    byte[] bytes = Base64.decode(argString(args, 0).getBytes(StandardCharsets.UTF_8), Base64.NO_WRAP);
                    StringBuilder sb = new StringBuilder("[");
                    for (int i = 0; i < bytes.length; i++) {
                        sb.append((int) bytes[i]);
                        if (i < bytes.length - 1) sb.append(',');
                    }
                    return sb.append(']').toString();
                } catch (Exception e) {
                    Log.e(TAG, "utils_b642buf error: " + e.getMessage());
                    return "";
                }
            });
            ctx.getGlobalObject().setProperty("__lx_native_call__utils_str2md5", args -> {
                try {
                    // preload 传 encodeURIComponent(str)，这里先 URLDecoder 还原再 MD5（照官方，含其 '+' 语义）。
                    String str = URLDecoder.decode(argString(args, 0), "UTF-8");
                    MessageDigest md = MessageDigest.getInstance("MD5");
                    byte[] digest = md.digest(str.getBytes(StandardCharsets.UTF_8));
                    StringBuilder sb = new StringBuilder();
                    for (byte b : digest) sb.append(String.format("%02x", b));
                    return sb.toString();
                } catch (Exception e) {
                    Log.e(TAG, "utils_str2md5 error: " + e.getMessage());
                    return "";
                }
            });
            ctx.getGlobalObject().setProperty("__lx_native_call__utils_aes_encrypt", args -> {
                try {
                    return aesEncrypt(argString(args, 0), argString(args, 1), argString(args, 2), argString(args, 3));
                } catch (Exception e) {
                    Log.e(TAG, "utils_aes_encrypt error: " + e.getMessage());
                    return "";
                }
            });
            ctx.getGlobalObject().setProperty("__lx_native_call__utils_rsa_encrypt", args -> {
                try {
                    return rsaEncrypt(argString(args, 0), argString(args, 1), argString(args, 2));
                } catch (Exception e) {
                    Log.e(TAG, "utils_rsa_encrypt error: " + e.getMessage());
                    return "";
                }
            });
        }

        private String argString(Object[] args, int index) {
            if (args == null || index >= args.length || args[index] == null) return "";
            return String.valueOf(args[index]);
        }

        // ----- 脚本 -> 宿主事件（在 JS 线程被同步调用，只做分发、不阻塞） -----

        private void onNativeCall(String action, String dataJson) {
            try {
                switch (action) {
                    case "init": {
                        JsonObject data = JsonParser.parseString(dataJson).getAsJsonObject();
                        boolean status = data.has("status") && data.get("status").getAsBoolean();
                        if (status && data.has("info") && data.get("info").isJsonObject()
                                && data.getAsJsonObject("info").has("sources")) {
                            declaredSources = data.getAsJsonObject("info").getAsJsonObject("sources");
                        } else {
                            initError = str(data, "errorMessage");
                            if (initError.isEmpty()) initError = "脚本初始化失败";
                        }
                        initLatch.countDown();
                        break;
                    }
                    case "response": {
                        // 脚本对宿主 request 的回复
                        JsonObject data = JsonParser.parseString(dataJson).getAsJsonObject();
                        Pending wait = pending.remove(str(data, "requestKey"));
                        if (wait == null) break; // 已超时被放弃的迟到回复
                        boolean status = data.has("status") && data.get("status").getAsBoolean();
                        if (!status) {
                            String error = str(data, "errorMessage");
                            wait.fail(error.isEmpty() ? "脚本请求失败" : error);
                            break;
                        }
                        JsonObject result = data.has("result") && data.get("result").isJsonObject()
                                ? data.getAsJsonObject("result") : new JsonObject();
                        String resultAction = str(result, "action");
                        JsonElement resultData = result.has("data") ? result.get("data") : null;
                        if ("musicUrl".equals(resultAction)) {
                            wait.succeed(resultData != null && resultData.isJsonObject()
                                    ? str(resultData.getAsJsonObject(), "url") : "");
                        } else if ("lyric".equals(resultAction)) {
                            wait.succeed(resultData != null && resultData.isJsonObject()
                                    ? str(resultData.getAsJsonObject(), "lyric") : "");
                        } else { // pic：data 即 URL 字符串
                            wait.succeed(resultData != null && resultData.isJsonPrimitive()
                                    ? resultData.getAsString() : "");
                        }
                        break;
                    }
                    case "request": {
                        // 脚本 lx.request：OkHttp 代发
                        JsonObject data = JsonParser.parseString(dataJson).getAsJsonObject();
                        doHttpRequest(str(data, "requestKey"), str(data, "url"),
                                data.has("options") && data.get("options").isJsonObject()
                                        ? data.getAsJsonObject("options") : new JsonObject());
                        break;
                    }
                    case "cancelRequest": {
                        // data 是 JSON 字符串（requestKey 本身）
                        String requestKey = JsonParser.parseString(dataJson).getAsString();
                        Call call = httpCalls.remove(requestKey);
                        if (call != null) call.cancel();
                        break;
                    }
                    default:
                        Log.w(TAG, "[" + name + "] unknown native action: " + action);
                }
            } catch (Exception e) {
                Log.w(TAG, "[" + name + "] onNativeCall " + action + " failed: " + messageOf(e));
            }
        }

        // ----- lx.request 的 HTTP 代发（语义照官方 request.js） -----

        private void doHttpRequest(String requestKey, String url, JsonObject options) {
            Request request;
            try {
                request = buildHttpRequest(url, options);
            } catch (Exception e) {
                respondHttp(requestKey, messageOf(e), null);
                return;
            }
            long timeoutMs = HTTP_DEFAULT_TIMEOUT_MS;
            if (options.has("timeout") && options.get("timeout").isJsonPrimitive()) {
                timeoutMs = Math.max(1, options.get("timeout").getAsLong());
            }
            boolean binary = options.has("binary") && options.get("binary").isJsonPrimitive()
                    && options.get("binary").getAsBoolean();
            OkHttpClient client = http.newBuilder()
                    .callTimeout(timeoutMs, TimeUnit.MILLISECONDS)
                    .build();
            Call call = client.newCall(request);
            httpCalls.put(requestKey, call);
            call.enqueue(new okhttp3.Callback() {
                @Override
                public void onFailure(Call call, java.io.IOException e) {
                    httpCalls.remove(requestKey);
                    respondHttp(requestKey, messageOf(e), null);
                }

                @Override
                public void onResponse(Call call, Response response) {
                    httpCalls.remove(requestKey);
                    try (Response resp = response) {
                        JsonObject result = new JsonObject();
                        result.addProperty("statusCode", resp.code());
                        result.addProperty("statusMessage", resp.message());
                        JsonObject headers = new JsonObject();
                        Headers respHeaders = resp.headers();
                        for (int i = 0; i < respHeaders.size(); i++) {
                            // 官方 fetch headers.map 为小写键；同名多值后者覆盖（与官方一致）。
                            headers.addProperty(respHeaders.name(i).toLowerCase(), respHeaders.value(i));
                        }
                        result.add("headers", headers);
                        result.addProperty("url", resp.request().url().toString());
                        result.addProperty("ok", resp.isSuccessful());
                        ResponseBody body = resp.body();
                        if (binary) {
                            // 官方返回 Node Buffer，JSON 化为 {type:'Buffer',data:[无符号字节...]}，此处等价模拟。
                            byte[] bytes = body == null ? new byte[0] : body.bytes();
                            JsonArray data = new JsonArray();
                            for (byte b : bytes) data.add(b & 0xFF);
                            JsonObject buffer = new JsonObject();
                            buffer.addProperty("type", "Buffer");
                            buffer.add("data", data);
                            result.add("body", buffer);
                        } else {
                            String text = body == null ? "" : body.string();
                            try {
                                result.add("body", JsonParser.parseString(text));
                            } catch (Exception notJson) {
                                result.addProperty("body", text);
                            }
                        }
                        respondHttp(requestKey, null, result);
                    } catch (Exception e) {
                        respondHttp(requestKey, messageOf(e), null);
                    }
                }
            });
        }

        private void respondHttp(String requestKey, String error, JsonObject response) {
            JsonObject payload = new JsonObject();
            payload.addProperty("requestKey", requestKey);
            if (error == null) payload.add("error", null);
            else payload.addProperty("error", error);
            if (response == null) payload.add("response", null);
            else payload.add("response", response);
            postToJs("response", payload.toString());
        }

        private Request buildHttpRequest(String url, JsonObject options) {
            String method = str(options, "method");
            if (method.isEmpty()) method = "get";
            method = method.toUpperCase();

            JsonObject headers = options.has("headers") && options.get("headers").isJsonObject()
                    ? options.getAsJsonObject("headers") : new JsonObject();
            boolean hasContentType = false;
            boolean hasUserAgent = false;
            boolean hasAccept = false;
            for (Map.Entry<String, JsonElement> entry : headers.entrySet()) {
                String lower = entry.getKey().toLowerCase();
                if (lower.equals("content-type")) hasContentType = true;
                if (lower.equals("user-agent")) hasUserAgent = true;
                if (lower.equals("accept")) hasAccept = true;
            }

            RequestBody body = null;
            String contentType = hasContentType ? headerValue(headers, "Content-Type") : null;
            if (!"GET".equals(method) && !"HEAD".equals(method)) {
                if (options.has("form") && options.get("form").isJsonObject()) {
                    if (contentType == null) contentType = "application/x-www-form-urlencoded";
                    FormBody.Builder form = new FormBody.Builder();
                    for (Map.Entry<String, JsonElement> entry : options.getAsJsonObject("form").entrySet()) {
                        form.add(entry.getKey(), jsonValueToString(entry.getValue()));
                    }
                    body = form.build();
                } else if (options.has("formData") && options.get("formData").isJsonObject()) {
                    if (contentType == null) contentType = "multipart/form-data";
                    MultipartBody.Builder multipart = new MultipartBody.Builder()
                            .setType(MultipartBody.FORM);
                    for (Map.Entry<String, JsonElement> entry : options.getAsJsonObject("formData").entrySet()) {
                        multipart.addFormDataPart(entry.getKey(), jsonValueToString(entry.getValue()));
                    }
                    body = multipart.build();
                } else if (options.has("body") && !options.get("body").isJsonNull()) {
                    JsonElement rawBody = options.get("body");
                    if (contentType == null) contentType = "application/json";
                    String text = rawBody.isJsonPrimitive() && rawBody.getAsJsonPrimitive().isString()
                            ? rawBody.getAsString() : rawBody.toString();
                    body = RequestBody.create(text, MediaType.parse(contentType));
                } else if ("POST".equals(method) || "PUT".equals(method) || "PATCH".equals(method)) {
                    // OkHttp 要求这些方法必须有 body；官方 fetch 无 body 时发空。
                    if (contentType == null) contentType = "application/json";
                    body = RequestBody.create("", MediaType.parse(contentType));
                }
            }

            Request.Builder builder = new Request.Builder().url(url).method(method, body);
            // 官方默认头：UA Chrome 69 + Accept: application/json，脚本自带头优先。
            if (!hasUserAgent) {
                builder.header("User-Agent",
                        "Mozilla/5.0 (Windows NT 10.0; WOW64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/69.0.3497.100 Safari/537.36");
            }
            if (!hasAccept) builder.header("Accept", "application/json");
            for (Map.Entry<String, JsonElement> entry : headers.entrySet()) {
                // Content-Type 由 RequestBody 携带时不重复设置，避免与 multipart boundary 冲突。
                if (entry.getKey().equalsIgnoreCase("Content-Type") && body != null
                        && body.contentType() != null) continue;
                builder.header(entry.getKey(), jsonValueToString(entry.getValue()));
            }
            return builder.build();
        }

        private String headerValue(JsonObject headers, String name) {
            for (Map.Entry<String, JsonElement> entry : headers.entrySet()) {
                if (entry.getKey().equalsIgnoreCase(name)) return jsonValueToString(entry.getValue());
            }
            return null;
        }

        private String jsonValueToString(JsonElement el) {
            if (el == null || el.isJsonNull()) return "";
            return el.isJsonPrimitive() ? el.getAsString() : el.toString();
        }
    }

    private static class Pending {
        final CountDownLatch latch = new CountDownLatch(1);
        volatile String result;
        volatile String error;

        void succeed(String value) {
            result = value;
            latch.countDown();
        }

        void fail(String message) {
            error = message;
            latch.countDown();
        }
    }

    // ---------- crypto（照官方 crypto/AES.java、crypto/RSA.java 翻译） ----------

    /** data/key/iv 均为 base64；iv 为空走 ECB 分支。mode 由 preload 给：
     *  'AES/CBC/PKCS7Padding' 或 'AES'（ECB）。返回 base64，失败返回 ""。 */
    private static String aesEncrypt(String data, String key, String iv, String mode) {
        try {
            byte[] dataBytes = Base64.decode(data, Base64.DEFAULT);
            byte[] keyBytes = Base64.decode(key, Base64.DEFAULT);
            Cipher cipher = Cipher.getInstance(mode);
            SecretKeySpec secretKeySpec = new SecretKeySpec(keyBytes, "AES");
            if (iv == null || iv.isEmpty()) {
                cipher.init(Cipher.ENCRYPT_MODE, secretKeySpec);
            } else {
                byte[] ivBytes = Base64.decode(iv, Base64.DEFAULT);
                byte[] finalIvs = new byte[16];
                System.arraycopy(ivBytes, 0, finalIvs, 0, Math.min(ivBytes.length, 16));
                cipher.init(Cipher.ENCRYPT_MODE, secretKeySpec, new IvParameterSpec(finalIvs));
            }
            return new String(Base64.encode(cipher.doFinal(dataBytes), Base64.NO_WRAP), StandardCharsets.UTF_8);
        } catch (Exception e) {
            Log.e(TAG, "aesEncrypt error: " + e.getMessage());
            return "";
        }
    }

    /** data 为 base64 明文，publicKey 为去掉 PEM 头尾的 base64 公钥，padding 由 preload 给
     *  （'RSA/ECB/NoPadding'）。返回 base64，失败返回 ""。 */
    private static String rsaEncrypt(String data, String publicKey, String padding) {
        try {
            KeyFactory keyFac = KeyFactory.getInstance("RSA");
            KeySpec keySpec = new X509EncodedKeySpec(
                    Base64.decode(publicKey.trim().getBytes(StandardCharsets.UTF_8), Base64.DEFAULT));
            Key key = keyFac.generatePublic(keySpec);
            Cipher cipher = Cipher.getInstance(padding);
            cipher.init(Cipher.ENCRYPT_MODE, key);
            byte[] encrypted = cipher.doFinal(Base64.decode(data, Base64.DEFAULT));
            return new String(Base64.encode(encrypted, Base64.NO_WRAP), StandardCharsets.UTF_8);
        } catch (Exception e) {
            Log.e(TAG, "rsaEncrypt error: " + e.getMessage());
            return "";
        }
    }
}
