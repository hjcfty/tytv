package com.cfty.tv.lx;

import android.animation.ArgbEvaluator;
import android.animation.ObjectAnimator;
import android.animation.ValueAnimator;
import android.app.Activity;
import android.app.AlertDialog;
import android.app.Dialog;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.content.Intent;
import android.content.res.ColorStateList;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.LinearGradient;
import android.graphics.Path;
import android.graphics.PixelFormat;
import android.graphics.Rect;
import android.graphics.RadialGradient;
import android.graphics.RectF;
import android.graphics.Shader;
import android.graphics.Typeface;
import android.graphics.drawable.ColorDrawable;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.LayerDrawable;
import android.graphics.drawable.RippleDrawable;
import android.graphics.drawable.GradientDrawable;
import android.media.AudioManager;
import android.os.Build;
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
import android.view.Choreographer;
import android.view.GestureDetector;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewGroup;
import android.view.animation.DecelerateInterpolator;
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
import com.bumptech.glide.load.DataSource;
import com.bumptech.glide.load.engine.GlideException;
import com.bumptech.glide.load.engine.bitmap_recycle.BitmapPool;
import com.bumptech.glide.request.RequestListener;
import com.bumptech.glide.request.target.Target;
import com.bumptech.glide.load.resource.bitmap.BitmapTransformation;
import com.bumptech.glide.load.resource.bitmap.RoundedCorners;
import com.bumptech.glide.request.RequestOptions;
import com.bumptech.glide.request.target.CustomTarget;
import com.bumptech.glide.request.transition.Transition;
import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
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
 * 中部 PagerView 两页左右滑：封面页 Pic / 歌词页 Lyric；
 * 底部 Player：进度条 + 当前时间/状态/总时长、上一首/播放暂停/下一首。
 * 官方播放页没有「⋯ 菜单」，也没有收藏/下载/分享/音质/歌曲信息入口
 * （下载官方在列表菜单里还是注释掉的）；不喜欢已按老楚要求移出播放页
 * 菜单，底层逻辑保留在列表长按菜单/LxPlayer 里。
 *
 * 版式调整（老楚实测后商定，解决左上大标题+右上四图标+底行三按钮
 * 挤压黑胶唱片、唱片上方被切）：顶栏只留左返回键 + 正中间歌名/歌手·
 * 专辑两行居中标题 + 右侧等宽占位保真居中；播放三键下面一行五等分
 * 小图标功能行（定时/音质/收藏/队列/更多，图标+小字标签竖排）替代
 * 原底行三个大按钮，控制行右端队列键去掉留等宽空格；⋯ 菜单去重
 * （已在功能行的不再重复），slider 播放页设置收进 ⋯ 菜单；黑胶尺寸
 * 按 pager 实际可用高度动态收放，整盘完整显示不被切。
 *
 * changes11 B 路（老楚改进）：沉浸式全屏（内容延伸到状态栏/导航栏下，
 * 系统栏透明且图标随背景明暗自动深浅，内容加 insets 安全区 padding）；
 * 黑胶唱片封面（旋转唱片+中心封面圆图+唱针，播放转/暂停停）与黑胶风
 * 三键；当前播放列表移入播放页（功能行队列键，底部弹层，当前行高亮、
 * 点选切歌、定位按钮滚到当前行）；动态背景（theme.dynamicBg）开时封面
 * 模糊+深色遮罩铺底并切浅色文字/图标，字体阴影（theme.fontShadow）开时
 * 标题/歌词加 shadowLayer，均在 onResume 现读 store 即时渲染。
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
    /** 天扬红（网易云式正红 #EC4141）：进度/当前歌词/播放键/激活态点缀，
     *  与 LxTheme accentColor 同色，全站只此一种红。 */
    private static final int ACCENT = Color.rgb(236, 65, 65);
    private static final Pattern LRC_TAG = Pattern.compile("\\[(\\d+):(\\d+)(?:\\.(\\d+))\\]");

    private LxPlayer player;
    private LxStore store;
    private LxTheme lxTheme;
    private LxTheme.Theme theme;
    private LxPlayer.Listener playerListener;

    // 沉浸式/动态背景/字体阴影（onResume 现读 store 刷新，见 refreshAppearance）
    private FrameLayout rootFrame;
    private LinearLayout contentRoot;
    private ImageView dynamicBgView;
    private View dynamicBgScrim;
    private boolean dynamicBgOn = false;
    private boolean fontShadowOn = false;
    /** 页面实际底色是否深色（动态背景遮罩或深色主题）：决定文字/图标/系统栏图标深浅。 */
    private boolean pageDark = false;
    private String lastCoverUrl = "";
    /** 已成功取色并应用到背景的封面 URL（同图不重复动画，防闪烁）。 */
    private String lastBgAppliedUrl = "";
    /** 切歌序号：每次真切歌 +1，封面/歌词/取色旧回调凭序号丢弃，防串歌。 */
    private int songSeq = 0;
    /** 封面请求序号：每次 glideCover +1，迟到的 Glide/取色回调凭序号丢弃。 */
    private int coverSeq = 0;
    private IconView backIcon;
    private IconView addIcon;
    private IconView commentIcon;
    // changes13 老楚黑胶风：封面主色浅渐变背景（平滑过渡）+ 三行歌词 + 人性化控制行
    private GradientDrawable bgGradient;
    private int bgTopColor = Color.rgb(206, 228, 246);
    private int bgBottomColor = Color.rgb(247, 250, 252);
    private ValueAnimator bgAnimator;
    /** 播放页歌词行数（1/2/3，设置弹层可调，持久化 playDetail.lyricLines；旧存 5/7 归 3）。 */
    private static final String KEY_LYRIC_LINES = "playDetail.lyricLines";
    private LinearLayout lyricBoxView;
    private final List<TextView> lyricLineViews = new ArrayList<>();
    private int lyricLineCount = 3;
    // 播放三键下面的四格功能行（定时/音质/收藏/更多；队列已移控制行右端）：
    // 图标+小字标签竖排，状态刷新见 refreshFuncRow()/refreshTimerIcon()
    private IconView timerIcon;
    private TextView timerLabelView;
    private IconView qualityIcon;
    private TextView qualityLabelView;
    private IconView favoriteIcon;
    private TextView favoriteLabelView;
    private IconView queueIcon;
    private IconView funcMoreIcon;
    /** 功能行全部小字标签（主题刷新时统一刷次要色，激活态再由刷新函数覆红）。 */
    private final List<TextView> funcLabelViews = new ArrayList<>();

    // 黑胶唱片
    private FrameLayout vinylDisc;
    private View tonearmView;
    // 唱片尺寸随歌词行数缩放（1 行放大、2/3 行基准）
    private FrameLayout vinylWrapView;
    private View vinylShadowView;
    private View vinylShadowFarView;
    private View labelRingView;
    private View labelOuterRingView;
    private View vinylGlossView;
    private int baseCoverSize = 0;
    /** pager 实测高度 px（布局监听写入，0=尚未布局）：黑胶按可用高度收尺寸。 */
    private int pagerHeightPx = 0;
    // 黑胶逐帧旋转（changes14）：Choreographer 每帧积分角速度，
    // 播放平滑加速、暂停平滑减速，恒定角速度不跳帧
    private static final float VINYL_FULL_SPEED = 360f / 14f; // 度/秒，14 秒/圈
    private float vinylAngle = 0f;
    private float vinylVelocity = 0f;
    private float vinylTargetVelocity = 0f;
    private long vinylLastFrameNanos = 0L;
    private boolean vinylFramePosted = false;
    private final Choreographer.FrameCallback vinylFrameCallback = frameTimeNanos -> {
        vinylFramePosted = false;
        stepVinylFrame(frameTimeNanos);
    };
    private ObjectAnimator tonearmAnimator;
    private Boolean tonearmPlaying = null;
    private boolean resumed = false;

    // 当前播放列表弹层（打开时非空，dismiss 时清）
    private ListView queueListView;
    private QueueAdapter queueAdapter;
    private TextView queueTitleView;
    private String lastQueueSig = "";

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
    // 歌词进度线（全屏歌词页中央横线+时间+跳转钮，开关 playDetail.isShowLyricProgressSetting）
    private LinearLayout lyricProgressBar;
    private TextView lyricProgressTime;
    private int lyricProgressIndex = -1;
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
        lxTheme = new LxTheme(this);
        theme = lxTheme.current();
        dynamicBgOn = lxTheme.isDynamicBg();
        fontShadowOn = lxTheme.isFontShadow();
        pageDark = computePageDark();
        // 沉浸式：内容延伸到状态栏/导航栏下，系统栏透明、图标随背景明暗深浅
        // （浅底深图标/深底浅图标，治白底白导航键看不清）；安全区 padding 见 buildUi。
        LxTheme.applySystemBars(this, pageBgColor());
        setContentView(buildUi());
        if (rootFrame != null) rootFrame.requestApplyInsets();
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
        updatePlayButton(player.isPlaying());
    }

    @Override
    protected void onResume() {
        super.onResume();
        resumed = true;
        // 主题/动态背景/字体阴影可能在设置页改过：现读 store 即时重渲染
        refreshAppearance();
        applyLyricLineCount();
        applyProgressSeekSetting();
        // 设置页改了翻译/罗马音/繁体开关回来：用缓存歌词本地重渲染
        if (lastLyric != null && !lyricSettingSignature().equals(lyricSettingSig)) {
            renderLyricFromCache();
        }
        if (lyricAdapter != null) lyricAdapter.notifyDataSetChanged();
        refreshModeIcon();
        refreshDesktopIcon();
        refreshTimerIcon();
        if (currentSong != null) favoriteState = isCollected(currentSong);
        syncVinylAnimation(player != null && player.isPlaying());
        handler.post(ticker);
    }

    @Override
    protected void onPause() {
        super.onPause();
        resumed = false;
        handler.removeCallbacks(ticker);
        // 页面不可见时停帧省电（音乐继续播，角度保留）；onResume 平滑加速恢复
        stopVinylFrames();
        vinylVelocity = 0f;
        vinylTargetVelocity = 0f;
    }

    @Override
    protected void onDestroy() {
        handler.removeCallbacks(ticker);
        handler.removeCallbacks(resumeLyricScroll);
        stopVinylFrames();
        vinylVelocity = 0f;
        vinylTargetVelocity = 0f;
        if (tonearmAnimator != null) {
            tonearmAnimator.cancel();
            tonearmAnimator = null;
        }
        if (bgAnimator != null) {
            bgAnimator.cancel();
            bgAnimator = null;
        }
        queueListView = null;
        queueAdapter = null;
        queueTitleView = null;
        lastQueueSig = "";
        try {
            if (cover != null) Glide.with(getApplicationContext()).clear(cover);
            if (dynamicBgView != null) Glide.with(getApplicationContext()).clear(dynamicBgView);
        } catch (Exception ignored) {
        }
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

    /** 页面实际底色：动态背景开时是模糊封面+深色遮罩，按深色判系统栏图标。 */
    private int pageBgColor() {
        return bgTopColor;
    }

    private boolean computePageDark() {
        // changes13：背景恒为封面主色浅渐变（上深下浅），文字恒深色保可读
        return false;
    }

    /** 页面主文字/图标色：深底白字，浅底主题字色。 */
    private int fgMain() {
        return pageDark ? Color.WHITE : theme.fontColor;
    }

    /** 页面次要文字/图标色。 */
    private int fgSub() {
        return pageDark ? 0xCCFFFFFF : theme.secondaryFontColor();
    }

    /**
     * 歌手·专辑小字色（changes20 加深）：fgSub 是官方 c-450 浅灰，
     * 压在封面主色浅渐变上几乎看不清；歌手行单独用 c-720 深灰，
     * 仍弱于歌名但可读。深色页用近白。
     */
    private int fgSinger() {
        return pageDark ? 0xE6FFFFFF : theme.fontShadeColor(720);
    }

    private int dividerColor() {
        return pageDark ? 0x66FFFFFF : LxActivity.DIVIDER;
    }

    /** 字体阴影开关（theme.fontShadow）：开加 shadowLayer，关清掉。 */
    private void applyFontShadow(TextView view) {
        if (view == null) return;
        if (fontShadowOn) {
            // 浅色沉浸背景上重阴影就是一层灰色重影：半径/偏移/浓度大幅收小，
            // 只留一点立体感，切歌时不再糊成双影
            float density = getResources().getDisplayMetrics().density;
            view.setShadowLayer(1.2f * density, 0, 0.5f * density,
                    pageDark ? 0x80000000 : 0x2E000000);
        } else {
            view.setShadowLayer(0, 0, 0, Color.TRANSPARENT);
        }
    }

    private int systemBarHeight(String name) {
        int id = getResources().getIdentifier(name, "dimen", "android");
        return id > 0 ? getResources().getDimensionPixelSize(id) : 0;
    }

    /**
     * 沉浸式根布局：动态背景图+深色遮罩全屏铺底（延伸到系统栏下），
     * 内容层按 WindowInsets 加安全区 padding（顶避状态栏、底避导航栏、
     * 左右避刘海），系统栏透明且图标深浅由 applySystemBars 按底色定。
     */
    private View buildUi() {
        rootFrame = new FrameLayout(this);
        rootFrame.setFitsSystemWindows(false);
        bgGradient = new GradientDrawable(GradientDrawable.Orientation.TOP_BOTTOM,
                new int[]{bgTopColor, bgBottomColor});
        rootFrame.setBackground(bgGradient);

        dynamicBgView = new ImageView(this);
        dynamicBgView.setScaleType(ImageView.ScaleType.CENTER_CROP);
        dynamicBgView.setVisibility(View.GONE);
        rootFrame.addView(dynamicBgView, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        GradientDrawable scrim = new GradientDrawable(GradientDrawable.Orientation.TOP_BOTTOM,
                new int[]{0x99000000, 0x66000000, 0xB3000000});
        dynamicBgScrim = new View(this);
        dynamicBgScrim.setBackground(scrim);
        dynamicBgScrim.setVisibility(View.GONE);
        rootFrame.addView(dynamicBgScrim, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        contentRoot = new LinearLayout(this);
        contentRoot.setOrientation(LinearLayout.VERTICAL);
        // insets 到达前的初始安全区（到达后以 insets 为准，手势导航会自动收小）
        contentRoot.setPadding(0, systemBarHeight("status_bar_height"), 0,
                systemBarHeight("navigation_bar_height"));
        contentRoot.addView(buildHeader());
        contentRoot.addView(buildPager(), new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1));
        contentRoot.addView(buildPlayer());
        rootFrame.addView(contentRoot, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        rootFrame.setOnApplyWindowInsetsListener((view, insets) -> {
            if (contentRoot != null) {
                contentRoot.setPadding(insets.getSystemWindowInsetLeft(),
                        insets.getSystemWindowInsetTop(),
                        insets.getSystemWindowInsetRight(),
                        insets.getSystemWindowInsetBottom());
            }
            return insets;
        });
        return rootFrame;
    }

    /**
     * onResume 现读主题/动态背景/字体阴影并即时重渲染：底色、系统栏图标深浅、
     * 文字/图标颜色、动态背景图显隐、字体阴影、歌词行色。
     */
    private void refreshAppearance() {
        if (store == null) return;
        lxTheme = new LxTheme(this);
        theme = lxTheme.current();
        dynamicBgOn = lxTheme.isDynamicBg();
        fontShadowOn = lxTheme.isFontShadow();
        pageDark = computePageDark();
        if (dynamicBgView != null) dynamicBgView.setVisibility(View.GONE);
        if (dynamicBgScrim != null) dynamicBgScrim.setVisibility(View.GONE);
        if (lastCoverUrl != null && !lastCoverUrl.isEmpty()) loadDynamicBg(lastCoverUrl, songSeq, coverSeq);
        LxTheme.applySystemBars(this, pageBgColor());
        if (nameView != null) {
            nameView.setTextColor(fgMain());
            applyFontShadow(nameView);
        }
        if (singerView != null) {
            singerView.setTextColor(fgSinger());
            applyFontShadow(singerView);
        }
        if (backIcon != null) backIcon.setIconColor(fgMain());
        // 功能行图标/标签先刷基础色，定时/收藏激活红由下方
        // refreshTimerIcon()/refreshFuncRow() 再覆上
        if (qualityIcon != null) qualityIcon.setIconColor(fgMain());
        if (queueIcon != null) queueIcon.setIconColor(fgMain());
        if (funcMoreIcon != null) funcMoreIcon.setIconColor(fgMain());
        for (TextView label : funcLabelViews) label.setTextColor(fgSub());
        if (addIcon != null) addIcon.setIconColor(fgSub());
        if (commentIcon != null) commentIcon.setIconColor(fgSub());
        if (modeIcon != null) modeIcon.setIconColor(fgMain());
        refreshTimerIcon();
        refreshDesktopIcon();
        if (positionView != null) {
            positionView.setTextColor(fgSub());
            applyFontShadow(positionView);
        }
        if (durationView != null) {
            durationView.setTextColor(fgSub());
            applyFontShadow(durationView);
        }
        if (statusView != null) {
            statusView.setTextColor(fgSub());
            applyFontShadow(statusView);
        }
        if (seekBar != null) {
            seekBar.setProgressDrawable(buildSeekTrack());
            seekBar.setThumb(buildSeekThumb());
        }
        applyLyricLineCount();
        refreshModeIcon();
        refreshFuncRow();
        if (dotCover != null && dotLyric != null) {
            dotCover.setBackground(rounded(lyricPage ? dividerColor() : theme.primaryColor, dp(3)));
            dotLyric.setBackground(rounded(lyricPage ? theme.primaryColor : dividerColor(), dp(3)));
        }
        if (lyricAdapter != null) lyricAdapter.notifyDataSetChanged();
        refreshQueueSheet();
    }

    /**
     * 顶栏（新版式）：只留左返回键 + 正中间歌名/歌手·专辑两行居中标题 +
     * 右侧与返回键等宽（44dp）占位，保证标题真居中；原右上定时/slider/
     * 队列/更多四图标已移走（定时/队列/更多进底部功能行，slider 播放页
     * 设置收进 ⋯ 菜单）。顶栏高约 54dp 容纳两行标题。
     */
    private View buildHeader() {
        LinearLayout bar = new LinearLayout(this);
        bar.setOrientation(LinearLayout.HORIZONTAL);
        bar.setGravity(Gravity.CENTER_VERTICAL);
        bar.setPadding(dp(6), 0, dp(6), 0);
        backIcon = iconButton("back", fgMain(), 20, "返回", v -> finish());
        bar.addView(backIcon, new LinearLayout.LayoutParams(dp(44), dp(54)));

        LinearLayout titleBox = new LinearLayout(this);
        titleBox.setOrientation(LinearLayout.VERTICAL);
        titleBox.setGravity(Gravity.CENTER);
        nameView = new TextView(this);
        nameView.setTextSize(17);
        nameView.setTypeface(Typeface.DEFAULT_BOLD);
        nameView.setTextColor(fgMain());
        applyFontShadow(nameView);
        nameView.setGravity(Gravity.CENTER);
        nameView.setSingleLine(true);
        nameView.setEllipsize(TextUtils.TruncateAt.END);
        nameView.setIncludeFontPadding(false);
        nameView.setMinHeight(dp(21));
        titleBox.addView(nameView, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        singerView = new TextView(this);
        singerView.setTextSize(13);
        singerView.setTextColor(fgSinger());
        applyFontShadow(singerView);
        singerView.setGravity(Gravity.CENTER);
        singerView.setSingleLine(true);
        singerView.setEllipsize(TextUtils.TruncateAt.END);
        singerView.setIncludeFontPadding(false);
        singerView.setMinHeight(dp(15));
        LinearLayout.LayoutParams singerLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        singerLp.topMargin = dp(2);
        titleBox.addView(singerView, singerLp);
        bar.addView(titleBox, new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));

        // 右侧等宽占位：与返回键同宽，标题列在屏幕正中间不偏
        bar.addView(new View(this), new LinearLayout.LayoutParams(dp(44), dp(54)));
        return bar;
    }

    /** 官方 PagerView：封面页 / 歌词页左右滑；歌词页常亮（官方 screenkeepAwake）。 */
    private View buildPager() {
        pager = new FrameLayout(this);
        // 封面页：天扬黑胶唱片风——黑色唱片（纹理圆环+光泽）+中心封面圆图+中心孔，
        // 播放时整盘旋转、唱针落下，暂停停转、唱针抬起；点唱片切歌词页（见下方）。
        LinearLayout coverColumn = new LinearLayout(this);
        coverColumn.setOrientation(LinearLayout.VERTICAL);
        coverColumn.setGravity(Gravity.CENTER);
        coverColumn.setClipChildren(false);
        coverColumn.setClipToPadding(false);
        coverColumn.setPadding(dp(20), dp(4), dp(20), dp(4));
        coverPage = coverColumn;
        // pager 高度一变（首帧布局/分屏/横竖屏）就按可用高度重收唱片尺寸，
        // 不靠屏高比例猜；coverColumn 高度由权重决定，不随唱片尺寸变，无循环
        coverColumn.addOnLayoutChangeListener(
                (view, left, top, right, bottom, oldLeft, oldTop, oldRight, oldBottom) -> {
                    int height = bottom - top;
                    if (height > 0 && height != pagerHeightPx) {
                        pagerHeightPx = height;
                        resizeVinylForLyricLines();
                    }
                });
        int screenW = getResources().getDisplayMetrics().widthPixels;
        int screenH = getResources().getDisplayMetrics().heightPixels;
        // 顶栏/底行省出的空间给唱片：基准放宽到 min(0.85W, 0.46H)；
        // 实际尺寸再按 pager 可用高度动态收（见 resizeVinylForLyricLines
        // 与下方布局监听），保整盘完整不被切
        int coverSize = Math.min((int) (screenW * 0.85f), (int) (screenH * 0.46f));
        // wrap 比唱片大一圈：投影/唱针/光泽全部收在 wrap 内，下方边界不被父容器裁掉
        int wrapW = coverSize + dp(28);
        int wrapH = coverSize + dp(34);
        FrameLayout vinylWrap = new FrameLayout(this);
        vinylWrapView = vinylWrap;
        baseCoverSize = coverSize;
        vinylWrap.setClipChildren(false);
        vinylWrap.setClipToPadding(false);
        // 盘下柔和投影：两层径向渐变椭圆（中心浓、边缘透到无）叠出自然落影，
        // 无硬边圆环感；深黑盘面靠这层落影与浅背景拉开层次
        View vinylShadowFar = new View(this);
        vinylShadowFarView = vinylShadowFar;
        GradientDrawable shadowFarBg = new GradientDrawable();
        shadowFarBg.setShape(GradientDrawable.OVAL);
        shadowFarBg.setGradientType(GradientDrawable.RADIAL_GRADIENT);
        shadowFarBg.setGradientRadius(coverSize * 0.50f); // px，非比例
        shadowFarBg.setColors(new int[]{0x24000000, 0x12000000, 0x00000000});
        vinylShadowFar.setBackground(shadowFarBg);
        FrameLayout.LayoutParams shadowFarLp = new FrameLayout.LayoutParams(
                (int) (coverSize * 0.96f), (int) (coverSize * 0.96f));
        shadowFarLp.gravity = Gravity.CENTER_HORIZONTAL | Gravity.TOP;
        shadowFarLp.topMargin = dp(20);
        vinylWrap.addView(vinylShadowFar, shadowFarLp);
        View vinylShadow = new View(this);
        vinylShadowView = vinylShadow;
        GradientDrawable shadowBg = new GradientDrawable();
        shadowBg.setShape(GradientDrawable.OVAL);
        shadowBg.setGradientType(GradientDrawable.RADIAL_GRADIENT);
        shadowBg.setGradientRadius(coverSize * 0.46f); // px，非比例
        shadowBg.setColors(new int[]{0x38000000, 0x1C000000, 0x00000000});
        vinylShadow.setBackground(shadowBg);
        FrameLayout.LayoutParams shadowLp = new FrameLayout.LayoutParams(
                (int) (coverSize * 0.92f), (int) (coverSize * 0.92f));
        shadowLp.gravity = Gravity.CENTER_HORIZONTAL | Gravity.TOP;
        shadowLp.topMargin = dp(16);
        vinylWrap.addView(vinylShadow, shadowLp);
        // 旋转层：唱片盘面 + 中心封面圆图（一起转，同速同角）。
        // 硬件层缓存整盘绘制，逐帧只做 GPU 旋转变换，不重绘沟槽/封面，保丝滑。
        vinylDisc = new FrameLayout(this);
        vinylDisc.setLayerType(View.LAYER_TYPE_HARDWARE, null);
        vinylDisc.setClipChildren(false);
        vinylDisc.addView(new VinylDiscView(this), new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        // 封面填满中心圆（无白边、无中心窟窿，裁切放大饱满）
        int labelSize = (int) (coverSize * 0.47f);
        cover = new ImageView(this);
        cover.setScaleType(ImageView.ScaleType.CENTER_CROP);
        FrameLayout.LayoutParams coverImgLp = new FrameLayout.LayoutParams(labelSize, labelSize);
        coverImgLp.gravity = Gravity.CENTER;
        vinylDisc.addView(cover, coverImgLp);
        // 封面与盘面过渡：细白描边+外侧一圈柔和暗环收口（去金边，质感靠明暗不靠颜色）
        View labelRing = new View(this);
        labelRingView = labelRing;
        GradientDrawable ringBg = new GradientDrawable();
        ringBg.setShape(GradientDrawable.OVAL);
        ringBg.setColor(Color.TRANSPARENT);
        ringBg.setStroke(Math.max(1, dp(1)), 0x2EFFFFFF);
        labelRing.setBackground(ringBg);
        FrameLayout.LayoutParams ringLp = new FrameLayout.LayoutParams(labelSize, labelSize);
        ringLp.gravity = Gravity.CENTER;
        vinylDisc.addView(labelRing, ringLp);
        View labelOuterRing = new View(this);
        labelOuterRingView = labelOuterRing;
        GradientDrawable outerRingBg = new GradientDrawable();
        outerRingBg.setShape(GradientDrawable.OVAL);
        outerRingBg.setColor(Color.TRANSPARENT);
        outerRingBg.setStroke(Math.max(2, dp(2)), 0x33000000);
        labelOuterRing.setBackground(outerRingBg);
        int outerRingSize = labelSize + dp(4);
        FrameLayout.LayoutParams outerRingLp = new FrameLayout.LayoutParams(outerRingSize, outerRingSize);
        outerRingLp.gravity = Gravity.CENTER;
        vinylDisc.addView(labelOuterRing, outerRingLp);
        FrameLayout.LayoutParams discLp = new FrameLayout.LayoutParams(coverSize, coverSize);
        discLp.gravity = Gravity.CENTER_HORIZONTAL | Gravity.TOP;
        discLp.topMargin = dp(8);
        vinylWrap.addView(vinylDisc, discLp);
        // 光泽层不随盘转（光源固定），唱针层在右上
        FrameLayout.LayoutParams glossLp = new FrameLayout.LayoutParams(coverSize, coverSize);
        glossLp.gravity = Gravity.CENTER_HORIZONTAL | Gravity.TOP;
        glossLp.topMargin = dp(8);
        VinylGlossView glossView = new VinylGlossView(this);
        vinylGlossView = glossView;
        glossView.setLayerType(View.LAYER_TYPE_SOFTWARE, null);
        vinylWrap.addView(glossView, glossLp);
        int tonearmSize = (int) (coverSize * 0.40f);
        tonearmView = new TonearmView(this);
        tonearmView.setLayerType(View.LAYER_TYPE_HARDWARE, null);
        tonearmView.setRotation(-30f);
        FrameLayout.LayoutParams tonearmLp = new FrameLayout.LayoutParams(tonearmSize, tonearmSize);
        tonearmLp.gravity = Gravity.TOP | Gravity.END;
        tonearmLp.topMargin = dp(2);
        tonearmLp.rightMargin = dp(2);
        vinylWrap.addView(tonearmView, tonearmLp);
        // 纵向弹性留白：上下权重 spacer 把剩余空间匀开（唱片略上、歌词略下贴近
        // 进度区），不空洞不溢出
        View spacerTop = new View(this);
        coverColumn.addView(spacerTop, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));
        LinearLayout.LayoutParams coverLp = new LinearLayout.LayoutParams(wrapW, wrapH);
        coverLp.gravity = Gravity.CENTER_HORIZONTAL;
        coverColumn.addView(vinylWrap, coverLp);
        // 歌词行（1/2/3 可调）：当前行居中红色，上下行渐隐
        LinearLayout lyricBox = new LinearLayout(this);
        lyricBoxView = lyricBox;
        lyricBox.setOrientation(LinearLayout.VERTICAL);
        lyricBox.setGravity(Gravity.CENTER);
        lyricLineViews.clear();
        for (int i = 0; i < 7; i++) {
            TextView line = lyricLineView();
            final int offset = i - 3;
            // 封面页点歌词行：进度线开=跳到该行播放；关=进全屏歌词页（原行为）
            line.setOnClickListener(v -> {
                if (!settingBoolean("playDetail.isShowLyricProgressSetting", false)) {
                    setLyricPage(true);
                    return;
                }
                int idx = currentLyricIndex + offset;
                if (idx < 0 || idx >= lyricLines.size()) return;
                seekToLyricLine(idx);
            });
            lyricLineViews.add(line);
            lyricBox.addView(line, new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        }
        LinearLayout.LayoutParams lyricBoxLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lyricBoxLp.topMargin = dp(26);
        coverColumn.addView(lyricBox, lyricBoxLp);
        View spacerBottom = new View(this);
        coverColumn.addView(spacerBottom, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1.15f));
        applyLyricLineCount();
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
            seekToLyricLine(position);
        });
        pager.addView(lyricList, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        // 歌词进度线覆盖层：中央横线 + 左侧时间牌 + 右侧跳转钮。
        // 滚动歌词时时间牌跟随中央行，点跳转钮跳到该行播放（官方 PlayLine 形态）。
        lyricProgressBar = new LinearLayout(this);
        lyricProgressBar.setOrientation(LinearLayout.HORIZONTAL);
        lyricProgressBar.setGravity(Gravity.CENTER_VERTICAL);
        lyricProgressBar.setPadding(dp(12), 0, dp(12), 0);
        lyricProgressBar.setVisibility(View.GONE);
        lyricProgressTime = new TextView(this);
        lyricProgressTime.setText("0:00");
        lyricProgressTime.setTextSize(12);
        lyricProgressTime.setTextColor(Color.WHITE);
        lyricProgressTime.setGravity(Gravity.CENTER);
        lyricProgressTime.setIncludeFontPadding(false);
        lyricProgressTime.setPadding(dp(8), dp(3), dp(8), dp(3));
        lyricProgressTime.setBackground(rounded(ACCENT, dp(10)));
        lyricProgressBar.addView(lyricProgressTime);
        View progressLine = new View(this);
        progressLine.setBackgroundColor(ACCENT);
        progressLine.setAlpha(0.55f);
        LinearLayout.LayoutParams lineLp = new LinearLayout.LayoutParams(0, Math.max(1, dp(1)), 1);
        lineLp.leftMargin = dp(8);
        lineLp.rightMargin = dp(8);
        lyricProgressBar.addView(progressLine, lineLp);
        TextView jumpBtn = new TextView(this);
        jumpBtn.setText("▶");
        jumpBtn.setTextSize(13);
        jumpBtn.setTextColor(Color.WHITE);
        jumpBtn.setGravity(Gravity.CENTER);
        jumpBtn.setIncludeFontPadding(false);
        jumpBtn.setBackground(rounded(ACCENT, dp(14)));
        jumpBtn.setOnClickListener(v -> {
            if (lyricProgressIndex >= 0 && lyricProgressIndex < lyricLines.size()) {
                seekToLyricLine(lyricProgressIndex);
            }
        });
        lyricProgressBar.addView(jumpBtn, new LinearLayout.LayoutParams(dp(28), dp(28)));
        FrameLayout.LayoutParams barLp = new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT,
                Gravity.CENTER_VERTICAL);
        pager.addView(lyricProgressBar, barLp);
        lyricList.setOnScrollListener(new android.widget.AbsListView.OnScrollListener() {
            @Override
            public void onScrollStateChanged(android.widget.AbsListView view, int state) {
                updateLyricProgressLine();
            }

            @Override
            public void onScroll(android.widget.AbsListView view, int firstVisible,
                                 int visibleCount, int totalCount) {
                updateLyricProgressLine();
            }
        });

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
        // 页指示点不再叠在 pager 底部（会压三行歌词字，changes14 移除；
        // 左右滑 / 点唱片切歌词页保留，官方原版指示点本就是注释掉的）
        dots.setVisibility(View.GONE);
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

    private TextView lyricLineView() {
        TextView view = new TextView(this);
        view.setGravity(Gravity.CENTER);
        view.setSingleLine(true);
        view.setEllipsize(TextUtils.TruncateAt.END);
        view.setIncludeFontPadding(false);
        view.setPadding(dp(12), dp(6), dp(12), dp(6));
        return view;
    }

    /** 读取并应用歌词行数设置：只显示中间 N 行，字号/透明度按距当前行渐隐。 */
    private void applyLyricLineCount() {
        if (store != null) {
            int saved = store.getSettingInt(KEY_LYRIC_LINES, 3);
            lyricLineCount = (saved == 1 || saved == 2) ? saved : 3;
        }
        // 1 行只当前行；2 行当前+下一行；3 行上/当前/下
        int minOffset = lyricLineCount >= 3 ? -1 : 0;
        int maxOffset = lyricLineCount >= 2 ? 1 : 0;
        int linePad = dp(6);
        if (lyricBoxView != null) {
            ViewGroup.LayoutParams boxLp = lyricBoxView.getLayoutParams();
            if (boxLp instanceof ViewGroup.MarginLayoutParams) {
                ((ViewGroup.MarginLayoutParams) boxLp).topMargin = dp(
                        lyricLineCount <= 1 ? 30 : 26);
                lyricBoxView.setLayoutParams(boxLp);
            }
        }
        for (int i = 0; i < lyricLineViews.size(); i++) {
            TextView view = lyricLineViews.get(i);
            int offset = i - 3;
            boolean visible = offset >= minOffset && offset <= maxOffset;
            view.setVisibility(visible ? View.VISIBLE : View.GONE);
            if (!visible) continue;
            int dist = Math.abs(offset);
            view.setPadding(dp(12), linePad, dp(12), linePad);
            if (offset == 0) {
                view.setTextSize(21);
                view.setTypeface(Typeface.DEFAULT_BOLD);
                view.setTextColor(ACCENT);
                view.setAlpha(1f);
            } else {
                view.setTextSize(16);
                view.setTypeface(Typeface.DEFAULT);
                view.setTextColor(fgSub());
                view.setAlpha(dist == 1 ? 0.85f : dist == 2 ? 0.55f : 0.32f);
            }
            applyFontShadow(view);
        }
        resizeVinylForLyricLines();
        refreshLyricLines();
    }

    /**
     * 黑胶尺寸：基准尺寸×歌词行数缩放（1 行放大、2/3 行基准），
     * 再按 pager 可用高度封顶——pager 高 - 歌词盒高（含与唱片间距）-
     * 边距（coverColumn 上下 padding + 呼吸留白）- wrap 额外高 dp(34)，
     * 下限 dp(160)；整盘完整显示、上方不被切。pager 尚未布局
     * （pagerHeightPx=0）时先按基准走，布局监听量到高度后再收。
     */
    private void resizeVinylForLyricLines() {
        if (vinylWrapView == null || vinylDisc == null || baseCoverSize <= 0) return;
        float scale = lyricLineCount <= 1 ? 1.02f : 1f;
        int size = (int) (baseCoverSize * scale);
        if (pagerHeightPx > 0) {
            int lyricBoxH = 0;
            if (lyricBoxView != null) {
                // 行数/行距刚改时实测高还是旧值，现量一次（高度与宽度无关）
                int unspec = View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED);
                lyricBoxView.measure(unspec, unspec);
                lyricBoxH = lyricBoxView.getMeasuredHeight();
                ViewGroup.LayoutParams boxLp = lyricBoxView.getLayoutParams();
                if (boxLp instanceof ViewGroup.MarginLayoutParams) {
                    lyricBoxH += ((ViewGroup.MarginLayoutParams) boxLp).topMargin;
                }
            }
            int avail = pagerHeightPx - lyricBoxH - dp(20) - dp(34);
            size = Math.min(size, Math.max(dp(160), avail));
        }
        int label = (int) (size * 0.47f);
        setSize(vinylWrapView, size + dp(28), size + dp(34));
        setSize(vinylShadowFarView, (int) (size * 0.96f), (int) (size * 0.96f));
        setTopMargin(vinylShadowFarView, dp(20));
        setSize(vinylShadowView, (int) (size * 0.92f), (int) (size * 0.92f));
        setTopMargin(vinylShadowView, dp(16));
        setSize(vinylDisc, size, size);
        setTopMargin(vinylDisc, dp(8));
        setSize(cover, label, label);
        setSize(labelRingView, label, label);
        setSize(labelOuterRingView, label + dp(4), label + dp(4));
        setSize(vinylGlossView, size, size);
        setTopMargin(vinylGlossView, dp(8));
        setSize(tonearmView, (int) (size * 0.40f), (int) (size * 0.40f));
    }

    private void setSize(View view, int width, int height) {
        if (view == null) return;
        ViewGroup.LayoutParams lp = view.getLayoutParams();
        if (lp == null) return;
        if (lp.width != width || lp.height != height) {
            lp.width = width;
            lp.height = height;
            view.setLayoutParams(lp);
        }
    }

    private void setTopMargin(View view, int margin) {
        if (view == null) return;
        ViewGroup.LayoutParams lp = view.getLayoutParams();
        if (lp instanceof ViewGroup.MarginLayoutParams) {
            ((ViewGroup.MarginLayoutParams) lp).topMargin = margin;
        }
    }

    /** 歌词行随当前行滚动：无对应行时留空占位不跳动。 */
    private void refreshLyricLines() {
        if (lyricLineViews.isEmpty()) return;
        int idx = currentLyricIndex;
        if (idx < 0 && !lyricLines.isEmpty()) idx = 0;
        for (int i = 0; i < lyricLineViews.size(); i++) {
            int lineIdx = idx + (i - 3);
            setTextIfChanged(lyricLineViews.get(i),
                    lineIdx >= 0 && lineIdx < lyricLines.size()
                            ? lyricLines.get(lineIdx).text : " ");
        }
    }

    private View dotView(boolean active) {
        View dot = new View(this);
        dot.setBackground(rounded(active ? theme.primaryColor : dividerColor(), dp(3)));
        dot.setLayoutParams(new LinearLayout.LayoutParams(dp(6), dp(6)));
        return dot;
    }

    /** 跳到指定歌词行播放（进度线跳转钮/点行共用）。 */
    private void seekToLyricLine(int index) {
        if (index < 0 || index >= lyricLines.size()) return;
        try {
            player.seekTo((int) Math.min(lyricLines.get(index).timeMs, Integer.MAX_VALUE));
            if (!player.isPlaying()) player.play();
            toast("已跳到 " + formatMs(lyricLines.get(index).timeMs));
        } catch (Exception ignored) {
        }
    }

    /** 进度线显隐：仅全屏歌词页 + 开关开时显示，显示即刷新中央行时间。 */
    private void refreshLyricProgressVisibility() {
        if (lyricProgressBar == null) return;
        boolean show = lyricPage
                && settingBoolean("playDetail.isShowLyricProgressSetting", false);
        lyricProgressBar.setVisibility(show ? View.VISIBLE : View.GONE);
        if (show) lyricList.post(this::updateLyricProgressLine);
    }

    /** 按歌词列表中央位置找最近行，刷新进度线时间牌与待跳转行。 */
    private void updateLyricProgressLine() {
        if (lyricList == null || lyricProgressBar == null
                || lyricProgressBar.getVisibility() != View.VISIBLE) return;
        int centerY = lyricList.getHeight() / 2;
        int bestPos = -1;
        int bestDist = Integer.MAX_VALUE;
        for (int i = 0; i < lyricList.getChildCount(); i++) {
            View child = lyricList.getChildAt(i);
            int childCenter = (child.getTop() + child.getBottom()) / 2;
            int dist = Math.abs(childCenter - centerY);
            if (dist < bestDist) {
                bestDist = dist;
                bestPos = lyricList.getFirstVisiblePosition() + i;
            }
        }
        if (bestPos < 0 || bestPos >= lyricLines.size()) return;
        lyricProgressIndex = bestPos;
        setTextIfChanged(lyricProgressTime, formatMs(lyricLines.get(bestPos).timeMs));
    }

    private void setLyricPage(boolean showLyric) {
        if (!alive()) return;
        lyricPage = showLyric;
        coverPage.setVisibility(showLyric ? View.GONE : View.VISIBLE);
        lyricList.setVisibility(showLyric ? View.VISIBLE : View.GONE);
        refreshLyricProgressVisibility();
        if (dotCover != null) dotCover.setBackground(rounded(showLyric ? dividerColor() : theme.primaryColor, dp(3)));
        if (dotLyric != null) dotLyric.setBackground(rounded(showLyric ? theme.primaryColor : dividerColor(), dp(3)));
        // 官方：歌词页 screenkeepAwake，封面页解除
        if (showLyric) {
            getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
            if (currentLyricIndex >= 0) lyricList.post(() -> scrollLyricTo(currentLyricIndex));
        } else {
            getWindow().clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        }
    }

    /**
     * 进度轨：自绘 2dp 细线（changes18 根源修复）。旧版 GradientDrawable
     * setSize(0,3dp) 只是固有尺寸，SeekBar 给的 bounds 高度（thumb 高/
     * 主题 maxHeight）会把轨整块拉满，3dp 写了等于没写、真机就是粗条。
     * 自绘 Drawable 不管 bounds 多高都只在垂直居中画 2dp 圆头细线，
     * 进度按 level 比例画实红，底轨淡红。
     */
    private Drawable buildSeekTrack() {
        return new SeekTrackDrawable(dp(2), dp(12));
    }

    static class SeekTrackDrawable extends Drawable {
        private final int trackHeightPx;
        private final int intrinsicHeightPx;
        private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);

        SeekTrackDrawable(int trackHeightPx, int intrinsicHeightPx) {
            this.trackHeightPx = Math.max(1, trackHeightPx);
            this.intrinsicHeightPx = Math.max(trackHeightPx, intrinsicHeightPx);
        }

        @Override
        public void draw(Canvas canvas) {
            Rect bounds = getBounds();
            if (bounds.width() <= 0 || bounds.height() <= 0) return;
            float cy = bounds.centerY();
            float half = trackHeightPx / 2f;
            paint.setStyle(Paint.Style.FILL);
            paint.setColor(0x2AEE2A44);
            canvas.drawRoundRect(new RectF(bounds.left, cy - half, bounds.right, cy + half),
                    half, half, paint);
            float progressRight = bounds.left + bounds.width() * (getLevel() / 10000f);
            if (progressRight > bounds.left) {
                paint.setColor(ACCENT);
                canvas.drawRoundRect(new RectF(bounds.left, cy - half,
                        Math.max(bounds.left + trackHeightPx, progressRight), cy + half),
                        half, half, paint);
            }
        }

        @Override
        protected boolean onLevelChange(int level) {
            invalidateSelf();
            return true;
        }

        @Override
        public int getIntrinsicHeight() {
            return intrinsicHeightPx;
        }

        @Override
        public void setAlpha(int alpha) {
            paint.setAlpha(alpha);
        }

        @Override
        public void setColorFilter(android.graphics.ColorFilter colorFilter) {
            paint.setColorFilter(colorFilter);
        }

        @Override
        public int getOpacity() {
            return PixelFormat.TRANSLUCENT;
        }
    }

    /** 进度红点：红心+细白边+外圈柔和投影感描边，圆润不毛糙。 */
    private Drawable buildSeekThumb() {
        GradientDrawable outer = new GradientDrawable();
        outer.setShape(GradientDrawable.OVAL);
        outer.setColor(0x14000000);
        outer.setSize(dp(12), dp(12));
        GradientDrawable ring = new GradientDrawable();
        ring.setShape(GradientDrawable.OVAL);
        ring.setColor(Color.WHITE);
        ring.setSize(dp(10), dp(10));
        GradientDrawable core = new GradientDrawable();
        core.setShape(GradientDrawable.OVAL);
        core.setColor(ACCENT);
        core.setSize(dp(8), dp(8));
        LayerDrawable layer = new LayerDrawable(new Drawable[]{outer, ring, core});
        layer.setLayerInset(0, 0, 0, 0, 0);
        layer.setLayerInset(1, dp(1), dp(1), dp(1), dp(1));
        layer.setLayerInset(2, dp(2), dp(2), dp(2), dp(2));
        return layer;
    }

    /** 底部播放区：进度条 + 时间行 + 控制行 + 五格功能行，左右边距 dp(20)。 */
    private View buildPlayer() {
        LinearLayout playerBox = new LinearLayout(this);
        playerBox.setOrientation(LinearLayout.VERTICAL);
        playerBox.setPadding(dp(20), dp(4), dp(20), dp(14));
        playerBox.setClipChildren(false);
        playerBox.setClipToPadding(false);

        seekBar = new SeekBar(this);
        seekBar.setMax(1000);
        // 左右各留一个 thumb 半径，0:00/满格时红点完整不露毛边；
        // 纵向 padding 不减，细轨小点但拖动热区仍有约 34dp 高
        seekBar.setPadding(dp(6), dp(13), dp(6), dp(9));
        seekBar.setProgressDrawable(buildSeekTrack());
        seekBar.setThumb(buildSeekThumb());
        seekBar.setThumbOffset(dp(5));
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
        statusView.setTextColor(fgSub());
        applyFontShadow(statusView);
        statusView.setGravity(Gravity.CENTER);
        statusView.setSingleLine(true);
        statusView.setEllipsize(TextUtils.TruncateAt.END);
        statusView.setPadding(dp(12), 0, dp(12), 0);
        info.addView(statusView, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
        durationView = timeView("0:00");
        info.addView(durationView);
        playerBox.addView(info);

        // 控制行（老楚图）：左播放模式循环图标 / 上一曲灰圆 / 大红圆播放 /
        // 下一曲灰圆 / 右队列图标，模式与队列左右对称、播放键真居中。
        // 五等分权重格子，窄屏也不挤压（changes14 修队列图标被挤出屏幕）。
        LinearLayout controls = new LinearLayout(this);
        controls.setOrientation(LinearLayout.HORIZONTAL);
        controls.setGravity(Gravity.CENTER_VERTICAL);
        controls.setPadding(0, dp(14), 0, dp(10));
        controls.setClipChildren(false);
        controls.setClipToPadding(false);
        modeIndex = player.mode();
        modeIcon = iconButton(MODE_ICONS[modeIndex], fgMain(), 24,
                MODE_NAMES[modeIndex], v -> cycleMode());
        controls.addView(controlCell(modeIcon, 52, 52),
                new LinearLayout.LayoutParams(0, dp(76), 1));
        IconView prev = iconButton("prev", Color.rgb(38, 38, 38), 24, "上一首", v -> {
            try {
                player.prev();
            } catch (Exception e) {
                toast("上一首失败");
            }
        });
        controls.addView(controlCell(greyControl(prev, 52), 52, 52),
                new LinearLayout.LayoutParams(0, dp(76), 1));
        playIcon = iconButton("play", Color.WHITE, 32, "播放/暂停", v -> {
            try {
                player.toggle();
            } catch (Exception e) {
                toast("播放失败");
            }
            updatePlayButton(player.isPlaying());
        });
        // 五格严格等分保对称：播放键 68dp 居中稍大，阴影完整不被格子裁边
        controls.addView(controlCell(redControl(playIcon, 68), 68, 68),
                new LinearLayout.LayoutParams(0, dp(76), 1));
        IconView next = iconButton("next", Color.rgb(38, 38, 38), 24, "下一首", v -> {
            try {
                player.next();
            } catch (Exception e) {
                toast("下一首失败");
            }
        });
        controls.addView(controlCell(greyControl(next, 52), 52, 52),
                new LinearLayout.LayoutParams(0, dp(76), 1));
        queueIcon = iconButton("queue", fgMain(), 24, "播放列表",
                v -> showQueueSheet());
        controls.addView(controlCell(queueIcon, 52, 52),
                new LinearLayout.LayoutParams(0, dp(76), 1));
        playerBox.addView(controls);

        // 功能行：播放三键下面一行四等分小图标格子（图标+小字标签竖排、
        // 整格可点），顺序定时/音质/收藏/更多（队列在控制行右端），
        // 桌面歌词/加歌单/评论/设置在 ⋯ 菜单
        LinearLayout funcRow = new LinearLayout(this);
        funcRow.setOrientation(LinearLayout.HORIZONTAL);
        funcRow.setPadding(0, dp(2), 0, 0);
        funcRow.setClipChildren(false);
        funcLabelViews.clear();
        timerIcon = new IconView(this, "timer", fgMain(), dp(22));
        timerLabelView = funcLabel("定时");
        funcRow.addView(funcCell(timerIcon, timerLabelView, "定时关闭",
                v -> showTimerSheet()),
                new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
        qualityIcon = new IconView(this, "quality", fgMain(), dp(22));
        qualityLabelView = funcLabel(qualityShortLabel(LxActivity.quality(store)));
        funcRow.addView(funcCell(qualityIcon, qualityLabelView, "音质切换",
                v -> showQualitySheet()),
                new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
        favoriteIcon = new IconView(this, "heart", fgMain(), dp(22));
        favoriteLabelView = funcLabel("收藏");
        funcRow.addView(funcCell(favoriteIcon, favoriteLabelView, "收藏",
                v -> showFavoriteSheet()),
                new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
        funcMoreIcon = new IconView(this, "more", fgMain(), dp(22));
        funcRow.addView(funcCell(funcMoreIcon, funcLabel("更多"), "更多",
                v -> showMoreSheet()),
                new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
        playerBox.addView(funcRow);
        refreshFuncRow();
        refreshDesktopIcon();
        refreshTimerIcon();
        return playerBox;
    }

    /** 控制行等分格子：内容固定尺寸居中，格子权重平分行宽。 */
    private View controlCell(View child, int widthDp, int heightDp) {
        FrameLayout cell = new FrameLayout(this);
        cell.setClipChildren(false);
        cell.setClipToPadding(false);
        FrameLayout.LayoutParams lp = new FrameLayout.LayoutParams(dp(widthDp), dp(heightDp));
        lp.gravity = Gravity.CENTER;
        cell.addView(child, lp);
        return cell;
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

    /** 黑胶风圆形键底：深色圆+细描边（播放键主色描边），图标白色居中，圆形水波。 */
    private View vinylControl(IconView icon, int sizeDp, boolean primary) {
        FrameLayout wrap = new FrameLayout(this);
        GradientDrawable bg = new GradientDrawable();
        bg.setShape(GradientDrawable.OVAL);
        bg.setColor(Color.rgb(22, 22, 22));
        bg.setStroke(Math.max(2, dp(primary ? 2 : 1)),
                primary ? theme.primaryColor : Color.rgb(61, 61, 61));
        wrap.setBackground(bg);
        wrap.setElevation(dp(4));
        if (Build.VERSION.SDK_INT >= 21) {
            GradientDrawable mask = new GradientDrawable();
            mask.setShape(GradientDrawable.OVAL);
            mask.setColor(Color.WHITE);
            icon.setBackground(new RippleDrawable(
                    ColorStateList.valueOf(0x33FFFFFF), null, mask));
        } else {
            icon.setBackground(null);
        }
        wrap.addView(icon, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        wrap.setLayoutParams(new LinearLayout.LayoutParams(dp(sizeDp), dp(sizeDp)));
        return wrap;
    }

    /** 上一曲/下一曲：浅灰圆底深色图标，细描边+轻投影，两侧等大对称。 */
    private View greyControl(IconView icon, int sizeDp) {
        FrameLayout wrap = new FrameLayout(this);
        wrap.setClipChildren(false);
        GradientDrawable bg = new GradientDrawable();
        bg.setShape(GradientDrawable.OVAL);
        bg.setColor(0xF2FFFFFF);
        bg.setStroke(Math.max(1, dp(1)), 0x14000000);
        wrap.setBackground(bg);
        wrap.setElevation(dp(2));
        if (Build.VERSION.SDK_INT >= 21) {
            GradientDrawable mask = new GradientDrawable();
            mask.setShape(GradientDrawable.OVAL);
            mask.setColor(Color.WHITE);
            icon.setBackground(new RippleDrawable(
                    ColorStateList.valueOf(0x1A000000), null, mask));
        }
        wrap.addView(icon, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        wrap.setLayoutParams(new LinearLayout.LayoutParams(dp(sizeDp), dp(sizeDp)));
        return wrap;
    }

    /** 播放/暂停：大红圆白图标（老楚图），径向渐变+柔和投影，下方不露边。 */
    private View redControl(IconView icon, int sizeDp) {
        FrameLayout wrap = new FrameLayout(this);
        wrap.setClipChildren(false);
        GradientDrawable bg = new GradientDrawable();
        bg.setShape(GradientDrawable.OVAL);
        bg.setGradientType(GradientDrawable.RADIAL_GRADIENT);
        bg.setGradientRadius(dp(sizeDp) * 0.72f);
        bg.setColors(new int[]{Color.rgb(242, 92, 92), ACCENT, Color.rgb(204, 42, 42)});
        bg.setStroke(Math.max(1, dp(1)), 0x33FFFFFF);
        wrap.setBackground(bg);
        wrap.setElevation(dp(5));
        if (Build.VERSION.SDK_INT >= 21) {
            GradientDrawable mask = new GradientDrawable();
            mask.setShape(GradientDrawable.OVAL);
            mask.setColor(Color.WHITE);
            icon.setBackground(new RippleDrawable(
                    ColorStateList.valueOf(0x33FFFFFF), null, mask));
        }
        wrap.addView(icon, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        wrap.setLayoutParams(new LinearLayout.LayoutParams(dp(sizeDp), dp(sizeDp)));
        return wrap;
    }

    /** 功能行小字标签：11sp 次要色居中单行，登记进 funcLabelViews 供主题刷新。 */
    private TextView funcLabel(String text) {
        TextView view = new TextView(this);
        view.setText(text);
        view.setTextSize(11);
        view.setTextColor(fgSub());
        view.setGravity(Gravity.CENTER);
        view.setSingleLine(true);
        view.setEllipsize(TextUtils.TruncateAt.END);
        view.setIncludeFontPadding(false);
        funcLabelViews.add(view);
        return view;
    }

    /** 功能行一格：图标（约 22dp）+ 标签竖排居中，整格可点带水波。 */
    private View funcCell(IconView icon, TextView label, String desc,
                          View.OnClickListener click) {
        LinearLayout cell = new LinearLayout(this);
        cell.setOrientation(LinearLayout.VERTICAL);
        cell.setGravity(Gravity.CENTER);
        cell.setPadding(0, dp(6), 0, dp(4));
        cell.setClickable(true);
        cell.setFocusable(true);
        cell.setContentDescription(desc);
        TypedValue ripple = new TypedValue();
        if (getTheme().resolveAttribute(android.R.attr.selectableItemBackgroundBorderless, ripple, true)) {
            cell.setBackgroundResource(ripple.resourceId);
        }
        cell.addView(icon, new LinearLayout.LayoutParams(dp(22), dp(22)));
        LinearLayout.LayoutParams labelLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        labelLp.topMargin = dp(3);
        cell.addView(label, labelLp);
        cell.setOnClickListener(click);
        return cell;
    }

    /** 功能行音质标签短名：128k/320k/FLAC/24bit（格子窄，FLAC 24bit 全称放不下）。 */
    private String qualityShortLabel(String quality) {
        if ("flac24bit".equals(quality)) return "24bit";
        return qualityLabel(quality);
    }

    /**
     * 功能行状态：音质标签显当前音质短名、收藏已收藏图标变红心+标签
     * 「已收藏」变红；定时激活红见 refreshTimerIcon()。
     */
    private void refreshFuncRow() {
        if (qualityLabelView != null && store != null) {
            setTextIfChanged(qualityLabelView, qualityShortLabel(LxActivity.quality(store)));
        }
        if (favoriteIcon != null) {
            favoriteIcon.setIcon(favoriteState ? "heart-fill" : "heart");
            favoriteIcon.setIconColor(favoriteState ? ACCENT : fgMain());
        }
        if (favoriteLabelView != null) {
            setTextIfChanged(favoriteLabelView, favoriteState ? "已收藏" : "收藏");
            favoriteLabelView.setTextColor(favoriteState ? ACCENT : fgSub());
        }
    }

    /** 功能行收藏：弹选择窗口（默认收藏 / 已有歌单 / 新建列表），见 showAddToListSheet。 */
    private void showFavoriteSheet() {
        if (currentSong == null) {
            toast("暂无播放歌曲");
            return;
        }
        showAddToListSheet();
    }

    /** 是否已收藏到任一处（默认收藏或任一用户歌单）：功能行收藏变红的依据。 */
    private boolean isCollected(LxSong song) {
        if (song == null) return false;
        if (LxActivity.isFavorite(store, song)) return true;
        for (JsonObject userList : loadUserLists()) {
            if (userListContains(userList, song)) return true;
        }
        return false;
    }

    /** 收藏动作后同步功能行收藏状态（当前曲才刷新）。 */
    private void syncFavoriteState(LxSong song) {
        if (song != null && currentSong != null
                && LxActivity.songKey(song).equals(LxActivity.songKey(currentSong))) {
            favoriteState = isCollected(song);
            refreshFuncRow();
        }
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
        view.setTextColor(fgSub());
        applyFontShadow(view);
        return view;
    }


    /**
     * 圆角对话框 Builder（changes20）：本页所有 AlertDialog 统一走这里，
     * create 后套 LxTheme.styleRoundedDialog 圆角 16 卡片+柔和投影；
     * decor post 再套一次，防 show 时窗口重置背景把圆角冲掉。
     * 不占用 OnShowListener，原有监听逻辑不受影响。
     */
    private class RoundedDialogBuilder extends AlertDialog.Builder {
        RoundedDialogBuilder() {
            super(LxPlayActivity.this);
        }

        @Override
        public AlertDialog create() {
            AlertDialog dialog = super.create();
            int bg = theme == null ? Color.WHITE : theme.surfaceColor();
            LxTheme.styleRoundedDialog(dialog, bg, dp(16));
            if (dialog.getWindow() != null) {
                dialog.getWindow().getDecorView().post(
                        () -> LxTheme.styleRoundedDialog(dialog, bg, dp(16)));
            }
            return dialog;
        }
    }

    private GradientDrawable rounded(int color, int radius) {
        GradientDrawable drawable = new GradientDrawable();
        drawable.setColor(color);
        drawable.setCornerRadius(radius);
        return drawable;
    }

    // ------------------------------------------------------------------ 状态刷新

    private void updatePlayButton(boolean playing) {
        if (!alive()) return;
        if (playIcon != null) playIcon.setIcon(playing ? "pause" : "play");
        syncVinylAnimation(playing);
        refreshQueueSheet();
    }

    /**
     * 黑胶旋转+唱针（changes14 丝滑版）：Choreographer 逐帧回调积分角速度，
     * 目标角速度恒定（14 秒/圈），播放时指数平滑加速、暂停时平滑减速停稳，
     * 角度连续累积不重置、切歌不跳；封面与盘面在同一 vinylDisc 层同速旋转。
     * 页面不可见停帧（onPause），onDestroy 注销回调防泄漏。
     * tick 每 500ms 也会调进来，须幂等（目标速度不变时不重复启帧）。
     */
    private void syncVinylAnimation(boolean playing) {
        if (!alive() || vinylDisc == null) return;
        vinylTargetVelocity = (playing && resumed) ? VINYL_FULL_SPEED : 0f;
        if (vinylTargetVelocity > 0f || vinylVelocity > 0.05f) startVinylFrames();
        if (tonearmView != null && (tonearmPlaying == null || tonearmPlaying != playing)) {
            tonearmPlaying = playing;
            float target = playing ? 0f : -30f;
            if (Math.abs(tonearmView.getRotation() - target) > 0.5f) {
                if (tonearmAnimator != null) tonearmAnimator.cancel();
                tonearmAnimator = ObjectAnimator.ofFloat(tonearmView, "rotation",
                        tonearmView.getRotation(), target);
                tonearmAnimator.setDuration(550);
                tonearmAnimator.setInterpolator(new DecelerateInterpolator());
                tonearmAnimator.start();
            }
        }
    }

    private void startVinylFrames() {
        if (vinylFramePosted || !alive()) return;
        vinylFramePosted = true;
        vinylLastFrameNanos = 0L;
        Choreographer.getInstance().postFrameCallback(vinylFrameCallback);
    }

    private void stopVinylFrames() {
        if (vinylFramePosted) {
            Choreographer.getInstance().removeFrameCallback(vinylFrameCallback);
            vinylFramePosted = false;
        }
        vinylLastFrameNanos = 0L;
    }

    /** 每帧：按真实帧间隔积分角度（掉帧也保持恒定角速度），速度指数逼近目标。 */
    private void stepVinylFrame(long frameTimeNanos) {
        if (!alive() || vinylDisc == null) {
            vinylVelocity = 0f;
            return;
        }
        if (vinylLastFrameNanos == 0L) {
            vinylLastFrameNanos = frameTimeNanos;
        } else {
            double dt = (frameTimeNanos - vinylLastFrameNanos) / 1_000_000_000.0;
            vinylLastFrameNanos = frameTimeNanos;
            if (dt < 0) dt = 0;
            if (dt > 0.05) dt = 0.05; // 长卡顿后不猛跳一截
            // 加速快一点、减速缓一点，手感像真唱机启停
            double tau = vinylTargetVelocity > vinylVelocity ? 0.45 : 0.75;
            double blend = 1.0 - Math.exp(-dt / tau);
            vinylVelocity += (float) ((vinylTargetVelocity - vinylVelocity) * blend);
            if (vinylTargetVelocity == 0f && vinylVelocity < 0.05f) vinylVelocity = 0f;
            vinylAngle = (vinylAngle + vinylVelocity * (float) dt) % 360f;
            vinylDisc.setRotation(vinylAngle);
        }
        if (vinylTargetVelocity > 0f || vinylVelocity > 0f) {
            vinylFramePosted = true;
            Choreographer.getInstance().postFrameCallback(vinylFrameCallback);
        }
    }

    /** 收藏状态存字段并刷功能行收藏格（红心/已收藏）。 */
    private void updateFavoriteButton(boolean favorite) {
        favoriteState = favorite;
        refreshFuncRow();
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

    /** 模式图标随当前模式变（顺序/随机/单曲/列表四种循环图标），无障碍文案同步。 */
    private void refreshModeIcon() {
        if (player != null) modeIndex = player.mode();
        if (modeIcon != null) {
            modeIcon.setIcon(MODE_ICONS[modeIndex]);
            modeIcon.setContentDescription(MODE_NAMES[modeIndex]);
        }
    }

    private void refreshDesktopIcon() {
        if (desktopIcon == null) return;
        boolean on = LxDesktopLyric.isEnabledSetting(this) || LxDesktopLyric.isRunning();
        desktopIcon.setIcon(on ? "lyric-on" : "lyric-off");
        desktopIcon.setIconColor(on ? theme.primaryColor : fgSub());
    }

    /** 功能行定时格：定时激活时图标+标签变红，未激活回基础色。 */
    private void refreshTimerIcon() {
        if (timerIcon == null || player == null) return;
        boolean active = player.isSleepTimerActive();
        timerIcon.setIconColor(active ? ACCENT : fgMain());
        if (timerLabelView != null) {
            timerLabelView.setTextColor(active ? ACCENT : fgSub());
        }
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
            setTextIfChanged(statusView, "定时关闭 " + formatMs(player.getSleepTimerRemainingMs()));
            return;
        }
        if (downloading) {
            setTextIfChanged(statusView, downloadPercent >= 0 ? "下载中 " + downloadPercent + "%" : "下载中…");
            return;
        }
        if (currentSong == null) {
            setTextIfChanged(statusView, "");
            return;
        }
        StringBuilder sb = new StringBuilder(sourceName(currentSong.source));
        if (!LxDownload.isLocalSong(currentSong)) {
            if (sb.length() > 0) sb.append(" · ");
            sb.append(qualityLabel(LxActivity.quality(store)));
        }
        setTextIfChanged(statusView, sb.toString());
    }

    // ------------------------------------------------------------------ 底部弹出菜单

    /** 底部弹出层容器：圆角顶、拖拽把手、标题行；内容滚动。 */
    private Dialog showSheet(String title, View content) {
        return showSheetInternal(title, content, true);
    }

    /**
     * 底部弹出层容器。scrollable=false 时内容自带滚动（如播放列表 ListView），
     * 不再套 ScrollView 避免嵌套滚动冲突。弹层窗口导航栏铺弹层底色、
     * 图标随底色明暗深浅，保证底部系统导航键在弹层打开时也看得清。
     */
    private Dialog showSheetInternal(String title, View content, boolean scrollable) {
        if (!alive()) return null;
        if (sheetDialog != null) sheetDialog.dismiss();
        // changes23：弹层根布局可下滑拖拽收回（把手区/内容滚到顶时下拉）
        LxTheme.DragSheetLayout root = new LxTheme.DragSheetLayout(this);
        GradientDrawable bg = new GradientDrawable();
        bg.setColor(theme.mainBackgroundColor());
        float r = dp(16);
        bg.setCornerRadii(new float[]{r, r, r, r, 0, 0, 0, 0});
        root.setBackground(bg);
        root.setPadding(0, dp(8), 0, dp(12));
        // 顶部圆角裁切子内容（行按下水波/滚动内容不露方角死角）
        root.setOutlineProvider(new android.view.ViewOutlineProvider() {
            @Override
            public void getOutline(View view, android.graphics.Outline outline) {
                outline.setRoundRect(0, 0, view.getWidth(),
                        view.getHeight() + dp(16), dp(16));
            }
        });
        root.setClipToOutline(true);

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
        if (scrollable) {
            ScrollView scroll = new ScrollView(this);
            scroll.addView(content);
            int maxH = (int) (getResources().getDisplayMetrics().heightPixels * 0.72f);
            content.measure(View.MeasureSpec.makeMeasureSpec(
                            getResources().getDisplayMetrics().widthPixels, View.MeasureSpec.EXACTLY),
                    View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED));
            int scrollH = Math.min(content.getMeasuredHeight(), maxH);
            root.addView(scroll, new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, scrollH));
            root.setScrollChild(scroll);
        } else {
            root.addView(content, new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        }

        Dialog dialog = new Dialog(this);
        dialog.requestWindowFeature(Window.FEATURE_NO_TITLE);
        dialog.setContentView(root);
        Window window = dialog.getWindow();
        if (window != null) {
            window.setBackgroundDrawable(new ColorDrawable(Color.TRANSPARENT));
            window.setGravity(Gravity.BOTTOM);
            window.setLayout(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            window.setWindowAnimations(android.R.style.Animation_InputMethod);
            int sheetBg = theme.mainBackgroundColor();
            window.addFlags(WindowManager.LayoutParams.FLAG_DRAWS_SYSTEM_BAR_BACKGROUNDS);
            window.setNavigationBarColor(sheetBg);
            View decor = window.getDecorView();
            int visibility = decor.getSystemUiVisibility();
            if (LxTheme.isLightColor(sheetBg)) {
                visibility |= View.SYSTEM_UI_FLAG_LIGHT_NAVIGATION_BAR;
            } else {
                visibility &= ~View.SYSTEM_UI_FLAG_LIGHT_NAVIGATION_BAR;
            }
            decor.setSystemUiVisibility(visibility);
        }
        dialog.setOnDismissListener(d -> {
            if (sheetDialog == d) {
                sheetDialog = null;
                queueListView = null;
                queueAdapter = null;
                queueTitleView = null;
                lastQueueSig = "";
            }
        });
        root.bindDialog(dialog);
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

    /**
     * ⋯ 菜单（功能行「更多」）：只留功能行没有的本壳能力——添加到歌单/
     * 评论/下载/删除下载/桌面歌词/播放页设置/分享/歌曲信息；播放列表/
     * 音质切换/定时关闭/收藏已在功能行，不再重复（slider 播放页设置
     * 原在顶栏，现收进这里）。
     */
    private void showMoreSheet() {
        if (!alive()) return;
        if (currentSong == null) {
            toast("暂无播放歌曲");
            return;
        }
        final LxSong song = currentSong;
        boolean local = LxDownload.isLocalSong(song);
        favoriteState = isCollected(song);
        refreshFuncRow();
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
        String menuImg = LxApi.normalizeImgUrl(song.img);
        if (!menuImg.isEmpty()) {
            Glide.with(getApplicationContext()).load(menuImg)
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
        }
        boolean desktopOn = LxDesktopLyric.isEnabledSetting(this) || LxDesktopLyric.isRunning();
        list.addView(menuRow(desktopOn ? "lyric-on" : "lyric-off", "桌面歌词",
                desktopOn ? "开" : "关", false, v -> {
                    dismissSheet();
                    toggleDesktopLyric();
                }));
        list.addView(menuRow("slider", "播放页设置", "›", false, v -> showSettingSheet()));
        // 不喜欢已按老楚要求移出播放页菜单（底层 toggleDislike/列表长按入口保留）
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

    // ------------------------------------------------------------------ 当前播放列表

    /**
     * 当前播放列表（功能行队列键入口）：底部弹层显示 LxPlayer.queue()，
     * 当前行主色高亮+播放指示，点行切歌播放（弹层不关，高亮跟随切歌），
     * 「定位当前」滚动到当前播放行；空队列给提示。
     */
    private void showQueueSheet() {
        if (!alive() || player == null) return;
        List<LxSong> queue = player.queue();
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);

        LinearLayout head = new LinearLayout(this);
        head.setOrientation(LinearLayout.HORIZONTAL);
        head.setGravity(Gravity.CENTER_VERTICAL);
        head.setPadding(dp(20), dp(2), dp(16), dp(8));
        TextView title = new TextView(this);
        title.setText(queue.isEmpty() ? "播放列表" : "播放列表（" + queue.size() + "）");
        title.setTextSize(16);
        title.setTypeface(Typeface.DEFAULT_BOLD);
        title.setTextColor(theme.fontColor);
        title.setSingleLine(true);
        title.setEllipsize(TextUtils.TruncateAt.END);
        head.addView(title, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
        if (!queue.isEmpty()) {
            TextView locate = new TextView(this);
            locate.setText("定位当前");
            locate.setTextSize(13);
            locate.setTextColor(theme.onPrimaryColor());
            locate.setGravity(Gravity.CENTER);
            locate.setPadding(dp(14), dp(6), dp(14), dp(6));
            locate.setBackground(rounded(theme.primaryColor, dp(14)));
            locate.setContentDescription("定位到当前播放");
            locate.setOnClickListener(v -> locateQueueCurrent(true));
            head.addView(locate);
        }
        box.addView(head);
        box.addView(menuDivider());

        if (queue.isEmpty()) {
            TextView empty = new TextView(this);
            empty.setText("播放列表为空\n先去搜索或歌单里点一首歌吧");
            empty.setTextSize(14);
            empty.setTextColor(theme.secondaryFontColor());
            empty.setGravity(Gravity.CENTER);
            empty.setLineSpacing(0, 1.4f);
            empty.setPadding(dp(20), dp(36), dp(20), dp(40));
            box.addView(empty);
            showSheetInternal(null, box, false);
            return;
        }

        ListView list = new ListView(this);
        list.setDivider(new ColorDrawable(LxActivity.DIVIDER));
        list.setDividerHeight(Math.max(1, dp(1) / 2));
        list.setSelector(new ColorDrawable(theme.primaryBackgroundColor()));
        list.setCacheColorHint(Color.TRANSPARENT);
        list.setVerticalScrollBarEnabled(true);
        QueueAdapter adapter = new QueueAdapter(queue, player.currentIndex());
        list.setAdapter(adapter);
        list.setOnItemClickListener((parent, view, position, id) -> playQueueAt(position));
        int screenH = getResources().getDisplayMetrics().heightPixels;
        int listH = Math.min((int) (screenH * 0.62f), queue.size() * dp(58));
        box.addView(list, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, listH));
        showSheetInternal(null, box, false);
        // showSheetInternal 会先 dismiss 旧弹层并清队列字段，之后再登记本弹层
        queueListView = list;
        queueAdapter = adapter;
        queueTitleView = title;
        // 打开即定位到当前行（居中附近），长列表不用自己翻
        list.post(() -> locateQueueCurrent(false));
    }

    /** 滚动到当前播放行：smooth=true 平滑滚（定位按钮），false 直接定位（打开弹层）。 */
    private void locateQueueCurrent(boolean smooth) {
        if (!alive() || queueListView == null || queueAdapter == null || player == null) return;
        int current = player.currentIndex();
        if (current < 0 || current >= queueAdapter.getCount()) {
            if (smooth) toast("暂无正在播放的歌曲");
            return;
        }
        int offset = Math.max(0, queueListView.getHeight() / 2 - dp(29));
        if (smooth) queueListView.smoothScrollToPositionFromTop(current, offset);
        else queueListView.setSelectionFromTop(current, offset);
    }

    /** 点队列行切歌：同队列换下标后经 UrlProvider 取链播放（与上一首/下一首同路，本地文件短路）。 */
    private void playQueueAt(int position) {
        if (!alive() || player == null) return;
        List<LxSong> queue = player.queue();
        if (position < 0 || position >= queue.size()) return;
        try {
            player.setQueue(queue, position);
            player.playCurrent();
        } catch (Exception e) {
            toast("播放失败");
            return;
        }
        // 高亮先跟上（切歌回调随后还会 refreshQueueSheet 校准）
        if (queueAdapter != null) {
            queueAdapter.setData(player.queue(), position);
            queueAdapter.notifyDataSetChanged();
        }
    }

    /** 弹层打开时切歌/播放状态变化：刷新队列快照与当前行高亮（不抢滚动位置）。 */
    private void refreshQueueSheet() {
        if (queueAdapter == null || player == null) return;
        if (sheetDialog == null || !sheetDialog.isShowing()) return;
        List<LxSong> queue = player.queue();
        // tick 每 500ms 也会进来：签名不变不重绘，免打断列表滚动
        StringBuilder sig = new StringBuilder();
        sig.append(queue.size()).append('/').append(player.currentIndex())
                .append('/').append(player.isPlaying());
        for (LxSong song : queue) sig.append('|').append(LxActivity.songKey(song));
        if (sig.toString().equals(lastQueueSig)) return;
        lastQueueSig = sig.toString();
        queueAdapter.setData(queue, player.currentIndex());
        queueAdapter.notifyDataSetChanged();
        if (queueTitleView != null) {
            queueTitleView.setText(queue.isEmpty()
                    ? "播放列表" : "播放列表（" + queue.size() + "）");
        }
    }

    /** 播放列表行：序号/播放指示 + 歌名/歌手 + 时长；当前行主色底+主色字。 */
    private class QueueAdapter extends BaseAdapter {
        private List<LxSong> data;
        private int currentIndex;

        QueueAdapter(List<LxSong> data, int currentIndex) {
            this.data = data == null ? new ArrayList<>() : data;
            this.currentIndex = currentIndex;
        }

        void setData(List<LxSong> data, int currentIndex) {
            this.data = data == null ? new ArrayList<>() : data;
            this.currentIndex = currentIndex;
        }

        @Override
        public int getCount() {
            return data.size();
        }

        @Override
        public Object getItem(int position) {
            return data.get(position);
        }

        @Override
        public long getItemId(int position) {
            return position;
        }

        @Override
        public View getView(int position, View convertView, ViewGroup parent) {
            QueueHolder holder;
            if (convertView != null && convertView.getTag() instanceof QueueHolder) {
                holder = (QueueHolder) convertView.getTag();
            } else {
                LinearLayout row = new LinearLayout(LxPlayActivity.this);
                row.setOrientation(LinearLayout.HORIZONTAL);
                row.setGravity(Gravity.CENTER_VERTICAL);
                row.setPadding(dp(20), dp(8), dp(20), dp(8));
                row.setMinimumHeight(dp(58));
                holder = new QueueHolder();
                holder.root = row;
                FrameLayout lead = new FrameLayout(LxPlayActivity.this);
                holder.index = new TextView(LxPlayActivity.this);
                holder.index.setTextSize(13);
                holder.index.setGravity(Gravity.CENTER);
                lead.addView(holder.index, new FrameLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
                holder.indicator = new IconView(LxPlayActivity.this, "play",
                        theme.primaryColor, dp(18));
                FrameLayout.LayoutParams indicatorLp = new FrameLayout.LayoutParams(dp(24), dp(24));
                indicatorLp.gravity = Gravity.CENTER;
                lead.addView(holder.indicator, indicatorLp);
                LinearLayout.LayoutParams leadLp = new LinearLayout.LayoutParams(dp(36), dp(42));
                leadLp.rightMargin = dp(10);
                row.addView(lead, leadLp);
                LinearLayout texts = new LinearLayout(LxPlayActivity.this);
                texts.setOrientation(LinearLayout.VERTICAL);
                texts.setGravity(Gravity.CENTER_VERTICAL);
                holder.name = new TextView(LxPlayActivity.this);
                holder.name.setTextSize(15);
                holder.name.setSingleLine(true);
                holder.name.setEllipsize(TextUtils.TruncateAt.END);
                texts.addView(holder.name);
                holder.sub = new TextView(LxPlayActivity.this);
                holder.sub.setTextSize(12);
                holder.sub.setSingleLine(true);
                holder.sub.setEllipsize(TextUtils.TruncateAt.END);
                texts.addView(holder.sub);
                row.addView(texts, new LinearLayout.LayoutParams(
                        0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
                holder.duration = new TextView(LxPlayActivity.this);
                holder.duration.setTextSize(12);
                holder.duration.setTextColor(theme.secondaryFontColor());
                row.addView(holder.duration);
                row.setTag(holder);
                convertView = row;
            }
            LxSong song = data.get(position);
            boolean current = position == currentIndex;
            holder.root.setBackgroundColor(current
                    ? theme.primaryBackgroundColor() : Color.TRANSPARENT);
            holder.index.setText(String.valueOf(position + 1));
            holder.index.setTextColor(theme.secondaryFontColor());
            holder.index.setVisibility(current ? View.INVISIBLE : View.VISIBLE);
            holder.indicator.setVisibility(current ? View.VISIBLE : View.INVISIBLE);
            holder.indicator.setIcon(player != null && player.isPlaying() ? "pause" : "play");
            holder.indicator.setIconColor(theme.primaryColor);
            holder.name.setText(LxActivity.safe(song.name));
            holder.name.setTypeface(current ? Typeface.DEFAULT_BOLD : Typeface.DEFAULT);
            holder.name.setTextColor(current ? theme.primaryColor : theme.fontColor);
            StringBuilder sub = new StringBuilder(LxActivity.safe(song.singer));
            String source = sourceName(song.source);
            if (!source.isEmpty()) {
                if (sub.length() > 0) sub.append(" · ");
                sub.append(source);
            }
            holder.sub.setText(sub.toString());
            holder.sub.setTextColor(current
                    ? theme.primaryDarkColor(2) : theme.secondaryFontColor());
            holder.duration.setText(song.intervalText());
            holder.duration.setTextColor(theme.secondaryFontColor());
            return convertView;
        }
    }

    private static class QueueHolder {
        LinearLayout root;
        TextView index;
        IconView indicator;
        TextView name;
        TextView sub;
        TextView duration;
    }

    private void confirmDeleteDownload(LxSong song, LxDownload.Item item) {
        new RoundedDialogBuilder()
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
        new RoundedDialogBuilder()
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
        list.addView(menuRow(fav ? "heart-fill" : "heart", "默认收藏", fav ? "已收藏" : "", false, v -> {
            dismissSheet();
            if (LxActivity.isFavorite(store, song)) {
                toast("已在默认收藏");
            } else {
                LxActivity.toggleFavorite(store, song);
                toast("已收藏到默认收藏");
            }
            syncFavoriteState(song);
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
                    toast("已收藏到「" + name + "」");
                } else {
                    toast("添加失败");
                }
                syncFavoriteState(song);
            }));
        }
        list.addView(menuRow("plus", "新建列表", "", false, v -> {
            dismissSheet();
            showCreateListDialog(song);
        }));
        showSheet("收藏到", list);
    }

    private void showCreateListDialog(LxSong song) {
        EditText input = new EditText(this);
        input.setHint("列表名称");
        input.setSingleLine(true);
        new RoundedDialogBuilder()
                .setTitle("新建列表")
                .setView(input)
                .setPositiveButton("创建并收藏", (dialog, which) -> {
                    String name = input.getText().toString().trim();
                    if (name.isEmpty()) {
                        toast("列表名不能为空");
                        return;
                    }
                    String id = createUserList(name);
                    if (id != null && addToUserList(id, song)) {
                        toast("已收藏到「" + name + "」");
                    } else {
                        toast("创建失败");
                    }
                    syncFavoriteState(song);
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
                        refreshFuncRow();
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
        new RoundedDialogBuilder()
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
     * 音量走系统媒体音量、播放速度走 LxPlayer.setPlaybackRate，均真生效。
     */
    private void showSettingSheet() {
        if (!alive()) return;
        LinearLayout list = new LinearLayout(this);
        list.setOrientation(LinearLayout.VERTICAL);
        list.setPadding(dp(20), 0, dp(20), 0);

        boolean showProgress = settingBoolean("playDetail.isShowLyricProgressSetting", false);
        list.addView(settingSwitchRow("显示歌词进度线（点歌词行跳转）", showProgress, checked -> {
            store.putSetting("playDetail.isShowLyricProgressSetting", checked);
            refreshLyricProgressVisibility();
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

        // 播放速度（官方 0.60~2.00x）：拖动即下发 LxPlayer 变速并持久化
        int ratePercent = Math.round(player.playbackRate() * 100f);
        list.addView(settingSliderRow("播放速度", ratePercent, 60, 200,
                value -> String.format(java.util.Locale.US, "%.2fx", value / 100f),
                value -> player.setPlaybackRate(value / 100f)));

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

        TextView lyricLinesTitle = new TextView(this);
        lyricLinesTitle.setText("播放页歌词行数");
        lyricLinesTitle.setTextSize(15);
        lyricLinesTitle.setTextColor(LxActivity.TEXT_MAIN);
        lyricLinesTitle.setPadding(0, dp(16), 0, dp(6));
        list.addView(lyricLinesTitle);
        LinearLayout lyricLinesRow = new LinearLayout(this);
        lyricLinesRow.setOrientation(LinearLayout.HORIZONTAL);
        int[] lineOptions = {1, 2, 3};
        for (int option : lineOptions) {
            final int lines = option;
            TextView chip = new TextView(this);
            chip.setText(lines + " 行");
            chip.setTextSize(14);
            chip.setGravity(Gravity.CENTER);
            chip.setPadding(dp(16), dp(8), dp(16), dp(8));
            boolean selected = lines == lyricLineCount;
            chip.setTextColor(selected ? Color.WHITE : LxActivity.TEXT_MAIN);
            chip.setBackground(rounded(selected ? LxActivity.PRIMARY : LxActivity.CHIP_BG, dp(16)));
            chip.setOnClickListener(v -> {
                store.putSetting(KEY_LYRIC_LINES, (long) lines);
                applyLyricLineCount();
                dismissSheet();
                showSettingSheet();
            });
            LinearLayout.LayoutParams chipLp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            chipLp.rightMargin = dp(10);
            lyricLinesRow.addView(chip, chipLp);
        }
        list.addView(lyricLinesRow);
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
        bar.setThumbTintList(ColorStateList.valueOf(LxActivity.PRIMARY));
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

    /** 文本没变就不 setText：tick/监听重复刷新不再触发重排重绘（闪烁/重影源之一）。 */
    private static void setTextIfChanged(TextView view, String text) {
        if (view == null) return;
        String value = text == null ? "" : text;
        CharSequence current = view.getText();
        if (current == null || !value.contentEquals(current)) view.setText(value);
    }

    private void showSong(LxSong song) {
        if (!alive()) return;
        if (song == null) {
            songSeq++;
            currentSong = null;
            currentKey = "";
            nameView.setText("");
            nameView.setText("暂无播放");
            singerView.setText("");
            setLyricText("");
            glideCoverPlaceholder(songSeq, true);
            updatePlayButton(false);
            refreshQueueSheet();
            return;
        }
        String key = LxActivity.songKey(song);
        if (key.equals(currentKey) && currentSong != null) {
            // 监听回调 + tick 轮询会重复报同一首：只同步按钮状态，
            // 不再重设标题/歌词/封面（旧版先 setText 再判重，切歌必闪）
            currentSong = song;
            updateFavoriteButton(isCollected(song));
            updatePlayButton(player.isPlaying());
            return;
        }
        songSeq++;
        final int seq = songSeq;
        currentSong = song;
        currentKey = key;
        // 先清后设（同一帧内完成，不出空白帧），旧歌标题不残留成重影
        nameView.setText("");
        setTextIfChanged(nameView, LxActivity.safe(song.name));
        StringBuilder sub = new StringBuilder(LxActivity.safe(song.singer));
        if (song.albumName != null && !song.albumName.isEmpty()) {
            if (sub.length() > 0) sub.append(" · ");
            sub.append(song.albumName);
        }
        singerView.setText("");
        setTextIfChanged(singerView, sub.toString());
        updateFavoriteButton(isCollected(song));
        updatePlayButton(player.isPlaying());
        updateDownloadButton(song);
        refreshQueueSheet();
        if (commentDialog != null && commentDialog.isShowing() && !key.equals(commentKey)) {
            commentDialog.dismiss();
        }
        loadCover(song, seq);
        loadLyric(song, key, seq);
    }

    private void loadCover(LxSong song, int seq) {
        if (!alive() || seq != songSeq) return;
        String img = LxApi.normalizeImgUrl(song.img);
        if (!img.isEmpty()) {
            song.img = img;
            glideCover(song, img, seq, true);
            return;
        }
        // img 为空/坏值：先上首字渐变占位（不黑洞），背景暂不动，
        // pic 补查回来再一并刷新唱片中心 + 取色渐变，避免背景先闪默认色
        glideCoverPlaceholder(seq, false);
        fetchPicCover(song, seq);
    }

    /** pic 补查（子线程）：成功回填 song.img 并刷新封面+取色；失败落占位渐变背景。 */
    private void fetchPicCover(final LxSong song, final int seq) {
        new Thread(() -> {
            String pic = "";
            try {
                pic = LxApi.pic(song);
            } catch (Exception ignored) {
            }
            final String result = pic == null ? "" : pic;
            ui(() -> {
                if (seq != songSeq) return; // 已切歌，迟到补查丢弃防串图
                if (!result.isEmpty()) {
                    song.img = result;
                    glideCover(song, result, seq, false);
                } else {
                    glideCoverPlaceholder(seq, true);
                }
            });
        }).start();
    }

    /** 无封面占位：专辑名/歌名首字 + 确定性渐变色圆（不再黑窟窿）。 */
    private Drawable coverPlaceholder() {
        int size = cover != null && cover.getWidth() > 0 ? cover.getWidth() : dp(160);
        return new CoverPlaceholderDrawable(placeholderLetter(), placeholderColors(), size);
    }

    private String placeholderLetter() {
        LxSong song = currentSong;
        String text = song == null ? "" : LxActivity.safe(song.albumName);
        if (text.trim().isEmpty() && song != null) text = LxActivity.safe(song.name);
        text = text.trim();
        return text.isEmpty() ? "乐" : text.substring(0, 1);
    }

    /** 占位渐变双色：由专辑/歌名/歌手哈希定色相，同一首歌每次同色。 */
    private int[] placeholderColors() {
        LxSong song = currentSong;
        String seed = song == null ? "lx"
                : LxActivity.safe(song.albumName) + "|" + LxActivity.safe(song.name)
                + "|" + LxActivity.safe(song.singer);
        float hue = Math.abs(seed.hashCode() % 360);
        int start = Color.HSVToColor(new float[]{hue, 0.62f, 0.72f});
        int end = Color.HSVToColor(new float[]{(hue + 42f) % 360f, 0.72f, 0.48f});
        return new int[]{start, end};
    }

    /** 占位背景渐变：占位主色混白（与封面取色同一强度，不死白）。 */
    private void animatePlaceholderBg() {
        int base = placeholderColors()[0];
        animateBgTo(mixColor(base, Color.WHITE, 0.45f), mixColor(base, Color.WHITE, 0.85f));
        lastBgAppliedUrl = "";
    }

    private void glideCoverPlaceholder(int seq, boolean animateBg) {
        if (!alive() || cover == null || seq != songSeq) return;
        coverSeq++;
        lastCoverUrl = "";
        Glide.with(getApplicationContext()).clear(cover);
        cover.setImageDrawable(coverPlaceholder());
        if (animateBg) animatePlaceholderBg();
    }

    private void glideCover(final LxSong song, final String url, final int seq,
                            final boolean allowPicRetry) {
        if (!alive() || cover == null || seq != songSeq) return;
        if (url == null || url.isEmpty()) {
            glideCoverPlaceholder(seq, true);
            return;
        }
        coverSeq++;
        final int requestSeq = coverSeq;
        lastCoverUrl = url;
        Glide.with(getApplicationContext())
                .load(url)
                .placeholder(coverPlaceholder())
                .error(coverPlaceholder())
                .apply(RequestOptions.bitmapTransform(new CoverCircleCrop()))
                .listener(new RequestListener<Drawable>() {
                    @Override
                    public boolean onLoadFailed(GlideException e, Object model,
                                                Target<Drawable> target, boolean isFirstResource) {
                        // img 地址本身坏了（旧存的 kwcdn https 等）：清掉后 pic
                        // 补查一次，补到真封面再刷新中心+取色；只重试一轮防循环
                        if (allowPicRetry && seq == songSeq && requestSeq == coverSeq) {
                            if (url.equals(song.img)) song.img = "";
                            fetchPicCover(song, seq);
                        } else if (seq == songSeq && requestSeq == coverSeq) {
                            animatePlaceholderBg();
                        }
                        return false;
                    }

                    @Override
                    public boolean onResourceReady(Drawable resource, Object model,
                                                   Target<Drawable> target, DataSource dataSource,
                                                   boolean isFirstResource) {
                        return false;
                    }
                })
                .into(cover);
        loadDynamicBg(url, seq, requestSeq);
    }

    /**
     * 动态背景（changes13 老楚黑胶页）：取封面主色做浅色渐变（上深下浅），
     * 700ms 平滑过渡；封面补查成功同样走这里触发取色。无封面走占位渐变色。
     * 同一封面已取色应用过则不重复动画（onResume 回来不闪）。
     */
    private void loadDynamicBg(final String url, final int seq, final int requestSeq) {
        if (!alive() || seq != songSeq) return;
        if (url == null || url.isEmpty()) {
            animatePlaceholderBg();
            return;
        }
        if (url.equals(lastBgAppliedUrl)) return;
        Glide.with(getApplicationContext()).asBitmap().load(url).override(96, 96)
                .into(new CustomTarget<Bitmap>() {
                    @Override
                    public void onResourceReady(Bitmap resource, Transition<? super Bitmap> transition) {
                        if (!alive() || seq != songSeq || requestSeq != coverSeq
                                || !url.equals(lastCoverUrl)) return;
                        int dominant = dominantColor(resource);
                        int[] bg = cleanBgColors(dominant);
                        lastBgAppliedUrl = url;
                        animateBgTo(bg[0], bg[1]);
                    }

                    @Override
                    public void onLoadFailed(Drawable errorDrawable) {
                        // 取色图失败不单独动背景：封面本体失败会走 pic 补查/
                        // 占位渐变定案，避免两路回调各闪一次背景
                    }

                    @Override
                    public void onLoadCleared(Drawable placeholder) {
                    }
                });
    }

    /** 背景渐变色平滑过渡：ArgbEvaluator 插值上下两色，700ms 减速。 */
    private void animateBgTo(int newTop, int newBottom) {
        if (!alive() || bgGradient == null) return;
        if (bgAnimator != null) {
            bgAnimator.cancel();
            bgAnimator = null;
        }
        final int fromTop = bgTopColor;
        final int fromBottom = bgBottomColor;
        LxTheme.applySystemBars(this, newTop);
        if (fromTop == newTop && fromBottom == newBottom) return;
        ArgbEvaluator evaluator = new ArgbEvaluator();
        bgAnimator = ValueAnimator.ofFloat(0f, 1f);
        bgAnimator.setDuration(700);
        bgAnimator.setInterpolator(new DecelerateInterpolator());
        bgAnimator.addUpdateListener(anim -> {
            if (!alive()) return;
            float f = (Float) anim.getAnimatedValue();
            bgTopColor = (Integer) evaluator.evaluate(f, fromTop, newTop);
            bgBottomColor = (Integer) evaluator.evaluate(f, fromBottom, newBottom);
            bgGradient.setColors(new int[]{bgTopColor, bgBottomColor});
        });
        bgAnimator.start();
    }

    /** 封面主色：缩到 32x32，饱和度加权平均（灰白像素降权），取不到回浅蓝灰。 */
    private static int dominantColor(Bitmap src) {
        try {
            Bitmap small = Bitmap.createScaledBitmap(src, 32, 32, true);
            long rSum = 0, gSum = 0, bSum = 0;
            double wSum = 0;
            float[] hsv = new float[3];
            for (int y = 0; y < 32; y++) {
                for (int x = 0; x < 32; x++) {
                    int px = small.getPixel(x, y);
                    if (((px >>> 24) & 0xFF) < 128) continue;
                    Color.colorToHSV(px, hsv);
                    // 饱和度平方加权+灰像素强降权：取封面鲜活色而非全图平均灰褐
                    double w = 0.06 + hsv[1] * hsv[1] * 2.4;
                    if (hsv[1] < 0.12f) w *= 0.3;
                    if (hsv[2] < 0.08f || hsv[2] > 0.97f) w *= 0.3;
                    rSum += (long) (((px >> 16) & 0xFF) * w);
                    gSum += (long) (((px >> 8) & 0xFF) * w);
                    bSum += (long) ((px & 0xFF) * w);
                    wSum += w;
                }
            }
            if (small != src && !small.isRecycled()) small.recycle();
            if (wSum <= 0) return Color.rgb(150, 175, 205);
            return Color.rgb((int) (rSum / wSum), (int) (gSum / wSum), (int) (bSum / wSum));
        } catch (Exception e) {
            return Color.rgb(150, 175, 205);
        }
    }

    /**
     * 主色 -> 沉浸渐变（changes18 回到 changes13 强度）：先把主色提饱和、
     * 明度夹到中段做基色，再顶部混白 45%、底部混白 85%（上明显带封面色、
     * 下更浅）。旧 cleanBgColors 用 HSV 高明度 0.95 + 低饱和，
     * 等于混白八九成，背景死白、取色像没了。灰封面借主题色相做基色，
     * 同样混白比例，不发灰。文字恒深色：顶部混白 45% 后仍够浅可读。
     */
    private int[] cleanBgColors(int dominant) {
        float[] hsv = new float[3];
        Color.colorToHSV(dominant, hsv);
        float hue = hsv[0];
        float sat = hsv[1];
        float value = hsv[2];
        if (sat < 0.14f) {
            float[] themeHsv = new float[3];
            if (theme != null) Color.colorToHSV(theme.primaryColor, themeHsv);
            if (theme != null && themeHsv[1] >= 0.25f) {
                hue = themeHsv[0];
            } else {
                hue = 36f;
            }
            sat = 0.42f;
            value = 0.82f;
        } else {
            sat = Math.min(0.85f, sat * 1.25f + 0.05f);
            value = Math.max(0.48f, Math.min(0.88f, value));
        }
        int base = Color.HSVToColor(new float[]{hue, sat, value});
        int top = mixColor(base, Color.WHITE, 0.45f);
        int bottom = mixColor(base, Color.WHITE, 0.85f);
        return new int[]{top, bottom};
    }

    /**
     * 无封面占位圆（changes18）：渐变圆底 + 专辑/歌名首字。
     * 旧占位是无固有尺寸的 GradientDrawable 椭圆，Glide placeholder/error
     * 时 bounds 撑不起来等于透明，露出标签区黑底就是「大黑窟窿」；
     * 本 Drawable 自带固有尺寸并按 bounds 自绘圆+字，必显示。
     */
    static class CoverPlaceholderDrawable extends Drawable {
        private final String letter;
        private final int[] colors;
        private final int intrinsicSize;
        private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint textPaint = new Paint(Paint.ANTI_ALIAS_FLAG);

        CoverPlaceholderDrawable(String letter, int[] colors, int intrinsicSize) {
            this.letter = letter == null || letter.isEmpty() ? "乐" : letter;
            this.colors = colors;
            this.intrinsicSize = Math.max(1, intrinsicSize);
            textPaint.setColor(0xF2FFFFFF);
            textPaint.setTypeface(Typeface.DEFAULT_BOLD);
            textPaint.setTextAlign(Paint.Align.CENTER);
        }

        @Override
        public void draw(Canvas canvas) {
            Rect bounds = getBounds();
            int size = Math.min(bounds.width(), bounds.height());
            if (size <= 0) size = intrinsicSize;
            float cx = bounds.left + bounds.width() / 2f;
            float cy = bounds.top + bounds.height() / 2f;
            float radius = size / 2f;
            paint.setStyle(Paint.Style.FILL);
            paint.setShader(new LinearGradient(cx - radius, cy - radius,
                    cx + radius, cy + radius, colors[0], colors[1], Shader.TileMode.CLAMP));
            canvas.drawCircle(cx, cy, radius, paint);
            paint.setShader(null);
            textPaint.setTextSize(radius * 0.72f);
            Paint.FontMetrics metrics = textPaint.getFontMetrics();
            float baseline = cy - (metrics.ascent + metrics.descent) / 2f;
            canvas.drawText(letter, cx, baseline, textPaint);
        }

        @Override
        public int getIntrinsicWidth() {
            return intrinsicSize;
        }

        @Override
        public int getIntrinsicHeight() {
            return intrinsicSize;
        }

        @Override
        public void setAlpha(int alpha) {
            paint.setAlpha(alpha);
            textPaint.setAlpha(alpha);
        }

        @Override
        public void setColorFilter(android.graphics.ColorFilter colorFilter) {
            paint.setColorFilter(colorFilter);
            textPaint.setColorFilter(colorFilter);
        }

        @Override
        public int getOpacity() {
            return PixelFormat.TRANSLUCENT;
        }
    }

    /** 两色混合：f=0 全 a，f=1 全 b。 */
    private static int mixColor(int a, int b, float f) {
        int r = (int) (((a >> 16) & 0xFF) * (1 - f) + ((b >> 16) & 0xFF) * f);
        int g = (int) (((a >> 8) & 0xFF) * (1 - f) + ((b >> 8) & 0xFF) * f);
        int bl = (int) ((a & 0xFF) * (1 - f) + (b & 0xFF) * f);
        return Color.rgb(r, g, bl);
    }

    /**
     * 强模糊变换：先缩到约 40px 再盒式模糊，ImageView 放大铺满即成毛玻璃底。
     * 不引第三方 transformations 库；不回收 Glide 传入的原图。
     */
    static class BlurDownscaleTransformation extends BitmapTransformation {
        private static final String ID = "lx.blurDownscale.v1";

        @Override
        protected Bitmap transform(BitmapPool pool, Bitmap toTransform, int outWidth, int outHeight) {
            int srcW = Math.max(1, toTransform.getWidth());
            int srcH = Math.max(1, toTransform.getHeight());
            int w = 40;
            int h = Math.max(1, srcH * w / srcW);
            if (h > 40) {
                h = 40;
                w = Math.max(1, srcW * h / srcH);
            }
            Bitmap scaled = Bitmap.createScaledBitmap(toTransform, w, h, true);
            Bitmap blurred = boxBlur(scaled);
            if (scaled != toTransform && scaled != blurred && !scaled.isRecycled()) {
                scaled.recycle();
            }
            return blurred;
        }

        /** 3x3 盒式模糊两遍（小图上跑，开销可忽略）。 */
        private static Bitmap boxBlur(Bitmap src) {
            int w = src.getWidth();
            int h = src.getHeight();
            if (w < 3 || h < 3) return src;
            int[] pixels = new int[w * h];
            src.getPixels(pixels, 0, w, 0, 0, w, h);
            for (int pass = 0; pass < 2; pass++) {
                int[] out = new int[w * h];
                for (int y = 0; y < h; y++) {
                    for (int x = 0; x < w; x++) {
                        int a = 0, r = 0, g = 0, b = 0, count = 0;
                        for (int dy = -1; dy <= 1; dy++) {
                            int yy = y + dy;
                            if (yy < 0 || yy >= h) continue;
                            for (int dx = -1; dx <= 1; dx++) {
                                int xx = x + dx;
                                if (xx < 0 || xx >= w) continue;
                                int px = pixels[yy * w + xx];
                                a += (px >>> 24) & 0xFF;
                                r += (px >> 16) & 0xFF;
                                g += (px >> 8) & 0xFF;
                                b += px & 0xFF;
                                count++;
                            }
                        }
                        out[y * w + x] = ((a / count) << 24) | ((r / count) << 16)
                                | ((g / count) << 8) | (b / count);
                    }
                }
                pixels = out;
            }
            Bitmap result = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888);
            result.setPixels(pixels, 0, w, 0, 0, w, h);
            return result;
        }

        @Override
        public boolean equals(Object other) {
            return other instanceof BlurDownscaleTransformation;
        }

        @Override
        public int hashCode() {
            return ID.hashCode();
        }

        @Override
        public void updateDiskCacheKey(MessageDigest messageDigest) {
            messageDigest.update(ID.getBytes(StandardCharsets.UTF_8));
        }
    }

    private void loadLyric(LxSong song, String key, final int seq) {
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
                if (seq != songSeq || !key.equals(currentKey)) return; // 已切歌，丢弃迟到歌词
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
        refreshLyricLines();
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
        // 直接按当前播放位置定行：旧版先 -1 显示首行、等 tick 再跳到当前行，
        // 切歌歌词必闪一下；现在渲染即定位，tick 只做后续滚动
        long position = 0;
        try {
            if (player != null) position = player.getPosition();
        } catch (Exception ignored) {
        }
        currentLyricIndex = lyricIndexForPosition(position);
        lyricAdapter.notifyDataSetChanged();
        lyricList.setSelection(Math.max(0, currentLyricIndex));
        refreshLyricLines();
    }

    private int lyricIndexForPosition(long positionMs) {
        int index = -1;
        for (int i = 0; i < lyricLines.size(); i++) {
            if (lyricLines.get(i).timeMs <= positionMs) index = i;
            else break;
        }
        return index;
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

        commentDialog = new RoundedDialogBuilder()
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
                                current ? theme.primaryLightColor(2) : fgSub()),
                        subStart, spannable.length(), Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
                view.setText(spannable);
            }
            view.setTextSize(fontSize);
            view.setLineSpacing(0, 1.3f);
            view.setTextColor(current ? theme.primaryColor : fgSub());
            view.setAlpha(current ? 1f : 0.65f);
            applyFontShadow(view);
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
                setTextIfChanged(durationView, formatMs(duration));
            }
            if (!dragging) setTextIfChanged(positionView, formatMs(position));
            updatePlayButton(player.isPlaying());
            updateLyricHighlight(position);
            refreshTimerIcon();
            refreshFuncRow();
            refreshStatus();
        } catch (Exception ignored) {
        }
    }

    private void updateLyricHighlight(long positionMs) {
        if (lyricLines.isEmpty()) return;
        int index = lyricIndexForPosition(positionMs);
        if (index == currentLyricIndex) return;
        currentLyricIndex = index;
        lyricAdapter.notifyDataSetChanged();
        refreshLyricLines();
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

    // ------------------------------------------------------------------ 黑胶唱片自绘

    /**
     * 中心封面圆形裁切（changes14）：中心方裁再放大 1.22 倍取景，
     * 封面饱满填满中心圆，专辑图自带的白边/留白被裁掉大半，无窟窿无白圈。
     */
    static class CoverCircleCrop extends BitmapTransformation {
        private static final String ID = "lx-cover-circle-crop-v2";
        private static final float ZOOM = 1.22f;

        @Override
        protected Bitmap transform(BitmapPool pool, Bitmap toTransform, int outWidth, int outHeight) {
            int size = Math.min(outWidth, outHeight);
            if (size <= 0) size = Math.min(toTransform.getWidth(), toTransform.getHeight());
            Bitmap result = pool.get(size, size, Bitmap.Config.ARGB_8888);
            result.setHasAlpha(true);
            result.eraseColor(Color.TRANSPARENT);
            Canvas canvas = new Canvas(result);
            Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG | Paint.FILTER_BITMAP_FLAG);
            Path clip = new Path();
            clip.addCircle(size / 2f, size / 2f, size / 2f, Path.Direction.CW);
            canvas.clipPath(clip);
            int srcSide = (int) (Math.min(toTransform.getWidth(), toTransform.getHeight()) / ZOOM);
            if (srcSide <= 0) srcSide = Math.min(toTransform.getWidth(), toTransform.getHeight());
            int left = (toTransform.getWidth() - srcSide) / 2;
            int top = (toTransform.getHeight() - srcSide) / 2;
            canvas.drawBitmap(toTransform,
                    new android.graphics.Rect(left, top, left + srcSide, top + srcSide),
                    new RectF(0, 0, size, size), paint);
            return result;
        }

        @Override
        public boolean equals(Object o) {
            return o instanceof CoverCircleCrop;
        }

        @Override
        public int hashCode() {
            return ID.hashCode();
        }

        @Override
        public void updateDiskCacheKey(MessageDigest messageDigest) {
            messageDigest.update(ID.getBytes(StandardCharsets.UTF_8));
        }
    }

    /**
     * 唱片盘面（changes15 专业重绘+质感再修）：深黑径向渐变盘体（中心
     * #2a2a2e、边缘近纯黑 #0a0a0c）、细淡沟槽只留隐约纹理、曲目分隔带、
     * 外缘细描边+内侧微光。质感靠明暗层次，不靠彩色边框、不靠密纹洗灰。
     * 随 vinylDisc 旋转，硬件层缓存整盘只画一次。
     */
    static class VinylDiscView extends View {
        private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);

        VinylDiscView(Context context) {
            super(context);
        }

        @Override
        protected void onDraw(Canvas canvas) {
            super.onDraw(canvas);
            // changes20 根治盘面变银灰：复用 Paint 必须每帧 reset。
            // 旧版上一帧末尾 setColor(0x08FFFFFF) 把 alpha 留在 8/255，
            // 下一帧径向渐变填充带着这个 alpha 画，盘体近乎透明、
            // 只剩沟槽线透出背景渐变，整盘银灰且回不去；首帧 alpha
            // 默认 255 所以初看是深黑，切换歌词行数改尺寸触发重绘即中招。
            paint.reset();
            paint.setFlags(Paint.ANTI_ALIAS_FLAG);
            float cx = getWidth() / 2f;
            float cy = getHeight() / 2f;
            float radius = Math.min(cx, cy);
            if (radius <= 0) return;
            float density = getResources().getDisplayMetrics().density;
            // 盘体：中心略亮、边缘沉黑的径向渐变，避免一块死黑
            paint.setStyle(Paint.Style.FILL);
            paint.setAlpha(255);
            // 深黑压实（changes18）：中心也压到近黑，旧版中心 #2a2a2e +
            // 宽光泽弧叠加在真机上整盘泛银灰像光盘
            paint.setShader(new RadialGradient(cx, cy, radius,
                    new int[]{Color.rgb(23, 23, 26), Color.rgb(13, 13, 15),
                            Color.rgb(8, 8, 9), Color.rgb(5, 5, 6)},
                    new float[]{0f, 0.45f, 0.82f, 1f}, Shader.TileMode.CLAMP));
            canvas.drawCircle(cx, cy, radius, paint);
            paint.setShader(null);
            // 标签区底（封面圆之下）：比沟槽区略亮，封面边缘过渡不生硬
            paint.setColor(Color.rgb(14, 14, 16));
            canvas.drawCircle(cx, cy, radius * 0.485f, paint);
            // 细淡沟槽环：密度与透明度大幅降低，只留隐约纹理不洗灰盘面，
            // 明暗交替、越靠外越淡（旧版 46 道白环是盘面发灰主因）
            paint.setStyle(Paint.Style.STROKE);
            int grooves = 28;
            for (int i = 0; i < grooves; i++) {
                float t = i / (float) (grooves - 1);
                float r = radius * (0.505f + t * 0.465f);
                paint.setStrokeWidth(Math.max(0.7f, density * 0.45f));
                int alpha = (int) (6 - t * 3);
                paint.setColor(i % 2 == 0
                        ? Color.argb(alpha, 255, 255, 255)
                        : Color.argb(36, 0, 0, 0));
                canvas.drawCircle(cx, cy, r, paint);
            }
            // 曲目分隔带：几道宽而暗的环，像真唱片分曲留白
            paint.setStrokeCap(Paint.Cap.BUTT);
            float[] bands = {0.63f, 0.74f, 0.85f, 0.93f};
            for (float band : bands) {
                paint.setColor(0x40000000);
                paint.setStrokeWidth(density * 3.2f);
                canvas.drawCircle(cx, cy, radius * band, paint);
                paint.setColor(0x05FFFFFF);
                paint.setStrokeWidth(Math.max(0.8f, density * 0.6f));
                canvas.drawCircle(cx, cy, radius * band + density * 2.6f, paint);
            }
            // 外缘：细描边收口（无金边）+ 内侧一圈极淡高光，圆盘边界规范完整
            paint.setColor(0xFF101013);
            paint.setStrokeWidth(Math.max(1.2f, density * 1.1f));
            canvas.drawCircle(cx, cy, radius - paint.getStrokeWidth() / 2f, paint);
            paint.setColor(0x0DFFFFFF);
            paint.setStrokeWidth(Math.max(0.8f, density * 0.7f));
            canvas.drawCircle(cx, cy, radius - density * 2.2f, paint);
            // 顶部受光弧：固定在盘面坐标系里随盘转的微光（光泽层另有固定光源）
            paint.setColor(0x08FFFFFF);
            paint.setStrokeCap(Paint.Cap.ROUND);
            paint.setStrokeWidth(density * 1.2f);
            RectF rim = new RectF(cx - radius * 0.965f, cy - radius * 0.965f,
                    cx + radius * 0.965f, cy + radius * 0.965f);
            canvas.drawArc(rim, -155, 64, false, paint);
        }
    }

    /** 盘面光泽（不随盘转，光源固定）：两道宽而极淡的柔光弧，软件层绘制保柔和。 */
    static class VinylGlossView extends View {
        private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);

        VinylGlossView(Context context) {
            super(context);
            setClickable(false);
        }

        @Override
        protected void onDraw(Canvas canvas) {
            super.onDraw(canvas);
            // 复用 Paint 每帧 reset，防 alpha/样式残留污染下一帧（见 VinylDiscView）
            paint.reset();
            paint.setFlags(Paint.ANTI_ALIAS_FLAG);
            float cx = getWidth() / 2f;
            float cy = getHeight() / 2f;
            float radius = Math.min(cx, cy);
            if (radius <= 0) return;
            paint.setStyle(Paint.Style.STROKE);
            paint.setStrokeCap(Paint.Cap.ROUND);
            // 主柔光：左上到右下对角两弧，多层叠加由宽淡到窄亮
            // 光泽大幅压暗收窄（changes18）：旧版三层宽弧 alpha 叠到约
            // 14% 白，整盘像银灰光盘；现在叠满也只有约 5%，只留一点光感
            float[][] layers = {
                    {0.80f, 0.10f, 0x02FFFFFF},
                    {0.80f, 0.06f, 0x03FFFFFF},
                    {0.80f, 0.03f, 0x05FFFFFF},
                    {0.64f, 0.07f, 0x02FFFFFF},
                    {0.64f, 0.035f, 0x03FFFFFF},
            };
            for (float[] layer : layers) {
                float r = radius * layer[0];
                paint.setStrokeWidth(radius * layer[1]);
                paint.setColor((int) layer[2]);
                RectF arc = new RectF(cx - r, cy - r, cx + r, cy + r);
                canvas.drawArc(arc, -168, 58, false, paint);
                canvas.drawArc(arc, 12, 58, false, paint);
            }
        }
    }

    /**
     * 唱针（changes15 精致版）：分层转轴底座+圆柱配重+渐细金属臂+唱头/针尖。
     * 整 View 以转轴为 pivot 旋转，播放 0° 针尖落在沟槽区，暂停 -30° 抬起。
     */
    static class TonearmView extends View {
        private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);

        TonearmView(Context context) {
            super(context);
            setClickable(false);
        }

        @Override
        protected void onSizeChanged(int w, int h, int oldw, int oldh) {
            super.onSizeChanged(w, h, oldw, oldh);
            setPivotX(w * 0.78f);
            setPivotY(h * 0.20f);
        }

        @Override
        protected void onDraw(Canvas canvas) {
            super.onDraw(canvas);
            // 复用 Paint 每帧 reset，防 alpha/样式残留污染下一帧（见 VinylDiscView）
            paint.reset();
            paint.setFlags(Paint.ANTI_ALIAS_FLAG);
            float w = getWidth();
            float h = getHeight();
            if (w <= 0 || h <= 0) return;
            float pivotX = w * 0.78f;
            float pivotY = h * 0.20f;
            float needleX = w * 0.46f;
            float needleY = h * 0.56f;
            float density = getResources().getDisplayMetrics().density;
            float dx = needleX - pivotX;
            float dy = needleY - pivotY;
            float len = (float) Math.hypot(dx, dy);
            float ux = dx / len;
            float uy = dy / len;

            // 落影：整臂先以半透明黑偏移画一遍，唱针像浮在盘面上方
            paint.setStyle(Paint.Style.STROKE);
            paint.setStrokeCap(Paint.Cap.ROUND);
            paint.setColor(0x40000000);
            paint.setStrokeWidth(Math.max(3.5f, density * 3.5f));
            canvas.drawLine(pivotX + density * 1.2f, pivotY + density * 2.2f,
                    needleX + density * 1.2f, needleY + density * 2.2f, paint);

            // 配重：转轴另一侧短臂+圆柱锤（分段明暗像金属圆柱）
            float weightX = pivotX - ux * len * 0.30f;
            float weightY = pivotY - uy * len * 0.30f;
            paint.setColor(Color.rgb(105, 105, 110));
            paint.setStrokeWidth(Math.max(3f, density * 3f));
            canvas.drawLine(pivotX, pivotY, weightX, weightY, paint);
            float weightR = w * 0.062f;
            paint.setStyle(Paint.Style.FILL);
            paint.setColor(Color.rgb(34, 34, 37));
            canvas.drawCircle(weightX, weightY, weightR, paint);
            paint.setStyle(Paint.Style.STROKE);
            paint.setColor(Color.rgb(120, 120, 126));
            paint.setStrokeWidth(Math.max(1.2f, density * 1.1f));
            canvas.drawCircle(weightX, weightY, weightR, paint);
            paint.setColor(0x66FFFFFF);
            paint.setStrokeWidth(Math.max(1f, density * 0.9f));
            RectF weightArc = new RectF(weightX - weightR * 0.82f, weightY - weightR * 0.82f,
                    weightX + weightR * 0.82f, weightY + weightR * 0.82f);
            canvas.drawArc(weightArc, -160, 90, false, paint);

            // 唱臂：三段渐细金属杆（根部粗、针端细），上缘一道高光线
            float[] segT = {0f, 0.45f, 0.8f, 1f};
            float[] segW = {3.6f, 2.9f, 2.3f};
            for (int i = 0; i < 3; i++) {
                paint.setColor(Color.rgb(196, 198, 204));
                paint.setStrokeWidth(Math.max(2.2f, density * segW[i]));
                canvas.drawLine(pivotX + dx * segT[i], pivotY + dy * segT[i],
                        pivotX + dx * segT[i + 1], pivotY + dy * segT[i + 1], paint);
            }
            paint.setColor(0xB3FFFFFF);
            paint.setStrokeWidth(Math.max(1f, density * 0.9f));
            float perpX = -uy * density * 0.9f;
            float perpY = ux * density * 0.9f;
            canvas.drawLine(pivotX + perpX, pivotY + perpY,
                    needleX + perpX, needleY + perpY, paint);

            // 唱头：沿臂向的圆角长方体+下探针杆+针尖亮点
            float angle = (float) Math.toDegrees(Math.atan2(dy, dx));
            canvas.save();
            canvas.translate(needleX, needleY);
            canvas.rotate(angle);
            float headW = w * 0.17f;
            float headH = h * 0.052f;
            paint.setStyle(Paint.Style.FILL);
            paint.setColor(Color.rgb(26, 26, 29));
            canvas.drawRoundRect(new RectF(-headW * 0.28f, -headH / 2f,
                    headW * 0.72f, headH / 2f), headH * 0.42f, headH * 0.42f, paint);
            paint.setColor(0x40FFFFFF);
            canvas.drawRoundRect(new RectF(-headW * 0.28f, -headH / 2f,
                    headW * 0.72f, -headH * 0.08f), headH * 0.42f, headH * 0.42f, paint);
            paint.setStyle(Paint.Style.STROKE);
            paint.setColor(Color.rgb(150, 150, 156));
            paint.setStrokeWidth(Math.max(1.4f, density * 1.3f));
            canvas.drawLine(headW * 0.52f, headH * 0.3f, headW * 0.62f, headH * 0.95f, paint);
            canvas.restore();
            paint.setStyle(Paint.Style.FILL);
            paint.setColor(Color.rgb(240, 240, 244));
            canvas.drawCircle(needleX + ux * w * 0.10f, needleY + uy * w * 0.10f + density * 1.6f,
                    Math.max(1.8f, density * 1.7f), paint);

            // 转轴底座：三层同心（外圈深色座+金属环+中心轴帽），比例像真唱机
            paint.setColor(Color.rgb(30, 30, 33));
            canvas.drawCircle(pivotX, pivotY, w * 0.115f, paint);
            paint.setStyle(Paint.Style.STROKE);
            paint.setColor(Color.rgb(112, 112, 118));
            paint.setStrokeWidth(Math.max(1.4f, density * 1.3f));
            canvas.drawCircle(pivotX, pivotY, w * 0.115f, paint);
            paint.setStyle(Paint.Style.FILL);
            paint.setColor(Color.rgb(52, 52, 56));
            canvas.drawCircle(pivotX, pivotY, w * 0.082f, paint);
            paint.setStyle(Paint.Style.STROKE);
            paint.setColor(0x59FFFFFF);
            paint.setStrokeWidth(Math.max(1f, density * 0.9f));
            RectF baseArc = new RectF(pivotX - w * 0.082f, pivotY - w * 0.082f,
                    pivotX + w * 0.082f, pivotY + w * 0.082f);
            canvas.drawArc(baseArc, -170, 100, false, paint);
            paint.setStyle(Paint.Style.FILL);
            paint.setColor(Color.rgb(176, 178, 184));
            canvas.drawCircle(pivotX, pivotY, w * 0.040f, paint);
            paint.setColor(Color.rgb(84, 84, 90));
            canvas.drawCircle(pivotX, pivotY, w * 0.018f, paint);
        }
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
                case "queue":
                    stroke(1.8f);
                    line(c, 10, 6, 20, 6);
                    line(c, 10, 12, 20, 12);
                    line(c, 10, 18, 20, 18);
                    fill();
                    Path queuePlay = new Path();
                    queuePlay.moveTo(3.5f, 4.5f);
                    queuePlay.lineTo(8, 7.5f);
                    queuePlay.lineTo(3.5f, 10.5f);
                    queuePlay.close();
                    c.drawPath(queuePlay, paint);
                    c.drawCircle(5.5f, 12, 1.3f, paint);
                    c.drawCircle(5.5f, 18, 1.3f, paint);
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
