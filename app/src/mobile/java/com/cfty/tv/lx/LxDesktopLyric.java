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
 * 300ms 轮询播放进度同步高亮滚动。标题栏可拖动（位置持久化），带上一首/播放暂停/
 * 下一首/关闭按钮。播放本身有 LxPlayService 前台服务保活，本服务不另起前台通知；
 * 请在应用前台时 start（后台启动普通 Service 会被系统限制）。
 */
public class LxDesktopLyric extends Service {

    private static final String PREFS = "lx_desktop_lyric";
    private static final int COLOR_CURRENT = 0xFF31C27C; // 官方落雪绿
    private static volatile boolean running;

    private final Handler mainHandler = new Handler(Looper.getMainLooper());
    private final List<LyricLine> lines = new ArrayList<>();
    private WindowManager windowManager;
    private WindowManager.LayoutParams params;
    private LinearLayout rootView;
    private TextView titleView;
    private TextView playButton;
    private ListView lyricList;
    private LyricAdapter adapter;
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

    /** 打开桌面歌词。无悬浮窗权限时返回 false（界面层应先引导授权）。 */
    public static boolean start(Context context) {
        if (!canDraw(context)) return false;
        context.startService(new Intent(context, LxDesktopLyric.class));
        return true;
    }

    /** 关闭桌面歌词（悬浮窗上的关闭按钮等价于此）。 */
    public static void stop(Context context) {
        context.stopService(new Intent(context, LxDesktopLyric.class));
    }

    public static boolean isRunning() {
        return running;
    }

    // ---------- Service 生命周期 ----------

    @Override
    public IBinder onBind(Intent intent) {
        return null;
    }

    @Override
    public void onCreate() {
        super.onCreate();
        running = true;
        windowManager = (WindowManager) getSystemService(WINDOW_SERVICE);
        player = LxPlayer.get(this);
        player.addListener(playerListener);
        buildWindow();
        mainHandler.post(ticker);
        showSong(player.currentSong());
    }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        if (!canDraw(this)) {
            stopSelf();
            return START_NOT_STICKY;
        }
        if (!windowAdded) addWindow();
        showSong(player.currentSong());
        return START_STICKY;
    }

    @Override
    public void onDestroy() {
        destroyed = true;
        generation++;
        running = false;
        mainHandler.removeCallbacks(ticker);
        if (player != null) player.removeListener(playerListener);
        removeWindow();
        super.onDestroy();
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
        titleBar.addView(controlButton("✕", v -> stopSelf()));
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
                ViewGroup.LayoutParams.MATCH_PARENT, dp(168)));

        // 标题栏拖动（按钮点击不受影响：按钮自己消费触摸）
        titleBar.setOnTouchListener(new DragListener());
        titleView.setOnTouchListener(new DragListener());

        DisplayMetrics metrics = getResources().getDisplayMetrics();
        SharedPreferences prefs = getSharedPreferences(PREFS, MODE_PRIVATE);
        params = new WindowManager.LayoutParams(
                (int) (metrics.widthPixels * 0.78f),
                ViewGroup.LayoutParams.WRAP_CONTENT,
                Build.VERSION.SDK_INT >= Build.VERSION_CODES.O
                        ? WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
                        : WindowManager.LayoutParams.TYPE_PHONE,
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE
                        | WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
                PixelFormat.TRANSLUCENT);
        params.gravity = Gravity.TOP | Gravity.START;
        params.x = prefs.getInt("x", (int) (metrics.widthPixels * 0.11f));
        params.y = prefs.getInt("y", (int) (metrics.heightPixels * 0.12f));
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

    /** 拖动标题栏移动悬浮窗，松手持久化位置。 */
    private class DragListener implements View.OnTouchListener {
        private int startX;
        private int startY;
        private float touchX;
        private float touchY;

        @Override
        public boolean onTouch(View view, MotionEvent event) {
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
                    getSharedPreferences(PREFS, MODE_PRIVATE).edit()
                            .putInt("x", params.x).putInt("y", params.y).apply();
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
    }

    /** 按播放进度定位当前行，高亮并滚动到窗口上三分之一处。 */
    private void syncPosition() {
        if (destroyed || lines.isEmpty() || player == null) return;
        int positionMs = player.getPosition();
        int index = 0;
        for (int i = 0; i < lines.size(); i++) {
            if (lines.get(i).timeMs <= positionMs) index = i;
            else break;
        }
        if (index == currentIndex) return;
        currentIndex = index;
        adapter.notifyDataSetChanged();
        int offset = lyricList.getHeight() / 3;
        lyricList.smoothScrollToPositionFromTop(index, offset);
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
            view.setGravity(Gravity.CENTER);
            view.setPadding(dp(4), dp(5), dp(4), dp(5));
            view.setTextSize(current ? 16 : 14);
            view.setTextColor(current ? COLOR_CURRENT : 0xFFCCCCCC);
            view.setTypeface(current ? Typeface.DEFAULT_BOLD : Typeface.DEFAULT);
            // 当前行加阴影，悬浮在任意背景上可读
            view.setShadowLayer(current ? 4f : 2f, 0f, 1f, 0xAA000000);
            return view;
        }
    }
}
