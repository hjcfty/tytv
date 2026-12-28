package com.cfty.tv.app;

import android.app.Activity;
import android.app.AlertDialog;
import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.database.Cursor;
import android.graphics.Canvas;
import android.graphics.Outline;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.Typeface;
import android.graphics.drawable.ColorDrawable;
import android.graphics.drawable.GradientDrawable;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.provider.DocumentsContract;
import android.provider.OpenableColumns;
import android.text.Editable;
import android.text.TextUtils;
import android.text.TextWatcher;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.View;
import android.view.ViewGroup;
import android.view.ViewOutlineProvider;
import android.view.Window;
import android.os.Handler;
import android.os.Looper;
import android.widget.BaseAdapter;
import android.widget.Button;
import android.widget.CheckBox;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.HorizontalScrollView;
import android.widget.LinearLayout;
import android.widget.ListView;
import android.widget.ProgressBar;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import com.fongmi.android.tv.api.config.VodConfig;
import com.fongmi.android.tv.bean.Config;
import com.fongmi.android.tv.bean.Site;
import com.fongmi.android.tv.impl.Callback;
import com.fongmi.android.tv.server.Server;
import com.fongmi.android.tv.utils.UrlUtil;
import com.fongmi.android.tv.setting.CustomCspSetting;
import com.fongmi.android.tv.ui.activity.HomeActivity;
import com.github.catvod.utils.Path;
import com.cfty.tv.hiker.HkEngine;
import com.cfty.tv.hiker.HkLibraryStore;
import com.cfty.tv.hiker.HkRuleActivity;
import com.cfty.tv.hiker.HkRuleStore;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.FileInputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.lang.ref.WeakReference;
import java.net.HttpURLConnection;
import java.net.IDN;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.Random;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 天扬应用页：以后新功能都往这里加（有新功能再加顶部横向标签）。当前本地源导入（py/js/html 文件/目录/粘贴/网络/分享）。
 * 本地源独立存储在 TV/TyLocalPy/，不写 CustomCspSetting 站点注入、不与接口站源混排；
 * 点列表行直接构造 Site 设为当前站并回点播。旧版 ty_py_ 注入项首次进入自动迁移过来。
 */
public class TyAppActivity extends Activity {

    private static final int REQ_PICK_FILE = 4201;
    private static final int REQ_PICK_TREE = 4202;
    private static final int REQ_HK_FILE = 4203;
    private static final String OLD_PREFIX = "ty_py_";
    private static final String DIR = "TV/TyLocalPy";
    private static final int RED = 0xFFEC4141;
    // 天扬应用主题：红白（默认，网易云式白底白卡黑字+天扬红）/ 黑色（原深色）。
    // 首次进入（含老用户）默认红白，右上角月亮/太阳切换，选了记住不再强切。
    private boolean lightTheme = true;
    private int BG = 0xFFF7F7F9;
    private int CARD = 0xFFFFFFFF;
    private int DIALOG_BG = 0xFFFFFFFF;
    private int FG = 0xFF222222;
    private int FG2 = 0xFF666666;
    private int FG3 = 0xFF999999;
    private int CHIP_BG = 0xFFF0F0F2;
    private int INPUT_BG = 0xFFFFFFFF;
    private int STROKE = 0xFFE1E1E4;
    private int SELECT_BG = 0xFFFDECEC;

    private void loadTheme() {
        SharedPreferences prefs = getSharedPreferences("ty_app_theme", MODE_PRIVATE);
        lightTheme = prefs.getBoolean("light", true);
        applyPalette();
    }

    private void applyPalette() {
        if (lightTheme) {
            BG = 0xFFF7F7F9; CARD = 0xFFFFFFFF; DIALOG_BG = 0xFFFFFFFF;
            FG = 0xFF222222; FG2 = 0xFF666666; FG3 = 0xFF999999;
            CHIP_BG = 0xFFF0F0F2; INPUT_BG = 0xFFFFFFFF; STROKE = 0xFFE1E1E4;
            SELECT_BG = 0xFFFDECEC;
        } else {
            BG = 0xFF23232E; CARD = 0xFF33333F; DIALOG_BG = 0xFF2E2E3A;
            FG = Color.WHITE; FG2 = 0xFFBBBBBB; FG3 = 0xFF999999;
            CHIP_BG = 0xFF33333F; INPUT_BG = 0xFF23232E; STROKE = 0xFF55556A;
            SELECT_BG = 0xFF4A2E35;
        }
    }

    private void toggleTheme() {
        lightTheme = !lightTheme;
        getSharedPreferences("ty_app_theme", MODE_PRIVATE).edit().putBoolean("light", lightTheme).apply();
        applyPalette();
        String query = searchInput == null ? "" : searchInput.getText().toString();
        applyBarColors();
        buildUi();
        if (searchInput != null && !query.isEmpty()) {
            searchInput.setText(query);
            searchInput.setSelection(query.length());
        }
        refreshList();
        renderDownloadBar();
        renderHikerList();
    }

    /** 右上角主题切换钮：红白时显月亮（点切黑色），黑色时显太阳（点切红白）。 */
    private View themeToggleButton() {
        View v = new View(this) {
            @Override protected void onDraw(Canvas canvas) {
                super.onDraw(canvas);
                Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
                float cx = getWidth() / 2f, cy = getHeight() / 2f;
                paint.setColor(CHIP_BG);
                canvas.drawCircle(cx, cy, Math.max(0, Math.min(cx, cy) - dp(1)), paint);
                if (lightTheme) {
                    // 月亮
                    paint.setColor(0xFF5A648C);
                    canvas.drawCircle(cx, cy, dp(10), paint);
                    paint.setColor(CHIP_BG);
                    canvas.drawCircle(cx + dp(5), cy - dp(4), dp(8), paint);
                } else {
                    // 太阳
                    paint.setColor(0xFFFFC83C);
                    paint.setStrokeWidth(dp(2));
                    for (int i = 0; i < 8; i++) {
                        double a = Math.PI / 4 * i;
                        canvas.drawLine(cx + (float) Math.cos(a) * dp(11), cy + (float) Math.sin(a) * dp(11),
                                cx + (float) Math.cos(a) * dp(15), cy + (float) Math.sin(a) * dp(15), paint);
                    }
                    paint.setStyle(Paint.Style.FILL);
                    canvas.drawCircle(cx, cy, dp(8), paint);
                }
            }
        };
        v.setElevation(0);
        v.setOnClickListener(x -> toggleTheme());
        return v;
    }

    private static final int MAX_TREE_FILES = 2000;
    private static final int MAX_TREE_DEPTH = 8;
    /** registry.json 读写/迁移/导入/删除串行化，避免并发写坏清单。 */
    private static final Object LOCK = new Object();

    private LinearLayout listBox;
    private TextView countText;
    private LinearLayout downloadBar;
    private TextView downloadText;
    private TextView downloadActionBtn;
    private TextView downloadSecondBtn;
    private ProgressBar downloadProgress;
    /** 单线程下载状态（静态，退出页面/主题切换/重进后当前页面接管进度，不绑旧 Activity）。 */
    private static final AtomicBoolean downloadRunning = new AtomicBoolean(false);
    private static final AtomicBoolean downloadCancel = new AtomicBoolean(false);
    private static volatile String downloadStatus = "";
    private static volatile int downloadDone;
    private static volatile int downloadTotal;
    /** 当前活着的应用页（弱引用）：下载/刷新进度与完成提示只发给它。 */
    private static volatile WeakReference<TyAppActivity> activeRef;
    private static volatile Context appContext;
    /** 下载完成时页面不存在：完成提示先存着，下次进应用页再弹。 */
    private static volatile String pendingDownloadMsg;
    private static volatile List<String> pendingDownloadFailed;
    /** 第七十三刀：当前导入令牌与弹窗单例，同一令牌只弹一个确认窗。 */
    private String activeTokenId;
    private String dialogTokenId;
    private AlertDialog importDialog;
    /** 单例提示：新提示替换旧提示，不排队叠加。 */
    private Toast currentToast;
    /** 第九十刀海阔：顶部标签状态（false 本地源 / true 海阔），主题重建时保留。 */
    private boolean hikerTab;
    private LinearLayout localPageBox;
    private LinearLayout hikerPageBox;
    private LinearLayout hikerListBox;
    private EditText hikerSearchInput;
    private TextView hikerCountText;
    private TextView localTabBtn;
    private TextView hikerTabBtn;

    private static TyAppActivity activeActivity() {
        WeakReference<TyAppActivity> ref = activeRef;
        TyAppActivity active = ref == null ? null : ref.get();
        return active == null || active.isDestroyed() || active.isFinishing() ? null : active;
    }

    private void registerActive() {
        activeRef = new WeakReference<>(this);
        appContext = getApplicationContext();
    }
    private EditText searchInput;
    private List<LocalItem> items = new ArrayList<>();
    private String filterType = "all";
    private LinearLayout filterRow;
    /** 筛选类型表（顺序即标签顺序）：以后加新源类型只往这里加一行 {type, 标签}，
        本地列表与勾选弹窗两处筛选行共用，版面自动适配不用再改。 */
    private static final String[][] FILTER_TYPES = {
            {"py", "py"}, {"js", "js"}, {"html", "html"}, {"caiji", "采集"}
    };
    /** 筛选标签等宽均分的上限：不超过这个数全露脸均分，超过自动横向滑动。 */
    private static final int FILTER_CHIP_EQUAL_MAX = 6;
    private boolean selectMode;
    private final Set<String> selected = new HashSet<>();
    private LinearLayout selectBar;
    private TextView selectCount;
    private ScrollView pageScroll;
    private LinearLayout fabBox;
    private final Handler fabHandler = new Handler(Looper.getMainLooper());
    private final Runnable hideFab = () -> { if (fabBox != null) fabBox.setVisibility(View.GONE); };

    public static void start(Context context) {
        context.startActivity(new Intent(context, TyAppActivity.class));
    }

    // ---------- 本地清单模型 ----------

    private static class LocalItem {
        String key;
        String name;
        String file;
        String type;
        /** 在线引用直链：非空时不下载存本地，api/homePage 直接写直链实时拉取。 */
        String url = "";
        /** 采集站（type=caiji）原配置 api/ext/playUrl，照作者 json 复制进清单。 */
        String api = "";
        String ext = "";
        String playUrl = "";
        /** 本地源文件内容哈希（防重判定），旧清单没有时首次查重复自动补算存回。 */
        String hash = "";
        /** jar 源（type=jar）：jar 地址;md5 快照、来源接口 json 地址、原站 key。
            纯手动刷新才回接口比对更新，点开直接用快照。 */
        String jar = "";
        String jsonUrl = "";
        String siteKey = "";
        /** 下载导入：文件/jar 已存本地，点开用本地份不现读；url/jar 仍记上游地址供对比更新。 */
        boolean downloaded;
        /** 下载版上游已变（刷新比对 md5/字段发现），列表标「有更新」，重新下载覆盖后清除。 */
        boolean hasUpdate;
        /** 下载版 jar 的本地文件名（localDir/jars/ 下，带 md5 版本后缀防类加载缓存旧版）。 */
        String jarFile = "";
        /** 抽源原站完整 JSON（原样保存，点开原样构造 Site）；旧清单没有时手动刷新补全。 */
        JSONObject siteConfig;
        /** 来源接口顶层环境（spider/headers/rules/doh/parses/ads 等），按命名空间作用域应用。 */
        JSONObject sourceEnv;
        /** 来源分组标识（入口地址哈希），隔离不同接口同 key 的缓存/历史/搜索。 */
        String sourceId = "";
        /** registry 原始对象：保存时以它为底合并，代码不认识的未知字段不丢。 */
        JSONObject raw;

        LocalItem(String key, String name, String file) {
            this(key, name, file, typeOfFile(file));
        }

        LocalItem(String key, String name, String file, String type) {
            this.key = key;
            this.name = name;
            this.file = file;
            this.type = isSupportedType(type) ? type : typeOfFile(file);
        }
    }

    private static class Pending {
        String name;
        String code;
        String source;
        String type;
        /** 在线引用直链，非空时 code 为空、不写源文件。 */
        String url;
        /** 文件/目录批量导入的来源 Uri：只攒名称/key/类型等小信息，源码不全堆内存，
            保存时逐个流式拷贝。非空时 code 为空。 */
        Uri uri;
        /** py 源没发现 class Spider（读文件头/流式扫描时判定）。 */
        boolean noSpider;
        /** json 抽源的原 key/ext/playUrl/api（采集站），导入时保留原 key（重名加后缀）。 */
        String key;
        String api;
        String ext;
        String playUrl;
        /** 网络批量下载导入的直链：勾选确认后才下载，没勾的不拉取。 */
        String downloadLink;
        /** 勾选清单里是否可选（本地 json 相对路径拼不出地址时不可选）。 */
        boolean selectable = true;
        String note;
        /** 防重指纹：h:+内容哈希 / u:+直链 / a:+采集 api，勾选清单生成前算好。 */
        String fingerprint;
        /** 与已有源重复（勾选清单标「已存在」默认不勾）。 */
        boolean exists;
        /** 单个导入选覆盖时要替换的已有源 key。 */
        String overwriteKey;
        /** jar 源：jar 地址;md5 快照、来源接口 json 地址、原站 key。 */
        String jar;
        String jsonUrl;
        String siteKey;
        /** 抽源原站完整 JSON 与来源顶层环境、来源分组，导入时一并存进 registry。 */
        JSONObject siteConfig;
        JSONObject sourceEnv;
        String sourceId;

        Pending(String name, String code, String source) {
            this(name, code, source, typeOfFile(source));
        }

        Pending(String name, String code, String source, String type) {
            this.name = name;
            this.code = code;
            this.source = source;
            this.type = isSupportedType(type) ? type : "py";
        }
    }

    private static boolean isSupportedType(String type) {
        return "py".equals(type) || "js".equals(type) || "html".equals(type) || "caiji".equals(type) || "jar".equals(type);
    }

    private static String typeOfFile(String file) {
        String n = file == null ? "" : file.toLowerCase(Locale.ROOT);
        if (n.endsWith(".js")) return "js";
        if (n.endsWith(".html") || n.endsWith(".htm")) return "html";
        return "py";
    }

    private static String extOfType(String type) {
        return "js".equals(type) ? ".js" : "html".equals(type) ? ".html" : ".py";
    }

    private static String typeLabel(String type) {
        return "js".equals(type) ? "JS" : "html".equals(type) ? "HTML" : "caiji".equals(type) ? "采集" : "jar".equals(type) ? "JAR" : "PY";
    }

    private static File localDir() {
        File dir = Path.root(DIR);
        if (!dir.exists()) dir.mkdirs();
        return dir;
    }

    private static File registryFile() {
        return new File(localDir(), "registry.json");
    }

    /** 清单损坏自动恢复后给 UI 的提示（读一次清一次）。 */
    private static String pendingRecoveryNote;

    private static File registryBackup(int index) {
        return new File(localDir(), "registry.json.bak" + index);
    }

    /** 解析清单文本，坏了抛异常（与空清单区分，空清单是合法的 []）。 */
    private static List<LocalItem> parseRegistry(String text) throws Exception {
        List<LocalItem> out = new ArrayList<>();
        JSONArray array = new JSONArray(text);
        for (int i = 0; i < array.length(); i++) {
            JSONObject obj = array.optJSONObject(i);
            if (obj == null) continue;
            String key = obj.optString("key");
            String name = obj.optString("name");
            String file = obj.optString("file");
            String url = obj.optString("url");
            String api = obj.optString("api");
            if (TextUtils.isEmpty(key) || (TextUtils.isEmpty(file) && TextUtils.isEmpty(url) && TextUtils.isEmpty(api))) continue;
            LocalItem item = new LocalItem(key, TextUtils.isEmpty(name) ? key : name, file, obj.optString("type"));
            item.url = url;
            item.api = api;
            item.ext = obj.optString("ext");
            item.playUrl = obj.optString("playUrl");
            item.hash = obj.optString("hash");
            item.jar = obj.optString("jar");
            item.jsonUrl = obj.optString("jsonUrl");
            item.siteKey = obj.optString("siteKey");
            item.downloaded = obj.optInt("downloaded") == 1;
            item.hasUpdate = obj.optInt("hasUpdate") == 1;
            item.jarFile = obj.optString("jarFile");
            item.siteConfig = obj.optJSONObject("siteConfig");
            item.sourceEnv = obj.optJSONObject("sourceEnv");
            item.sourceId = obj.optString("sourceId");
            try {
                item.raw = new JSONObject(obj.toString());
            } catch (Exception ignored) {
            }
            out.add(item);
        }
        return out;
    }

    private static List<LocalItem> loadLocal() {
        File file = registryFile();
        if (!file.isFile()) return new ArrayList<>();
        try {
            String text = Path.read(file);
            if (TextUtils.isEmpty(text)) throw new Exception("empty registry");
            return parseRegistry(text);
        } catch (Exception corrupt) {
            // 清单损坏：按 bak1→bak2→bak3 找最近能读的自动恢复，不用用户选文件。
            for (int i = 1; i <= 3; i++) {
                try {
                    File bak = registryBackup(i);
                    if (!bak.isFile()) continue;
                    String text = Path.read(bak);
                    if (TextUtils.isEmpty(text)) continue;
                    List<LocalItem> recovered = parseRegistry(text);
                    writeRegistryText(text);
                    pendingRecoveryNote = "源清单已损坏，已自动从备份恢复（" + recovered.size() + " 个源）";
                    return recovered;
                } catch (Exception ignored) {
                }
            }
            pendingRecoveryNote = "源清单已损坏且无可用备份，列表已清空";
            return new ArrayList<>();
        }
    }

    /** 原子写清单：先写临时文件再改名，写一半断电/被杀也不坏原清单。 */
    private static void writeRegistryText(String text) throws Exception {
        File target = registryFile();
        File tmp = new File(localDir(), "registry.json.tmp");
        Path.write(tmp, text.getBytes(StandardCharsets.UTF_8));
        if (!tmp.renameTo(target)) {
            Path.write(target, text.getBytes(StandardCharsets.UTF_8));
            tmp.delete();
        }
    }

    /** 每次改清单前轮换备份：当前→bak1、bak1→bak2、bak2→bak3，最老删掉，留最近三步。 */
    private static void rotateRegistryBackup() {
        try {
            File current = registryFile();
            if (!current.isFile() || current.length() == 0) return;
            // 当前清单本身已损坏时不轮换，免把好备份冲掉。
            parseRegistry(Path.read(current));
            registryBackup(3).delete();
            registryBackup(2).renameTo(registryBackup(3));
            registryBackup(1).renameTo(registryBackup(2));
            copyFile(current, registryBackup(1));
        } catch (Exception ignored) {
        }
    }

    private static void copyFile(File from, File to) throws Exception {
        try (InputStream in = new FileInputStream(from);
             OutputStream out = new FileOutputStream(to)) {
            byte[] buf = new byte[8192];
            int n;
            while ((n = in.read(buf)) > 0) out.write(buf, 0, n);
        }
    }

    private static void saveLocal(List<LocalItem> list) throws Exception {
        JSONArray array = new JSONArray();
        for (LocalItem item : list) array.put(itemToJson(item));
        rotateRegistryBackup();
        writeRegistryText(array.toString());
    }

    /**
     * LocalItem 转 registry 对象：以原始对象为底合并已知字段，
     * 手动加的未知字段、原站完整配置、来源环境在删除/导入/刷新重写时都不丢。
     */
    private static JSONObject itemToJson(LocalItem item) throws Exception {
        JSONObject obj = item.raw == null ? new JSONObject() : new JSONObject(item.raw.toString());
        obj.put("key", item.key);
        obj.put("name", item.name);
        obj.put("file", item.file);
        obj.put("type", item.type);
        putOrRemove(obj, "url", item.url);
        putOrRemove(obj, "api", item.api);
        putOrRemove(obj, "ext", item.ext);
        putOrRemove(obj, "playUrl", item.playUrl);
        putOrRemove(obj, "hash", item.hash);
        putOrRemove(obj, "jar", item.jar);
        putOrRemove(obj, "jsonUrl", item.jsonUrl);
        putOrRemove(obj, "siteKey", item.siteKey);
        putOrRemove(obj, "sourceId", item.sourceId);
        putOrRemove(obj, "jarFile", item.jarFile);
        if (item.siteConfig != null) obj.put("siteConfig", new JSONObject(item.siteConfig.toString()));
        else obj.remove("siteConfig");
        if (item.sourceEnv != null) obj.put("sourceEnv", new JSONObject(item.sourceEnv.toString()));
        else obj.remove("sourceEnv");
        if (item.downloaded) obj.put("downloaded", 1); else obj.remove("downloaded");
        if (item.hasUpdate) obj.put("hasUpdate", 1); else obj.remove("hasUpdate");
        return obj;
    }

    private static void putOrRemove(JSONObject obj, String key, String value) throws Exception {
        if (TextUtils.isEmpty(value)) obj.remove(key);
        else obj.put(key, value);
    }

    private static JSONObject copyJson(JSONObject obj) {
        if (obj == null) return null;
        try {
            return new JSONObject(obj.toString());
        } catch (Exception e) {
            return null;
        }
    }

    private static String sanitize(String name) {
        String s = name == null ? "" : name.trim().replaceAll("[^\\p{L}\\p{N}_\\-]", "_");
        s = s.replaceAll("^_+|_+$", "");
        return s.isEmpty() ? "source" : s;
    }

    /** 重名 key 自动加 _2/_3 后缀，绝不覆盖已有源。 */
    private static String uniqueKey(String base, Set<String> used) {
        String key = sanitize(base);
        if (!used.contains(key)) return key;
        for (int i = 2; ; i++) {
            String candidate = key + "_" + i;
            if (!used.contains(candidate)) return candidate;
        }
    }

    private static Set<String> usedKeys(List<LocalItem> list) {
        Set<String> used = new HashSet<>();
        for (LocalItem item : list) used.add(item.key);
        return used;
    }

    // ---------- 防重指纹 ----------

    private static String sha256(byte[] data) {
        try {
            byte[] digest = MessageDigest.getInstance("SHA-256").digest(data);
            StringBuilder sb = new StringBuilder();
            for (byte b : digest) sb.append(String.format(Locale.ROOT, "%02x", b));
            return sb.toString();
        } catch (Exception e) {
            return "";
        }
    }

    private static String hashFile(File file) {
        try (InputStream in = new FileInputStream(file)) {
            MessageDigest md = MessageDigest.getInstance("SHA-256");
            byte[] buf = new byte[8192];
            int n;
            while ((n = in.read(buf)) > 0) md.update(buf, 0, n);
            StringBuilder sb = new StringBuilder();
            for (byte b : md.digest()) sb.append(String.format(Locale.ROOT, "%02x", b));
            return sb.toString();
        } catch (Exception e) {
            return "";
        }
    }

    private String hashUri(Uri uri) {
        try (InputStream in = getContentResolver().openInputStream(uri)) {
            if (in == null) return "";
            MessageDigest md = MessageDigest.getInstance("SHA-256");
            byte[] buf = new byte[8192];
            int n;
            while ((n = in.read(buf)) > 0) md.update(buf, 0, n);
            StringBuilder sb = new StringBuilder();
            for (byte b : md.digest()) sb.append(String.format(Locale.ROOT, "%02x", b));
            return sb.toString();
        } catch (Exception e) {
            return "";
        }
    }

    /** 已有源指纹：采集按 api、在线引用按直链、本地文件按内容哈希（缺哈希现算）。 */
    private static String itemFingerprint(LocalItem item) {
        if (!TextUtils.isEmpty(item.siteKey) && (!TextUtils.isEmpty(item.jsonUrl) || !TextUtils.isEmpty(item.sourceId))) {
            String source = !TextUtils.isEmpty(item.jsonUrl) ? item.jsonUrl.trim() : item.sourceId.trim();
            return "s:" + source + "|" + item.siteKey.trim() + "|" + item.type;
        }
        if ("jar".equals(item.type)) return "j:" + item.jsonUrl.trim() + "|" + item.siteKey.trim() + "|" + item.api.trim();
        if ("caiji".equals(item.type) && !TextUtils.isEmpty(item.api)) return "a:" + item.api.trim();
        if (!TextUtils.isEmpty(item.url)) return "u:" + item.url.trim();
        if (!TextUtils.isEmpty(item.hash)) return "h:" + item.hash;
        File file = new File(new File(localDir(), item.key), item.file);
        if (file.isFile()) {
            String hash = hashFile(file);
            if (!hash.isEmpty()) {
                item.hash = hash;
                return "h:" + hash;
            }
        }
        return "";
    }

    /**
     * 已有源指纹集（key 为指纹、value 为源名）。旧清单本地源缺哈希时现算并补存回，
     * 之后防重/查重复不用再读几百个源文件。须在后台线程调用。
     */
    private Map<String, String> existingFingerprints() {
        Map<String, String> map = new LinkedHashMap<>();
        synchronized (LOCK) {
            List<LocalItem> local = loadLocal();
            boolean backfilled = false;
            for (LocalItem item : local) {
                boolean hadHash = !TextUtils.isEmpty(item.hash);
                String fp = itemFingerprint(item);
                if (!hadHash && !TextUtils.isEmpty(item.hash)) backfilled = true;
                if (!fp.isEmpty() && !map.containsKey(fp)) map.put(fp, item.name);
            }
            if (backfilled) {
                try {
                    saveLocal(local);
                } catch (Exception ignored) {
                }
            }
        }
        return map;
    }

    /**
     * 待导入源指纹：采集按 api、在线引用/网络下载按直链（下载前没内容可算哈希，
     * 先按直链防重）、文件/粘贴/分享按内容哈希，同内容不同 key/名称也判重复。
     * 改过一小部分代码的同源哈希不同，判不出，属已知局限。
     */
    private String pendingFingerprint(Pending pending) {
        if (!TextUtils.isEmpty(pending.fingerprint)) return pending.fingerprint;
        String fp = "";
        if (!TextUtils.isEmpty(pending.siteKey) && (!TextUtils.isEmpty(pending.jsonUrl) || !TextUtils.isEmpty(pending.sourceId))) fp = "s:" + (!TextUtils.isEmpty(pending.jsonUrl) ? pending.jsonUrl.trim() : pending.sourceId.trim()) + "|" + pending.siteKey.trim() + "|" + pending.type;
        else if ("jar".equals(pending.type)) fp = "j:" + (pending.jsonUrl == null ? "" : pending.jsonUrl.trim()) + "|" + (pending.siteKey == null ? "" : pending.siteKey.trim()) + "|" + (pending.api == null ? "" : pending.api.trim());
        else if ("caiji".equals(pending.type) && !TextUtils.isEmpty(pending.api)) fp = "a:" + pending.api.trim();
        else if (!TextUtils.isEmpty(pending.url)) fp = "u:" + pending.url.trim();
        else if (!TextUtils.isEmpty(pending.downloadLink)) fp = "u:" + pending.downloadLink.trim();
        else if (pending.uri != null) {
            String hash = hashUri(pending.uri);
            if (!hash.isEmpty()) fp = "h:" + hash;
        } else if (!TextUtils.isEmpty(pending.code)) {
            fp = "h:" + sha256(pending.code.getBytes(StandardCharsets.UTF_8));
        }
        pending.fingerprint = fp;
        return fp;
    }

    // ---------- 生命周期 ----------

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        registerActive();
        registerBackCallback();
        loadTheme();
        applyBarColors();
        buildUi();
        migrateOldInjected();
        handleIncoming(getIntent());
        // 未决令牌进程被杀后回来恢复同一弹窗；已决永不复活。
        if (activeTokenId == null) {
            TyImportTokenStore.Record pending = TyImportTokenStore.latestPending(this);
            if (pending != null) processToken(pending);
        }
    }

    @Override
    protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        setIntent(intent);
        handleIncoming(intent);
    }

    private void maybeShowRestoreHint() {
        SharedPreferences prefs = getSharedPreferences("ty_local", MODE_PRIVATE);
        if (prefs.getBoolean("restore_hint_shown", false)) return;
        prefs.edit().putBoolean("restore_hint_shown", true).apply();
        toast("源清单会自动备份，点「已导入源」旁倒三角或长按标题可恢复");
    }

    /** 恢复备份菜单：退回上一步 / 更早一份 / 说明。无单独备份按钮，备份全自动。 */
    private void showRestoreMenu() {
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        String[] labels = {"恢复备份（退回上一步）", "恢复到更早一份", "清单自动备份说明"};
        final AlertDialog[] holder = new AlertDialog[1];
        for (int i = 0; i < labels.length; i++) {
            int index = i;
            TextView row = text(labels[i], 16, FG, false);
            row.setPadding(dp(6), dp(14), dp(6), dp(14));
            row.setOnClickListener(v -> {
                if (holder[0] != null) holder[0].dismiss();
                if (index == 0) confirmRestoreBackup(1);
                else if (index == 1) showEarlierBackups();
                else showInfoDialog("清单自动备份说明",
                        "源清单 registry.json 每次改动（导入/删除/改名/刷新更新）都会自动备份，保留最近三份轮换（registry.json.bak1/bak2/bak3），不用手动备份。\n\n"
                                + "清单损坏时壳子自动从最近一份好备份恢复并提示。误导入/误删想退回，点「已导入源」旁倒三角或长按标题选恢复；恢复前当前清单也会先备份，退错了还能再退回来。\n\n"
                                + "壳子设置里的全量备份也包含本地源清单和源文件，换机迁移用那个。");
            });
            box.addView(row);
        }
        LinearLayout cancelRow = new LinearLayout(this);
        cancelRow.setOrientation(LinearLayout.HORIZONTAL);
        Button cancel = cancelButton(v -> {
            if (holder[0] != null) holder[0].dismiss();
        });
        cancelRow.addView(cancel, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(48)));
        holder[0] = showBox("恢复备份", box, cancelRow);
    }

    private void showEarlierBackups() {
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        final AlertDialog[] holder = new AlertDialog[1];
        boolean any = false;
        for (int i = 2; i <= 3; i++) {
            File bak = registryBackup(i);
            if (!bak.isFile()) continue;
            any = true;
            int index = i;
            String when = new java.text.SimpleDateFormat("MM-dd HH:mm", Locale.ROOT)
                    .format(new java.util.Date(bak.lastModified()));
            TextView row = text("备份 " + i + "（" + when + "）", 16, FG, false);
            row.setPadding(dp(6), dp(14), dp(6), dp(14));
            row.setOnClickListener(v -> {
                if (holder[0] != null) holder[0].dismiss();
                confirmRestoreBackup(index);
            });
            box.addView(row);
        }
        if (!any) {
            toast("还没有更早的备份");
            return;
        }
        LinearLayout cancelRow = new LinearLayout(this);
        cancelRow.setOrientation(LinearLayout.HORIZONTAL);
        Button cancel = cancelButton(v -> {
            if (holder[0] != null) holder[0].dismiss();
        });
        cancelRow.addView(cancel, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(48)));
        holder[0] = showBox("恢复到更早一份", box, cancelRow);
    }

    private void confirmRestoreBackup(int index) {
        File bak = registryBackup(index);
        if (!bak.isFile()) {
            toast("还没有备份，清单改动后会自动备份");
            return;
        }
        showRoundedDialog("恢复备份",
                text("把源清单退回到备份 " + index + "？当前清单会先自动备份，退错了还能恢复回来。源文件不动，只退清单。", 15, FG, false),
                "恢复", () -> {
                    new Thread(() -> {
                        String msg;
                        synchronized (LOCK) {
                            try {
                                List<LocalItem> recovered = parseRegistry(Path.read(bak));
                                saveLocal(recovered);
                                msg = "已恢复到备份 " + index + "（" + recovered.size() + " 个源）";
                            } catch (Exception e) {
                                msg = "恢复失败：" + e.getMessage();
                            }
                        }
                        String done = msg;
                        runOnUiThread(() -> {
                            toast(done);
                            refreshList();
                        });
                    }).start();
                    return true;
                });
    }

    @Override
    protected void onResume() {
        super.onResume();
        registerActive();
        refreshList();
        renderDownloadBar();
        showPendingDownloadMsg();
        maybeShowRestoreHint();
    }

    @Override
    protected void onDestroy() {
        WeakReference<TyAppActivity> ref = activeRef;
        if (ref != null && ref.get() == this) activeRef = null;
        super.onDestroy();
    }

    private void showPendingDownloadMsg() {
        String msg = pendingDownloadMsg;
        if (msg == null) return;
        pendingDownloadMsg = null;
        List<String> failed = pendingDownloadFailed;
        pendingDownloadFailed = null;
        toast(msg);
        if (failed != null && !failed.isEmpty()) {
            StringBuilder body = new StringBuilder(msg);
            body.append("\n\n失败的源：\n");
            for (String f : failed) body.append("· ").append(f).append("\n");
            showInfoDialog("下载导入结果", body.toString());
        }
    }

    /** 状态栏/导航栏与页面同色，图标明暗随主题：红白深色图标、黑色白图标。 */
    private void applyBarColors() {
        Window window = getWindow();
        window.setStatusBarColor(BG);
        window.setNavigationBarColor(BG);
        View decor = window.getDecorView();
        int flags = decor.getSystemUiVisibility();
        if (lightTheme) {
            flags |= View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR;
            flags |= View.SYSTEM_UI_FLAG_LIGHT_NAVIGATION_BAR;
        } else {
            flags &= ~View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR;
            flags &= ~View.SYSTEM_UI_FLAG_LIGHT_NAVIGATION_BAR;
        }
        decor.setSystemUiVisibility(flags);
    }

    // ---------- 旧版 ty_py_ 注入迁移 ----------

    private void migrateOldInjected() {
        new Thread(() -> {
            boolean removedAny = false;
            synchronized (LOCK) {
                try {
                    CustomCspSetting.Registry registry = CustomCspSetting.load();
                    List<CustomCspSetting.Item> all = new ArrayList<>(registry.getItems());
                    List<CustomCspSetting.Item> old = new ArrayList<>();
                    for (CustomCspSetting.Item item : all) {
                        if (item != null && item.getId() != null && item.getId().startsWith(OLD_PREFIX)) old.add(item);
                    }
                    if (old.isEmpty()) return;
                    List<LocalItem> local = loadLocal();
                    Set<String> used = usedKeys(local);
                    List<CustomCspSetting.Item> migrated = new ArrayList<>();
                    for (CustomCspSetting.Item item : old) {
                        try {
                            String name = TextUtils.isEmpty(item.getName()) ? item.getId() : item.getName();
                            File source = oldSourceFile(item);
                            if (source == null || !source.isFile()) continue;
                            String fileName = sanitize(stripExt(source.getName())) + ".py";
                            String baseKey = TextUtils.isEmpty(item.getKey()) ? "local_" + sanitize(name) : item.getKey();
                            if (used.contains(sanitize(baseKey))) {
                                // 本地已有同 key（多半上次已迁过）：只清注入，不重复加清单。
                                migrated.add(item);
                                continue;
                            }
                            String key = uniqueKey(baseKey, used);
                            File target = new File(new File(localDir(), key), fileName);
                            Path.copy(source, target);
                            if (!target.isFile()) continue;
                            used.add(key);
                            local.add(0, new LocalItem(key, name, fileName));
                            migrated.add(item);
                        } catch (Exception ignored) {
                        }
                    }
                    if (migrated.isEmpty()) return;
                    saveLocal(local);
                    // 先复制完再删注入项：CustomCspSetting.save 会清理被删项的源文件。
                    all.removeAll(migrated);
                    registry.setItems(all);
                    CustomCspSetting.save(registry);
                    removedAny = true;
                } catch (Exception ignored) {
                }
            }
            if (removedAny) {
                // 仅迁移时 reload 一次，使接口站源列表不再出现这些 py 站点。
                try {
                    VodConfig.get().clear("ty-py-migrate").config(VodConfig.get().getConfig()).load(new Callback() {
                    });
                } catch (Exception ignored) {
                }
            }
            runOnUiThread(this::refreshList);
        }).start();
    }

    private File oldSourceFile(CustomCspSetting.Item item) {
        String api = item.getApi() == null ? "" : item.getApi();
        int slash = api.lastIndexOf('/');
        if (slash >= 0 && slash < api.length() - 1) {
            File file = CustomCspSetting.file(item.getId(), Uri.decode(api.substring(slash + 1)));
            if (file.isFile()) return file;
        }
        File dir = CustomCspSetting.file(item.getId(), "");
        File[] files = dir.listFiles((d, n) -> n.toLowerCase(Locale.ROOT).endsWith(".py"));
        return files != null && files.length > 0 ? files[0] : null;
    }

    // ---------- UI ----------

    private int dp(int v) {
        return (int) (v * getResources().getDisplayMetrics().density + 0.5f);
    }

    private GradientDrawable rounded(int color, int radiusDp) {
        GradientDrawable d = new GradientDrawable();
        d.setColor(color);
        d.setCornerRadius(dp(radiusDp));
        return d;
    }

    /** 卡片底：红白主题白卡加浅描边与页面底分开，黑色主题描边同卡色不显。 */
    private GradientDrawable cardBg(int radiusDp) {
        GradientDrawable d = rounded(CARD, radiusDp);
        d.setStroke(dp(1), STROKE);
        return d;
    }

    /** 统一圆角裁切：背景、outline、阴影形状一致，避免默认 Button 阴影在圆角外露月牙。 */
    private void applyRoundedOutline(View view, int radiusDp) {
        view.setElevation(0);
        view.setTranslationZ(0);
        view.setOutlineProvider(new ViewOutlineProvider() {
            @Override public void getOutline(View v, Outline outline) {
                outline.setRoundRect(0, 0, v.getWidth(), v.getHeight(), dp(radiusDp));
            }
        });
        view.setClipToOutline(true);
    }

    /** 自绘按钮去默认 Material elevation/stateListAnimator，只保留圆角底色与按压反馈。 */
    private void flattenButton(Button button, int radiusDp) {
        button.setStateListAnimator(null);
        button.setMinWidth(0);
        button.setMinimumWidth(0);
        button.setMinHeight(0);
        button.setMinimumHeight(0);
        applyRoundedOutline(button, radiusDp);
    }

    private Button cancelButton(View.OnClickListener click) {
        Button cancel = new Button(this);
        cancel.setText("取消");
        cancel.setTextColor(FG);
        cancel.setTextSize(15);
        cancel.setAllCaps(false);
        cancel.setBackground(rounded(CHIP_BG, 12));
        flattenButton(cancel, 12);
        cancel.setOnClickListener(click);
        return cancel;
    }

    private TextView text(String s, float size, int color, boolean bold) {
        TextView t = new TextView(this);
        t.setText(s);
        t.setTextSize(size);
        t.setTextColor(color);
        if (bold) t.setTypeface(Typeface.DEFAULT_BOLD);
        return t;
    }

    private Button button(String s, View.OnClickListener click) {
        Button b = new Button(this);
        b.setText(s);
        b.setTextColor(Color.WHITE);
        b.setTextSize(15);
        b.setAllCaps(false);
        b.setBackground(rounded(RED, 12));
        flattenButton(b, 12);
        b.setOnClickListener(click);
        return b;
    }

    private EditText input(String hint) {
        EditText e = new EditText(this);
        e.setHint(hint);
        e.setHintTextColor(FG3);
        e.setTextColor(FG);
        e.setTextSize(15);
        GradientDrawable inputBg = rounded(INPUT_BG, 10);
        inputBg.setStroke(dp(1), STROKE);
        e.setBackground(inputBg);
        applyRoundedOutline(e, 10);
        e.setPadding(dp(12), dp(10), dp(12), dp(10));
        return e;
    }

    private void buildUi() {
        ScrollView scroll = new ScrollView(this);
        pageScroll = scroll;
        scroll.setBackgroundColor(BG);
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setPadding(dp(18), dp(36), dp(18), dp(28));
        scroll.addView(root);

        FrameLayout titleRow = new FrameLayout(this);
        TextView title = text("天扬应用", 26, FG, true);
        title.setGravity(Gravity.CENTER);
        titleRow.addView(title, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        FrameLayout.LayoutParams toggleLp = new FrameLayout.LayoutParams(dp(42), dp(42));
        toggleLp.gravity = Gravity.END | Gravity.CENTER_VERTICAL;
        titleRow.addView(themeToggleButton(), toggleLp);
        LinearLayout.LayoutParams titleLp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        titleLp.bottomMargin = dp(16);
        root.addView(titleRow, titleLp);

        // 第九十刀：顶部两标签 本地源 / 海阔，选中天扬红、未选中灰底，双主题跟随。
        LinearLayout tabRow = new LinearLayout(this);
        tabRow.setOrientation(LinearLayout.HORIZONTAL);
        localTabBtn = tabButton("本地源", !hikerTab);
        hikerTabBtn = tabButton("海阔", hikerTab);
        localTabBtn.setOnClickListener(v -> switchTab(false));
        hikerTabBtn.setOnClickListener(v -> switchTab(true));
        tabRow.addView(localTabBtn, new LinearLayout.LayoutParams(0, dp(42), 1));
        LinearLayout.LayoutParams hkTabLp = new LinearLayout.LayoutParams(0, dp(42), 1);
        hkTabLp.leftMargin = dp(10);
        tabRow.addView(hikerTabBtn, hkTabLp);
        LinearLayout.LayoutParams tabRowLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        tabRowLp.bottomMargin = dp(16);
        root.addView(tabRow, tabRowLp);

        final LinearLayout localPage = new LinearLayout(this);
        localPage.setOrientation(LinearLayout.VERTICAL);
        localPageBox = localPage;
        localPage.setVisibility(hikerTab ? View.GONE : View.VISIBLE);
        root.addView(localPage);
        hikerPageBox = buildHikerPage();
        hikerPageBox.setVisibility(hikerTab ? View.VISIBLE : View.GONE);
        root.addView(hikerPageBox);

        // 下载进度条（应用页顶部）：后台单线程下载时显示第几个/共几个/源名，可取消。
        downloadBar = new LinearLayout(this);
        downloadBar.setOrientation(LinearLayout.VERTICAL);
        downloadBar.setBackground(cardBg(14));
        applyRoundedOutline(downloadBar, 14);
        downloadBar.setPadding(dp(16), dp(12), dp(16), dp(12));
        downloadBar.setVisibility(View.GONE);
        LinearLayout downloadRow = new LinearLayout(this);
        downloadRow.setOrientation(LinearLayout.HORIZONTAL);
        downloadRow.setGravity(Gravity.CENTER_VERTICAL);
        downloadText = text("", 14, FG, false);
        downloadText.setSingleLine(true);
        downloadText.setEllipsize(TextUtils.TruncateAt.END);
        downloadRow.addView(downloadText, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
        downloadSecondBtn = text("放弃", 14, FG2, true);
        downloadSecondBtn.setPadding(dp(12), dp(6), dp(2), dp(6));
        downloadSecondBtn.setOnClickListener(v -> {
            clearDownloadQueue();
            renderDownloadBar();
            toast("已放弃未完成的下载，已下的源保留");
        });
        downloadRow.addView(downloadSecondBtn);
        downloadActionBtn = text("取消下载", 14, RED, true);
        downloadActionBtn.setPadding(dp(12), dp(6), dp(2), dp(6));
        downloadActionBtn.setOnClickListener(v -> {
            if (downloadRunning.get()) {
                downloadCancel.set(true);
                toast("正在取消，已下载的会保留，可稍后继续下载");
            } else {
                continueDownloadQueue();
            }
        });
        downloadRow.addView(downloadActionBtn);
        downloadBar.addView(downloadRow);
        downloadProgress = new ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal);
        downloadProgress.setMax(Math.max(1, downloadTotal));
        downloadProgress.setProgress(downloadDone);
        LinearLayout.LayoutParams progressLp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(10));
        progressLp.topMargin = dp(8);
        downloadBar.addView(downloadProgress, progressLp);
        LinearLayout.LayoutParams downloadBarLp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        downloadBarLp.bottomMargin = dp(14);
        localPage.addView(downloadBar, downloadBarLp);

        LinearLayout card = new LinearLayout(this);
        card.setOrientation(LinearLayout.VERTICAL);
        card.setBackground(cardBg(14));
        applyRoundedOutline(card, 14);
        card.setPadding(dp(16), dp(16), dp(16), dp(16));
        LinearLayout cardTitle = new LinearLayout(this);
        cardTitle.setOrientation(LinearLayout.HORIZONTAL);
        cardTitle.setGravity(Gravity.CENTER_VERTICAL);
        cardTitle.addView(text("本地源导入", 18, FG, true));
        cardTitle.addView(helpMark("本地源导入说明",
                "导入 .py/.js/.html 源后独立保存在 TV/TyLocalPy，不混入接口站源；点下方列表行直接使用，长按可多选批量删除。也可以从文件管理器或微信分享/打开源文件到天扬影视。\n\n"
                        + "文件导入：选单个或多个源文件。\n"
                        + "目录导入：选整个文件夹，递归批量导入。\n"
                        + "粘贴导入：把源代码直接粘贴进来。\n"
                        + "网络导入：粘贴 .py/.js/.html 直链、json 接口或域名型接口地址（一行一个可批量），可下载存本地，也可在线引用不下载。\n"
                        + "防重：导入前自动筛选重复（本地源按内容、在线引用按直链、采集按接口网址、抽源按来源+原站key+类型）。单个打开/分享/粘贴到已存在的源不再弹覆盖窗，直接打开已有源；批量清单里重复的标「已存在」默认不勾，勾上重新导入就是全字段对比更新（源名/key 不动）；「已导入源」行「清空」左边的「查重复」可清理已导入的重复源。\n"
                        + "接口抽源：网络导入粘贴 json 或域名型接口地址（无后缀、跳转、伪装图片后缀都按内容识别），抽出其中 py/js/html、采集站、csp_cfty 网页站（ext 网址抽成 html 源）勾选导入，csp_ jar 站跳过不抽，混合接口一个清单带类型筛选。在线 js 只认 cat，带 dependence 外挂库或 api/ext 含 drpy 的 drpy js 跳过，本地 js 不筛。本地 json 文件也可导入抽源，但相对路径拼不出服务器地址的源不可选，写直链的才可选。\n"
                        + "在线引用与下载导入：勾选后二选一。在线引用只记地址与原站配置快照，点开直接用快照秒开，不自动检查更新；源不能用了点「已导入源」行「刷新」手动检查（按接口分组每份配置只拉一次，全字段比对更新）。下载导入把 py/js/html 文件单线程逐个下到本地（采集记配置），断网能用，手动刷新发现上游变了列表标「有更新」，重新下载覆盖。下载中途退出/取消/被杀，进应用页可继续下载只补未完成。\n"
                        + "限流：下载间隔 2-3 秒随机、装正常拉取，碰到接口限流（429/403）自动暂停并放慢到 5 秒续下，再碰就停下报数，不硬撞封接口。下载在后台跑有进度条，可取消，已下的正常进列表。\n"
                        + "搜索：当前站是本地源时可直接搜当前源；搜索页右上范围选「本地源」，可聚合搜全部已导入本地源（html 网页源与 jar 源不参与）。\n\n"
                        + "自动备份：源清单每次改动自动备份三份轮换，清单损坏自动恢复；点「已导入源」旁倒三角或长按标题，可手动退回上一步/更早一份。"));
        LinearLayout.LayoutParams cardTitleLp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        cardTitleLp.bottomMargin = dp(14);
        card.addView(cardTitle, cardTitleLp);

        // 四个导入按钮 2×2 网格：文件/目录一行，粘贴/网络一行。
        String[][] labels = {{"文件导入", "目录导入"}, {"粘贴导入", "网络导入"}};
        View.OnClickListener[][] clicks = {{v -> pickFile(), v -> pickTree()}, {v -> pasteDialog(), v -> networkDialog()}};
        for (int r = 0; r < labels.length; r++) {
            LinearLayout row = new LinearLayout(this);
            row.setOrientation(LinearLayout.HORIZONTAL);
            if (r > 0) {
                LinearLayout.LayoutParams rowLp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
                rowLp.topMargin = dp(8);
                row.setLayoutParams(rowLp);
            }
            for (int i = 0; i < labels[r].length; i++) {
                LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0, dp(40), 1);
                if (i > 0) lp.leftMargin = dp(10);
                row.addView(button(labels[r][i], clicks[r][i]), lp);
            }
            card.addView(row);
        }
        localPage.addView(card);

        LinearLayout headRow = new LinearLayout(this);
        headRow.setOrientation(LinearLayout.HORIZONTAL);
        headRow.setGravity(Gravity.CENTER_VERTICAL);
        LinearLayout.LayoutParams headLp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        headLp.topMargin = dp(22);
        headLp.bottomMargin = dp(10);
        countText = text("已导入源", 16, FG, true);
        countText.setSingleLine(true);
        countText.setEllipsize(TextUtils.TruncateAt.END);
        countText.setOnLongClickListener(v -> {
            showRestoreMenu();
            return true;
        });
        // 标题占剩余宽度可省略，按钮固定宽不被挤出右边缘（源数四位数/大字体也不越界）。
        headRow.addView(countText, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
        // 小倒三角：展开恢复备份菜单（点它或长按标题），低频功能不占按钮行。
        TextView triangle = text("▾", 14, FG2, true);
        triangle.setGravity(Gravity.CENTER);
        triangle.setBackground(rounded(CHIP_BG, 12));
        applyRoundedOutline(triangle, 12);
        triangle.setOnClickListener(v -> showRestoreMenu());
        LinearLayout.LayoutParams triangleLp = new LinearLayout.LayoutParams(dp(32), dp(32));
        triangleLp.leftMargin = dp(6);
        triangleLp.rightMargin = dp(6);
        headRow.addView(triangle, triangleLp);
        // 刷新放查重复左边：手动检查更新，按接口分组每份配置只拉一次。
        TextView refresh = text("刷新", 12, FG, false);
        refresh.setGravity(Gravity.CENTER);
        refresh.setSingleLine(true);
        refresh.setPadding(dp(10), 0, dp(10), 0);
        refresh.setBackground(rounded(CHIP_BG, 12));
        applyRoundedOutline(refresh, 12);
        refresh.setOnClickListener(v -> refreshAllJar());
        LinearLayout.LayoutParams refreshLp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, dp(32));
        refreshLp.rightMargin = dp(4);
        headRow.addView(refresh, refreshLp);
        // 查重复放「已导入源」行、清空左边：灰底白字小按钮与筛选标签同款，
        // 标签全出时不被挤出右边截断；红色只留清空这个危险操作。
        TextView dedup = text("查重复", 12, FG, false);
        dedup.setGravity(Gravity.CENTER);
        dedup.setSingleLine(true);
        dedup.setPadding(dp(10), 0, dp(10), 0);
        dedup.setBackground(rounded(CHIP_BG, 12));
        applyRoundedOutline(dedup, 12);
        dedup.setOnClickListener(v -> checkDuplicates());
        LinearLayout.LayoutParams dedupLp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, dp(32));
        dedupLp.rightMargin = dp(4);
        headRow.addView(dedup, dedupLp);
        TextView clear = text("清空", 14, RED, true);
        clear.setGravity(Gravity.CENTER);
        clear.setSingleLine(true);
        clear.setPadding(dp(8), dp(6), dp(4), dp(6));
        clear.setOnClickListener(v -> confirmClearAll());
        headRow.addView(clear, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, dp(32)));
        localPage.addView(headRow, headLp);

        searchInput = input("搜索本地源");
        searchInput.setSingleLine(true);
        // 搜索框要有显眼的圆角框体：卡片底 + 描边，不与页面黑底融成一行字。
        GradientDrawable searchBg = rounded(INPUT_BG, 12);
        searchBg.setStroke(dp(1), STROKE);
        searchInput.setBackground(searchBg);
        applyRoundedOutline(searchInput, 12);
        searchInput.setPadding(dp(14), dp(12), dp(14), dp(12));
        LinearLayout.LayoutParams searchLp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(48));
        searchLp.bottomMargin = dp(12);
        searchInput.addTextChangedListener(new TextWatcher() {
            @Override public void beforeTextChanged(CharSequence s, int a, int b, int c) { }
            @Override public void onTextChanged(CharSequence s, int a, int b, int c) { renderList(); }
            @Override public void afterTextChanged(Editable s) { }
        });
        searchLp.bottomMargin = dp(8);
        localPage.addView(searchInput, searchLp);

        // 筛选标签动态显示：没导入源不显示，有哪种源才出哪种标签（全部/py/js/html/采集），
        // 在 renderList 里按实际存在的类型重建。
        filterRow = new LinearLayout(this);
        filterRow.setOrientation(LinearLayout.HORIZONTAL);
        filterRow.setVisibility(View.GONE);
        LinearLayout.LayoutParams filterLp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        filterLp.bottomMargin = dp(12);
        localPage.addView(filterRow, filterLp);

        // 多选操作条：长按进入多选后出现，搜索/筛选结果里同样可多选。
        selectBar = new LinearLayout(this);
        selectBar.setOrientation(LinearLayout.HORIZONTAL);
        selectBar.setGravity(Gravity.CENTER_VERTICAL);
        selectBar.setBackground(rounded(SELECT_BG, 12));
        applyRoundedOutline(selectBar, 12);
        selectBar.setPadding(dp(14), dp(8), dp(6), dp(8));
        selectBar.setVisibility(View.GONE);
        selectCount = text("已选 0", 14, FG, true);
        selectBar.addView(selectCount, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
        TextView selectAll = text("全选当前", 14, FG, false);
        selectAll.setPadding(dp(8), dp(6), dp(8), dp(6));
        selectAll.setOnClickListener(v -> {
            for (LocalItem item : shownItems()) selected.add(item.key);
            renderList();
        });
        selectBar.addView(selectAll);
        TextView deleteSelected = text("删除所选", 14, RED, true);
        deleteSelected.setPadding(dp(8), dp(6), dp(8), dp(6));
        deleteSelected.setOnClickListener(v -> confirmDeleteSelected());
        selectBar.addView(deleteSelected);
        TextView cancelSelect = text("取消", 14, FG, false);
        cancelSelect.setPadding(dp(8), dp(6), dp(8), dp(6));
        cancelSelect.setOnClickListener(v -> exitSelectMode());
        selectBar.addView(cancelSelect);
        LinearLayout.LayoutParams selectLp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        selectLp.bottomMargin = dp(12);
        localPage.addView(selectBar, selectLp);

        listBox = new LinearLayout(this);
        listBox.setOrientation(LinearLayout.VERTICAL);
        localPage.addView(listBox);

        // 页内悬浮回顶/到底：只是本页控件，不申请系统悬浮窗权限。
        // 滑过 3 屏才出现（在顶部回顶没用、还挡修改/删除），停下约 1.5 秒自动隐藏。
        FrameLayout frame = new FrameLayout(this);
        frame.addView(scroll, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        fabBox = new LinearLayout(this);
        fabBox.setOrientation(LinearLayout.VERTICAL);
        fabBox.setVisibility(View.GONE);
        TextView fabTop = fabButton("↑");
        fabTop.setOnClickListener(v -> pageScroll.smoothScrollTo(0, 0));
        TextView fabBottom = fabButton("↓");
        fabBottom.setOnClickListener(v -> pageScroll.post(() -> pageScroll.fullScroll(View.FOCUS_DOWN)));
        fabBox.addView(fabTop, new LinearLayout.LayoutParams(dp(46), dp(46)));
        LinearLayout.LayoutParams fabBottomLp = new LinearLayout.LayoutParams(dp(46), dp(46));
        fabBottomLp.topMargin = dp(10);
        fabBox.addView(fabBottom, fabBottomLp);
        FrameLayout.LayoutParams fabLp = new FrameLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        fabLp.gravity = Gravity.BOTTOM | Gravity.END;
        fabLp.rightMargin = dp(18);
        fabLp.bottomMargin = dp(28);
        frame.addView(fabBox, fabLp);
        scroll.setOnScrollChangeListener((v, x, y, oldX, oldY) -> {
            int screen = v.getHeight();
            if (screen <= 0 || y <= screen * 3) {
                fabBox.setVisibility(View.GONE);
                fabHandler.removeCallbacks(hideFab);
                return;
            }
            fabBox.setVisibility(View.VISIBLE);
            fabHandler.removeCallbacks(hideFab);
            fabHandler.postDelayed(hideFab, 1500);
        });
        setContentView(frame);
    }

    private TextView fabButton(String s) {
        TextView t = text(s, 20, Color.WHITE, true);
        t.setGravity(Gravity.CENTER);
        GradientDrawable d = new GradientDrawable();
        d.setShape(GradientDrawable.OVAL);
        d.setColor(RED);
        t.setBackground(d);
        applyRoundedOutline(t, 23);
        t.setElevation(dp(6));
        return t;
    }

    private TextView tabButton(String s, boolean selected) {
        TextView t = text(s, 15, Color.WHITE, true);
        t.setGravity(Gravity.CENTER);
        paintTab(t, selected);
        return t;
    }

    private void paintTab(TextView t, boolean selected) {
        t.setBackground(rounded(selected ? RED : CHIP_BG, 12));
        applyRoundedOutline(t, 12);
        t.setTextColor(selected ? Color.WHITE : FG2);
    }

    private interface ChipSelectListener {
        void onSelect(String type);
    }

    /** 筛选标签文案：全部固定，其余查类型表，表里没有的原样显示 type。 */
    private static String filterChipLabel(String type) {
        if ("all".equals(type)) return "全部";
        for (String[] row : FILTER_TYPES) if (row[0].equals(type)) return row[1];
        return type;
    }

    /** 按类型表顺序拼筛选标签：全部打头，只出实际存在的类型。 */
    private static List<String> filterTypesPresent(Set<String> present) {
        List<String> types = new ArrayList<>();
        types.add("all");
        for (String[] row : FILTER_TYPES) if (present.contains(row[0])) types.add(row[0]);
        return types;
    }

    /**
     * 自适应筛选标签行（本地列表与勾选弹窗共用）：
     * 标签数不超过 {@link #FILTER_CHIP_EQUAL_MAX} 时等宽均分整行、全露脸；
     * 超过则整行横向滑动，标签按内容宽排。标签一律单行不折行。
     * 配色走 paintTab（RED/CHIP_BG/FG2），红白/黑色双主题自动跟随。
     * host 须为 MATCH_PARENT 宽的横向 LinearLayout，本方法负责清空重填。
     */
    private void fillAdaptiveChipRow(LinearLayout host, List<String> types, String selected,
                                     int chipHeightDp, ChipSelectListener listener) {
        host.removeAllViews();
        host.setOrientation(LinearLayout.HORIZONTAL);
        boolean equal = types.size() <= FILTER_CHIP_EQUAL_MAX;
        LinearLayout row = host;
        HorizontalScrollView scroller = null;
        if (!equal) {
            scroller = new HorizontalScrollView(this);
            scroller.setHorizontalScrollBarEnabled(false);
            row = new LinearLayout(this);
            row.setOrientation(LinearLayout.HORIZONTAL);
            scroller.addView(row, new FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT));
            host.addView(scroller, new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        }
        List<TextView> chips = new ArrayList<>();
        TextView selectedChip = null;
        for (int i = 0; i < types.size(); i++) {
            String type = types.get(i);
            TextView chip = text(filterChipLabel(type), 12, FG, false);
            chip.setGravity(Gravity.CENTER);
            chip.setSingleLine(true);
            chip.setEllipsize(TextUtils.TruncateAt.END);
            // 均分时内边距收小防文字被挤，滑动时按内容宽留足内边距。
            chip.setPadding(equal ? dp(4) : dp(14), 0, equal ? dp(4) : dp(14), 0);
            paintTab(chip, type.equals(selected));
            if (type.equals(selected)) selectedChip = chip;
            chip.setOnClickListener(v -> {
                for (int j = 0; j < chips.size(); j++) paintTab(chips.get(j), types.get(j).equals(type));
                listener.onSelect(type);
            });
            chips.add(chip);
            LinearLayout.LayoutParams chipLp = equal
                    ? new LinearLayout.LayoutParams(0, dp(chipHeightDp), 1)
                    : new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, dp(chipHeightDp));
            if (!equal) chip.setMinWidth(dp(56));
            if (i > 0) chipLp.leftMargin = dp(8);
            row.addView(chip, chipLp);
        }
        // 滑动模式下把选中标签滚进可见区（重建后不丢位置感）。
        if (scroller != null && selectedChip != null) {
            HorizontalScrollView target = scroller;
            TextView anchor = selectedChip;
            target.post(() -> target.scrollTo(Math.max(0, anchor.getLeft() - dp(8)), 0));
        }
    }

    private void refreshList() {
        if (listBox == null) return;
        synchronized (LOCK) {
            items = loadLocal();
        }
        if (!TextUtils.isEmpty(pendingRecoveryNote)) {
            String note = pendingRecoveryNote;
            pendingRecoveryNote = null;
            toast(note);
        }
        renderList();
    }

    /** 当前搜索 + 筛选下显示的源，多选/全选都以此为准。 */
    private List<LocalItem> shownItems() {
        String query = searchInput == null ? "" : searchInput.getText().toString().trim().toLowerCase(Locale.ROOT);
        List<LocalItem> shown = new ArrayList<>();
        for (LocalItem item : items) {
            if (!"all".equals(filterType) && !filterType.equals(item.type)) continue;
            if (query.isEmpty() || item.name.toLowerCase(Locale.ROOT).contains(query) || item.key.toLowerCase(Locale.ROOT).contains(query)) shown.add(item);
        }
        return shown;
    }

    /** 筛选标签按实际存在的源类型动态出现；没源整行隐藏，当前筛选类型没了自动回全部。 */
    private void rebuildFilterChips() {
        if (filterRow == null) return;
        Set<String> present = new HashSet<>();
        for (LocalItem item : items) present.add(item.type);
        List<String> types = filterTypesPresent(present);
        if (items.isEmpty() || types.size() <= 1) {
            filterRow.setVisibility(View.GONE);
            filterType = "all";
            return;
        }
        if (!types.contains(filterType)) filterType = "all";
        filterRow.setVisibility(View.VISIBLE);
        fillAdaptiveChipRow(filterRow, types, filterType, 32, type -> {
            filterType = type;
            renderList();
        });
    }

    /** 查重复：按内容哈希/直链/采集 api 分组，每组保留一个，其余勾选删除。 */
    private void checkDuplicates() {
        if (items.isEmpty()) {
            toast("还没有导入本地源");
            return;
        }
        toastShort("正在查重复…");
        new Thread(() -> {
            List<LocalItem> duplicates = new ArrayList<>();
            int[] groupCount = {0};
            synchronized (LOCK) {
                List<LocalItem> local = loadLocal();
                boolean backfilled = false;
                Map<String, List<LocalItem>> groups = new LinkedHashMap<>();
                for (LocalItem item : local) {
                    boolean hadHash = !TextUtils.isEmpty(item.hash);
                    String fp = itemFingerprint(item);
                    if (!hadHash && !TextUtils.isEmpty(item.hash)) backfilled = true;
                    if (fp.isEmpty()) continue;
                    List<LocalItem> group = groups.get(fp);
                    if (group == null) {
                        group = new ArrayList<>();
                        groups.put(fp, group);
                    }
                    group.add(item);
                }
                if (backfilled) {
                    try {
                        saveLocal(local);
                    } catch (Exception ignored) {
                    }
                }
                for (List<LocalItem> group : groups.values()) {
                    if (group.size() > 1) {
                        groupCount[0]++;
                        // 每组保留第一个，其余进删除勾选清单。
                        duplicates.addAll(group.subList(1, group.size()));
                    }
                }
            }
            runOnUiThread(() -> {
                if (duplicates.isEmpty()) toast("没有重复源");
                else showDuplicateDialog(duplicates, groupCount[0]);
            });
        }).start();
    }

    /** 重复源删除勾选：默认全勾多余的，可取消个别，确认后批量删除。 */
    private void showDuplicateDialog(List<LocalItem> duplicates, int groupCount) {
        if (isFinishing() || isDestroyed()) return;
        boolean[] checked = new boolean[duplicates.size()];
        java.util.Arrays.fill(checked, true);
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setBackground(rounded(DIALOG_BG, 20));
        applyRoundedOutline(box, 20);
        box.setPadding(dp(20), dp(20), dp(20), dp(16));
        TextView title = text("", 18, FG, true);
        box.addView(title);
        TextView noteText = text("共 " + groupCount + " 组重复，每组保留一个，以下 " + duplicates.size() + " 个为多余的重复源", 13, FG2, false);
        noteText.setPadding(0, dp(6), 0, 0);
        box.addView(noteText);
        ListView listView = new ListView(this);
        listView.setDivider(null);
        listView.setSelector(new ColorDrawable(Color.TRANSPARENT));
        int listHeight = (int) (getResources().getDisplayMetrics().heightPixels * 0.46f);
        LinearLayout.LayoutParams listLp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, listHeight);
        listLp.topMargin = dp(8);
        box.addView(listView, listLp);
        Runnable updateTitle = () -> {
            int count = 0;
            for (boolean b : checked) if (b) count++;
            title.setText("重复源（已选 " + count + "/" + duplicates.size() + "）");
        };
        BaseAdapter adapter = new BaseAdapter() {
            @Override public int getCount() { return duplicates.size(); }
            @Override public Object getItem(int position) { return duplicates.get(position); }
            @Override public long getItemId(int position) { return position; }
            @Override public View getView(int position, View convertView, ViewGroup parent) {
                LinearLayout row;
                CheckBox check;
                TextView nameText;
                TextView tagText;
                if (convertView instanceof LinearLayout && convertView.getTag() instanceof Object[]) {
                    row = (LinearLayout) convertView;
                    Object[] holder = (Object[]) convertView.getTag();
                    check = (CheckBox) holder[0];
                    nameText = (TextView) holder[1];
                    tagText = (TextView) holder[2];
                } else {
                    row = new LinearLayout(TyAppActivity.this);
                    row.setOrientation(LinearLayout.HORIZONTAL);
                    row.setGravity(Gravity.CENTER_VERTICAL);
                    row.setPadding(dp(6), dp(8), dp(6), dp(8));
                    check = new CheckBox(TyAppActivity.this);
                    check.setClickable(false);
                    check.setFocusable(false);
                    row.addView(check);
                    nameText = text("", 15, FG, false);
                    nameText.setSingleLine(true);
                    nameText.setEllipsize(TextUtils.TruncateAt.END);
                    LinearLayout.LayoutParams nameLp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1);
                    nameLp.leftMargin = dp(8);
                    row.addView(nameText, nameLp);
                    tagText = text("", 11, FG2, false);
                    tagText.setGravity(Gravity.CENTER);
                    tagText.setPadding(dp(8), dp(3), dp(8), dp(3));
                    tagText.setBackground(rounded(CHIP_BG, 8));
                    applyRoundedOutline(tagText, 8);
                    row.addView(tagText);
                    row.setTag(new Object[]{check, nameText, tagText});
                }
                LocalItem item = duplicates.get(position);
                check.setChecked(checked[position]);
                nameText.setText(item.name);
                tagText.setText(typeLabel(item.type));
                return row;
            }
        };
        listView.setAdapter(adapter);
        listView.setOnItemClickListener((parent, view, position, id) -> {
            checked[position] = !checked[position];
            adapter.notifyDataSetChanged();
            updateTitle.run();
        });
        updateTitle.run();
        final AlertDialog[] holder = new AlertDialog[1];
        LinearLayout buttonRow = new LinearLayout(this);
        buttonRow.setOrientation(LinearLayout.HORIZONTAL);
        LinearLayout.LayoutParams buttonLp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        buttonLp.topMargin = dp(14);
        Button cancel = cancelButton(v -> {
            if (holder[0] != null) holder[0].dismiss();
        });
        LinearLayout.LayoutParams half = new LinearLayout.LayoutParams(0, dp(48), 1);
        half.rightMargin = dp(6);
        buttonRow.addView(cancel, half);
        Button positive = button("删除所选", v -> {
            List<LocalItem> targets = new ArrayList<>();
            for (int i = 0; i < duplicates.size(); i++) if (checked[i]) targets.add(duplicates.get(i));
            if (targets.isEmpty()) {
                toast("还没勾选要删除的重复源");
                return;
            }
            if (holder[0] != null) holder[0].dismiss();
            deleteItems(targets);
        });
        LinearLayout.LayoutParams half2 = new LinearLayout.LayoutParams(0, dp(48), 1);
        half2.leftMargin = dp(6);
        buttonRow.addView(positive, half2);
        box.addView(buttonRow, buttonLp);
        AlertDialog dialog = new AlertDialog.Builder(this).setView(box).create();
        holder[0] = dialog;
        dialog.show();
        Window window = dialog.getWindow();
        if (window != null) {
            window.setBackgroundDrawable(new ColorDrawable(Color.TRANSPARENT));
            window.setElevation(0);
            int width = (int) (getResources().getDisplayMetrics().widthPixels * 0.88f);
            window.setLayout(width, ViewGroup.LayoutParams.WRAP_CONTENT);
        }
    }

    private void renderList() {
        if (listBox == null) return;
        rebuildFilterChips();
        listBox.removeAllViews();
        List<LocalItem> shown = shownItems();
        boolean filtered = shown.size() != items.size();
        countText.setText(filtered
                ? "已导入源（" + shown.size() + " / " + items.size() + "）"
                : "已导入源（" + items.size() + "）");
        if (selectBar != null) {
            selectBar.setVisibility(selectMode ? View.VISIBLE : View.GONE);
            selectCount.setText("已选 " + selected.size());
        }
        if (shown.isEmpty()) {
            TextView empty = text(items.isEmpty() ? "还没有导入本地源" : "没有匹配的本地源", 14, FG3, false);
            empty.setPadding(0, dp(8), 0, dp(8));
            listBox.addView(empty);
            return;
        }
        for (LocalItem item : shown) {
            boolean checked = selected.contains(item.key);
            LinearLayout row = new LinearLayout(this);
            row.setOrientation(LinearLayout.HORIZONTAL);
            row.setGravity(Gravity.CENTER_VERTICAL);
            row.setBackground(selectMode && checked ? rounded(SELECT_BG, 14) : cardBg(14));
            applyRoundedOutline(row, 14);
            row.setPadding(dp(16), dp(8), dp(10), dp(8));
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            lp.bottomMargin = dp(8);
            if (selectMode) {
                TextView check = text(checked ? "☑" : "☐", 18, checked ? RED : FG3, false);
                check.setPadding(0, 0, dp(12), 0);
                row.addView(check);
            }
            // 列表不显示 key（修改弹窗里仍可看可改），行变矮一屏显示更多源。
            String label = item.name + " (" + typeLabel(item.type) + ")"
                    + (item.downloaded ? " · 已下载" + (item.hasUpdate ? " · 有更新" : "")
                    : TextUtils.isEmpty(item.url) && !"caiji".equals(item.type) && !"jar".equals(item.type) ? "" : " · 在线引用");
            row.addView(text(label, 14, FG, false),
                    new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
            if (!selectMode) {
                TextView edit = text("修改", 12, FG2, false);
                edit.setPadding(dp(10), dp(6), dp(2), dp(6));
                edit.setOnClickListener(v -> editDialog(item));
                row.addView(edit);
                TextView del = text("删除", 12, FG2, false);
                del.setPadding(dp(10), dp(6), dp(10), dp(6));
                del.setOnClickListener(v -> confirmDelete(item));
                row.addView(del);
            }
            row.setOnClickListener(v -> {
                if (selectMode) {
                    if (!selected.remove(item.key)) selected.add(item.key);
                    renderList();
                } else {
                    useLocal(item);
                }
            });
            row.setOnLongClickListener(v -> {
                if (!selectMode) {
                    selectMode = true;
                    selected.add(item.key);
                    renderList();
                }
                return true;
            });
            listBox.addView(row, lp);
        }
    }

    private void exitSelectMode() {
        selectMode = false;
        selected.clear();
        renderList();
    }

    private void confirmDeleteSelected() {
        if (selected.isEmpty()) {
            toast("还没选中源，长按或点行选中");
            return;
        }
        List<LocalItem> targets = new ArrayList<>();
        for (LocalItem item : items) if (selected.contains(item.key)) targets.add(item);
        showRoundedDialog("删除所选本地源",
                text("删除选中的 " + targets.size() + " 个本地源？源文件一起删。", 15, FG, false),
                "删除", () -> {
                    deleteItems(targets);
                    exitSelectMode();
                    return true;
                });
    }

    @Override
    public void onBackPressed() {
        if (selectMode) exitSelectMode();
        else super.onBackPressed();
    }

    @Override
    public boolean onKeyDown(int keyCode, KeyEvent event) {
        if (keyCode == KeyEvent.KEYCODE_BACK && selectMode) {
            exitSelectMode();
            return true;
        }
        return super.onKeyDown(keyCode, event);
    }

    /** Android 13+ 预测性返回可能绕过 onBackPressed，注册回调兜底：多选时返回先取消多选。 */
    private void registerBackCallback() {
        if (Build.VERSION.SDK_INT < 33) return;
        getOnBackInvokedDispatcher().registerOnBackInvokedCallback(
                android.window.OnBackInvokedDispatcher.PRIORITY_DEFAULT,
                () -> {
                    if (selectMode) exitSelectMode();
                    else finish();
                });
    }

    /**
     * 点行直接使用：构造 Site 设为当前站，回点播页。不写注入、不 reload。
     * 外部分享/打开方式冷启动时接口配置还没加载：若直接 setHome，随后 HomeActivity
     * 加载配置会按 config.home 在接口站源表里回查不到本地 key，覆盖回第一个接口站，
     * 表现为刚导入的源点开切不过来、不马上生效。内部导入时配置已加载则无此问题。
     * 故点源前先确保配置加载完（已加载则直达），再 setHome。
     */
    private void useLocal(LocalItem item) {
        // 纯手动刷新：点开直接用导入/上次刷新时的快照秒开，不再回接口现读。
        // 源不能用了用户自己点「刷新」检查更新，避免点几次拉几次接口招限流。
        useLocalInternal(item, false);
    }

    /** 导入成功后立刻打开：成功提示已合并播报，这里不再补「正在打开」。 */
    private void useLocalQuiet(LocalItem item) {
        useLocalInternal(item, true);
    }

    /** 全字段对比结果：0 拉取失败/找不到站，1 无变化，2 字段已更新，3 下载版发现上游更新。 */
    private static final int REFRESH_FAIL = 0;
    private static final int REFRESH_SAME = 1;
    private static final int REFRESH_UPDATED = 2;
    private static final int REFRESH_HAS_UPDATE = 3;

    private static String nz(String v) {
        return v == null ? "" : v.trim();
    }

    private static String jsonText(JSONObject obj) {
        return obj == null ? "" : obj.toString();
    }

    /** 待导入项与已有源全字段是否一致（api/ext/playUrl/jar/url + 原站配置/来源环境逐字段比）。 */
    private static boolean fieldsEqual(LocalItem item, Pending pending) {
        return nz(item.api).equals(nz(pending.api))
                && nz(item.ext).equals(nz(pending.ext))
                && nz(item.playUrl).equals(nz(pending.playUrl))
                && nz(item.jar).equals(nz(pending.jar))
                && nz(item.url).equals(nz(pending.url))
                && jsonText(item.siteConfig).equals(jsonText(pending.siteConfig))
                && jsonText(item.sourceEnv).equals(jsonText(pending.sourceEnv));
    }

    /** 把上游最新字段写进已有源（源名/内部 key 不动，用户改过的保留）。 */
    private static void applyPendingFields(LocalItem item, Pending pending) {
        item.api = nz(pending.api);
        item.ext = nz(pending.ext);
        item.playUrl = nz(pending.playUrl);
        if (!TextUtils.isEmpty(pending.jar)) item.jar = pending.jar.trim();
        if (!TextUtils.isEmpty(pending.url)) item.url = pending.url.trim();
        if (!TextUtils.isEmpty(pending.jsonUrl)) item.jsonUrl = pending.jsonUrl.trim();
        if (!TextUtils.isEmpty(pending.siteKey)) item.siteKey = pending.siteKey.trim();
        if (!TextUtils.isEmpty(pending.sourceId)) item.sourceId = pending.sourceId.trim();
        if (pending.siteConfig != null) item.siteConfig = copyJson(pending.siteConfig);
        if (pending.sourceEnv != null) item.sourceEnv = copyJson(pending.sourceEnv);
    }

    /**
     * 手动刷新：按来源接口分组，每份配置只拉一次，批量比对该接口全部源。
     * 在线源全字段更新并补原站完整配置；下载版只标「有更新」，本地文件不动。
     * 整组拉取失败该组全部保留旧快照并报数。
     */
    private void refreshAllJar() {
        Map<String, List<LocalItem>> groups = new LinkedHashMap<>();
        for (LocalItem item : items) {
            // 第七十刀起 jar 源不再抽取/加载：刷新直接跳过，不报错不计数。
            if ("jar".equals(item.type)) continue;
            if (TextUtils.isEmpty(item.jsonUrl)) continue;
            groups.computeIfAbsent(item.jsonUrl.trim(), k -> new ArrayList<>()).add(item);
        }
        if (groups.isEmpty()) {
            toast("没有可刷新的源（从接口抽的源才能刷新）");
            return;
        }
        int totalCount = 0;
        for (List<LocalItem> group : groups.values()) totalCount += group.size();
        final int total = totalCount;
        toast("正在刷新 " + total + " 个源（" + groups.size() + " 个接口）…");
        new Thread(() -> {
            int ok = 0, updated = 0, hasUpdate = 0, fail = 0;
            for (Map.Entry<String, List<LocalItem>> entry : groups.entrySet()) {
                String jsonUrl = entry.getKey();
                List<LocalItem> targets = entry.getValue();
                List<Pending> pendings = new ArrayList<>();
                try {
                    String[] fetched = fetchConfig(jsonUrl, 8000, 12000);
                    parseJsonSources(fetched[1], fetched[0], jsonUrl, pendings, new int[]{0});
                } catch (Exception e) {
                    fail += targets.size();
                    continue;
                }
                synchronized (LOCK) {
                    try {
                        List<LocalItem> local = loadLocal();
                        Map<String, LocalItem> byKey = new LinkedHashMap<>();
                        for (LocalItem localItem : local) byKey.put(localItem.key, localItem);
                        boolean dirty = false;
                        for (LocalItem item : targets) {
                            Pending match = null;
                            for (Pending pending : pendings) {
                                boolean keyMatch = !TextUtils.isEmpty(item.siteKey)
                                        && item.siteKey.equals(nz(pending.siteKey));
                                boolean apiMatch = TextUtils.isEmpty(item.siteKey)
                                        && !TextUtils.isEmpty(item.api)
                                        && item.api.equals(nz(pending.api));
                                if ((keyMatch || apiMatch) && item.type.equals(pending.type)) {
                                    match = pending;
                                    break;
                                }
                            }
                            LocalItem target = byKey.get(item.key);
                            if (match == null || target == null) {
                                fail++;
                                continue;
                            }
                            boolean changed = !fieldsEqual(target, match);
                            applyPendingFields(target, match);
                            if (target.downloaded) {
                                if (changed) target.hasUpdate = true;
                            } else {
                                target.hasUpdate = false;
                            }
                            if (changed) dirty = true;
                            ok++;
                            if (changed && target.downloaded) hasUpdate++;
                            else if (changed) updated++;
                        }
                        if (dirty) saveLocal(local);
                    } catch (Exception e) {
                        fail += targets.size();
                    }
                }
            }
            String msg = "刷新完成：成功 " + ok + " / " + total
                    + (updated > 0 ? "，字段更新 " + updated + " 个" : "")
                    + (hasUpdate > 0 ? "，下载版有更新 " + hasUpdate + " 个（重新下载覆盖）" : "")
                    + (fail > 0 ? "，失败 " + fail + " 个用旧快照" : "");
            TyAppActivity active = activeActivity();
            if (active != null) {
                active.runOnUiThread(() -> {
                    active.toast(msg);
                    active.refreshList();
                });
            }
        }).start();
    }

    private void useLocalInternal(LocalItem item, boolean quietOpen) {
        // 第七十刀起 jar 源不再加载：点开明确提示，留在列表可长按删除。
        if ("jar".equals(item.type)) {
            showInfoDialog("jar 源已不支持", "「" + item.name + "」是以前抽的 jar 源，现在不再抽取和加载 jar 源，这个源打不开了。\n\n长按它可多选删除，或用「清空」一并清理；接口里的 py/js/html/采集站照常可抽。");
            return;
        }
        File file = new File(new File(localDir(), item.key), item.file);
        if (item.downloaded && !"caiji".equals(item.type) && !"jar".equals(item.type) && !file.isFile()) {
            toast("源文件不存在了：" + item.file + "，请重新下载导入");
            refreshList();
            return;
        }
        if (TextUtils.isEmpty(item.url) && !"caiji".equals(item.type) && !"jar".equals(item.type) && !file.isFile()) {
            toast("源文件不存在了：" + item.file);
            refreshList();
            return;
        }
        if (!VodConfig.get().getSites().isEmpty()) {
            applyLocal(item, quietOpen);
            return;
        }
        if (!quietOpen) toastShort("正在加载…");
        VodConfig.get().config(Config.vod()).load(new Callback() {
            @Override public void success() { runOnUiThread(() -> applyLocal(item, quietOpen)); }
            @Override public void error(String msg) { runOnUiThread(() -> applyLocal(item, quietOpen)); }
            @Override public void noConfig() { runOnUiThread(() -> applyLocal(item, quietOpen)); }
        });
    }

    /**
     * 点开本地源：按原站完整配置 + 来源环境原样构造临时站（LocalSiteFactory），
     * 失败明确提示留在列表，不进空白页。内部 key 防打架，spider 用原站 key。
     */
    private void applyLocal(LocalItem item, boolean quietOpen) {
        if (isFinishing() || isDestroyed()) return;
        if (!quietOpen) toastShort("正在打开「" + item.name + "」…");
        new Thread(() -> {
            LocalSiteFactory.Prepared prepared;
            try {
                prepared = LocalSiteFactory.prepare(itemToJson(item));
            } catch (Exception e) {
                prepared = null;
            }
            LocalSiteFactory.Prepared result = prepared;
            runOnUiThread(() -> {
                if (isFinishing() || isDestroyed()) return;
                if (result == null) {
                    toast("打开失败：源配置损坏，请手动刷新或重新导入");
                    return;
                }
                if (!result.error.isEmpty()) {
                    showInfoDialog("打开失败", "「" + item.name + "」" + result.error
                            + "\n\n可点「刷新」检查更新，或重新下载导入该源。");
                    return;
                }
                VodConfig.get().setHome(result.site);
                Intent intent = new Intent(this, HomeActivity.class);
                intent.putExtra(HomeActivity.EXTRA_NAV_POSITION, 0);
                intent.addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP | Intent.FLAG_ACTIVITY_SINGLE_TOP);
                startActivity(intent);
                finish();
            });
        }).start();
    }

    // ---------- 修改名称/key ----------

    private void editDialog(LocalItem item) {
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        box.addView(label("类型"));
        box.addView(value((item.downloaded ? "已下载 " : TextUtils.isEmpty(item.url) && !"caiji".equals(item.type) && !"jar".equals(item.type) ? "本地" : "在线引用 ") + typeLabel(item.type)
                + (item.hasUpdate ? "（上游有更新，重新下载覆盖）" : "")));
        if (!TextUtils.isEmpty(item.url) || !TextUtils.isEmpty(item.api)) {
            box.addView(label("caiji".equals(item.type) ? "采集接口" : "jar".equals(item.type) ? "jar 站 api" : "直链"));
            box.addView(value(TextUtils.isEmpty(item.api) ? item.url : item.api));
        }
        if ("jar".equals(item.type) && !TextUtils.isEmpty(item.jar)) {
            box.addView(label(item.downloaded ? "jar 上游地址;md5（本地已下载）" : "jar 地址;md5（手动刷新检查更新）"));
            box.addView(value(item.jar));
        }
        box.addView(label("名称"));
        EditText nameInput = input("源名称");
        nameInput.setSingleLine(true);
        nameInput.setText(item.name);
        box.addView(nameInput);
        box.addView(label("key（不能与已有源重复）"));
        EditText keyInput = input("key");
        keyInput.setSingleLine(true);
        keyInput.setText(item.key);
        box.addView(keyInput);
        showRoundedDialog("修改本地源", box, "保存", () -> {
            String name = nameInput.getText().toString().trim();
            String key = sanitize(keyInput.getText().toString().trim());
            if (name.isEmpty()) {
                toast("名称不能为空");
                return false;
            }
            if (key.isEmpty()) {
                toast("key 不能为空");
                return false;
            }
            saveEdit(item, name, key);
            return true;
        });
    }

    private void saveEdit(LocalItem item, String name, String newKey) {
        new Thread(() -> {
            String error = null;
            synchronized (LOCK) {
                try {
                    List<LocalItem> local = loadLocal();
                    LocalItem target = null;
                    for (LocalItem i : local) {
                        if (i.key.equals(item.key)) target = i;
                        else if (i.key.equals(newKey)) error = "key 已被「" + i.name + "」占用，换一个";
                    }
                    if (target == null) error = "这个源已经不在列表里了";
                    if (error == null) {
                        if (!newKey.equals(target.key) && (!TextUtils.isEmpty(target.url) || "caiji".equals(target.type) || "jar".equals(target.type))) {
                            // 在线引用没有源文件目录，只改清单 key。
                            target.key = newKey;
                        } else if (!newKey.equals(target.key)) {
                            File from = new File(localDir(), target.key);
                            File to = new File(localDir(), newKey);
                            if (to.exists() || !from.renameTo(to)) {
                                error = "改 key 失败，目录改名没成功";
                            } else {
                                target.key = newKey;
                            }
                        }
                        if (error == null) {
                            target.name = name;
                            saveLocal(local);
                        }
                    }
                } catch (Exception e) {
                    error = "修改失败：" + e.getMessage();
                }
            }
            String msg = error;
            runOnUiThread(() -> {
                if (msg == null) syncHomeAfterEdit(item, name, newKey);
                toast(msg == null ? "已修改，点列表行即可使用" : msg);
                refreshList();
            });
        }).start();
    }

    /**
     * 改的正是当前站源时，同步壳子记着的「上次站源 key」与当前 home 临时站，
     * 否则退出重开按旧 key 在清单里找不到，跳回接口站。只改名称也同步显示名。
     */
    private void syncHomeAfterEdit(LocalItem item, String name, String newKey) {
        try {
            Site home = VodConfig.get().getHome();
            if (home != null && item.key.equals(home.getKey())) {
                home.setKey(newKey);
                home.setName(name);
                if ("caiji".equals(item.type) || "jar".equals(item.type)) {
                    home.setApi(item.api);
                    if ("jar".equals(item.type)) home.setJar(item.jar);
                } else {
                    String url;
                    if (!item.downloaded && !TextUtils.isEmpty(item.url)) {
                        url = item.url;
                    } else {
                        Server.get().start();
                        url = UrlUtil.convert("file://" + DIR + "/" + newKey + "/" + item.file);
                    }
                    if ("html".equals(item.type)) home.setHomePage(url);
                    else home.setApi(url);
                }
                VodConfig.get().setHome(home);
            } else if (VodConfig.get().getConfig() != null
                    && item.key.equals(VodConfig.get().getConfig().getHome())
                    && VodConfig.get().getConfig().getId() != 0) {
                VodConfig.get().getConfig().setHome(newKey);
                VodConfig.get().getConfig().save();
            }
        } catch (Exception ignored) {
        }
    }

    // ---------- 删除 / 清空 ----------

    private void confirmDelete(LocalItem item) {
        showRoundedDialog("删除本地源",
                text("删除「" + item.name + "」？源文件一起删。", 15, FG, false),
                "删除", () -> {
                    deleteItems(new ArrayList<>(java.util.Collections.singletonList(item)));
                    return true;
                });
    }

    private void confirmClearAll() {
        if (items.isEmpty()) {
            toast("还没有导入本地源");
            return;
        }
        showRoundedDialog("清空本地源",
                text("清空全部 " + items.size() + " 个本地源？源文件一起删。", 15, FG, false),
                "清空", () -> {
                    deleteItems(new ArrayList<>(items));
                    return true;
                });
    }

    private void deleteItems(List<LocalItem> targets) {
        new Thread(() -> {
            synchronized (LOCK) {
                try {
                    List<LocalItem> local = loadLocal();
                    Set<String> keys = new HashSet<>();
                    for (LocalItem t : targets) keys.add(t.key);
                    local.removeIf(i -> keys.contains(i.key));
                    saveLocal(local);
                    for (String key : keys) deleteRecursive(new File(localDir(), key));
                } catch (Exception e) {
                    runOnUiThread(() -> toast("删除失败：" + e.getMessage()));
                    return;
                }
            }
            runOnUiThread(() -> {
                toast(targets.size() == 1 ? "已删除「" + targets.get(0).name + "」" : "已删除 " + targets.size() + " 个本地源");
                refreshList();
            });
        }).start();
    }

    private void deleteRecursive(File file) {
        if (file == null || !file.exists()) return;
        File[] children = file.listFiles();
        if (children != null) for (File child : children) deleteRecursive(child);
        file.delete();
    }

    // ---------- 导入入口 ----------

    private void pickFile() {
        Intent intent = new Intent(Intent.ACTION_OPEN_DOCUMENT);
        intent.addCategory(Intent.CATEGORY_OPENABLE);
        intent.setType("*/*");
        intent.putExtra(Intent.EXTRA_ALLOW_MULTIPLE, true);
        try {
            startActivityForResult(intent, REQ_PICK_FILE);
        } catch (Exception e) {
            toast("没有可用的文件选择器");
        }
    }

    private void pickTree() {
        Intent intent = new Intent(Intent.ACTION_OPEN_DOCUMENT_TREE);
        intent.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
        try {
            startActivityForResult(intent, REQ_PICK_TREE);
        } catch (Exception e) {
            toast("没有可用的目录选择器");
        }
    }

    @Override
    protected void onActivityResult(int requestCode, int resultCode, Intent data) {
        super.onActivityResult(requestCode, resultCode, data);
        if (resultCode != RESULT_OK || data == null) return;
        if (requestCode == REQ_HK_FILE) {
            if (data.getData() != null) hkReadFile(data.getData());
        } else if (requestCode == REQ_PICK_FILE) {
            List<Uri> uris = new ArrayList<>();
            if (data.getClipData() != null) {
                for (int i = 0; i < data.getClipData().getItemCount(); i++) uris.add(data.getClipData().getItemAt(i).getUri());
            } else if (data.getData() != null) {
                uris.add(data.getData());
            }
            if (!uris.isEmpty()) readAndConfirm(uris);
        } else if (requestCode == REQ_PICK_TREE && data.getData() != null) {
            Uri treeUri = data.getData();
            toastShort("正在扫描目录…");
            new Thread(() -> {
                List<Uri> uris = new ArrayList<>();
                try {
                    String rootId = DocumentsContract.getTreeDocumentId(treeUri);
                    scanTree(treeUri, rootId, 0, uris);
                } catch (Exception ignored) {
                }
                runOnUiThread(() -> {
                    if (uris.isEmpty()) toast("目录里没找到 .py/.js/.html 文件");
                    else readAndConfirm(uris);
                });
            }).start();
        }
    }

    private static boolean isSourceFile(String name) {
        String n = name == null ? "" : name.toLowerCase(Locale.ROOT);
        return n.endsWith(".py") || n.endsWith(".js") || n.endsWith(".html") || n.endsWith(".htm");
    }

    /** 递归扫目录树全部 .py/.js/.html，上限 2000 个、深度 8。 */
    private void scanTree(Uri treeUri, String parentId, int depth, List<Uri> out) {
        if (depth > MAX_TREE_DEPTH || out.size() >= MAX_TREE_FILES) return;
        Uri childrenUri = DocumentsContract.buildChildDocumentsUriUsingTree(treeUri, parentId);
        String[] columns = {DocumentsContract.Document.COLUMN_DOCUMENT_ID,
                DocumentsContract.Document.COLUMN_DISPLAY_NAME,
                DocumentsContract.Document.COLUMN_MIME_TYPE};
        try (Cursor cursor = getContentResolver().query(childrenUri, columns, null, null, null)) {
            if (cursor == null) return;
            while (cursor.moveToNext() && out.size() < MAX_TREE_FILES) {
                String docId = cursor.getString(0);
                String name = cursor.getString(1);
                String mime = cursor.getString(2);
                if (docId == null) continue;
                if (DocumentsContract.Document.MIME_TYPE_DIR.equals(mime)) {
                    scanTree(treeUri, docId, depth + 1, out);
                } else if (name != null && isSourceFile(name)) {
                    out.add(DocumentsContract.buildDocumentUriUsingTree(treeUri, docId));
                }
            }
        } catch (Exception ignored) {
        }
    }

    /**
     * 第七十三刀：应用页只认一次性令牌。外部原始单只进中转页，
     * 系统重投旧单带历史标志直接忽略；漏网的外部单转交中转页，
     * 不在本页直接处理，避免任务原始单复活弹窗。
     */
    private void handleIncoming(Intent intent) {
        if (intent == null) return;
        String tokenId = intent.getStringExtra(TyImportTokenStore.EXTRA_TOKEN);
        String error = intent.getStringExtra(TyImportTokenStore.EXTRA_ERROR);
        String action = intent.getAction();
        intent.removeExtra(TyImportTokenStore.EXTRA_TOKEN);
        intent.removeExtra(TyImportTokenStore.EXTRA_ERROR);
        setIntent(new Intent());
        if (!TextUtils.isEmpty(tokenId)) {
            TyImportTokenStore.Record record = TyImportTokenStore.load(this, tokenId);
            if (record == null || !"pending".equals(record.state)) return;
            if (!TextUtils.isEmpty(error)) toast(error);
            processToken(record);
            return;
        }
        if (action == null) return;
        if ((intent.getFlags() & Intent.FLAG_ACTIVITY_LAUNCHED_FROM_HISTORY) != 0) return;
        if (Intent.ACTION_VIEW.equals(action) || Intent.ACTION_SEND.equals(action)
                || Intent.ACTION_SEND_MULTIPLE.equals(action)) {
            Intent relay = new Intent(intent);
            relay.setClass(this, TyImportActivity.class);
            relay.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
            startActivity(relay);
        }
    }

    private void processToken(TyImportTokenStore.Record record) {
        if (record == null || !"pending".equals(record.state)) return;
        if (record.id.equals(activeTokenId) && importDialog != null && importDialog.isShowing()) return;
        activeTokenId = record.id;
        if (!TextUtils.isEmpty(record.error)) toast(record.error);
        if ("text".equals(record.kind)) {
            String text = record.text == null ? "" : record.text.trim();
            String link = singleHttpLink(text);
            if (link != null) {
                List<String> links = new ArrayList<>();
                links.add(link);
                startNetworkImport(links, record.id);
                return;
            }
            String inner = extractSourceName(text, "py");
            List<Pending> list = single(inner.isEmpty() ? "分享导入" : inner, text, "分享文本");
            list.get(0).noSpider = !text.contains("class Spider");
            confirmImport(list, null, false, record.id);
            return;
        }
        List<Uri> uris = new ArrayList<>();
        List<String> names = new ArrayList<>();
        for (TyImportTokenStore.Item item : record.items) {
            File file = new File(item.path);
            if (file.isFile()) {
                uris.add(Uri.fromFile(file));
                names.add(item.name);
            }
        }
        if (uris.isEmpty()) {
            decideToken(record.id);
            toast("导入失败：暂存文件不存在，请重新打开或分享");
            return;
        }
        readAndConfirm(uris, names, record.id);
    }

    /** 分享文本正好是一条 http(s) 链接才转网络导入，识别不了仍按源码文本。 */
    private String singleHttpLink(String text) {
        if (TextUtils.isEmpty(text) || text.contains(" ") || text.contains("\n")) return null;
        String value = text.trim();
        if (!value.startsWith("http://") && !value.startsWith("https://")) return null;
        return value;
    }

    private void decideToken(String tokenId) {
        if (TextUtils.isEmpty(tokenId)) return;
        TyImportTokenStore.markDecided(this, tokenId);
        if (tokenId.equals(activeTokenId)) activeTokenId = null;
    }

    private boolean tokenAlive(String tokenId) {
        return TextUtils.isEmpty(tokenId) || TyImportTokenStore.isPending(this, tokenId);
    }

    private List<Pending> single(String name, String code, String source) {
        List<Pending> list = new ArrayList<>();
        list.add(new Pending(name, code, source));
        return list;
    }

    private void readAndConfirm(List<Uri> uris) {
        readAndConfirm(uris, null, null);
    }

    private void readAndConfirm(List<Uri> uris, List<String> stagedNames, String tokenId) {
        new Thread(() -> {
            List<Pending> pendings = new ArrayList<>();
            int[] skipped = {0};
            boolean[] fromJson = {false};
            String[] readError = {null};
            for (int uriIndex = 0; uriIndex < uris.size(); uriIndex++) {
                Uri uri = uris.get(uriIndex);
                try {
                    String name = stagedNames != null && uriIndex < stagedNames.size()
                            && !TextUtils.isEmpty(stagedNames.get(uriIndex))
                            ? stagedNames.get(uriIndex) : displayName(uri);
                    if (name.toLowerCase(Locale.ROOT).endsWith(".json")) {
                        // 本地 json 抽源：相对路径拼不出服务器地址的源不可选，写直链的才可选。
                        String jsonText = readAllText(uri);
                        if (!TextUtils.isEmpty(jsonText)) {
                            parseJsonSources(jsonText, null, "", pendings, skipped);
                            fromJson[0] = true;
                        }
                        continue;
                    }
                    if (name.contains(".") && !isSourceFile(name)) continue;
                    // 只读文件头定名称、流式扫 class Spider，源码不全堆内存：
                    // 几百个源批量导入也只攒名称/类型/Uri 等小信息，保存时逐个流式拷贝，
                    // 清单最后只写一次，提速且不爆内存。
                    String[] headAndSpider = readHeadAndScan(uri);
                    if (TextUtils.isEmpty(headAndSpider[0].trim())) {
                        if (readError[0] == null) readError[0] = "文件是空的";
                        continue;
                    }
                    String type = typeOfFile(name);
                    Pending pending = new Pending(resolveName(stripExt(name), headAndSpider[0], type), "", name, type);
                    pending.uri = uri;
                    pending.noSpider = "py".equals(type) && !"1".equals(headAndSpider[1]);
                    pendings.add(pending);
                } catch (Exception e) {
                    // 第七十一刀：读失败不再静默吞，原因带回界面提示。
                    if (readError[0] == null) readError[0] = e.getMessage() == null ? e.getClass().getSimpleName() : e.getMessage();
                }
            }
            String note = skipped[0] > 0 ? "跳过 csp_ jar 站/drpy js 等不支持的源 " + skipped[0] + " 个（csp_cfty 已抽 html，在线 js 只认 cat）" : null;
            runOnUiThread(() -> {
                if (isFinishing() || isDestroyed() || !tokenAlive(tokenId)) return;
                if (pendings.isEmpty()) {
                    decideToken(tokenId);
                    toast(fromJson[0] ? "json 里没抽到 py/js/html/采集站/csp_cfty 网页站源"
                            : "没读到文件内容" + (readError[0] == null ? "" : "：" + readError[0]));
                } else confirmImport(pendings, note, fromJson[0], tokenId);
            });
        }).start();
    }

    private String readAllText(Uri uri) throws Exception {
        try (InputStream in = getContentResolver().openInputStream(uri);
             ByteArrayOutputStream out = new ByteArrayOutputStream()) {
            if (in == null) return "";
            byte[] buf = new byte[8192];
            int n;
            while ((n = in.read(buf)) > 0) {
                out.write(buf, 0, n);
                if (out.size() > 5 * 1024 * 1024) throw new Exception("json 超过 5MB");
            }
            return out.toString(StandardCharsets.UTF_8.name());
        }
    }

    /**
     * json 抽源：py/js/html（按 api 后缀）、采集站（type 1）、
     * csp_cfty 网页站（ext 就是网页地址，壳子自带 WebHome 不用 jar，抽成 html 源）。
     * 其它 csp_ jar 站第七十刀起跳过不抽并报数。
     * 相对路径按 json 地址目录拼；baseUrl 为空（本地 json）时相对路径拼不出，
     * 该源进勾选清单但不可选，api 带完整直链的 py/js/html 照常可抽。
     * 在线 js 只认 cat：drpy js 跳过计数（本地 js 不走这里、不筛）。
     * 抽出的源勾选后可选在线引用或单线程下载导入，记来源 json+原站 key 供全字段对比。
     */
    private void parseJsonSources(String jsonText, String baseUrl, String configSourceUrl,
                                  List<Pending> out, int[] skipped) throws Exception {
        JSONObject root = new JSONObject(cleanConfigText(jsonText));
        JSONArray sites = root.optJSONArray("sites");
        if (sites == null) throw new Exception("json 里没有 sites 站源列表");
        String topSpider = root.optString("spider").trim();
        // 来源顶层环境原样保存（spider 相对路径拼好），点开时按命名空间作用域应用，
        // 不污染用户当前点播配置；headers/rules/doh/parses/ads 都在内。
        JSONObject sourceEnv = new JSONObject();
        for (String field : new String[]{"spider", "headers", "proxy", "rules", "hlsRules",
                "groupRules", "doh", "flags", "hosts", "ads", "parses"}) {
            if (!root.has(field) || JSONObject.NULL.equals(root.opt(field))) continue;
            if ("spider".equals(field)) {
                String resolvedSpider = resolveJarField(topSpider, baseUrl);
                sourceEnv.put(field, resolvedSpider == null ? topSpider : resolvedSpider);
            } else {
                sourceEnv.put(field, root.opt(field));
            }
        }
        String sourceId = !TextUtils.isEmpty(configSourceUrl)
                ? "src-" + sha256(configSourceUrl.trim().getBytes(StandardCharsets.UTF_8)).substring(0, 16)
                : "local-" + sha256(jsonText.getBytes(StandardCharsets.UTF_8)).substring(0, 16);
        for (int i = 0; i < sites.length(); i++) {
            JSONObject obj = sites.optJSONObject(i);
            if (obj == null) continue;
            String api = obj.optString("api").trim();
            String key = obj.optString("key").trim();
            String name = obj.optString("name").trim();
            int siteType = obj.optInt("type", 3);
            Object extObj = obj.opt("ext");
            String extText = extObj instanceof JSONObject || extObj instanceof JSONArray ? extObj.toString()
                    : extObj == null || JSONObject.NULL.equals(extObj) ? "" : String.valueOf(extObj).trim();
            // csp_cfty 例外不跳：ext 是网页地址（相对路径/完整网址、无后缀都算），
            // 抽成 html 在线引用（type=html、url=ext 拼好的直链，防重按直链）。
            boolean cfty = "csp_cfty".equalsIgnoreCase(api);
            if (api.isEmpty() || (api.startsWith("csp_") && !cfty)) {
                // csp_ jar 站不再抽取，跳过报数。
                skipped[0]++;
                continue;
            }
            String type;
            String sourceUrl = api;
            if (cfty) {
                if (extText.isEmpty() || extText.startsWith("{") || extText.startsWith("[")) {
                    skipped[0]++;
                    continue;
                }
                type = "html";
                sourceUrl = extText;
            } else if (siteType == 1) {
                type = "caiji";
            } else {
                String path = api;
                int q = path.indexOf('?');
                if (q >= 0) path = path.substring(0, q);
                String lower = path.toLowerCase(Locale.ROOT);
                if (lower.endsWith(".py")) type = "py";
                else if (lower.endsWith(".js")) type = "js";
                else if (lower.endsWith(".html") || lower.endsWith(".htm")) type = "html";
                else {
                    skipped[0]++;
                    continue;
                }
                // 在线 js 只认 cat：drpy js 带外挂库（dependence / drpy 引擎）壳子跑不了，跳过报数。
                if ("js".equals(type) && isDrpyJs(obj, api, extText)) {
                    skipped[0]++;
                    continue;
                }
            }
            String resolved = resolveApiUrl(sourceUrl, baseUrl);
            if (TextUtils.isEmpty(name)) name = TextUtils.isEmpty(key) ? stripExt(fileNameOfUrl(resolved == null ? sourceUrl : resolved)) : key;
            Pending pending = new Pending(name, "", resolved == null ? sourceUrl : resolved, type);
            pending.key = TextUtils.isEmpty(key) ? null : key;
            if (!cfty) {
                // cfty 的 ext 已用作 html 直链，不再塞 pending.ext，免 WebHome 把网址当 ext 参数。
                if (extObj instanceof JSONObject || extObj instanceof JSONArray) pending.ext = extObj.toString();
                else if (extObj != null && !JSONObject.NULL.equals(extObj)) pending.ext = extText;
                // ext 里的相对路径同样按 json 基准拼（对象型 ext 原样保留，壳子自行解析）。
                if (!TextUtils.isEmpty(pending.ext) && !pending.ext.startsWith("{") && !pending.ext.startsWith("[")) {
                    String resolvedExt = resolveApiUrl(pending.ext, baseUrl);
                    if (resolvedExt != null) pending.ext = resolvedExt;
                }
            }
            pending.playUrl = obj.optString("playUrl");
            if (!TextUtils.isEmpty(pending.playUrl)) {
                String resolvedPlay = resolveApiUrl(pending.playUrl, baseUrl);
                if (resolvedPlay != null) pending.playUrl = resolvedPlay;
            }
            // 全类型都记来源 json + 原站 key + 原站完整配置 + 来源环境：
            // 手动刷新全字段比对、点开原样构造 Site 都靠它，用户改的源名/内部 key 不被覆盖。
            pending.jsonUrl = configSourceUrl == null ? "" : configSourceUrl;
            pending.siteKey = key;
            pending.sourceId = sourceId;
            pending.sourceEnv = copyJson(sourceEnv);
            JSONObject siteConfig = copyJson(obj);
            if (siteConfig != null) {
                // 原站字段全保留，只把相对路径换成拼好的地址，点开构造不再猜基准。
                if (resolved != null && !"html".equals(type)) {
                    siteConfig.put("api", resolved);
                }
                if (!cfty && pending.ext != null && !(extObj instanceof JSONObject) && !(extObj instanceof JSONArray)) siteConfig.put("ext", pending.ext);
                if (!TextUtils.isEmpty(pending.playUrl)) siteConfig.put("playUrl", pending.playUrl);
                pending.siteConfig = siteConfig;
            }
            if (resolved == null) {
                pending.selectable = false;
                pending.note = "相对路径无服务器地址，不可选";
            } else if ("caiji".equals(type)) {
                pending.api = resolved;
            } else {
                pending.url = resolved;
            }
            out.add(pending);
        }
    }

    /**
     * drpy js 判定（仅 json 抽源的在线 js）：dependence 外挂库字段非空，
     * 或 api/ext 含 drpy 字样（api 是 drpy 引擎、ext 指向 drpy 库等）。
     * cat js 直链即脚本、无外挂库，放行。
     */
    private static boolean isDrpyJs(JSONObject obj, String api, String extText) {
        if (hasDependence(obj.opt("dependence"))) return true;
        return api.toLowerCase(Locale.ROOT).contains("drpy")
                || (!TextUtils.isEmpty(extText) && extText.toLowerCase(Locale.ROOT).contains("drpy"));
    }

    /** dependence 非空判定：字符串/数组/对象三种写法都认，空串、[]、{}、null 不算。 */
    private static boolean hasDependence(Object dependence) {
        if (dependence == null || JSONObject.NULL.equals(dependence)) return false;
        if (dependence instanceof JSONArray) return ((JSONArray) dependence).length() > 0;
        if (dependence instanceof JSONObject) return ((JSONObject) dependence).length() > 0;
        String text = String.valueOf(dependence).trim();
        return !text.isEmpty() && !"[]".equals(text) && !"{}".equals(text) && !"null".equalsIgnoreCase(text);
    }

    /** api 是直链原样用；相对路径按 json 地址目录拼；本地 json 无基准返回 null。 */
    private static String resolveApiUrl(String api, String baseUrl) {
        String value = api == null ? "" : api.trim();
        if (value.startsWith("http://") || value.startsWith("https://")) return normalizeHttpUrl(value);
        if (TextUtils.isEmpty(baseUrl)) return null;
        try {
            return normalizeHttpUrl(new URL(new URL(normalizeHttpUrl(baseUrl)), value).toString());
        } catch (Exception e) {
            return null;
        }
    }

    /** jar 字段格式 地址;md5;校验值：只拼地址段的相对路径，md5 段原样保留。拼不出返回 null。 */
    private static String resolveJarField(String jarField, String baseUrl) {
        if (TextUtils.isEmpty(jarField)) return null;
        String[] parts = jarField.split(";", -1);
        String resolved = resolveApiUrl(parts[0].trim(), baseUrl);
        if (resolved == null) return null;
        parts[0] = resolved;
        return String.join(";", parts);
    }

    /** 流式读文件：只留前 8KB 文件头（定名称够用），同时扫有没有 class Spider，不把全文堆内存。 */
    private String[] readHeadAndScan(Uri uri) throws Exception {
        StringBuilder head = new StringBuilder();
        boolean hasSpider = false;
        String tail = "";
        try (InputStream in = getContentResolver().openInputStream(uri)) {
            if (in == null) return new String[]{"", "0"};
            byte[] buf = new byte[8192];
            int n;
            while ((n = in.read(buf)) > 0) {
                String chunk = new String(buf, 0, n, StandardCharsets.UTF_8);
                if (head.length() < 8192) head.append(chunk, 0, Math.min(chunk.length(), 8192 - head.length()));
                if (!hasSpider && (tail + chunk).contains("class Spider")) hasSpider = true;
                tail = chunk.length() > 16 ? chunk.substring(chunk.length() - 16) : chunk;
            }
        }
        return new String[]{head.toString(), hasSpider ? "1" : "0"};
    }

    /** 保存时把来源文件流式拷贝到本地源目录，不把源码全文读进内存。 */
    private boolean copyUriTo(Uri uri, File target) {
        try {
            File parent = target.getParentFile();
            if (parent != null && !parent.exists()) parent.mkdirs();
            try (InputStream in = getContentResolver().openInputStream(uri);
                 OutputStream out = new FileOutputStream(target)) {
                if (in == null) return false;
                byte[] buf = new byte[8192];
                int n;
                while ((n = in.read(buf)) > 0) out.write(buf, 0, n);
            }
            return target.isFile() && target.length() > 0;
        } catch (Exception e) {
            return false;
        }
    }

    private String displayName(Uri uri) {
        String name = null;
        try (Cursor cursor = getContentResolver().query(uri, null, null, null, null)) {
            if (cursor != null && cursor.moveToFirst()) {
                int idx = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME);
                if (idx >= 0) name = cursor.getString(idx);
            }
        } catch (Exception ignored) {
        }
        if (TextUtils.isEmpty(name)) name = uri.getLastPathSegment();
        if (!TextUtils.isEmpty(name)) {
            int slash = name.lastIndexOf('/');
            if (slash >= 0) name = name.substring(slash + 1);
        }
        return TextUtils.isEmpty(name) ? "本地源" : name;
    }

    private String stripExt(String name) {
        String n = name == null ? "本地源" : name.trim();
        int slash = Math.max(n.lastIndexOf('/'), n.lastIndexOf('\\'));
        if (slash >= 0) n = n.substring(slash + 1);
        String lower = n.toLowerCase(Locale.ROOT);
        if (lower.endsWith(".py") || lower.endsWith(".js")) n = n.substring(0, n.length() - 3);
        else if (lower.endsWith(".html")) n = n.substring(0, n.length() - 5);
        else if (lower.endsWith(".htm")) n = n.substring(0, n.length() - 4);
        return n.isEmpty() ? "本地源" : n;
    }

    /**
     * 文件名是正常名字（如微信真打开传的原文件名）就用文件名，不改；
     * 只有哈希码/临时名（微信分享转存生成）才读源自带名顶掉，读不到保留原名。
     * 导入窗里名称仍可改。
     */
    private static String resolveName(String fileName, String code, String type) {
        if (!isHashName(fileName)) return fileName;
        String inner = extractSourceName(code, type);
        return TextUtils.isEmpty(inner) ? fileName : inner;
    }

    /**
     * 哈希码/临时名判断：长十六进制、UUID、微信 mmexport/wx_ 临时名，
     * 以及微信分享转存的「哈希_数字尾巴」类（如 a1b2c3..._1699999999）。
     * 正常中文名、短英文名、带下划线的正常英文名（无长数字/十六进制段）不算。
     */
    private static boolean isHashName(String name) {
        if (TextUtils.isEmpty(name)) return true;
        String n = name.trim();
        if (n.matches("(?i)[0-9a-f]{16,}")) return true;
        if (n.matches("(?i)[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}")) return true;
        if (n.matches("(?i)(mmexport|wx_camera|wxfile|microMsg)[_\\-]?\\d+")) return true;
        // 哈希段 + 下划线/连字符 + 数字或哈希尾巴（微信分享转存常见格式）
        if (n.matches("(?i)[0-9a-f]{12,}[_\\-]\\d+")) return true;
        if (n.matches("(?i)[0-9a-f]{8,}([_\\-][0-9a-f]{4,})+")) return true;
        if (n.matches("(?i)[0-9a-z]{16,}[_\\-]\\d{6,}")) return true;
        // 长字母数字混合串（无中文、含数字、长度 24+）：转存临时名，不像人起的源名
        if (n.length() >= 24 && n.matches("[A-Za-z0-9_\\-]+") && n.matches(".*\\d.*") && n.matches(".*[A-Za-z].*")) return true;
        // 纯数字长串（时间戳类临时名）
        return n.matches("\\d{13,}");
    }

    /** 从源代码里读自带名：py 注释/getName、js rule title、html title。读不到返回空。 */
    private static String extractSourceName(String code, String type) {
        if (TextUtils.isEmpty(code)) return "";
        String head = code.length() > 8000 ? code.substring(0, 8000) : code;
        String[] patterns;
        if ("html".equals(type)) {
            patterns = new String[]{"(?is)<title[^>]*>\\s*([^<]{1,40}?)\\s*</title>"};
        } else if ("js".equals(type)) {
            patterns = new String[]{
                    "(?im)^\\s*//\\s*(?:名称|源名|name|title)\\s*[:：]\\s*(.+)$",
                    "(?i)\\btitle\\s*[:=]\\s*['\"]([^'\"]{1,40})['\"]",
                    "(?i)\\bname\\s*[:=]\\s*['\"]([^'\"]{1,40})['\"]"};
        } else {
            patterns = new String[]{
                    "(?im)^\\s*#\\s*(?:名称|源名|name|title)\\s*[:：]\\s*(.+)$",
                    "(?s)def\\s+getName\\s*\\([^)]*\\)\\s*:\\s*return\\s*['\"]([^'\"]{1,40})['\"]",
                    "(?im)^\\s*(?:self\\.)?name\\s*=\\s*['\"]([^'\"]{1,40})['\"]",
                    "(?im)^\\s*#\\s*([\\u4e00-\\u9fa5][\\u4e00-\\u9fa5A-Za-z0-9_\\-]{1,19})\\s*$",
                    "(?im)^\\s*#\\s*[^\\n]*?([\\u4e00-\\u9fa5]{2,12}(?:影视|视频|短剧|直播|音乐|源|站|网|库|圈|堂|帝|狐|猫))[^\\n]*$"};
        }
        for (String regex : patterns) {
            Matcher m = Pattern.compile(regex).matcher(head);
            if (m.find()) {
                String name = cleanSourceName(m.group(1));
                if (!name.isEmpty()) return name;
            }
        }
        return "";
    }

    private static String cleanSourceName(String raw) {
        if (raw == null) return "";
        String name = raw.trim().replaceAll("^[\"'“”‘’\\s]+|[\"'“”‘’\\s]+$", "");
        // 去掉注释尾巴与版本号尾巴
        name = name.replaceAll("[\\s\\-—|/]+(?:by\\s|作者|版本|version|v\\d).*$", "").trim();
        if (name.length() > 30) name = name.substring(0, 30).trim();
        if (name.isEmpty() || isHashName(name)) return "";
        if (name.contains("http") || name.contains("{") || name.contains("}")
                || name.contains(";") || name.contains("<") || name.contains(">")) return "";
        if (name.contains("仅供") || name.contains("版权") || name.contains("请勿") || name.contains("学习交流")) return "";
        return name;
    }

    // ---------- 网络导入 ----------

    /** 灰白小问号：点开看用法说明，弹窗深灰底白字，与页面黑底不撞色。 */
    private TextView helpMark(String title, String body) {
        TextView t = text("?", 12, FG2, true);
        t.setGravity(Gravity.CENTER);
        GradientDrawable d = new GradientDrawable();
        d.setShape(GradientDrawable.OVAL);
        d.setColor(CHIP_BG);
        d.setStroke(dp(1), STROKE);
        t.setBackground(d);
        applyRoundedOutline(t, 11);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(dp(22), dp(22));
        lp.leftMargin = dp(8);
        t.setLayoutParams(lp);
        t.setOnClickListener(v -> showInfoDialog(title, body));
        return t;
    }

    private void showInfoDialog(String title, String body) {
        final AlertDialog[] holder = new AlertDialog[1];
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        Button ok = button("知道了", v -> {
            if (holder[0] != null) holder[0].dismiss();
        });
        row.addView(ok, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(48)));
        holder[0] = showBox(title, text(body, 14, FG, false), row);
    }

    /** 网络导入：粘贴直链/json/域名型接口地址，解析勾选后选在线引用或下载导入。 */
    private void networkDialog() {
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        EditText linkInput = input("粘贴 .py/.js/.html 直链、json 接口或域名型接口地址，一行一个可批量");
        linkInput.setMinLines(3);
        linkInput.setGravity(Gravity.TOP);
        // 限高：批量粘贴再多链接也不撑满弹窗，框内滚动，按钮固定可见。
        box.addView(linkInput, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(120)));

        final AlertDialog[] holder = new AlertDialog[1];
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        LinearLayout.LayoutParams rowLp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        rowLp.topMargin = dp(14);
        Button parse = button("解析并勾选", v -> {
            List<String> links = new ArrayList<>();
            for (String line : linkInput.getText().toString().split("\\s+")) {
                String link = line.trim();
                if (!link.isEmpty()) links.add(link);
            }
            if (links.isEmpty()) {
                toast("先粘贴直链或接口地址，一行一个");
                return;
            }
            if (holder[0] != null) holder[0].dismiss();
            startNetworkImport(links);
        });
        row.addView(parse, new LinearLayout.LayoutParams(0, dp(48), 1));
        row.addView(helpMark("网络导入说明",
                "粘贴 .py/.js/.html 直链、json 接口或域名型接口地址（一行一个可批量；域名/短链/跳转地址按内容识别接口配置），解析出源后勾选，底部选「在线引用」或「下载导入」。\n\n"
                        + "在线引用：只记地址与原站配置快照，点开用快照秒开不自动检查；源不能用了回应用页点「刷新」手动检查更新。断网或上游失效就用不了。\n"
                        + "下载导入：单线程逐个把 py/js/html 下到本地（采集记配置），间隔 2-3 秒随机防限流，后台进度可取消；断网能用，但不自动跟更新，上游变了标「有更新」，重新下载覆盖。\n"
                        + "限流：碰到接口限流（429/403）自动暂停并放慢到 5 秒续下，再碰停下报数，不硬撞封接口。\n"
                        + "只粘一条直链且已在线引用过，不再出勾选清单，直接打开已有源；已有的是下载版或粘多条时仍出清单，可选更新或转换。接口抽源含 py/js/html、采集站、csp_cfty 网页站，csp_ jar 站跳过不抽，混合接口一个清单带类型筛选；在线 js 只认 cat，drpy js 跳过。"));
        box.addView(row, rowLp);

        LinearLayout cancelRow = new LinearLayout(this);
        cancelRow.setOrientation(LinearLayout.HORIZONTAL);
        Button cancel = cancelButton(v -> {
            if (holder[0] != null) holder[0].dismiss();
        });
        cancelRow.addView(cancel, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(48)));
        holder[0] = showBox("网络导入", box, cancelRow);
    }

    /**
     * 网络导入：直链 + 接口抽源统一解析成勾选清单，勾选后底部选在线引用/下载导入。
     * .py/.js/.html 按直链源处理；其余 http(s) 地址（json、域名、短链、跳转、
     * 伪装后缀）拉取后按内容嗅探接口配置。源文件下载在勾选确认后单线程逐个下。
     */
    private void startNetworkImport(List<String> links) {
        startNetworkImport(links, null);
    }

    private void startNetworkImport(List<String> links, String tokenId) {
        List<String> sourceLinks = new ArrayList<>();
        List<String> configLinks = new ArrayList<>();
        List<String> failed = new ArrayList<>();
        for (String link : links) {
            String normalized = normalizeHttpUrl(link);
            boolean http = normalized.startsWith("http://") || normalized.startsWith("https://");
            String fileName = fileNameOfUrl(normalized);
            if (http && isSourceFile(fileName)) sourceLinks.add(normalized);
            else if (http && fileName.toLowerCase(Locale.ROOT).endsWith(".jar")) {
                failed.add(link + "（不支持 jar 源，接口里的 csp_ jar 站也不抽）");
            } else if (http) configLinks.add(normalized);
            else failed.add(link + "（不是 http/https 直链或接口地址）");
        }
        if (sourceLinks.isEmpty() && configLinks.isEmpty()) {
            decideToken(tokenId);
            toast("没有可用的链接：请粘贴 .py/.js/.html 直链或接口地址");
            return;
        }
        toast(configLinks.isEmpty() ? "正在整理…" : "正在拉取接口抽源…");
        new Thread(() -> {
            List<Pending> pendings = new ArrayList<>();
            int[] skipped = {0};
            for (String link : sourceLinks) pendings.add(onlinePending(link));
            for (String configLink : configLinks) {
                try {
                    String[] fetched = fetchConfig(configLink, 10000, 15000);
                    // 相对路径按最终配置地址拼；来源身份保留用户粘贴的入口地址，
                    // 上游以后换跳转目标，刷新/防重仍认同一个入口。
                    parseJsonSources(fetched[1], fetched[0], configLink, pendings, skipped);
                } catch (Exception e) {
                    synchronized (failed) {
                        failed.add(configLink + "（接口拉取/解析失败：" + e.getMessage() + "）");
                    }
                }
            }
            String note = skipped[0] > 0 ? "跳过 csp_ jar 站/drpy js 等不支持的源 " + skipped[0] + " 个（csp_cfty 已抽 html，在线 js 只认 cat）" : null;
            int total = pendings.size() + skipped[0] + failed.size();
            // 第七十三刀：单条重复在线引用跳过勾选清单直接打开；下载版/多源/带失败保留清单。
            LocalItem[] direct = {null};
            if (pendings.size() == 1 && pendings.get(0).selectable
                    && skipped[0] == 0 && failed.isEmpty()) {
                Pending only = pendings.get(0);
                synchronized (LOCK) {
                    try {
                        List<LocalItem> local = loadLocal();
                        String fp = pendingFingerprint(only);
                        LocalItem existing = fp.isEmpty() ? null : findByFingerprint(local, fp);
                        boolean fingerprintMatch = existing != null;
                        if (existing == null) existing = findByUrlOrApi(local, only);
                        if (existing != null && !existing.downloaded) {
                            if (fingerprintMatch && !TextUtils.isEmpty(only.siteKey)) {
                                // 接口抽单源：先全字段更新快照（源名/key 不动）再打开。
                                applyPendingFields(existing, only);
                                existing.hasUpdate = false;
                                saveLocal(local);
                            }
                            direct[0] = existing;
                        }
                    } catch (Exception ignored) {
                    }
                }
            }
            runOnUiThread(() -> {
                if (!tokenAlive(tokenId)) return;
                if (direct[0] != null) {
                    decideToken(tokenId);
                    toastShort("已存在，正在打开「" + direct[0].name + "」");
                    useLocalQuiet(direct[0]);
                    return;
                }
                if (pendings.isEmpty()) {
                    decideToken(tokenId);
                    String msg = "没抽到可导入的源" + (note == null ? "" : "，" + note);
                    toast(msg);
                    if (!failed.isEmpty()) {
                        StringBuilder body = new StringBuilder(msg);
                        body.append("\n\n失败的链接：\n");
                        for (String f : failed) body.append("· ").append(f).append("\n");
                        showInfoDialog("导入结果", body.toString());
                    }
                    return;
                }
                showChecklist(pendings, note, true, tokenId,
                        (selected, download) -> importSelected(selected, download,
                                total - (pendings.size() - selected.size()), failed, note));
            });
        }).start();
    }

    private Pending onlinePending(String link) {
        String fileName = fileNameOfUrl(link);
        String name = stripExt(fileName);
        if (name.isEmpty() || isHashName(name) || "本地源".equals(name)) name = "在线源";
        Pending pending = new Pending(name, "", link, typeOfFile(fileName));
        pending.url = link;
        pending.downloadLink = link;
        return pending;
    }

    /**
     * 勾选确认后导入（网络直链/json 抽源共用）：
     * 在线引用只记地址全字段写清单；下载导入单线程逐个下文件存本地。
     * 与已有源同指纹的原地全字段对比更新（源名/key 保留），不新增重复行。
     */
    private void importSelected(List<Pending> selected, boolean download, int total,
                                List<String> failed, String note) {
        if (download) {
            startDownloadImport(selected, total, failed, note);
            return;
        }
        new Thread(() -> {
            int added = 0, updated = 0;
            synchronized (LOCK) {
                try {
                    List<LocalItem> local = loadLocal();
                    Map<String, LocalItem> byFingerprint = new LinkedHashMap<>();
                    for (LocalItem item : local) {
                        String fp = itemFingerprint(item);
                        if (!fp.isEmpty() && !byFingerprint.containsKey(fp)) byFingerprint.put(fp, item);
                    }
                    Set<String> used = usedKeys(local);
                    List<LocalItem> fresh = new ArrayList<>();
                    for (Pending pending : selected) {
                        String fp = pendingFingerprint(pending);
                        LocalItem existing = fp.isEmpty() ? null : byFingerprint.get(fp);
                        if (existing != null) {
                            applyPendingFields(existing, pending);
                            existing.downloaded = false;
                            existing.hasUpdate = false;
                            updated++;
                            continue;
                        }
                        String base = !TextUtils.isEmpty(pending.key) ? pending.key
                                : "local_" + sanitize(pending.name);
                        String key = uniqueKey(base, used);
                        used.add(key);
                        LocalItem item = new LocalItem(key, pending.name, "", pending.type);
                        applyPendingFields(item, pending);
                        item.downloaded = false;
                        fresh.add(item);
                        if (!fp.isEmpty()) byFingerprint.put(fp, item);
                        added++;
                    }
                    local.addAll(0, fresh);
                    saveLocal(local);
                } catch (Exception e) {
                    runOnUiThread(() -> toast("导入失败：" + e.getMessage()));
                    return;
                }
            }
            int doneAdded = added, doneUpdated = updated;
            runOnUiThread(() -> {
                String msg = "共 " + total + " 个源，在线引用新增 " + doneAdded + " 个"
                        + (doneUpdated > 0 ? "，更新已有 " + doneUpdated + " 个" : "")
                        + (failed.isEmpty() ? "" : "，失败 " + failed.size() + " 个")
                        + (TextUtils.isEmpty(note) ? "" : "，" + note);
                toast(msg);
                refreshList();
                if (!failed.isEmpty() || !TextUtils.isEmpty(note)) {
                    StringBuilder body = new StringBuilder(msg);
                    if (!failed.isEmpty()) {
                        body.append("\n\n失败的链接：\n");
                        for (String f : failed) body.append("· ").append(f).append("\n");
                    }
                    showInfoDialog("导入结果", body.toString());
                }
            });
        }).start();
    }

    private static String jarAddress(String jarField) {
        if (TextUtils.isEmpty(jarField)) return "";
        return jarField.split(";", -1)[0].trim();
    }

    private static String jarMd5(String jarField) {
        if (TextUtils.isEmpty(jarField)) return "";
        String[] parts = jarField.split(";", -1);
        for (int i = 0; i + 1 < parts.length; i++) {
            if ("md5".equalsIgnoreCase(parts[i].trim())) return parts[i + 1].trim().toLowerCase(Locale.ROOT);
        }
        return "";
    }

    private static String md5Hex(byte[] data) {
        try {
            byte[] digest = MessageDigest.getInstance("MD5").digest(data);
            StringBuilder sb = new StringBuilder();
            for (byte b : digest) sb.append(String.format(Locale.ROOT, "%02x", b));
            return sb.toString();
        } catch (Exception e) {
            return "";
        }
    }

    /** 可取消的等待：取消标志置位立刻醒。 */
    private static boolean sleepCancellable(long millis) {
        long end = System.currentTimeMillis() + millis;
        while (System.currentTimeMillis() < end) {
            if (downloadCancel.get()) return false;
            try {
                Thread.sleep(Math.min(200, Math.max(1, end - System.currentTimeMillis())));
            } catch (InterruptedException e) {
                return false;
            }
        }
        return !downloadCancel.get();
    }

    // ---------- 下载队列持久化（进程被杀/取消后可继续） ----------

    private static File downloadQueueFile() {
        return new File(localDir(), "download-queue.json");
    }

    private static JSONObject pendingToJson(Pending pending) throws Exception {
        JSONObject obj = new JSONObject();
        obj.put("name", nz(pending.name));
        obj.put("type", nz(pending.type));
        obj.put("url", nz(pending.url));
        obj.put("downloadLink", nz(pending.downloadLink));
        obj.put("api", nz(pending.api));
        obj.put("ext", nz(pending.ext));
        obj.put("playUrl", nz(pending.playUrl));
        obj.put("jar", nz(pending.jar));
        obj.put("jsonUrl", nz(pending.jsonUrl));
        obj.put("siteKey", nz(pending.siteKey));
        obj.put("key", nz(pending.key));
        obj.put("sourceId", nz(pending.sourceId));
        obj.put("fingerprint", nz(pending.fingerprint));
        obj.put("note", nz(pending.note));
        if (pending.siteConfig != null) obj.put("siteConfig", new JSONObject(pending.siteConfig.toString()));
        if (pending.sourceEnv != null) obj.put("sourceEnv", new JSONObject(pending.sourceEnv.toString()));
        return obj;
    }

    private static Pending pendingFromJson(JSONObject obj) {
        Pending pending = new Pending(obj.optString("name"), "", "", obj.optString("type", "py"));
        pending.url = emptyToNull(obj.optString("url"));
        pending.downloadLink = emptyToNull(obj.optString("downloadLink"));
        pending.api = emptyToNull(obj.optString("api"));
        pending.ext = emptyToNull(obj.optString("ext"));
        pending.playUrl = emptyToNull(obj.optString("playUrl"));
        pending.jar = emptyToNull(obj.optString("jar"));
        pending.jsonUrl = obj.optString("jsonUrl");
        pending.siteKey = obj.optString("siteKey");
        pending.key = emptyToNull(obj.optString("key"));
        pending.sourceId = emptyToNull(obj.optString("sourceId"));
        pending.fingerprint = emptyToNull(obj.optString("fingerprint"));
        pending.note = emptyToNull(obj.optString("note"));
        pending.siteConfig = obj.optJSONObject("siteConfig");
        pending.sourceEnv = obj.optJSONObject("sourceEnv");
        pending.selectable = true;
        return pending;
    }

    private static String emptyToNull(String value) {
        return TextUtils.isEmpty(value) ? null : value;
    }

    /** 下载队列原子写：开始下载时存整批，取消/限流停/失败保留，全部成功才清。 */
    private static void saveDownloadQueue(List<Pending> selected, int total, String note, int done) {
        try {
            JSONObject root = new JSONObject();
            root.put("version", 1);
            root.put("total", total);
            root.put("note", nz(note));
            root.put("done", done);
            JSONArray array = new JSONArray();
            for (Pending pending : selected) array.put(pendingToJson(pending));
            root.put("items", array);
            File target = downloadQueueFile();
            File tmp = new File(localDir(), "download-queue.json.tmp");
            Path.write(tmp, root.toString().getBytes(StandardCharsets.UTF_8));
            if (!tmp.renameTo(target)) {
                Path.write(target, root.toString().getBytes(StandardCharsets.UTF_8));
                tmp.delete();
            }
        } catch (Exception ignored) {
        }
    }

    private static void clearDownloadQueue() {
        try {
            downloadQueueFile().delete();
        } catch (Exception ignored) {
        }
    }

    private static class DownloadQueue {
        List<Pending> items = new ArrayList<>();
        int total;
        int done;
        String note = "";
    }

    private static DownloadQueue loadDownloadQueue() {
        try {
            File file = downloadQueueFile();
            if (!file.isFile()) return null;
            JSONObject root = new JSONObject(Path.read(file));
            JSONArray array = root.optJSONArray("items");
            if (array == null || array.length() == 0) return null;
            DownloadQueue queue = new DownloadQueue();
            queue.total = root.optInt("total", array.length());
            queue.done = root.optInt("done", 0);
            queue.note = root.optString("note");
            for (int i = 0; i < array.length(); i++) {
                JSONObject obj = array.optJSONObject(i);
                if (obj != null) queue.items.add(pendingFromJson(obj));
            }
            return queue.items.isEmpty() ? null : queue;
        } catch (Exception e) {
            return null;
        }
    }

    private void continueDownloadQueue() {
        DownloadQueue queue = loadDownloadQueue();
        if (queue == null) {
            renderDownloadBar();
            toast("没有未完成的下载");
            return;
        }
        // 继续只补未完成：已下好且无变化的在下载线程里跳过，半截的源重下该源。
        startDownloadImport(queue.items, queue.total, new ArrayList<>(), queue.note);
    }

    /** 当前页面渲染下载条：运行中显进度+取消；有未完成队列显继续/放弃；都没有隐藏。 */
    private void renderDownloadBar() {
        if (downloadBar == null || isDestroyed()) return;
        if (downloadRunning.get()) {
            downloadBar.setVisibility(View.VISIBLE);
            if (downloadText != null) downloadText.setText(downloadStatus);
            if (downloadActionBtn != null) downloadActionBtn.setText("取消下载");
            if (downloadSecondBtn != null) downloadSecondBtn.setVisibility(View.GONE);
            if (downloadProgress != null) {
                downloadProgress.setVisibility(View.VISIBLE);
                downloadProgress.setMax(Math.max(1, downloadTotal));
                downloadProgress.setProgress(downloadDone);
            }
            return;
        }
        DownloadQueue queue = loadDownloadQueue();
        if (queue != null) {
            downloadBar.setVisibility(View.VISIBLE);
            if (downloadText != null) {
                downloadText.setText("有未完成的下载导入（共 " + queue.items.size() + " 个），继续只补未完成");
            }
            if (downloadActionBtn != null) downloadActionBtn.setText("继续下载");
            if (downloadSecondBtn != null) downloadSecondBtn.setVisibility(View.VISIBLE);
            if (downloadProgress != null) {
                downloadProgress.setVisibility(View.VISIBLE);
                downloadProgress.setMax(Math.max(1, queue.items.size()));
                downloadProgress.setProgress(Math.min(queue.done, queue.items.size()));
            }
            return;
        }
        downloadBar.setVisibility(View.GONE);
    }

    /** 进度只发给当前活着的页面；页面不在时只靠通知栏，完成提示存着下次进页再弹。 */
    private static void updateDownloadUi() {
        TyAppActivity active = activeActivity();
        if (active == null) return;
        active.runOnUiThread(() -> {
            active.renderDownloadBar();
            if (downloadRunning.get() && TextUtils.isEmpty(active.searchQuery())
                    && !active.selectMode) {
                active.refreshList();
            }
        });
    }

    private String searchQuery() {
        return searchInput == null ? "" : searchInput.getText().toString().trim();
    }

    private static void notifyDownload(String title, String text, boolean ongoing) {
        try {
            Context context = appContext;
            TyAppActivity active = activeActivity();
            if (context == null && active != null) context = active.getApplicationContext();
            if (context == null) return;
            NotificationManager manager = (NotificationManager) context.getSystemService(Context.NOTIFICATION_SERVICE);
            if (manager == null) return;
            if (Build.VERSION.SDK_INT >= 26) {
                manager.createNotificationChannel(new NotificationChannel(
                        "ty_download", "源下载导入", NotificationManager.IMPORTANCE_LOW));
            }
            Intent intent = new Intent(context, TyAppActivity.class);
            intent.addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP | Intent.FLAG_ACTIVITY_SINGLE_TOP);
            PendingIntent pending = PendingIntent.getActivity(context, 4203, intent,
                    PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
            Notification.Builder builder = Build.VERSION.SDK_INT >= 26
                    ? new Notification.Builder(context, "ty_download")
                    : new Notification.Builder(context);
            builder.setSmallIcon(android.R.drawable.stat_sys_download)
                    .setContentTitle(title)
                    .setContentText(text)
                    .setContentIntent(pending)
                    .setOngoing(ongoing)
                    .setAutoCancel(!ongoing);
            if (ongoing) builder.setProgress(Math.max(1, downloadTotal), downloadDone, false);
            manager.notify(4203, builder.build());
        } catch (Exception ignored) {
        }
    }

    /**
     * 单线程下载导入：逐个下 py/js/html（采集记配置），间隔 2-3 秒随机装正常拉取；
     * 429/403 判定限流先暂停 20 秒、续下间隔改 5 秒，再碰停下报数。
     * 后台进度（应用页顶部+通知栏）可取消：已下完的逐个原子写入清单，半截文件丢弃。
     */
    private void startDownloadImport(List<Pending> selected, int total,
                                     List<String> failed, String note) {
        if (!downloadRunning.compareAndSet(false, true)) {
            toast("已有下载在进行，等它下完或先取消");
            return;
        }
        downloadCancel.set(false);
        downloadDone = 0;
        downloadTotal = selected.size();
        downloadStatus = "准备下载 " + selected.size() + " 个源…";
        saveDownloadQueue(selected, total, note, 0);
        updateDownloadUi();
        notifyDownload("下载导入源", downloadStatus, true);
        new Thread(() -> {
            int added = 0, updated = 0, unchanged = 0, skipped = 0;
            boolean rateLimitedStop = false;
            boolean cancelled = false;
            long intervalBase = 2000;
            boolean rateLimitSeen = false;
            Map<String, String> downloadedJars = new LinkedHashMap<>();
            Random random = new Random();
            boolean firstFetch = true;
            for (int index = 0; index < selected.size(); index++) {
                Pending pending = selected.get(index);
                // 旧队列里残留的 jar 待下载项直接跳过，不再下载 jar。
                if ("jar".equals(pending.type)) {
                    skipped++;
                    downloadDone = index + 1;
                    continue;
                }
                if (downloadCancel.get()) {
                    cancelled = true;
                    skipped += selected.size() - index;
                    break;
                }
                downloadDone = index;
                downloadStatus = "下载中 " + (index + 1) + "/" + selected.size() + "：" + pending.name;
                updateDownloadUi();
                notifyDownload("下载导入源", downloadStatus, true);
                boolean needsFetch = !"caiji".equals(pending.type)
                        && !("jar".equals(pending.type) && downloadedJars.containsKey(jarAddress(pending.jar) + "|" + jarMd5(pending.jar)));
                // 已有源且字段没变、本地文件还在：不用重新下，算无变化。
                LocalItem existingSnapshot;
                synchronized (LOCK) {
                    existingSnapshot = findByFingerprint(loadLocal(), pendingFingerprint(pending));
                }
                if (existingSnapshot != null && existingSnapshot.downloaded
                        && fieldsEqual(existingSnapshot, pending)
                        && localFileExists(existingSnapshot)) {
                    unchanged++;
                    downloadDone = index + 1;
                    continue;
                }
                if (needsFetch && !firstFetch) {
                    long wait = intervalBase + random.nextInt(1000);
                    if (!sleepCancellable(wait)) {
                        cancelled = true;
                        skipped += selected.size() - index;
                        break;
                    }
                }
                boolean done = false;
                boolean retriedAfterLimit = false;
                while (!done) {
                    try {
                        int result = downloadOne(pending, downloadedJars);
                        if (result == 1) added++;
                        else if (result == 2) updated++;
                        else unchanged++;
                        done = true;
                        if (needsFetch) firstFetch = false;
                    } catch (CancelledException e) {
                        cancelled = true;
                        skipped += selected.size() - index;
                        done = true;
                    } catch (RateLimitException e) {
                        if (rateLimitSeen || retriedAfterLimit) {
                            rateLimitedStop = true;
                            skipped += selected.size() - index;
                            synchronized (failed) {
                                failed.add(pending.name + "（" + e.getMessage() + "，已停下，稍后再下）");
                            }
                            done = true;
                        } else {
                            rateLimitSeen = true;
                            retriedAfterLimit = true;
                            intervalBase = 5000;
                            downloadStatus = "接口限流，暂停等待后放慢续下…";
                            updateDownloadUi();
                            notifyDownload("下载导入源", downloadStatus, true);
                            if (!sleepCancellable(20000)) {
                                cancelled = true;
                                skipped += selected.size() - index;
                                done = true;
                            }
                        }
                    } catch (Exception e) {
                        synchronized (failed) {
                            failed.add(pending.name + "（" + e.getMessage() + "）");
                        }
                        done = true;
                        if (needsFetch) firstFetch = false;
                    }
                }
                downloadDone = index + 1;
                saveDownloadQueue(selected, total, note, downloadDone);
                updateDownloadUi();
                if (cancelled || rateLimitedStop) break;
            }
            downloadRunning.set(false);
            downloadStatus = "";
            // 全部成功（含无变化跳过）清队列；取消/限流停/有失败保留队列，进应用页可继续。
            if (!cancelled && !rateLimitedStop && failed.isEmpty()) clearDownloadQueue();
            else saveDownloadQueue(selected, total, note, downloadDone);
            String msg = "共 " + total + " 个源，下载新增 " + added + " 个"
                    + (updated > 0 ? "，更新已有 " + updated + " 个" : "")
                    + (unchanged > 0 ? "，无变化 " + unchanged + " 个" : "")
                    + (failed.isEmpty() ? "" : "，失败 " + failed.size() + " 个")
                    + (skipped > 0 ? "，未下载 " + skipped + " 个" : "")
                    + (cancelled ? "（已取消，已下的已进列表）" : "")
                    + (rateLimitedStop ? "（接口限流已停下，稍后再下）" : "")
                    + (TextUtils.isEmpty(note) ? "" : "，" + note);
            boolean limited = rateLimitedStop;
            updateDownloadUi();
            notifyDownload("下载导入完成", msg, false);
            TyAppActivity active = activeActivity();
            if (active == null) {
                pendingDownloadMsg = msg;
                pendingDownloadFailed = new ArrayList<>(failed);
            } else {
                active.runOnUiThread(() -> {
                    active.toast(msg);
                    active.refreshList();
                    active.renderDownloadBar();
                    if (!failed.isEmpty() || limited) {
                        StringBuilder body = new StringBuilder(msg);
                        if (!failed.isEmpty()) {
                            body.append("\n\n失败的源：\n");
                            for (String f : failed) body.append("· ").append(f).append("\n");
                        }
                        active.showInfoDialog("下载导入结果", body.toString());
                    }
                });
            }
        }).start();
    }

    private LocalItem findByFingerprint(List<LocalItem> local, String fingerprint) {
        if (TextUtils.isEmpty(fingerprint)) return null;
        for (LocalItem item : local) if (fingerprint.equals(itemFingerprint(item))) return item;
        return null;
    }

    /** 单直链二次匹配：接口抽源指纹与裸直链指纹对不上时，按已有源 url/api 认人，只打开不覆盖配置。 */
    private LocalItem findByUrlOrApi(List<LocalItem> local, Pending pending) {
        String link = !TextUtils.isEmpty(pending.url) ? pending.url.trim()
                : pending.downloadLink == null ? "" : pending.downloadLink.trim();
        if (link.isEmpty()) return null;
        for (LocalItem item : local) {
            if (link.equals(nz(item.url)) || link.equals(nz(item.api))) return item;
        }
        return null;
    }

    private boolean localFileExists(LocalItem item) {
        if ("caiji".equals(item.type)) return true;
        if ("jar".equals(item.type)) {
            return !TextUtils.isEmpty(item.jarFile)
                    && new File(new File(localDir(), "jars"), item.jarFile).isFile();
        }
        return !TextUtils.isEmpty(item.file)
                && new File(new File(localDir(), item.key), item.file).isFile();
    }

    /** 写文件先写临时名再改名覆盖，半截文件不顶掉好文件。 */
    private static void writeBytesAtomic(File target, byte[] data) throws Exception {
        File parent = target.getParentFile();
        if (parent != null && !parent.exists()) parent.mkdirs();
        File tmp = new File(parent, target.getName() + ".part");
        try (OutputStream out = new FileOutputStream(tmp)) {
            out.write(data);
        }
        if (target.exists()) target.setWritable(true);
        if (!tmp.renameTo(target)) {
            copyFile(tmp, target);
            tmp.delete();
        }
    }

    /**
     * 下载单个源并写入清单（每完成一个就原子保存一次，取消/被杀已下的都在列表）。
     * 返回 1 新增、2 更新已有、0 无变化。
     */
    private int downloadOne(Pending pending, Map<String, String> downloadedJars) throws Exception {
        String fingerprint = pendingFingerprint(pending);
        LocalItem existing;
        synchronized (LOCK) {
            existing = findByFingerprint(loadLocal(), fingerprint);
        }
        String key;
        if (existing != null) {
            key = existing.key;
        } else {
            synchronized (LOCK) {
                Set<String> used = usedKeys(loadLocal());
                String base = !TextUtils.isEmpty(pending.key) ? pending.key
                        : "local_" + sanitize(pending.name);
                key = uniqueKey(base, used);
            }
        }
        String fileName = existing != null && !TextUtils.isEmpty(existing.file)
                ? existing.file : sanitize(pending.name) + extOfType(pending.type);
        String jarFile = existing == null ? "" : existing.jarFile;
        String hash = existing == null ? "" : existing.hash;
        if ("caiji".equals(pending.type)) {
            // 采集站没有文件可下，配置原样记清单。
        } else if ("jar".equals(pending.type)) {
            String address = jarAddress(pending.jar);
            String md5 = jarMd5(pending.jar);
            if (TextUtils.isEmpty(address)) throw new Exception("jar 地址为空");
            String jarKey = address + "|" + md5;
            String shared = downloadedJars.get(jarKey);
            // 续下/共用 jar：本地已有同地址同 md5 的 jar 文件就不重复下载。
            String expectedJarFile = md5.isEmpty() ? ""
                    : sha256(address.getBytes(StandardCharsets.UTF_8)).substring(0, 16) + "_" + md5 + ".jar";
            if (shared != null) {
                jarFile = shared;
            } else if (!expectedJarFile.isEmpty()
                    && new File(new File(localDir(), "jars"), expectedJarFile).isFile()) {
                jarFile = expectedJarFile;
                downloadedJars.put(jarKey, jarFile);
            } else {
                Object[] fetched = fetchBytes(address, 10000, 30000, 30 * 1024 * 1024, true);
                byte[] data = (byte[]) fetched[2];
                if (data.length < 4 || data[0] != 'P' || data[1] != 'K') {
                    throw new Exception("下载到的不是 jar 包（内容校验失败）");
                }
                String actualMd5 = md5Hex(data);
                if (!md5.isEmpty() && !md5.equals(actualMd5)) {
                    throw new Exception("jar md5 校验不对，不覆盖旧版");
                }
                // 统一 .jar 后缀（服务器图片伪装认内容）；文件名带 md5 版本，
                // 上游更新换新文件，类加载不吃旧缓存。共用 jar 只下一次。
                jarFile = sha256(address.getBytes(StandardCharsets.UTF_8)).substring(0, 16)
                        + "_" + (md5.isEmpty() ? actualMd5 : md5) + ".jar";
                writeBytesAtomic(new File(new File(localDir(), "jars"), jarFile), data);
                downloadedJars.put(jarKey, jarFile);
            }
        } else {
            String link = !TextUtils.isEmpty(pending.url) ? pending.url : pending.downloadLink;
            if (TextUtils.isEmpty(link)) throw new Exception("下载地址为空");
            Object[] fetched = fetchBytes(link, 10000, 20000, 5 * 1024 * 1024, true);
            byte[] data = (byte[]) fetched[2];
            if (data.length == 0) throw new Exception("下载到的内容是空的");
            File target = new File(new File(localDir(), key), fileName);
            writeBytesAtomic(target, data);
            hash = sha256(data);
        }
        synchronized (LOCK) {
            List<LocalItem> local = loadLocal();
            LocalItem target = findByFingerprint(local, fingerprint);
            boolean isNew = target == null;
            if (isNew) {
                target = new LocalItem(key, pending.name, "jar".equals(pending.type) || "caiji".equals(pending.type) ? "" : fileName, pending.type);
                local.add(0, target);
            }
            applyPendingFields(target, pending);
            target.downloaded = true;
            target.hasUpdate = false;
            if (!"jar".equals(pending.type) && !"caiji".equals(pending.type)) target.file = fileName;
            if ("jar".equals(pending.type)) target.jarFile = jarFile;
            if (!TextUtils.isEmpty(hash)) target.hash = hash;
            saveLocal(local);
            return isNew ? 1 : 2;
        }
    }

    private static String fileNameOfUrl(String link) {
        try {
            String path = new URL(normalizeHttpUrl(link)).getPath();
            int slash = path.lastIndexOf('/');
            String name = slash >= 0 ? path.substring(slash + 1) : path;
            return Uri.decode(name);
        } catch (Exception e) {
            return "";
        }
    }

    /** 接口限流信号（429/403）：下载引擎据此暂停放慢，不硬撞。 */
    private static class RateLimitException extends Exception {
        RateLimitException(int code) {
            super("接口限流（服务器返回 " + code + "）");
        }
    }

    private static class CancelledException extends Exception {
    }

    /**
     * 正常拉取的请求头：与壳子点播用 OkHttp 拉 Vod 配置一致。
     * 域名型接口常按 UA 分流（浏览器 UA 给落地页、okhttp UA 给真配置），
     * 这里不能伪装浏览器。OkHttp 版本与 gradle/libs.versions.toml 对齐。
     */
    private static void applyNormalHeaders(HttpURLConnection conn) {
        conn.setRequestProperty("User-Agent", "okhttp/5.4.0");
        conn.setRequestProperty("Accept", "*/*");
    }

    /**
     * 拉取字节（跳转照跟），返回 {最终地址, Content-Disposition 文件名, 内容字节}。
     * 429/403 抛 RateLimitException；下载取消标志置位时抛 CancelledException（半截丢弃）。
     */
    private Object[] fetchBytes(String link, int connectTimeout, int readTimeout, int maxBytes, boolean cancellable) throws Exception {
        String current = normalizeHttpUrl(link);
        for (int hop = 0; hop < 6; hop++) {
            HttpURLConnection conn = (HttpURLConnection) new URL(current).openConnection();
            conn.setInstanceFollowRedirects(false);
            conn.setConnectTimeout(connectTimeout);
            conn.setReadTimeout(readTimeout);
            applyNormalHeaders(conn);
            int code = conn.getResponseCode();
            if (code == 301 || code == 302 || code == 303 || code == 307 || code == 308) {
                String location = conn.getHeaderField("Location");
                conn.disconnect();
                if (TextUtils.isEmpty(location)) throw new Exception("跳转地址为空");
                current = normalizeHttpUrl(new URL(new URL(current), location).toString());
                continue;
            }
            if (code == 429 || code == 403) {
                conn.disconnect();
                throw new RateLimitException(code);
            }
            if (code != 200) {
                conn.disconnect();
                throw new Exception("服务器返回 " + code);
            }
            String disposition = conn.getHeaderField("Content-Disposition");
            String fileName = "";
            if (!TextUtils.isEmpty(disposition)) {
                Matcher m = Pattern.compile("filename\\*?=(?:UTF-8'')?\"?([^\";]+)\"?").matcher(disposition);
                if (m.find()) fileName = Uri.decode(m.group(1).trim());
            }
            try (InputStream in = conn.getInputStream();
                 ByteArrayOutputStream out = new ByteArrayOutputStream()) {
                byte[] buf = new byte[8192];
                int n;
                while ((n = in.read(buf)) > 0) {
                    if (cancellable && downloadCancel.get()) throw new CancelledException();
                    out.write(buf, 0, n);
                    if (out.size() > maxBytes) throw new Exception("文件超过 " + (maxBytes / 1024 / 1024) + "MB，不像源文件");
                }
                return new Object[]{current, fileName, out.toByteArray()};
            } finally {
                conn.disconnect();
            }
        }
        throw new Exception("跳转次数太多");
    }

    /**
     * 规范化 http(s) 地址：中文域名转 IDNA/punycode，路径/查询里的中文与空格
     * 百分号编码，已有 %XX 不重复编码。无协议的域名型地址补 http://。
     * 非 http(s) 原样返回，交给上层报错。
     */
    private static String normalizeHttpUrl(String link) {
        if (link == null) return "";
        String value = link.trim();
        if (value.startsWith("//")) value = "http:" + value;
        else if (!value.contains("://") && value.matches("(?i)[^\\s/]+\\.[^\\s/]+(?:/.*)?")) {
            value = "http://" + value;
        }
        int schemeEnd = value.indexOf("://");
        if (schemeEnd < 0) return value;
        String scheme = value.substring(0, schemeEnd).toLowerCase(Locale.ROOT);
        if (!"http".equals(scheme) && !"https".equals(scheme)) return value;
        String rest = value.substring(schemeEnd + 3);
        int authorityEnd = rest.length();
        for (char c : new char[]{'/', '?', '#'}) {
            int at = rest.indexOf(c);
            if (at >= 0 && at < authorityEnd) authorityEnd = at;
        }
        String authority = rest.substring(0, authorityEnd);
        String tail = rest.substring(authorityEnd);
        String userInfo = "";
        int atSign = authority.lastIndexOf('@');
        if (atSign >= 0) {
            userInfo = authority.substring(0, atSign + 1);
            authority = authority.substring(atSign + 1);
        }
        String host = authority;
        String port = "";
        if (authority.startsWith("[")) {
            int close = authority.indexOf(']');
            if (close >= 0) {
                host = authority.substring(0, close + 1);
                port = authority.substring(close + 1);
            }
        } else {
            int colon = authority.lastIndexOf(':');
            if (colon > 0 && authority.substring(colon + 1).matches("\\d+")) {
                host = authority.substring(0, colon);
                port = authority.substring(colon);
            }
            try {
                host = IDN.toASCII(host, IDN.ALLOW_UNASSIGNED);
            } catch (Exception ignored) {
                // 域名本身不合法时保留原样，拉取阶段给出明确失败。
            }
        }
        return scheme + "://" + userInfo + host + port + encodeUrlTail(tail);
    }

    /** 只编码 URL 尾部必须编码的字符；保留结构字符与已有 %XX。 */
    private static String encodeUrlTail(String tail) {
        StringBuilder out = new StringBuilder();
        for (int i = 0; i < tail.length();) {
            int cp = tail.codePointAt(i);
            int width = Character.charCount(cp);
            if (cp == '%' && i + 2 < tail.length()
                    && Character.digit(tail.charAt(i + 1), 16) >= 0
                    && Character.digit(tail.charAt(i + 2), 16) >= 0) {
                out.append(tail, i, i + 3);
                i += 3;
                continue;
            }
            if (cp < 128 && cp > 32 && cp != '"' && cp != '<' && cp != '>' && cp != '\\'
                    && cp != '^' && cp != '`' && cp != '{' && cp != '|' && cp != '}') {
                out.appendCodePoint(cp);
            } else {
                for (byte b : new String(Character.toChars(cp)).getBytes(StandardCharsets.UTF_8)) {
                    out.append(String.format(Locale.ROOT, "%%%02X", b & 0xff));
                }
            }
            i += width;
        }
        return out.toString();
    }

    /** 清理接口配置文本：去 BOM、字符串外的行注释与块注释、尾逗号。 */
    private static String cleanConfigText(String text) {
        if (text == null) return "";
        String value = text.replace("\uFEFF", "").trim();
        StringBuilder out = new StringBuilder(value.length());
        boolean inString = false;
        boolean escaped = false;
        for (int i = 0; i < value.length(); i++) {
            char c = value.charAt(i);
            if (inString) {
                out.append(c);
                if (escaped) escaped = false;
                else if (c == '\\') escaped = true;
                else if (c == '"') inString = false;
                continue;
            }
            if (c == '"') {
                inString = true;
                out.append(c);
            } else if (c == '/' && i + 1 < value.length() && value.charAt(i + 1) == '/') {
                while (i < value.length() && value.charAt(i) != '\n') i++;
                if (i < value.length()) out.append('\n');
            } else if (c == '/' && i + 1 < value.length() && value.charAt(i + 1) == '*') {
                i += 2;
                while (i + 1 < value.length()
                        && !(value.charAt(i) == '*' && value.charAt(i + 1) == '/')) i++;
                i++;
            } else {
                out.append(c);
            }
        }
        return out.toString().replaceAll(",\\s*([}\\]])", "$1").trim();
    }

    /** 内容是否像 TVBox 接口配置（有 sites 数组），不看后缀/Content-Type。 */
    private static boolean isConfigText(String text) {
        try {
            JSONObject root = new JSONObject(cleanConfigText(text));
            return root.optJSONArray("sites") != null || root.optJSONArray("urls") != null;
        } catch (Exception e) {
            return false;
        }
    }

    /**
     * 拉接口配置并按内容识别，返回 {最终配置地址, 配置文本}。
     * 域名/短链先跟随 HTTP 跳转；若拿到 HTML 落地页，只在页面明确写出的
     * 配置地址里有限层数续拉，不做任意网页爬取。限流异常原样上抛。
     */
    private String[] fetchConfig(String link, int connectTimeout, int readTimeout) throws Exception {
        return fetchConfig(link, connectTimeout, readTimeout, 0, new HashSet<>());
    }

    private String[] fetchConfig(String link, int connectTimeout, int readTimeout,
                                 int depth, Set<String> visited) throws Exception {
        String entry = normalizeHttpUrl(link);
        if (!visited.add(entry)) throw new Exception("接口地址循环跳转");
        String[] fetched = fetchUrl(entry, connectTimeout, readTimeout);
        String finalUrl = normalizeHttpUrl(fetched[0]);
        String text = fetched[2] == null ? "" : fetched[2];
        if (isConfigText(text)) {
            String cleaned = cleanConfigText(text);
            JSONObject root = new JSONObject(cleaned);
            if (root.optJSONArray("sites") != null) return new String[]{finalUrl, cleaned};
            // 多仓 depot 配置：urls 里逐个试子接口，第一个能抽的为准。
            JSONArray urls = root.optJSONArray("urls");
            Exception last = null;
            int tried = 0;
            if (urls != null) {
                for (int i = 0; i < urls.length() && tried < 5; i++) {
                    JSONObject item = urls.optJSONObject(i);
                    String child = item == null ? urls.optString(i) : item.optString("url");
                    if (TextUtils.isEmpty(child)) continue;
                    tried++;
                    try {
                        String resolved = normalizeHttpUrl(new URL(new URL(finalUrl), child.trim()).toString());
                        return fetchConfig(resolved, connectTimeout, readTimeout, depth + 1, visited);
                    } catch (RateLimitException e) {
                        throw e;
                    } catch (Exception e) {
                        last = e;
                    }
                }
            }
            throw new Exception("多仓接口里没找到可用子接口" + (last == null ? "" : "：" + last.getMessage()));
        }

        String trimmed = text.replace("\uFEFF", "").trim();
        if (trimmed.startsWith("{")) {
            throw new Exception("返回的是 JSON，但没有 sites 站源列表，不是接口配置");
        }
        boolean html = trimmed.startsWith("<")
                || trimmed.toLowerCase(Locale.ROOT).contains("<html")
                || trimmed.toLowerCase(Locale.ROOT).contains("<meta");
        if (!html) throw new Exception("返回内容不是接口配置");
        if (depth >= 2) throw new Exception("落地页跳转层数太多，没找到接口配置");

        List<String> candidates = configCandidates(text, finalUrl);
        if (candidates.isEmpty()) throw new Exception("返回的是网页落地页，里面没找到接口配置地址");
        Exception last = null;
        int tried = 0;
        for (String candidate : candidates) {
            if (visited.contains(candidate) || tried >= 5) continue;
            tried++;
            try {
                return fetchConfig(candidate, connectTimeout, readTimeout, depth + 1, visited);
            } catch (RateLimitException e) {
                throw e;
            } catch (Exception e) {
                last = e;
            }
        }
        throw new Exception("落地页里的配置地址拉取失败"
                + (last == null ? "" : "：" + last.getMessage()));
    }

    /** 从落地页提取明确的候选配置地址，按 json/config/tvbox 特征排序。 */
    private static List<String> configCandidates(String html, String baseUrl) {
        Map<String, Integer> scored = new LinkedHashMap<>();
        String[] patterns = {
                "(?i)(?:href|src|action)\\s*=\\s*[\"']([^\"']+)[\"']",
                "(?i)content\\s*=\\s*[\"'][^\"']*url\\s*=\\s*([^\"';]+)[\"']",
                "(?i)(?:window\\.)?location(?:\\.href)?\\s*=\\s*[\"']([^\"']+)[\"']",
                "(?i)[\"'](https?://[^\"'\\s<>]+)[\"']",
                "(?i)(https?://[^\\s<>\"']+)"
        };
        for (String regex : patterns) {
            Matcher matcher = Pattern.compile(regex).matcher(html);
            while (matcher.find()) {
                String raw = matcher.group(1).replace("&amp;", "&").trim()
                        .replaceAll("[\\),.;]+$", "");
                if (raw.isEmpty() || raw.startsWith("#") || raw.startsWith("javascript:")
                        || raw.startsWith("mailto:") || raw.startsWith("data:")) continue;
                String resolved;
                try {
                    resolved = normalizeHttpUrl(new URL(new URL(baseUrl), raw).toString());
                } catch (Exception e) {
                    continue;
                }
                if (!resolved.startsWith("http://") && !resolved.startsWith("https://")) continue;
                String lower = resolved.toLowerCase(Locale.ROOT);
                String path = lower.split("[?#]", 2)[0];
                if (path.endsWith(".css") || path.endsWith(".ico") || path.endsWith(".png")
                        || path.endsWith(".gif") || path.endsWith(".svg") || path.endsWith(".woff")
                        || path.endsWith(".woff2") || path.endsWith(".py") || path.endsWith(".js")
                        || path.endsWith(".html") || path.endsWith(".htm")) continue;
                int score = 0;
                if (path.endsWith(".json")) score += 100;
                if (lower.contains("tvbox")) score += 50;
                if (lower.contains("config")) score += 40;
                if (lower.contains("/api")) score += 20;
                if (lower.contains("vod")) score += 10;
                if (path.endsWith(".jpg") || path.endsWith(".jpeg")) score += 5;
                Integer old = scored.get(resolved);
                if (old == null || score > old) scored.put(resolved, score);
            }
        }
        List<Map.Entry<String, Integer>> entries = new ArrayList<>(scored.entrySet());
        entries.sort((a, b) -> Integer.compare(b.getValue(), a.getValue()));
        List<String> out = new ArrayList<>();
        for (Map.Entry<String, Integer> entry : entries) out.add(entry.getKey());
        return out;
    }

    /** 下载带后缀直链（服务器跳转照跟），返回 {最终地址, Content-Disposition 文件名, 内容}。 */
    private String[] fetchUrl(String link, int connectTimeout, int readTimeout) throws Exception {
        Object[] fetched = fetchBytes(link, connectTimeout, readTimeout, 5 * 1024 * 1024, false);
        return new String[]{(String) fetched[0], (String) fetched[1],
                new String((byte[]) fetched[2], StandardCharsets.UTF_8)};
    }

    private void pasteDialog() {
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        EditText nameInput = input("源名称，如：我的源");
        nameInput.setSingleLine(true);
        box.addView(nameInput);
        final String[] pasteType = {"py"};
        LinearLayout typeRow = new LinearLayout(this);
        typeRow.setOrientation(LinearLayout.HORIZONTAL);
        String[] typeNames = {"py", "js", "html"};
        TextView[] typeBtns = new TextView[typeNames.length];
        for (int i = 0; i < typeNames.length; i++) {
            String t = typeNames[i];
            typeBtns[i] = tabButton(t, i == 0);
            typeBtns[i].setOnClickListener(v -> {
                pasteType[0] = t;
                for (int j = 0; j < typeNames.length; j++) paintTab(typeBtns[j], typeNames[j].equals(t));
            });
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0, dp(40), 1);
            if (i > 0) lp.leftMargin = dp(8);
            typeRow.addView(typeBtns[i], lp);
        }
        LinearLayout.LayoutParams typeLp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        typeLp.topMargin = dp(12);
        box.addView(typeRow, typeLp);
        EditText codeInput = input("把源代码粘贴到这里");
        codeInput.setGravity(Gravity.TOP);
        codeInput.setVerticalScrollBarEnabled(true);
        // 限高滚动：长源码只在框内滚动，不撑满弹窗，底部按钮固定可见。
        LinearLayout.LayoutParams codeLp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(220));
        codeLp.topMargin = dp(12);
        box.addView(codeInput, codeLp);
        showRoundedDialog("粘贴导入", box, "下一步", () -> {
            String code = codeInput.getText().toString();
            if (TextUtils.isEmpty(code.trim())) {
                toast("代码是空的");
                return false;
            }
            String name = nameInput.getText().toString().trim();
            if (name.isEmpty()) {
                String inner = extractSourceName(code, pasteType[0]);
                name = inner.isEmpty() ? "粘贴源" : inner;
            }
            List<Pending> list = new ArrayList<>();
            Pending pending = new Pending(name, code, "粘贴内容." + pasteType[0], pasteType[0]);
            pending.noSpider = "py".equals(pasteType[0]) && !code.contains("class Spider");
            list.add(pending);
            confirmImport(list);
            return true;
        });
    }

    // ---------- 导入确认 ----------

    private void confirmImport(List<Pending> pendings) {
        confirmImport(pendings, null, false);
    }

    private void confirmImport(List<Pending> pendings, String note, boolean forceChecklist) {
        confirmImport(pendings, note, forceChecklist, null);
    }

    private void confirmImport(List<Pending> pendings, String note, boolean forceChecklist, String tokenId) {
        if (pendings.size() == 1 && !forceChecklist && pendings.get(0).selectable) confirmSingle(pendings.get(0), tokenId);
        else confirmBatch(pendings, note, tokenId);
    }

    private interface ChecklistCallback {
        /** download=true 下载导入，false 在线引用（文件批量导入忽略此参数）。 */
        void onSelected(List<Pending> selected, boolean download);
    }

    /**
     * 导入前勾选清单（文件夹批量/网络批量/json 抽源共用）：默认全选，可全选/全不选，
     * 标题显示已选/总数，每行勾选框+源名+类型标签。ListView 行回收虚拟滚动，
     * 几百个源也只渲染屏幕内行，不卡。不可选的源（本地 json 相对路径）灰显不可勾。
     */
    private void showChecklist(List<Pending> pendings, String note, boolean modeButtons, ChecklistCallback callback) {
        showChecklist(pendings, note, modeButtons, null, callback);
    }

    private void showChecklist(List<Pending> pendings, String note, boolean modeButtons, String tokenId, ChecklistCallback callback) {
        // 导入前筛选重复：与已有源及本批前面的源比指纹，重复标「已存在」默认不勾。
        // 算哈希读文件放后台，几百个小源文件几秒内，算完再弹勾选清单。
        toastShort("正在筛选重复源…");
        new Thread(() -> {
            Map<String, String> existing = existingFingerprints();
            Set<String> seen = new HashSet<>(existing.keySet());
            for (Pending pending : pendings) {
                String fp = pendingFingerprint(pending);
                pending.exists = pending.selectable && !fp.isEmpty() && seen.contains(fp);
                if (!fp.isEmpty()) seen.add(fp);
            }
            runOnUiThread(() -> { if (tokenAlive(tokenId)) showChecklistDialog(pendings, note, modeButtons, tokenId, callback); });
        }).start();
    }

    private void showChecklistDialog(List<Pending> pendings, String note, boolean modeButtons, String tokenId, ChecklistCallback callback) {
        if (isFinishing() || isDestroyed() || !tokenAlive(tokenId)) return;
        if (importDialog != null && importDialog.isShowing()
                && tokenId != null && tokenId.equals(dialogTokenId)) return;
        boolean[] checked = new boolean[pendings.size()];
        int selectableCount = 0;
        for (int i = 0; i < pendings.size(); i++) {
            checked[i] = pendings.get(i).selectable && !pendings.get(i).exists;
            if (pendings.get(i).selectable) selectableCount++;
        }
        final int totalSelectable = selectableCount;

        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setBackground(rounded(DIALOG_BG, 20));
        applyRoundedOutline(box, 20);
        box.setPadding(dp(20), dp(20), dp(20), dp(16));
        TextView title = text("", 18, FG, true);
        box.addView(title);
        if (!TextUtils.isEmpty(note)) {
            TextView noteText = text(note, 13, FG2, false);
            noteText.setPadding(0, dp(6), 0, 0);
            box.addView(noteText);
        }
        LinearLayout toggleRow = new LinearLayout(this);
        toggleRow.setOrientation(LinearLayout.HORIZONTAL);
        toggleRow.setGravity(Gravity.CENTER_VERTICAL);
        LinearLayout.LayoutParams toggleLp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        toggleLp.topMargin = dp(10);
        box.addView(toggleRow, toggleLp);

        // 混合接口类型筛选：清单里有哪种类型出哪种标签，点标签只看该类，勾选状态不变。
        final List<Integer> shown = new ArrayList<>();
        for (int i = 0; i < pendings.size(); i++) shown.add(i);
        final String[] checklistFilter = {"all"};
        LinearLayout chipRow = new LinearLayout(this);
        chipRow.setOrientation(LinearLayout.HORIZONTAL);
        LinearLayout.LayoutParams chipLp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        chipLp.topMargin = dp(10);
        box.addView(chipRow, chipLp);

        ListView listView = new ListView(this);
        listView.setDivider(null);
        listView.setSelector(new ColorDrawable(Color.TRANSPARENT));
        int listHeight = (int) (getResources().getDisplayMetrics().heightPixels * 0.46f);
        LinearLayout.LayoutParams listLp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, listHeight);
        listLp.topMargin = dp(8);
        box.addView(listView, listLp);

        Runnable updateTitle = () -> {
            int count = 0;
            for (boolean b : checked) if (b) count++;
            title.setText("选择要导入的源（已选 " + count + "/" + totalSelectable + "）");
        };

        BaseAdapter adapter = new BaseAdapter() {
            @Override public int getCount() { return shown.size(); }
            @Override public Object getItem(int position) { return pendings.get(shown.get(position)); }
            @Override public long getItemId(int position) { return shown.get(position); }
            @Override public boolean isEnabled(int position) { return pendings.get(shown.get(position)).selectable; }
            @Override public View getView(int position, View convertView, ViewGroup parent) {
                LinearLayout row;
                CheckBox check;
                TextView nameText;
                TextView tagText;
                TextView existsText;
                if (convertView instanceof LinearLayout && convertView.getTag() instanceof Object[]
                        && ((Object[]) convertView.getTag()).length == 4) {
                    row = (LinearLayout) convertView;
                    Object[] holder = (Object[]) convertView.getTag();
                    check = (CheckBox) holder[0];
                    nameText = (TextView) holder[1];
                    tagText = (TextView) holder[2];
                    existsText = (TextView) holder[3];
                } else {
                    row = new LinearLayout(TyAppActivity.this);
                    row.setOrientation(LinearLayout.HORIZONTAL);
                    row.setGravity(Gravity.CENTER_VERTICAL);
                    row.setPadding(dp(6), dp(8), dp(6), dp(8));
                    check = new CheckBox(TyAppActivity.this);
                    check.setClickable(false);
                    check.setFocusable(false);
                    row.addView(check);
                    nameText = text("", 15, FG, false);
                    nameText.setSingleLine(true);
                    nameText.setEllipsize(TextUtils.TruncateAt.END);
                    LinearLayout.LayoutParams nameLp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1);
                    nameLp.leftMargin = dp(8);
                    row.addView(nameText, nameLp);
                    existsText = text("已存在", 12, FG3, false);
                    existsText.setPadding(dp(6), 0, dp(6), 0);
                    row.addView(existsText);
                    tagText = text("", 11, FG2, false);
                    tagText.setGravity(Gravity.CENTER);
                    tagText.setPadding(dp(8), dp(3), dp(8), dp(3));
                    tagText.setBackground(rounded(CHIP_BG, 8));
                    applyRoundedOutline(tagText, 8);
                    row.addView(tagText);
                    row.setTag(new Object[]{check, nameText, tagText, existsText});
                }
                Pending item = pendings.get(shown.get(position));
                check.setChecked(checked[shown.get(position)]);
                check.setEnabled(item.selectable);
                String label = item.name + (item.noSpider ? "（警告：没发现 class Spider）" : "")
                        + (TextUtils.isEmpty(item.note) ? "" : "（" + item.note + "）");
                nameText.setText(label);
                nameText.setTextColor(item.selectable && !item.exists ? FG : FG3);
                existsText.setVisibility(item.exists ? View.VISIBLE : View.GONE);
                tagText.setText(typeLabel(item.type));
                return row;
            }
        };
        listView.setAdapter(adapter);
        listView.setOnItemClickListener((parent, view, position, id) -> {
            int index = shown.get(position);
            if (!pendings.get(index).selectable) return;
            checked[index] = !checked[index];
            adapter.notifyDataSetChanged();
            updateTitle.run();
        });

        Set<String> chipPresent = new HashSet<>();
        for (Pending pending : pendings) chipPresent.add(pending.type);
        List<String> chipTypes = filterTypesPresent(chipPresent);
        if (chipTypes.size() <= 2) {
            chipRow.setVisibility(View.GONE);
        } else {
            fillAdaptiveChipRow(chipRow, chipTypes, checklistFilter[0], 30, type -> {
                checklistFilter[0] = type;
                shown.clear();
                for (int j = 0; j < pendings.size(); j++) {
                    if ("all".equals(type) || type.equals(pendings.get(j).type)) shown.add(j);
                }
                adapter.notifyDataSetChanged();
            });
        }

        TextView selectAll = text("全选", 14, FG, false);
        selectAll.setPadding(dp(4), dp(6), dp(16), dp(6));
        selectAll.setOnClickListener(v -> {
            for (int i = 0; i < pendings.size(); i++) checked[i] = pendings.get(i).selectable;
            adapter.notifyDataSetChanged();
            updateTitle.run();
        });
        toggleRow.addView(selectAll);
        TextView selectNone = text("全不选", 14, FG, false);
        selectNone.setPadding(dp(4), dp(6), dp(16), dp(6));
        selectNone.setOnClickListener(v -> {
            for (int i = 0; i < checked.length; i++) checked[i] = false;
            adapter.notifyDataSetChanged();
            updateTitle.run();
        });
        toggleRow.addView(selectNone);
        updateTitle.run();

        final AlertDialog[] holder = new AlertDialog[1];
        LinearLayout buttonRow = new LinearLayout(this);
        buttonRow.setOrientation(LinearLayout.HORIZONTAL);
        LinearLayout.LayoutParams buttonLp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        buttonLp.topMargin = dp(14);
        Button cancel = cancelButton(v -> {
            decideToken(tokenId);
            if (holder[0] != null) holder[0].dismiss();
        });
        buttonRow.addView(cancel, new LinearLayout.LayoutParams(0, dp(48), 1));
        if (modeButtons) {
            // 网络/json 抽源三按钮：取消 / 在线引用（描边）/ 下载导入（实心红）。
            Button online = new Button(this);
            online.setText("在线引用");
            online.setTextColor(RED);
            online.setTextSize(15);
            online.setAllCaps(false);
            GradientDrawable onlineBg = rounded(CARD, 12);
            onlineBg.setStroke(dp(1), RED);
            online.setBackground(onlineBg);
            flattenButton(online, 12);
            online.setOnClickListener(v -> {
                List<Pending> selected = new ArrayList<>();
                for (int i = 0; i < pendings.size(); i++) if (checked[i]) selected.add(pendings.get(i));
                if (selected.isEmpty()) {
                    toast("还没勾选要导入的源");
                    return;
                }
                decideToken(tokenId);
                if (holder[0] != null) holder[0].dismiss();
                callback.onSelected(selected, false);
            });
            LinearLayout.LayoutParams onlineLp = new LinearLayout.LayoutParams(0, dp(48), 1);
            onlineLp.leftMargin = dp(8);
            buttonRow.addView(online, onlineLp);
            Button download = button("下载导入", v -> {
                List<Pending> selected = new ArrayList<>();
                for (int i = 0; i < pendings.size(); i++) if (checked[i]) selected.add(pendings.get(i));
                if (selected.isEmpty()) {
                    toast("还没勾选要导入的源");
                    return;
                }
                decideToken(tokenId);
                if (holder[0] != null) holder[0].dismiss();
                callback.onSelected(selected, true);
            });
            LinearLayout.LayoutParams downloadLp = new LinearLayout.LayoutParams(0, dp(48), 1);
            downloadLp.leftMargin = dp(8);
            buttonRow.addView(download, downloadLp);
        } else {
            Button positive = button("导入所选", v -> {
                List<Pending> selected = new ArrayList<>();
                for (int i = 0; i < pendings.size(); i++) if (checked[i]) selected.add(pendings.get(i));
                if (selected.isEmpty()) {
                    toast("还没勾选要导入的源");
                    return;
                }
                decideToken(tokenId);
                if (holder[0] != null) holder[0].dismiss();
                callback.onSelected(selected, false);
            });
            LinearLayout.LayoutParams positiveLp = new LinearLayout.LayoutParams(0, dp(48), 1);
            positiveLp.leftMargin = dp(8);
            buttonRow.addView(positive, positiveLp);
        }
        box.addView(buttonRow, buttonLp);

        AlertDialog dialog = new AlertDialog.Builder(this).setView(box).create();
        holder[0] = dialog;
        importDialog = dialog;
        dialogTokenId = tokenId;
        dialog.setOnCancelListener(d -> decideToken(tokenId));
        dialog.setOnDismissListener(d -> {
            if (importDialog == dialog) { importDialog = null; dialogTokenId = null; }
        });
        dialog.show();
        Window window = dialog.getWindow();
        if (window != null) {
            window.setBackgroundDrawable(new ColorDrawable(Color.TRANSPARENT));
            window.setElevation(0);
            int width = (int) (getResources().getDisplayMetrics().widthPixels * 0.88f);
            window.setLayout(width, ViewGroup.LayoutParams.WRAP_CONTENT);
        }
    }

    /**
     * 第七十三刀：单个导入查到重复不再弹覆盖窗，直接打开已有源。
     * 覆盖文件打开、分享、粘贴源码；异步回来先校验令牌未决，
     * 取消后迟到结果不复活弹窗。
     */
    private void confirmSingle(Pending pending, String tokenId) {
        new Thread(() -> {
            String fp = pendingFingerprint(pending);
            LocalItem[] dup = {null};
            if (!fp.isEmpty()) {
                synchronized (LOCK) {
                    for (LocalItem item : loadLocal()) {
                        if (fp.equals(itemFingerprint(item))) {
                            dup[0] = item;
                            break;
                        }
                    }
                }
            }
            runOnUiThread(() -> {
                if (isFinishing() || isDestroyed() || !tokenAlive(tokenId)) return;
                if (dup[0] == null) {
                    confirmSingleDialog(pending, tokenId);
                    return;
                }
                decideToken(tokenId);
                toastShort("已存在，正在打开「" + dup[0].name + "」");
                useLocalQuiet(dup[0]);
            });
        }).start();
    }

    /** 单个导入：名称/key 可改（默认 local_<名>），重名 key 保存时自动加后缀。 */
    private void confirmSingleDialog(Pending pending, String tokenId) {
        if (!tokenAlive(tokenId)) return;
        if (importDialog != null && importDialog.isShowing()
                && tokenId != null && tokenId.equals(dialogTokenId)) return;
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        box.addView(label("类型"));
        // 类型按直链/文件后缀自动识别，不再手动选（短链已不支持，选错打不开）。
        box.addView(value((pending.url != null || "caiji".equals(pending.type) || "jar".equals(pending.type) ? "在线引用 " : "本地") + typeLabel(pending.type)));
        box.addView(label("名称"));
        EditText nameInput = input("源名称");
        nameInput.setSingleLine(true);
        nameInput.setText(pending.name);
        box.addView(nameInput);
        box.addView(label("key（重名自动加后缀，不覆盖已有源）"));
        EditText keyInput = input("key");
        keyInput.setSingleLine(true);
        keyInput.setText(TextUtils.isEmpty(pending.key) ? "local_" + sanitize(pending.name) : pending.key);
        box.addView(keyInput);
        box.addView(label("caiji".equals(pending.type) ? "采集接口" : "jar".equals(pending.type) ? "jar 站 api" : pending.url != null ? "直链" : "脚本文件"));
        box.addView(value(TextUtils.isEmpty(pending.api) ? pending.source : pending.api));
        if (pending.url == null && pending.noSpider) {
            TextView warn = text("警告：没发现 class Spider，可能不是影视源", 13, RED, false);
            warn.setPadding(0, dp(12), 0, 0);
            box.addView(warn);
        }
        AlertDialog dialog = showRoundedDialog("导入自定义站源", box, "保存", () -> {
            String name = nameInput.getText().toString().trim();
            String key = keyInput.getText().toString().trim();
            if (name.isEmpty()) {
                toast("名称不能为空");
                return false;
            }
            if (key.isEmpty()) key = "local_" + sanitize(name);
            pending.name = name;
            decideToken(tokenId);
            List<Pending> list = new ArrayList<>();
            list.add(pending);
            doImport(list, key);
            return true;
        }, () -> decideToken(tokenId));
        importDialog = dialog;
        dialogTokenId = tokenId;
        if (dialog != null) dialog.setOnDismissListener(d -> {
            if (importDialog == dialog) { importDialog = null; dialogTokenId = null; }
        });
    }

    /** 批量导入前勾选：默认全选，不喜欢的勾掉，只导入勾着的，重名 key 自动加后缀不覆盖。 */
    private void confirmBatch(List<Pending> pendings, String note, String tokenId) {
        // 本地 json 抽出的源（带原站 key）也给在线引用/下载导入二选一；文件批量只有导入所选。
        boolean fromJson = false;
        for (Pending pending : pendings) if (pending.siteKey != null) fromJson = true;
        boolean network = fromJson;
        showChecklist(pendings, note, network, tokenId, (selected, download) -> {
            if (network) importSelected(selected, download, selected.size(), new ArrayList<>(), note);
            else doImport(selected, null, selected.size(), new ArrayList<>(), note);
        });
    }

    private TextView label(String s) {
        TextView t = text(s, 13, FG2, false);
        t.setPadding(0, dp(14), 0, dp(6));
        return t;
    }

    private TextView value(String s) {
        return text(s, 15, FG, false);
    }

    private boolean writeCode(File file, String code) {
        try {
            Path.write(file, code.getBytes(StandardCharsets.UTF_8));
            return file.isFile();
        } catch (Exception e) {
            return false;
        }
    }

    /**
     * @param explicitKey 单个导入时用户填的 key；批量传 null 按 local_<名> 自动生成。
     *                    两者重名都自动加后缀，不覆盖。
     */
    private void doImport(List<Pending> pendings, String explicitKey) {
        doImport(pendings, explicitKey, -1, null);
    }

    /**
     * @param reportTotal >=0 时为批量网络导入：完成报总数/成功/失败，失败链接弹窗可看，留在列表。
     */
    private void doImport(List<Pending> pendings, String explicitKey, int reportTotal, List<String> failed) {
        doImport(pendings, explicitKey, reportTotal, failed, null);
    }

    private void doImport(List<Pending> pendings, String explicitKey, int reportTotal, List<String> failed, String note) {
        List<LocalItem> added = new ArrayList<>();
        new Thread(() -> {
            int count = 0;
            synchronized (LOCK) {
                try {
                    List<LocalItem> local = loadLocal();
                    // 单个导入选覆盖：先移除旧源（文件目录一并删），新源顶替。
                    for (Pending p : pendings) {
                        if (!TextUtils.isEmpty(p.overwriteKey)) {
                            local.removeIf(i -> i.key.equals(p.overwriteKey));
                            deleteRecursive(new File(localDir(), p.overwriteKey));
                        }
                    }
                    Set<String> used = usedKeys(local);
                    for (Pending p : pendings) {
                        String base = explicitKey != null ? explicitKey
                                : !TextUtils.isEmpty(p.key) ? p.key : "local_" + sanitize(p.name);
                        String key = uniqueKey(base, used);
                        if (p.url != null || "caiji".equals(p.type) || "jar".equals(p.type)) {
                            // 在线引用/采集站/jar 站：不下载、不写源文件，清单记直链或原配置。
                            LocalItem item = new LocalItem(key, p.name, "", p.type);
                            item.url = p.url == null ? "" : p.url;
                            item.api = p.api == null ? "" : p.api;
                            item.ext = p.ext == null ? "" : p.ext;
                            item.playUrl = p.playUrl == null ? "" : p.playUrl;
                            item.jar = p.jar == null ? "" : p.jar;
                            item.jsonUrl = p.jsonUrl == null ? "" : p.jsonUrl;
                            item.siteKey = p.siteKey == null ? "" : p.siteKey;
                            item.sourceId = p.sourceId == null ? "" : p.sourceId;
                            item.siteConfig = copyJson(p.siteConfig);
                            item.sourceEnv = copyJson(p.sourceEnv);
                            used.add(key);
                            added.add(item);
                            count++;
                            continue;
                        }
                        String fileName = sanitize(p.name) + extOfType(p.type);
                        File file = new File(new File(localDir(), key), fileName);
                        boolean written = p.uri != null
                                ? copyUriTo(p.uri, file)
                                : writeCode(file, p.code);
                        if (!written) continue;
                        used.add(key);
                        LocalItem localItem = new LocalItem(key, p.name, fileName, p.type);
                        localItem.hash = hashFile(file);
                        localItem.jsonUrl = p.jsonUrl == null ? "" : p.jsonUrl;
                        localItem.siteKey = p.siteKey == null ? "" : p.siteKey;
                        localItem.sourceId = p.sourceId == null ? "" : p.sourceId;
                        localItem.siteConfig = copyJson(p.siteConfig);
                        localItem.sourceEnv = copyJson(p.sourceEnv);
                        localItem.api = p.api == null ? "" : p.api;
                        localItem.ext = p.ext == null ? "" : p.ext;
                        localItem.playUrl = p.playUrl == null ? "" : p.playUrl;
                        localItem.jar = p.jar == null ? "" : p.jar;
                        added.add(localItem);
                        count++;
                    }
                    local.addAll(0, added);
                    // 批量也只在全部处理完写一次清单，不逐个读写 json。
                    saveLocal(local);
                } catch (Exception e) {
                    runOnUiThread(() -> toast("导入失败：" + e.getMessage()));
                    return;
                }
            }
            int done = count;
            runOnUiThread(() -> {
                if (reportTotal >= 0) {
                    int failCount = failed == null ? 0 : failed.size();
                    String msg = "共 " + reportTotal + " 个源，成功导入 " + done + " 个，失败 " + failCount + " 个"
                            + (TextUtils.isEmpty(note) ? "" : "，" + note);
                    toast(msg);
                    refreshList();
                    if (failCount > 0 || !TextUtils.isEmpty(note)) {
                        StringBuilder body = new StringBuilder(msg);
                        if (failCount > 0) {
                            body.append("\n\n失败的链接：\n");
                            for (String f : failed) body.append("· ").append(f).append("\n");
                        }
                        showInfoDialog("导入结果", body.toString());
                    }
                    return;
                }
                if (!TextUtils.isEmpty(note)) toast(note);
                // 所有入口（文件/粘贴/分享/打开方式）单个导入保存后立刻切到新源，
                // 不再停在旧站源要手动点列表；批量导入留在列表方便继续管理。
                if (done == 1 && added.size() == 1) {
                    // 第七十一刀：导入成功与正在打开合并成一条短提示，不再两条排队。
                    toastShort("导入成功，正在打开「" + added.get(0).name + "」");
                    useLocalQuiet(added.get(0));
                } else {
                    toast("导入成功 " + done + " 个，点列表行即可使用");
                    refreshList();
                }
            });
        }).start();
    }

    // ---------- 圆角 Dialog ----------

    private interface DialogAction {
        /** @return true 关闭弹窗，false 留在弹窗（如校验没过） */
        boolean run();
    }

    /** 透明窗底 + 圆角20深色盒 + 宽88%。 */
    private AlertDialog showRoundedDialog(String title, View content, String positiveText, DialogAction action) {
        return showRoundedDialog(title, content, positiveText, action, null);
    }

    private AlertDialog showRoundedDialog(String title, View content, String positiveText, DialogAction action, Runnable onCancel) {
        final AlertDialog[] holder = new AlertDialog[1];
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        Button cancel = cancelButton(v -> {
            if (onCancel != null) onCancel.run();
            if (holder[0] != null) holder[0].dismiss();
        });
        Button positive = button(positiveText, v -> {
            if (action.run() && holder[0] != null) holder[0].dismiss();
        });
        LinearLayout.LayoutParams half = new LinearLayout.LayoutParams(0, dp(48), 1);
        half.rightMargin = dp(6);
        row.addView(cancel, half);
        LinearLayout.LayoutParams half2 = new LinearLayout.LayoutParams(0, dp(48), 1);
        half2.leftMargin = dp(6);
        row.addView(positive, half2);
        holder[0] = showBox(title, content, row);
        if (holder[0] != null && onCancel != null) holder[0].setOnCancelListener(d -> onCancel.run());
        return holder[0];
    }

    /** 小窗体：内容区限高滚动，标题与底部按钮固定，源再多也看得见按钮。 */
    private AlertDialog showBox(String title, View content, View buttonRow) {
        if (isFinishing() || isDestroyed()) return null;
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setBackground(rounded(DIALOG_BG, 20));
        applyRoundedOutline(box, 20);
        box.setPadding(dp(20), dp(20), dp(20), dp(16));
        box.addView(text(title, 18, FG, true));
        ScrollView contentScroll = new ScrollView(this);
        contentScroll.addView(content);
        int maxContent = (int) (getResources().getDisplayMetrics().heightPixels * 0.52f);
        LinearLayout.LayoutParams contentLp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        contentLp.topMargin = dp(6);
        contentScroll.setLayoutParams(contentLp);
        content.measure(View.MeasureSpec.makeMeasureSpec((int) (getResources().getDisplayMetrics().widthPixels * 0.88f) - dp(40), View.MeasureSpec.AT_MOST),
                View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED));
        if (content.getMeasuredHeight() > maxContent) {
            contentLp.height = maxContent;
            contentScroll.setLayoutParams(contentLp);
        }
        box.addView(contentScroll);
        if (buttonRow != null) {
            LinearLayout.LayoutParams rowLp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            rowLp.topMargin = dp(18);
            box.addView(buttonRow, rowLp);
        }
        AlertDialog dialog = new AlertDialog.Builder(this).setView(box).create();
        dialog.show();
        Window window = dialog.getWindow();
        if (window != null) {
            window.setBackgroundDrawable(new ColorDrawable(Color.TRANSPARENT));
            window.setElevation(0);
            int width = (int) (getResources().getDisplayMetrics().widthPixels * 0.88f);
            window.setLayout(width, ViewGroup.LayoutParams.WRAP_CONTENT);
        }
        return dialog;
    }

    // ---------- 第九十刀海阔小程序 ----------

    private void switchTab(boolean hiker) {
        hikerTab = hiker;
        if (localTabBtn != null) paintTab(localTabBtn, !hiker);
        if (hikerTabBtn != null) paintTab(hikerTabBtn, hiker);
        if (localPageBox != null) localPageBox.setVisibility(hiker ? View.GONE : View.VISIBLE);
        if (hikerPageBox != null) hikerPageBox.setVisibility(hiker ? View.VISIBLE : View.GONE);
        if (hiker) renderHikerList();
    }

    private LinearLayout buildHikerPage() {
        LinearLayout page = new LinearLayout(this);
        page.setOrientation(LinearLayout.VERTICAL);

        LinearLayout card = new LinearLayout(this);
        card.setOrientation(LinearLayout.VERTICAL);
        card.setBackground(cardBg(14));
        applyRoundedOutline(card, 14);
        card.setPadding(dp(16), dp(16), dp(16), dp(16));
        LinearLayout cardTitle = new LinearLayout(this);
        cardTitle.setOrientation(LinearLayout.HORIZONTAL);
        cardTitle.setGravity(Gravity.CENTER_VERTICAL);
        cardTitle.addView(text("海阔小程序", 18, FG, true));
        cardTitle.addView(helpMark("海阔导入说明",
                "导入方式与海阔原版一致，四种：\n\n"
                        + "文件导入：选规则 JSON/文本文件（可多选合集）。\n"
                        + "云口令：粘贴「云2oooole/apidb/…」这类口令，自动取规则。\n"
                        + "粘贴 JSON：粘贴规则 JSON、规则数组或明文口令。\n"
                        + "订阅管理：添加订阅链接，一键更新全部订阅规则。\n\n"
                        + "规则独立保存在 TV/TyHiker，不与本地源和接口站源混排；同名规则重复导入按新版覆盖。\n\n"
                        + "点小程序打开规则页：首页分类、二级详情，选集点开直接播放；长按条目可收藏。跨规则搜索、收藏、历史在导入卡下方。"));
        LinearLayout.LayoutParams cardTitleLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        cardTitleLp.bottomMargin = dp(14);
        card.addView(cardTitle, cardTitleLp);

        String[][] labels = {{"文件导入", "云口令"}, {"粘贴 JSON", "订阅管理"}};
        View.OnClickListener[][] clicks = {
                {v -> hkPickFile(), v -> hkCloudDialog()},
                {v -> hkPasteDialog(), v -> hkSubscriptionDialog()}};
        for (int r = 0; r < labels.length; r++) {
            LinearLayout row = new LinearLayout(this);
            row.setOrientation(LinearLayout.HORIZONTAL);
            if (r > 0) {
                LinearLayout.LayoutParams rowLp = new LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
                rowLp.topMargin = dp(8);
                row.setLayoutParams(rowLp);
            }
            for (int i = 0; i < labels[r].length; i++) {
                LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0, dp(40), 1);
                if (i > 0) lp.leftMargin = dp(10);
                row.addView(button(labels[r][i], clicks[r][i]), lp);
            }
            card.addView(row);
        }
        page.addView(card);

        // 第九十二刀：跨规则搜索 / 收藏 / 历史次级入口行，不挤计数行。
        LinearLayout libRow = new LinearLayout(this);
        libRow.setOrientation(LinearLayout.HORIZONTAL);
        LinearLayout.LayoutParams libLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        libLp.topMargin = dp(12);
        String[] libLabels = {"跨规则搜索", "收藏", "历史"};
        View.OnClickListener[] libClicks = {
                v -> hkCrossSearchDialog(), v -> hkLibraryDialog(true), v -> hkLibraryDialog(false)};
        for (int i = 0; i < libLabels.length; i++) {
            Button libBtn = new Button(this);
            libBtn.setText(libLabels[i]);
            libBtn.setTextColor(RED);
            libBtn.setTextSize(15);
            libBtn.setAllCaps(false);
            GradientDrawable libBg = rounded(CARD, 12);
            libBg.setStroke(dp(1), STROKE);
            libBtn.setBackground(libBg);
            flattenButton(libBtn, 12);
            libBtn.setOnClickListener(libClicks[i]);
            LinearLayout.LayoutParams btnLp = new LinearLayout.LayoutParams(0, dp(42), 1);
            if (i > 0) btnLp.leftMargin = dp(10);
            libRow.addView(libBtn, btnLp);
        }
        page.addView(libRow, libLp);

        LinearLayout headRow = new LinearLayout(this);
        headRow.setOrientation(LinearLayout.HORIZONTAL);
        headRow.setGravity(Gravity.CENTER_VERTICAL);
        LinearLayout.LayoutParams headLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        headLp.topMargin = dp(22);
        headLp.bottomMargin = dp(10);
        hikerCountText = text("已导入小程序", 16, FG, true);
        hikerCountText.setSingleLine(true);
        hikerCountText.setEllipsize(TextUtils.TruncateAt.END);
        headRow.addView(hikerCountText,
                new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
        page.addView(headRow, headLp);

        hikerSearchInput = input("搜索小程序");
        hikerSearchInput.setSingleLine(true);
        GradientDrawable searchBg = rounded(INPUT_BG, 12);
        searchBg.setStroke(dp(1), STROKE);
        hikerSearchInput.setBackground(searchBg);
        applyRoundedOutline(hikerSearchInput, 12);
        hikerSearchInput.setPadding(dp(14), dp(12), dp(14), dp(12));
        LinearLayout.LayoutParams searchLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(48));
        searchLp.bottomMargin = dp(12);
        hikerSearchInput.addTextChangedListener(new TextWatcher() {
            @Override public void beforeTextChanged(CharSequence s, int a, int b, int c) { }
            @Override public void onTextChanged(CharSequence s, int a, int b, int c) { renderHikerList(); }
            @Override public void afterTextChanged(Editable s) { }
        });
        page.addView(hikerSearchInput, searchLp);

        hikerListBox = new LinearLayout(this);
        hikerListBox.setOrientation(LinearLayout.VERTICAL);
        page.addView(hikerListBox);
        return page;
    }

    private void renderHikerList() {
        if (hikerListBox == null) return;
        List<HkRuleStore.Rule> rules = HkRuleStore.loadRules(this);
        String query = hikerSearchInput == null ? "" : hikerSearchInput.getText().toString().trim();
        if (hikerCountText != null) {
            hikerCountText.setText(rules.isEmpty() ? "已导入小程序" : "已导入小程序（" + rules.size() + "）");
        }
        hikerListBox.removeAllViews();
        int shown = 0;
        for (HkRuleStore.Rule rule : rules) {
            if (!query.isEmpty()
                    && !rule.title.contains(query)
                    && !rule.author.contains(query)
                    && !rule.group.contains(query)) continue;
            shown++;
            LinearLayout row = new LinearLayout(this);
            row.setOrientation(LinearLayout.HORIZONTAL);
            row.setGravity(Gravity.CENTER_VERTICAL);
            row.setBackground(cardBg(14));
            applyRoundedOutline(row, 14);
            row.setPadding(dp(16), dp(12), dp(8), dp(12));
            LinearLayout info = new LinearLayout(this);
            info.setOrientation(LinearLayout.VERTICAL);
            TextView name = text(rule.title, 16, FG, true);
            name.setSingleLine(true);
            name.setEllipsize(TextUtils.TruncateAt.END);
            info.addView(name);
            String meta = hkMeta(rule);
            if (!meta.isEmpty()) {
                TextView metaText = text(meta, 12, FG2, false);
                metaText.setSingleLine(true);
                metaText.setEllipsize(TextUtils.TruncateAt.END);
                LinearLayout.LayoutParams metaLp = new LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
                metaLp.topMargin = dp(3);
                info.addView(metaText, metaLp);
            }
            row.addView(info, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
            TextView delete = text("删除", 13, RED, false);
            delete.setGravity(Gravity.CENTER);
            delete.setPadding(dp(12), dp(8), dp(12), dp(8));
            delete.setOnClickListener(v -> hkConfirmDelete(rule));
            row.addView(delete);
            row.setOnClickListener(v -> HkRuleActivity.start(this, rule.title));
            row.setOnLongClickListener(v -> {
                hkRuleDetail(rule);
                return true;
            });
            LinearLayout.LayoutParams rowLp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            rowLp.bottomMargin = dp(10);
            hikerListBox.addView(row, rowLp);
        }
        if (shown == 0) {
            TextView empty = text(rules.isEmpty()
                    ? "还没有小程序，点上方四种导入方式添加规则"
                    : "没有匹配的小程序", 14, FG2, false);
            empty.setGravity(Gravity.CENTER);
            empty.setPadding(dp(8), dp(28), dp(8), dp(28));
            hikerListBox.addView(empty);
        }
    }

    private String hkMeta(HkRuleStore.Rule rule) {
        StringBuilder sb = new StringBuilder();
        if (!rule.author.isEmpty()) sb.append(rule.author);
        if (!rule.version.isEmpty()) {
            if (sb.length() > 0) sb.append(" · ");
            sb.append("v").append(rule.version);
        }
        if (!rule.group.isEmpty()) {
            if (sb.length() > 0) sb.append(" · ");
            sb.append(rule.group);
        }
        return sb.toString();
    }

    /** 收藏/历史弹窗：点行直达条目，右侧删除，历史可清空。 */
    private void hkLibraryDialog(boolean favorite) {
        List<HkLibraryStore.Entry> entries = favorite
                ? HkLibraryStore.favorites(this) : HkLibraryStore.history(this);
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        final AlertDialog[] holder = new AlertDialog[1];
        if (entries.isEmpty()) {
            box.addView(text(favorite
                    ? "还没有收藏。规则页长按条目可收藏。"
                    : "还没有历史。打开详情或播放后自动记录。", 14, FG2, false));
        }
        for (HkLibraryStore.Entry entry : entries) {
            LinearLayout row = new LinearLayout(this);
            row.setOrientation(LinearLayout.HORIZONTAL);
            row.setGravity(Gravity.CENTER_VERTICAL);
            row.setPadding(0, dp(8), 0, dp(8));
            LinearLayout info = new LinearLayout(this);
            info.setOrientation(LinearLayout.VERTICAL);
            TextView name = text(entry.title, 15, FG, true);
            name.setSingleLine(true);
            name.setEllipsize(TextUtils.TruncateAt.END);
            info.addView(name);
            TextView meta = text(entry.ruleTitle, 12, FG2, false);
            meta.setSingleLine(true);
            meta.setEllipsize(TextUtils.TruncateAt.END);
            info.addView(meta);
            row.addView(info, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
            TextView delete = text("删除", 13, RED, false);
            delete.setPadding(dp(12), dp(8), dp(4), dp(8));
            delete.setOnClickListener(v -> {
                HkLibraryStore.remove(this, favorite, entry);
                if (holder[0] != null) holder[0].dismiss();
                hkLibraryDialog(favorite);
            });
            row.addView(delete);
            row.setOnClickListener(v -> {
                if (holder[0] != null) holder[0].dismiss();
                HkRuleActivity.startItem(this, entry.ruleTitle, entry.title, entry.url, entry.picUrl);
            });
            box.addView(row);
        }
        LinearLayout buttons = new LinearLayout(this);
        buttons.setOrientation(LinearLayout.HORIZONTAL);
        if (!favorite && !entries.isEmpty()) {
            Button clear = cancelButton(v -> {
                HkLibraryStore.clear(this, false);
                if (holder[0] != null) holder[0].dismiss();
                toastShort("历史已清空");
            });
            clear.setText("清空历史");
            buttons.addView(clear, new LinearLayout.LayoutParams(0, dp(48), 1));
        }
        Button ok = button("知道了", v -> {
            if (holder[0] != null) holder[0].dismiss();
        });
        LinearLayout.LayoutParams okLp = new LinearLayout.LayoutParams(0, dp(48), 1);
        if (buttons.getChildCount() > 0) okLp.leftMargin = dp(10);
        buttons.addView(ok, okLp);
        holder[0] = showBox(favorite ? "收藏" : "历史", box, buttons);
    }

    /** 跨规则搜索：可搜索规则并发跑第一页，增量出结果，点条目直达。 */
    private void hkCrossSearchDialog() {
        List<HkRuleStore.Rule> all = HkRuleStore.loadRules(this);
        List<HkRuleStore.Rule> searchable = new ArrayList<>();
        for (HkRuleStore.Rule rule : all) if (HkEngine.searchable(rule)) searchable.add(rule);
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        LinearLayout searchRow = new LinearLayout(this);
        searchRow.setOrientation(LinearLayout.HORIZONTAL);
        searchRow.setGravity(Gravity.CENTER_VERTICAL);
        EditText edit = input("输入片名，搜全部小程序");
        edit.setSingleLine(true);
        searchRow.addView(edit, new LinearLayout.LayoutParams(0, dp(48), 1));
        TextView status = text(searchable.isEmpty()
                ? "没有可搜索的小程序"
                : "可搜索小程序 " + searchable.size() + "/" + all.size(), 13, FG2, false);
        LinearLayout results = new LinearLayout(this);
        results.setOrientation(LinearLayout.VERTICAL);
        ScrollView resultScroll = new ScrollView(this);
        resultScroll.addView(results);
        final AlertDialog[] holder = new AlertDialog[1];
        final int[] generation = {0};
        Button searchBtn = button("搜索", v -> {
            String keyword = edit.getText().toString().trim();
            if (keyword.isEmpty()) {
                toastShort("先输入片名");
                return;
            }
            int gen = ++generation[0];
            results.removeAllViews();
            status.setText("搜索中 0/" + searchable.size());
            java.util.concurrent.ExecutorService pool =
                    java.util.concurrent.Executors.newFixedThreadPool(4, r -> {
                        Thread thread = new Thread(r, "hk-search");
                        thread.setDaemon(true);
                        return thread;
                    });
            java.util.concurrent.atomic.AtomicInteger done = new java.util.concurrent.atomic.AtomicInteger();
            java.util.concurrent.atomic.AtomicInteger failed = new java.util.concurrent.atomic.AtomicInteger();
            long deadline = System.currentTimeMillis() + 20000;
            Context appContext = getApplicationContext();
            for (HkRuleStore.Rule rule : searchable) {
                pool.execute(() -> {
                    if (gen != generation[0] || System.currentTimeMillis() > deadline) return;
                    HkEngine.Result result;
                    try {
                        result = HkEngine.search(appContext, rule, keyword, 1);
                    } catch (Throwable e) {
                        result = new HkEngine.Result();
                        result.error = String.valueOf(e.getMessage());
                    }
                    List<HkEngine.Item> items = new ArrayList<>();
                    java.util.Set<String> seen = new java.util.HashSet<>();
                    for (HkEngine.Item item : result.items) {
                        String url = item.url == null ? "" : item.url.trim();
                        String col = item.colType == null ? "" : item.colType;
                        if (url.isEmpty() || url.equals("hiker://empty")
                                || url.startsWith("toast://") || url.startsWith("copy://")
                                || col.equals("input") || col.equals("scroll_button")
                                || col.startsWith("line") || col.equals("blank_block")) continue;
                        if (item.title == null || item.title.trim().isEmpty()) continue;
                        if (seen.add(item.title + "\n" + url)) items.add(item);
                        if (items.size() >= 30) break;
                    }
                    boolean bad = !result.error.isEmpty() && items.isEmpty();
                    runOnUiThread(() -> {
                        if (gen != generation[0] || isFinishing() || isDestroyed()) return;
                        int finished = done.incrementAndGet();
                        if (bad) failed.incrementAndGet();
                        status.setText("搜索中 " + finished + "/" + searchable.size()
                                + (failed.get() > 0 ? " · 失败 " + failed.get() : ""));
                        if (!items.isEmpty()) {
                            TextView head = text(rule.title + "（" + items.size() + "）", 14, RED, true);
                            head.setPadding(0, dp(12), 0, dp(4));
                            head.setOnClickListener(hv -> {
                                generation[0]++;
                                if (holder[0] != null) holder[0].dismiss();
                                HkRuleActivity.startSearch(this, rule.title, keyword);
                            });
                            results.addView(head);
                            for (HkEngine.Item item : items) {
                                TextView line = text(item.title.trim()
                                        + (item.desc == null || item.desc.trim().isEmpty()
                                        ? "" : "  " + item.desc.trim()), 14, FG, false);
                                line.setSingleLine(true);
                                line.setEllipsize(TextUtils.TruncateAt.END);
                                line.setPadding(dp(4), dp(8), dp(4), dp(8));
                                line.setOnClickListener(lv -> {
                                    generation[0]++;
                                    if (holder[0] != null) holder[0].dismiss();
                                    HkRuleActivity.startItem(this, rule.title,
                                            item.title.trim(), item.url.trim(), item.picUrl);
                                });
                                results.addView(line);
                            }
                        }
                        if (finished >= searchable.size()) {
                            status.setText("搜索完成 " + finished + "/" + searchable.size()
                                    + (failed.get() > 0 ? " · 失败 " + failed.get() : "")
                                    + (results.getChildCount() == 0 ? " · 没有结果" : ""));
                            pool.shutdown();
                        }
                    });
                });
            }
        });
        LinearLayout.LayoutParams searchBtnLp = new LinearLayout.LayoutParams(dp(76), dp(48));
        searchBtnLp.leftMargin = dp(10);
        searchRow.addView(searchBtn, searchBtnLp);
        box.addView(searchRow);
        LinearLayout.LayoutParams statusLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        statusLp.topMargin = dp(10);
        box.addView(status, statusLp);
        box.addView(resultScroll, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(380)));
        LinearLayout buttons = new LinearLayout(this);
        buttons.setOrientation(LinearLayout.HORIZONTAL);
        Button close = cancelButton(v -> {
            generation[0]++;
            if (holder[0] != null) holder[0].dismiss();
        });
        buttons.addView(close, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(48)));
        holder[0] = showBox("跨规则搜索", box, buttons);
    }

    private void hkRuleDetail(HkRuleStore.Rule rule) {
        StringBuilder body = new StringBuilder();
        if (!rule.author.isEmpty()) body.append("作者：").append(rule.author).append("\n");
        if (!rule.version.isEmpty()) body.append("版本：").append(rule.version).append("\n");
        if (!rule.group.isEmpty()) body.append("分组：").append(rule.group).append("\n");
        if (!rule.type.isEmpty()) body.append("类型：").append(rule.type).append("\n");
        if (!rule.colType.isEmpty()) body.append("版式：").append(rule.colType).append("\n");
        if (!rule.url.isEmpty()) body.append("首页：").append(rule.url).append("\n");
        body.append("\n点列表行打开规则页，长按看本信息。");
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        final AlertDialog[] holder = new AlertDialog[1];
        Button ok = button("知道了", v -> {
            if (holder[0] != null) holder[0].dismiss();
        });
        row.addView(ok, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(48)));
        holder[0] = showBox(rule.title, text(body.toString(), 14, FG, false), row);
    }

    private void hkConfirmDelete(HkRuleStore.Rule rule) {
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        final AlertDialog[] holder = new AlertDialog[1];
        Button cancel = cancelButton(v -> {
            if (holder[0] != null) holder[0].dismiss();
        });
        row.addView(cancel, new LinearLayout.LayoutParams(0, dp(48), 1));
        Button ok = button("删除", v -> {
            if (holder[0] != null) holder[0].dismiss();
            if (HkRuleStore.deleteRule(this, rule.title)) {
                toastShort("已删除「" + rule.title + "」");
                renderHikerList();
            } else {
                toast("删除失败");
            }
        });
        LinearLayout.LayoutParams okLp = new LinearLayout.LayoutParams(0, dp(48), 1);
        okLp.leftMargin = dp(10);
        row.addView(ok, okLp);
        holder[0] = showBox("删除小程序",
                text("确定删除「" + rule.title + "」吗？规则文件一并删除。", 14, FG, false), row);
    }

    // ---------- 海阔四种导入 ----------

    private void hkPickFile() {
        Intent intent = new Intent(Intent.ACTION_OPEN_DOCUMENT);
        intent.addCategory(Intent.CATEGORY_OPENABLE);
        intent.setType("*/*");
        try {
            startActivityForResult(intent, REQ_HK_FILE);
        } catch (Exception e) {
            toast("没有可用的文件选择器");
        }
    }

    private void hkReadFile(Uri uri) {
        toastShort("正在读取规则文件…");
        new Thread(() -> {
            String content = "";
            try (InputStream in = getContentResolver().openInputStream(uri)) {
                if (in != null) {
                    ByteArrayOutputStream out = new ByteArrayOutputStream();
                    byte[] buf = new byte[8192];
                    int n;
                    while ((n = in.read(buf)) > 0) {
                        out.write(buf, 0, n);
                        if (out.size() > 5 * 1024 * 1024) break;
                    }
                    content = new String(out.toByteArray(), StandardCharsets.UTF_8);
                }
            } catch (Exception ignored) {
            }
            String body = content;
            runOnUiThread(() -> hkImportText(body, "文件导入"));
        }).start();
    }

    private void hkCloudDialog() {
        EditText edit = input("粘贴云口令，可一批多条，如 云2oooole/apidb/…");
        edit.setMinLines(2);
        hkInputDialog("云口令导入", edit, "导入", () -> {
            String password = edit.getText().toString().trim();
            if (password.isEmpty()) {
                toast("先粘贴云口令");
                return;
            }
            hkFetchAndImport(() -> HkRuleStore.fetchCloudAll(password), "云口令");
        });
    }

    private void hkPasteDialog() {
        EditText edit = input("粘贴规则 JSON / 规则数组 / 明文口令");
        edit.setMinLines(5);
        hkInputDialog("粘贴 JSON 导入", edit, "导入", () -> {
            String body = edit.getText().toString().trim();
            if (body.isEmpty()) {
                toast("先粘贴规则内容");
                return;
            }
            if (HkRuleStore.hasCloudPassword(body)) {
                hkFetchAndImport(() -> HkRuleStore.fetchCloudAll(body), "云口令");
            } else {
                hkImportText(body, "粘贴 JSON");
            }
        });
    }

    private interface HkFetcher {
        String fetch() throws Exception;
    }

    private void hkFetchAndImport(HkFetcher fetcher, String source) {
        toastShort("正在取规则…");
        new Thread(() -> {
            try {
                String body = fetcher.fetch();
                runOnUiThread(() -> hkImportText(body, source));
            } catch (Exception e) {
                String msg = e.getMessage() == null ? "取规则失败" : e.getMessage();
                runOnUiThread(() -> toast(source + "失败：" + msg));
            }
        }).start();
    }

    /** 解析导入文本 → 确认窗（显示规则名/作者/版本）→ 落盘。 */
    private void hkImportText(String body, String source) {
        List<HkRuleStore.Rule> rules = HkRuleStore.parseRules(body);
        if (rules.isEmpty()) {
            toast(source + "：没解析出海阔规则，检查内容是否完整");
            return;
        }
        StringBuilder sb = new StringBuilder();
        for (HkRuleStore.Rule rule : rules) {
            sb.append("· ").append(rule.title);
            String meta = hkMeta(rule);
            if (!meta.isEmpty()) sb.append("（").append(meta).append("）");
            sb.append("\n");
        }
        sb.append("\n共 ").append(rules.size()).append(" 条，同名规则按新版覆盖。");
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        box.addView(text(sb.toString(), 14, FG, false));
        EditText groupEdit = input("选择分类（可空，填了规则进该分组）");
        groupEdit.setSingleLine(true);
        LinearLayout.LayoutParams groupLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        groupLp.topMargin = dp(12);
        box.addView(groupEdit, groupLp);
        java.util.Set<String> groups = new java.util.LinkedHashSet<>();
        for (HkRuleStore.Rule existing : HkRuleStore.loadRules(this)) {
            if (!existing.group.isEmpty()) groups.add(existing.group);
        }
        for (HkRuleStore.Rule incoming : rules) {
            if (!incoming.group.isEmpty()) groups.add(incoming.group);
        }
        if (!groups.isEmpty()) {
            LinearLayout chips = new LinearLayout(this);
            chips.setOrientation(LinearLayout.HORIZONTAL);
            chips.setPadding(0, dp(8), 0, 0);
            for (String group : groups) {
                TextView chip = text(group, 13, FG, false);
                chip.setSingleLine(true);
                chip.setBackground(rounded(CHIP_BG, 14));
                chip.setPadding(dp(12), dp(6), dp(12), dp(6));
                chip.setOnClickListener(v -> groupEdit.setText(group));
                LinearLayout.LayoutParams chipLp = new LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
                chipLp.rightMargin = dp(8);
                chips.addView(chip, chipLp);
            }
            HorizontalScrollView chipScroll = new HorizontalScrollView(this);
            chipScroll.setHorizontalScrollBarEnabled(false);
            chipScroll.addView(chips);
            box.addView(chipScroll);
        }
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        final AlertDialog[] holder = new AlertDialog[1];
        Button cancel = cancelButton(v -> {
            if (holder[0] != null) holder[0].dismiss();
        });
        row.addView(cancel, new LinearLayout.LayoutParams(0, dp(48), 1));
        Button ok = button("导入", v -> {
            if (holder[0] != null) holder[0].dismiss();
            try {
                String chosenGroup = groupEdit.getText().toString().trim();
                if (!chosenGroup.isEmpty()) {
                    for (HkRuleStore.Rule incoming : rules) {
                        incoming.group = chosenGroup;
                        try { incoming.raw.put("group", chosenGroup); } catch (Exception ignored) {}
                    }
                }
                HkRuleStore.ImportResult result = HkRuleStore.importRules(this, rules);
                toastShort("导入完成：新增 " + result.added.size()
                        + "，更新 " + result.updated.size()
                        + (result.skipped > 0 ? "，跳过 " + result.skipped : ""));
                switchTab(true);
                renderHikerList();
            } catch (Exception e) {
                toast("保存规则失败：" + e.getMessage());
            }
        });
        LinearLayout.LayoutParams okLp = new LinearLayout.LayoutParams(0, dp(48), 1);
        okLp.leftMargin = dp(10);
        row.addView(ok, okLp);
        holder[0] = showBox(source + "确认", box, row);
    }

    private void hkSubscriptionDialog() {
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        List<String> subs = HkRuleStore.loadSubscriptions(this);
        if (subs.isEmpty()) {
            box.addView(text("还没有订阅，添加订阅链接后可一键更新全部规则。", 14, FG2, false));
        }
        final AlertDialog[] holder = new AlertDialog[1];
        for (String sub : subs) {
            LinearLayout row = new LinearLayout(this);
            row.setOrientation(LinearLayout.HORIZONTAL);
            row.setGravity(Gravity.CENTER_VERTICAL);
            TextView label = text(sub, 13, FG, false);
            label.setSingleLine(true);
            label.setEllipsize(TextUtils.TruncateAt.END);
            row.addView(label, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
            TextView update = text("更新", 13, RED, true);
            update.setPadding(dp(10), dp(8), dp(4), dp(8));
            update.setOnClickListener(v -> {
                if (holder[0] != null) holder[0].dismiss();
                hkFetchAndImport(() -> HkRuleStore.fetchSubscription(sub), "订阅更新");
            });
            row.addView(update);
            TextView delete = text("删除", 13, FG2, false);
            delete.setPadding(dp(10), dp(8), dp(4), dp(8));
            delete.setOnClickListener(v -> {
                List<String> next = HkRuleStore.loadSubscriptions(this);
                next.remove(sub);
                try {
                    HkRuleStore.saveSubscriptions(this, next);
                    toastShort("订阅已删除");
                } catch (Exception e) {
                    toast("删除订阅失败");
                }
                if (holder[0] != null) holder[0].dismiss();
                hkSubscriptionDialog();
            });
            row.addView(delete);
            LinearLayout.LayoutParams rowLp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            rowLp.topMargin = dp(6);
            box.addView(row, rowLp);
        }
        EditText edit = input("订阅链接 http(s)://… 或云口令");
        edit.setSingleLine(true);
        LinearLayout.LayoutParams editLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        editLp.topMargin = dp(14);
        box.addView(edit, editLp);

        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        Button cancel = cancelButton(v -> {
            if (holder[0] != null) holder[0].dismiss();
        });
        row.addView(cancel, new LinearLayout.LayoutParams(0, dp(48), 1));
        Button updateAll = button("更新全部", v -> {
            List<String> all = HkRuleStore.loadSubscriptions(this);
            if (all.isEmpty()) {
                toast("先添加订阅");
                return;
            }
            if (holder[0] != null) holder[0].dismiss();
            hkUpdateAllSubscriptions(all);
        });
        LinearLayout.LayoutParams allLp = new LinearLayout.LayoutParams(0, dp(48), 1);
        allLp.leftMargin = dp(10);
        row.addView(updateAll, allLp);
        Button add = button("添加并更新", v -> {
            String url = edit.getText().toString().trim();
            if (url.isEmpty()) {
                toast("先填订阅链接");
                return;
            }
            List<String> next = HkRuleStore.loadSubscriptions(this);
            if (!next.contains(url)) next.add(url);
            try {
                HkRuleStore.saveSubscriptions(this, next);
            } catch (Exception e) {
                toast("保存订阅失败");
                return;
            }
            if (holder[0] != null) holder[0].dismiss();
            hkFetchAndImport(() -> HkRuleStore.fetchSubscription(url), "订阅更新");
        });
        LinearLayout.LayoutParams addLp = new LinearLayout.LayoutParams(0, dp(48), 1);
        addLp.leftMargin = dp(10);
        row.addView(add, addLp);
        holder[0] = showBox("订阅管理", box, row);
    }

    private void hkUpdateAllSubscriptions(List<String> subs) {
        toastShort("正在更新 " + subs.size() + " 个订阅…");
        new Thread(() -> {
            List<HkRuleStore.Rule> all = new ArrayList<>();
            int failed = 0;
            for (String sub : subs) {
                try {
                    all.addAll(HkRuleStore.parseRules(HkRuleStore.fetchSubscription(sub)));
                } catch (Exception e) {
                    failed++;
                }
            }
            int failedCount = failed;
            runOnUiThread(() -> {
                if (all.isEmpty()) {
                    toast("订阅更新：没取到规则" + (failedCount > 0 ? "（" + failedCount + " 个订阅失败）" : ""));
                } else {
                    hkImportText(joinRulesJson(all),
                            "订阅更新" + (failedCount > 0 ? "（" + failedCount + " 个失败）" : ""));
                }
            });
        }).start();
    }

    private String joinRulesJson(List<HkRuleStore.Rule> rules) {
        JSONArray array = new JSONArray();
        for (HkRuleStore.Rule rule : rules) array.put(rule.raw);
        return array.toString();
    }

    private void hkInputDialog(String title, EditText edit, String okLabel, Runnable onOk) {
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        final AlertDialog[] holder = new AlertDialog[1];
        Button cancel = cancelButton(v -> {
            if (holder[0] != null) holder[0].dismiss();
        });
        row.addView(cancel, new LinearLayout.LayoutParams(0, dp(48), 1));
        Button ok = button(okLabel, v -> {
            if (holder[0] != null) holder[0].dismiss();
            onOk.run();
        });
        LinearLayout.LayoutParams okLp = new LinearLayout.LayoutParams(0, dp(48), 1);
        okLp.leftMargin = dp(10);
        row.addView(ok, okLp);
        holder[0] = showBox(title, edit, row);
    }

    /** 单例提示：新提示立刻替换旧提示，不再排队慢半拍叠一起。 */
    private void toast(String s) {
        showToast(s, Toast.LENGTH_LONG);
    }

    /** 导入/切换类短提示：页面打开即消失，不挂着盖按钮。 */
    private void toastShort(String s) {
        showToast(s, Toast.LENGTH_SHORT);
    }

    private void showToast(String s, int duration) {
        if (currentToast != null) currentToast.cancel();
        currentToast = Toast.makeText(this, s, duration);
        currentToast.show();
    }
}
