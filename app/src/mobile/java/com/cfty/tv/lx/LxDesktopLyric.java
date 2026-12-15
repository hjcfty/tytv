package com.cfty.tv.lx;

import android.app.Service;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.graphics.Color;
import android.graphics.PixelFormat;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.net.Uri;
import android.os.Build;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.provider.Settings;
import android.util.DisplayMetrics;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewGroup;
import android.view.WindowManager;
import android.widget.BaseAdapter;
import android.widget.LinearLayout;
import android.widget.ListView;
import android.widget.TextView;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 落雪桌面歌词：悬浮窗 Service（WindowManager overlay）。
 *
 * 用法（界面层）：
 * <pre>
 * if (!LxDesktopLyric.canDraw(context)) {
 *     // 引导用户去系统设置开启悬浮窗权限，回来后再 start
 *     context.startActivity(LxDesktopLyric.permissionIntent(context));
 * } else {
 *     LxDesktopLyric.start(context); // 开
 *     LxDesktopLyric.stop(context);  // 关
 * }
 * </pre>
 *
 * 监听 LxPlayer（addListener，不占用界面主监听），切歌自动拉歌词（LxApi.lyric），
 * 300ms 轮询播放进度同步高亮滚动。标题栏可拖动，带上一首/播放暂停/下一首/关闭按钮。
 * 播放本身有 LxPlayService 前台服务保活，本服务不另起前台通知；
 * 请在应用前台时 start（后台启动普通 Service 会被系统限制）。
 *
 * 设置（LxStore settings.json，官方键名，服务启动与 refreshSettings 时现读生效）：
 * desktopLyric.enable 开关 / isLock 锁定不可拖 / showToggleAnima 切换动画 /
 * isSingleLine 单行 / style.lyricPlayedColor 已播放色 / style.lyricUnplayColor 未播放色 /
 * style.lyricShadowColor 阴影色（颜色存字符串，rgba()/rgb()/#hex 都能解析）/
 * style.fontSize 字号（100~500，180 对应当前行 16sp 线性映射）/
 * width 窗口百分比宽度（10~100）/ maxLineNum 最大行数（1~8）/
 * style.opacity 字体透明度（10~100）/ textPosition.x 水平对齐 left|center|right /
 * textPosition.y 垂直对齐 top|center|bottom（当前行在多行窗口中的位置）/
 * position.x、position.y 窗口位置（拖动松手保存；旧版存 SharedPreferences
 * lx_desktop_lyric 的 x/y，settings 无位置时自动迁移过来）。
 *
 * 设置页改完任意桌面歌词键后调用 refreshSettings(context) 即时刷新悬浮窗：
 * enable 开且有权限则启动/刷新样式，enable 关则关闭悬浮窗。
 * start()/stop()/悬浮窗关闭按钮会同步回写 desktopLyric.enable，
 * 旧开关 UI 与设置页状态保持一致；enable 开着时进程被杀后系统重启服务
 * 也会按设置恢复悬浮窗。
 */
public class LxDesktopLyric extends Service {

    // ---------- settings 键（官方键名） ----------
    public static final String KEY_ENABLE = "desktopLyric.enable";
    public static final String KEY_LOCK = "desktopLyric.isLock";
    public static final String KEY_TOGGLE_ANIMA = "desktopLyric.showToggleAnima";
    public static final String KEY_SINGLE_LINE = "desktopLyric.isSingleLine";
    public static final String KEY_PLAYED_COLOR = "desktopLyric.style.lyricPlayedColor";
    public static final String KEY_UNPLAY_COLOR = "desktopLyric.style.lyricUnplayColor";
    public static final String KEY_SHADOW_COLOR = "desktopLyric.style.lyricShadowColor";
    public static final String KEY_FONT_SIZE = "desktopLyric.style.fontSize";
    public static final String KEY_WIDTH = "desktopLyric.width";
    public static final String KEY_MAX_LINE_NUM = "desktopLyric.maxLineNum";
    public static final String KEY_OPACITY = "desktopLyric.style.opacity";
    public static final String KEY_TEXT_X = "desktopLyric.textPosition.x";
    public static final String KEY_TEXT_Y = "desktopLyric.textPosition.y";
    public static final String KEY_POSITION_X = "desktopLyric.position.x";
    public static final String KEY_POSITION_Y = "desktopLyric.position.y";

    /** 官方默认值（颜色字符串原样，解析见 parseLyricColor）。 */
    public static final String DEFAULT_PLAYED_COLOR = "rgba(7,197,86,1)";
    public static final String DEFAULT_UNPLAY_COLOR = "rgba(255,255,255,1)";
    public static final String DEFAULT_SHADOW_COLOR = "rgba(0,0,0,0.6)";

    /** 旧版位置存储（只读迁移用，新位置一律写 settings）。 */
    private static final String PREFS = "lx_desktop_lyric";
    private static final String ACTION_REFRESH = "com.cfty.tv.lx.DESKTOP_LYRIC_REFRESH";
    private static volatile boolean running;

    /** 开关状态变化监听（设置页开关/播放页图标即时刷新，changes32）。 */
    private static final java.util.List<Runnable> STATE_LISTENERS =
            new java.util.concurrent.CopyOnWriteArrayList<>();

    public static void addStateListener(Runnable listener) {
        if (listener != null && !STATE_LISTENERS.contains(listener)) {
            STATE_LISTENERS.add(listener);
        }
    }

    public static void removeStateListener(Runnable listener) {
        STATE_LISTENERS.remove(listener);
    }

    private static void notifyStateChanged() {
        for (Runnable listener : STATE_LISTENERS) {
            try {
                listener.run();
            } catch (Exception ignored) {
            }
        }
    }

    private final Handler mainHandler = new Handler(Looper.getMainLooper());
    private final List<LyricLine> lines = new ArrayList<>();
    private WindowManager windowManager;
    private WindowManager.LayoutParams params;
    private LinearLayout rootView;
    private TextView titleView;
    private TextView playButton;
    private ListView lyricList;
    private TextView singleView;
    private LyricAdapter adapter;

    // 设置快照（loadSettings 现读，applySettings 落到窗口；ticker/adapter 只读这里）
    private boolean settingEnable;
    private boolean settingLock;
    private boolean settingToggleAnima = true;
    private boolean settingSingleLine;
    private int settingPlayedColor = parseLyricColor(DEFAULT_PLAYED_COLOR, 0xFF07C556);
    private int settingUnplayColor = parseLyricColor(DEFAULT_UNPLAY_COLOR, Color.WHITE);
    private int settingShadowColor = parseLyricColor(DEFAULT_SHADOW_COLOR, 0x99000000);
    private int settingFontSize = 180;
    private int settingWidth = 100;
    private int settingMaxLineNum = 3;
    private int settingOpacity = 100;
    private String settingTextX = "center";
    private String settingTextY = "center";
    private boolean hasSettingPosition;
    private int settingPositionX;
    private int settingPositionY;
    private LxPlayer player;
    private boolean destroyed;
    private boolean windowAdded;
    private int currentIndex = -1;
    private String currentKey = "";
    /** 代次：切歌/销毁自增，迟到的歌词加载结果据此丢弃。 */
    private int generation;

    private final LxPlayer.Listener playerListener = new LxPlayer.Listener() {
        @Override
        public void onSongChanged(LxSong song, int index) {
            if (destroyed) return;
            showSong(song);
        }

        @Override
        public void onPlayState(boolean playing) {
            if (destroyed || playButton == null) return;
            playButton.setText(playing ? "❚❚" : "▶");
        }

        @Override
        public void onError(String message) {
        }

        @Override
        public void onCompletion(LxSong song) {
        }
    };

    private final Runnable ticker = new Runnable() {
        @Override
        public void run() {
            if (destroyed) return;
            syncPosition();
            mainHandler.postDelayed(this, 300);
        }
    };

    // ---------- 静态入口 ----------

    /** 是否已获得悬浮窗权限（API 23 以下默认有）。 */
    public static boolean canDraw(Context context) {
        return Build.VERSION.SDK_INT < Build.VERSION_CODES.M
                || Settings.canDrawOverlays(context);
    }

    /** 跳转系统悬浮窗权限设置页的 Intent（引导用户开启）。 */
    public static Intent permissionIntent(Context context) {
        Intent intent = new Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                Uri.parse("package:" + context.getPackageName()));
        intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
        return intent;
    }

    /** settings 里桌面歌词开关 desktopLyric.enable 的现读值（默认关）。 */
    public static boolean isEnabledSetting(Context context) {
        return new LxStore(context).getSettingBoolean(KEY_ENABLE, false);
    }

    /**
     * 打开桌面歌词，并把 desktopLyric.enable 同步写为 true（旧开关 UI 与
     * 设置页状态一致）。无悬浮窗权限时返回 false 且不改设置
     *（界面层应先引导授权，回来后再 start）。
     */
    public static boolean start(Context context) {
        if (!canDraw(context)) return false;
        new LxStore(context).putSetting(KEY_ENABLE, true);
        notifyStateChanged();
        try {
            context.startService(new Intent(context, LxDesktopLyric.class));
            return true;
        } catch (Exception e) {
            return false;
        }
    }

    /** 关闭桌面歌词，并把 desktopLyric.enable 同步写为 false（悬浮窗关闭按钮等价于此）。 */
    public static void stop(Context context) {
        new LxStore(context).putSetting(KEY_ENABLE, false);
        context.stopService(new Intent(context, LxDesktopLyric.class));
        notifyStateChanged();
    }

    /**
     * 设置页改完桌面歌词设置后调用：现读 settings 即时生效。
     * enable 开：有悬浮窗权限则启动服务（已在运行则刷新样式/尺寸/位置），
     * 无权限返回 false 且不改设置（设置页应引导授权，授权回来再调一次）。
     * enable 关：关闭悬浮窗，返回 true。
     */
    public static boolean refreshSettings(Context context) {
        if (!isEnabledSetting(context)) {
            context.stopService(new Intent(context, LxDesktopLyric.class));
            return true;
        }
        if (!canDraw(context)) return false;
        try {
            Intent intent = new Intent(context, LxDesktopLyric.class);
            intent.setAction(ACTION_REFRESH);
            context.startService(intent);
            return true;
        } catch (Exception e) {
            return false;
        }
    }

    public static boolean isRunning() {
        return running;
    }

    /**
     * 解析歌词颜色字符串为 ARGB。支持官方两种存法：
     * rgba(r,g,b,a) / rgb(r,g,b)（a 为 0~1 小数，也容忍 0~255），
     * 以及色块的 #RGB / #RRGGBB / #AARRGGBB。解析失败返回 fallback。
     */
    public static int parseLyricColor(String value, int fallback) {
        if (value == null) return fallback;
        String s = value.trim();
        try {
            if (s.startsWith("#")) {
                String hex = s.substring(1);
                if (hex.length() == 3) {
                    int r = Integer.parseInt(hex.substring(0, 1), 16) * 17;
                    int g = Integer.parseInt(hex.substring(1, 2), 16) * 17;
                    int b = Integer.parseInt(hex.substring(2, 3), 16) * 17;
                    return Color.rgb(r, g, b);
                }
                if (hex.length() == 6) return Color.rgb(
                        Integer.parseInt(hex.substring(0, 2), 16),
                        Integer.parseInt(hex.substring(2, 4), 16),
                        Integer.parseInt(hex.substring(4, 6), 16));
                if (hex.length() == 8) return (int) Long.parseLong(hex, 16);
                return fallback;
            }
            int open = s.indexOf('(');
            int close = s.lastIndexOf(')');
            if (open < 0 || close <= open) return fallback;
            String[] parts = s.substring(open + 1, close).split(",");
            if (parts.length < 3) return fallback;
            int r = clamp255(Math.round(Float.parseFloat(parts[0].trim())));
            int g = clamp255(Math.round(Float.parseFloat(parts[1].trim())));
            int b = clamp255(Math.round(Float.parseFloat(parts[2].trim())));
            int a = 255;
            if (parts.length >= 4) {
                float alpha = Float.parseFloat(parts[3].trim());
                // 官方 a 是 0~1；大于 1 的按 0~255 理解，容忍手写备份
                a = clamp255(Math.round(alpha <= 1f ? alpha * 255f : alpha));
            }
            return Color.argb(a, r, g, b);
        } catch (Exception e) {
            return fallback;
        }
    }

    /**
     * 官方字号（100~500，默认 180）映射到当前行 sp：180 对应原有 16sp，
     * 线性比例，100→约 8.9sp、500→约 44.4sp。未播放行按 14/16 比例缩小。
     */
    public static float fontSizeToSp(int fontSize) {
        return clamp(fontSize, 100, 500) * 16f / 180f;
    }

    private static int clamp255(int value) {
        return clamp(value, 0, 255);
    }

    private static int clamp(int value, int min, int max) {
        return Math.max(min, Math.min(max, value));
    }

    // ---------- Service 生命周期 ----------

    @Override
    public IBinder onBind(Intent intent) {
        return null;
    }

    @Override
    public void onCreate() {
        super.onCreate();
        loadSettings();
        // enable 关着却被直接拉起（或粘性重启时设置已关）：不建窗口，等 onStartCommand 自停
        if (settingEnable) ensureInitialized();
    }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        loadSettings();
        if (!settingEnable) {
            stopSelf();
            return START_NOT_STICKY;
        }
        if (!canDraw(this)) {
            // 权限被收回：自停但不改 enable，重新授权后 refreshSettings 可恢复
            stopSelf();
            return START_NOT_STICKY;
        }
        ensureInitialized();
        applySettings();
        if (!windowAdded) addWindow();
        showSong(player.currentSong());
        return START_STICKY;
    }

    /** 建窗口/挂播放器监听（只做一次；enable 关时 onCreate 跳过、之后开启再补）。 */
    private void ensureInitialized() {
        if (rootView != null) return;
        destroyed = false;
        running = true;
        windowManager = (WindowManager) getSystemService(WINDOW_SERVICE);
        player = LxPlayer.get(this);
        player.addListener(playerListener);
        buildWindow();
        applySettings();
        mainHandler.removeCallbacks(ticker);
        mainHandler.post(ticker);
        showSong(player.currentSong());
    }

    @Override
    public void onDestroy() {
        destroyed = true;
        generation++;
        running = false;
        notifyStateChanged();
        mainHandler.removeCallbacks(ticker);
        if (player != null) player.removeListener(playerListener);
        removeWindow();
        super.onDestroy();
    }

    // ---------- 设置读取与生效 ----------

    /** 现读 settings 到快照字段（每次读文件，只在启动/刷新时调，不进 ticker）。 */
    private void loadSettings() {
        LxStore store = new LxStore(this);
        settingEnable = store.getSettingBoolean(KEY_ENABLE, false);
        settingLock = store.getSettingBoolean(KEY_LOCK, false);
        settingToggleAnima = store.getSettingBoolean(KEY_TOGGLE_ANIMA, true);
        settingSingleLine = store.getSettingBoolean(KEY_SINGLE_LINE, false);
        settingPlayedColor = parseLyricColor(
                store.getSettingString(KEY_PLAYED_COLOR, DEFAULT_PLAYED_COLOR),
                parseLyricColor(DEFAULT_PLAYED_COLOR, 0xFF07C556));
        settingUnplayColor = parseLyricColor(
                store.getSettingString(KEY_UNPLAY_COLOR, DEFAULT_UNPLAY_COLOR), Color.WHITE);
        settingShadowColor = parseLyricColor(
                store.getSettingString(KEY_SHADOW_COLOR, DEFAULT_SHADOW_COLOR), 0x99000000);
        settingFontSize = clamp(store.getSettingInt(KEY_FONT_SIZE, 180), 100, 500);
        settingWidth = clamp(store.getSettingInt(KEY_WIDTH, 100), 10, 100);
        settingMaxLineNum = clamp(store.getSettingInt(KEY_MAX_LINE_NUM, 3), 1, 8);
        settingOpacity = clamp(store.getSettingInt(KEY_OPACITY, 100), 10, 100);
        settingTextX = normalizeAlign(store.getSettingString(KEY_TEXT_X, "center"),
                "center", "left", "right");
        settingTextY = normalizeAlign(store.getSettingString(KEY_TEXT_Y, "center"),
                "center", "top", "bottom");

        // 位置：settings 有就用 settings；没有则迁移旧 SharedPreferences（迁完删旧键，
        // 免得以后备份恢复清掉 settings 位置后旧位置又冒出来）；都没有则用默认位置
        int px = store.getSettingInt(KEY_POSITION_X, Integer.MIN_VALUE);
        int py = store.getSettingInt(KEY_POSITION_Y, Integer.MIN_VALUE);
        if (px != Integer.MIN_VALUE && py != Integer.MIN_VALUE) {
            hasSettingPosition = true;
            settingPositionX = px;
            settingPositionY = py;
            return;
        }
        SharedPreferences prefs = getSharedPreferences(PREFS, MODE_PRIVATE);
        if (prefs.contains("x") && prefs.contains("y")) {
            settingPositionX = prefs.getInt("x", 0);
            settingPositionY = prefs.getInt("y", 0);
            hasSettingPosition = true;
            boolean a = store.putSetting(KEY_POSITION_X, settingPositionX);
            boolean b = store.putSetting(KEY_POSITION_Y, settingPositionY);
            if (a && b) prefs.edit().remove("x").remove("y").apply();
        } else {
            hasSettingPosition = false;
        }
    }

    private static String normalizeAlign(String value, String def, String... allowed) {
        if (value != null) {
            String v = value.trim().toLowerCase();
            if (v.equals(def)) return def;
            for (String a : allowed) if (a.equals(v)) return v;
        }
        return def;
    }

    /**
     * 把设置快照落到悬浮窗：窗口宽/位置、单行与多行切换、多行高度、
     * 歌词颜色/字号/对齐（adapter 现读快照，notify 即刷）。
     * 窗口还没建时只更新快照，buildWindow 会按快照建。
     */
    private void applySettings() {
        if (rootView == null || params == null) return;
        DisplayMetrics metrics = getResources().getDisplayMetrics();
        params.width = Math.max(dp(120), metrics.widthPixels * settingWidth / 100);
        if (hasSettingPosition) {
            params.x = settingPositionX;
            params.y = settingPositionY;
        }
        // 宽度变大/位置来自其它分辨率时钳回屏幕内，免得窗口拖不回来
        params.x = clamp(params.x, 0, Math.max(0, metrics.widthPixels - params.width));
        params.y = clamp(params.y, 0, Math.max(0, metrics.heightPixels - dp(80)));

        if (lyricList != null) {
            lyricList.setVisibility(settingSingleLine ? View.GONE : View.VISIBLE);
            ViewGroup.LayoutParams lp = lyricList.getLayoutParams();
            if (lp != null) {
                lp.height = lineHeightPx() * settingMaxLineNum;
                lyricList.setLayoutParams(lp);
            }
        }
        if (singleView != null) {
            singleView.setVisibility(settingSingleLine ? View.VISIBLE : View.GONE);
            styleLyricText(singleView, true);
        }
        updateSingleLine();
        if (adapter != null) adapter.notifyDataSetChanged();
        if (windowAdded) {
            try {
                windowManager.updateViewLayout(rootView, params);
            } catch (Exception ignored) {
            }
        }
        // 行数/对齐变了，当前行位置重新对齐（currentIndex 不变也要滚）
        if (!settingSingleLine && currentIndex >= 0 && lyricList != null) {
            lyricList.post(() -> {
                if (!destroyed && lyricList != null && currentIndex >= 0) {
                    lyricList.setSelectionFromTop(currentIndex, scrollOffsetPx());
                }
            });
        }
    }

    /** 一行歌词的估算高度（当前行字号行高 + 上下 padding），多行窗口高度据此算。 */
    private int lineHeightPx() {
        float scaled = getResources().getDisplayMetrics().density
                * getResources().getConfiguration().fontScale;
        return (int) (fontSizeToSp(settingFontSize) * scaled * 1.25f) + dp(10);
    }

    /** 当前行在多行窗口中的滚动偏移：textPosition.y 决定靠顶/居中/靠底。 */
    private int scrollOffsetPx() {
        int height = lyricList == null ? lineHeightPx() * settingMaxLineNum
                : lyricList.getHeight();
        if (height <= 0) height = lineHeightPx() * settingMaxLineNum;
        int span = Math.max(0, height - lineHeightPx());
        if ("center".equals(settingTextY)) return span / 2;
        if ("bottom".equals(settingTextY)) return span;
        return 0;
    }

    private int textGravity() {
        if ("center".equals(settingTextX)) return Gravity.CENTER;
        if ("right".equals(settingTextX)) return Gravity.END;
        return Gravity.START;
    }

    /** 颜色叠加 style.opacity（与颜色自身 alpha 相乘）。 */
    private int withOpacity(int color) {
        int alpha = Color.alpha(color) * settingOpacity / 100;
        return Color.argb(alpha, Color.red(color), Color.green(color), Color.blue(color));
    }

    /** 歌词行样式：颜色/字号/对齐/阴影（多行 adapter 与单行共用）。 */
    private void styleLyricText(TextView view, boolean current) {
        view.setGravity(textGravity());
        view.setPadding(dp(4), dp(5), dp(4), dp(5));
        float sp = fontSizeToSp(settingFontSize);
        view.setTextSize(current ? sp : sp * 14f / 16f);
        view.setTextColor(withOpacity(current ? settingPlayedColor : settingUnplayColor));
        view.setTypeface(current ? Typeface.DEFAULT_BOLD : Typeface.DEFAULT);
        // 阴影色始终生效（悬浮在任意背景上可读）；字体阴影设置已删
        // （changes25/27），不再读 theme.fontShadow 旧存值，强弱恒定一档
        float radius = current ? 4f : 2f;
        view.setShadowLayer(radius, 0f, 1f, withOpacity(settingShadowColor));
    }

    private void updateSingleLine() {
        if (singleView == null) return;
        int index = currentIndex >= 0 && currentIndex < lines.size() ? currentIndex : 0;
        singleView.setText(lines.isEmpty() ? "" : lines.get(index).text);
    }

    // ---------- 悬浮窗构建 ----------

    private void buildWindow() {
        rootView = new LinearLayout(this);
        rootView.setOrientation(LinearLayout.VERTICAL);
        GradientDrawable bg = new GradientDrawable();
        bg.setColor(0xCC1A1A1A);
        bg.setCornerRadius(dp(12));
        rootView.setBackground(bg);
        rootView.setPadding(dp(10), dp(6), dp(10), dp(8));

        LinearLayout titleBar = new LinearLayout(this);
        titleBar.setOrientation(LinearLayout.HORIZONTAL);
        titleBar.setGravity(Gravity.CENTER_VERTICAL);

        titleView = new TextView(this);
        titleView.setText("落雪桌面歌词");
        titleView.setTextColor(Color.WHITE);
        titleView.setTextSize(13);
        titleView.setSingleLine(true);
        titleView.setEllipsize(android.text.TextUtils.TruncateAt.END);
        titleBar.addView(titleView, new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        titleBar.addView(controlButton("‹‹", v -> player.prev()));
        playButton = controlButton(player.isPlaying() ? "❚❚" : "▶", v -> player.toggle());
        titleBar.addView(playButton);
        titleBar.addView(controlButton("››", v -> player.next()));
        titleBar.addView(controlButton("✕", v -> {
            // 与 stop() 等价：同步回写 enable，设置页开关状态随之更新
            new LxStore(this).putSetting(KEY_ENABLE, false);
            notifyStateChanged();
            stopSelf();
        }));
        rootView.addView(titleBar, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        lyricList = new ListView(this);
        lyricList.setDivider(null);
        lyricList.setSelector(new android.graphics.drawable.ColorDrawable(Color.TRANSPARENT));
        lyricList.setCacheColorHint(Color.TRANSPARENT);
        lyricList.setVerticalScrollBarEnabled(false);
        adapter = new LyricAdapter();
        lyricList.setAdapter(adapter);
        rootView.addView(lyricList, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, lineHeightPx() * settingMaxLineNum));

        // 单行模式只显示当前行（与多行 ListView 二选一，applySettings 切可见性）
        singleView = new TextView(this);
        singleView.setVisibility(View.GONE);
        rootView.addView(singleView, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        // 标题栏拖动（按钮点击不受影响：按钮自己消费触摸；锁定后 DragListener 直接放行）
        titleBar.setOnTouchListener(new DragListener());
        titleView.setOnTouchListener(new DragListener());

        DisplayMetrics metrics = getResources().getDisplayMetrics();
        params = new WindowManager.LayoutParams(
                Math.max(dp(120), metrics.widthPixels * settingWidth / 100),
                ViewGroup.LayoutParams.WRAP_CONTENT,
                Build.VERSION.SDK_INT >= Build.VERSION_CODES.O
                        ? WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
                        : WindowManager.LayoutParams.TYPE_PHONE,
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE
                        | WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
                PixelFormat.TRANSLUCENT);
        params.gravity = Gravity.TOP | Gravity.START;
        // 位置优先 settings（含旧 SharedPreferences 迁移结果），没有则沿用旧默认位置
        params.x = hasSettingPosition ? settingPositionX
                : (int) (metrics.widthPixels * 0.11f);
        params.y = hasSettingPosition ? settingPositionY
                : (int) (metrics.heightPixels * 0.12f);
    }

    private TextView controlButton(String text, View.OnClickListener listener) {
        TextView button = new TextView(this);
        button.setText(text);
        button.setTextColor(Color.WHITE);
        button.setTextSize(15);
        button.setGravity(Gravity.CENTER);
        button.setPadding(dp(9), dp(4), dp(9), dp(4));
        button.setOnClickListener(listener);
        return button;
    }

    private void addWindow() {
        if (windowAdded || windowManager == null || rootView == null) return;
        try {
            windowManager.addView(rootView, params);
            windowAdded = true;
        } catch (Exception e) {
            // 无权限/窗口令牌失效：自停，避免僵尸服务
            stopSelf();
        }
    }

    private void removeWindow() {
        if (!windowAdded || windowManager == null || rootView == null) return;
        try {
            windowManager.removeView(rootView);
        } catch (Exception ignored) {
        }
        windowAdded = false;
    }

    /** 拖动标题栏移动悬浮窗，松手把位置存 settings；锁定（isLock）时不可拖。 */
    private class DragListener implements View.OnTouchListener {
        private int startX;
        private int startY;
        private float touchX;
        private float touchY;

        @Override
        public boolean onTouch(View view, MotionEvent event) {
            if (settingLock) return false;
            switch (event.getAction()) {
                case MotionEvent.ACTION_DOWN:
                    startX = params.x;
                    startY = params.y;
                    touchX = event.getRawX();
                    touchY = event.getRawY();
                    return true;
                case MotionEvent.ACTION_MOVE:
                    params.x = startX + (int) (event.getRawX() - touchX);
                    params.y = startY + (int) (event.getRawY() - touchY);
                    if (windowAdded) {
                        try {
                            windowManager.updateViewLayout(rootView, params);
                        } catch (Exception ignored) {
                        }
                    }
                    return true;
                case MotionEvent.ACTION_UP:
                case MotionEvent.ACTION_CANCEL:
                    // 位置改存 settings（随备份/WebDAV 同步），不再写 SharedPreferences
                    hasSettingPosition = true;
                    settingPositionX = params.x;
                    settingPositionY = params.y;
                    LxStore store = new LxStore(LxDesktopLyric.this);
                    store.putSetting(KEY_POSITION_X, params.x);
                    store.putSetting(KEY_POSITION_Y, params.y);
                    return true;
                default:
                    return false;
            }
        }
    }

    // ---------- 歌词同步 ----------

    private void showSong(LxSong song) {
        if (destroyed) return;
        if (song == null) {
            titleView.setText("落雪桌面歌词");
            setLines("暂无播放歌曲");
            return;
        }
        String key = song.source + "_" + song.songmid + "_" + song.hash;
        titleView.setText(song.singer == null || song.singer.isEmpty()
                ? song.name : song.name + " - " + song.singer);
        if (key.equals(currentKey)) return;
        currentKey = key;
        setLines("歌词加载中…");
        int gen = ++generation;
        new Thread(() -> {
            String lyric = "";
            try {
                lyric = LxApi.lyric(song);
            } catch (Exception ignored) {
            }
            final String text = lyric == null ? "" : lyric;
            mainHandler.post(() -> {
                if (destroyed || gen != generation || !key.equals(currentKey)) return;
                setLines(text);
                syncPosition();
            });
        }, "lx-desktop-lyric").start();
    }

    private void setLines(String lrc) {
        lines.clear();
        lines.addAll(parseLrc(lrc));
        if (lines.isEmpty()) {
            lines.add(new LyricLine(0, lrc == null || lrc.trim().isEmpty() ? "暂无歌词" : lrc.trim()));
        }
        currentIndex = -1;
        if (adapter != null) adapter.notifyDataSetChanged();
        if (lyricList != null) lyricList.setSelection(0);
        updateSingleLine();
    }

    /** 按播放进度定位当前行，高亮并按 textPosition.y 滚动对齐。 */
    private void syncPosition() {
        if (destroyed || lines.isEmpty() || player == null) return;
        int positionMs = player.getPosition();
        int index = 0;
        for (int i = 0; i < lines.size(); i++) {
            if (lines.get(i).timeMs <= positionMs) index = i;
            else break;
        }
        if (index == currentIndex) return;
        boolean firstLine = currentIndex < 0;
        currentIndex = index;
        adapter.notifyDataSetChanged();
        updateSingleLine();
        if (settingSingleLine) {
            if (settingToggleAnima && !firstLine) animateToggle(singleView);
        } else {
            lyricList.smoothScrollToPositionFromTop(index, scrollOffsetPx());
            if (settingToggleAnima && !firstLine) animateToggle(lyricList);
        }
    }

    /** 歌词切换动画（showToggleAnima）：新行淡入并轻微上移。 */
    private void animateToggle(View view) {
        if (view == null) return;
        view.animate().cancel();
        view.setAlpha(0.35f);
        view.setTranslationY(dp(6));
        view.animate().alpha(1f).translationY(0f).setDuration(220).start();
    }

    private int dp(int value) {
        return (int) (value * getResources().getDisplayMetrics().density + 0.5f);
    }

    // ---------- LRC 解析（与播放页同规则，自带一份避免耦合界面类） ----------

    private static final Pattern LRC_TAG = Pattern.compile("\\[(\\d+):(\\d+)(?:\\.(\\d+))\\]");

    static List<LyricLine> parseLrc(String lrc) {
        List<LyricLine> result = new ArrayList<>();
        if (lrc == null || lrc.trim().isEmpty()) return result;
        for (String raw : lrc.split("\\r?\\n")) {
            Matcher matcher = LRC_TAG.matcher(raw);
            List<Long> times = new ArrayList<>();
            int textStart = 0;
            while (matcher.find()) {
                long minute = Long.parseLong(matcher.group(1));
                long second = Long.parseLong(matcher.group(2));
                long millis = 0;
                String fraction = matcher.group(3);
                if (fraction != null && !fraction.isEmpty()) {
                    millis = Long.parseLong((fraction + "000").substring(0, 3));
                }
                times.add((minute * 60 + second) * 1000 + millis);
                textStart = matcher.end();
            }
            if (times.isEmpty()) continue;
            String text = raw.substring(textStart).trim();
            for (long time : times) result.add(new LyricLine(time, text));
        }
        Collections.sort(result, (a, b) -> Long.compare(a.timeMs, b.timeMs));
        return result;
    }

    static class LyricLine {
        final long timeMs;
        final String text;

        LyricLine(long timeMs, String text) {
            this.timeMs = timeMs;
            this.text = text;
        }
    }

    private class LyricAdapter extends BaseAdapter {
        @Override
        public int getCount() {
            return lines.size();
        }

        @Override
        public Object getItem(int position) {
            return lines.get(position);
        }

        @Override
        public long getItemId(int position) {
            return position;
        }

        @Override
        public View getView(int position, View convertView, ViewGroup parent) {
            TextView view = convertView instanceof TextView
                    ? (TextView) convertView : new TextView(LxDesktopLyric.this);
            boolean current = position == currentIndex;
            view.setText(lines.get(position).text);
            // 颜色/字号/对齐/透明度/阴影全按设置快照（已播放色=当前行，未播放色=其余行）
            styleLyricText(view, current);
            return view;
        }
    }
}
