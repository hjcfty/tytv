package com.cfty.tv.lx;

import android.app.Activity;
import android.app.AlertDialog;
import android.app.Dialog;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.content.Intent;
import android.content.res.ColorStateList;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.RectF;
import android.graphics.Typeface;
import android.graphics.drawable.ColorDrawable;
import android.graphics.drawable.GradientDrawable;
import android.media.AudioManager;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.text.InputType;
import android.text.SpannableString;
import android.text.Spanned;
import android.text.TextUtils;
import android.text.style.ForegroundColorSpan;
import android.text.style.RelativeSizeSpan;
import android.util.TypedValue;
import android.view.GestureDetector;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewGroup;
import android.view.Window;
import android.view.WindowManager;
import android.widget.BaseAdapter;
import android.widget.Button;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ListView;
import android.widget.ScrollView;
import android.widget.SeekBar;
import android.widget.TextView;
import android.widget.Toast;

import androidx.appcompat.app.AppCompatActivity;

import com.bumptech.glide.Glide;
import com.bumptech.glide.load.resource.bitmap.RoundedCorners;
import com.bumptech.glide.request.RequestOptions;
import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 落雪播放页（官方 PlayDetail Vertical 一比一复刻，第九刀 C）。
 *
 * 官方结构（src/screens/PlayDetail/Vertical）：
 * 顶栏 Header（返回 chevron + 左对齐歌名/歌手 + 定时关闭 + slider 设置弹层）；
 * 中部 PagerView 两页左右滑：封面页 Pic / 歌词页 Lyric；
 * 底部 Player：进度条 + 当前时间/状态/总时长、上一首/播放暂停/下一首、
 * MoreBtn 四键（桌面歌词 / 添加到歌单 / 播放模式 / 评论）。
 * 官方播放页没有「⋯ 菜单」，也没有收藏/下载/分享/音质/不喜欢/歌曲信息入口
 * （下载官方在列表菜单里还是注释掉的）；这些本壳已有能力收进顶栏 ⋯ 的底部
 * 弹出菜单，不占官方布局。菜单与设置弹层均为底部弹出列表（图标+文字+右侧值）。
 *
 * 设置生效（settings.json 现读）：common.allowProgressBarSeek、
 * player.isShowLyricTranslation / isShowLyricRoma / isS2t（歌词三路，见下）、
 * playDetail.vertical.style.lrcFontSize（默认 210，字号=值/10 sp）、
 * playDetail.style.align（默认 left，官方默认）、
 * playDetail.isShowLyricProgressSetting（开：点歌词行跳到该行播放，
 * 官方为拖动进度线 PlayLine，此处为等价简化，见 notes）。
 * 销毁守卫沿用 changes6：alive()/ui()、Glide applicationContext、监听注销。
 */
public class LxPlayActivity extends AppCompatActivity {

    // 与 LxPlayer.MODE_ORDER/RANDOM/SINGLE_LOOP/LIST_LOOP 一一对应
    private static final String[] MODE_NAMES = {"顺序播放", "随机播放", "单曲循环", "列表循环"};
    private static final String[] MODE_ICONS = {"mode-order", "mode-random", "mode-single", "mode-list"};
    private static final Pattern LRC_TAG = Pattern.compile("\\[(\\d+):(\\d+)(?:\\.(\\d+))\\]");

    private LxPlayer player;
    private LxStore store;
    private LxTheme.Theme theme;
    private LxPlayer.Listener playerListener;

    private ImageView cover;
    private TextView nameView;
    private TextView singerView;
    private FrameLayout pager;
    private View coverPage;
    private ListView lyricList;
    private View dotCover;
    private View dotLyric;
    private boolean lyricPage = false;
    private LyricAdapter lyricAdapter;
    private final List<LyricLine> lyricLines = new ArrayList<>();
    private int currentLyricIndex = -1;
    private boolean lyricScrollPaused = false;
    private SeekBar seekBar;
    private TextView positionView;
    private TextView durationView;
    private TextView statusView;
    private IconView playIcon;
    private IconView modeIcon;
    private IconView desktopIcon;
    private IconView timerIcon;

    // 评论对话框状态
    private AlertDialog commentDialog;
    private final List<LxComments.Comment> commentData = new ArrayList<>();
    private CommentAdapter commentAdapter;
    private TextView commentStatus;
    private Button commentMoreButton;
    private Button commentNewTab;
    private Button commentHotTab;
    private String commentKey = "";
    private int commentPage = 0;
    private boolean commentHot = false;
    private boolean commentLoading = false;
    private boolean commentHasMore = false;
    private boolean downloading = false;
    private int downloadPercent = -1;
    private boolean favoriteState = false;
    private Dialog sheetDialog;

    private LxSong currentSong;
    private String currentKey = "";
    /** 当前曲三路歌词原文缓存（lyricFull），翻译/罗马音/繁体开关变化时本地重渲染不重拉。 */
    private LxApi.Lyric lastLyric;
    private String lastLyricKey = "";
    /** 上次渲染歌词时的设置签名，onResume 比对变化才重渲染。 */
    private String lyricSettingSig = "";
    private int modeIndex = 0;
    private boolean dragging = false;

    private final Handler handler = new Handler(Looper.getMainLooper());
    private final Runnable ticker = new Runnable() {
        @Override
        public void run() {
            tick();
            handler.postDelayed(this, 500);
        }
    };
    private final Runnable resumeLyricScroll = () -> {
        lyricScrollPaused = false;
        if (currentLyricIndex >= 0) scrollLyricTo(currentLyricIndex);
    };

    public static void start(Activity activity) {
        activity.startActivity(new Intent(activity, LxPlayActivity.class));
    }

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        store = new LxStore(this);
        player = LxPlayer.get(this);
        theme = new LxTheme(this).current();
        // 官方 StatusBar 随主题背景；浅色主题用深色状态栏图标
        getWindow().setStatusBarColor(theme.mainBackgroundColor());
        if (!theme.dark) {
            getWindow().getDecorView().setSystemUiVisibility(View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR);
        }
        setContentView(buildUi());
        playerListener = new LxPlayer.Listener() {
            @Override
            public void onSongChanged(LxSong song, int index) {
                ui(() -> showSong(song));
            }

            @Override
            public void onPlayState(boolean playing) {
                ui(() -> updatePlayButton(playing));
            }

            @Override
            public void onCompletion(LxSong song) {
            }

            @Override
            public void onError(String message) {
                ui(() -> toast(message));
            }
        };
        player.setListener(playerListener);
        showSong(player.currentSong());
    }

    @Override
    protected void onResume() {
        super.onResume();
        applyProgressSeekSetting();
        // 设置页改了翻译/罗马音/繁体开关回来：用缓存歌词本地重渲染
        if (lastLyric != null && !lyricSettingSignature().equals(lyricSettingSig)) {
            renderLyricFromCache();
        }
        if (lyricAdapter != null) lyricAdapter.notifyDataSetChanged();
        refreshModeIcon();
        refreshDesktopIcon();
        refreshTimerIcon();
        if (currentSong != null) favoriteState = LxActivity.isFavorite(store, currentSong);
        handler.post(ticker);
    }

    @Override
    protected void onPause() {
        super.onPause();
        handler.removeCallbacks(ticker);
    }

    @Override
    protected void onDestroy() {
        handler.removeCallbacks(ticker);
        handler.removeCallbacks(resumeLyricScroll);
        if (commentDialog != null) {
            commentDialog.dismiss();
            commentDialog = null;
        }
        if (sheetDialog != null) {
            sheetDialog.dismiss();
            sheetDialog = null;
        }
        try {
            // 销毁时存一次进度兜底（isSavePlayTime 开时；音乐继续播后续暂停/切歌会覆盖更新）
            if (player != null) player.savePlayProgress();
            if (player != null && playerListener != null) player.removeListener(playerListener);
            if (player != null) player.setListener(null);
        } catch (Exception ignored) {
        }
        playerListener = null;
        super.onDestroy();
    }

    // ------------------------------------------------------------------ UI（官方 Vertical 布局）

    private View buildUi() {
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setBackgroundColor(theme.mainBackgroundColor());

        root.addView(buildHeader());
        root.addView(buildPager(), new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1));
        root.addView(buildPlayer());
        return root;
    }

    /** 官方 Header：高 42、按钮宽 42、图标 18；此处 48/44/20 保触控，结构一致。 */
    private View buildHeader() {
        LinearLayout bar = new LinearLayout(this);
        bar.setOrientation(LinearLayout.HORIZONTAL);
        bar.setGravity(Gravity.CENTER_VERTICAL);
        bar.setPadding(dp(4), 0, dp(4), 0);
        bar.addView(iconButton("back", LxActivity.TEXT_MAIN, 20, "返回", v -> finish()),
                new LinearLayout.LayoutParams(dp(44), dp(48)));

        LinearLayout title = new LinearLayout(this);
        title.setOrientation(LinearLayout.VERTICAL);
        title.setGravity(Gravity.CENTER_VERTICAL);
        title.setPadding(dp(5), 0, dp(5), 0);
        nameView = new TextView(this);
        nameView.setTextSize(16);
        nameView.setTypeface(Typeface.DEFAULT_BOLD);
        nameView.setTextColor(LxActivity.TEXT_MAIN);
        nameView.setSingleLine(true);
        nameView.setEllipsize(TextUtils.TruncateAt.END);
        title.addView(nameView);
        singerView = new TextView(this);
        singerView.setTextSize(12);
        singerView.setTextColor(LxActivity.TEXT_SUB);
        singerView.setSingleLine(true);
        singerView.setEllipsize(TextUtils.TruncateAt.END);
        title.addView(singerView);
        bar.addView(title, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1));

        // 官方：TimeoutExitBtn + slider(SettingPopup)；⋯ 为本壳扩展菜单入口
        timerIcon = iconButton("timer", LxActivity.TEXT_MAIN, 20, "定时关闭", v -> showTimerSheet());
        bar.addView(timerIcon, new LinearLayout.LayoutParams(dp(44), dp(48)));
        bar.addView(iconButton("slider", LxActivity.TEXT_MAIN, 20, "播放页设置", v -> showSettingSheet()),
                new LinearLayout.LayoutParams(dp(44), dp(48)));
        bar.addView(iconButton("more", LxActivity.TEXT_MAIN, 20, "更多", v -> showMoreSheet()),
                new LinearLayout.LayoutParams(dp(44), dp(48)));
        return bar;
    }

    /** 官方 PagerView：封面页 / 歌词页左右滑；歌词页常亮（官方 screenkeepAwake）。 */
    private View buildPager() {
        pager = new FrameLayout(this);
        // 封面页：封面居中，尺寸 min(屏宽*0.8, 可用高*0.5)，圆角 4，elevation 3（官方 Pic）
        coverPage = new FrameLayout(this);
        int screenW = getResources().getDisplayMetrics().widthPixels;
        int screenH = getResources().getDisplayMetrics().heightPixels;
        int coverSize = Math.min((int) (screenW * 0.8f), (int) (screenH * 0.42f));
        FrameLayout coverWrap = new FrameLayout(this);
        coverWrap.setBackground(rounded(LxActivity.CHIP_BG, dp(4)));
        coverWrap.setElevation(dp(6));
        coverWrap.setClipToOutline(true);
        cover = new ImageView(this);
        cover.setScaleType(ImageView.ScaleType.CENTER_CROP);
        coverWrap.addView(cover, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        FrameLayout.LayoutParams coverLp = new FrameLayout.LayoutParams(coverSize, coverSize);
        coverLp.gravity = Gravity.CENTER;
        ((FrameLayout) coverPage).addView(coverWrap, coverLp);
        pager.addView(coverPage, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        lyricList = new ListView(this);
        lyricList.setDivider(null);
        lyricList.setSelector(new ColorDrawable(Color.TRANSPARENT));
        lyricList.setCacheColorHint(Color.TRANSPARENT);
        lyricList.setVerticalScrollBarEnabled(false);
        lyricList.setPadding(dp(20), dp(24), dp(20), dp(24));
        lyricList.setClipToPadding(false);
        lyricList.setVisibility(View.GONE);
        lyricAdapter = new LyricAdapter();
        lyricList.setAdapter(lyricAdapter);
        // 手动拖歌词暂停自动滚动的触摸处理在下方与横滑切页合并设置
        lyricList.setOnItemClickListener((parent, view, position, id) -> {
            // 官方 PlayLine：拖到目标行点播放跳过去；此处等价为开启后点行跳转
            if (!settingBoolean("playDetail.isShowLyricProgressSetting", false)) return;
            if (position < 0 || position >= lyricLines.size()) return;
            try {
                player.seekTo((int) Math.min(lyricLines.get(position).timeMs, Integer.MAX_VALUE));
                toast("已跳到 " + formatMs(lyricLines.get(position).timeMs));
            } catch (Exception ignored) {
            }
        });
        pager.addView(lyricList, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        // 页指示点（官方代码里被注释掉；保留小点提示可左右滑，商业 App 惯例）
        LinearLayout dots = new LinearLayout(this);
        dots.setOrientation(LinearLayout.HORIZONTAL);
        dots.setGravity(Gravity.CENTER);
        dotCover = dotView(true);
        dotLyric = dotView(false);
        dots.addView(dotCover);
        LinearLayout.LayoutParams dotLp = new LinearLayout.LayoutParams(dp(6), dp(6));
        dotLp.leftMargin = dp(6);
        dots.addView(dotLyric, dotLp);
        FrameLayout.LayoutParams dotsLp = new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        dotsLp.gravity = Gravity.BOTTOM | Gravity.CENTER_HORIZONTAL;
        dotsLp.bottomMargin = dp(6);
        pager.addView(dots, dotsLp);
        dotCover.setOnClickListener(v -> setLyricPage(false));
        dotLyric.setOnClickListener(v -> setLyricPage(true));

        GestureDetector fling = new GestureDetector(this, new GestureDetector.SimpleOnGestureListener() {
            @Override
            public boolean onFling(MotionEvent e1, MotionEvent e2, float velocityX, float velocityY) {
                if (e1 == null || e2 == null) return false;
                float dx = e2.getX() - e1.getX();
                float dy = e2.getY() - e1.getY();
                if (Math.abs(dx) > dp(56) && Math.abs(dx) > Math.abs(dy) * 1.6f) {
                    setLyricPage(dx < 0);
                    return true;
                }
                return false;
            }
        });
        View.OnTouchListener flingTouch = (v, event) -> {
            fling.onTouchEvent(event);
            return false;
        };
        pager.setOnTouchListener(flingTouch);
        coverPage.setOnTouchListener(flingTouch);
        // 歌词列表自带触摸处理（暂停自动滚动），叠加横滑切页检测
        lyricList.setOnTouchListener((v, event) -> {
            fling.onTouchEvent(event);
            if (event.getAction() == MotionEvent.ACTION_DOWN) {
                lyricScrollPaused = true;
                handler.removeCallbacks(resumeLyricScroll);
            } else if (event.getAction() == MotionEvent.ACTION_UP
                    || event.getAction() == MotionEvent.ACTION_CANCEL) {
                handler.removeCallbacks(resumeLyricScroll);
                handler.postDelayed(resumeLyricScroll, 3000);
            }
            return false;
        });
        coverPage.setOnClickListener(v -> setLyricPage(true));
        return pager;
    }

    private View dotView(boolean active) {
        View dot = new View(this);
        dot.setBackground(rounded(active ? LxActivity.PRIMARY : LxActivity.DIVIDER, dp(3)));
        dot.setLayoutParams(new LinearLayout.LayoutParams(dp(6), dp(6)));
        return dot;
    }

    private void setLyricPage(boolean showLyric) {
        if (!alive()) return;
        lyricPage = showLyric;
        coverPage.setVisibility(showLyric ? View.GONE : View.VISIBLE);
        lyricList.setVisibility(showLyric ? View.VISIBLE : View.GONE);
        dotCover.setBackground(rounded(showLyric ? LxActivity.DIVIDER : LxActivity.PRIMARY, dp(3)));
        dotLyric.setBackground(rounded(showLyric ? LxActivity.PRIMARY : LxActivity.DIVIDER, dp(3)));
        // 官方：歌词页 screenkeepAwake，封面页解除
        if (showLyric) {
            getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
            if (currentLyricIndex >= 0) lyricList.post(() -> scrollLyricTo(currentLyricIndex));
        } else {
            getWindow().clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        }
    }

    /** 官方 Player：paddingH 15 / top 5 / bottom 15；PlayInfo + ControlBtn + MoreBtn。 */
    private View buildPlayer() {
        LinearLayout playerBox = new LinearLayout(this);
        playerBox.setOrientation(LinearLayout.VERTICAL);
        playerBox.setPadding(dp(15), dp(5), dp(15), dp(15));

        seekBar = new SeekBar(this);
        seekBar.setMax(1000);
        seekBar.setPadding(dp(2), dp(10), dp(2), dp(6));
        seekBar.setProgressTintList(ColorStateList.valueOf(LxActivity.PRIMARY));
        seekBar.setProgressBackgroundTintList(ColorStateList.valueOf(
                theme.primaryColorWithAlpha(64)));
        GradientDrawable thumb = new GradientDrawable();
        thumb.setShape(GradientDrawable.OVAL);
        thumb.setColor(LxActivity.PRIMARY);
        thumb.setSize(dp(14), dp(14));
        seekBar.setThumb(thumb);
        seekBar.setSplitTrack(false);
        seekBar.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            @Override
            public void onProgressChanged(SeekBar bar, int progress, boolean fromUser) {
                if (fromUser && allowProgressSeek()) positionView.setText(formatMs(progress));
            }

            @Override
            public void onStartTrackingTouch(SeekBar bar) {
                dragging = allowProgressSeek();
            }

            @Override
            public void onStopTrackingTouch(SeekBar bar) {
                boolean wasDragging = dragging;
                dragging = false;
                if (!wasDragging || !allowProgressSeek()) return;
                try {
                    player.seekTo(bar.getProgress());
                } catch (Exception ignored) {
                }
            }
        });
        applyProgressSeekSetting();
        playerBox.addView(seekBar);

        // 时间行：当前时间 / 状态(居中 13) / 总时长（官方 PlayInfo）
        LinearLayout info = new LinearLayout(this);
        info.setOrientation(LinearLayout.HORIZONTAL);
        info.setGravity(Gravity.CENTER_VERTICAL);
        positionView = timeView("0:00");
        info.addView(positionView);
        statusView = new TextView(this);
        statusView.setTextSize(13);
        statusView.setTextColor(LxActivity.TEXT_SUB);
        statusView.setGravity(Gravity.CENTER);
        statusView.setSingleLine(true);
        statusView.setEllipsize(TextUtils.TruncateAt.END);
        statusView.setPadding(dp(10), 0, dp(10), 0);
        info.addView(statusView, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
        durationView = timeView("0:00");
        info.addView(durationView);
        playerBox.addView(info);

        // 控制键：官方三键等大、无底圆、图标为键宽 0.7、space-evenly、paddingV 22
        LinearLayout controls = new LinearLayout(this);
        controls.setOrientation(LinearLayout.HORIZONTAL);
        controls.setGravity(Gravity.CENTER_VERTICAL);
        controls.setPadding(dp(14), dp(14), dp(14), dp(14));
        IconView prev = iconButton("prev", LxActivity.TEXT_MAIN, 38, "上一首", v -> {
            try {
                player.prev();
            } catch (Exception e) {
                toast("上一首失败");
            }
        });
        controls.addView(prev, new LinearLayout.LayoutParams(0, dp(64), 1));
        playIcon = iconButton("play", LxActivity.TEXT_MAIN, 44, "播放/暂停", v -> {
            try {
                player.toggle();
            } catch (Exception e) {
                toast("播放失败");
            }
            updatePlayButton(player.isPlaying());
        });
        controls.addView(playIcon, new LinearLayout.LayoutParams(0, dp(64), 1));
        IconView next = iconButton("next", LxActivity.TEXT_MAIN, 38, "下一首", v -> {
            try {
                player.next();
            } catch (Exception e) {
                toast("下一首失败");
            }
        });
        controls.addView(next, new LinearLayout.LayoutParams(0, dp(64), 1));
        playerBox.addView(controls);

        // MoreBtn 四键（官方顺序）：桌面歌词 / 添加到歌单 / 播放模式 / 评论
        // 官方键 36、图标 24、space-around；此处触控 48 高
        LinearLayout more = new LinearLayout(this);
        more.setOrientation(LinearLayout.HORIZONTAL);
        more.setGravity(Gravity.CENTER_VERTICAL);
        desktopIcon = iconButton("lyric-off", LxActivity.TEXT_SUB, 24, "桌面歌词", v -> toggleDesktopLyric());
        desktopIcon.setOnLongClickListener(v -> {
            toggleDesktopLyricLock();
            return true;
        });
        more.addView(desktopIcon, new LinearLayout.LayoutParams(0, dp(48), 1));
        more.addView(iconButton("add-music", LxActivity.TEXT_SUB, 24, "添加到歌单",
                v -> showAddToListSheet()), new LinearLayout.LayoutParams(0, dp(48), 1));
        modeIndex = player.mode();
        modeIcon = iconButton(MODE_ICONS[modeIndex], LxActivity.TEXT_SUB, 24, "播放模式", v -> cycleMode());
        more.addView(modeIcon, new LinearLayout.LayoutParams(0, dp(48), 1));
        more.addView(iconButton("comment", LxActivity.TEXT_SUB, 24, "评论", v -> showComments()),
                new LinearLayout.LayoutParams(0, dp(48), 1));
        playerBox.addView(more);
        refreshDesktopIcon();
        refreshTimerIcon();
        return playerBox;
    }

    private IconView iconButton(String icon, int color, int iconDp, String desc, View.OnClickListener click) {
        IconView view = new IconView(this, icon, color, dp(iconDp));
        view.setContentDescription(desc);
        view.setClickable(true);
        view.setFocusable(true);
        TypedValue ripple = new TypedValue();
        if (getTheme().resolveAttribute(android.R.attr.selectableItemBackgroundBorderless, ripple, true)) {
            view.setBackgroundResource(ripple.resourceId);
        }
        view.setOnClickListener(click);
        return view;
    }

    private Button textButton(String text) {
        Button button = new Button(this);
        button.setText(text);
        button.setTextSize(15);
        button.setTextColor(LxActivity.PRIMARY_DARK);
        button.setBackgroundColor(Color.TRANSPARENT);
        button.setAllCaps(false);
        return button;
    }

    private TextView timeView(String text) {
        TextView view = new TextView(this);
        view.setText(text);
        view.setTextSize(12);
        view.setTextColor(LxActivity.TEXT_SUB);
        return view;
    }

    private GradientDrawable rounded(int color, int radius) {
        GradientDrawable drawable = new GradientDrawable();
        drawable.setColor(color);
        drawable.setCornerRadius(radius);
        return drawable;
    }

    // ------------------------------------------------------------------ 状态刷新

    private void updatePlayButton(boolean playing) {
        if (!alive() || playIcon == null) return;
        playIcon.setIcon(playing ? "pause" : "play");
    }

    /** 收藏状态只存字段，菜单打开时现读渲染（官方播放页无收藏键）。 */
    private void updateFavoriteButton(boolean favorite) {
        favoriteState = favorite;
    }

    private void updateDownloadButton(LxSong song) {
        refreshStatus();
    }

    private void cycleMode() {
        try {
            modeIndex = player.cycleMode();
        } catch (Exception ignored) {
            modeIndex = player.mode();
        }
        refreshModeIcon();
        toast(MODE_NAMES[modeIndex]);
    }

    private void refreshModeIcon() {
        if (player != null) modeIndex = player.mode();
        if (modeIcon != null) modeIcon.setIcon(MODE_ICONS[modeIndex]);
    }

    private void refreshDesktopIcon() {
        if (desktopIcon == null) return;
        boolean on = LxDesktopLyric.isEnabledSetting(this) || LxDesktopLyric.isRunning();
        desktopIcon.setIcon(on ? "lyric-on" : "lyric-off");
        desktopIcon.setIconColor(on ? LxActivity.PRIMARY : LxActivity.TEXT_SUB);
    }

    private void refreshTimerIcon() {
        if (timerIcon == null || player == null) return;
        timerIcon.setIconColor(player.isSleepTimerActive()
                ? LxActivity.PRIMARY : LxActivity.TEXT_MAIN);
    }

    private String sourceName(String source) {
        if (source == null) return "";
        switch (source) {
            case "kw": return "酷我";
            case "kg": return "酷狗";
            case "tx": return "QQ音乐";
            case "wy": return "网易云";
            case "mg": return "咪咕";
            case "local": return "本地";
            default: return source;
        }
    }

    private String qualityLabel(String quality) {
        if ("flac".equals(quality)) return "FLAC";
        if ("flac24bit".equals(quality)) return "FLAC 24bit";
        return quality == null ? "" : quality;
    }

    /** 状态行：定时剩余 / 下载进度优先，否则 来源 · 音质（官方为播放状态文本）。 */
    private void refreshStatus() {
        if (!alive() || statusView == null) return;
        if (player != null && player.isSleepTimerActive()) {
            statusView.setText("定时关闭 " + formatMs(player.getSleepTimerRemainingMs()));
            return;
        }
        if (downloading) {
            statusView.setText(downloadPercent >= 0 ? "下载中 " + downloadPercent + "%" : "下载中…");
            return;
        }
        if (currentSong == null) {
            statusView.setText("");
            return;
        }
        StringBuilder sb = new StringBuilder(sourceName(currentSong.source));
        if (!LxDownload.isLocalSong(currentSong)) {
            if (sb.length() > 0) sb.append(" · ");
            sb.append(qualityLabel(LxActivity.quality(store)));
        }
        statusView.setText(sb.toString());
    }

    // ------------------------------------------------------------------ 底部弹出菜单

    /** 底部弹出层容器：圆角顶、拖拽把手、标题行；内容滚动。 */
    private Dialog showSheet(String title, View content) {
        if (!alive()) return null;
        if (sheetDialog != null) sheetDialog.dismiss();
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        GradientDrawable bg = new GradientDrawable();
        bg.setColor(theme.mainBackgroundColor());
        float r = dp(16);
        bg.setCornerRadii(new float[]{r, r, r, r, 0, 0, 0, 0});
        root.setBackground(bg);
        root.setPadding(0, dp(8), 0, dp(12));

        View handle = new View(this);
        handle.setBackground(rounded(LxActivity.DIVIDER, dp(2)));
        LinearLayout.LayoutParams handleLp = new LinearLayout.LayoutParams(dp(36), dp(4));
        handleLp.gravity = Gravity.CENTER_HORIZONTAL;
        handleLp.bottomMargin = dp(8);
        root.addView(handle, handleLp);

        if (title != null && !title.isEmpty()) {
            TextView titleView = new TextView(this);
            titleView.setText(title);
            titleView.setTextSize(15);
            titleView.setTypeface(Typeface.DEFAULT_BOLD);
            titleView.setTextColor(LxActivity.TEXT_MAIN);
            titleView.setGravity(Gravity.CENTER);
            titleView.setPadding(dp(20), dp(4), dp(20), dp(10));
            titleView.setSingleLine(true);
            titleView.setEllipsize(TextUtils.TruncateAt.END);
            root.addView(titleView);
        }
        ScrollView scroll = new ScrollView(this);
        scroll.addView(content);
        int maxH = (int) (getResources().getDisplayMetrics().heightPixels * 0.72f);
        content.measure(View.MeasureSpec.makeMeasureSpec(
                        getResources().getDisplayMetrics().widthPixels, View.MeasureSpec.EXACTLY),
                View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED));
        int scrollH = Math.min(content.getMeasuredHeight(), maxH);
        root.addView(scroll, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, scrollH));

        Dialog dialog = new Dialog(this);
        dialog.requestWindowFeature(Window.FEATURE_NO_TITLE);
        dialog.setContentView(root);
        Window window = dialog.getWindow();
        if (window != null) {
            window.setBackgroundDrawable(new ColorDrawable(Color.TRANSPARENT));
            window.setGravity(Gravity.BOTTOM);
            window.setLayout(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            window.setWindowAnimations(android.R.style.Animation_InputMethod);
        }
        dialog.setOnDismissListener(d -> {
            if (sheetDialog == d) sheetDialog = null;
        });
        sheetDialog = dialog;
        dialog.show();
        return dialog;
    }

    private void dismissSheet() {
        if (sheetDialog != null) sheetDialog.dismiss();
    }

    /** 菜单行：图标 24 + 文字 16 + 右侧值/箭头，高 52（商业 App 底部菜单规格）。 */
    private View menuRow(String icon, String label, String value, boolean danger,
                         View.OnClickListener click) {
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setPadding(dp(20), 0, dp(20), 0);
        row.setMinimumHeight(dp(52));
        TypedValue ripple = new TypedValue();
        if (getTheme().resolveAttribute(android.R.attr.selectableItemBackground, ripple, true)) {
            row.setBackgroundResource(ripple.resourceId);
        }
        int color = danger ? Color.rgb(220, 53, 69) : LxActivity.TEXT_MAIN;
        if (icon == null) {
            View spacer = new View(this);
            LinearLayout.LayoutParams spacerLp = new LinearLayout.LayoutParams(dp(24), dp(24));
            spacerLp.rightMargin = dp(16);
            row.addView(spacer, spacerLp);
        }
        if (icon != null) {
            IconView iconView = new IconView(this, icon,
                    danger ? color : LxActivity.TEXT_SUB, dp(24));
            LinearLayout.LayoutParams iconLp = new LinearLayout.LayoutParams(dp(24), dp(24));
            iconLp.rightMargin = dp(16);
            row.addView(iconView, iconLp);
        }
        TextView labelView = new TextView(this);
        labelView.setText(label);
        labelView.setTextSize(16);
        labelView.setTextColor(color);
        labelView.setSingleLine(true);
        labelView.setEllipsize(TextUtils.TruncateAt.END);
        row.addView(labelView, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
        if (value != null && !value.isEmpty()) {
            TextView valueView = new TextView(this);
            valueView.setText(value);
            valueView.setTextSize(14);
            valueView.setTextColor(LxActivity.TEXT_SUB);
            row.addView(valueView);
        }
        row.setOnClickListener(click);
        return row;
    }

    private View menuDivider() {
        View divider = new View(this);
        divider.setBackgroundColor(LxActivity.DIVIDER);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, Math.max(1, dp(1) / 2));
        lp.leftMargin = dp(60);
        divider.setLayoutParams(lp);
        return divider;
    }

    /** ⋯ 菜单：官方播放页没有的本壳能力全清单（逐项见 notes 对照表）。 */
    private void showMoreSheet() {
        if (!alive()) return;
        if (currentSong == null) {
            toast("暂无播放歌曲");
            return;
        }
        final LxSong song = currentSong;
        boolean local = LxDownload.isLocalSong(song);
        favoriteState = LxActivity.isFavorite(store, song);
        boolean disliked = store.isDisliked(song);
        LxDownload.Item downloaded = local ? null : LxDownload.find(this, song, null);

        LinearLayout list = new LinearLayout(this);
        list.setOrientation(LinearLayout.VERTICAL);
        // 头部：小封面 + 歌名/歌手
        LinearLayout head = new LinearLayout(this);
        head.setOrientation(LinearLayout.HORIZONTAL);
        head.setGravity(Gravity.CENTER_VERTICAL);
        head.setPadding(dp(20), dp(4), dp(20), dp(12));
        ImageView thumb = new ImageView(this);
        thumb.setScaleType(ImageView.ScaleType.CENTER_CROP);
        thumb.setBackground(rounded(LxActivity.CHIP_BG, dp(6)));
        if (song.img != null && song.img.startsWith("http")) {
            Glide.with(getApplicationContext()).load(song.img)
                    .apply(RequestOptions.bitmapTransform(new RoundedCorners(dp(6))))
                    .into(thumb);
        }
        LinearLayout.LayoutParams thumbLp = new LinearLayout.LayoutParams(dp(48), dp(48));
        thumbLp.rightMargin = dp(12);
        head.addView(thumb, thumbLp);
        LinearLayout headText = new LinearLayout(this);
        headText.setOrientation(LinearLayout.VERTICAL);
        TextView headName = new TextView(this);
        headName.setText(LxActivity.safe(song.name));
        headName.setTextSize(16);
        headName.setTypeface(Typeface.DEFAULT_BOLD);
        headName.setTextColor(LxActivity.TEXT_MAIN);
        headName.setSingleLine(true);
        headName.setEllipsize(TextUtils.TruncateAt.END);
        headText.addView(headName);
        TextView headSinger = new TextView(this);
        headSinger.setText(LxActivity.safe(song.singer));
        headSinger.setTextSize(13);
        headSinger.setTextColor(LxActivity.TEXT_SUB);
        headSinger.setSingleLine(true);
        headSinger.setEllipsize(TextUtils.TruncateAt.END);
        headText.addView(headSinger);
        head.addView(headText, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
        list.addView(head);
        list.addView(menuDivider());

        list.addView(menuRow(favoriteState ? "heart-fill" : "heart",
                favoriteState ? "取消收藏" : "收藏", "", false, v -> {
                    dismissSheet();
                    boolean now = LxActivity.toggleFavorite(store, song);
                    favoriteState = now;
                    toast(now ? "已收藏" : "已取消收藏");
                }));
        list.addView(menuRow("add-music", "添加到歌单", "›", false, v -> showAddToListSheet()));
        list.addView(menuRow("comment", "评论", "", false, v -> {
            dismissSheet();
            showComments();
        }));
        if (!local) {
            String dlValue = downloading
                    ? (downloadPercent >= 0 ? downloadPercent + "%" : "下载中…")
                    : (downloaded != null ? "已下载" : qualityLabel(LxActivity.quality(store)));
            list.addView(menuRow("download", "下载歌曲", dlValue, false, v -> {
                dismissSheet();
                downloadCurrent();
            }));
            if (downloaded != null) {
                list.addView(menuRow("trash", "删除下载", "", true, v -> {
                    dismissSheet();
                    confirmDeleteDownload(song, downloaded);
                }));
            }
            list.addView(menuRow("quality", "音质切换",
                    qualityLabel(LxActivity.quality(store)) + " ›", false, v -> showQualitySheet()));
        }
        String timerValue = player.isSleepTimerActive()
                ? formatMs(player.getSleepTimerRemainingMs()) + " ›" : "关 ›";
        list.addView(menuRow("timer", "定时关闭", timerValue, false, v -> showTimerSheet()));
        boolean desktopOn = LxDesktopLyric.isEnabledSetting(this) || LxDesktopLyric.isRunning();
        list.addView(menuRow(desktopOn ? "lyric-on" : "lyric-off", "桌面歌词",
                desktopOn ? "开" : "关", false, v -> {
                    dismissSheet();
                    toggleDesktopLyric();
                }));
        list.addView(menuRow("dislike", disliked ? "移除不喜欢" : "不喜欢", "", false, v -> {
            dismissSheet();
            boolean now = player.toggleDislike(song);
            toast(now ? "已加入不喜欢" : "已移除不喜欢");
        }));
        list.addView(menuRow("share", "分享", "", false, v -> {
            dismissSheet();
            shareSong(song);
        }));
        list.addView(menuRow("info", "歌曲信息", "", false, v -> {
            dismissSheet();
            showSongInfo(song);
        }));
        showSheet(null, list);
    }

    private void confirmDeleteDownload(LxSong song, LxDownload.Item item) {
        new AlertDialog.Builder(this)
                .setTitle("删除下载")
                .setMessage("确定删除「" + LxActivity.safe(song.name) + "」的本地文件？")
                .setPositiveButton("删除", (dialog, which) -> {
                    boolean ok = LxDownload.delete(this, item);
                    toast(ok ? "已删除下载" : "删除失败");
                    refreshStatus();
                })
                .setNegativeButton("取消", null)
                .show();
    }

    private void shareSong(LxSong song) {
        StringBuilder text = new StringBuilder();
        text.append(LxActivity.safe(song.name));
        if (song.singer != null && !song.singer.isEmpty()) text.append(" - ").append(song.singer);
        if (song.albumName != null && !song.albumName.isEmpty()) {
            text.append(" 《").append(song.albumName).append("》");
        }
        text.append("\n—— 落雪音乐");
        Intent intent = new Intent(Intent.ACTION_SEND);
        intent.setType("text/plain");
        intent.putExtra(Intent.EXTRA_TEXT, text.toString());
        try {
            startActivity(Intent.createChooser(intent, "分享歌曲"));
        } catch (Exception e) {
            toast("无可用分享应用");
        }
    }

    private void showSongInfo(LxSong song) {
        StringBuilder sb = new StringBuilder();
        appendInfo(sb, "歌名", song.name);
        appendInfo(sb, "歌手", song.singer);
        appendInfo(sb, "专辑", song.albumName);
        appendInfo(sb, "来源", sourceName(song.source));
        appendInfo(sb, "时长", song.intervalText());
        appendInfo(sb, "可用音质", song.types);
        appendInfo(sb, "当前音质", LxDownload.isLocalSong(song) ? "本地文件"
                : qualityLabel(LxActivity.quality(store)));
        appendInfo(sb, "歌曲ID", song.songmid);
        if (song.hash != null && !song.hash.isEmpty()) appendInfo(sb, "Hash", song.hash);
        new AlertDialog.Builder(this)
                .setTitle("歌曲信息")
                .setMessage(sb.toString().trim())
                .setPositiveButton("复制歌名", (dialog, which) -> {
                    ClipboardManager cm = (ClipboardManager) getSystemService(Context.CLIPBOARD_SERVICE);
                    if (cm != null) {
                        cm.setPrimaryClip(ClipData.newPlainText("song",
                                LxActivity.safe(song.name) + " - " + LxActivity.safe(song.singer)));
                        toast("已复制");
                    }
                })
                .setNegativeButton("关闭", null)
                .show();
    }

    private void appendInfo(StringBuilder sb, String key, String value) {
        if (value == null || value.isEmpty()) return;
        sb.append(key).append("：").append(value).append('\n');
    }

    // ------------------------------------------------------------------ 添加到歌单（官方 MusicAddModal）

    /**
     * 官方 MusicAddModal：标题「将 X 添加到」+ 我的列表（含收藏）+ 新建列表。
     * 本壳用户歌单存 playlists.json 的 userLists 键 [{id,name,songs[]}]，
     * 与 favorites 同文件互不冲掉（saveFavorites 保留其它键、备份原样进出）；
     * 列表页展示用户歌单待后续刀接通（见 notes 风险）。
     */
    private void showAddToListSheet() {
        if (!alive()) return;
        if (currentSong == null) {
            toast("暂无播放歌曲");
            return;
        }
        final LxSong song = currentSong;
        LinearLayout list = new LinearLayout(this);
        list.setOrientation(LinearLayout.VERTICAL);
        boolean fav = LxActivity.isFavorite(store, song);
        list.addView(menuRow("heart", "我的收藏", fav ? "已在歌单" : "", false, v -> {
            dismissSheet();
            if (LxActivity.isFavorite(store, song)) {
                toast("已在我的收藏");
            } else {
                LxActivity.toggleFavorite(store, song);
                favoriteState = true;
                toast("已添加到我的收藏");
            }
        }));
        for (JsonObject userList : loadUserLists()) {
            String name = userList.has("name") ? userList.get("name").getAsString() : "未命名歌单";
            String id = userList.has("id") ? userList.get("id").getAsString() : "";
            boolean inside = userListContains(userList, song);
            list.addView(menuRow("list", name, inside ? "已在歌单" : "", false, v -> {
                dismissSheet();
                if (inside) {
                    toast("已在「" + name + "」");
                } else if (addToUserList(id, song)) {
                    toast("已添加到「" + name + "」");
                } else {
                    toast("添加失败");
                }
            }));
        }
        list.addView(menuRow("plus", "新建歌单", "", false, v -> {
            dismissSheet();
            showCreateListDialog(song);
        }));
        showSheet("将「" + LxActivity.safe(song.name) + "」添加到", list);
    }

    private void showCreateListDialog(LxSong song) {
        EditText input = new EditText(this);
        input.setHint("歌单名称");
        input.setSingleLine(true);
        new AlertDialog.Builder(this)
                .setTitle("新建歌单")
                .setView(input)
                .setPositiveButton("创建并添加", (dialog, which) -> {
                    String name = input.getText().toString().trim();
                    if (name.isEmpty()) {
                        toast("歌单名不能为空");
                        return;
                    }
                    String id = createUserList(name);
                    if (id != null && addToUserList(id, song)) {
                        toast("已添加到「" + name + "」");
                    } else {
                        toast("创建失败");
                    }
                })
                .setNegativeButton("取消", null)
                .show();
    }

    private JsonObject playlistsRoot() {
        try {
            JsonElement el = JsonParser.parseString(store.read(LxStore.PLAYLISTS, "{}"));
            if (el.isJsonObject()) return el.getAsJsonObject();
        } catch (Exception ignored) {
        }
        return new JsonObject();
    }

    private List<JsonObject> loadUserLists() {
        List<JsonObject> result = new ArrayList<>();
        try {
            JsonObject root = playlistsRoot();
            if (root.has("userLists") && root.get("userLists").isJsonArray()) {
                for (JsonElement el : root.getAsJsonArray("userLists")) {
                    if (el.isJsonObject()) result.add(el.getAsJsonObject());
                }
            }
        } catch (Exception ignored) {
        }
        return result;
    }

    private boolean userListContains(JsonObject userList, LxSong song) {
        try {
            if (!userList.has("songs") || !userList.get("songs").isJsonArray()) return false;
            String key = LxActivity.songKey(song);
            for (JsonElement el : userList.getAsJsonArray("songs")) {
                if (!el.isJsonObject()) continue;
                JsonObject obj = el.getAsJsonObject();
                String other = jsonString(obj, "source") + "|" + jsonString(obj, "songmid")
                        + "|" + jsonString(obj, "hash");
                if (key.equals(other)) return true;
            }
        } catch (Exception ignored) {
        }
        return false;
    }

    private String createUserList(String name) {
        try {
            JsonObject root = playlistsRoot();
            JsonArray lists = root.has("userLists") && root.get("userLists").isJsonArray()
                    ? root.getAsJsonArray("userLists") : new JsonArray();
            String id = "user_" + System.currentTimeMillis();
            JsonObject item = new JsonObject();
            item.addProperty("id", id);
            item.addProperty("name", name);
            item.add("songs", new JsonArray());
            lists.add(item);
            root.add("userLists", lists);
            return store.write(LxStore.PLAYLISTS, root.toString()) ? id : null;
        } catch (Exception e) {
            return null;
        }
    }

    private boolean addToUserList(String id, LxSong song) {
        try {
            JsonObject root = playlistsRoot();
            if (!root.has("userLists") || !root.get("userLists").isJsonArray()) return false;
            for (JsonElement el : root.getAsJsonArray("userLists")) {
                if (!el.isJsonObject()) continue;
                JsonObject item = el.getAsJsonObject();
                if (!id.equals(jsonString(item, "id"))) continue;
                JsonArray songs = item.has("songs") && item.get("songs").isJsonArray()
                        ? item.getAsJsonArray("songs") : new JsonArray();
                JsonObject obj = new JsonObject();
                obj.addProperty("name", LxActivity.safe(song.name));
                obj.addProperty("singer", LxActivity.safe(song.singer));
                obj.addProperty("albumName", LxActivity.safe(song.albumName));
                obj.addProperty("albumId", LxActivity.safe(song.albumId));
                obj.addProperty("source", LxActivity.safe(song.source));
                obj.addProperty("songmid", LxActivity.safe(song.songmid));
                obj.addProperty("hash", LxActivity.safe(song.hash));
                obj.addProperty("duration", song.duration);
                obj.addProperty("img", LxActivity.safe(song.img));
                obj.addProperty("types", LxActivity.safe(song.types));
                if (song.hashes != null && !song.hashes.isEmpty()) {
                    JsonObject hashes = new JsonObject();
                    for (Map.Entry<String, String> entry : song.hashes.entrySet()) {
                        hashes.addProperty(entry.getKey(), entry.getValue());
                    }
                    obj.add("hashes", hashes);
                }
                if ("bottom".equals(store.getSettingString("list.addMusicLocationType", "top"))) {
                    songs.add(obj);
                } else {
                    JsonArray next = new JsonArray();
                    next.add(obj);
                    next.addAll(songs);
                    songs = next;
                }
                item.add("songs", songs);
                return store.write(LxStore.PLAYLISTS, root.toString());
            }
        } catch (Exception ignored) {
        }
        return false;
    }

    private static String jsonString(JsonObject obj, String key) {
        try {
            return obj.has(key) && !obj.get(key).isJsonNull() ? obj.get(key).getAsString() : "";
        } catch (Exception e) {
            return "";
        }
    }

    // ------------------------------------------------------------------ 音质 / 定时 / 桌面歌词

    private void showQualitySheet() {
        if (!alive()) return;
        String current = LxActivity.quality(store);
        LinearLayout list = new LinearLayout(this);
        list.setOrientation(LinearLayout.VERTICAL);
        for (int i = 0; i < LxActivity.QUALITIES.length; i++) {
            final String quality = LxActivity.QUALITIES[i];
            boolean selected = quality.equals(current);
            list.addView(menuRow(selected ? "check" : null,
                    LxActivity.QUALITY_NAMES[i], selected ? "当前" : "", false, v -> {
                        dismissSheet();
                        LxActivity.setQuality(store, quality);
                        refreshStatus();
                        toast("音质已切换为 " + qualityLabel(quality) + "，下次播放生效");
                    }));
        }
        showSheet("音质切换", list);
    }

    /** 官方 TimeoutExitEditModal：输入分钟数；此处常用档位 + 自定义输入。 */
    private void showTimerSheet() {
        if (!alive()) return;
        LinearLayout list = new LinearLayout(this);
        list.setOrientation(LinearLayout.VERTICAL);
        if (player.isSleepTimerActive()) {
            list.addView(menuRow("timer", "定时关闭中",
                    "剩余 " + formatMs(player.getSleepTimerRemainingMs()), false, v -> {
                    }));
            list.addView(menuRow("close", "取消定时", "", true, v -> {
                dismissSheet();
                player.cancelSleepTimer();
                refreshTimerIcon();
                refreshStatus();
                toast("已取消定时关闭");
            }));
            list.addView(menuDivider());
        }
        int[] presets = {15, 30, 45, 60, 90};
        for (int minutes : presets) {
            final int value = minutes;
            list.addView(menuRow(null, value + " 分钟后关闭", "", false, v -> {
                dismissSheet();
                setSleepTimer(value);
            }));
        }
        list.addView(menuRow(null, "自定义分钟数", "›", false, v -> {
            dismissSheet();
            showCustomTimerDialog();
        }));
        showSheet("定时关闭", list);
    }

    private void showCustomTimerDialog() {
        EditText input = new EditText(this);
        input.setHint("分钟数（1-1440）");
        input.setInputType(InputType.TYPE_CLASS_NUMBER);
        input.setSingleLine(true);
        int remembered = player.sleepTimerMinutesSetting();
        if (remembered > 0) input.setText(String.valueOf(remembered));
        new AlertDialog.Builder(this)
                .setTitle("定时关闭")
                .setView(input)
                .setPositiveButton("确定", (dialog, which) -> {
                    try {
                        int minutes = Integer.parseInt(input.getText().toString().trim());
                        if (minutes <= 0 || minutes > 1440) {
                            toast("请输入 1-1440 分钟");
                            return;
                        }
                        setSleepTimer(minutes);
                    } catch (Exception e) {
                        toast("请输入分钟数");
                    }
                })
                .setNegativeButton("取消", null)
                .show();
    }

    private void setSleepTimer(int minutes) {
        player.setSleepTimer(minutes);
        refreshTimerIcon();
        refreshStatus();
        toast(minutes + " 分钟后关闭");
    }

    private void toggleDesktopLyric() {
        if (!alive()) return;
        boolean on = LxDesktopLyric.isEnabledSetting(this) || LxDesktopLyric.isRunning();
        if (on) {
            LxDesktopLyric.stop(this);
            toast("桌面歌词已关闭");
        } else if (LxDesktopLyric.canDraw(this)) {
            if (LxDesktopLyric.start(this)) {
                LxDesktopLyric.refreshSettings(this);
                toast("桌面歌词已开启");
            } else {
                toast("桌面歌词开启失败");
            }
        } else {
            toast("请先授予悬浮窗权限");
            try {
                startActivity(LxDesktopLyric.permissionIntent(this));
            } catch (Exception ignored) {
            }
        }
        refreshDesktopIcon();
    }

    /** 官方桌面歌词键长按：锁定/解锁。 */
    private void toggleDesktopLyricLock() {
        boolean lock = !settingBoolean(LxDesktopLyric.KEY_LOCK, false);
        store.putSetting(LxDesktopLyric.KEY_LOCK, lock);
        LxDesktopLyric.refreshSettings(this);
        toast(lock ? "桌面歌词已锁定" : "桌面歌词已解锁");
    }

    // ------------------------------------------------------------------ 设置弹层（官方 SettingPopup）

    /**
     * 官方 SettingPopup 五项：歌词进度线开关 / 音量 / 播放速度 / 歌词字号 / 歌词对齐。
     * 音量走系统媒体音量真生效；播放速度 LxPlayer 未暴露接口，置灰标注（见 notes）。
     */
    private void showSettingSheet() {
        if (!alive()) return;
        LinearLayout list = new LinearLayout(this);
        list.setOrientation(LinearLayout.VERTICAL);
        list.setPadding(dp(20), 0, dp(20), 0);

        boolean showProgress = settingBoolean("playDetail.isShowLyricProgressSetting", false);
        list.addView(settingSwitchRow("显示歌词进度线（点歌词行跳转）", showProgress, checked -> {
            store.putSetting("playDetail.isShowLyricProgressSetting", checked);
        }));

        // 音量（官方 player.volume 0-100；此处映射系统媒体音量）
        final AudioManager audio = (AudioManager) getSystemService(Context.AUDIO_SERVICE);
        if (audio != null) {
            int max = audio.getStreamMaxVolume(AudioManager.STREAM_MUSIC);
            int current = audio.getStreamVolume(AudioManager.STREAM_MUSIC);
            list.addView(settingSliderRow("音量", max <= 0 ? 0 : current * 100 / max, 0, 100,
                    value -> value + "", value -> {
                        int target = Math.round(value / 100f * max);
                        audio.setStreamVolume(AudioManager.STREAM_MUSIC, target, 0);
                        store.putSetting("player.volume", value / 100.0);
                    }));
        }

        // 播放速度：无接口，置灰
        TextView rateRow = new TextView(this);
        rateRow.setText("播放速度    1.00x（暂不支持，需播放器接口）");
        rateRow.setTextSize(15);
        rateRow.setTextColor(LxActivity.TEXT_SUB);
        rateRow.setPadding(0, dp(14), 0, dp(14));
        list.addView(rateRow);

        int fontSize = store.getSettingInt("playDetail.vertical.style.lrcFontSize", 210);
        list.addView(settingSliderRow("歌词字体大小", fontSize, 100, 300,
                value -> value + "", value -> {
                    store.putSetting("playDetail.vertical.style.lrcFontSize", (long) value);
                    if (lyricAdapter != null) lyricAdapter.notifyDataSetChanged();
                }));

        TextView alignTitle = new TextView(this);
        alignTitle.setText("歌词对齐");
        alignTitle.setTextSize(15);
        alignTitle.setTextColor(LxActivity.TEXT_MAIN);
        alignTitle.setPadding(0, dp(14), 0, dp(6));
        list.addView(alignTitle);
        LinearLayout alignRow = new LinearLayout(this);
        alignRow.setOrientation(LinearLayout.HORIZONTAL);
        String[] alignIds = {"left", "center", "right"};
        String[] alignNames = {"左对齐", "居中", "右对齐"};
        String currentAlign = store.getSettingString("playDetail.style.align", "left");
        for (int i = 0; i < alignIds.length; i++) {
            final String alignId = alignIds[i];
            TextView chip = new TextView(this);
            chip.setText(alignNames[i]);
            chip.setTextSize(14);
            chip.setGravity(Gravity.CENTER);
            chip.setPadding(dp(14), dp(8), dp(14), dp(8));
            boolean selected = alignId.equals(currentAlign);
            chip.setTextColor(selected ? Color.WHITE : LxActivity.TEXT_MAIN);
            chip.setBackground(rounded(selected ? LxActivity.PRIMARY : LxActivity.CHIP_BG, dp(16)));
            chip.setOnClickListener(v -> {
                store.putSetting("playDetail.style.align", alignId);
                if (lyricAdapter != null) lyricAdapter.notifyDataSetChanged();
                dismissSheet();
                showSettingSheet();
            });
            LinearLayout.LayoutParams chipLp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            chipLp.rightMargin = dp(10);
            alignRow.addView(chip, chipLp);
        }
        list.addView(alignRow);
        showSheet("播放页设置", list);
    }

    private interface SwitchAction {
        void onChange(boolean checked);
    }

    private View settingSwitchRow(String label, boolean checked, SwitchAction action) {
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setMinimumHeight(dp(52));
        TextView labelView = new TextView(this);
        labelView.setText(label);
        labelView.setTextSize(15);
        labelView.setTextColor(LxActivity.TEXT_MAIN);
        row.addView(labelView, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
        final boolean[] state = {checked};
        TextView toggle = new TextView(this);
        toggle.setTextSize(14);
        toggle.setGravity(Gravity.CENTER);
        toggle.setPadding(dp(14), dp(6), dp(14), dp(6));
        Runnable render = () -> {
            toggle.setText(state[0] ? "开" : "关");
            toggle.setTextColor(state[0] ? Color.WHITE : LxActivity.TEXT_SUB);
            toggle.setBackground(rounded(state[0] ? LxActivity.PRIMARY : LxActivity.CHIP_BG, dp(14)));
        };
        render.run();
        toggle.setOnClickListener(v -> {
            state[0] = !state[0];
            render.run();
            action.onChange(state[0]);
        });
        row.addView(toggle);
        return row;
    }

    private interface SliderFormat {
        String format(int value);
    }

    private interface SliderAction {
        void onChange(int value);
    }

    private View settingSliderRow(String label, int value, int min, int max,
                                  SliderFormat format, SliderAction action) {
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setPadding(0, dp(10), 0, dp(2));
        LinearLayout head = new LinearLayout(this);
        head.setOrientation(LinearLayout.HORIZONTAL);
        TextView labelView = new TextView(this);
        labelView.setText(label);
        labelView.setTextSize(15);
        labelView.setTextColor(LxActivity.TEXT_MAIN);
        head.addView(labelView, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
        TextView valueView = new TextView(this);
        valueView.setText(format.format(value));
        valueView.setTextSize(14);
        valueView.setTextColor(LxActivity.TEXT_SUB);
        head.addView(valueView);
        box.addView(head);
        SeekBar bar = new SeekBar(this);
        bar.setMax(max - min);
        bar.setProgress(Math.max(0, Math.min(max - min, value - min)));
        bar.setProgressTintList(ColorStateList.valueOf(LxActivity.PRIMARY));
        bar.setProgressBackgroundTintList(ColorStateList.valueOf(theme.primaryColorWithAlpha(64)));
        bar.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            @Override
            public void onProgressChanged(SeekBar seekBar, int progress, boolean fromUser) {
                int current = min + progress;
                valueView.setText(format.format(current));
                if (fromUser) action.onChange(current);
            }

            @Override
            public void onStartTrackingTouch(SeekBar seekBar) {
            }

            @Override
            public void onStopTrackingTouch(SeekBar seekBar) {
            }
        });
        box.addView(bar);
        return box;
    }

    // ------------------------------------------------------------------ 歌曲 / 歌词 / 封面

    private void showSong(LxSong song) {
        if (!alive()) return;
        currentSong = song;
        if (song == null) {
            currentKey = "";
            nameView.setText("暂无播放");
            singerView.setText("");
            setLyricText("");
            return;
        }
        String key = LxActivity.songKey(song);
        nameView.setText(LxActivity.safe(song.name));
        StringBuilder sub = new StringBuilder(LxActivity.safe(song.singer));
        if (song.albumName != null && !song.albumName.isEmpty()) {
            if (sub.length() > 0) sub.append(" · ");
            sub.append(song.albumName);
        }
        singerView.setText(sub.toString());
        updateFavoriteButton(LxActivity.isFavorite(store, song));
        updatePlayButton(player.isPlaying());
        updateDownloadButton(song);
        if (key.equals(currentKey)) return;
        currentKey = key;
        if (commentDialog != null && commentDialog.isShowing() && !key.equals(commentKey)) {
            commentDialog.dismiss();
        }
        loadCover(song);
        loadLyric(song, key);
    }

    private void loadCover(LxSong song) {
        if (!alive()) return;
        if (song.img != null && !song.img.isEmpty()) {
            glideCover(song.img);
            return;
        }
        glideCover(null);
        final String key = currentKey;
        new Thread(() -> {
            try {
                String pic = LxApi.pic(song);
                if (pic != null && !pic.isEmpty()) {
                    ui(() -> {
                        if (key.equals(currentKey)) glideCover(pic);
                    });
                }
            } catch (Exception ignored) {
            }
        }).start();
    }

    private void glideCover(String url) {
        if (!alive() || cover == null) return;
        if (url == null || url.isEmpty()) {
            Glide.with(getApplicationContext()).clear(cover);
            cover.setImageDrawable(new ColorDrawable(LxActivity.CHIP_BG));
            return;
        }
        Glide.with(getApplicationContext())
                .load(url)
                .placeholder(new ColorDrawable(LxActivity.CHIP_BG))
                .error(new ColorDrawable(LxActivity.CHIP_BG))
                .apply(RequestOptions.bitmapTransform(new RoundedCorners(dp(4))))
                .centerCrop()
                .into(cover);
    }

    private void loadLyric(LxSong song, String key) {
        if (!alive()) return;
        setLyricText("歌词加载中…");
        new Thread(() -> {
            LxApi.Lyric lyric = null;
            try {
                // 三路歌词：原文+翻译+罗马音（tx QRC 有翻译/罗马音，其它平台多只有原文）
                lyric = LxApi.lyricFull(song);
            } catch (Exception ignored) {
            }
            if (lyric == null || lyric.lyric == null || lyric.lyric.trim().isEmpty()) {
                try {
                    String text = LxApi.lyric(song);
                    if (text != null && !text.trim().isEmpty()) {
                        if (lyric == null) lyric = new LxApi.Lyric();
                        lyric.lyric = text;
                    }
                } catch (Exception ignored) {
                }
            }
            final LxApi.Lyric result = lyric;
            ui(() -> {
                if (!key.equals(currentKey)) return; // 已切歌，丢弃迟到歌词
                lastLyric = result;
                lastLyricKey = key;
                renderLyricFromCache();
            });
        }).start();
    }

    /** 占位歌词（加载中/暂无播放）：清掉三路缓存，只显示一行。 */
    private void setLyricText(String text) {
        if (!alive()) return;
        lastLyric = null;
        lastLyricKey = "";
        lyricLines.clear();
        lyricLines.add(new LyricLine(0, text == null || text.trim().isEmpty() ? "暂无歌词" : text.trim()));
        currentLyricIndex = -1;
        lyricAdapter.notifyDataSetChanged();
        lyricList.setSelection(0);
    }

    private String lyricSettingSignature() {
        return settingBoolean("player.isShowLyricTranslation", false) + "/"
                + settingBoolean("player.isShowLyricRoma", false) + "/"
                + settingBoolean("player.isS2t", false);
    }

    /**
     * 按当前设置把缓存的三路歌词渲染成行：原文为主行，翻译/罗马音（开关开且有数据）
     * 按时间戳对齐拼到该行副行；player.isS2t 开时原文与翻译做简转繁。
     */
    private void renderLyricFromCache() {
        if (!alive()) return;
        lyricSettingSig = lyricSettingSignature();
        boolean showTranslation = settingBoolean("player.isShowLyricTranslation", false);
        boolean showRoma = settingBoolean("player.isShowLyricRoma", false);
        boolean s2t = settingBoolean("player.isS2t", false);
        lyricLines.clear();
        if (lastLyric != null) {
            List<LyricLine> main = parseLrc(lastLyric.lyric);
            Map<Long, String> translations = showTranslation ? lyricMap(lastLyric.tlyric) : null;
            Map<Long, String> romas = showRoma ? lyricMap(lastLyric.rlyric) : null;
            for (LyricLine line : main) {
                String text = s2t ? toTraditional(line.text) : line.text;
                StringBuilder sub = new StringBuilder();
                String translation = subLineAt(translations, line.timeMs);
                if (translation != null && !translation.isEmpty()) {
                    sub.append(s2t ? toTraditional(translation) : translation);
                }
                String roma = subLineAt(romas, line.timeMs);
                if (roma != null && !roma.isEmpty()) {
                    if (sub.length() > 0) sub.append('\n');
                    sub.append(roma);
                }
                lyricLines.add(new LyricLine(line.timeMs, text, sub.toString()));
            }
        }
        if (lyricLines.isEmpty()) {
            lyricLines.add(new LyricLine(0, "暂无歌词"));
        }
        currentLyricIndex = -1;
        lyricAdapter.notifyDataSetChanged();
        lyricList.setSelection(0);
    }

    /** 副歌词（翻译/罗马音）按时间戳建表；同时间戳多行用换行拼。 */
    private static Map<Long, String> lyricMap(String lrc) {
        Map<Long, String> map = new HashMap<>();
        for (LyricLine line : parseLrc(lrc)) {
            if (line.text == null || line.text.trim().isEmpty()) continue;
            String existing = map.get(line.timeMs);
            map.put(line.timeMs, existing == null ? line.text : existing + "\n" + line.text);
        }
        return map;
    }

    /** 取副行：先精确时间戳，找不到再取 600ms 内最近的一条（翻译 LRC 时间戳常有小偏差）。 */
    private static String subLineAt(Map<Long, String> map, long timeMs) {
        if (map == null || map.isEmpty()) return null;
        String exact = map.get(timeMs);
        if (exact != null) return exact;
        String best = null;
        long bestDiff = 601;
        for (Map.Entry<Long, String> entry : map.entrySet()) {
            long diff = Math.abs(entry.getKey() - timeMs);
            if (diff < bestDiff) {
                bestDiff = diff;
                best = entry.getValue();
            }
        }
        return best;
    }

    private boolean settingBoolean(String key, boolean def) {
        try {
            return store != null && store.getSettingBoolean(key, def);
        } catch (Exception e) {
            return def;
        }
    }

    /** common.allowProgressBarSeek（默认开）：关则播放页进度条不可拖（仍随播放进度走）。 */
    private boolean allowProgressSeek() {
        return settingBoolean("common.allowProgressBarSeek", true);
    }

    private void applyProgressSeekSetting() {
        if (seekBar != null) seekBar.setEnabled(allowProgressSeek());
    }


    // 简转繁常用字映射（成对：简繁简繁…）。非完整转换表：未收录字保持原样，
    // 一简对多繁（如 干/发/后）取歌词最常见义；官方用完整转换库，本实现为轻量近似。
    private static final String S2T_PAIRS =
            "爱愛乐樂听聽说說话話语語词詞诗詩梦夢泪淚伤傷离離别別远遠长長时時間間过過还還来來没沒为為这這个個们們么麼里裏后後国國风風云雲飞飛鸟鳥鱼魚马馬龙龍凤鳳见見现現发發头頭脸臉恋戀记記忆憶怀懷愿願护護拥擁牵牽电電雾霧岛島乡鄉镇鎮爷爺儿兒岁歲昼晝晓曉游遊读讀写寫画畫书書学學问問丽麗难難轻輕浅淺浓濃欢歡忧憂独獨单單双雙谁誰无無经經将將会會让讓给給从從对對与與万萬亿億两兩几幾开開关關门門灯燈声聲响響红紅绿綠蓝藍黄黃叶葉树樹兰蘭莲蓮烟煙运運缘緣祸禍节節车車机機视視频頻网網络絡线線结結终終点點却卻暂暫温溫凉涼热熱阳陽灵靈总總应應該該当當觉覺转轉寻尋觅覓飘飄扬揚随隨荡蕩松鬆简簡單單复複杂雜满滿圆圓团團庆慶历歷传傳边邊滩灘屿嶼桥橋庄莊麦麥丰豐认認識識习習题題试試验驗图圖钢鋼弹彈边邊";
    private static final Map<Character, Character> S2T_MAP = buildS2tMap();

    private static Map<Character, Character> buildS2tMap() {
        Map<Character, Character> map = new HashMap<>();
        for (int i = 0; i + 1 < S2T_PAIRS.length(); i += 2) {
            map.put(S2T_PAIRS.charAt(i), S2T_PAIRS.charAt(i + 1));
        }
        return map;
    }

    static String toTraditional(String text) {
        if (text == null || text.isEmpty()) return text == null ? "" : text;
        StringBuilder sb = new StringBuilder(text.length());
        for (int i = 0; i < text.length(); i++) {
            char c = text.charAt(i);
            Character converted = S2T_MAP.get(c);
            sb.append(converted == null ? c : converted.charValue());
        }
        return sb.toString();
    }

    /** 解析 LRC：[mm:ss.xx]歌词，一行可带多个时间标签。 */
    static List<LyricLine> parseLrc(String lrc) {
        List<LyricLine> lines = new ArrayList<>();
        if (lrc == null || lrc.trim().isEmpty()) return lines;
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
            for (long time : times) lines.add(new LyricLine(time, text));
        }
        Collections.sort(lines, (a, b) -> Long.compare(a.timeMs, b.timeMs));
        return lines;
    }

    static class LyricLine {
        final long timeMs;
        final String text;
        /** 副行（翻译/罗马音，可多行），空串表示无。 */
        final String subText;

        LyricLine(long timeMs, String text) {
            this(timeMs, text, "");
        }

        LyricLine(long timeMs, String text, String subText) {
            this.timeMs = timeMs;
            this.text = text;
            this.subText = subText == null ? "" : subText;
        }
    }


    // ------------------------------------------------------------------ 评论 / 下载

    private void showComments() {
        if (!alive()) return;
        if (currentSong == null) {
            toast("暂无播放歌曲");
            return;
        }
        if (LxDownload.isLocalSong(currentSong)) {
            toast("本地歌曲暂无评论");
            return;
        }
        final LxSong song = currentSong;
        commentKey = LxActivity.songKey(song);
        commentHot = false;
        commentPage = 0;
        commentHasMore = false;
        commentData.clear();

        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setPadding(dp(16), dp(8), dp(16), dp(8));

        LinearLayout tabs = new LinearLayout(this);
        tabs.setOrientation(LinearLayout.HORIZONTAL);
        commentNewTab = textButton("最新评论");
        commentNewTab.setOnClickListener(v -> switchCommentTab(song, false));
        tabs.addView(commentNewTab, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
        commentHotTab = textButton("热门评论");
        commentHotTab.setOnClickListener(v -> switchCommentTab(song, true));
        tabs.addView(commentHotTab, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
        root.addView(tabs);

        commentStatus = new TextView(this);
        commentStatus.setTextSize(13);
        commentStatus.setTextColor(LxActivity.TEXT_SUB);
        commentStatus.setGravity(Gravity.CENTER);
        commentStatus.setPadding(0, dp(8), 0, dp(8));
        root.addView(commentStatus);

        ListView list = new ListView(this);
        list.setDivider(new ColorDrawable(LxActivity.DIVIDER));
        list.setDividerHeight(1);
        commentAdapter = new CommentAdapter();
        list.setAdapter(commentAdapter);
        root.addView(list, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(420)));

        commentMoreButton = textButton("加载更多");
        commentMoreButton.setVisibility(View.GONE);
        commentMoreButton.setOnClickListener(v -> loadComments(song, commentPage + 1));
        root.addView(commentMoreButton);

        commentDialog = new AlertDialog.Builder(this)
                .setTitle(LxActivity.safe(song.name) + " · 评论")
                .setView(root)
                .setNegativeButton("关闭", null)
                .create();
        commentDialog.setOnDismissListener(d -> {
            if (commentDialog == d) commentDialog = null;
        });
        commentDialog.show();
        updateCommentTabs();
        loadComments(song, 1);
    }

    private void switchCommentTab(LxSong song, boolean hot) {
        if (commentHot == hot || commentLoading) return;
        commentHot = hot;
        commentPage = 0;
        commentHasMore = false;
        commentData.clear();
        if (commentAdapter != null) commentAdapter.notifyDataSetChanged();
        updateCommentTabs();
        loadComments(song, 1);
    }

    private void updateCommentTabs() {
        if (commentNewTab != null) {
            commentNewTab.setTextColor(commentHot ? LxActivity.TEXT_SUB : LxActivity.PRIMARY_DARK);
            commentNewTab.setTypeface(commentHot ? Typeface.DEFAULT : Typeface.DEFAULT_BOLD);
        }
        if (commentHotTab != null) {
            commentHotTab.setTextColor(commentHot ? LxActivity.PRIMARY_DARK : LxActivity.TEXT_SUB);
            commentHotTab.setTypeface(commentHot ? Typeface.DEFAULT_BOLD : Typeface.DEFAULT);
        }
    }

    private void loadComments(LxSong song, int page) {
        if (commentLoading || song == null) return;
        final String key = LxActivity.songKey(song);
        final boolean hot = commentHot;
        commentLoading = true;
        if (commentStatus != null) commentStatus.setText("评论加载中…");
        if (commentMoreButton != null) commentMoreButton.setVisibility(View.GONE);
        LxComments.load(song, page, 20, hot, new LxComments.Callback() {
            @Override
            public void onResult(LxComments.Page result) {
                ui(() -> {
                    commentLoading = false;
                    // 切歌/切 tab/对话框已关：丢弃迟到结果
                    if (!key.equals(commentKey) || hot != commentHot
                            || commentDialog == null || !commentDialog.isShowing()) return;
                    commentPage = result.page;
                    commentHasMore = result.hasMore();
                    if (page == 1) commentData.clear();
                    commentData.addAll(result.comments);
                    commentAdapter.notifyDataSetChanged();
                    if (commentData.isEmpty()) {
                        commentStatus.setText("暂无评论");
                    } else {
                        commentStatus.setText("共 " + result.total + " 条评论，已加载 " + commentData.size() + " 条");
                    }
                    commentMoreButton.setVisibility(commentHasMore ? View.VISIBLE : View.GONE);
                });
            }

            @Override
            public void onError(String message) {
                ui(() -> {
                    commentLoading = false;
                    if (!key.equals(commentKey) || hot != commentHot
                            || commentDialog == null || !commentDialog.isShowing()) return;
                    commentStatus.setText(message == null ? "获取评论失败" : message);
                    commentMoreButton.setVisibility(commentData.isEmpty() ? View.GONE : View.VISIBLE);
                });
            }
        });
    }

    private class CommentAdapter extends BaseAdapter {
        @Override
        public int getCount() {
            return commentData.size();
        }

        @Override
        public Object getItem(int position) {
            return commentData.get(position);
        }

        @Override
        public long getItemId(int position) {
            return position;
        }

        @Override
        public View getView(int position, View convertView, ViewGroup parent) {
            CommentHolder holder;
            if (convertView != null && convertView.getTag() instanceof CommentHolder) {
                holder = (CommentHolder) convertView.getTag();
            } else {
                LinearLayout row = new LinearLayout(LxPlayActivity.this);
                row.setOrientation(LinearLayout.HORIZONTAL);
                row.setPadding(dp(4), dp(10), dp(4), dp(10));
                holder = new CommentHolder();
                holder.avatar = new ImageView(LxPlayActivity.this);
                holder.avatar.setScaleType(ImageView.ScaleType.CENTER_CROP);
                holder.avatar.setBackground(rounded(LxActivity.CHIP_BG, dp(18)));
                row.addView(holder.avatar, new LinearLayout.LayoutParams(dp(36), dp(36)));
                LinearLayout texts = new LinearLayout(LxPlayActivity.this);
                texts.setOrientation(LinearLayout.VERTICAL);
                texts.setPadding(dp(10), 0, 0, 0);
                holder.meta = new TextView(LxPlayActivity.this);
                holder.meta.setTextSize(12);
                holder.meta.setTextColor(LxActivity.TEXT_SUB);
                texts.addView(holder.meta);
                holder.content = new TextView(LxPlayActivity.this);
                holder.content.setTextSize(15);
                holder.content.setTextColor(LxActivity.TEXT_MAIN);
                holder.content.setPadding(0, dp(3), 0, 0);
                texts.addView(holder.content);
                holder.reply = new TextView(LxPlayActivity.this);
                holder.reply.setTextSize(13);
                holder.reply.setTextColor(LxActivity.TEXT_SUB);
                holder.reply.setBackground(rounded(LxActivity.CHIP_BG, dp(8)));
                holder.reply.setPadding(dp(8), dp(6), dp(8), dp(6));
                LinearLayout.LayoutParams replyLp = new LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
                replyLp.topMargin = dp(6);
                texts.addView(holder.reply, replyLp);
                row.addView(texts, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
                row.setTag(holder);
                convertView = row;
            }
            LxComments.Comment comment = commentData.get(position);
            StringBuilder meta = new StringBuilder(LxActivity.safe(comment.user));
            if (comment.time != null && !comment.time.isEmpty()) meta.append("  ·  ").append(comment.time);
            if (comment.like > 0) meta.append("  ·  ♥ ").append(comment.like);
            holder.meta.setText(meta.toString());
            holder.content.setText(LxActivity.safe(comment.content));
            if (comment.reply == null || comment.reply.isEmpty()) {
                holder.reply.setVisibility(View.GONE);
            } else {
                holder.reply.setVisibility(View.VISIBLE);
                StringBuilder reply = new StringBuilder();
                for (LxComments.Comment r : comment.reply) {
                    if (reply.length() > 0) reply.append('\n');
                    reply.append(LxActivity.safe(r.user)).append("：").append(LxActivity.safe(r.content));
                }
                holder.reply.setText(reply.toString());
            }
            if (comment.avatar != null && comment.avatar.startsWith("http")) {
                Glide.with(getApplicationContext())
                        .load(comment.avatar)
                        .placeholder(new ColorDrawable(LxActivity.CHIP_BG))
                        .error(new ColorDrawable(LxActivity.CHIP_BG))
                        .circleCrop()
                        .into(holder.avatar);
            } else {
                Glide.with(getApplicationContext()).clear(holder.avatar);
                holder.avatar.setImageDrawable(new ColorDrawable(LxActivity.CHIP_BG));
            }
            return convertView;
        }
    }

    private static class CommentHolder {
        ImageView avatar;
        TextView meta;
        TextView content;
        TextView reply;
    }


    private void downloadCurrent() {
        if (!alive() || downloading) return;
        if (currentSong == null) {
            toast("暂无播放歌曲");
            return;
        }
        if (LxDownload.isLocalSong(currentSong)) {
            toast("本地歌曲无需下载");
            return;
        }
        final LxSong song = currentSong;
        final String key = LxActivity.songKey(song);
        final String quality = LxActivity.quality(store);
        LxDownload.Item existing = LxDownload.find(this, song, quality);
        if (existing != null) {
            toast("已下载：" + existing.fileName);
            updateDownloadButton(song);
            return;
        }
        downloading = true;
        downloadPercent = -1;
        refreshStatus();
        LxDownload.Callback callback = new LxDownload.Callback() {
            @Override
            public void onProgress(LxSong s, long downloaded, long total, int percent) {
                ui(() -> {
                    if (!key.equals(currentKey)) return;
                    downloadPercent = percent;
                    refreshStatus();
                });
            }

            @Override
            public void onSuccess(LxDownload.Item item) {
                ui(() -> {
                    downloading = false;
                    downloadPercent = -1;
                    refreshStatus();
                    toast("已下载：" + item.fileName);
                    if (key.equals(currentKey)) updateDownloadButton(song);
                });
            }

            @Override
            public void onError(LxSong s, String message) {
                ui(() -> {
                    downloading = false;
                    downloadPercent = -1;
                    refreshStatus();
                    toast(message == null ? "下载失败" : message);
                    if (key.equals(currentKey)) updateDownloadButton(song);
                });
            }
        };
        // 正在播放这首且已有直链：复用免二次取链；否则走音源脚本取链下载
        String url = player == null ? null : player.currentUrl();
        LxSong playing = player == null ? null : player.currentSong();
        if (url != null && url.startsWith("http") && playing != null
                && key.equals(LxActivity.songKey(playing))) {
            LxDownload.downloadWithUrl(this, song, quality, url, callback);
        } else {
            LxDownload.download(this, song, quality, callback);
        }
    }

    // ------------------------------------------------------------------ 歌词列表（官方 Lyric）

    /**
     * 官方歌词行：paddingV 10、字号 lrcFontSize/10（默认 21sp）、行高 1.3、
     * 当前行主色、非当前行灰色 0.6 透明度、翻译/罗马音 0.8 倍字号，
     * 对齐 playDetail.style.align（官方默认 left）。
     */
    private class LyricAdapter extends BaseAdapter {
        @Override
        public int getCount() {
            return lyricLines.size();
        }

        @Override
        public Object getItem(int position) {
            return lyricLines.get(position);
        }

        @Override
        public long getItemId(int position) {
            return position;
        }

        @Override
        public View getView(int position, View convertView, ViewGroup parent) {
            TextView view;
            if (convertView instanceof TextView) {
                view = (TextView) convertView;
            } else {
                view = new TextView(LxPlayActivity.this);
                view.setPadding(0, dp(10), 0, dp(10));
            }
            boolean current = position == currentLyricIndex;
            LyricLine line = lyricLines.get(position);
            float fontSize = store.getSettingInt("playDetail.vertical.style.lrcFontSize", 210) / 10f;
            String align = store.getSettingString("playDetail.style.align", "left");
            view.setGravity("center".equals(align) ? Gravity.CENTER
                    : "right".equals(align) ? Gravity.END : Gravity.START);
            if (line.subText.isEmpty()) {
                view.setText(line.text);
            } else {
                SpannableString spannable = new SpannableString(line.text + "\n" + line.subText);
                int subStart = line.text.length() + 1;
                spannable.setSpan(new RelativeSizeSpan(0.8f), subStart, spannable.length(),
                        Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
                spannable.setSpan(new ForegroundColorSpan(
                                current ? theme.primaryLightColor(2) : LxActivity.TEXT_SUB),
                        subStart, spannable.length(), Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
                view.setText(spannable);
            }
            view.setTextSize(fontSize);
            view.setLineSpacing(0, 1.3f);
            view.setTextColor(current ? LxActivity.PRIMARY : LxActivity.TEXT_SUB);
            view.setAlpha(current ? 1f : 0.65f);
            return view;
        }
    }

    // ------------------------------------------------------------------ 进度同步

    /** 每 500ms 同步进度/歌词高亮/切歌（监听回调之外再兜底轮询）。 */
    private void tick() {
        if (!alive()) return;
        try {
            LxSong song = player.currentSong();
            if (song != null && !LxActivity.songKey(song).equals(currentKey)) showSong(song);
            long duration = player.getDuration();
            long position = player.getPosition();
            if (duration > 0) {
                seekBar.setMax((int) Math.min(duration, Integer.MAX_VALUE));
                if (!dragging) seekBar.setProgress((int) Math.min(position, Integer.MAX_VALUE));
                durationView.setText(formatMs(duration));
            }
            if (!dragging) positionView.setText(formatMs(position));
            updatePlayButton(player.isPlaying());
            updateLyricHighlight(position);
            refreshTimerIcon();
            refreshStatus();
        } catch (Exception ignored) {
        }
    }

    private void updateLyricHighlight(long positionMs) {
        if (lyricLines.isEmpty()) return;
        int index = -1;
        for (int i = 0; i < lyricLines.size(); i++) {
            if (lyricLines.get(i).timeMs <= positionMs) index = i;
            else break;
        }
        if (index == currentLyricIndex) return;
        currentLyricIndex = index;
        lyricAdapter.notifyDataSetChanged();
        // 官方：当前行滚到列表 42% 处；手动拖动期间暂停自动滚动
        if (index >= 0 && lyricPage && !lyricScrollPaused) scrollLyricTo(index);
    }

    private void scrollLyricTo(int index) {
        if (lyricList == null || index < 0) return;
        int offset = (int) (lyricList.getHeight() * 0.42f);
        lyricList.smoothScrollToPositionFromTop(index, offset);
    }

    private static String formatMs(long ms) {
        if (ms < 0) ms = 0;
        long seconds = ms / 1000;
        return String.format("%d:%02d", seconds / 60, seconds % 60);
    }

    private void toast(String text) {
        if (!alive()) return;
        Toast.makeText(getApplicationContext(), text, Toast.LENGTH_SHORT).show();
    }

    private boolean alive() {
        return !isFinishing() && !isDestroyed();
    }

    /** 异步回调统一守卫：界面已销毁/正在关闭时丢弃 UI 更新，避免 Glide 等崩溃。 */
    private void ui(Runnable action) {
        if (action == null) return;
        runOnUiThread(() -> {
            if (alive()) action.run();
        });
    }

    private int dp(int value) {
        return (int) (value * getResources().getDisplayMetrics().density + 0.5f);
    }

    // ------------------------------------------------------------------ 自绘图标（统一线性风格）

    /**
     * 程序化线性图标，替代官方 iconfont（chevron-left/slider/music_time/
     * lyric-on/off/add-music/list-xxx/comment/prevMusic/nextMusic/play/pause 等），
     * 避免 unicode 符号字形不一致。坐标系 24x24，按 iconSizePx 缩放居中。
     */
    static class IconView extends View {
        private String icon;
        private int color;
        private final int iconSizePx;
        private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);

        IconView(Context context, String icon, int color, int iconSizePx) {
            super(context);
            this.icon = icon;
            this.color = color;
            this.iconSizePx = iconSizePx;
        }

        void setIcon(String icon) {
            if (!icon.equals(this.icon)) {
                this.icon = icon;
                invalidate();
            }
        }

        void setIconColor(int color) {
            if (color != this.color) {
                this.color = color;
                invalidate();
            }
        }

        @Override
        protected void onMeasure(int widthMeasureSpec, int heightMeasureSpec) {
            int w = MeasureSpec.getMode(widthMeasureSpec) == MeasureSpec.EXACTLY
                    ? MeasureSpec.getSize(widthMeasureSpec) : iconSizePx;
            int h = MeasureSpec.getMode(heightMeasureSpec) == MeasureSpec.EXACTLY
                    ? MeasureSpec.getSize(heightMeasureSpec) : iconSizePx;
            setMeasuredDimension(w, h);
        }

        @Override
        protected void onDraw(Canvas canvas) {
            super.onDraw(canvas);
            float size = Math.min(iconSizePx, Math.min(getWidth(), getHeight()));
            float scale = size / 24f;
            canvas.save();
            canvas.translate((getWidth() - size) / 2f, (getHeight() - size) / 2f);
            canvas.scale(scale, scale);
            paint.setColor(color);
            paint.setStrokeCap(Paint.Cap.ROUND);
            paint.setStrokeJoin(Paint.Join.ROUND);
            drawIcon(canvas);
            canvas.restore();
        }

        private void stroke(float width) {
            paint.setStyle(Paint.Style.STROKE);
            paint.setStrokeWidth(width);
        }

        private void fill() {
            paint.setStyle(Paint.Style.FILL);
        }

        private void line(Canvas c, float x1, float y1, float x2, float y2) {
            c.drawLine(x1, y1, x2, y2, paint);
        }

        private void drawIcon(Canvas c) {
            switch (icon) {
                case "back":
                    stroke(2f);
                    Path back = new Path();
                    back.moveTo(15, 4);
                    back.lineTo(7, 12);
                    back.lineTo(15, 20);
                    c.drawPath(back, paint);
                    break;
                case "more":
                    fill();
                    c.drawCircle(5, 12, 1.8f, paint);
                    c.drawCircle(12, 12, 1.8f, paint);
                    c.drawCircle(19, 12, 1.8f, paint);
                    break;
                case "timer":
                    stroke(1.8f);
                    c.drawCircle(12, 13, 8, paint);
                    line(c, 12, 13, 12, 8.5f);
                    line(c, 12, 13, 15.5f, 15);
                    line(c, 9, 2.5f, 15, 2.5f);
                    break;
                case "slider":
                    stroke(1.8f);
                    line(c, 3, 7, 21, 7);
                    line(c, 3, 12, 21, 12);
                    line(c, 3, 17, 21, 17);
                    fill();
                    c.drawCircle(8, 7, 2.4f, paint);
                    c.drawCircle(16, 12, 2.4f, paint);
                    c.drawCircle(10, 17, 2.4f, paint);
                    break;
                case "play":
                    fill();
                    Path play = new Path();
                    play.moveTo(7, 4);
                    play.lineTo(20, 12);
                    play.lineTo(7, 20);
                    play.close();
                    c.drawPath(play, paint);
                    break;
                case "pause":
                    fill();
                    c.drawRoundRect(new RectF(6, 4, 10, 20), 1.2f, 1.2f, paint);
                    c.drawRoundRect(new RectF(14, 4, 18, 20), 1.2f, 1.2f, paint);
                    break;
                case "prev":
                    fill();
                    c.drawRoundRect(new RectF(4, 5, 6.6f, 19), 1f, 1f, paint);
                    Path prev = new Path();
                    prev.moveTo(20, 5);
                    prev.lineTo(9, 12);
                    prev.lineTo(20, 19);
                    prev.close();
                    c.drawPath(prev, paint);
                    break;
                case "next":
                    fill();
                    c.drawRoundRect(new RectF(17.4f, 5, 20, 19), 1f, 1f, paint);
                    Path next = new Path();
                    next.moveTo(4, 5);
                    next.lineTo(15, 12);
                    next.lineTo(4, 19);
                    next.close();
                    c.drawPath(next, paint);
                    break;
                case "comment":
                    stroke(1.8f);
                    Path bubble = new Path();
                    bubble.moveTo(4, 5);
                    bubble.lineTo(20, 5);
                    bubble.lineTo(20, 16);
                    bubble.lineTo(12, 16);
                    bubble.lineTo(7, 20.5f);
                    bubble.lineTo(7, 16);
                    bubble.lineTo(4, 16);
                    bubble.close();
                    c.drawPath(bubble, paint);
                    fill();
                    c.drawCircle(8.5f, 10.5f, 1.2f, paint);
                    c.drawCircle(12, 10.5f, 1.2f, paint);
                    c.drawCircle(15.5f, 10.5f, 1.2f, paint);
                    break;
                case "lyric-on":
                case "lyric-off":
                    stroke(1.8f);
                    c.drawRoundRect(new RectF(3, 5, 21, 17), 2.5f, 2.5f, paint);
                    line(c, 7, 10, 17, 10);
                    line(c, 7, 14, 13, 14);
                    line(c, 9, 21, 15, 21);
                    if ("lyric-off".equals(icon)) line(c, 4, 20, 20, 4);
                    break;
                case "add-music":
                    stroke(1.8f);
                    line(c, 10, 18, 10, 6);
                    line(c, 10, 6, 18, 4.5f);
                    line(c, 18, 4.5f, 18, 15);
                    fill();
                    c.drawOval(new RectF(5.5f, 15.5f, 11, 19.5f), paint);
                    c.drawOval(new RectF(13.5f, 13, 19, 17), paint);
                    stroke(2f);
                    line(c, 19.5f, 17.5f, 19.5f, 22);
                    line(c, 17.25f, 19.75f, 21.75f, 19.75f);
                    break;
                case "mode-order":
                    stroke(1.8f);
                    line(c, 8, 6, 20, 6);
                    line(c, 8, 12, 20, 12);
                    line(c, 8, 18, 14, 18);
                    fill();
                    c.drawCircle(4.5f, 6, 1.3f, paint);
                    c.drawCircle(4.5f, 12, 1.3f, paint);
                    c.drawCircle(4.5f, 18, 1.3f, paint);
                    stroke(1.8f);
                    Path arrow = new Path();
                    arrow.moveTo(16, 15.5f);
                    arrow.lineTo(20, 18);
                    arrow.lineTo(16, 20.5f);
                    c.drawPath(arrow, paint);
                    break;
                case "mode-list":
                case "mode-single":
                    stroke(1.8f);
                    RectF arc = new RectF(4.5f, 4.5f, 19.5f, 19.5f);
                    c.drawArc(arc, -40, 290, false, paint);
                    Path head = new Path();
                    head.moveTo(19.8f, 3.2f);
                    head.lineTo(20.2f, 8.2f);
                    head.lineTo(15.4f, 6.8f);
                    c.drawPath(head, paint);
                    if ("mode-single".equals(icon)) {
                        fill();
                        paint.setTextSize(9f);
                        paint.setTypeface(Typeface.DEFAULT_BOLD);
                        paint.setTextAlign(Paint.Align.CENTER);
                        c.drawText("1", 12, 15.5f, paint);
                    }
                    break;
                case "mode-random":
                    stroke(1.8f);
                    Path cross1 = new Path();
                    cross1.moveTo(3, 6);
                    cross1.cubicTo(9, 6, 15, 18, 19, 18);
                    c.drawPath(cross1, paint);
                    Path cross2 = new Path();
                    cross2.moveTo(3, 18);
                    cross2.cubicTo(9, 18, 15, 6, 19, 6);
                    c.drawPath(cross2, paint);
                    Path h1 = new Path();
                    h1.moveTo(16, 15);
                    h1.lineTo(20.5f, 18);
                    h1.lineTo(16, 21);
                    c.drawPath(h1, paint);
                    Path h2 = new Path();
                    h2.moveTo(16, 3);
                    h2.lineTo(20.5f, 6);
                    h2.lineTo(16, 9);
                    c.drawPath(h2, paint);
                    break;
                case "heart":
                case "heart-fill":
                case "dislike": {
                    Path heart = new Path();
                    heart.moveTo(12, 20.5f);
                    heart.cubicTo(4, 15, 2.5f, 10.5f, 4.5f, 7);
                    heart.cubicTo(6.2f, 4, 10.5f, 3.8f, 12, 7);
                    heart.cubicTo(13.5f, 3.8f, 17.8f, 4, 19.5f, 7);
                    heart.cubicTo(21.5f, 10.5f, 20, 15, 12, 20.5f);
                    heart.close();
                    if ("heart-fill".equals(icon)) {
                        fill();
                        c.drawPath(heart, paint);
                    } else {
                        stroke(1.8f);
                        c.drawPath(heart, paint);
                        if ("dislike".equals(icon)) line(c, 4, 20, 20, 4);
                    }
                    break;
                }
                case "download":
                    stroke(1.9f);
                    line(c, 12, 3.5f, 12, 15);
                    Path dl = new Path();
                    dl.moveTo(6.5f, 10);
                    dl.lineTo(12, 15.5f);
                    dl.lineTo(17.5f, 10);
                    c.drawPath(dl, paint);
                    Path tray = new Path();
                    tray.moveTo(4, 17);
                    tray.lineTo(4, 20);
                    tray.lineTo(20, 20);
                    tray.lineTo(20, 17);
                    c.drawPath(tray, paint);
                    break;
                case "trash":
                    stroke(1.8f);
                    line(c, 4, 6.5f, 20, 6.5f);
                    line(c, 9.5f, 6.5f, 9.5f, 4);
                    line(c, 14.5f, 6.5f, 14.5f, 4);
                    line(c, 9.5f, 4, 14.5f, 4);
                    Path bin = new Path();
                    bin.moveTo(6, 6.5f);
                    bin.lineTo(7.2f, 20);
                    bin.lineTo(16.8f, 20);
                    bin.lineTo(18, 6.5f);
                    c.drawPath(bin, paint);
                    line(c, 10, 10.5f, 10.4f, 16.5f);
                    line(c, 14, 10.5f, 13.6f, 16.5f);
                    break;
                case "share":
                    stroke(1.8f);
                    line(c, 8.2f, 10.8f, 15.8f, 6.2f);
                    line(c, 8.2f, 13.2f, 15.8f, 17.8f);
                    fill();
                    c.drawCircle(6, 12, 2.8f, paint);
                    c.drawCircle(18, 5, 2.8f, paint);
                    c.drawCircle(18, 19, 2.8f, paint);
                    break;
                case "info":
                    stroke(1.8f);
                    c.drawCircle(12, 12, 9, paint);
                    fill();
                    c.drawCircle(12, 7.8f, 1.4f, paint);
                    stroke(2.2f);
                    line(c, 12, 11, 12, 16.5f);
                    break;
                case "quality":
                    stroke(1.8f);
                    c.drawRoundRect(new RectF(2.5f, 6, 21.5f, 18), 3f, 3f, paint);
                    fill();
                    paint.setTextSize(8.5f);
                    paint.setTypeface(Typeface.DEFAULT_BOLD);
                    paint.setTextAlign(Paint.Align.CENTER);
                    c.drawText("HQ", 12, 15.2f, paint);
                    break;
                case "list":
                    stroke(1.8f);
                    line(c, 9, 6, 20, 6);
                    line(c, 9, 12, 20, 12);
                    line(c, 9, 18, 20, 18);
                    fill();
                    c.drawCircle(4.5f, 6, 1.3f, paint);
                    c.drawCircle(4.5f, 12, 1.3f, paint);
                    c.drawCircle(4.5f, 18, 1.3f, paint);
                    break;
                case "plus":
                    stroke(2f);
                    line(c, 12, 5, 12, 19);
                    line(c, 5, 12, 19, 12);
                    break;
                case "check":
                    stroke(2.2f);
                    Path check = new Path();
                    check.moveTo(4.5f, 12.5f);
                    check.lineTo(9.5f, 17.5f);
                    check.lineTo(19.5f, 6.5f);
                    c.drawPath(check, paint);
                    break;
                case "close":
                    stroke(2f);
                    line(c, 6, 6, 18, 18);
                    line(c, 18, 6, 6, 18);
                    break;
                default:
                    stroke(1.8f);
                    c.drawCircle(12, 12, 8, paint);
                    break;
            }
        }
    }
}
