package com.cfty.tv.lx;

import android.app.Activity;
import android.app.Dialog;
import android.content.ClipData;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.content.res.ColorStateList;
import android.database.Cursor;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Outline;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.RectF;
import android.graphics.drawable.Drawable;
import android.graphics.Typeface;
import android.graphics.drawable.ColorDrawable;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.StateListDrawable;
import android.graphics.RenderEffect;
import android.graphics.Shader;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.provider.OpenableColumns;
import android.text.Editable;
import android.text.InputType;
import android.text.TextUtils;
import android.text.TextWatcher;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewGroup;
import android.view.ViewOutlineProvider;
import android.view.Window;
import android.view.WindowManager;
import android.view.inputmethod.EditorInfo;
import android.widget.AbsListView;
import android.widget.BaseAdapter;
import android.widget.Button;
import android.widget.CheckBox;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.HorizontalScrollView;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ListView;
import android.widget.ProgressBar;
import android.widget.SeekBar;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import androidx.activity.OnBackPressedCallback;
import androidx.appcompat.app.AlertDialog;
import androidx.appcompat.app.AppCompatActivity;

import com.bumptech.glide.Glide;
import com.bumptech.glide.load.engine.DiskCacheStrategy;
import com.bumptech.glide.load.resource.bitmap.RoundedCorners;
import com.bumptech.glide.request.RequestOptions;
import com.bumptech.glide.request.target.CustomTarget;
import com.bumptech.glide.request.transition.Transition;
import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Date;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 落雪音乐主页（天扬影视音乐模块，独立包 com.cfty.tv.lx）。
 * 官方 lx-music-mobile 结构复刻：顶部标题+搜索，底部导航三页签（歌单 / 排行榜 / 我的），
 * 搜索为顶部搜索栏提交后打开的非页签结果页，green 主题 c-primary rgb(77,175,124)。
 * 界面全部程序化构建，不依赖壳子资源，避免与上游资源冲突。
 * 数据层走并行开发的 LxApi / LxScriptEngine / LxPlayer / LxStore。
 *
 * 第九刀 A 界面精修（尺寸对照官方 lx-music-mobile v1.9.4 源码，见 changes9_notes_A.md）：
 * 顶栏 42dp（HEADER_HEIGHT）、搜索栏 38dp / 输入框高 32~36dp 圆角 4、
 * 平台/分类/排序为横向滚动下划线 tab（SourceSelector/SortTab/SearchTypeSelector 形态，
 * 字号 15、横向内边距 14~15、下划线 1.4dp，绝不挤压竖排）、
 * 歌曲行 54dp（LIST_ITEM_HEIGHT，序号宽 38、标题 15、副标题 11、时长 12、徽标 9）、
 * 歌单封面圆角 4 + 来源角标 9、标签按钮圆角 4 字号 13 内边距 12/8（TagGroup）、
 * 迷你播放栏封面 46dp 圆角 2~4 / 控制钮 46dp 图标 24（PlayerBar）、
 * 分割线 0.4~1px（BorderWidths.normal）、正文字号 15（Text 默认）。
 *
 * 第十刀 A 进落雪延迟优化：首帧只建骨架（顶栏/搜索栏/迷你栏/底栏）+ 当前页签，
 * 其余三页与详情页先放占位容器、首次切到/打开时 ensurePage/ensureDetailPage 懒建替换；
 * 脚本引擎与 WebDAV 构造、音源计数（读 sources.json）、恢复上次队列、桌面歌词恢复、
 * 启动打开播放页、坚果云自动同步全部延后到首帧后后台线程（startDeferredInit），
 * 引擎未就绪时的取链/导入请求排队、就绪后依次执行不丢。主题色首帧必需，
 * 保留主线程轻量读：theme.current() 一次读 settings 派生全部颜色并缓存，
 * 构建期 primary()/mainBg()/onPrimary() 不再逐次重读 settings.json。
 * 另接入下载目录（LxDownload 新 API）：「我的」新增下载目录分区（当前目录显示/
 * 选择目录/所有文件访问授权），备份与列表导出直写下载目录、无权限回退 SAF。
 */
public class LxActivity extends AppCompatActivity {

    // 当前主题色（LxTheme 16 主题，默认官方 green rgb(77,175,124)）。
    // 非 final：onCreate/切主题时由 applyThemeColors() 按 LxTheme.primaryColor() 等动态赋值，
    // LxPlayActivity 读的 LxActivity.PRIMARY / PRIMARY_DARK / TEXT_* 随之跟随当前主题。
    static int PRIMARY = Color.rgb(77, 175, 124);
    static int PRIMARY_DARK = Color.rgb(62, 142, 101);
    static int TEXT_MAIN = Color.rgb(51, 51, 51);
    static int TEXT_SUB = Color.rgb(153, 153, 153);
    static int DIVIDER = Color.rgb(238, 238, 238);
    static int CHIP_BG = Color.rgb(240, 240, 240);

    static final String[] SOURCES = {"kw", "kg", "tx", "wy", "mg"};
    static final String[] SOURCE_NAMES = {"酷我", "酷狗", "QQ", "网易", "咪咕"};
    static final String[] QUALITIES = {"128k", "320k", "flac", "flac24bit"};
    static final String[] QUALITY_NAMES = {"128k", "320k", "FLAC", "FLAC 24bit"};

    private static final int REQ_SCRIPT_FILE = 1001;
    private static final int REQ_BACKUP_EXPORT = 1002;
    private static final int REQ_BACKUP_IMPORT = 1003;
    private static final int REQ_SAF_TREE = 1006;
    private static final int REQ_LOCAL_TREE = 1007;
    private static final int PAGE_LIMIT = 30;

    // engine/webDav 延后到首帧后后台初始化（startDeferredInit），就绪前为 null，
    // 所有使用点必须走排队/守卫（requestMusicUrlQueued/withEngine/ensureWebDav），禁止直接解引用。
    private volatile LxScriptEngine engine;
    private LxStore store;
    private LxTheme theme;
    private volatile LxWebDav webDav;
    /** 引擎/WebDAV 初始化与待办队列的互斥锁（取链可能从播放器线程进来）。 */
    private final Object initLock = new Object();
    /** 引擎未就绪时排队的取链请求，就绪后在初始化线程依次派发。 */
    private final List<Runnable> pendingUrlTasks = new ArrayList<>();
    /** 引擎未就绪时排队的界面操作（导入音源/打开源管理等），就绪后回主线程执行。 */
    private final List<Runnable> pendingEngineTasks = new ArrayList<>();
    /** 已导入音源个数（后台读 sources.json 统计，-1=尚未统计完）。 */
    private volatile int scriptCount = -1;
    /** 后台初始化是否已跑完（引擎构造失败时排队请求直接报错，不无限重排）。 */
    private volatile boolean engineInitDone = false;
    /** 「我的」页音源列表因引擎未就绪暂显占位，引擎就绪后需补刷新。 */
    private boolean apiListPendingEngine = false;
    // 主题色缓存：applyThemeColors 一次算齐，构建期取色不再逐次重读 settings.json；
    // 切主题/同步改主题都走 recreate()，缓存随新实例重算，不会过期。
    private int cachedPrimary = PRIMARY;
    private int cachedPrimaryDark = PRIMARY_DARK;
    private int cachedMainBg = Color.WHITE;
    private int cachedOnPrimary = Color.WHITE;
    private boolean themeColorsCached = false;
    private final Handler mainHandler = new Handler(Looper.getMainLooper());
    private boolean updatingSettings = false;
    private boolean showAlbumName = false;
    private boolean showInterval = true;
    private boolean pendingDesktopLyric = false;

    private FrameLayout content;
    private View searchRow;
    private View bottomNav;
    private final List<LinearLayout> tabViews = new ArrayList<>();
    private final List<ImageView> tabIconViews = new ArrayList<>();
    private final List<TextView> tabLabelViews = new ArrayList<>();
    private View[] pages;
    /** 当前底栏页签（1=天扬爱听 2=排行榜 3=我的歌单 4=我的；0=搜索结果页，非页签）。 */
    private int currentTab = 1;
    /** 搜索结果页是否打开（盖在当前页签上，返回键先回页签）。
     *  打开详情时不清除：详情盖在搜索页上，关详情即回搜索结果。 */
    private boolean searchOpen = false;
    /** 当前详情是否从搜索结果打开（关详情时确保搜索页仍在最上层）。 */
    private boolean detailFromSearch = false;
    /** 字体阴影已下线（changes25）：恒 false、不再读 theme.fontShadow，
     *  旧存值开着也关不掉的问题由此根除。主页动态背景同理已去掉。 */
    private final boolean fontShadow = false;
    private FrameLayout rootFrame;

    // 封面补查（歌曲行 img 为空时 pic() 逐首补、榜单无图时 boardPic() 补）：
    // 只由可视行 getView 触发，固定小线程池限流；结果（含失败空串）按 key 缓存，
    // 成功回填 song.img / playlist.img，失败不重试，避免滚动请求风暴与刷屏。
    private final ExecutorService songPicExecutor = Executors.newFixedThreadPool(3, r -> {
        Thread t = new Thread(r, "lx-song-pic");
        t.setDaemon(true);
        return t;
    });
    private final ExecutorService boardPicExecutor = Executors.newFixedThreadPool(2, r -> {
        Thread t = new Thread(r, "lx-board-pic");
        t.setDaemon(true);
        return t;
    });
    private final Map<String, String> songPicCache =
            Collections.synchronizedMap(new HashMap<>());
    private final Set<String> songPicInFlight =
            Collections.synchronizedSet(new HashSet<>());
    private final Map<String, String> boardPicCache =
            Collections.synchronizedMap(new HashMap<>());
    private final Set<String> boardPicInFlight =
            Collections.synchronizedSet(new HashSet<>());
    // 封面补查等待者：同一首歌同时出现在歌曲行+迷你栏（或两行）时，后到者不能
    // 因 inFlight 直接放弃（旧逻辑只有第一个 ImageView 收到回调，其余永远占位），
    // 统一登记等待，补查完成按 tag 校验后逐个回填，防错图。
    private static class PicWaiter {
        final java.lang.ref.WeakReference<ImageView> view;
        final int radiusDp;
        PicWaiter(ImageView view, int radiusDp) {
            this.view = new java.lang.ref.WeakReference<>(view);
            this.radiusDp = radiusDp;
        }
    }
    private final Map<String, List<PicWaiter>> songPicWaiters =
            Collections.synchronizedMap(new HashMap<>());
    private final Map<String, List<PicWaiter>> boardPicWaiters =
            Collections.synchronizedMap(new HashMap<>());
    // 补查失败不永久缓存空串（旧逻辑失败一次整会话不再重试，酷我等封面整片空）：
    // 只记失败时刻，15 秒内不重发防滚动风暴，过期后可视行/迷你栏再触发重试。
    private final Map<String, Long> songPicFailAt =
            Collections.synchronizedMap(new HashMap<>());
    private final Map<String, Long> boardPicFailAt =
            Collections.synchronizedMap(new HashMap<>());
    private static final long PIC_RETRY_MS = 15000L;
    /** 五页是否已真建（false 时 pages[i] 是占位容器，首次切到/打开搜索才构建替换）。 */
    private final boolean[] pageBuilt = new boolean[5];
    private View detailPlaceholder;
    private boolean detailBuilt = false;

    // 迷你播放栏（官方 PlayerBar：封面 46 + 歌名/歌手 + 播放/下一首 + 细进度条）
    private View miniPlayer;
    private ImageView miniGlassBg;
    private ImageView miniCover;
    private TextView miniTitle;
    private TextView miniSub;
    private ImageView miniPlayBtn;
    private FrameLayout miniProgressTrack;
    private View miniProgressFill;
    private String miniSongKey = "";
    private String miniCoverUrl = null;
    private Boolean miniPlaying;
    private final Runnable miniTick = new Runnable() {
        @Override
        public void run() {
            if (!alive()) return;
            refreshMiniPlayer();
            mainHandler.postDelayed(this, 500);
        }
    };
    private final LxPlayer.Listener miniPlayerListener = new LxPlayer.Listener() {
        @Override public void onSongChanged(LxSong song, int index) {
            ui(() -> refreshMiniPlayer());
        }
        @Override public void onPlayState(boolean playing) { ui(() -> refreshMiniPlayer()); }
        @Override public void onError(String message) { ui(() -> refreshMiniPlayer()); }
        @Override public void onCompletion(LxSong song) { ui(() -> refreshMiniPlayer()); }
    };

    // 搜索页
    private EditText searchInput;
    private TextView searchClearBtn;
    private String searchSource = "kw";
    private String keyword = "";
    private int searchPage = 1;
    private final List<LxSong> searchSongs = new ArrayList<>();
    private SongAdapter searchAdapter;
    private TextView searchStatus;
    private TextView searchPlayAllBtn;
    /** 搜索框是否被用户真点过：区分启动自动获焦，避免一进落雪就弹热搜页。 */
    private boolean searchInputTouched = false;
    private LoadFooter searchFooter;
    private boolean searchLoading = false;
    private boolean searchHasMore = false;
    private boolean searchLoadFailed = false;
    private int searchSeq = 0;
    private long searchRetryAfter = 0L;
    private TextView searchSourceBtn; // 平台下拉钮（搜索页，与歌单/排行榜一致）
    private LinearLayout searchKindChips;
    private String searchKind = "song"; // song / album / singer / playlist
    private ListView searchList;
    private final List<LxApi.Album> searchAlbums = new ArrayList<>();
    private final List<LxPlaylist> searchAlbumRows = new ArrayList<>();
    private PlaylistAdapter searchAlbumAdapter;
    private final List<LxApi.Singer> searchSingers = new ArrayList<>();
    private final List<LxPlaylist> searchSingerRows = new ArrayList<>();
    private PlaylistAdapter searchSingerAdapter;
    private final List<LxPlaylist> searchPlaylists = new ArrayList<>();
    private PlaylistAdapter searchPlaylistAdapter;
    private LinearLayout suggestBox;
    private ScrollView suggestScroll;
    private boolean suppressTip = false;
    private String hotCacheSource = "";
    private List<String> hotCacheWords;
    private String hotLoadingSource = "";
    private int tipSeq = 0;
    private Runnable tipRunnable;

    // 歌单页（分类筛选：排序 sortId + 标签 tagId，官方 SongList HeaderBar 形态）
    private String playlistSource = "kw";
    private int playlistPage = 1;
    private final List<LxPlaylist> playlists = new ArrayList<>();
    private PlaylistAdapter playlistAdapter;
    private TextView playlistStatus;
    private ListView playlistList;
    private LoadFooter playlistFooter;
    private boolean playlistLoading = false;
    private boolean playlistHasMore = false;
    private boolean playlistLoadFailed = false;
    private int playlistSeq = 0;
    private long playlistRetryAfter = 0L;
    private TextView playlistSourceBtn; // 平台下拉钮（筛选栏最左）
    private boolean playlistLoaded = false;
    private String playlistSortId = defaultSortId("kw");
    private String playlistTagId = "";
    private String playlistTagName = "默认";
    private LinearLayout playlistSortChips;
    private TextView playlistTagBtn;
    private String playlistTagsSource = "";
    private List<PlaylistTagGroup> playlistTagGroups;
    private boolean playlistTagsLoading = false;

    /** 歌单标签分组（官方 TagInfo.tags[]：{name, list:[{id,name,parent_id,parent_name,source}]}）。 */
    private static class PlaylistTagGroup {
        String name = "";
        final List<String[]> tags = new ArrayList<>(); // 每项 {id, name}
    }

    // 排行榜页
    private String boardSource = "kw";
    private final List<LxPlaylist> boards = new ArrayList<>();
    private PlaylistAdapter boardAdapter;
    private TextView boardStatus;
    private int boardSeq = 0;
    private TextView boardSourceBtn; // 平台下拉钮（紧凑栏左侧）
    private boolean boardLoaded = false;

    // 详情页（歌单详情 / 榜单详情 / 我的收藏共用）
    private LinearLayout detailPage;
    private TextView detailTitle;
    private final List<LxSong> detailSongs = new ArrayList<>();
    private SongAdapter detailAdapter;
    private TextView detailStatus;
    private ListView detailList;
    private LoadFooter detailFooter;
    private boolean detailLoading = false;
    private boolean detailHasMore = false;
    private boolean detailLoadFailed = false;
    private int detailSeq = 0;
    private long detailRetryAfter = 0L;
    private String detailKind = ""; // playlist / board / favorite / album / singer / download / local / dislike / userlist
    private String detailSource = "";
    private String detailId = "";
    private int detailPageNo = 1;
    private LxApi.Singer detailSinger;
    private List<LxDownload.Item> downloadItems = new ArrayList<>();
    private TextView detailPlayAllBtn;
    private TextView detailBatchBtn;
    private LinearLayout detailLocalRow;
    private TextView detailLocalDirBtn;
    private TextView detailLocalDirInfo;
    private TextView detailLocalDirClear;
    private LinearLayout detailMultiBar;
    private TextView detailMultiDeleteBtn;
    /** 已下载批量删除多选模式（仅 download 详情；切页/关详情/返回先退出，防串页）。 */
    private boolean downloadMultiSelect = false;
    /** 多选勾中的下载项 id（LxDownload.Item.id，与 downloadItems/detailSongs 下标对应）。 */
    private final Set<String> downloadSelectedIds = new HashSet<>();

    // 我的页（官方设置）
    private LinearLayout headerBar; // 顶栏行（仅返回桌面/退出应用，两钮都关时整行隐藏）
    private Button headerBackBtn;
    private Button headerExitBtn;
    private LinearLayout myPageRoot;
    private LinearLayout myListsBox;
    private TextView favoriteCount;
    private TextView downloadCount;
    private TextView dislikeCount;
    private ViewGroup themeGrid;
    private LinearLayout apiSourceList;
    private EditText cacheSizeInput;
    private TextView sleepStatus;
    private EditText davUrlInput;
    private EditText davUserInput;
    private EditText davPassInput;
    private TextView syncAddressText;
    private TextView davStatus;
    private TextView cacheSizeText;
    private TextView downloadDirText;
    private Button downloadSafClearBtn;
    private TextView downloadAuthHint;
    private Button downloadAuthBtn;
    private TextView dislikeRuleCountText;
    private TextView versionText;
    private final List<Runnable> settingRefreshers = new ArrayList<>();
    private final Runnable sleepTick = new Runnable() {
        @Override
        public void run() {
            if (!alive()) return;
            refreshSleepStatus();
        }
    };

    private ProgressBar progress;
    /** 已预加载封面 key（url|圆角|尺寸档），防滚动中重复 preload；过大时清空重记。 */
    private final Set<String> coverPreloaded =
            Collections.synchronizedSet(new HashSet<>());
    /** 封面占位图原型缓存（圆角|底色|深浅 -> 原型，取用时 ConstantState 派生新实例）。 */
    private final Map<String, CoverPlaceholderDrawable> coverPlaceholderCache = new HashMap<>();

    public static void start(Activity activity) {
        activity.startActivity(new Intent(activity, LxActivity.class));
    }

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        // 首帧必需的轻量读保留主线程：store/theme 构造只是建目录/存引用，
        // 字体倍率与列表开关决定首帧字号与行样式，主题色决定顶栏/状态栏颜色，
        // settings.json 是小文件且 OS 有页缓存，这几读的代价远小于整页构建。
        // 重活（其余三页构建、引擎/WebDAV 构造、读 sources.json 数音源、
        // 恢复队列、自动同步）全部挪到首帧后的 startDeferredInit。
        store = new LxStore(this);
        theme = new LxTheme(this);
        // changes25：字体大小/字体阴影设置已删，字号恒标准倍率、阴影恒关，
        // 旧存值（fontSize/theme.fontShadow/theme.dynamicBg）一律不再读取。
        showAlbumName = store.getSettingBoolean("list.isShowAlbumName", false);
        showInterval = store.getSettingBoolean("list.isShowInterval", true);
        applyThemeColors();
        // 取链：先短路本地（已下载文件 / source=local 的本地音乐直接播文件，
        // 队列切歌也走这里，免音源脚本取链），否则走音源脚本；
        // 引擎尚在后台初始化时请求进 pendingUrlTasks 排队，就绪后派发不丢。
        LxPlayer.get(this).setUrlProvider((song, callback) -> {
            String local = null;
            try {
                local = LxDownload.localPathFor(getApplicationContext(), song);
            } catch (Exception ignored) {
            }
            if (local != null && !local.isEmpty()) {
                callback.onUrl(local);
                return;
            }
            if (song != null && "local".equals(song.source)) {
                String path = safe(song.songmid);
                if (path.startsWith("/")) callback.onUrl(path);
                else callback.onError("本地文件不可用（无可直放路径）");
                return;
            }
            requestMusicUrlQueued(song, quality(store), new LxScriptEngine.Callback() {
                @Override public void onResult(String url) { callback.onUrl(url); }
                @Override public void onError(String message) { callback.onError(message); }
            });
        });
        LxPlayer.get(this).setSleepTimerListener(() -> ui(() -> {
            store.putSetting("player.timeoutExit", "");
            toast("定时关闭已到时，已暂停播放");
            refreshSleepStatus();
        }));
        int tab = savedInstanceState == null ? 1 : savedInstanceState.getInt("tab", 1);
        currentTab = tab >= 1 && tab < 5 ? tab : 1; // 旧版存的 0（搜索页签）回默认天扬爱听
        if (savedInstanceState != null) {
            searchOpen = savedInstanceState.getBoolean("searchOpen", false);
            keyword = savedInstanceState.getString("keyword", "");
        }
        // 注意：此处绝不能再 setStatusBarColor(primary())——changes17 的
        // applyThemeColors 已把状态栏设为页面底色，旧代码紧接着用标志红覆盖，
        // 真机顶部整条大红即由此而来（顶栏本体当时已是近白，红的是状态栏带）。
        // 骨架 + 当前页签（默认歌单）；其余页与详情页占位，首次切到/打开搜索再建
        setContentView(buildUi());
        // 返回键分级走 OnBackPressedDispatcher：新系统预测性返回/手势返回
        // 不再回调 onBackPressed，只覆盖 onBackPressed 时真机按返回直接退出。
        // 弹层 Dialog 是独立窗口，系统先关弹层、不到这里；其余分级见 handleBackPressed。
        getOnBackPressedDispatcher().addCallback(this, new OnBackPressedCallback(true) {
            @Override
            public void handleOnBackPressed() {
                handleBackPressed();
            }
        });
        if (savedInstanceState != null && searchInput != null) {
            String text = savedInstanceState.getString("searchText", "");
            if (text != null && !text.isEmpty()) {
                suppressTip = true;
                searchInput.setText(text);
                suppressTip = false;
            }
        }
        applyFontShadowToTree(rootFrame);
        // 迷你播放栏：addListener 不占主监听（播放页 setListener 不受影响），onDestroy 注销
        LxPlayer.get(this).addListener(miniPlayerListener);
        refreshMiniPlayer();
        if (searchOpen) openSearchPage();
        else showTab(currentTab);
        // 首帧画出后再启动后台初始化，避免与进场动画/首帧布局抢主线程
        mainHandler.postDelayed(this::startDeferredInit, 80);
    }

    /**
     * 首帧后的后台初始化（lx-init 线程）：构造脚本引擎与 WebDAV、派发排队的
     * 取链/界面操作、统计音源个数（读 sources.json，脚本全文都在里面，是重活）、
     * 恢复上次队列、恢复桌面歌词、启动打开播放页、坚果云静默自动同步。
     * 界面更新一律经 ui() 守卫；取链派发不依赖界面存活，快速退出落雪也不丢请求。
     */
    private void startDeferredInit() {
        new Thread(() -> {
            LxScriptEngine created = null;
            try {
                created = new LxScriptEngine(getApplicationContext());
            } catch (Exception ignored) {
            }
            List<Runnable> urlTasks;
            List<Runnable> uiTasks;
            synchronized (initLock) {
                if (engine == null) engine = created;
                engineInitDone = true;
                urlTasks = new ArrayList<>(pendingUrlTasks);
                pendingUrlTasks.clear();
                uiTasks = new ArrayList<>(pendingEngineTasks);
                pendingEngineTasks.clear();
            }
            ensureWebDav();
            for (Runnable task : urlTasks) {
                try {
                    task.run();
                } catch (Exception ignored) {
                }
            }
            for (Runnable task : uiTasks) ui(task);
            if (engine != null) {
                try {
                    scriptCount = engine.scriptNames().size();
                } catch (Exception ignored) {
                }
            }
            ui(() -> {
                applyScriptCountStatus();
                if (apiListPendingEngine) {
                    apiListPendingEngine = false;
                    rebuildApiSourceList();
                }
            });
            // 启动后自动播放：恢复上次队列（player.startupAutoPlay 决定是否开播）。
            // restoreLastQueue 内部读存档后经 runOnMain 摆队列，后台线程调用安全。
            try {
                LxPlayer.get(getApplicationContext()).restoreLastQueue();
            } catch (Exception ignored) {
            }
            ui(() -> {
                refreshMiniPlayer();
                // 桌面歌词开关同步：enable 开着且有权限则恢复悬浮窗
                if (store.getSettingBoolean("desktopLyric.enable", false)
                        && LxDesktopLyric.canDraw(this) && !LxDesktopLyric.isRunning()) {
                    LxDesktopLyric.refreshSettings(this);
                }
                // 启动后打开播放详情页（有正在播放的歌曲时）
                if (store.getSettingBoolean("player.startupPushPlayDetailScreen", false)) {
                    LxSong current = null;
                    try {
                        current = LxPlayer.get(this).currentSong();
                    } catch (Exception ignored) {
                    }
                    if (current != null) LxPlayActivity.start(this);
                }
            });
            // 启动静默自动同步：冲突/失败不打扰（等手动同步处理），成功只刷新我的页。
            // themeBefore 在同步发起前于后台现读，与原 onCreate 语义一致。
            final String themeBefore = theme.currentId();
            ensureWebDav().syncIfAuto(new LxWebDav.Callback() {
                @Override public void onSuccess(String message) {
                    ui(() -> afterExternalDataChanged(themeBefore));
                }
                @Override public void onError(String message) {
                    ui(() -> updateDavStatus());
                }
                @Override public void onConflict(long cloudModified, long localModified) {
                    // 静默：不弹窗，下次手动同步再选
                }
            });
        }, "lx-init").start();
    }

    /** 取链入口：引擎就绪直派发，未就绪排队等待初始化完成（不崩、不丢）。 */
    private void requestMusicUrlQueued(LxSong song, String quality,
                                       LxScriptEngine.Callback callback) {
        LxScriptEngine ready = engine;
        if (ready != null) {
            ready.requestMusicUrl(song, quality, callback);
            return;
        }
        synchronized (initLock) {
            ready = engine;
            if (ready == null && engineInitDone) {
                callback.onError("音源引擎初始化失败");
                return;
            }
            if (ready == null) {
                pendingUrlTasks.add(() -> {
                    LxScriptEngine eng = engine;
                    if (eng != null) eng.requestMusicUrl(song, quality, callback);
                    else callback.onError("音源引擎初始化失败");
                });
                return;
            }
        }
        ready.requestMusicUrl(song, quality, callback);
    }

    /** 依赖引擎的界面操作：就绪立即执行（调用方在主线程），未就绪排队并提示。 */
    private void withEngine(Runnable task) {
        if (engine != null) {
            task.run();
            return;
        }
        synchronized (initLock) {
            if (engine == null) {
                if (engineInitDone) {
                    toast("音源引擎初始化失败，请退出落雪重进");
                } else {
                    pendingEngineTasks.add(task);
                    toast("音源引擎初始化中，稍后自动继续");
                }
                return;
            }
        }
        task.run();
    }

    /** WebDAV 懒构造：后台初始化先建，用户极速切到「我的」时主线程兜底建（构造本身轻）。 */
    private LxWebDav ensureWebDav() {
        LxWebDav dav = webDav;
        if (dav != null) return dav;
        synchronized (initLock) {
            if (webDav == null) webDav = new LxWebDav(store);
            return webDav;
        }
    }

    /** 搜索页状态行显示音源个数；用户已开始搜索/切分类时不覆盖其状态。 */
    private void applyScriptCountStatus() {
        if (searchStatus == null || scriptCount < 0) return;
        if (!"song".equals(searchKind) || !keyword.isEmpty()
                || !searchSongs.isEmpty() || !searchAlbums.isEmpty()
                || !searchSingers.isEmpty() || !searchPlaylists.isEmpty()) return;
        searchStatus.setText(scriptCount > 0
                ? "已导入音源 " + scriptCount + " 个，搜索歌曲开始听"
                : "未导入音源脚本（播放需要 LX 音源，去「我的」导入）");
    }

    @Override
    protected void onSaveInstanceState(Bundle outState) {
        super.onSaveInstanceState(outState);
        outState.putInt("tab", currentTab);
        outState.putBoolean("searchOpen", searchOpen);
        outState.putString("keyword", keyword);
        outState.putString("searchText",
                searchInput == null ? "" : searchInput.getText().toString());
    }

    @Override
    protected void onResume() {
        super.onResume();
        refreshMiniPlayer();
        mainHandler.removeCallbacks(miniTick);
        mainHandler.postDelayed(miniTick, 500);
        // 从悬浮窗权限设置页回来：已授权则直接打开桌面歌词
        if (pendingDesktopLyric && LxDesktopLyric.canDraw(this)) {
            pendingDesktopLyric = false;
            if (LxDesktopLyric.start(this)) {
                LxDesktopLyric.refreshSettings(this);
                toast("桌面歌词已开启");
            }
        }
        if (currentTab == 4) refreshMyPage();
        else if (currentTab == 3) refreshMyListsPage();
        else refreshSleepStatus();
    }

    @Override
    protected void onPause() {
        mainHandler.removeCallbacks(miniTick);
        super.onPause();
    }

    @Override
    protected void onDestroy() {
        // 注意：不取消 startDeferredInit 的 postDelayed——引擎初始化与排队取链
        // 必须完成（播放不因快速退出落雪而丢），其界面更新有 ui()/alive() 守卫。
        mainHandler.removeCallbacks(miniTick);
        try {
            LxPlayer.get(this).removeListener(miniPlayerListener);
        } catch (Exception ignored) {
        }
        mainHandler.removeCallbacks(sleepTick);
        if (tipRunnable != null) mainHandler.removeCallbacks(tipRunnable);
        songPicExecutor.shutdown();
        boardPicExecutor.shutdown();
        super.onDestroy();
    }

    @Override
    public void onRequestPermissionsResult(int requestCode, String[] permissions, int[] grantResults) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults);
        if (requestCode != LxLocalMusic.REQUEST_CODE) {
            // 低版本「所有文件访问」走 WRITE_EXTERNAL_STORAGE 授权，回来刷新下载目录分区
            refreshDownloadDirUi();
            return;
        }
        boolean granted = grantResults.length > 0
                && grantResults[0] == PackageManager.PERMISSION_GRANTED;
        if (granted) openDetail("local", "", "", "本地音乐");
        else toast(LxLocalMusic.shouldShowRationale(this)
                ? "需要本地音乐权限才能扫描歌曲"
                : "本地音乐权限被拒绝，请在系统设置里开启");
    }

    // ------------------------------------------------------------------ 主题色

    private int primary() {
        return themeColorsCached ? cachedPrimary : PRIMARY;
    }

    private int primaryDark() {
        return themeColorsCached ? cachedPrimaryDark : PRIMARY_DARK;
    }

    private int mainBg() {
        return themeColorsCached ? cachedMainBg
                : (theme == null ? Color.WHITE : theme.mainBackgroundColor());
    }

    private int onPrimary() {
        return themeColorsCached ? cachedOnPrimary
                : (theme == null ? Color.WHITE : theme.onPrimaryColor());
    }

    /**
     * 把当前主题色写进静态字段（播放页共用）并刷新状态栏；界面其余部分靠重建生效。
     * theme.current() 一次读 settings 派生全部颜色并缓存：原写法每个取色方法都
     * 重读一遍 settings.json，整页构建期 primary()/mainBackgroundColor() 被调几十次。
     */
    private void applyThemeColors() {
        if (theme == null) return;
        LxTheme.Theme current = theme.current();
        // 设计系统收敛（照网页播放器）：标志红只做点缀，底/卡/文字/分割线一套变量，
        // 暗色整套切换；主题色块只决定明暗，不再把主题色涂满顶栏与占位。
        PRIMARY = current.accentColor();
        PRIMARY_DARK = current.accentDarkColor();
        TEXT_MAIN = current.labelColor();
        TEXT_SUB = current.label2Color();
        DIVIDER = current.separatorColor();
        CHIP_BG = current.fillColor();
        cachedPrimary = PRIMARY;
        cachedPrimaryDark = PRIMARY_DARK;
        cachedMainBg = current.bgColor();
        cachedOnPrimary = Color.WHITE;
        themeColorsCached = true;
        // 状态栏/导航栏与顶栏同为近白（暗色为深灰）毛玻璃面，红只做点缀；
        // 窗口底也铺页面底色，避免壳子主题 windowBackground 从半透明顶栏后透出。
        int barColor = current.surfaceColor();
        getWindow().setStatusBarColor(barColor);
        getWindow().setNavigationBarColor(barColor);
        getWindow().setBackgroundDrawable(new ColorDrawable(current.bgColor()));
        View decor = getWindow().getDecorView();
        int flags = decor.getSystemUiVisibility();
        if (current.dark) {
            flags &= ~View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR;
            flags &= ~View.SYSTEM_UI_FLAG_LIGHT_NAVIGATION_BAR;
        } else {
            flags |= View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR;
            flags |= View.SYSTEM_UI_FLAG_LIGHT_NAVIGATION_BAR;
        }
        decor.setSystemUiVisibility(flags);
    }

    // ------------------------------------------------------------------ UI 骨架

    /** 页面底色：恒主题纯色（主页动态背景已去掉，不再随封面变色）。 */
    private int pageBg() {
        return mainBg();
    }

    /** 卡片底色：中性近白/深灰，不随主题色染粉；暗色主题按底色亮度切换。 */
    private int cardBg() {
        return isDarkBg() ? Color.rgb(28, 28, 30) : Color.rgb(250, 250, 252);
    }

    /** 顶栏/底栏/搜索栏面色：近白不透明（暗色深灰），不用半透明以免底色透出串色。 */
    private int surfaceBarBg() {
        return isDarkBg() ? Color.rgb(28, 28, 30) : Color.rgb(250, 250, 252);
    }

    /** 卡片按下态底色（StateListDrawable 用）。 */
    private int cardBgPressed() {
        return isDarkBg() ? Color.rgb(44, 44, 46) : Color.rgb(238, 238, 239);
    }

    /** 封面占位底色：中性灰（旧版用 CHIP_BG=主题浅底，红色主题下整片粉块）。 */
    private int coverPlaceholderBg() {
        return isDarkBg() ? Color.rgb(52, 52, 58) : Color.rgb(238, 238, 240);
    }

    private boolean isDarkBg() {
        int bg = mainBg();
        double luminance = 0.299 * Color.red(bg) + 0.587 * Color.green(bg)
                + 0.114 * Color.blue(bg);
        return luminance < 128;
    }

    /** 卡片背景：圆角 + 极淡描边 + 按下态。 */
    private StateListDrawable cardBackground(int radiusDp) {
        GradientDrawable normal = rounded(cardBg(), dp(radiusDp));
        normal.setStroke(1, DIVIDER);
        GradientDrawable pressed = rounded(cardBgPressed(), dp(radiusDp));
        pressed.setStroke(1, DIVIDER);
        StateListDrawable states = new StateListDrawable();
        states.addState(new int[]{android.R.attr.state_pressed}, pressed);
        states.addState(new int[]{}, normal);
        return states;
    }

    /** 毛玻璃卡底：半透明玻璃色 + 极淡描边 + 按下态略深（迷你栏用）。 */
    private StateListDrawable glassCardBackground(int radiusDp) {
        int glass = theme == null ? Color.argb(199, 255, 255, 255)
                : theme.current().glassColor();
        GradientDrawable normal = rounded(glass, dp(radiusDp));
        normal.setStroke(1, DIVIDER);
        GradientDrawable pressed = rounded(
                isDarkBg() ? Color.argb(220, 44, 44, 46)
                        : Color.argb(220, 238, 238, 239), dp(radiusDp));
        pressed.setStroke(1, DIVIDER);
        StateListDrawable states = new StateListDrawable();
        states.addState(new int[]{android.R.attr.state_pressed}, pressed);
        states.addState(new int[]{}, normal);
        return states;
    }

    private View buildUi() {
        rootFrame = new FrameLayout(this);
        rootFrame.setBackgroundColor(mainBg());
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setBackgroundColor(pageBg());
        rootFrame.addView(root, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        if (store.getSettingBoolean("common.alwaysKeepStatusbarHeight", false)) {
            int statusBarId = getResources().getIdentifier(
                    "status_bar_height", "dimen", "android");
            int statusBarHeight = statusBarId > 0
                    ? getResources().getDimensionPixelSize(statusBarId) : dp(24);
            root.setPadding(0, statusBarHeight, 0, 0);
        }

        // 顶栏行：不再放「落雪音乐」大标题与「正在播放」（进播放页走迷你栏），
        // 只保留设置控制的返回桌面/退出应用两钮右对齐；两钮都关时整行 GONE，
        // 搜索框真正置顶（显隐由 refreshHeaderButtons 同步控制）
        headerBar = new LinearLayout(this);
        headerBar.setOrientation(LinearLayout.HORIZONTAL);
        headerBar.setGravity(Gravity.CENTER_VERTICAL | Gravity.END);
        headerBar.setBackgroundColor(surfaceBarBg());
        headerBar.setElevation(dp(1));
        headerBar.setPadding(dp(6), 0, dp(6), 0);
        headerBackBtn = headerActionButton("返回桌面");
        headerBackBtn.setOnClickListener(v -> moveTaskToBack(true));
        headerBar.addView(headerBackBtn);
        headerExitBtn = headerActionButton("退出应用");
        headerExitBtn.setOnClickListener(v -> finishAffinity());
        headerBar.addView(headerExitBtn);
        refreshHeaderButtons();
        root.addView(headerBar, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(42)));

        // 搜索栏（常驻顶部，提交后打开搜索结果页）
        searchRow = buildSearchRow();
        root.addView(searchRow);

        // 加载指示：细进度条贴搜索栏下，不占整行高度（原 28dp 居中转圈太糙）
        progress = new ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal);
        progress.setIndeterminate(true);
        progress.setVisibility(View.GONE);
        progress.setIndeterminateTintList(ColorStateList.valueOf(primary()));
        root.addView(progress, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(2)));

        // 四页签内容：只真建当前页签（默认搜索页），其余与详情页先放占位容器，
        // 首次切到/打开时 ensurePage/ensureDetailPage 构建并原位替换（z 序不变）。
        // 「我的」页是设置长列表、构建最贵，懒建是进场提速的大头。
        content = new FrameLayout(this);
        pages = new View[5];
        for (int i = 0; i < pages.length; i++) {
            pages[i] = pagePlaceholder();
            pages[i].setVisibility(View.GONE);
            content.addView(pages[i], new FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        }
        detailPlaceholder = pagePlaceholder();
        detailPlaceholder.setVisibility(View.GONE);
        content.addView(detailPlaceholder, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        ensurePage(currentTab);
        root.addView(content, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1));

        // 迷你播放栏（无正在播放时隐藏）+ 底部导航
        miniPlayer = buildMiniPlayer();
        root.addView(miniPlayer);
        root.addView(divider());
        bottomNav = buildBottomNav();
        root.addView(bottomNav);
        return rootFrame;
    }

    /** 字体阴影已下线（恒关）：给一棵视图树里所有文字清 shadowLayer。 */
    private void applyFontShadowToTree(View view) {
        if (view == null) return;
        if (view instanceof TextView) {
            TextView text = (TextView) view;
            if (fontShadow) text.setShadowLayer(dp(2), 0, dp(1), Color.argb(110, 0, 0, 0));
            else text.setShadowLayer(0, 0, 0, Color.TRANSPARENT);
        }
        if (view instanceof ViewGroup) {
            ViewGroup group = (ViewGroup) view;
            for (int i = 0; i < group.getChildCount(); i++) {
                applyFontShadowToTree(group.getChildAt(i));
            }
        }
    }

    /** 顶栏动作钮：42dp 等高、14sp、紧凑内边距，单行不挤压。 */
    private Button headerActionButton(String text) {
        Button button = new Button(this);
        button.setText(text);
        button.setTextSize(sp(14));
        button.setTextColor(TEXT_SUB);
        button.setBackgroundColor(Color.TRANSPARENT);
        button.setAllCaps(false);
        button.setSingleLine(true);
        button.setIncludeFontPadding(false);
        button.setMinWidth(0);
        button.setMinimumWidth(0);
        button.setMinHeight(0);
        button.setMinimumHeight(0);
        button.setPadding(dp(8), 0, dp(8), 0);
        button.setLayoutParams(new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, dp(42)));
        return button;
    }

    // ------------------------------------------------------------------ 迷你播放栏

    /**
     * 迷你播放栏：悬浮毛玻璃卡片（changes26，照网页播放器那种）——
     * 卡内垫一层当前封面的高斯模糊（API31+ RenderEffect 真模糊，
     * 低版本小图放大近似），上覆半透明玻璃色，内容浮在上面；
     * 封面 44 圆角 8 + 歌名/歌手 + 上一/播放/下一，进度细条内嵌
     * 卡片底部，点卡片进播放页、左右滑切歌。
     */
    private View buildMiniPlayer() {
        LinearLayout wrap = new LinearLayout(this);
        wrap.setOrientation(LinearLayout.VERTICAL);
        wrap.setBackgroundColor(pageBg());
        wrap.setPadding(dp(12), dp(6), dp(12), dp(10));
        // 投影不露方边：父容器不方形裁切子视图投影（旧版底部灰方角死角根源），
        // 卡片 elevation 降到 6、底部留白加大，柔和投影完整落在留白内
        wrap.setClipChildren(false);
        wrap.setClipToPadding(false);
        wrap.setVisibility(View.GONE);

        FrameLayout card = new FrameLayout(this);
        card.setBackground(glassCardBackground(16));
        clipRounded(card, 16);
        card.setElevation(dp(4));

        // 毛玻璃底：封面模糊层 + 半透明玻璃罩（内容行/进度条叠在其上）
        miniGlassBg = new ImageView(this);
        miniGlassBg.setScaleType(ImageView.ScaleType.CENTER_CROP);
        miniGlassBg.setAlpha(isDarkBg() ? 0.55f : 0.5f);
        if (Build.VERSION.SDK_INT >= 31) {
            miniGlassBg.setRenderEffect(RenderEffect.createBlurEffect(
                    dp(28), dp(28), Shader.TileMode.CLAMP));
        }
        card.addView(miniGlassBg, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        View glassTint = new View(this);
        glassTint.setBackgroundColor(isDarkBg()
                ? Color.argb(168, 18, 18, 20) : Color.argb(168, 255, 255, 255));
        card.addView(glassTint, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setPadding(dp(8), dp(8), dp(4), dp(12));
        miniCover = new ImageView(this);
        miniCover.setScaleType(ImageView.ScaleType.CENTER_CROP);
        miniCover.setBackground(rounded(coverPlaceholderBg(), dp(8)));
        clipRounded(miniCover, 8);
        row.addView(miniCover, new LinearLayout.LayoutParams(dp(44), dp(44)));

        LinearLayout texts = new LinearLayout(this);
        texts.setOrientation(LinearLayout.VERTICAL);
        texts.setGravity(Gravity.CENTER_VERTICAL);
        texts.setPadding(dp(10), 0, dp(4), 0);
        miniTitle = new TextView(this);
        miniTitle.setTextSize(sp(15));
        miniTitle.setTextColor(TEXT_MAIN);
        miniTitle.setSingleLine(true);
        miniTitle.setEllipsize(TextUtils.TruncateAt.END);
        miniTitle.setIncludeFontPadding(false);
        texts.addView(miniTitle);
        miniSub = new TextView(this);
        miniSub.setTextSize(sp(12));
        miniSub.setTextColor(TEXT_SUB);
        miniSub.setSingleLine(true);
        miniSub.setEllipsize(TextUtils.TruncateAt.END);
        miniSub.setIncludeFontPadding(false);
        LinearLayout.LayoutParams subLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        subLp.topMargin = dp(3);
        texts.addView(miniSub, subLp);
        row.addView(texts, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));

        ImageView prevBtn = miniControlButton(NavIconDrawable.PREV, v -> miniPrev());
        row.addView(prevBtn);
        miniPlayBtn = miniControlButton(NavIconDrawable.PLAY, v -> {
            try {
                LxPlayer.get(this).toggle();
            } catch (Exception ignored) {
            }
            mainHandler.postDelayed(() -> refreshMiniPlayer(), 250);
        });
        row.addView(miniPlayBtn);
        ImageView nextBtn = miniControlButton(NavIconDrawable.NEXT, v -> miniNext());
        row.addView(nextBtn);
        card.addView(row, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        // 进度细条：内嵌卡片底部、左右内缩与圆角对齐，填充主题色
        miniProgressTrack = new FrameLayout(this);
        miniProgressTrack.setBackground(rounded(DIVIDER, dp(1)));
        miniProgressFill = new View(this);
        miniProgressFill.setBackground(rounded(primary(), dp(1)));
        miniProgressTrack.addView(miniProgressFill, new FrameLayout.LayoutParams(0, dp(2)));
        FrameLayout.LayoutParams trackLp = new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(2), Gravity.BOTTOM);
        trackLp.leftMargin = dp(14);
        trackLp.rightMargin = dp(14);
        trackLp.bottomMargin = dp(6);
        card.addView(miniProgressTrack, trackLp);

        card.setOnClickListener(v -> {
            LxSong current = null;
            try {
                current = LxPlayer.get(this).currentSong();
            } catch (Exception ignored) {
            }
            if (current != null) LxPlayActivity.start(this);
        });
        // 左滑下一首 / 右滑上一首（changes25）：横向占优且位移过 56dp 才切，
        // 纵向滑动不切；判定为滑动后消费事件、不再触发点击进播放页。
        // 三个控制钮是子视图、自己消费触摸，不受卡片手势影响。
        final float[] miniDown = new float[2];
        final boolean[] miniSwipe = new boolean[2]; // [0]=已判定横滑 [1]=纵向为主已放弃
        card.setOnTouchListener((v, event) -> {
            switch (event.getActionMasked()) {
                case MotionEvent.ACTION_DOWN:
                    // 用 raw 坐标算位移：卡片跟手平移后 getX 会被自身位移污染
                    miniDown[0] = event.getRawX();
                    miniDown[1] = event.getRawY();
                    miniSwipe[0] = false;
                    miniSwipe[1] = false;
                    return false; // 交回点击逻辑，移动/抬起仍会送到这里
                case MotionEvent.ACTION_MOVE: {
                    float dx = event.getRawX() - miniDown[0];
                    float dy = event.getRawY() - miniDown[1];
                    if (!miniSwipe[0] && !miniSwipe[1]) {
                        if (Math.abs(dy) > dp(16) && Math.abs(dy) >= Math.abs(dx)) {
                            miniSwipe[1] = true; // 纵向为主：本手势不切歌
                        } else if (Math.abs(dx) > dp(16) && Math.abs(dx) > Math.abs(dy) * 1.5f) {
                            miniSwipe[0] = true;
                            if (v.getParent() != null) {
                                v.getParent().requestDisallowInterceptTouchEvent(true);
                            }
                        }
                    }
                    if (miniSwipe[0]) {
                        // 轻跟手（位移打三折封顶），松手回弹，给滑动一个可见反馈
                        float follow = Math.max(-dp(36), Math.min(dp(36), dx * 0.35f));
                        v.setTranslationX(follow);
                        return true;
                    }
                    return false;
                }
                case MotionEvent.ACTION_UP: {
                    float dx = event.getRawX() - miniDown[0];
                    boolean swiped = miniSwipe[0];
                    miniSwipe[0] = false;
                    miniSwipe[1] = false;
                    v.animate().translationX(0f).setDuration(160).start();
                    if (swiped && dx < -dp(56)) {
                        miniNext();
                        return true; // 消费抬起，不触发点击进播放页
                    }
                    if (swiped && dx > dp(56)) {
                        miniPrev();
                        return true;
                    }
                    return swiped;
                }
                case MotionEvent.ACTION_CANCEL:
                    miniSwipe[0] = false;
                    miniSwipe[1] = false;
                    v.animate().translationX(0f).setDuration(160).start();
                    return false;
                default:
                    return false;
            }
        });
        wrap.addView(card, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        return wrap;
    }

    private void miniPrev() {
        try {
            LxPlayer.get(this).prev();
        } catch (Exception ignored) {
        }
        mainHandler.postDelayed(() -> refreshMiniPlayer(), 250);
    }

    private void miniNext() {
        try {
            LxPlayer.get(this).next();
        } catch (Exception ignored) {
        }
        mainHandler.postDelayed(() -> refreshMiniPlayer(), 250);
    }

    private ImageView miniControlButton(int iconType, View.OnClickListener listener) {
        ImageView button = new ImageView(this);
        button.setImageDrawable(new NavIconDrawable(iconType, primaryDark(), dp(24)));
        button.setScaleType(ImageView.ScaleType.CENTER);
        button.setPadding(dp(11), dp(11), dp(11), dp(11));
        button.setLayoutParams(new LinearLayout.LayoutParams(dp(46), dp(46)));
        button.setOnClickListener(listener);
        return button;
    }

    /**
     * 迷你栏毛玻璃底图：取当前封面小图（48px）铺满卡片，API31+ 由
     * RenderEffect 高斯模糊，低版本靠小图放大本身的柔化近似。
     * 无封面/加载失败清掉底图，只剩半透明玻璃色，不留上一首残影。
     */
    private void loadMiniGlass(LxSong song) {
        if (miniGlassBg == null || song == null) return;
        String raw = safe(song.img).trim();
        Object model = null;
        if (raw.startsWith("/") || raw.startsWith("file://")) {
            model = raw.startsWith("/") ? new File(raw) : raw;
        } else {
            String img = LxApi.normalizeImgUrl(raw);
            if (!img.isEmpty()) model = img;
        }
        if (model == null) {
            miniGlassBg.setImageDrawable(null);
            return;
        }
        final String key = songKey(song);
        try {
            Glide.with(getApplicationContext()).asBitmap().load(model)
                    .apply(new RequestOptions()
                            .diskCacheStrategy(DiskCacheStrategy.ALL)
                            .override(dp(48), dp(48)).centerCrop().dontAnimate())
                    .into(new CustomTarget<Bitmap>() {
                        @Override
                        public void onResourceReady(Bitmap resource,
                                                    Transition<? super Bitmap> transition) {
                            if (alive() && miniGlassBg != null
                                    && key.equals(miniSongKey)) {
                                miniGlassBg.setImageBitmap(resource);
                            }
                        }

                        @Override
                        public void onLoadFailed(Drawable errorDrawable) {
                            if (alive() && miniGlassBg != null
                                    && key.equals(miniSongKey)) {
                                miniGlassBg.setImageDrawable(null);
                            }
                        }

                        @Override
                        public void onLoadCleared(Drawable placeholder) {
                        }
                    });
        } catch (Exception ignored) {
        }
    }

    /** 刷新迷你播放栏（销毁守卫：alive 才动 UI，封面只在切歌时重载）。 */
    private void refreshMiniPlayer() {
        if (!alive() || miniPlayer == null) return;
        LxSong current = null;
        boolean playing = false;
        int position = 0;
        int duration = 0;
        try {
            LxPlayer player = LxPlayer.get(this);
            current = player.currentSong();
            playing = player.isPlaying();
            position = player.getPosition();
            duration = player.getDuration();
        } catch (Exception ignored) {
        }
        if (current == null) {
            miniPlayer.setVisibility(View.GONE);
            miniSongKey = "";
            miniCoverUrl = null;
            if (miniGlassBg != null) miniGlassBg.setImageDrawable(null);
            return;
        }
        miniPlayer.setVisibility(View.VISIBLE);
        String key = songKey(current);
        // 切歌或封面后补到（行内 pic 补查回填 img）时重载；img 为空时每次刷新都
        // 尝试触发补查（loadSongCover 内有 inFlight 去重+失败退避，不会刷请求/闪占位），
        // 保证酷我等 img 空的歌迷你栏也能补到封面，而不是只在切歌那一刻试一次。
        if (!key.equals(miniSongKey) || !safe(current.img).equals(miniCoverUrl)
                || safe(current.img).trim().isEmpty()) {
            miniSongKey = key;
            miniCoverUrl = safe(current.img);
            loadSongCover(miniCover, current, 8);
            loadMiniGlass(current);
        }
        if (!safe(current.name).contentEquals(miniTitle.getText())) {
            miniTitle.setText(safe(current.name));
        }
        StringBuilder sub = new StringBuilder(safe(current.singer));
        String sourceName = shortSourceName(safe(current.source));
        if (!sourceName.isEmpty() && !"local".equals(current.source)) {
            if (sub.length() > 0) sub.append(" · ");
            sub.append(sourceName);
        }
        if (!sub.toString().contentEquals(miniSub.getText())) miniSub.setText(sub.toString());
        if (miniPlaying == null || miniPlaying != playing) {
            miniPlaying = playing;
            miniPlayBtn.setImageDrawable(new NavIconDrawable(
                    playing ? NavIconDrawable.PAUSE : NavIconDrawable.PLAY, primaryDark(), dp(24)));
        }
        if (duration <= 0 && current.duration > 0) duration = current.duration * 1000;
        final float fraction = duration > 0
                ? Math.max(0f, Math.min(1f, position * 1f / duration)) : 0f;
        miniProgressTrack.post(() -> {
            if (!alive() || miniProgressFill == null) return;
            int width = (int) (miniProgressTrack.getWidth() * fraction);
            ViewGroup.LayoutParams lp = miniProgressFill.getLayoutParams();
            if (lp.width != width) {
                lp.width = width;
                miniProgressFill.setLayoutParams(lp);
            }
        });
    }

    /** 来源短名（去「音乐」后缀）：小蜗/酷我、本地等，徽标与迷你栏共用。 */
    private String shortSourceName(String code) {
        String name = LxSettingsUi.sourceName(code, LxSettingsUi.isRealSourceName(store));
        if (name.endsWith("音乐") && name.length() > 2) name = name.substring(0, name.length() - 2);
        return name;
    }

    private View buildSearchRow() {
        // 官方 Search HeaderBar 高 38、Input 高 32 圆角 2 字号 14；此处等高对齐：
        // 容器 46（含上下 5），输入框与搜索钮同高 36、圆角 4，底分割线 0.4~1px
        LinearLayout wrap = new LinearLayout(this);
        wrap.setOrientation(LinearLayout.VERTICAL);
        wrap.setBackgroundColor(surfaceBarBg());
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setPadding(dp(12), dp(5), dp(12), dp(5));

        LinearLayout inputBox = new LinearLayout(this);
        inputBox.setOrientation(LinearLayout.HORIZONTAL);
        inputBox.setGravity(Gravity.CENTER_VERTICAL);
        inputBox.setBackground(rounded(CHIP_BG, dp(10)));
        clipRounded(inputBox, 10);
        searchInput = new EditText(this);
        searchInput.setHint("搜索歌曲 / 歌手");
        searchInput.setHintTextColor(TEXT_SUB);
        searchInput.setTextColor(TEXT_MAIN);
        searchInput.setSingleLine(true);
        searchInput.setTextSize(sp(14));
        searchInput.setBackgroundColor(Color.TRANSPARENT);
        searchInput.setPadding(dp(12), 0, dp(4), 0);
        searchInput.setIncludeFontPadding(false);
        searchInput.addTextChangedListener(new TextWatcher() {
            @Override public void beforeTextChanged(CharSequence cs, int a, int b, int c) { }
            @Override public void onTextChanged(CharSequence cs, int a, int b, int c) { }
            @Override public void afterTextChanged(Editable editable) {
                String text = editable == null ? "" : editable.toString().trim();
                if (searchClearBtn != null) {
                    searchClearBtn.setVisibility(text.isEmpty() ? View.GONE : View.VISIBLE);
                }
                if (suppressTip) return;
                if (tipRunnable != null) mainHandler.removeCallbacks(tipRunnable);
                final String query = text;
                tipRunnable = () -> {
                    if (query.isEmpty()) loadHotSearch();
                    else loadTipSearch(query);
                };
                mainHandler.postDelayed(tipRunnable, 400);
            }
        });
        // 点搜索框（获焦）且空输入时弹历史+热门（changes25，默认开）：
        // suggestBox 在搜索页里，先打开搜索页再加载；searchInputTouched
        // 区分用户真点与启动自动获焦，已获焦再点靠 touch 的抬起补触发。
        searchInput.setOnTouchListener((v, event) -> {
            if (event.getActionMasked() == MotionEvent.ACTION_DOWN) {
                searchInputTouched = true;
            } else if (event.getActionMasked() == MotionEvent.ACTION_UP
                    && searchInput.getText().toString().trim().isEmpty()) {
                v.post(() -> {
                    if (!searchInput.getText().toString().trim().isEmpty()) return;
                    if (!searchOpen) openSearchPage();
                    loadHotSearch();
                });
            }
            return false;
        });
        searchInput.setOnFocusChangeListener((v, hasFocus) -> {
            if (!hasFocus || !searchInputTouched) return;
            if (!searchInput.getText().toString().trim().isEmpty()) return;
            if (!searchOpen) openSearchPage();
            loadHotSearch();
        });
        searchInput.setImeOptions(EditorInfo.IME_ACTION_SEARCH);
        searchInput.setOnEditorActionListener((v, actionId, event) -> {
            if (actionId == EditorInfo.IME_ACTION_SEARCH) {
                doSearch(true);
                return true;
            }
            return false;
        });
        inputBox.addView(searchInput, new LinearLayout.LayoutParams(0, dp(36), 1));
        // 官方 Input clearBtn：有字才显示的清除钮
        searchClearBtn = new TextView(this);
        searchClearBtn.setText("✕");
        searchClearBtn.setTextSize(sp(13));
        searchClearBtn.setTextColor(TEXT_SUB);
        searchClearBtn.setGravity(Gravity.CENTER);
        searchClearBtn.setVisibility(View.GONE);
        searchClearBtn.setOnClickListener(v -> {
            searchInput.setText("");
            searchInput.requestFocus();
        });
        inputBox.addView(searchClearBtn, new LinearLayout.LayoutParams(dp(32), dp(36)));
        row.addView(inputBox, new LinearLayout.LayoutParams(0, dp(36), 1));

        Button search = primaryButton("搜索");
        search.setOnClickListener(v -> doSearch(true));
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, dp(36));
        lp.leftMargin = dp(8);
        row.addView(search, lp);
        wrap.addView(row);
        wrap.addView(divider());
        return wrap;
    }

    private View buildBottomNav() {
        // 底栏 56dp：矢量图标 22 + 标签 11，选中主题色（官方 DrawerNav 选中 c-primary-font）
        LinearLayout nav = new LinearLayout(this);
        nav.setOrientation(LinearLayout.HORIZONTAL);
        nav.setBackgroundColor(surfaceBarBg());
        nav.setElevation(dp(8));
        nav.setPadding(0, dp(4), 0, dp(4));
        // 底栏四页签（搜索已移出页签，顶部搜索提交打开搜索结果页）：
        // 天扬爱听（原歌单广场改名）/ 排行榜 / 我的歌单 / 我的
        String[] names = {"天扬爱听", "排行榜", "我的歌单", "我的"};
        int[] icons = {NavIconDrawable.ALBUM, NavIconDrawable.CHART,
                NavIconDrawable.HEART, NavIconDrawable.PERSON};
        for (int i = 0; i < names.length; i++) {
            final int index = i + 1; // 页签对应 pages 下标（0 留给搜索结果页）
            LinearLayout tab = new LinearLayout(this);
            tab.setOrientation(LinearLayout.VERTICAL);
            tab.setGravity(Gravity.CENTER);
            ImageView icon = new ImageView(this);
            icon.setImageDrawable(new NavIconDrawable(icons[i], TEXT_SUB, dp(22)));
            icon.setScaleType(ImageView.ScaleType.CENTER);
            tab.addView(icon, new LinearLayout.LayoutParams(dp(24), dp(24)));
            TextView label = new TextView(this);
            label.setText(names[i]);
            label.setTextSize(sp(11));
            label.setGravity(Gravity.CENTER);
            label.setSingleLine(true);
            label.setIncludeFontPadding(false);
            LinearLayout.LayoutParams labelLp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            labelLp.topMargin = dp(2);
            tab.addView(label, labelLp);
            tab.setOnClickListener(v -> showTab(index));
            tabViews.add(tab);
            tabIconViews.add(icon);
            tabLabelViews.add(label);
            nav.addView(tab, new LinearLayout.LayoutParams(0, dp(48), 1));
        }
        return nav;
    }

    /** 页签/详情页占位容器：与真页同底色，懒建替换前不闪白。 */
    private View pagePlaceholder() {
        FrameLayout placeholder = new FrameLayout(this);
        placeholder.setBackgroundColor(pageBg());
        return placeholder;
    }

    /** 懒建页签：未建则构建真页并原位替换占位容器，已建直接返回。 */
    private void ensurePage(int index) {
        if (index < 0 || index >= pages.length || pageBuilt[index]) return;
        View page;
        switch (index) {
            case 1:
                page = buildPlaylistPage();
                break;
            case 2:
                page = buildBoardPage();
                break;
            case 3:
                page = buildMyListsPage();
                break;
            case 4:
                page = buildMyPage();
                break;
            default:
                page = buildSearchPage();
                break;
        }
        pageBuilt[index] = true;
        page.setVisibility(index == 0
                ? (searchOpen ? View.VISIBLE : View.GONE)
                : (!searchOpen && index == currentTab ? View.VISIBLE : View.GONE));
        applyFontShadowToTree(page);
        int childIndex = content.indexOfChild(pages[index]);
        FrameLayout.LayoutParams lp = new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT);
        if (childIndex >= 0) {
            content.removeViewAt(childIndex);
            content.addView(page, childIndex, lp);
        } else {
            content.addView(page, lp);
        }
        pages[index] = page;
        if (index == 0) applyScriptCountStatus();
        if (index == 4) refreshDownloadDirUi();
    }

    /** 懒建详情页（歌单/榜单/收藏共用），首次打开时构建并替换占位。 */
    private void ensureDetailPage() {
        if (detailBuilt) return;
        detailPage = buildDetailPage();
        applyFontShadowToTree(detailPage);
        detailBuilt = true;
        detailPage.setVisibility(View.GONE);
        int childIndex = detailPlaceholder == null ? -1 : content.indexOfChild(detailPlaceholder);
        FrameLayout.LayoutParams lp = new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT);
        if (childIndex >= 0) {
            content.removeViewAt(childIndex);
            content.addView(detailPage, childIndex, lp);
        } else {
            content.addView(detailPage, lp);
        }
        detailPlaceholder = null;
    }

    private void showTab(int index) {
        if (index < 1 || index > 4) index = 1;
        currentTab = index;
        searchOpen = false;
        closeDetail();
        ensurePage(index);
        refreshTabSelection();
        for (int i = 0; i < pages.length; i++) {
            pages[i].setVisibility(i == index ? View.VISIBLE : View.GONE);
        }
        if (index == 1 && !playlistLoaded) loadPlaylists(true);
        if (index == 2 && !boardLoaded) loadBoards();
        if (index == 3) refreshMyListsPage();
        if (index == 4) refreshMyPage();
        View shown = pages[index];
        shown.setAlpha(0f);
        shown.setTranslationY(dp(10));
        shown.animate().alpha(1f).translationY(0f).setDuration(280)
                .setInterpolator(new android.view.animation.DecelerateInterpolator(1.6f))
                .start();
    }

    /** 底栏选中态（搜索结果页打开时仍高亮其下页签）。 */
    private void refreshTabSelection() {
        int[] icons = {NavIconDrawable.ALBUM, NavIconDrawable.CHART,
                NavIconDrawable.HEART, NavIconDrawable.PERSON};
        for (int i = 0; i < tabIconViews.size() && i < icons.length; i++) {
            boolean selected = i + 1 == currentTab;
            tabIconViews.get(i).setImageDrawable(new NavIconDrawable(
                    icons[i], selected ? primary() : TEXT_SUB, dp(22)));
            TextView label = tabLabelViews.get(i);
            label.setTextColor(selected ? primary() : TEXT_SUB);
            label.setTypeface(selected ? Typeface.DEFAULT_BOLD : Typeface.DEFAULT);
        }
    }

    /** 打开搜索结果页（非页签，盖在当前页签上；返回键/点底栏回页签）。 */
    private void openSearchPage() {
        closeDetail();
        searchOpen = true;
        ensurePage(0);
        refreshTabSelection();
        for (int i = 0; i < pages.length; i++) {
            pages[i].setVisibility(i == 0 ? View.VISIBLE : View.GONE);
        }
        if (keyword.isEmpty()
                && searchInput.getText().toString().trim().isEmpty()) loadHotSearch();
    }

    // ------------------------------------------------------------------ 搜索页

    private View buildSearchPage() {
        LinearLayout page = pageLayout();
        // 平台切换改下拉（changes23，与歌单/排行榜一致）：与歌曲/专辑/歌手同一行
        LinearLayout searchBar = new LinearLayout(this);
        searchBar.setOrientation(LinearLayout.HORIZONTAL);
        searchBar.setGravity(Gravity.CENTER_VERTICAL);
        searchSourceBtn = buildSourceDropdown(searchSource, code -> {
            searchSource = code;
            // 切平台：历史/热门正显示（空输入）时热榜跟随新平台刷新，
            // 已有搜索结果则按新平台重搜（原行为不变）
            boolean suggestShown = suggestBox != null
                    && suggestBox.getVisibility() == View.VISIBLE
                    && searchInput.getText().toString().trim().isEmpty();
            if (!keyword.isEmpty() && !suggestShown) doSearch(true);
            else loadHotSearch();
        });
        searchBar.addView(searchSourceBtn, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, dp(38)));
        searchBar.addView(vDivider());
        // 分类切换：歌曲 / 专辑 / 歌手 / 歌单（同款下划线 tab，官方 SearchTypeSelector 形态）
        searchKindChips = new LinearLayout(this);
        searchKindChips.setOrientation(LinearLayout.HORIZONTAL);
        searchKindChips.setPadding(dp(6), 0, dp(6), 0);
        String[][] kinds = {{"song", "歌曲"}, {"album", "专辑"}, {"singer", "歌手"},
                {"playlist", "歌单"}};
        for (String[] kind : kinds) {
            final String code = kind[0];
            TextView chip = chipView(kind[1], code);
            chip.setOnClickListener(v -> {
                if (code.equals(searchKind)) return;
                searchKind = code;
                refreshTabChips(searchKindChips, code);
                switchSearchAdapter();
                if (!keyword.isEmpty()) doSearch(true);
            });
            searchKindChips.addView(chip);
        }
        refreshTabChips(searchKindChips, searchKind);
        searchBar.addView(scrollWrap(searchKindChips),
                new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
        page.addView(searchBar, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(38)));
        page.addView(divider());
        // 历史 chips + 热门榜单 / 搜索建议：限高滚动，键盘弹起时不把列表挤没
        suggestBox = new LinearLayout(this);
        suggestBox.setOrientation(LinearLayout.VERTICAL);
        suggestBox.setPadding(dp(16), dp(10), dp(16), dp(4));
        suggestScroll = new ScrollView(this) {
            @Override
            protected void onMeasure(int widthSpec, int heightSpec) {
                int cap = dp(430);
                int size = MeasureSpec.getSize(heightSpec);
                super.onMeasure(widthSpec, MeasureSpec.makeMeasureSpec(
                        Math.min(size, cap), MeasureSpec.AT_MOST));
            }
        };
        suggestScroll.setVerticalScrollBarEnabled(false);
        suggestScroll.setVisibility(View.GONE);
        suggestScroll.addView(suggestBox, new ScrollView.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        page.addView(suggestScroll, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        searchStatus = statusView();
        searchStatus.setText("搜索歌曲");
        searchStatus.setPadding(dp(16), dp(7), dp(8), dp(7));
        LinearLayout searchStatusRow = new LinearLayout(this);
        searchStatusRow.setOrientation(LinearLayout.HORIZONTAL);
        searchStatusRow.setGravity(Gravity.CENTER_VERTICAL);
        searchStatusRow.setPadding(0, 0, dp(12), 0);
        searchStatusRow.addView(searchStatus,
                new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
        searchPlayAllBtn = smallActionButton("▶ 播放全部");
        searchPlayAllBtn.setVisibility(View.GONE);
        searchPlayAllBtn.setOnClickListener(v -> {
            if ("song".equals(searchKind) && !searchSongs.isEmpty()) {
                playSong(searchSongs, 0);
            }
        });
        searchStatusRow.addView(searchPlayAllBtn);
        page.addView(searchStatusRow);
        searchList = new ListView(this);
        styleList(searchList);
        searchAdapter = new SongAdapter(searchSongs);
        searchAdapter.menuSupplier = () -> searchAdapter;
        searchAlbumAdapter = new PlaylistAdapter(searchAlbumRows, PlaylistAdapter.MODE_ROW);
        searchSingerAdapter = new PlaylistAdapter(searchSingerRows, PlaylistAdapter.MODE_ROW);
        searchPlaylistAdapter = new PlaylistAdapter(searchPlaylists, PlaylistAdapter.MODE_ROW);
        searchList.setAdapter(searchAdapter);
        searchList.setOnItemClickListener((parent, view, position, id) -> {
            if ("album".equals(searchKind)) {
                if (position < searchAlbums.size()) {
                    LxApi.Album album = searchAlbums.get(position);
                    openDetail("album", album.source, album.id, album.name);
                }
            } else if ("singer".equals(searchKind)) {
                if (position < searchSingers.size()) {
                    LxApi.Singer singer = searchSingers.get(position);
                    openDetail("singer", singer.source, singer.id, singer.name, singer);
                }
            } else if ("playlist".equals(searchKind)) {
                if (position < searchPlaylists.size()) {
                    LxPlaylist playlist = searchPlaylists.get(position);
                    openDetail("playlist",
                            safe(playlist.source).isEmpty() ? searchSource : playlist.source,
                            playlist.id, playlist.name);
                }
            } else {
                playSong(searchSongs, position);
            }
        });
        searchList.setOnItemLongClickListener((parent, view, position, id) -> {
            if (!"song".equals(searchKind) || position >= searchSongs.size()) return true;
            showSongMenu(searchSongs.get(position), () -> searchAdapter);
            return true;
        });
        searchFooter = buildLoadFooter();
        searchList.addFooterView(searchFooter.root, null, false);
        // addFooterView 后须重设适配器才保证 footer 包装生效（旧系统兼容）
        searchList.setAdapter(searchAdapter);
        attachAutoLoad(searchList, 6, () -> {
            if (!searchLoading && searchHasMore && !keyword.isEmpty()
                    && searchDataSize() > 0
                    && System.currentTimeMillis() >= searchRetryAfter) {
                doSearch(false);
            }
        });
        page.addView(searchList, weightLp());
        return page;
    }

    private int searchDataSize() {
        if ("album".equals(searchKind)) return searchAlbums.size();
        if ("singer".equals(searchKind)) return searchSingers.size();
        if ("playlist".equals(searchKind)) return searchPlaylists.size();
        return searchSongs.size();
    }

    private void switchSearchAdapter() {
        if (searchList == null) return;
        // 切分类作废在途请求（seq++），旧回调不得回填新分类或误清 loading；
        // 分页状态随分类重置，重新搜索后才恢复自动加载（与旧「加载更多」隐藏语义一致）。
        searchSeq++;
        searchLoading = false;
        searchHasMore = false;
        searchLoadFailed = false;
        updateLoadFooter(searchFooter, false, false, false, false);
        if ("album".equals(searchKind)) {
            searchList.setAdapter(searchAlbumAdapter);
            searchStatus.setText(searchAlbums.isEmpty() ? "搜索专辑" : "共 " + searchAlbums.size() + " 张专辑");
        } else if ("singer".equals(searchKind)) {
            searchList.setAdapter(searchSingerAdapter);
            searchStatus.setText(searchSingers.isEmpty() ? "搜索歌手" : "共 " + searchSingers.size() + " 位歌手");
        } else if ("playlist".equals(searchKind)) {
            searchList.setAdapter(searchPlaylistAdapter);
            searchStatus.setText(searchPlaylists.isEmpty() ? "搜索歌单" : "共 " + searchPlaylists.size() + " 个歌单");
        } else {
            searchList.setAdapter(searchAdapter);
            searchStatus.setText(searchSongs.isEmpty() ? "搜索歌曲" : "共 " + searchSongs.size() + " 首");
        }
        refreshSearchPlayAll();
    }

    /** 热搜/历史：受 search.isShowHotSearch / search.isShowHistorySearch 控制（changes25 默认开，设置可关）。 */
    private void loadHotSearch() {
        if (searchInput != null && !searchInput.getText().toString().trim().isEmpty()) return;
        boolean showHot = store.getSettingBoolean("search.isShowHotSearch", true);
        boolean showHistory = store.getSettingBoolean("search.isShowHistorySearch", true)
                && !searchHistory().isEmpty();
        if (!showHot && !showHistory) {
            hideSuggest();
            return;
        }
        if (!showHot) {
            showSuggestSections(null);
            return;
        }
        final String source = searchSource;
        if (source.equals(hotCacheSource) && hotCacheWords != null) {
            showSuggestSections(hotCacheWords);
            return;
        }
        // 热榜还没回来先把历史摆出来，不让整块等网络
        if (showHistory) showSuggestSections(null);
        if (source.equals(hotLoadingSource)) return; // 获焦+点按双触发去重
        hotLoadingSource = source;
        new Thread(() -> {
            try {
                List<String> words = LxApi.hotSearch(source);
                hotCacheSource = source;
                hotCacheWords = words;
                ui(() -> {
                    if (source.equals(hotLoadingSource)) hotLoadingSource = "";
                    if (!source.equals(searchSource)) return;
                    if (!searchInput.getText().toString().trim().isEmpty()) return;
                    if (!store.getSettingBoolean("search.isShowHotSearch", true)) return;
                    showSuggestSections(words);
                });
            } catch (Exception ignored) {
                ui(() -> {
                    if (source.equals(hotLoadingSource)) hotLoadingSource = "";
                    if (!source.equals(searchSource)) return;
                    if (!searchInput.getText().toString().trim().isEmpty()) return;
                    showSuggestSections(null);
                });
            }
        }).start();
    }

    private void refreshSuggest() {
        if (searchInput == null || searchInput.getText().toString().trim().isEmpty()) {
            loadHotSearch();
        }
    }

    private List<String> searchHistory() {
        List<String> result = new ArrayList<>();
        try {
            String json = store.getSettingString("search.history", "[]");
            JsonArray arr = JsonParser.parseString(json).getAsJsonArray();
            for (int i = 0; i < arr.size(); i++) result.add(arr.get(i).getAsString());
        } catch (Exception ignored) {
        }
        return result;
    }

    private void addSearchHistory(String word) {
        if (word == null || word.trim().isEmpty()) return;
        List<String> history = searchHistory();
        history.remove(word.trim());
        history.add(0, word.trim());
        while (history.size() > 20) history.remove(history.size() - 1);
        JsonArray arr = new JsonArray();
        for (String item : history) arr.add(item);
        store.putSetting("search.history", arr.toString());
    }

    /** 删单条历史（历史 chip 长按）。 */
    private void removeSearchHistory(String word) {
        List<String> history = searchHistory();
        if (!history.remove(word)) return;
        JsonArray arr = new JsonArray();
        for (String item : history) arr.add(item);
        store.putSetting("search.history", arr.toString());
    }

    /** 点历史/热门/建议词条：填入搜索框并直接搜索。 */
    private void searchWord(String word) {
        suppressTip = true;
        searchInput.setText(word.trim());
        searchInput.setSelection(searchInput.getText().length());
        suppressTip = false;
        doSearch(true);
    }

    /** 输入建议（已防抖 400ms，序号守卫丢弃过期结果），失败静默。 */
    private void loadTipSearch(String text) {
        final String source = searchSource;
        final int seq = ++tipSeq;
        new Thread(() -> {
            try {
                List<String> words = LxApi.tipSearch(source, text);
                ui(() -> {
                    if (seq != tipSeq || !source.equals(searchSource)) return;
                    if (!text.equals(searchInput.getText().toString().trim())) return;
                    showSuggest("搜索建议", words);
                });
            } catch (Exception ignored) {
            }
        }).start();
    }

    /** 历史在上、热门在下（changes25 定版顺序）。 */
    private void showSuggestSections(List<String> hotWords) {
        if (suggestBox == null) return;
        suggestBox.removeAllViews();
        boolean any = false;
        if (store.getSettingBoolean("search.isShowHistorySearch", true)) {
            any |= addHistorySection(searchHistory());
        }
        if (hotWords != null && !hotWords.isEmpty()
                && store.getSettingBoolean("search.isShowHotSearch", true)) {
            any |= addHotSection(hotWords);
        }
        suggestBox.setVisibility(any ? View.VISIBLE : View.GONE);
        if (suggestScroll != null) {
            suggestScroll.setVisibility(any ? View.VISIBLE : View.GONE);
        }
    }

    /** 历史词条 chips（流式换行）：点搜、长按删单条、右上清空全部。 */
    private boolean addHistorySection(List<String> words) {
        List<String> shown = new ArrayList<>();
        for (String word : words) {
            if (word != null && !word.trim().isEmpty() && shown.size() < 20) {
                shown.add(word.trim());
            }
        }
        if (shown.isEmpty()) return false;
        LinearLayout titleRow = new LinearLayout(this);
        titleRow.setOrientation(LinearLayout.HORIZONTAL);
        titleRow.setGravity(Gravity.CENTER_VERTICAL);
        TextView titleView = new TextView(this);
        titleView.setText("历史搜索");
        titleView.setTextSize(sp(13));
        titleView.setTypeface(Typeface.DEFAULT_BOLD);
        titleView.setTextColor(TEXT_MAIN);
        titleView.setIncludeFontPadding(false);
        titleRow.addView(titleView,
                new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
        TextView clear = new TextView(this);
        clear.setText("清空全部");
        clear.setTextSize(sp(13));
        clear.setTextColor(primaryDark());
        clear.setIncludeFontPadding(false);
        clear.setPadding(dp(8), dp(2), dp(2), dp(2));
        clear.setOnClickListener(v -> {
            store.putSetting("search.history", "[]");
            refreshSuggest();
        });
        titleRow.addView(clear);
        suggestBox.addView(titleRow);
        LxSettingsUi.FlowLayout flow = new LxSettingsUi.FlowLayout(this, dp(8), dp(8));
        flow.setPadding(0, dp(8), 0, dp(6));
        for (String word : shown) {
            TextView chip = pillChipView(word, word);
            chip.setBackground(rounded(CHIP_BG, dp(14)));
            chip.setTextColor(TEXT_MAIN);
            chip.setOnClickListener(v -> searchWord(word));
            chip.setOnLongClickListener(v -> {
                removeSearchHistory(word);
                toast("已删除历史：" + word);
                refreshSuggest();
                return true;
            });
            flow.addView(chip);
        }
        suggestBox.addView(flow);
        return true;
    }

    /** 热门榜单：竖排序号列表（前三序号红色），最多 10 条，点搜。 */
    private boolean addHotSection(List<String> words) {
        List<String> shown = new ArrayList<>();
        for (String word : words) {
            if (word != null && !word.trim().isEmpty() && shown.size() < 10) {
                shown.add(word.trim());
            }
        }
        if (shown.isEmpty()) return false;
        TextView titleView = new TextView(this);
        titleView.setText("热门搜索");
        titleView.setTextSize(sp(13));
        titleView.setTypeface(Typeface.DEFAULT_BOLD);
        titleView.setTextColor(TEXT_MAIN);
        titleView.setIncludeFontPadding(false);
        titleView.setPadding(0, dp(8), 0, dp(2));
        suggestBox.addView(titleView);
        for (int i = 0; i < shown.size(); i++) {
            final String word = shown.get(i);
            LinearLayout row = new LinearLayout(this);
            row.setOrientation(LinearLayout.HORIZONTAL);
            row.setGravity(Gravity.CENTER_VERTICAL);
            row.setPadding(dp(2), dp(7), dp(2), dp(7));
            TextView rank = new TextView(this);
            rank.setText(String.valueOf(i + 1));
            rank.setTextSize(sp(14));
            rank.setTypeface(i < 3 ? Typeface.DEFAULT_BOLD : Typeface.DEFAULT);
            rank.setTextColor(i < 3 ? Color.rgb(230, 50, 50) : TEXT_SUB);
            rank.setGravity(Gravity.CENTER);
            rank.setIncludeFontPadding(false);
            row.addView(rank, new LinearLayout.LayoutParams(dp(26),
                    ViewGroup.LayoutParams.WRAP_CONTENT));
            TextView text = new TextView(this);
            text.setText(word);
            text.setTextSize(sp(14));
            text.setTextColor(TEXT_MAIN);
            text.setSingleLine(true);
            text.setEllipsize(TextUtils.TruncateAt.END);
            text.setIncludeFontPadding(false);
            row.addView(text, new LinearLayout.LayoutParams(0,
                    ViewGroup.LayoutParams.WRAP_CONTENT, 1));
            row.setOnClickListener(v -> searchWord(word));
            suggestBox.addView(row);
            if (i < shown.size() - 1) suggestBox.addView(divider());
        }
        return true;
    }

    private void showSuggest(String title, List<String> words) {
        if (suggestBox == null) return;
        suggestBox.removeAllViews();
        boolean any = addSuggestSection(title, words, false);
        suggestBox.setVisibility(any ? View.VISIBLE : View.GONE);
        if (suggestScroll != null) {
            suggestScroll.setVisibility(any ? View.VISIBLE : View.GONE);
        }
    }

    private boolean addSuggestSection(String title, List<String> words, boolean clearable) {
        if (words == null || words.isEmpty()) return false;
        LinearLayout titleRow = new LinearLayout(this);
        titleRow.setOrientation(LinearLayout.HORIZONTAL);
        titleRow.setGravity(Gravity.CENTER_VERTICAL);
        TextView titleView = new TextView(this);
        titleView.setText(title);
        titleView.setTextSize(sp(13));
        titleView.setTextColor(TEXT_SUB);
        titleRow.addView(titleView,
                new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
        if (clearable) {
            TextView clear = new TextView(this);
            clear.setText("清空历史");
            clear.setTextSize(sp(13));
            clear.setTextColor(primaryDark());
            clear.setPadding(dp(8), dp(2), dp(2), dp(2));
            clear.setOnClickListener(v -> {
                store.putSetting("search.history", "[]");
                refreshSuggest();
            });
            titleRow.addView(clear);
        }
        suggestBox.addView(titleRow);
        HorizontalScrollView scroll = new HorizontalScrollView(this);
        scroll.setHorizontalScrollBarEnabled(false);
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setPadding(0, dp(8), 0, dp(2));
        int shown = 0;
        for (String word : words) {
            if (word == null || word.trim().isEmpty() || shown >= 20) continue;
            shown++;
            TextView chip = pillChipView(word.trim(), word.trim());
            chip.setBackground(rounded(CHIP_BG, dp(4)));
            chip.setTextColor(TEXT_MAIN);
            chip.setOnClickListener(v -> searchWord(word));
            row.addView(chip, chipLp());
        }
        if (shown == 0) return false;
        scroll.addView(row);
        suggestBox.addView(scroll);
        return true;
    }

    private void hideSuggest() {
        tipSeq++;
        if (suggestBox != null) suggestBox.setVisibility(View.GONE);
        if (suggestScroll != null) suggestScroll.setVisibility(View.GONE);
    }

    private void doSearch(boolean firstPage) {
        String kw = searchInput.getText().toString().trim();
        if (kw.isEmpty()) {
            if (firstPage) toast("先输入关键词");
            return;
        }
        // 自动加载防并发/防无更多重复请求；首屏搜索可抢占在途请求（seq 作废旧回调）
        if (!firstPage && (searchLoading || !searchHasMore)) return;
        if (firstPage) {
            keyword = kw;
            searchPage = 1;
            addSearchHistory(kw);
            openSearchPage();
        }
        final String source = searchSource;
        final String word = keyword;
        final String kind = searchKind;
        final int pageNo = searchPage;
        final int seq = firstPage ? ++searchSeq : searchSeq;
        if (firstPage) {
            searchHasMore = false;
            searchLoadFailed = false;
        }
        searchLoading = true;
        updateLoadFooter(searchFooter, !firstPage, searchHasMore,
                !firstPage && searchDataSize() > 0, false);
        hideSuggest();
        setLoading(true);
        if (firstPage) searchStatus.setText("搜索中…");
        new Thread(() -> {
            try {
                if ("album".equals(kind)) {
                    List<LxApi.Album> result = LxApi.searchAlbum(source, word, pageNo, PAGE_LIMIT);
                    ui(() -> {
                        if (seq != searchSeq || !kind.equals(searchKind)
                                || !source.equals(searchSource) || !word.equals(keyword)) return;
                        setLoading(false);
                        searchLoading = false;
                        searchLoadFailed = false;
                        if (pageNo == 1) {
                            searchAlbums.clear();
                            searchAlbumRows.clear();
                        }
                        if (result != null) {
                            for (LxApi.Album album : result) {
                                searchAlbums.add(album);
                                LxPlaylist row = new LxPlaylist();
                                row.id = album.id;
                                row.name = album.name;
                                row.img = album.img;
                                row.desc = album.singer;
                                row.source = album.source;
                                row.total = album.total;
                                row.playCount = "";
                                searchAlbumRows.add(row);
                            }
                        }
                        searchAlbumAdapter.notifyDataSetChanged();
                        searchPage = pageNo + 1;
                        // 分页判断语义不变：满 PAGE_LIMIT 才认为还有下一页
                        searchHasMore = result != null && result.size() >= PAGE_LIMIT;
                        searchStatus.setText("共 " + searchAlbums.size() + " 张专辑（点击看歌曲）");
                        updateLoadFooter(searchFooter, false, searchHasMore,
                                !searchAlbums.isEmpty(), false);
                    });
                } else if ("singer".equals(kind)) {
                    List<LxApi.Singer> result = LxApi.searchSinger(source, word, pageNo, PAGE_LIMIT);
                    ui(() -> {
                        if (seq != searchSeq || !kind.equals(searchKind)
                                || !source.equals(searchSource) || !word.equals(keyword)) return;
                        setLoading(false);
                        searchLoading = false;
                        searchLoadFailed = false;
                        if (pageNo == 1) {
                            searchSingers.clear();
                            searchSingerRows.clear();
                        }
                        if (result != null) {
                            for (LxApi.Singer singer : result) {
                                searchSingers.add(singer);
                                LxPlaylist row = new LxPlaylist();
                                row.id = singer.id;
                                row.name = singer.name;
                                row.img = singer.img;
                                row.desc = singer.desc;
                                row.source = singer.source;
                                row.total = singer.songCount;
                                row.playCount = "";
                                searchSingerRows.add(row);
                            }
                        }
                        searchSingerAdapter.notifyDataSetChanged();
                        searchPage = pageNo + 1;
                        searchHasMore = result != null && result.size() >= PAGE_LIMIT;
                        searchStatus.setText("共 " + searchSingers.size() + " 位歌手（点击看歌曲）");
                        updateLoadFooter(searchFooter, false, searchHasMore,
                                !searchSingers.isEmpty(), false);
                    });
                } else if ("playlist".equals(kind)) {
                    List<LxPlaylist> result = LxApi.searchSongList(source, word, pageNo, PAGE_LIMIT);
                    ui(() -> {
                        if (seq != searchSeq || !kind.equals(searchKind)
                                || !source.equals(searchSource) || !word.equals(keyword)) return;
                        setLoading(false);
                        searchLoading = false;
                        searchLoadFailed = false;
                        if (pageNo == 1) searchPlaylists.clear();
                        if (result != null) searchPlaylists.addAll(result);
                        searchPlaylistAdapter.notifyDataSetChanged();
                        searchPage = pageNo + 1;
                        searchHasMore = result != null && result.size() >= PAGE_LIMIT;
                        searchStatus.setText(searchPlaylists.isEmpty()
                                ? "没搜到歌单" : "共 " + searchPlaylists.size() + " 个歌单（点击看歌曲）");
                        updateLoadFooter(searchFooter, false, searchHasMore,
                                !searchPlaylists.isEmpty(), false);
                    });
                } else {
                    List<LxSong> result = LxApi.search(source, word, pageNo, PAGE_LIMIT);
                    ui(() -> {
                        if (seq != searchSeq || !kind.equals(searchKind)
                                || !source.equals(searchSource) || !word.equals(keyword)) return;
                        setLoading(false);
                        searchLoading = false;
                        searchLoadFailed = false;
                        if (pageNo == 1) searchSongs.clear();
                        if (result != null) searchSongs.addAll(result);
                        searchAdapter.notifyDataSetChanged();
                        searchPage = pageNo + 1;
                        searchHasMore = result != null && result.size() >= PAGE_LIMIT;
                        searchStatus.setText("共 " + searchSongs.size() + " 首");
                        updateLoadFooter(searchFooter, false, searchHasMore,
                                !searchSongs.isEmpty(), false);
                    });
                }
            } catch (Exception e) {
                ui(() -> {
                    if (seq != searchSeq) return;
                    setLoading(false);
                    searchLoading = false;
                    if (firstPage) {
                        searchHasMore = false;
                        if (kind.equals(searchKind)) {
                            searchStatus.setText("搜索失败：" + msg(e));
                        }
                        updateLoadFooter(searchFooter, false, false, false, false);
                    } else {
                        // 自动加载失败保留 hasMore 与页码，下滑可重试同一页；
                        // 4 秒退避防停在底部时滚动回调连环重发
                        searchLoadFailed = true;
                        searchRetryAfter = System.currentTimeMillis() + 4000L;
                        updateLoadFooter(searchFooter, false, searchHasMore,
                                searchDataSize() > 0, true);
                    }
                });
            }
        }).start();
    }

    // ------------------------------------------------------------------ 歌单页

    private View buildPlaylistPage() {
        LinearLayout page = pageLayout();
        // 筛选栏一行（高 38）：平台下拉（最左）+ 竖分割线 + SortTab 排序横滚
        // + 竖分割线 + 当前标签钮；切平台重置排序为该平台官方首项、标签回默认（官方 Content 语义）
        LinearLayout filterBar = new LinearLayout(this);
        filterBar.setOrientation(LinearLayout.HORIZONTAL);
        filterBar.setGravity(Gravity.CENTER_VERTICAL);
        playlistSourceBtn = buildSourceDropdown(playlistSource, code -> {
            playlistSource = code;
            playlistSortId = defaultSortId(code);
            playlistTagId = "";
            playlistTagName = "默认";
            rebuildPlaylistSortChips();
            refreshPlaylistTagBtn();
            loadPlaylists(true);
        });
        filterBar.addView(playlistSourceBtn, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, dp(38)));
        filterBar.addView(vDivider());
        playlistSortChips = new LinearLayout(this);
        playlistSortChips.setOrientation(LinearLayout.HORIZONTAL);
        playlistSortChips.setPadding(dp(6), 0, dp(6), 0);
        HorizontalScrollView sortScroll = scrollWrap(playlistSortChips);
        filterBar.addView(sortScroll, new LinearLayout.LayoutParams(0, dp(38), 1));
        filterBar.addView(vDivider());
        playlistTagBtn = new TextView(this);
        playlistTagBtn.setTextSize(sp(14));
        playlistTagBtn.setTextColor(TEXT_MAIN);
        playlistTagBtn.setGravity(Gravity.CENTER);
        playlistTagBtn.setSingleLine(true);
        playlistTagBtn.setIncludeFontPadding(false);
        playlistTagBtn.setPadding(dp(12), 0, dp(14), 0);
        playlistTagBtn.setOnClickListener(v -> showPlaylistTagDialog());
        filterBar.addView(playlistTagBtn, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, dp(38)));
        page.addView(filterBar);
        page.addView(divider());
        rebuildPlaylistSortChips();
        refreshPlaylistTagBtn();

        playlistStatus = statusView();
        page.addView(playlistStatus);
        // 三列卡片：ListView 每行三张卡（适配器 MODE_GRID），卡片自带点击；
        // 无分割线靠卡片间距，左右边距 12
        playlistList = new ListView(this);
        styleCardList(playlistList);
        playlistAdapter = new PlaylistAdapter(playlists, PlaylistAdapter.MODE_GRID);
        playlistFooter = buildLoadFooter();
        playlistList.addFooterView(playlistFooter.root, null, false);
        playlistList.setAdapter(playlistAdapter);
        attachAutoLoad(playlistList, 3, () -> {
            if (!playlistLoading && playlistHasMore && !playlists.isEmpty()
                    && System.currentTimeMillis() >= playlistRetryAfter) {
                loadPlaylists(false);
            }
        });
        page.addView(playlistList, weightLp());
        return page;
    }

    /** 各平台官方排序表（musicSdk sortList：{id, 显示名}，首项为默认）。 */
    private static String[][] sortOptions(String source) {
        if ("kg".equals(source)) {
            return new String[][]{{"5", "推荐"}, {"6", "最热"}, {"7", "最新"}, {"3", "热藏"}, {"8", "飙升"}};
        }
        if ("tx".equals(source)) {
            return new String[][]{{"-1", "推荐"}, {"3", "最热"}, {"2", "最新"}};
        }
        if ("wy".equals(source)) {
            return new String[][]{{"hot", "最热"}};
        }
        if ("mg".equals(source)) {
            return new String[][]{{"15127315", "推荐"}};
        }
        return new String[][]{{"new", "最新"}, {"hot", "最热"}}; // kw
    }

    private static String defaultSortId(String source) {
        return sortOptions(source)[0][0];
    }

    private void rebuildPlaylistSortChips() {
        if (playlistSortChips == null) return;
        playlistSortChips.removeAllViews();
        for (String[] option : sortOptions(playlistSource)) {
            final String sortId = option[0];
            TextView chip = chipView(option[1], sortId);
            chip.setOnClickListener(v -> {
                if (sortId.equals(playlistSortId)) return;
                playlistSortId = sortId;
                refreshTabChips(playlistSortChips, sortId);
                loadPlaylists(true);
            });
            playlistSortChips.addView(chip);
        }
        refreshTabChips(playlistSortChips, playlistSortId);
    }

    private void refreshPlaylistTagBtn() {
        if (playlistTagBtn != null) playlistTagBtn.setText(playlistTagName + " ▾");
    }

    /**
     * 歌单分类标签弹窗（官方 TagList 抽屉的弹窗版）：默认 / 热门 / 各分组，
     * 标签钮圆角 4、字号 13、内边距 12/8（TagGroup），选中主题色字。
     * 数据走 LxApi.songListTags(source)（同步、子线程，见 changes9_notes_A.md 接口约定），
     * 按平台缓存；加载失败只提示并保留默认，不影响列表。
     */
    private void showPlaylistTagDialog() {
        final String source = playlistSource;
        if (source.equals(playlistTagsSource) && playlistTagGroups != null) {
            showPlaylistTagDialogWith(source, playlistTagGroups);
            return;
        }
        if (playlistTagsLoading) {
            toast("分类加载中…");
            return;
        }
        playlistTagsLoading = true;
        toast("加载分类中…");
        new Thread(() -> {
            try {
                JsonObject root = com.google.gson.JsonParser.parseString(LxApi.songListTags(source).toString()).getAsJsonObject();
                List<PlaylistTagGroup> groups = parsePlaylistTags(root);
                ui(() -> {
                    playlistTagsLoading = false;
                    if (!source.equals(playlistSource)) return;
                    playlistTagsSource = source;
                    playlistTagGroups = groups;
                    showPlaylistTagDialogWith(source, groups);
                });
            } catch (Exception e) {
                ui(() -> {
                    playlistTagsLoading = false;
                    toast("分类加载失败：" + msg(e));
                });
            }
        }).start();
    }

    /**
     * 解析标签结构（官方 TagInfo）：{tags:[{name,list:[{id,name,parent_id,parent_name,source}]}],
     * hotTag:[{id,name,...}], source}；兼容任务约定的 {tags:[{id,name}], hotTags:[{id,name}]} 扁平形。
     */
    private static List<PlaylistTagGroup> parsePlaylistTags(JsonObject root) {
        List<PlaylistTagGroup> groups = new ArrayList<>();
        if (root == null) return groups;
        // 热门组：官方 hotTag / 约定 hotTags
        List<String[]> hot = parseTagItems(root, "hotTag");
        if (hot.isEmpty()) hot = parseTagItems(root, "hotTags");
        if (!hot.isEmpty()) {
            PlaylistTagGroup group = new PlaylistTagGroup();
            group.name = "热门";
            group.tags.addAll(hot);
            groups.add(group);
        }
        try {
            if (root.has("tags") && root.get("tags").isJsonArray()) {
                JsonArray tags = root.getAsJsonArray("tags");
                List<String[]> flat = new ArrayList<>();
                for (int i = 0; i < tags.size(); i++) {
                    if (!tags.get(i).isJsonObject()) continue;
                    JsonObject item = tags.get(i).getAsJsonObject();
                    if (item.has("list") && item.get("list").isJsonArray()) {
                        PlaylistTagGroup group = new PlaylistTagGroup();
                        group.name = jsonStr(item, "name");
                        JsonArray list = item.getAsJsonArray("list");
                        for (int j = 0; j < list.size(); j++) {
                            if (!list.get(j).isJsonObject()) continue;
                            JsonObject tag = list.get(j).getAsJsonObject();
                            String id = jsonStr(tag, "id");
                            String name = jsonStr(tag, "name");
                            if (!name.isEmpty()) group.tags.add(new String[]{id, name});
                        }
                        if (!group.tags.isEmpty()) groups.add(group);
                    } else {
                        String id = jsonStr(item, "id");
                        String name = jsonStr(item, "name");
                        if (!name.isEmpty()) flat.add(new String[]{id, name});
                    }
                }
                if (!flat.isEmpty()) {
                    PlaylistTagGroup group = new PlaylistTagGroup();
                    group.name = "分类";
                    group.tags.addAll(flat);
                    groups.add(group);
                }
            }
        } catch (Exception ignored) {
        }
        return groups;
    }

    private static List<String[]> parseTagItems(JsonObject root, String key) {
        List<String[]> result = new ArrayList<>();
        try {
            if (root.has(key) && root.get(key).isJsonArray()) {
                JsonArray arr = root.getAsJsonArray(key);
                for (int i = 0; i < arr.size(); i++) {
                    if (!arr.get(i).isJsonObject()) continue;
                    JsonObject tag = arr.get(i).getAsJsonObject();
                    String name = jsonStr(tag, "name");
                    if (!name.isEmpty()) result.add(new String[]{jsonStr(tag, "id"), name});
                }
            }
        } catch (Exception ignored) {
        }
        return result;
    }

    private void showPlaylistTagDialogWith(String source, List<PlaylistTagGroup> groups) {
        if (!alive()) return;
        ScrollView scroll = new ScrollView(this);
        scroll.setVerticalScrollBarEnabled(false);
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setPadding(dp(16), dp(8), dp(16), dp(16));
        scroll.addView(box);
        final AlertDialog[] dialogRef = new AlertDialog[1];
        // 默认组（官方 TagList 首组：默认，id 空）
        addTagGroup(box, "", java.util.Collections.singletonList(new String[]{"", "默认"}),
                source, dialogRef);
        for (PlaylistTagGroup group : groups) {
            addTagGroup(box, group.name, group.tags, source, dialogRef);
        }
        if (groups.isEmpty()) {
            TextView empty = new TextView(this);
            empty.setText("该平台暂无分类");
            empty.setTextSize(sp(14));
            empty.setTextColor(TEXT_SUB);
            empty.setPadding(0, dp(12), 0, dp(12));
            box.addView(empty);
        }
        dialogRef[0] = new RoundedDialogBuilder()
                .setTitle("歌单类别")
                .setView(scroll)
                .setNegativeButton("取消", null)
                .create();
        dialogRef[0].show();
    }

    private void addTagGroup(LinearLayout box, String groupName, List<String[]> tags,
                             String source, AlertDialog[] dialogRef) {
        if (groupName != null && !groupName.isEmpty()) {
            TextView title = new TextView(this);
            title.setText(groupName);
            title.setTextSize(sp(14));
            title.setTextColor(TEXT_SUB);
            title.setPadding(0, dp(15), 0, dp(10));
            box.addView(title);
        }
        LxSettingsUi.FlowLayout flow = new LxSettingsUi.FlowLayout(this, dp(10), dp(10));
        for (String[] tag : tags) {
            final String tagId = tag[0];
            final String tagName = tag[1];
            boolean selected = tagId.equals(playlistTagId) && source.equals(playlistSource);
            TextView chip = pillChipView(tagName, tagId);
            chip.setBackground(rounded(CHIP_BG, dp(4)));
            chip.setTextColor(selected ? primary() : TEXT_MAIN);
            if (selected) chip.setTypeface(Typeface.DEFAULT_BOLD);
            chip.setOnClickListener(v -> {
                if (dialogRef[0] != null) dialogRef[0].dismiss();
                if (!source.equals(playlistSource)) return;
                if (tagId.equals(playlistTagId)) return;
                playlistTagId = tagId;
                playlistTagName = tagName;
                refreshPlaylistTagBtn();
                loadPlaylists(true);
            });
            flow.addView(chip);
        }
        box.addView(flow);
    }

    private void loadPlaylists(boolean firstPage) {
        if (!firstPage && (playlistLoading || !playlistHasMore)) return;
        if (firstPage) playlistPage = 1;
        final String source = playlistSource;
        final String tagId = playlistTagId;
        final String sortId = playlistSortId;
        final int pageNo = playlistPage;
        final int seq = firstPage ? ++playlistSeq : playlistSeq;
        if (firstPage) {
            playlistHasMore = false;
            playlistLoadFailed = false;
        }
        playlistLoading = true;
        updateLoadFooter(playlistFooter, !firstPage, playlistHasMore,
                !firstPage && !playlists.isEmpty(), false);
        setLoading(true);
        if (firstPage) playlistStatus.setText("加载歌单中…");
        new Thread(() -> {
            try {
                // 筛选版接口（同步子线程调用）；分页保持同一 tag/sort
                List<LxPlaylist> result = LxApi.songLists(source, tagId, sortId, pageNo);
                ui(() -> {
                    if (seq != playlistSeq || !source.equals(playlistSource)
                            || !tagId.equals(playlistTagId)
                            || !sortId.equals(playlistSortId)) return;
                    setLoading(false);
                    playlistLoading = false;
                    playlistLoadFailed = false;
                    playlistLoaded = true;
                    if (pageNo == 1) playlists.clear();
                    if (result != null) playlists.addAll(result);
                    playlistAdapter.notifyDataSetChanged();
                    playlistPage = pageNo + 1;
                    // 分页判断语义不变：该接口页大小未知，结果非空即认为可能还有下一页，
                    // 返回空页后 hasMore=false 显示「没有更多了」且不再请求
                    playlistHasMore = result != null && !result.isEmpty();
                    playlistStatus.setText("共 " + playlists.size() + " 个歌单"
                            + (tagId.isEmpty() ? "" : " · " + playlistTagName));
                    updateLoadFooter(playlistFooter, false, playlistHasMore,
                            !playlists.isEmpty(), false);
                });
            } catch (Exception e) {
                ui(() -> {
                    if (seq != playlistSeq) return;
                    setLoading(false);
                    playlistLoading = false;
                    if (firstPage) {
                        playlistHasMore = false;
                        playlistStatus.setText("歌单加载失败：" + msg(e));
                        updateLoadFooter(playlistFooter, false, false, false, false);
                    } else {
                        playlistLoadFailed = true;
                        playlistRetryAfter = System.currentTimeMillis() + 4000L;
                        updateLoadFooter(playlistFooter, false, playlistHasMore,
                                !playlists.isEmpty(), true);
                    }
                });
            }
        }).start();
    }

    // ------------------------------------------------------------------ 排行榜页

    private View buildBoardPage() {
        LinearLayout page = pageLayout();
        // 紧凑栏一行（高 38）：左平台下拉，右侧留空；榜单数仍走下方 boardStatus 独立行
        LinearLayout boardBar = new LinearLayout(this);
        boardBar.setOrientation(LinearLayout.HORIZONTAL);
        boardBar.setGravity(Gravity.CENTER_VERTICAL);
        boardSourceBtn = buildSourceDropdown(boardSource, code -> {
            boardSource = code;
            loadBoards();
        });
        boardBar.addView(boardSourceBtn, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, dp(38)));
        page.addView(boardBar, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(38)));
        page.addView(divider());
        boardStatus = statusView();
        page.addView(boardStatus);
        // 榜单卡片化：封面 + 榜名 + 副信息 + 箭头，卡片自带点击（适配器 MODE_BOARD）
        ListView list = new ListView(this);
        styleCardList(list);
        boardAdapter = new PlaylistAdapter(boards, PlaylistAdapter.MODE_BOARD);
        list.setAdapter(boardAdapter);
        pauseCoverOnScroll(list);
        page.addView(list, weightLp());
        return page;
    }

    private void loadBoards() {
        final String source = boardSource;
        final int seq = ++boardSeq;
        setLoading(true);
        boardStatus.setText("加载排行榜中…");
        new Thread(() -> {
            try {
                List<LxPlaylist> result = LxApi.boards(source);
                ui(() -> {
                    // 切平台后旧榜单回调不得覆盖新平台列表/状态
                    if (seq != boardSeq || !source.equals(boardSource)) return;
                    setLoading(false);
                    boardLoaded = true;
                    boards.clear();
                    if (result != null) boards.addAll(result);
                    boardAdapter.notifyDataSetChanged();
                    boardStatus.setText("共 " + boards.size() + " 个榜单");
                });
            } catch (Exception e) {
                ui(() -> {
                    if (seq != boardSeq || !source.equals(boardSource)) return;
                    setLoading(false);
                    boardStatus.setText("排行榜加载失败：" + msg(e));
                });
            }
        }).start();
    }

    // ------------------------------------------------------------------ 详情页

    private LinearLayout buildDetailPage() {
        LinearLayout page = new LinearLayout(this);
        page.setOrientation(LinearLayout.VERTICAL);
        page.setBackgroundColor(pageBg());
        // 详情顶栏与主页顶栏同高 42：返回 + 标题
        LinearLayout bar = new LinearLayout(this);
        bar.setOrientation(LinearLayout.HORIZONTAL);
        bar.setGravity(Gravity.CENTER_VERTICAL);
        bar.setBackgroundColor(surfaceBarBg());
        bar.setPadding(dp(4), 0, dp(16), 0);
        Button back = new Button(this);
        back.setText("‹ 返回");
        back.setTextColor(primaryDark());
        back.setTextSize(sp(15));
        back.setBackgroundColor(Color.TRANSPARENT);
        back.setAllCaps(false);
        back.setSingleLine(true);
        back.setIncludeFontPadding(false);
        back.setMinWidth(0);
        back.setMinimumWidth(0);
        back.setMinHeight(0);
        back.setMinimumHeight(0);
        back.setPadding(dp(8), 0, dp(8), 0);
        back.setOnClickListener(v -> closeDetail());
        bar.addView(back, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, dp(42)));
        detailTitle = new TextView(this);
        detailTitle.setTextSize(sp(16));
        detailTitle.setTypeface(Typeface.DEFAULT_BOLD);
        detailTitle.setTextColor(TEXT_MAIN);
        detailTitle.setSingleLine(true);
        detailTitle.setEllipsize(TextUtils.TruncateAt.END);
        detailTitle.setIncludeFontPadding(false);
        LinearLayout.LayoutParams titleLp = new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1);
        titleLp.leftMargin = dp(4);
        bar.addView(detailTitle, titleLp);
        page.addView(bar, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(42)));
        page.addView(divider());
        // 状态行：计数文案 + 「▶ 播放全部」+（已下载）「批量删除」
        detailStatus = statusView();
        detailStatus.setPadding(dp(16), dp(7), dp(8), dp(7));
        LinearLayout detailStatusRow = new LinearLayout(this);
        detailStatusRow.setOrientation(LinearLayout.HORIZONTAL);
        detailStatusRow.setGravity(Gravity.CENTER_VERTICAL);
        detailStatusRow.setPadding(0, 0, dp(12), 0);
        detailStatusRow.addView(detailStatus,
                new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
        detailBatchBtn = smallActionButton("批量删除");
        detailBatchBtn.setVisibility(View.GONE);
        detailBatchBtn.setOnClickListener(v -> enterDownloadMultiSelect());
        detailStatusRow.addView(detailBatchBtn);
        detailPlayAllBtn = smallActionButton("▶ 播放全部");
        detailPlayAllBtn.setVisibility(View.GONE);
        detailPlayAllBtn.setOnClickListener(v -> {
            if (!detailSongs.isEmpty() && !downloadMultiSelect) playSong(detailSongs, 0);
        });
        detailStatusRow.addView(detailPlayAllBtn);
        page.addView(detailStatusRow);
        // 本地音乐目录行（仅 local 详情）：添加目录 + 已添加数 + 清除
        detailLocalRow = new LinearLayout(this);
        detailLocalRow.setOrientation(LinearLayout.HORIZONTAL);
        detailLocalRow.setGravity(Gravity.CENTER_VERTICAL);
        detailLocalRow.setPadding(dp(8), dp(2), dp(12), dp(6));
        detailLocalRow.setVisibility(View.GONE);
        detailLocalDirBtn = smallActionButton("＋ 添加目录");
        detailLocalDirBtn.setOnClickListener(v -> pickLocalTree());
        detailLocalDirBtn.setOnLongClickListener(v -> {
            clearLocalDirs();
            return true;
        });
        detailLocalRow.addView(detailLocalDirBtn);
        detailLocalDirInfo = new TextView(this);
        detailLocalDirInfo.setTextSize(sp(12));
        detailLocalDirInfo.setTextColor(TEXT_SUB);
        detailLocalDirInfo.setSingleLine(true);
        detailLocalDirInfo.setEllipsize(TextUtils.TruncateAt.END);
        detailLocalDirInfo.setIncludeFontPadding(false);
        LinearLayout.LayoutParams localInfoLp = new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1);
        localInfoLp.leftMargin = dp(10);
        detailLocalRow.addView(detailLocalDirInfo, localInfoLp);
        detailLocalDirClear = smallActionButton("清除");
        detailLocalDirClear.setVisibility(View.GONE);
        detailLocalDirClear.setOnClickListener(v -> clearLocalDirs());
        detailLocalRow.addView(detailLocalDirClear);
        page.addView(detailLocalRow);
        // 已下载多选条（批量删除模式才显示）：全选 / 删除所选(N) / 取消
        detailMultiBar = new LinearLayout(this);
        detailMultiBar.setOrientation(LinearLayout.HORIZONTAL);
        detailMultiBar.setGravity(Gravity.CENTER_VERTICAL);
        detailMultiBar.setPadding(dp(8), dp(2), dp(12), dp(6));
        detailMultiBar.setVisibility(View.GONE);
        TextView multiAllBtn = smallActionButton("全选");
        multiAllBtn.setOnClickListener(v -> toggleSelectAllDownloads());
        detailMultiBar.addView(multiAllBtn);
        View multiSpacer = new View(this);
        detailMultiBar.addView(multiSpacer,
                new LinearLayout.LayoutParams(0, dp(1), 1));
        detailMultiDeleteBtn = smallActionButton("删除所选(0)");
        detailMultiDeleteBtn.setTextColor(Color.rgb(220, 53, 53));
        detailMultiDeleteBtn.setOnClickListener(v -> deleteSelectedDownloads());
        detailMultiBar.addView(detailMultiDeleteBtn);
        TextView multiCancelBtn = smallActionButton("取消");
        multiCancelBtn.setOnClickListener(v -> exitDownloadMultiSelect());
        detailMultiBar.addView(multiCancelBtn);
        page.addView(detailMultiBar);
        detailList = songListView(detailSongs, () -> detailAdapter);
        detailAdapter = new SongAdapter(detailSongs);
        detailAdapter.menuSupplier = () -> detailAdapter;
        detailFooter = buildLoadFooter();
        detailList.addFooterView(detailFooter.root, null, false);
        detailList.setAdapter(detailAdapter);
        attachAutoLoad(detailList, 6, () -> {
            // 只有榜单/歌手详情有分页；歌单/专辑详情一次拉全，到底只显示「没有更多了」
            if (!detailLoading && detailHasMore && !detailSongs.isEmpty()
                    && ("board".equals(detailKind) || "singer".equals(detailKind))
                    && System.currentTimeMillis() >= detailRetryAfter) {
                loadDetail(false);
            }
        });
        page.addView(detailList, weightLp());
        return page;
    }

    /**
     * 详情页动作钮可见性统一刷新：播放全部（有歌且非多选）、批量删除
     * （仅已下载有歌且非多选）、本地目录行（仅本地音乐）、多选条与所选计数。
     * 各 loadDetail 分支经 updateLoadFooter(detailFooter…) 钩子走到这里，
     * 开/关详情与多选操作也显式调用，防状态串页。
     */
    private void refreshDetailActions() {
        if (detailPlayAllBtn == null) return;
        boolean hasSongs = !detailSongs.isEmpty();
        detailPlayAllBtn.setVisibility(hasSongs && !downloadMultiSelect
                ? View.VISIBLE : View.GONE);
        if (detailBatchBtn != null) {
            detailBatchBtn.setVisibility("download".equals(detailKind) && hasSongs
                    && !downloadMultiSelect ? View.VISIBLE : View.GONE);
        }
        if (detailLocalRow != null) {
            boolean local = "local".equals(detailKind);
            detailLocalRow.setVisibility(local ? View.VISIBLE : View.GONE);
            if (local) {
                int dirs = localDirs().size();
                detailLocalDirInfo.setText(dirs > 0
                        ? "已添加 " + dirs + " 个目录（只扫这些目录）"
                        : "未添加目录时扫描全部本地音乐");
                detailLocalDirClear.setVisibility(dirs > 0 ? View.VISIBLE : View.GONE);
            }
        }
        if (detailMultiBar != null) {
            detailMultiBar.setVisibility(downloadMultiSelect ? View.VISIBLE : View.GONE);
            if (detailMultiDeleteBtn != null) {
                detailMultiDeleteBtn.setText("删除所选(" + downloadSelectedIds.size() + ")");
            }
        }
    }

    private void enterDownloadMultiSelect() {
        if (!"download".equals(detailKind) || detailSongs.isEmpty()) return;
        downloadMultiSelect = true;
        downloadSelectedIds.clear();
        refreshDetailActions();
        if (detailAdapter != null) detailAdapter.notifyDataSetChanged();
    }

    /** 退出多选并清勾选（切页/关详情/返回/删完都走这里，防串页）。 */
    private void exitDownloadMultiSelect() {
        if (!downloadMultiSelect && downloadSelectedIds.isEmpty()) {
            refreshDetailActions();
            return;
        }
        downloadMultiSelect = false;
        downloadSelectedIds.clear();
        refreshDetailActions();
        if (detailAdapter != null) detailAdapter.notifyDataSetChanged();
    }

    /** 多选勾选键：下载项 id（空 id 时退化为下标，防误勾整表）。 */
    private String downloadSelectKey(int position) {
        if (position < 0 || position >= downloadItems.size()) return "";
        String id = downloadItems.get(position).id;
        return id == null || id.isEmpty() ? "idx:" + position : id;
    }

    private void toggleDownloadSelected(int position) {
        String key = downloadSelectKey(position);
        if (key.isEmpty()) return;
        if (!downloadSelectedIds.remove(key)) downloadSelectedIds.add(key);
        refreshDetailActions();
        if (detailAdapter != null) detailAdapter.notifyDataSetChanged();
    }

    private void toggleSelectAllDownloads() {
        if (downloadSelectedIds.size() >= downloadItems.size()
                && !downloadItems.isEmpty()) {
            downloadSelectedIds.clear();
        } else {
            for (int i = 0; i < downloadItems.size(); i++) {
                String key = downloadSelectKey(i);
                if (!key.isEmpty()) downloadSelectedIds.add(key);
            }
        }
        refreshDetailActions();
        if (detailAdapter != null) detailAdapter.notifyDataSetChanged();
    }

    /** 批量删除所选下载：确认后逐个 LxDownload.delete，删完刷新列表/计数并退出多选。 */
    private void deleteSelectedDownloads() {
        if (downloadSelectedIds.isEmpty()) {
            toast("先勾选要删除的歌曲");
            return;
        }
        final List<LxDownload.Item> targets = new ArrayList<>();
        for (int i = 0; i < downloadItems.size(); i++) {
            if (downloadSelectedIds.contains(downloadSelectKey(i))) {
                targets.add(downloadItems.get(i));
            }
        }
        if (targets.isEmpty()) {
            exitDownloadMultiSelect();
            return;
        }
        new RoundedDialogBuilder()
                .setTitle("批量删除")
                .setMessage("确定删除所选 " + targets.size() + " 首已下载歌曲的本地文件？")
                .setPositiveButton("删除", (dialog, which) -> {
                    int ok = 0;
                    for (LxDownload.Item item : targets) {
                        try {
                            if (LxDownload.delete(this, item)) ok++;
                        } catch (Exception ignored) {
                        }
                    }
                    toast("已删除 " + ok + " 首"
                            + (ok < targets.size() ? "，失败 " + (targets.size() - ok) + " 首" : ""));
                    exitDownloadMultiSelect();
                    if ("download".equals(detailKind)) loadDetail(true);
                    refreshMyCounts();
                })
                .setNegativeButton("取消", null)
                .show();
    }

    // ---------- 本地音乐自定义目录（settings 键 local.dirs，JSON 数组） ----------

    private List<String> localDirs() {
        List<String> result = new ArrayList<>();
        try {
            String json = store.getSettingString("local.dirs", "[]");
            JsonArray arr = JsonParser.parseString(json).getAsJsonArray();
            for (int i = 0; i < arr.size(); i++) {
                String uri = arr.get(i).getAsString();
                if (uri != null && !uri.trim().isEmpty() && !result.contains(uri)) {
                    result.add(uri);
                }
            }
        } catch (Exception ignored) {
        }
        return result;
    }

    private void saveLocalDirs(List<String> dirs) {
        JsonArray arr = new JsonArray();
        for (String uri : dirs) arr.add(uri);
        store.putSetting("local.dirs", arr.toString());
    }

    /** 系统目录选择器选本地音乐目录（SAF tree，持久化只读授权）。 */
    private void pickLocalTree() {
        Intent intent = new Intent(Intent.ACTION_OPEN_DOCUMENT_TREE);
        intent.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION
                | Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION);
        try {
            startActivityForResult(intent, REQ_LOCAL_TREE);
        } catch (Exception e) {
            toast("没有可用的文件选择器");
        }
    }

    /** 清除全部已添加目录（释放持久授权），回退扫描全部本地音乐并刷新。 */
    private void clearLocalDirs() {
        List<String> dirs = localDirs();
        if (dirs.isEmpty()) return;
        for (String uri : dirs) {
            try {
                getContentResolver().releasePersistableUriPermission(
                        Uri.parse(uri), Intent.FLAG_GRANT_READ_URI_PERMISSION);
            } catch (Exception ignored) {
            }
        }
        saveLocalDirs(new ArrayList<>());
        toast("已清除添加的目录");
        refreshDetailActions();
        if ("local".equals(detailKind)) loadDetail(true);
    }

    private void openDetail(String kind, String source, String id, String title) {
        openDetail(kind, source, id, title, null);
    }

    private void openDetail(String kind, String source, String id, String title, LxApi.Singer singer) {
        ensureDetailPage();
        exitDownloadMultiSelect();
        // 从搜索结果进详情：searchOpen 保持 true，详情只是盖在搜索页上，
        // 关详情（返回键/顶栏返回）即回到搜索结果，而不是主页标签。
        detailFromSearch = searchOpen;
        detailKind = kind;
        detailAdapter.rankColors = "board".equals(kind);
        detailSinger = singer;
        detailSource = source == null ? "" : source;
        detailId = id == null ? "" : id;
        detailPageNo = 1;
        detailTitle.setText(title == null ? "" : title);
        detailSongs.clear();
        detailAdapter.notifyDataSetChanged();
        detailSeq++;
        detailLoading = false;
        detailHasMore = false;
        detailLoadFailed = false;
        updateLoadFooter(detailFooter, false, false, false, false);
        detailPage.setVisibility(View.VISIBLE);
        searchRow.setVisibility(View.GONE);
        bottomNav.setVisibility(View.GONE);
        refreshDetailActions();
        loadDetail(true);
    }

    private void closeDetail() {
        exitDownloadMultiSelect();
        if (detailPage == null || detailPage.getVisibility() != View.VISIBLE) {
            detailFromSearch = false;
            return;
        }
        // 作废在途详情请求，旧回调不得在关页/切页后回填或误清新页 loading
        detailSeq++;
        detailLoading = false;
        detailHasMore = false;
        detailLoadFailed = false;
        updateLoadFooter(detailFooter, false, false, false, false);
        detailPage.setVisibility(View.GONE);
        searchRow.setVisibility(View.VISIBLE);
        bottomNav.setVisibility(View.VISIBLE);
        detailKind = "";
        refreshDetailActions();
        if (detailFromSearch && searchOpen) {
            // 回搜索结果：确保搜索页可见、其下页签隐藏（防切页/恢复状态后层级错乱）
            ensurePage(0);
            for (int i = 0; i < pages.length; i++) {
                pages[i].setVisibility(i == 0 ? View.VISIBLE : View.GONE);
            }
            refreshTabSelection();
        } else if (currentTab == 3) {
            refreshMyListsPage();
        } else if (currentTab == 4) {
            refreshMyPage();
        }
        detailFromSearch = false;
    }

    private void loadDetail(boolean firstPage) {
        if ("favorite".equals(detailKind) || "download".equals(detailKind)
                || "dislike".equals(detailKind) || "userlist".equals(detailKind)) {
            detailSeq++;
            detailLoading = false;
            detailHasMore = false;
            detailLoadFailed = false;
            if ("favorite".equals(detailKind)) {
                detailSongs.clear();
                detailSongs.addAll(loadFavorites(store));
                detailStatus.setText("共 " + detailSongs.size() + " 首");
            } else if ("download".equals(detailKind)) {
                downloadItems = LxDownload.list(this);
                detailSongs.clear();
                for (LxDownload.Item item : downloadItems) detailSongs.add(item.toSong());
                if (downloadMultiSelect) {
                    // 列表刷新后剔除已不存在的勾选，防计数与实际对不上
                    Set<String> aliveKeys = new HashSet<>();
                    for (int i = 0; i < downloadItems.size(); i++) {
                        aliveKeys.add(downloadSelectKey(i));
                    }
                    downloadSelectedIds.retainAll(aliveKeys);
                }
                detailStatus.setText(detailSongs.isEmpty()
                        ? "暂无已下载歌曲（歌曲长按菜单里下载）"
                        : "共 " + detailSongs.size() + " 首");
            } else if ("userlist".equals(detailKind)) {
                detailSongs.clear();
                detailSongs.addAll(loadUserListSongs(detailSource, detailId));
                detailStatus.setText(detailSongs.isEmpty()
                        ? "歌单里还没有歌曲（播放页收藏时可加进歌单）"
                        : "共 " + detailSongs.size() + " 首");
            } else {
                detailSongs.clear();
                detailSongs.addAll(loadDislikeSongs());
                detailStatus.setText(detailSongs.isEmpty()
                        ? "暂无不喜欢的歌曲（歌曲长按菜单里添加）"
                        : "共 " + detailSongs.size() + " 首");
            }
            detailAdapter.notifyDataSetChanged();
            updateLoadFooter(detailFooter, false, false, !detailSongs.isEmpty(), false);
            return;
        }
        if ("local".equals(detailKind)) {
            final int seq = ++detailSeq;
            detailLoading = false;
            detailHasMore = false;
            detailLoadFailed = false;
            updateLoadFooter(detailFooter, false, false, false, false);
            setLoading(true);
            detailStatus.setText("扫描本地音乐中…");
            refreshDetailActions();
            LxLocalMusic.Callback localCallback = new LxLocalMusic.Callback() {
                @Override public void onResult(List<LxSong> songs) {
                    ui(() -> {
                        if (seq != detailSeq || !"local".equals(detailKind)) return;
                        setLoading(false);
                        detailSongs.clear();
                        if (songs != null) detailSongs.addAll(songs);
                        detailAdapter.notifyDataSetChanged();
                        detailStatus.setText(detailSongs.isEmpty()
                                ? "没扫描到本地音乐（已过滤60秒以下短音频）"
                                : "共 " + detailSongs.size()
                                        + " 首本地音乐（已过滤60秒以下短音频）");
                        updateLoadFooter(detailFooter, false, false,
                                !detailSongs.isEmpty(), false);
                    });
                }
                @Override public void onError(String message) {
                    ui(() -> {
                        if (seq != detailSeq) return;
                        setLoading(false);
                        if ("local".equals(detailKind)) {
                            detailStatus.setText("扫描失败：" + message);
                            refreshDetailActions();
                        }
                    });
                }
            };
            // 添加过目录只扫这些目录（SAF 授权，无需媒体权限），否则全盘扫描
            List<String> dirs = localDirs();
            if (!dirs.isEmpty()) LxLocalMusic.loadDirs(this, dirs, localCallback);
            else LxLocalMusic.load(this, localCallback);
            return;
        }
        boolean pageable = "board".equals(detailKind) || "singer".equals(detailKind);
        if (!firstPage && (detailLoading || !detailHasMore || !pageable)) return;
        if (firstPage) detailPageNo = 1;
        final String kind = detailKind;
        final String source = detailSource;
        final String id = detailId;
        final LxApi.Singer singer = detailSinger;
        final int pageNo = detailPageNo;
        final int seq = firstPage ? ++detailSeq : detailSeq;
        if (firstPage) {
            detailHasMore = false;
            detailLoadFailed = false;
        }
        detailLoading = true;
        updateLoadFooter(detailFooter, !firstPage, detailHasMore,
                !firstPage && !detailSongs.isEmpty(), false);
        setLoading(true);
        if (firstPage) detailStatus.setText("加载中…");
        new Thread(() -> {
            try {
                List<LxSong> result;
                if ("board".equals(kind)) result = LxApi.boardDetail(source, id, pageNo);
                else if ("album".equals(kind)) result = LxApi.albumDetail(source, id);
                else if ("singer".equals(kind)) result = LxApi.singerSongs(singer, pageNo, PAGE_LIMIT);
                else result = LxApi.songListDetail(source, id);
                ui(() -> {
                    if (seq != detailSeq || !kind.equals(detailKind)
                            || !source.equals(detailSource) || !id.equals(detailId)) return;
                    setLoading(false);
                    detailLoading = false;
                    detailLoadFailed = false;
                    if (pageNo == 1) detailSongs.clear();
                    if (result != null) detailSongs.addAll(result);
                    detailAdapter.notifyDataSetChanged();
                    detailPageNo = pageNo + 1;
                    detailStatus.setText("共 " + detailSongs.size() + " 首");
                    // 分页判断语义不变：榜单/歌手满 PAGE_LIMIT 才有下一页；
                    // 歌单/专辑详情无分页接口，一次拉全后到底显示「没有更多了」
                    detailHasMore = ("board".equals(kind) || "singer".equals(kind))
                            && result != null && result.size() >= PAGE_LIMIT;
                    updateLoadFooter(detailFooter, false, detailHasMore,
                            !detailSongs.isEmpty(), false);
                });
            } catch (Exception e) {
                ui(() -> {
                    if (seq != detailSeq) return;
                    setLoading(false);
                    detailLoading = false;
                    if (firstPage) {
                        detailHasMore = false;
                        if (kind.equals(detailKind)) {
                            detailStatus.setText("加载失败：" + msg(e));
                        }
                        updateLoadFooter(detailFooter, false, false, false, false);
                    } else {
                        detailLoadFailed = true;
                        detailRetryAfter = System.currentTimeMillis() + 4000L;
                        updateLoadFooter(detailFooter, false, detailHasMore,
                                !detailSongs.isEmpty(), true);
                    }
                });
            }
        }).start();
    }

    // ------------------------------------------------------------------ 不喜欢（元数据自存，id 走 LxStore）

    /** 不喜欢歌曲列表：优先本页自存的元数据（settings 的 dislike.songs），缺失的 id 解析占位。 */
    private List<LxSong> loadDislikeSongs() {
        Set<String> ids = store.loadDislikeIds();
        List<LxSong> result = new ArrayList<>();
        Set<String> seen = new java.util.HashSet<>();
        try {
            String json = store.getSettingString("dislike.songs", "[]");
            JsonArray arr = JsonParser.parseString(json).getAsJsonArray();
            for (int i = 0; i < arr.size(); i++) {
                LxSong song = songFromJson(arr.get(i).getAsJsonObject());
                String id = LxStore.songId(song);
                if (ids.contains(id) && seen.add(id)) result.add(song);
            }
        } catch (Exception ignored) {
        }
        for (String id : ids) {
            if (seen.contains(id)) continue;
            String[] parts = id.split("\\|", 3);
            LxSong song = new LxSong();
            song.source = parts.length > 0 ? parts[0] : "";
            song.songmid = parts.length > 1 ? parts[1] : "";
            song.hash = parts.length > 2 ? parts[2] : "";
            song.name = song.songmid.isEmpty() ? id : song.songmid;
            song.singer = song.source;
            result.add(song);
        }
        return result;
    }

    private void saveDislikeMeta(LxSong song, boolean disliked) {
        try {
            List<LxSong> songs = loadDislikeSongs();
            String id = LxStore.songId(song);
            List<LxSong> next = new ArrayList<>();
            for (LxSong item : songs) {
                if (!id.equals(LxStore.songId(item))) next.add(item);
            }
            if (disliked) next.add(0, song);
            JsonArray arr = new JsonArray();
            for (LxSong item : next) arr.add(songToJson(item));
            store.putSetting("dislike.songs", arr.toString());
        } catch (Exception ignored) {
        }
    }

    /**
     * 返回键分级（dispatcher 回调与旧 onBackPressed 共用）：
     * 弹层 Dialog 由系统先关（独立窗口，不进这里）-> 详情先关（从搜索进的
     * 回搜索结果）-> 搜索页回当前主页标签 -> 非默认标签回天扬爱听 ->
     * 已在天扬爱听主页才退出。退出用 finish()，不走 super 以免 dispatcher 回环。
     */
    private void handleBackPressed() {
        if (detailPage != null && detailPage.getVisibility() == View.VISIBLE) {
            if (downloadMultiSelect) {
                exitDownloadMultiSelect();
                return;
            }
            closeDetail();
            return;
        }
        if (searchOpen) {
            showTab(currentTab);
            return;
        }
        if (currentTab != 1) {
            showTab(1);
            return;
        }
        finish();
    }

    @Override
    @SuppressWarnings("deprecation")
    public void onBackPressed() {
        handleBackPressed();
    }

    // ------------------------------------------------------------------ 我的页

    // ------------------------------------------------------------------ 我的页（官方设置一比一 + 多加功能）
    // 顶部「我的歌单」入口为多加功能保留；其下按官方顺序 10 分区：
    // 基本设置/播放设置/桌面歌词/搜索设置/列表设置/数据同步/备份与恢复/其他/软件更新/关于 LX Music。
    // 控件形态照官方：开关=复选框、单选=一组复选框（选中项禁用）、滑杆带数值松手保存、
    // 输入失焦保存、? 说明弹窗。设置键照官方扁平键存 settings.json。

    private interface BoolGetter {
        boolean get();
    }

    private interface BoolListener {
        void onChanged(boolean checked);
    }

    private interface StringGetter {
        String get();
    }

    // ------------------------------------------------------------------ 我的歌单页

    /**
     * 我的歌单独立页（changes22，底栏第三项）：原设置顶部的我的收藏/
     * 已下载/本地音乐移来此处，下接用户歌单（播放页收藏新建的 userLists
     * + 备份导入的官方 lists，love 已同步为收藏不重复列）。点行进详情页
     * （favorite/download/local/userlist 共用 detail 页）。每次切到本页
     * refreshMyListsPage 重建用户歌单行与计数，收藏/下载变化即时跟上。
     */
    private View buildMyListsPage() {
        ScrollView scroll = new ScrollView(this);
        scroll.setBackgroundColor(pageBg());
        scroll.setVerticalScrollBarEnabled(false);
        LinearLayout page = new LinearLayout(this);
        page.setOrientation(LinearLayout.VERTICAL);
        page.setPadding(dp(16), dp(4), dp(16), dp(24));
        page.setClipChildren(false);
        page.setClipToPadding(false);
        scroll.addView(page);

        page.addView(sectionTitle("我的歌单"));
        LinearLayout card = new LinearLayout(this);
        card.setOrientation(LinearLayout.VERTICAL);
        card.setBackground(rounded(cardBg(), dp(16)));
        clipRounded(card, 16);
        card.setElevation(dp(2));
        card.setPadding(dp(16), dp(8), dp(16), dp(12));
        favoriteCount = new TextView(this);
        card.addView(entryRow("我的收藏", favoriteCount,
                v -> openDetail("favorite", "", "", "我的收藏")));
        card.addView(divider());
        downloadCount = new TextView(this);
        card.addView(entryRow("已下载", downloadCount,
                v -> openDetail("download", "", "", "已下载")));
        card.addView(divider());
        TextView localCount = new TextView(this);
        localCount.setText("›");
        card.addView(entryRow("本地音乐", localCount, v -> {
            if (LxLocalMusic.hasPermission(this) || !localDirs().isEmpty()) {
                openDetail("local", "", "", "本地音乐");
            } else {
                toast("需要本地音乐权限才能扫描歌曲");
                LxLocalMusic.requestPermission(this);
            }
        }));
        page.addView(card, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        // 自建歌单标题行：左标题 + 右「＋ 新建歌单」（changes26，
        // 本页可直接建歌单，不必绕播放页收藏新建）
        LinearLayout listsHeader = new LinearLayout(this);
        listsHeader.setOrientation(LinearLayout.HORIZONTAL);
        listsHeader.setGravity(Gravity.CENTER_VERTICAL);
        TextView listsTitle = sectionTitle("自建歌单");
        listsHeader.addView(listsTitle, new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
        TextView createBtn = new TextView(this);
        createBtn.setText("＋ 新建歌单");
        createBtn.setTextSize(sp(14));
        createBtn.setTypeface(Typeface.DEFAULT_BOLD);
        createBtn.setTextColor(primary());
        createBtn.setGravity(Gravity.CENTER);
        createBtn.setIncludeFontPadding(false);
        createBtn.setPadding(dp(12), dp(18), dp(4), dp(6));
        createBtn.setOnClickListener(v -> showCreateUserListDialog());
        listsHeader.addView(createBtn);
        page.addView(listsHeader);
        myListsBox = new LinearLayout(this);
        myListsBox.setOrientation(LinearLayout.VERTICAL);
        myListsBox.setClipChildren(false);
        myListsBox.setClipToPadding(false);
        page.addView(myListsBox);
        refreshMyListsPage();
        return scroll;
    }

    /** 重建自建歌单行（userLists + 导入 lists）并刷新收藏/下载计数。 */
    private void refreshMyListsPage() {
        refreshMyCounts();
        if (myListsBox == null) return;
        myListsBox.removeAllViews();
        List<String[]> rows = new ArrayList<>(); // {key, id, name, count, index}
        try {
            JsonObject root = JsonParser.parseString(
                    store.read(LxStore.PLAYLISTS, "{}")).getAsJsonObject();
            collectUserListRows(root, "userLists", "songs", rows);
            collectUserListRows(root, "lists", "list", rows);
        } catch (Exception ignored) {
        }
        if (rows.isEmpty()) {
            myListsBox.addView(smallText(
                    "暂无自建歌单，点右上「新建歌单」创建，或播放页收藏时新建列表"));
            return;
        }
        LinearLayout card = new LinearLayout(this);
        card.setOrientation(LinearLayout.VERTICAL);
        card.setBackground(rounded(cardBg(), dp(16)));
        clipRounded(card, 16);
        card.setElevation(dp(2));
        card.setPadding(dp(16), dp(8), dp(16), dp(12));
        for (int i = 0; i < rows.size(); i++) {
            String[] row = rows.get(i);
            TextView count = new TextView(this);
            count.setText(row[3] + " 首 ›");
            final String key = row[0];
            final String id = row[1];
            final String name = row[2];
            final int index = Integer.parseInt(row[4]);
            LinearLayout entry = entryRow(name, count,
                    v -> openDetail("userlist", key, id, name));
            // 长按删除自建歌单（changes26，有建有删）：确认后整单移除，
            // 歌单内歌曲一并去掉（不删已下载文件、不动默认收藏）
            entry.setOnLongClickListener(v -> {
                confirmDeleteUserList(key, index, id, name);
                return true;
            });
            card.addView(entry);
            if (i < rows.size() - 1) card.addView(divider());
        }
        myListsBox.addView(card, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
    }

    private void collectUserListRows(JsonObject root, String key, String songsKey,
                                     List<String[]> rows) {
        if (!root.has(key) || !root.get(key).isJsonArray()) return;
        JsonArray array = root.getAsJsonArray(key);
        for (int i = 0; i < array.size(); i++) {
            JsonElement el = array.get(i);
            if (!el.isJsonObject()) continue;
            JsonObject item = el.getAsJsonObject();
            String id = jsonStr(item, "id");
            if ("love".equals(id)) continue; // 已同步为「我的收藏」
            String name = jsonStr(item, "name");
            if (name.isEmpty()) name = "未命名歌单";
            int count = item.has(songsKey) && item.get(songsKey).isJsonArray()
                    ? item.getAsJsonArray(songsKey).size() : 0;
            rows.add(new String[]{key, id, name, String.valueOf(count),
                    String.valueOf(i)});
        }
    }

    /** 新建歌单（我的歌单页）：与播放页收藏新建同存 userLists 键同格式。 */
    private void showCreateUserListDialog() {
        if (!alive()) return;
        EditText input = new EditText(this);
        input.setHint("歌单名称");
        input.setSingleLine(true);
        new RoundedDialogBuilder()
                .setTitle("新建歌单")
                .setView(input)
                .setPositiveButton("创建", (dialog, which) -> {
                    String name = input.getText().toString().trim();
                    if (name.isEmpty()) {
                        toast("歌单名不能为空");
                        return;
                    }
                    if (userListNameExists(name)) {
                        toast("已有同名歌单「" + name + "」");
                        return;
                    }
                    if (createUserList(name)) {
                        toast("已创建歌单「" + name + "」");
                        refreshMyListsPage();
                    } else {
                        toast("创建失败");
                    }
                })
                .setNegativeButton("取消", null)
                .show();
    }

    private boolean userListNameExists(String name) {
        try {
            JsonObject root = JsonParser.parseString(
                    store.read(LxStore.PLAYLISTS, "{}")).getAsJsonObject();
            for (String key : new String[]{"userLists", "lists"}) {
                if (!root.has(key) || !root.get(key).isJsonArray()) continue;
                for (JsonElement el : root.getAsJsonArray(key)) {
                    if (el.isJsonObject()
                            && name.equals(jsonStr(el.getAsJsonObject(), "name"))) {
                        return true;
                    }
                }
            }
        } catch (Exception ignored) {
        }
        return false;
    }

    private boolean createUserList(String name) {
        try {
            JsonElement parsed = JsonParser.parseString(
                    store.read(LxStore.PLAYLISTS, "{}"));
            JsonObject root = parsed.isJsonObject()
                    ? parsed.getAsJsonObject() : new JsonObject();
            JsonArray lists = root.has("userLists")
                    && root.get("userLists").isJsonArray()
                    ? root.getAsJsonArray("userLists") : new JsonArray();
            String id = "user_" + System.currentTimeMillis();
            for (JsonElement el : lists) {
                if (el.isJsonObject() && id.equals(jsonStr(el.getAsJsonObject(), "id"))) {
                    id = id + "_" + (int) (Math.random() * 100000);
                    break;
                }
            }
            JsonObject item = new JsonObject();
            item.addProperty("id", id);
            item.addProperty("name", name);
            item.add("songs", new JsonArray());
            lists.add(item);
            root.add("userLists", lists);
            return store.write(LxStore.PLAYLISTS, root.toString());
        } catch (Exception e) {
            return false;
        }
    }

    /** 长按删除自建歌单：先确认，删后刷新本页计数与行。 */
    private void confirmDeleteUserList(String key, int index, String id, String name) {
        if (!alive()) return;
        new RoundedDialogBuilder()
                .setTitle("删除歌单")
                .setMessage("确定删除歌单「" + name + "」？歌单内的歌曲将一并移除"
                        + "（已下载的文件不受影响）。")
                .setPositiveButton("删除", (dialog, which) -> {
                    if (deleteUserList(key, index, id, name)) {
                        toast("已删除歌单「" + name + "」");
                        refreshMyListsPage();
                    } else {
                        toast("删除失败");
                    }
                })
                .setNegativeButton("取消", null)
                .show();
    }

    private boolean deleteUserList(String key, int index, String id, String name) {
        try {
            JsonObject root = JsonParser.parseString(
                    store.read(LxStore.PLAYLISTS, "{}")).getAsJsonObject();
            if (!root.has(key) || !root.get(key).isJsonArray()) return false;
            JsonArray array = root.getAsJsonArray(key);
            int target = -1;
            // 先按行下标核对 id/名（导入歌单可能无 id），对不上再按 id 找
            if (index >= 0 && index < array.size()
                    && array.get(index).isJsonObject()) {
                JsonObject item = array.get(index).getAsJsonObject();
                if (id.equals(jsonStr(item, "id"))
                        && name.equals(jsonStr(item, "name"))) {
                    target = index;
                }
            }
            if (target < 0 && !id.isEmpty()) {
                for (int i = 0; i < array.size(); i++) {
                    if (array.get(i).isJsonObject()
                            && id.equals(jsonStr(array.get(i).getAsJsonObject(), "id"))) {
                        target = i;
                        break;
                    }
                }
            }
            if (target < 0) return false;
            if ("love".equals(id)) return false; // 默认收藏不走这里删
            array.remove(target);
            root.add(key, array);
            return store.write(LxStore.PLAYLISTS, root.toString());
        } catch (Exception e) {
            return false;
        }
    }

    /** 用户歌单歌曲：key=userLists（songs）或 lists（list），字段与收藏同构。 */
    private List<LxSong> loadUserListSongs(String key, String id) {
        List<LxSong> result = new ArrayList<>();
        try {
            JsonObject root = JsonParser.parseString(
                    store.read(LxStore.PLAYLISTS, "{}")).getAsJsonObject();
            String songsKey = "lists".equals(key) ? "list" : "songs";
            if (!root.has(key) || !root.get(key).isJsonArray()) return result;
            for (JsonElement el : root.getAsJsonArray(key)) {
                if (!el.isJsonObject()) continue;
                JsonObject item = el.getAsJsonObject();
                if (!id.equals(jsonStr(item, "id"))) continue;
                if (item.has(songsKey) && item.get(songsKey).isJsonArray()) {
                    for (JsonElement songEl : item.getAsJsonArray(songsKey)) {
                        if (songEl.isJsonObject()) {
                            result.add(songFromJson(songEl.getAsJsonObject()));
                        }
                    }
                }
                break;
            }
        } catch (Exception ignored) {
        }
        return result;
    }

    private View buildMyPage() {
        ensureWebDav();
        ScrollView scroll = new ScrollView(this);
        scroll.setBackgroundColor(pageBg());
        scroll.setVerticalScrollBarEnabled(false);
        LinearLayout page = new LinearLayout(this);
        page.setOrientation(LinearLayout.VERTICAL);
        page.setPadding(dp(16), dp(4), dp(16), dp(24));
        myPageRoot = page;
        scroll.addView(page);

        // ---- 音源导入（changes22 移到设置顶部，第一眼可达） ----
        // 「我的歌单」已移出设置、成底栏独立页（buildMyListsPage）。
        page.addView(sectionTitle("音源导入"));
        page.addView(settingLabel("自定义源"));
        apiSourceList = new LinearLayout(this);
        apiSourceList.setOrientation(LinearLayout.VERTICAL);
        page.addView(apiSourceList);
        Button apiManageBtn = primaryButton("自定义源管理");
        apiManageBtn.setOnClickListener(v -> showApiSourceManageDialog());
        page.addView(buttonRow(apiManageBtn));
        rebuildApiSourceList();
        page.addView(settingRadio("歌曲来源名称",
                new String[][]{{"real", "原名"}, {"alias", "别名"}},
                "common.sourceNameType", "alias",
                value -> {
                    refreshSourceChipLabels();
                    notifySongAdapters();
                }));
        page.addView(divider());

        // ---- 1. 基本设置 ----
        page.addView(sectionTitle("基本设置"));
        page.addView(settingCheck("启动后自动播放音乐", null,
                "player.startupAutoPlay", false, null));
        page.addView(settingCheck("启动后打开播放详情页", null,
                "player.startupPushPlayDetailScreen", false, null));
        page.addView(settingCheck("显示返回桌面按钮", null,
                "common.showBackBtn", false, checked -> refreshHeaderButtons()));
        page.addView(settingCheck("显示退出应用按钮", null,
                "common.showExitBtn", true, checked -> refreshHeaderButtons()));
        page.addView(settingCheck("使用系统文件选择器",
                "启用该选项后，导入备份文件、自定义源等操作将不需要申请存储权限，但可能在某些系统上不可用。\n"
                        + "若启用该选项后无法导入文件，则可关闭该选项，回退到软件内置文件选择器。",
                "common.useSystemFileSelector", true, null));
        page.addView(settingCheck("总是保留状态栏高度",
                "默认情况下，软件会动态判断是否需要为系统状态栏保留间距，但如果在你的设备上出现软件可交互内容与状态栏内容显示重叠的情况，可以启用该选项以始终为系统状态栏保留空间。",
                "common.alwaysKeepStatusbarHeight", false, checked -> recreate()));
        // 主题颜色（changes25 精简：只剩天扬红/暗黑两个色块 + 跟随系统开关）
        page.addView(settingLabel("主题颜色"));
        themeGrid = new LxSettingsUi.FlowLayout(this, dp(10), dp(8));
        themeGrid.setPadding(0, dp(6), 0, dp(2));
        page.addView(themeGrid);
        rebuildThemeGrid();
        // common.isAutoTheme：经 LxTheme.isAutoTheme()/setAutoTheme() 读写，与旧 theme.id="auto" 互通
        page.addView(settingCheckCustom("跟随系统亮、暗模式切换主题", null,
                () -> theme.isAutoTheme(),
                checked -> {
                    theme.setAutoTheme(checked);
                    applyThemeColors();
                    recreate();
                }));
        // 自定义源已移到设置顶部「音源导入」分区（changes22）
        page.addView(divider());

        // ---- 2. 播放设置 ----
        page.addView(sectionTitle("播放设置"));
        page.addView(settingCheck("记住播放进度", null,
                "player.isSavePlayTime", false, null));
        page.addView(settingCheck("自动清空已播放列表",
                "随机播放模式下，通过点击「与播放列表相同的列表」内的歌曲切歌时，若启用「自动清空已播放列表」，则已播放的歌曲将重新参与随机播放。",
                "player.isAutoCleanPlayedList", false, null));
        page.addView(settingCheck("其他应用播放声音时，自动暂停播放", null,
                "player.isHandleAudioFocus", true,
                checked -> toast("重启应用后生效")));
        page.addView(settingCheck("显示蓝牙歌词", null,
                "player.isShowBluetoothLyric", false, null));
        page.addView(settingCheck("在通知栏显示歌曲专辑封面图片", null,
                "player.isShowNotificationImage", true, null));
        page.addView(settingCheck("显示歌词翻译（如果可用）", null,
                "player.isShowLyricTranslation", false, null));
        page.addView(settingCheck("显示歌词罗马音（如果可用）", null,
                "player.isShowLyricRoma", false, null));
        page.addView(settingCheck("将播放的中文歌词转换为繁体", null,
                "player.isS2t", false, null));
        page.addView(settingRadioCustom("优先播放的音质（如果可用）",
                new String[][]{{"128k", "128k"}, {"320k", "320k"},
                        {"flac", "FLAC"}, {"flac24bit", "FLAC 24bit"}},
                () -> quality(store),
                value -> setQuality(store, value)));
        // 定时关闭（多加功能，放播放设置末尾；键 player.timeoutExit 语义：分钟，空=关）
        page.addView(settingLabel("定时关闭"));
        sleepStatus = new TextView(this);
        sleepStatus.setTextSize(sp(13));
        sleepStatus.setTextColor(TEXT_SUB);
        page.addView(sleepStatus);
        LinearLayout sleepRow = new LinearLayout(this);
        sleepRow.setOrientation(LinearLayout.HORIZONTAL);
        sleepRow.setPadding(0, dp(8), 0, dp(4));
        int[] sleepMinutes = {15, 30, 60, 90};
        for (int minutes : sleepMinutes) {
            TextView chip = pillChipView(minutes + "分钟", String.valueOf(minutes));
            chip.setBackground(rounded(CHIP_BG, dp(4)));
            chip.setTextColor(TEXT_MAIN);
            chip.setOnClickListener(v -> startSleepTimer(minutes));
            sleepRow.addView(chip, chipLp());
        }
        TextView customChip = pillChipView("自定义", "custom");
        customChip.setBackground(rounded(CHIP_BG, dp(4)));
        customChip.setTextColor(TEXT_MAIN);
        customChip.setOnClickListener(v -> showCustomSleepDialog());
        sleepRow.addView(customChip, chipLp());
        TextView cancelChip = pillChipView("取消", "cancel");
        cancelChip.setBackground(rounded(CHIP_BG, dp(4)));
        cancelChip.setTextColor(TEXT_MAIN);
        cancelChip.setOnClickListener(v -> {
            LxPlayer.get(this).cancelSleepTimer();
            store.putSetting("player.timeoutExit", "");
            toast("已取消定时关闭");
            refreshSleepStatus();
        });
        sleepRow.addView(cancelChip, chipLp());
        HorizontalScrollView sleepScroll = new HorizontalScrollView(this);
        sleepScroll.setHorizontalScrollBarEnabled(false);
        sleepScroll.addView(sleepRow);
        page.addView(sleepScroll);
        page.addView(divider());

        // ---- 3. 桌面歌词 ----
        page.addView(sectionTitle("桌面歌词"));
        page.addView(settingCheckCustom("显示歌词", null,
                () -> store.getSettingBoolean("desktopLyric.enable", false)
                        || LxDesktopLyric.isRunning(),
                checked -> setDesktopLyricEnabled(checked)));
        page.addView(settingCheck("锁定歌词", null,
                "desktopLyric.isLock", false,
                checked -> LxDesktopLyric.refreshSettings(this)));
        page.addView(settingCheck("显示歌词切换动画", null,
                "desktopLyric.showToggleAnima", true,
                checked -> LxDesktopLyric.refreshSettings(this)));
        page.addView(settingCheck("使用单行歌词", null,
                "desktopLyric.isSingleLine", false,
                checked -> LxDesktopLyric.refreshSettings(this)));
        page.addView(settingLabel("歌词主题色"));
        LxSettingsUi.FlowLayout lyricColors = new LxSettingsUi.FlowLayout(this, dp(10), dp(8));
        lyricColors.setPadding(0, dp(6), 0, dp(4));
        for (String[] combo : LxSettingsUi.DESKTOP_LYRIC_COLORS) {
            View swatch = new View(this);
            int color = LxSettingsUi.parseColor(combo[0], PRIMARY);
            GradientDrawable bg = rounded(color, dp(6));
            bg.setStroke(dp(1), DIVIDER);
            swatch.setBackground(bg);
            swatch.setOnClickListener(v -> {
                store.putSetting("desktopLyric.style.lyricPlayedColor", combo[0]);
                store.putSetting("desktopLyric.style.lyricShadowColor", combo[1]);
                LxDesktopLyric.refreshSettings(this);
            });
            lyricColors.addView(swatch, new ViewGroup.LayoutParams(dp(36), dp(36)));
        }
        page.addView(lyricColors);
        page.addView(settingSlider("歌词字体大小", "desktopLyric.style.fontSize", 180, 100, 500, 2));
        page.addView(settingSlider("窗口百分比宽度", "desktopLyric.width", 100, 10, 100, 1));
        page.addView(settingSlider("最大行数", "desktopLyric.maxLineNum", 5, 1, 8, 1));
        page.addView(settingSlider("歌词字体透明度", "desktopLyric.style.opacity", 100, 10, 100, 2));
        page.addView(settingRadio("歌词水平对齐方式",
                new String[][]{{"left", "居左"}, {"center", "居中"}, {"right", "居右"}},
                "desktopLyric.textPosition.x", "left",
                value -> LxDesktopLyric.refreshSettings(this)));
        page.addView(settingRadio("歌词垂直对齐方式",
                new String[][]{{"top", "居顶"}, {"center", "居中"}, {"bottom", "居底"}},
                "desktopLyric.textPosition.y", "top",
                value -> LxDesktopLyric.refreshSettings(this)));
        page.addView(divider());

        // ---- 4. 搜索设置 ----
        page.addView(sectionTitle("搜索设置"));
        page.addView(settingCheck("显示热门搜索", null,
                "search.isShowHotSearch", true, checked -> refreshSuggest()));
        page.addView(settingCheck("显示历史搜索记录", null,
                "search.isShowHistorySearch", true, checked -> refreshSuggest()));
        page.addView(divider());

        // ---- 5. 列表设置 ----
        page.addView(sectionTitle("列表设置"));
        page.addView(settingCheck("点击列表里的歌曲时自动切换到当前列表播放（仅对「歌单」和「排行榜」有效）", null,
                "list.isClickPlayList", false, null));
        page.addView(settingCheck("显示歌曲专辑名", null,
                "list.isShowAlbumName", false,
                checked -> {
                    showAlbumName = checked;
                    notifySongAdapters();
                }));
        page.addView(settingCheck("显示歌曲时长", null,
                "list.isShowInterval", true,
                checked -> {
                    showInterval = checked;
                    notifySongAdapters();
                }));
        page.addView(settingRadio("添加歌曲到列表时的位置",
                new String[][]{{"top", "顶部"}, {"bottom", "底部"}},
                "list.addMusicLocationType", "top", null));
        page.addView(divider());

        // ---- 6. 数据同步（官方形态 + 坚果云 WebDAV 多加功能并入） ----
        page.addView(sectionTitle("数据同步"));
        page.addView(smallText("通过坚果云 WebDAV 同步音源、歌单与设置（请用坚果云第三方应用密码）。"
                + "官方 LX Music 的局域网同步服务在此以 WebDAV 同步实现。"));
        page.addView(settingCheckCustom("启用同步", null,
                () -> webDav.isAutoSync(),
                checked -> {
                    saveDavInputs();
                    if (checked && !webDav.isConfigured()) {
                        toast("先填写同步服务地址、账号与应用密码");
                        refreshSettingControls();
                        return;
                    }
                    webDav.setAutoSync(checked);
                    LxSettingsUi.logSync(checked ? "启用同步（启动时自动同步）" : "关闭同步");
                    toast(checked ? "已开启启动自动同步" : "已关闭启动自动同步");
                    updateDavStatus();
                }));
        syncAddressText = smallText("");
        page.addView(syncAddressText);
        davStatus = smallText("");
        page.addView(davStatus);
        page.addView(settingLabel("同步服务地址"));
        davUrlInput = settingInput("同步服务地址", "http://<IP 地址>:<端口号>",
                InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_URI,
                () -> webDav.getUrl(),
                value -> saveDavUrl(value));
        page.addView(davUrlInput);
        page.addView(settingLabel("账号（邮箱）"));
        davUserInput = settingInput("账号（邮箱）", "账号（邮箱）",
                InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_EMAIL_ADDRESS,
                () -> webDav.getUsername(),
                value -> saveDavInputs());
        page.addView(davUserInput);
        page.addView(settingLabel("应用密码"));
        davPassInput = settingInput("应用密码", "应用密码",
                InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_PASSWORD,
                () -> webDav.getPassword(),
                value -> saveDavInputs());
        page.addView(davPassInput);
        Button davHistoryBtn = primaryButton("历史地址");
        davHistoryBtn.setOnClickListener(v -> showDavHistoryDialog());
        Button davSaveBtn = primaryButton("保存");
        davSaveBtn.setOnClickListener(v -> {
            saveDavInputs();
            toast("同步账号已保存");
            updateDavStatus();
        });
        Button davTestBtn = primaryButton("测试连接");
        davTestBtn.setOnClickListener(v -> {
            saveDavInputs();
            setLoading(true);
            davStatus.setText("状态：测试连接中…");
            webDav.testConnection(davCallback(false));
        });
        Button davSyncBtn = primaryButton("立即同步");
        davSyncBtn.setOnClickListener(v -> {
            saveDavInputs();
            setLoading(true);
            davStatus.setText("状态：同步中…");
            LxSettingsUi.logSync("立即同步");
            webDav.sync(davCallback(true));
        });
        page.addView(buttonRow(davHistoryBtn, davSaveBtn, davTestBtn, davSyncBtn));
        page.addView(divider());

        // ---- 7. 备份与恢复 ----
        page.addView(sectionTitle("备份与恢复"));
        page.addView(settingLabel("全量备份（音源、歌单列表与设置）"));
        page.addView(smallText("全量备份含音源、歌单列表（收藏与歌单）与设置，可导出文件后在其它设备恢复；"
                + "导入也兼容官方/桌面版只含列表的备份文件（lx_list），会自动识别并导入列表。"
                + "导出直接写入下载目录（见下方「下载目录」），无权限时改用系统文件选择器。"));
        Button exportBtn = primaryButton("导出备份");
        exportBtn.setOnClickListener(v -> exportToDownloadDir());
        Button importBtn = primaryButton("导入恢复");
        importBtn.setOnClickListener(v -> pickFile(REQ_BACKUP_IMPORT));
        page.addView(buttonRow(exportBtn, importBtn));
        page.addView(divider());

        // ---- 7.5 下载目录（多加功能：歌曲与备份导出共用同一目录） ----
        page.addView(sectionTitle("下载目录"));
        downloadDirText = smallText("");
        page.addView(downloadDirText);
        downloadAuthHint = smallText("授权「所有文件访问」后，下载的歌曲与导出的备份可直接存到"
                + "手机根目录的「天扬影视音乐」文件夹，文件管理器里好找；不授权则存在应用目录，"
                + "卸载应用时会一起删除。");
        page.addView(downloadAuthHint);
        Button selectDirBtn = primaryButton("选择目录");
        selectDirBtn.setOnClickListener(v -> pickDownloadTree());
        downloadSafClearBtn = primaryButton("清除选择");
        downloadSafClearBtn.setOnClickListener(v -> {
            try {
                Uri tree = LxDownload.safTreeUri(this);
                if (tree != null) {
                    getContentResolver().releasePersistableUriPermission(tree,
                            Intent.FLAG_GRANT_READ_URI_PERMISSION
                                    | Intent.FLAG_GRANT_WRITE_URI_PERMISSION);
                }
            } catch (Exception ignored) {
            }
            LxDownload.setSafTreeUri(this, "");
            toast("已清除选择目录，恢复默认顺序");
            refreshDownloadDirUi();
            refreshMyCounts();
        });
        downloadAuthBtn = primaryButton("授权所有文件访问");
        downloadAuthBtn.setOnClickListener(v -> {
            try {
                LxDownload.requestAllFilesAccess(this);
            } catch (Exception e) {
                toast("打不开授权页面，请去系统设置里开启所有文件访问");
            }
        });
        page.addView(buttonRow(selectDirBtn, downloadSafClearBtn, downloadAuthBtn));
        page.addView(divider());
        refreshDownloadDirUi();

        // ---- 8. 其他 ----
        page.addView(sectionTitle("其他"));
        page.addView(settingLabel("资源缓存管理（包括歌曲、图片缓存）"));
        cacheSizeText = smallText("当前已用缓存大小：统计缓存中...");
        page.addView(cacheSizeText);
        Button clearCacheBtn = primaryButton("清理缓存");
        clearCacheBtn.setOnClickListener(v -> new RoundedDialogBuilder()
                .setMessage("再确认一下，你真的要这样做吗？")
                .setPositiveButton("清理缓存", (dialog, which) -> clearResourceCache())
                .setNegativeButton("取消", null)
                .show());
        page.addView(buttonRow(clearCacheBtn));
        page.addView(settingLabel("其他缓存管理"));
        page.addView(smallText("换源歌曲信息数量：0"));
        page.addView(smallText("歌词数量：0"));
        Button clearMetaBtn = primaryButton("清理换源歌曲缓存");
        clearMetaBtn.setOnClickListener(v -> toast("暂无可清理的换源歌曲缓存"));
        Button clearLyricCacheBtn = primaryButton("清理歌词缓存");
        clearLyricCacheBtn.setOnClickListener(v -> toast("暂无可清理的歌词缓存"));
        page.addView(buttonRow(clearMetaBtn, clearLyricCacheBtn));
        page.addView(settingLabel("错误日志（运行发生异常时的日志）"));
        page.addView(settingCheckCustom("记录同步日志", null,
                () -> LxSettingsUi.syncLogEnabled,
                checked -> LxSettingsUi.syncLogEnabled = checked));
        page.addView(settingCheckCustom("记录自定义源日志", null,
                () -> LxSettingsUi.userApiLogEnabled,
                checked -> LxSettingsUi.userApiLogEnabled = checked));
        Button showLogBtn = primaryButton("查看日志");
        showLogBtn.setOnClickListener(v -> showLogDialog());
        page.addView(buttonRow(showLogBtn));
        page.addView(divider());

        // ---- 9. 软件更新 ----
        page.addView(sectionTitle("软件更新"));
        versionText = new TextView(this);
        versionText.setText("当前版本：" + appVersionName());
        versionText.setTextSize(sp(15));
        versionText.setTextColor(TEXT_MAIN);
        versionText.setPadding(0, dp(6), 0, dp(2));
        page.addView(versionText);
        page.addView(smallText("天扬影视内置落雪模块，更新随天扬影视发布。"));
        Button updateBtn = primaryButton("检查更新");
        updateBtn.setOnClickListener(v -> openUrl("https://github.com/hjcfty/tytv/releases"));
        Button updateWindowBtn = primaryButton("打开更新窗口 🚀");
        updateWindowBtn.setOnClickListener(v -> openUrl("https://github.com/hjcfty/tytv/releases"));
        page.addView(buttonRow(updateBtn, updateWindowBtn));
        page.addView(divider());

        // ---- 10. 关于 LX Music ----
        page.addView(sectionTitle("关于 LX Music"));
        page.addView(aboutText("本模块为天扬影视内置的落雪音乐（LX Music）复刻，"
                + "基于官方开源项目 LX Music，以下为官方关于文案。"));
        page.addView(aboutLink("本软件完全免费，代码已开源。开源地址：",
                "https://github.com/lyswhut/lx-music-mobile",
                "https://github.com/lyswhut/lx-music-mobile#readme"));
        page.addView(aboutLink("最新版下载地址：",
                "https://github.com/lyswhut/lx-music-mobile/releases",
                "https://github.com/lyswhut/lx-music-mobile/releases"));
        page.addView(aboutLink("软件的常见问题可转至：", "移动版常见问题",
                "https://lyswhut.github.io/lx-music-doc/mobile/faq"));
        page.addView(aboutText("本软件没有客服，但我们整理了一些常见的使用问题。"
                + "仔细、仔细、仔细地阅读常见问题后，仍有问题可到 GitHub 提交 Issue。"));
        page.addView(aboutLink("", "提交 Issue",
                "https://github.com/lyswhut/lx-music-mobile/issues?q=is%3Aissue+"));
        page.addView(aboutText("由于软件开发的初衷仅是为了对新技术的学习与研究，"
                + "因此软件直至停止维护都将会一直保持纯净。"));
        page.addView(aboutText("目前本项目的原始发布地址只有 GitHub，"
                + "其他渠道均为第三方转载发布，可信度请自行鉴别。"));
        page.addView(aboutText("本项目没有微信公众号之类的所谓「官方账号」，"
                + "也未在小米、华为、vivo 等应用商店发布同名应用，谨防被骗！"));
        page.addView(aboutText("若你使用过程中遇到广告或者引流（如需要加群、关注公众号之类才能使用或者升级）的信息，"
                + "则表明你当前运行的软件是「第三方修改版」。"));
        page.addView(aboutText("若在升级新版本时提示「签名不一致」，"
                + "则表明你手机上的旧版本或者将要安装的新版本中有一方是「第三方修改版」。"));
        page.addView(aboutLink("你已签署本软件的许可协议，协议的在线版本在",
                "这里", "https://github.com/lyswhut/lx-music-mobile#readme"));
        page.addView(aboutText("By: 天扬"));
        groupSettingsCards(page);
        return scroll;
    }

    // ---------- 设置控件（官方形态） ----------

    private TextView settingLabel(String text) {
        TextView label = new TextView(this);
        label.setText(text);
        label.setTextSize(sp(15));
        label.setTextColor(TEXT_MAIN);
        label.setIncludeFontPadding(false);
        label.setPadding(0, dp(12), 0, dp(6));
        return label;
    }

    private TextView smallText(String text) {
        TextView view = new TextView(this);
        view.setText(text);
        view.setTextSize(sp(13));
        view.setTextColor(TEXT_SUB);
        view.setLineSpacing(0, 1.15f);
        view.setPadding(0, dp(3), 0, dp(3));
        return view;
    }

    private Button textButton(String text) {
        Button button = new Button(this);
        button.setText(text);
        button.setTextSize(sp(14));
        button.setTextColor(primaryDark());
        button.setBackgroundColor(Color.TRANSPARENT);
        button.setAllCaps(false);
        button.setGravity(Gravity.START | Gravity.CENTER_VERTICAL);
        button.setSingleLine(true);
        button.setIncludeFontPadding(false);
        button.setMinWidth(0);
        button.setMinimumWidth(0);
        button.setMinHeight(dp(36));
        button.setMinimumHeight(dp(36));
        button.setPadding(0, dp(4), dp(8), dp(4));
        return button;
    }

    private LinearLayout buttonRow(Button... buttons) {
        LxSettingsUi.FlowLayout row = new LxSettingsUi.FlowLayout(this, dp(8), dp(6));
        row.setPadding(0, dp(8), 0, dp(4));
        for (Button button : buttons) row.addView(button);
        LinearLayout wrap = new LinearLayout(this);
        wrap.setOrientation(LinearLayout.VERTICAL);
        wrap.addView(row);
        return wrap;
    }

    private CheckBox makeCheckBox() {
        CheckBox checkBox = new CheckBox(this);
        checkBox.setButtonTintList(new ColorStateList(
                new int[][]{{android.R.attr.state_checked}, {}},
                new int[]{primary(), TEXT_SUB}));
        checkBox.setPadding(0, 0, 0, 0);
        return checkBox;
    }


    /**
     * 胶囊分段选择器（照网页播放器 .seg）：fill 底圆角 8 内衬 2，
     * 选中段标志红底白字，未选二级灰字。options 为 {value, 文案}，
     * refresher 负责按当前值刷选中态并登记进 settingRefreshers 由调用方完成。
     */
    private LinearLayout segControl(String[][] options, List<TextView> segments,
                                    ChipListener onPick) {
        LinearLayout seg = new LinearLayout(this);
        seg.setOrientation(LinearLayout.HORIZONTAL);
        seg.setBackground(rounded(CHIP_BG, dp(8)));
        seg.setPadding(dp(2), dp(2), dp(2), dp(2));
        for (String[] option : options) {
            final String value = option[0];
            TextView segment = new TextView(this);
            segment.setText(option[1]);
            segment.setTextSize(sp(12));
            segment.setTypeface(Typeface.DEFAULT_BOLD);
            segment.setGravity(Gravity.CENTER);
            segment.setSingleLine(true);
            segment.setEllipsize(TextUtils.TruncateAt.END);
            segment.setIncludeFontPadding(false);
            segment.setPadding(dp(10), dp(7), dp(10), dp(7));
            segment.setOnClickListener(v -> {
                if (updatingSettings) return;
                if (onPick != null) onPick.onSelected(value);
            });
            segments.add(segment);
            seg.addView(segment, new LinearLayout.LayoutParams(
                    0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
        }
        return seg;
    }

    private void paintSeg(List<TextView> segments, String[][] options, String current) {
        for (int i = 0; i < options.length; i++) {
            boolean selected = options[i][0].equals(current);
            TextView segment = segments.get(i);
            segment.setBackground(selected ? rounded(primary(), dp(6)) : null);
            segment.setTextColor(selected ? Color.WHITE : TEXT_SUB);
            segment.setAlpha(selected ? 1f : 0.72f);
        }
    }

    /** 设置开关行：左名称（+ ? 说明），右胶囊分段 关/开（关左开右），立即写入。 */
    private View settingCheckCustom(String label, String help,
                                    BoolGetter getter, BoolListener listener) {
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setPadding(0, dp(10), 0, dp(10));
        row.setMinimumHeight(dp(48));
        TextView text = new TextView(this);
        text.setText(label);
        text.setTextSize(sp(15));
        text.setTextColor(TEXT_MAIN);
        text.setPadding(0, 0, dp(8), 0);
        row.addView(text, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
        if (help != null && !help.isEmpty()) row.addView(helpButton(label, help));
        String[][] options = {{"0", "关"}, {"1", "开"}}; // 关左开右，值与判定不变
        List<TextView> segments = new ArrayList<>();
        LinearLayout seg = segControl(options, segments, value -> {
            boolean checked = "1".equals(value);
            if (checked == getter.get()) return;
            if (listener != null) listener.onChanged(checked);
            refreshSettingControls();
        });
        LinearLayout.LayoutParams segLp = new LinearLayout.LayoutParams(dp(104),
                ViewGroup.LayoutParams.WRAP_CONTENT);
        segLp.leftMargin = dp(8);
        row.addView(seg, segLp);
        Runnable refresher = () -> paintSeg(segments, options, getter.get() ? "1" : "0");
        refresher.run();
        settingRefreshers.add(refresher);
        return row;
    }

    private View settingCheck(String label, String help, String key, boolean def,
                              BoolListener onChanged) {
        return settingCheckCustom(label, help,
                () -> store.getSettingBoolean(key, def),
                checked -> {
                    store.putSetting(key, checked);
                    if (onChanged != null) onChanged.onChanged(checked);
                });
    }

    private TextView helpButton(String title, String help) {
        TextView button = new TextView(this);
        button.setText("?");
        button.setTextSize(sp(14));
        button.setTextColor(primaryDark());
        button.setGravity(Gravity.CENTER);
        button.setBackground(rounded(CHIP_BG, dp(11)));
        button.setOnClickListener(v -> new RoundedDialogBuilder()
                .setTitle(title)
                .setMessage(help)
                .setPositiveButton("已了解 👌", null)
                .show());
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(dp(22), dp(22));
        lp.leftMargin = dp(6);
        button.setLayoutParams(lp);
        return button;
    }

    /** 设置单选项：名称在上，胶囊分段选择器整行（选项多时等分不挤压）。 */
    private View settingRadioCustom(String label, String[][] options,
                                    StringGetter getter, ChipListener listener) {
        LinearLayout wrap = new LinearLayout(this);
        wrap.setOrientation(LinearLayout.VERTICAL);
        wrap.setPadding(0, dp(6), 0, dp(6));
        if (label != null && !label.isEmpty()) {
            TextView title = new TextView(this);
            title.setText(label);
            title.setTextSize(sp(15));
            title.setTextColor(TEXT_MAIN);
            title.setIncludeFontPadding(false);
            title.setPadding(0, dp(6), 0, dp(8));
            wrap.addView(title);
        }
        List<TextView> segments = new ArrayList<>();
        LinearLayout seg = segControl(options, segments, value -> {
            if (value.equals(getter.get())) return;
            if (listener != null) listener.onSelected(value);
            refreshSettingControls();
        });
        wrap.addView(seg, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        Runnable refresher = () -> paintSeg(segments, options, getter.get());
        refresher.run();
        settingRefreshers.add(refresher);
        return wrap;
    }

    private View settingRadio(String label, String[][] options, String key, String def,
                              ChipListener onChanged) {
        return settingRadioCustom(label, options,
                () -> store.getSettingString(key, def),
                value -> {
                    store.putSetting(key, value);
                    if (onChanged != null) onChanged.onSelected(value);
                });
    }

    /** 官方 InputItem：标签在上、输入框在下（最大宽约 300dp），失焦/确认时保存。 */
    private EditText settingInput(String label, String hint, int inputType,
                                  StringGetter getter, ChipListener onSave) {
        // 标签行由调用方用 settingLabel 放在输入框上方（官方标签在上）。
        EditText input = new EditText(this);
        input.setHint(hint);
        input.setHintTextColor(TEXT_SUB);
        input.setTextColor(TEXT_MAIN);
        input.setSingleLine(true);
        input.setTextSize(sp(14));
        input.setInputType(inputType);
        input.setBackground(rounded(CHIP_BG, dp(8)));
        input.setIncludeFontPadding(false);
        input.setPadding(dp(12), dp(10), dp(12), dp(10));
        input.setText(getter.get() == null ? "" : getter.get());
        int screenWidth = getResources().getDisplayMetrics().widthPixels;
        int width = Math.min(dp(300), screenWidth - dp(32));
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                width, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.topMargin = dp(4);
        lp.bottomMargin = dp(4);
        input.setLayoutParams(lp);
        input.setTag(label);
        input.setOnFocusChangeListener((v, hasFocus) -> {
            if (!hasFocus && onSave != null) onSave.onSelected(input.getText().toString());
        });
        input.setImeOptions(EditorInfo.IME_ACTION_DONE);
        input.setOnEditorActionListener((v, actionId, event) -> {
            if (actionId == EditorInfo.IME_ACTION_DONE) {
                input.clearFocus();
                return true;
            }
            return false;
        });
        settingRefreshers.add(() -> {
            if (!input.hasFocus()) {
                String value = getter.get() == null ? "" : getter.get();
                if (!value.equals(input.getText().toString())) input.setText(value);
            }
        });
        return input;
    }

    /** 官方 Slider：标题 + 右侧数值，松手保存。 */
    private View settingSlider(String label, String key, int def, int min, int max, int step) {
        LinearLayout wrap = new LinearLayout(this);
        wrap.setOrientation(LinearLayout.VERTICAL);
        LinearLayout titleRow = new LinearLayout(this);
        titleRow.setOrientation(LinearLayout.HORIZONTAL);
        titleRow.setGravity(Gravity.CENTER_VERTICAL);
        titleRow.setPadding(0, dp(10), 0, 0);
        TextView title = new TextView(this);
        title.setText(label);
        title.setTextSize(sp(15));
        title.setTextColor(TEXT_MAIN);
        titleRow.addView(title, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
        TextView valueText = new TextView(this);
        valueText.setTextSize(sp(14));
        valueText.setTextColor(TEXT_SUB);
        titleRow.addView(valueText);
        wrap.addView(titleRow);
        SeekBar seekBar = new SeekBar(this);
        seekBar.setMax((max - min) / step);
        seekBar.setProgressTintList(ColorStateList.valueOf(primary()));
        seekBar.setThumbTintList(ColorStateList.valueOf(primary()));
        int screenWidth = getResources().getDisplayMetrics().widthPixels;
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                Math.min(dp(300), screenWidth - dp(32)), ViewGroup.LayoutParams.WRAP_CONTENT);
        seekBar.setLayoutParams(lp);
        Runnable refresher = () -> {
            int value = clampInt(store.getSettingInt(key, def), min, max);
            updatingSettings = true;
            seekBar.setProgress((value - min) / step);
            valueText.setText(String.valueOf(value));
            updatingSettings = false;
        };
        refresher.run();
        settingRefreshers.add(refresher);
        seekBar.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            @Override
            public void onProgressChanged(SeekBar bar, int progress, boolean fromUser) {
                valueText.setText(String.valueOf(min + progress * step));
            }

            @Override
            public void onStartTrackingTouch(SeekBar bar) {
            }

            @Override
            public void onStopTrackingTouch(SeekBar bar) {
                if (updatingSettings) return;
                store.putSetting(key, min + bar.getProgress() * step);
                LxDesktopLyric.refreshSettings(LxActivity.this);
            }
        });
        wrap.addView(seekBar);
        return wrap;
    }

    private static int clampInt(int value, int min, int max) {
        return Math.max(min, Math.min(max, value));
    }

    /** 外部数据变化（同步/导入/弹窗操作）后，把全部设置控件按存储值刷新一遍。 */
    private void refreshSettingControls() {
        for (Runnable refresher : settingRefreshers) {
            try {
                refresher.run();
            } catch (Exception ignored) {
            }
        }
    }

    // ---------- 主题色块 ----------

    private void rebuildThemeGrid() {
        if (themeGrid == null) return;
        themeGrid.removeAllViews();
        String selectedId = theme.selectedId();
        for (LxTheme.Theme item : LxTheme.all()) {
            LinearLayout cell = new LinearLayout(this);
            cell.setOrientation(LinearLayout.VERTICAL);
            cell.setGravity(Gravity.CENTER_HORIZONTAL);
            View swatch = new View(this);
            // 暗黑 primary 也是天扬红，按 dark 区分画色块：暗黑深色底、天扬红红色
            GradientDrawable bg = rounded(item.dark
                    ? Color.rgb(28, 28, 30) : item.primaryColor, dp(8));
            if (item.id.equals(selectedId)) bg.setStroke(dp(2), primaryDark());
            else if (item.dark) bg.setStroke(dp(1), DIVIDER);
            swatch.setBackground(bg);
            cell.addView(swatch, new LinearLayout.LayoutParams(dp(52), dp(38)));
            TextView name = new TextView(this);
            name.setText(item.name);
            name.setTextSize(sp(12));
            name.setTextColor(item.id.equals(selectedId) ? primary() : TEXT_MAIN);
            name.setGravity(Gravity.CENTER);
            name.setPadding(0, dp(3), 0, 0);
            cell.addView(name);
            cell.setOnClickListener(v -> {
                if (item.id.equals(theme.selectedId()) && !theme.isAutoTheme()) return;
                theme.setSelectedTheme(item.id);
                applyThemeColors();
                toast("主题已切换");
                recreate();
            });
            themeGrid.addView(cell);
        }
    }

    // ---------- 自定义源 ----------

    /** 当前启用源名：common.apiSource 优先，否则第一个已启用脚本。 */
    private String currentApiSource() {
        if (engine == null) return "";
        List<String> names = engine.scriptNames();
        String saved = store.getSettingString("common.apiSource", "");
        if (saved != null && names.contains(saved)) return saved;
        for (String name : names) {
            try {
                if (engine.isEnabled(name)) return name;
            } catch (Exception ignored) {
            }
        }
        return "";
    }

    private void rebuildApiSourceList() {
        if (apiSourceList == null) return;
        apiSourceList.removeAllViews();
        if (engine == null) {
            // 极速切到「我的」时引擎可能还在后台初始化，先占位、就绪后补刷新
            apiListPendingEngine = true;
            apiSourceList.addView(smallText("音源加载中…"));
            return;
        }
        apiListPendingEngine = false;
        List<String> names = engine.scriptNames();
        if (names.isEmpty()) {
            apiSourceList.addView(smallText("暂无自定义源，点「自定义源管理」导入 LX 音源脚本"));
            return;
        }
        String current = currentApiSource();
        for (String name : names) {
            LinearLayout row = new LinearLayout(this);
            row.setOrientation(LinearLayout.HORIZONTAL);
            row.setGravity(Gravity.CENTER_VERTICAL);
            row.setPadding(0, dp(5), 0, dp(5));
            CheckBox checkBox = makeCheckBox();
            boolean selected = name.equals(current);
            checkBox.setChecked(selected);
            checkBox.setEnabled(!selected);
            row.addView(checkBox);
            TextView text = new TextView(this);
            text.setText(name);
            text.setTextSize(sp(15));
            text.setTextColor(selected ? primary() : TEXT_MAIN);
            text.setSingleLine(true);
            text.setEllipsize(TextUtils.TruncateAt.END);
            text.setPadding(dp(4), 0, 0, 0);
            row.addView(text, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
            row.setOnClickListener(v -> selectApiSource(name));
            checkBox.setOnClickListener(v -> selectApiSource(name));
            apiSourceList.addView(row);
        }
    }

    /** 官方单选语义：选中源为唯一启用源，其余禁用。 */
    private void selectApiSource(String name) {
        if (name.equals(currentApiSource())) return;
        store.putSetting("common.apiSource", name);
        for (String other : engine.scriptNames()) {
            try {
                engine.setEnabled(other, other.equals(name));
            } catch (Exception ignored) {
            }
        }
        toast("自定义源已切换为「" + name + "」");
        rebuildApiSourceList();
    }

    /** 自定义源管理弹窗（官方 UserApiEditModal + 粘贴导入多加）。 */
    private void showApiSourceManageDialog() {
        if (engine == null) {
            withEngine(this::showApiSourceManageDialog);
            return;
        }
        LinearLayout content = new LinearLayout(this);
        content.setOrientation(LinearLayout.VERTICAL);
        content.setPadding(dp(20), dp(8), dp(20), dp(4));
        LinearLayout listBox = new LinearLayout(this);
        listBox.setOrientation(LinearLayout.VERTICAL);
        content.addView(listBox);
        TextView faq = new TextView(this);
        faq.setText("源编写说明：FAQ");
        faq.setTextSize(sp(14));
        faq.setTextColor(primary());
        faq.setPadding(0, dp(10), 0, dp(4));
        faq.setOnClickListener(v -> openUrl(
                "https://lyswhut.github.io/lx-music-doc/mobile/custom-source"));
        content.addView(faq);
        content.addView(smallText("提示：虽然我们已经尽可能地隔离了脚本的运行环境，"
                + "但导入包含恶意行为的脚本仍可能会影响你的系统，请谨慎导入。"));
        ScrollView scroll = new ScrollView(this);
        scroll.addView(content);
        AlertDialog dialog = new RoundedDialogBuilder()
                .setTitle("自定义源管理（实验性）")
                .setView(scroll)
                .setPositiveButton("导入", null)
                .setNegativeButton("关闭", null)
                .create();
        dialog.setCanceledOnTouchOutside(false);
        Runnable[] refreshList = new Runnable[1];
        refreshList[0] = () -> {
            listBox.removeAllViews();
            List<String> names = engine.scriptNames();
            if (names.isEmpty()) {
                listBox.addView(smallText("这里竟然是空的 😲"));
                return;
            }
            String current = currentApiSource();
            for (String name : names) {
                LinearLayout row = new LinearLayout(this);
                row.setOrientation(LinearLayout.VERTICAL);
                row.setPadding(0, dp(8), 0, dp(8));
                LinearLayout line1 = new LinearLayout(this);
                line1.setOrientation(LinearLayout.HORIZONTAL);
                line1.setGravity(Gravity.CENTER_VERTICAL);
                TextView nameView = new TextView(this);
                nameView.setText(name);
                nameView.setTextSize(sp(15));
                nameView.setTextColor(name.equals(current) ? primary() : TEXT_MAIN);
                nameView.setSingleLine(true);
                nameView.setEllipsize(TextUtils.TruncateAt.END);
                line1.addView(nameView,
                        new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
                TextView delete = new TextView(this);
                delete.setText("×");
                delete.setTextSize(sp(20));
                delete.setTextColor(Color.rgb(220, 53, 69));
                delete.setPadding(dp(10), 0, dp(2), 0);
                delete.setOnClickListener(v -> new RoundedDialogBuilder()
                        .setMessage("你真的要移除「" + name + "」吗？")
                        .setPositiveButton("是的", (d, which) -> {
                            try {
                                engine.deleteScript(name);
                            } catch (Exception e) {
                                toast("删除失败：" + msg(e));
                            }
                            if (name.equals(store.getSettingString("common.apiSource", ""))) {
                                List<String> left = engine.scriptNames();
                                store.putSetting("common.apiSource",
                                        left.isEmpty() ? "" : left.get(0));
                            }
                            refreshList[0].run();
                            rebuildApiSourceList();
                        })
                        .setNegativeButton("不不不，点错了", null)
                        .show());
                line1.addView(delete);
                row.addView(line1);
                LinearLayout line2 = new LinearLayout(this);
                line2.setOrientation(LinearLayout.HORIZONTAL);
                line2.setGravity(Gravity.CENTER_VERTICAL);
                CheckBox allowUpdate = makeCheckBox();
                String allowKey = "userApi.allowShowUpdateAlert." + name;
                allowUpdate.setChecked(store.getSettingBoolean(allowKey, true));
                allowUpdate.setOnCheckedChangeListener((b, isChecked) ->
                        store.putSetting(allowKey, isChecked));
                line2.addView(allowUpdate);
                TextView allowText = new TextView(this);
                allowText.setText("允许显示更新弹窗");
                allowText.setTextSize(sp(13));
                allowText.setTextColor(TEXT_SUB);
                line2.addView(allowText);
                CheckBox enabledBox = makeCheckBox();
                boolean enabled = true;
                try {
                    enabled = engine.isEnabled(name);
                } catch (Exception ignored) {
                }
                enabledBox.setChecked(enabled);
                enabledBox.setOnCheckedChangeListener((b, isChecked) -> {
                    try {
                        engine.setEnabled(name, isChecked);
                    } catch (Exception e) {
                        toast("设置失败：" + msg(e));
                    }
                    // 多加：管理弹窗里可多开启用，apiSource 跟随第一个启用源
                    store.putSetting("common.apiSource", currentApiSource());
                    rebuildApiSourceList();
                });
                LinearLayout.LayoutParams enabledLp = new LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
                enabledLp.leftMargin = dp(16);
                line2.addView(enabledBox, enabledLp);
                TextView enabledText = new TextView(this);
                enabledText.setText("启用");
                enabledText.setTextSize(sp(13));
                enabledText.setTextColor(TEXT_SUB);
                line2.addView(enabledText);
                row.addView(line2);
                listBox.addView(row);
                listBox.addView(divider());
            }
        };
        refreshList[0].run();
        dialog.setOnShowListener(d -> dialog.getButton(AlertDialog.BUTTON_POSITIVE)
                .setOnClickListener(v -> {
                    if (engine.scriptNames().size() > 20) {
                        toast("最多只能同时存在 20 个源哦🤪 想要继续导入的话，请先移除一些旧的源腾出位置吧");
                        return;
                    }
                    new RoundedDialogBuilder()
                            .setItems(new String[]{"本地导入", "在线导入", "粘贴导入"},
                                    (dd, which) -> {
                                        dialog.dismiss();
                                        if (which == 0) pickFile(REQ_SCRIPT_FILE);
                                        else if (which == 1) showLinkImportDialog();
                                        else showPasteImportDialog();
                                    })
                            .show();
                }));
        dialog.show();
    }

    // ---------- 桌面歌词开关 / 定时关闭 / 缓存大小 ----------

    private void setDesktopLyricEnabled(boolean checked) {
        if (!checked) {
            pendingDesktopLyric = false;
            LxDesktopLyric.stop(this);
            toast("桌面歌词已关闭");
            return;
        }
        if (LxDesktopLyric.canDraw(this)) {
            if (LxDesktopLyric.start(this)) {
                LxDesktopLyric.refreshSettings(this);
                toast("桌面歌词已开启");
            } else {
                toast("桌面歌词开启失败");
                refreshSettingControls();
            }
            return;
        }
        new RoundedDialogBuilder()
                .setMessage("桌面歌词功能需要在系统权限设置中授予 LX Music 显示悬浮窗口的权限才能使用，"
                        + "是否去相关界面授予该权限？")
                .setPositiveButton("去开启", (dialog, which) -> {
                    pendingDesktopLyric = true;
                    try {
                        startActivity(LxDesktopLyric.permissionIntent(this));
                    } catch (Exception e) {
                        pendingDesktopLyric = false;
                        toast("打不开权限设置页");
                    }
                    refreshSettingControls();
                })
                .setNegativeButton("取消", (dialog, which) -> refreshSettingControls())
                .setOnCancelListener(dialog -> refreshSettingControls())
                .show();
    }

    private void startSleepTimer(int minutes) {
        LxPlayer.get(this).setSleepTimer(minutes);
        store.putSetting("player.timeoutExit", String.valueOf(minutes));
        toast(minutes + " 分钟后暂停播放");
        refreshSleepStatus();
    }

    /** 官方最大缓存：空/0/负数/非数字 = 禁用缓存（存空串），上限截断。 */
    private void saveCacheSize(String value) {
        String text = value == null ? "" : value.trim();
        long size;
        try {
            size = Long.parseLong(text);
        } catch (Exception e) {
            size = 0;
        }
        if (size <= 0) {
            store.putSetting("player.cacheSize", "");
            if (cacheSizeInput != null && !cacheSizeInput.hasFocus()) {
                cacheSizeInput.setText("");
            }
        } else {
            long capped = Math.min(size, 1024L * 1024 * 1024);
            store.putSetting("player.cacheSize", String.valueOf(capped));
            if (cacheSizeInput != null && !cacheSizeInput.hasFocus()
                    && !String.valueOf(capped).equals(cacheSizeInput.getText().toString())) {
                cacheSizeInput.setText(String.valueOf(capped));
            }
        }
        toast("缓存设置完毕，重启应用后生效");
    }

    // ---------- 字号（changes25：字体大小设置已删，恒标准倍率） ----------

    private float sp(float base) {
        return base;
    }

    private void notifySongAdapters() {
        if (searchAdapter != null) searchAdapter.notifyDataSetChanged();
        if (detailAdapter != null) detailAdapter.notifyDataSetChanged();
    }

    // ---------- 数据同步（坚果云 WebDAV） ----------

    private void saveDavInputs() {
        if (davUrlInput == null) return;
        String url = davUrlInput.getText().toString().trim();
        webDav.saveAccount(url,
                davUserInput.getText().toString(),
                davPassInput.getText().toString());
        if (url.startsWith("http://") || url.startsWith("https://")) addDavHistory(url);
        updateDavStatus();
    }

    private void saveDavUrl(String value) {
        String url = value == null ? "" : value.trim();
        if (!url.isEmpty() && !url.startsWith("http://") && !url.startsWith("https://")) {
            toast("地址需要以「http://」或「https://」开头！");
            if (davUrlInput != null) davUrlInput.setText(webDav.getUrl());
            return;
        }
        saveDavInputs();
    }

    private List<String> davHistory() {
        List<String> result = new ArrayList<>();
        try {
            String json = store.getSettingString("sync.hostHistory", "[]");
            JsonArray arr = JsonParser.parseString(json).getAsJsonArray();
            for (int i = 0; i < arr.size(); i++) result.add(arr.get(i).getAsString());
        } catch (Exception ignored) {
        }
        return result;
    }

    private void addDavHistory(String url) {
        List<String> history = davHistory();
        history.remove(url);
        history.add(0, url);
        while (history.size() > 10) history.remove(history.size() - 1);
        JsonArray arr = new JsonArray();
        for (String item : history) arr.add(item);
        store.putSetting("sync.hostHistory", arr.toString());
    }

    private void showDavHistoryDialog() {
        List<String> history = davHistory();
        if (history.isEmpty()) {
            new RoundedDialogBuilder()
                    .setTitle("连接历史")
                    .setMessage("这里啥也没有😮")
                    .setPositiveButton("关闭", null)
                    .show();
            return;
        }
        LinearLayout content = new LinearLayout(this);
        content.setOrientation(LinearLayout.VERTICAL);
        content.setPadding(dp(20), dp(8), dp(20), dp(8));
        AlertDialog dialog = new RoundedDialogBuilder()
                .setTitle("连接历史")
                .setView(content)
                .setNegativeButton("关闭", null)
                .create();
        for (String url : history) {
            LinearLayout row = new LinearLayout(this);
            row.setOrientation(LinearLayout.HORIZONTAL);
            row.setGravity(Gravity.CENTER_VERTICAL);
            row.setPadding(0, dp(8), 0, dp(8));
            TextView text = new TextView(this);
            text.setText(url);
            text.setTextSize(sp(14));
            text.setTextColor(TEXT_MAIN);
            text.setSingleLine(true);
            text.setEllipsize(TextUtils.TruncateAt.END);
            row.addView(text, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
            row.setOnClickListener(v -> {
                if (davUrlInput != null) davUrlInput.setText(url);
                saveDavInputs();
                dialog.dismiss();
            });
            TextView delete = new TextView(this);
            delete.setText("×");
            delete.setTextSize(sp(20));
            delete.setTextColor(Color.rgb(220, 53, 69));
            delete.setPadding(dp(10), 0, dp(2), 0);
            delete.setOnClickListener(v -> {
                List<String> next = davHistory();
                next.remove(url);
                JsonArray arr = new JsonArray();
                for (String item : next) arr.add(item);
                store.putSetting("sync.hostHistory", arr.toString());
                dialog.dismiss();
                showDavHistoryDialog();
            });
            row.addView(delete);
            content.addView(row);
            content.addView(divider());
        }
        dialog.show();
    }

    private void updateDavStatus() {
        if (syncAddressText != null) {
            String url = webDav.getUrl();
            syncAddressText.setText("当前设备地址："
                    + (url == null || url.isEmpty() ? "未配置" : url));
        }
        if (davStatus == null) return;
        if (!webDav.isConfigured()) {
            davStatus.setText("状态：未配置账号");
            return;
        }
        long last = webDav.getLastSyncAt();
        davStatus.setText("状态：" + (last > 0
                ? "上次同步 " + new SimpleDateFormat("MM-dd HH:mm", Locale.getDefault())
                        .format(new Date(last))
                : "已配置，尚未同步"));
    }

    private static String formatSyncTime(long millis) {
        if (millis <= 0) return "未知";
        return new SimpleDateFormat("MM-dd HH:mm", Locale.getDefault()).format(new Date(millis));
    }

    /** 同步/测试回调：成功后刷新我的页（主题被云端改了则重建界面），冲突弹窗选方向。 */
    private LxWebDav.Callback davCallback(boolean refreshAfter) {
        final String themeBefore = theme.currentId();
        return new LxWebDav.Callback() {
            @Override public void onSuccess(String message) {
                ui(() -> {
                    setLoading(false);
                    toast(message);
                    LxSettingsUi.logSync(message);
                    if (refreshAfter) afterExternalDataChanged(themeBefore);
                    else updateDavStatus();
                });
            }
            @Override public void onError(String message) {
                ui(() -> {
                    setLoading(false);
                    toast(message);
                    LxSettingsUi.logSync("同步失败：" + message);
                    updateDavStatus();
                });
            }
            @Override public void onConflict(long cloudModified, long localModified) {
                ui(() -> {
                    setLoading(false);
                    if (!alive()) return;
                    new RoundedDialogBuilder()
                            .setTitle("同步冲突")
                            .setMessage("云端备份（" + formatSyncTime(cloudModified)
                                    + "）与本地数据（" + formatSyncTime(localModified)
                                    + "）都有更新，以哪边为准？另一边将被覆盖。")
                            .setPositiveButton("以本地为准上传", (dialog, which) -> {
                                setLoading(true);
                                webDav.upload(davCallback(true));
                            })
                            .setNegativeButton("以云端为准下载", (dialog, which) -> {
                                setLoading(true);
                                webDav.download(davCallback(true));
                            })
                            .setNeutralButton("取消", null)
                            .show();
                });
            }
        };
    }

    /** 同步下载/备份导入后：主题变了重建界面，否则刷新我的页。 */
    private void afterExternalDataChanged(String themeBefore) {
        if (!themeBefore.equals(theme.currentId())) {
            applyThemeColors();
            recreate();
            return;
        }
        refreshMyPage();
    }

    // ---------- 其他：缓存 / 不喜欢规则 / 日志 ----------

    private void refreshCacheSize() {
        if (cacheSizeText == null) return;
        new Thread(() -> {
            long total = 0;
            for (java.io.File dir : LxSettingsUi.cacheDirs(getApplicationContext())) {
                total += LxSettingsUi.dirSize(dir);
            }
            final long size = total;
            ui(() -> {
                if (cacheSizeText != null) {
                    cacheSizeText.setText("当前已用缓存大小：" + LxSettingsUi.formatSize(size));
                }
            });
        }).start();
    }

    private void clearResourceCache() {
        new Thread(() -> {
            for (java.io.File dir : LxSettingsUi.cacheDirs(getApplicationContext())) {
                LxSettingsUi.clearDir(dir);
            }
            ui(() -> {
                toast("缓存清理完成");
                refreshCacheSize();
            });
        }).start();
    }

    private void refreshDislikeRuleCount() {
        if (dislikeRuleCountText != null) {
            dislikeRuleCountText.setText("规则数量："
                    + LxSettingsUi.dislikeRuleCount(LxSettingsUi.dislikeRules(store)));
        }
    }

    private void showDislikeRulesDialog() {
        LinearLayout content = new LinearLayout(this);
        content.setOrientation(LinearLayout.VERTICAL);
        content.setPadding(dp(20), dp(8), dp(20), 0);
        EditText input = new EditText(this);
        input.setHint("歌曲名@艺术家\n歌曲名\n@艺术家");
        input.setMinLines(6);
        input.setGravity(Gravity.TOP);
        input.setTextSize(sp(14));
        String existing = LxSettingsUi.dislikeRules(store);
        input.setText(existing.isEmpty() ? "" : existing + "\n");
        input.setSelection(input.getText().length());
        content.addView(input);
        TextView tips = smallText("1. 每条一行，若歌曲或者艺术家名字中存在「@」符号，需要将其替换成「#」\n"
                + "2. 指定某艺术家的某首歌：歌曲名@艺术家\n"
                + "3. 指定某首歌：歌曲名\n"
                + "4. 指定某艺术家：@艺术家");
        content.addView(tips);
        new RoundedDialogBuilder()
                .setTitle("「不喜欢的歌曲」规则")
                .setView(content)
                .setPositiveButton("确认", (dialog, which) -> {
                    String text = input.getText().toString().trim();
                    if (!text.equals(existing.trim())) {
                        store.putSetting(LxSettingsUi.KEY_DISLIKE_RULES, text);
                        toast("已保存");
                        refreshDislikeRuleCount();
                    }
                })
                .setNegativeButton("取消", null)
                .show();
    }

    private void showLogDialog() {
        String log = LxSettingsUi.logText();
        TextView text = new TextView(this);
        text.setText(log.isEmpty() ? "日志是空的哦~" : log);
        text.setTextSize(sp(13));
        text.setTextColor(TEXT_MAIN);
        text.setTextIsSelectable(true);
        text.setPadding(dp(20), dp(12), dp(20), dp(12));
        ScrollView scroll = new ScrollView(this);
        scroll.addView(text);
        AlertDialog.Builder builder = new RoundedDialogBuilder()
                .setTitle("错误日志")
                .setView(scroll)
                .setNegativeButton("关闭", null);
        if (!log.isEmpty()) {
            builder.setPositiveButton("清空", (dialog, which) -> {
                LxSettingsUi.clearLog();
                toast("日志清理完成");
            });
        }
        builder.show();
    }

    // ---------- 软件更新 / 关于 ----------

    private String appVersionName() {
        try {
            String name = getPackageManager()
                    .getPackageInfo(getPackageName(), 0).versionName;
            return name == null || name.isEmpty() ? "1.0" : name;
        } catch (Exception e) {
            return "1.0";
        }
    }

    private TextView aboutText(String text) {
        TextView view = new TextView(this);
        view.setText(text);
        view.setTextSize(sp(14));
        view.setTextColor(TEXT_MAIN);
        view.setPadding(0, dp(6), 0, dp(2));
        view.setLineSpacing(0, 1.25f);
        return view;
    }

    private LinearLayout aboutLink(String prefix, String linkText, String url) {
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.VERTICAL);
        if (prefix != null && !prefix.isEmpty()) row.addView(aboutText(prefix));
        TextView link = new TextView(this);
        link.setText(linkText);
        link.setTextSize(sp(14));
        link.setTextColor(primary());
        link.setPadding(0, dp(2), 0, dp(6));
        link.setOnClickListener(v -> openUrl(url));
        row.addView(link);
        return row;
    }

    private void openUrl(String url) {
        try {
            startActivity(new Intent(Intent.ACTION_VIEW, Uri.parse(url)));
        } catch (Exception e) {
            toast("打不开链接");
        }
    }

    /** 刷新下载目录分区：实际生效目录（SAF 选择 > 自定义 > 根目录 > 应用目录）+ 授权按钮显隐。 */
    private void refreshDownloadDirUi() {
        if (downloadDirText == null) return;
        try {
            boolean saf = LxDownload.isSafActive(this);
            String dir = LxDownload.effectiveDirDisplay(this);
            String custom = LxDownload.customDir(this);
            boolean root = LxDownload.isRootDirActive(this);
            boolean access = LxDownload.hasAllFilesAccess();
            String kind = saf ? "（选择目录）"
                    : custom != null && !custom.isEmpty() && dir.equals(custom) ? "（自定义）"
                    : root ? "（根目录）" : "（应用目录）";
            downloadDirText.setText("当前下载目录：" + dir + kind);
            if (downloadSafClearBtn != null) {
                downloadSafClearBtn.setVisibility(
                        LxDownload.safTreeUri(this) != null ? View.VISIBLE : View.GONE);
            }
            if (downloadAuthHint != null) {
                downloadAuthHint.setVisibility(access || saf ? View.GONE : View.VISIBLE);
            }
            if (downloadAuthBtn != null) {
                downloadAuthBtn.setVisibility(access || saf ? View.GONE : View.VISIBLE);
            }
        } catch (Exception e) {
            downloadDirText.setText("当前下载目录：读取失败");
        }
    }

    /** 系统文件选择器选存储目录（SAF tree，持久化授权，免所有文件访问权限）。 */
    private void pickDownloadTree() {
        Intent intent = new Intent(Intent.ACTION_OPEN_DOCUMENT_TREE);
        intent.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION
                | Intent.FLAG_GRANT_WRITE_URI_PERMISSION
                | Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION);
        try {
            startActivityForResult(intent, REQ_SAF_TREE);
        } catch (Exception e) {
            toast("没有可用的文件选择器");
        }
    }

    /** 修改下载目录弹窗：输入绝对路径保存，清空或「恢复默认」回默认目录。 */
    private void showDownloadDirDialog() {
        LinearLayout layout = new LinearLayout(this);
        layout.setOrientation(LinearLayout.VERTICAL);
        layout.setPadding(dp(20), dp(8), dp(20), 0);
        EditText input = new EditText(this);
        input.setHint("目录绝对路径，如 /sdcard/天扬影视音乐（清空恢复默认）");
        input.setSingleLine(true);
        String custom = "";
        try {
            custom = LxDownload.customDir(this);
            input.setText(custom == null || custom.isEmpty()
                    ? LxDownload.dirPath(this) : custom);
        } catch (Exception ignored) {
        }
        input.setSelection(input.getText().length());
        layout.addView(input);
        layout.addView(smallText("新下载的歌曲与导出的备份将写入该目录；已下载歌曲不迁移。"
                + "目录不可写时自动回退默认目录。"
                + (LxDownload.isSafActive(this)
                        ? "当前已用「选择目录」，其优先于手动路径，清除选择后手动路径才生效。" : "")));
        new RoundedDialogBuilder()
                .setTitle("修改下载目录")
                .setView(layout)
                .setPositiveButton("保存", (dialog, which) -> {
                    String path = input.getText().toString().trim();
                    try {
                        LxDownload.setCustomDir(this, path);
                        String effective = LxDownload.effectiveDirDisplay(this);
                        if (!path.isEmpty() && !path.equals(effective)) {
                            toastLong("该目录不可用，实际使用：" + effective);
                        } else {
                            toast(path.isEmpty() ? "已恢复默认下载目录" : "下载目录已修改");
                        }
                    } catch (Exception e) {
                        toast("修改失败：" + msg(e));
                    }
                    refreshDownloadDirUi();
                    refreshMyCounts();
                })
                .setNeutralButton("恢复默认", (dialog, which) -> {
                    try {
                        LxDownload.setCustomDir(this, "");
                        toast("已恢复默认下载目录");
                    } catch (Exception e) {
                        toast("修改失败：" + msg(e));
                    }
                    refreshDownloadDirUi();
                    refreshMyCounts();
                })
                .setNegativeButton("取消", null)
                .show();
    }

    /**
     * 导出全量备份直写实际生效下载目录（SAF 选择目录或文件目录，lx-backup.json）
     * 并提示完整路径；写入失败时回退 SAF createDocument 让用户选位置。
     */
    private void exportToDownloadDir() {
        new Thread(() -> {
            try {
                String path = LxDownload.writeTextToDownloadDir(
                        getApplicationContext(), "lx-backup.json", store.exportBackup());
                ui(() -> toastLong("已导出到 " + path));
            } catch (Exception e) {
                ui(() -> {
                    toast("直接写入下载目录失败，改用文件选择器");
                    createDocument(REQ_BACKUP_EXPORT, "lx-backup.json");
                });
            }
        }).start();
    }

    private void toastLong(String text) {
        if (!alive()) return;
        Toast.makeText(getApplicationContext(), text, Toast.LENGTH_LONG).show();
    }

    private void createDocument(int requestCode, String fileName) {
        Intent intent = new Intent(Intent.ACTION_CREATE_DOCUMENT);
        intent.addCategory(Intent.CATEGORY_OPENABLE);
        intent.setType("application/json");
        intent.putExtra(Intent.EXTRA_TITLE, fileName);
        try {
            startActivityForResult(intent, requestCode);
        } catch (Exception e) {
            toast("没有可用的文件选择器");
        }
    }

    // ---------- 我的页刷新 ----------

    private LinearLayout entryRow(String title, TextView countView, View.OnClickListener listener) {
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setPadding(0, dp(6), 0, dp(6));
        row.setMinimumHeight(dp(48));
        TextView name = new TextView(this);
        name.setText(title);
        name.setTextSize(sp(15));
        name.setTextColor(TEXT_MAIN);
        name.setSingleLine(true);
        name.setEllipsize(TextUtils.TruncateAt.END);
        name.setIncludeFontPadding(false);
        row.addView(name, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
        countView.setTextSize(sp(13));
        countView.setTextColor(TEXT_SUB);
        countView.setSingleLine(true);
        countView.setIncludeFontPadding(false);
        row.addView(countView);
        row.setOnClickListener(listener);
        return row;
    }

    private void refreshMyCounts() {
        if (favoriteCount != null) favoriteCount.setText(loadFavorites(store).size() + " 首 ›");
        if (downloadCount != null) {
            downloadCount.setText(LxDownload.list(this).size() + " 首 ›");
        }
        if (dislikeCount != null) dislikeCount.setText(store.loadDislikeIds().size() + " 首 ›");
    }

    private void refreshSleepStatus() {
        if (sleepStatus == null) return;
        mainHandler.removeCallbacks(sleepTick);
        LxPlayer player = LxPlayer.get(this);
        if (player.isSleepTimerActive()) {
            long remainingSec = (player.getSleepTimerRemainingMs() + 999) / 1000;
            String remaining = remainingSec >= 3600
                    ? String.format(Locale.getDefault(), "%d:%02d:%02d",
                            remainingSec / 3600, remainingSec % 3600 / 60, remainingSec % 60)
                    : formatDuration((int) remainingSec);
            sleepStatus.setText("已开启：" + remaining + " 后暂停播放");
            if (alive()) mainHandler.postDelayed(sleepTick, 1000);
        } else {
            sleepStatus.setText("未开启");
        }
    }

    private void showCustomSleepDialog() {
        EditText input = new EditText(this);
        input.setHint("分钟数，如 45");
        input.setInputType(InputType.TYPE_CLASS_NUMBER);
        input.setSingleLine(true);
        new RoundedDialogBuilder()
                .setTitle("自定义定时关闭")
                .setView(input)
                .setPositiveButton("开启", (dialog, which) -> {
                    int minutes;
                    try {
                        minutes = Integer.parseInt(input.getText().toString().trim());
                    } catch (Exception e) {
                        minutes = 0;
                    }
                    if (minutes <= 0 || minutes > 24 * 60) {
                        toast("请输入 1~1440 分钟");
                        return;
                    }
                    startSleepTimer(minutes);
                })
                .setNegativeButton("取消", null)
                .show();
    }

    private void refreshHeaderButtons() {
        boolean showBack = store.getSettingBoolean("common.showBackBtn", false);
        boolean showExit = store.getSettingBoolean("common.showExitBtn", true);
        if (headerBackBtn != null) {
            headerBackBtn.setVisibility(showBack ? View.VISIBLE : View.GONE);
        }
        if (headerExitBtn != null) {
            headerExitBtn.setVisibility(showExit ? View.VISIBLE : View.GONE);
        }
        // 两钮都关时整行隐藏，搜索框置顶不留空行
        if (headerBar != null) {
            headerBar.setVisibility(showBack || showExit ? View.VISIBLE : View.GONE);
        }
    }

    private void refreshMyPage() {
        // 全局状态先刷新：同步/导入改了设置时，即使「我的」页还没懒建，
        // 已建的搜索页列表样式、平台下拉文案与顶栏按钮也要跟上；
        // 「我的」页自身的控件等它首次构建时读的即是最新值。
        showAlbumName = store.getSettingBoolean("list.isShowAlbumName", false);
        showInterval = store.getSettingBoolean("list.isShowInterval", true);
        notifySongAdapters();
        refreshSourceChipLabels();
        refreshHeaderButtons();
        refreshMyListsPage();
        if (myPageRoot == null) return;
        refreshMyCounts();
        refreshSleepStatus();
        refreshSettingControls();
        rebuildThemeGrid();
        rebuildApiSourceList();
        updateDavStatus();
        refreshDislikeRuleCount();
        refreshCacheSize();
        refreshDownloadDirUi();
        if (versionText != null) versionText.setText("当前版本：" + appVersionName());
    }

    // ------------------------------------------------------------------ 音源导入

    private void pickFile(int requestCode) {
        // common.useSystemFileSelector：开=系统文件选择器（OPEN_DOCUMENT），
        // 关=回退 ACTION_GET_CONTENT 选择方式。
        boolean systemSelector = store.getSettingBoolean("common.useSystemFileSelector", true);
        Intent intent = new Intent(systemSelector
                ? Intent.ACTION_OPEN_DOCUMENT : Intent.ACTION_GET_CONTENT);
        intent.addCategory(Intent.CATEGORY_OPENABLE);
        intent.setType("*/*");
        if (requestCode == REQ_SCRIPT_FILE) {
            intent.putExtra(Intent.EXTRA_ALLOW_MULTIPLE, true); // 音源本地导入支持多选
        }
        try {
            startActivityForResult(intent, requestCode);
        } catch (Exception e) {
            toast("没有可用的文件选择器");
        }
    }

    private void showLinkImportDialog() {
        EditText input = new EditText(this);
        input.setHint("请输入 HTTP 链接");
        input.setSingleLine(true);
        new RoundedDialogBuilder()
                .setTitle("在线导入")
                .setView(input)
                .setPositiveButton("导入", (dialog, which) -> {
                    String url = input.getText().toString().trim();
                    if (!url.startsWith("http://") && !url.startsWith("https://")) {
                        toast("请输入 HTTP 链接");
                        return;
                    }
                    downloadScript(url);
                })
                .setNegativeButton("取消", null)
                .show();
    }

    private void showPasteImportDialog() {
        LinearLayout layout = new LinearLayout(this);
        layout.setOrientation(LinearLayout.VERTICAL);
        layout.setPadding(dp(20), dp(8), dp(20), 0);
        EditText nameInput = new EditText(this);
        nameInput.setHint("音源名称（可空，自动取脚本 @name）");
        nameInput.setSingleLine(true);
        layout.addView(nameInput);
        EditText scriptInput = new EditText(this);
        scriptInput.setHint("粘贴 LX 音源脚本全文");
        scriptInput.setMinLines(6);
        scriptInput.setGravity(Gravity.TOP);
        layout.addView(scriptInput);
        new RoundedDialogBuilder()
                .setTitle("粘贴脚本导入")
                .setView(layout)
                .setPositiveButton("导入", (dialog, which) -> {
                    String script = scriptInput.getText().toString();
                    if (script.trim().isEmpty()) {
                        toast("脚本为空");
                        return;
                    }
                    String name = nameInput.getText().toString().trim();
                    if (name.isEmpty()) name = parseScriptName(script);
                    if (name.isEmpty()) name = "粘贴音源";
                    importScript(name, script);
                })
                .setNegativeButton("取消", null)
                .show();
    }

    private void downloadScript(String url) {
        setLoading(true);
        toast("下载音源中…");
        new Thread(() -> {
            try {
                String script = httpGet(url);
                String name = parseScriptName(script);
                if (name.isEmpty()) name = fileNameFromUrl(url);
                final String finalName = name;
                ui(() -> {
                    setLoading(false);
                    importScript(finalName, script);
                });
            } catch (Exception e) {
                ui(() -> {
                    setLoading(false);
                    LxSettingsUi.logUserApi("自定义源导入失败：" + msg(e));
                    toast("自定义源导入失败：" + msg(e));
                });
            }
        }).start();
    }

    private void importScript(String name, String script) {
        if (engine == null) {
            withEngine(() -> importScript(name, script));
            return;
        }
        if (tryImportScript(name, script)) toast("导入成功 🎉");
        else toast("自定义源导入失败");
        refreshMyPage();
    }

    /** 导入单个音源（不弹 toast，供多选批量汇总）；引擎未就绪返回 false。 */
    private boolean tryImportScript(String name, String script) {
        if (engine == null) return false;
        try {
            engine.importScript(name, script);
            try {
                engine.setEnabled(name, true);
            } catch (Exception ignored) {
            }
            if (store.getSettingString("common.apiSource", "").isEmpty()) {
                store.putSetting("common.apiSource", name);
            }
            LxSettingsUi.logUserApi("导入自定义源「" + name + "」成功");
            return true;
        } catch (Exception e) {
            LxSettingsUi.logUserApi("自定义源导入失败：" + msg(e));
            return false;
        }
    }

    private static String httpGet(String url) throws Exception {
        HttpURLConnection conn = (HttpURLConnection) new URL(url).openConnection();
        conn.setConnectTimeout(15000);
        conn.setReadTimeout(30000);
        conn.setInstanceFollowRedirects(true);
        conn.setRequestProperty("User-Agent", "Mozilla/5.0 (Linux; Android) AppleWebKit/537.36");
        int code = conn.getResponseCode();
        if (code < 200 || code >= 300) throw new Exception("HTTP " + code);
        try (InputStream in = conn.getInputStream()) {
            return readAll(in);
        } finally {
            conn.disconnect();
        }
    }

    private static String readAll(InputStream in) throws Exception {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        byte[] buf = new byte[8192];
        int n;
        while ((n = in.read(buf)) > 0) out.write(buf, 0, n);
        return new String(out.toByteArray(), StandardCharsets.UTF_8);
    }

    /** 取 LX 脚本头部注释里的 @name。 */
    static String parseScriptName(String script) {
        if (script == null) return "";
        String head = script.length() > 4000 ? script.substring(0, 4000) : script;
        Matcher m = Pattern.compile("@name\\s+([^\\r\\n*]+)").matcher(head);
        return m.find() ? m.group(1).trim() : "";
    }

    private static String fileNameFromUrl(String url) {
        String name = url;
        int q = name.indexOf('?');
        if (q >= 0) name = name.substring(0, q);
        int slash = name.lastIndexOf('/');
        if (slash >= 0) name = name.substring(slash + 1);
        if (name.endsWith(".js")) name = name.substring(0, name.length() - 3);
        return name.isEmpty() ? "链接音源" : name;
    }

    @Override
    protected void onActivityResult(int requestCode, int resultCode, Intent data) {
        super.onActivityResult(requestCode, resultCode, data);
        // 取消选择（resultCode 非 OK / 无数据）不改变任何现有设置
        if (resultCode != RESULT_OK || data == null) return;
        if (requestCode == REQ_LOCAL_TREE) {
            Uri tree = data.getData();
            if (tree == null) return;
            try {
                int flags = data.getFlags() & Intent.FLAG_GRANT_READ_URI_PERMISSION;
                if (flags == 0) flags = Intent.FLAG_GRANT_READ_URI_PERMISSION;
                getContentResolver().takePersistableUriPermission(tree, flags);
                List<String> dirs = localDirs();
                if (dirs.contains(tree.toString())) {
                    toast("这个目录已经添加过了");
                } else {
                    dirs.add(tree.toString());
                    saveLocalDirs(dirs);
                    toast("已添加目录，共 " + dirs.size() + " 个");
                }
            } catch (Exception e) {
                toast("添加目录失败：" + msg(e));
            }
            refreshDetailActions();
            if ("local".equals(detailKind)) loadDetail(true);
            return;
        }
        if (requestCode == REQ_SAF_TREE) {
            Uri tree = data.getData();
            if (tree == null) return;
            try {
                int flags = data.getFlags() & (Intent.FLAG_GRANT_READ_URI_PERMISSION
                        | Intent.FLAG_GRANT_WRITE_URI_PERMISSION);
                if (flags == 0) {
                    flags = Intent.FLAG_GRANT_READ_URI_PERMISSION
                            | Intent.FLAG_GRANT_WRITE_URI_PERMISSION;
                }
                getContentResolver().takePersistableUriPermission(tree, flags);
                LxDownload.setSafTreeUri(this, tree.toString());
                toast("下载目录已设为：" + LxDownload.effectiveDirDisplay(this));
            } catch (Exception e) {
                toast("选择目录失败：" + msg(e));
            }
            refreshDownloadDirUi();
            refreshMyCounts();
            return;
        }
        if (requestCode == REQ_SCRIPT_FILE) {
            // 多选走 ClipData，单选走 data.getData()，两者兼容
            List<Uri> uris = new ArrayList<>();
            ClipData clip = data.getClipData();
            if (clip != null) {
                for (int i = 0; i < clip.getItemCount(); i++) {
                    Uri itemUri = clip.getItemAt(i).getUri();
                    if (itemUri != null) uris.add(itemUri);
                }
            }
            if (uris.isEmpty() && data.getData() != null) uris.add(data.getData());
            if (uris.isEmpty()) return;
            new Thread(() -> {
                List<String[]> scripts = new ArrayList<>(); // {name, script}
                int readFailed = 0;
                for (Uri uri : uris) {
                    try {
                        String script;
                        try (InputStream in = getContentResolver().openInputStream(uri)) {
                            if (in == null) throw new Exception("打不开文件");
                            script = readAll(in);
                        }
                        String name = parseScriptName(script);
                        if (name.isEmpty()) name = displayName(uri);
                        scripts.add(new String[]{name, script});
                    } catch (Exception e) {
                        readFailed++;
                    }
                }
                final int failed0 = readFailed;
                ui(() -> withEngine(() -> {
                    int ok = 0;
                    int failed = failed0;
                    for (String[] item : scripts) {
                        if (tryImportScript(item[0], item[1])) ok++;
                        else failed++;
                    }
                    toast("音源导入完成：成功 " + ok + " 个"
                            + (failed > 0 ? "，失败 " + failed + " 个" : ""));
                    refreshMyPage();
                }));
            }).start();
            return;
        }
        Uri uri = data.getData();
        if (uri == null) return;
        if (requestCode == REQ_BACKUP_EXPORT) {
            new Thread(() -> {
                try {
                    String json = store.exportBackup();
                    try (OutputStream out = getContentResolver().openOutputStream(uri)) {
                        if (out == null) throw new Exception("打不开目标文件");
                        out.write((json == null ? "" : json).getBytes(StandardCharsets.UTF_8));
                    }
                    ui(() -> toast("备份已导出"));
                } catch (Exception e) {
                    ui(() -> toast("导出失败：" + msg(e)));
                }
            }).start();
        } else if (requestCode == REQ_BACKUP_IMPORT) {
            final String themeBefore = theme.currentId();
            new Thread(() -> {
                try {
                    String json;
                    try (InputStream in = getContentResolver().openInputStream(uri)) {
                        if (in == null) throw new Exception("打不开文件");
                        json = readAll(in);
                    }
                    // importBackup 自动识别全量备份与只含列表的官方/桌面版文件
                    boolean ok = store.importBackup(json);
                    ui(() -> {
                        if (!ok) {
                            toast("备份恢复失败：文件格式不正确");
                            return;
                        }
                        toast("备份已恢复");
                        afterExternalDataChanged(themeBefore);
                    });
                } catch (Exception e) {
                    ui(() -> toast("恢复失败：" + msg(e)));
                }
            }).start();
        }
    }

    private String displayName(Uri uri) {
        String name = "";
        try (Cursor cursor = getContentResolver().query(uri, null, null, null, null)) {
            if (cursor != null && cursor.moveToFirst()) {
                int index = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME);
                if (index >= 0) name = cursor.getString(index);
            }
        } catch (Exception ignored) {
        }
        if (name == null || name.isEmpty()) return "文件音源";
        if (name.endsWith(".js")) name = name.substring(0, name.length() - 3);
        return name;
    }

    // ------------------------------------------------------------------ 点歌播放

    /** 点歌：本地文件（已下载 / 本地音乐）直接播；否则音源脚本取链 → LxPlayer 播放 → 打开播放页。 */
    void playSong(List<LxSong> queue, int index) {
        if (index < 0 || index >= queue.size()) return;
        LxSong song = queue.get(index);
        String local = null;
        try {
            local = LxDownload.localPathFor(this, song);
        } catch (Exception ignored) {
        }
        if (local == null && "local".equals(song.source) && safe(song.songmid).startsWith("/")) {
            local = song.songmid;
        }
        if (local != null && !local.isEmpty()) {
            try {
                LxPlayer player = LxPlayer.get(this);
                player.setQueue(new ArrayList<>(queue), index);
                player.playSong(song, local);
                LxPlayActivity.start(this);
            } catch (Exception e) {
                toast("播放失败：" + msg(e));
            }
            return;
        }
        if ("local".equals(song.source)) {
            toast("本地文件不可用（无可直放路径）");
            return;
        }
        toast("取链中：" + safe(song.name));
        requestMusicUrlQueued(song, quality(store), new LxScriptEngine.Callback() {
            @Override
            public void onResult(String url) {
                ui(() -> {
                    try {
                        LxPlayer player = LxPlayer.get(LxActivity.this);
                        player.setQueue(new ArrayList<>(queue), index);
                        player.playSong(song, url);
                        LxPlayActivity.start(LxActivity.this);
                    } catch (Exception e) {
                        toast("播放失败：" + msg(e));
                    }
                });
            }

            @Override
            public void onError(String message) {
                ui(() -> toast(safe(song.name) + "：" + message));
            }
        });
    }

    private interface AdapterSupplier {
        SongAdapter get();
    }

    /** 歌曲列表：点击播放，长按弹出菜单（收藏 / 下载 / 删除下载）。 */
    private ListView songListView(List<LxSong> songs, AdapterSupplier supplier) {
        ListView list = new ListView(this);
        styleList(list);
        pauseCoverOnScroll(list);
        list.setOnItemClickListener((parent, view, position, id) -> {
            // 已下载多选模式：点行切换勾选，不播放
            if (downloadMultiSelect && "download".equals(detailKind)) {
                toggleDownloadSelected(position);
                return;
            }
            playSong(songs, position);
        });
        list.setOnItemLongClickListener((parent, view, position, id) -> {
            if (position >= songs.size()) return true;
            if (downloadMultiSelect && "download".equals(detailKind)) return true;
            showSongMenu(songs.get(position), supplier);
            return true;
        });
        return list;
    }

    private void showSongMenu(LxSong song, AdapterSupplier supplier) {
        List<String> labels = new ArrayList<>();
        List<Runnable> actions = new ArrayList<>();
        boolean favorite = isFavorite(store, song);
        labels.add(favorite ? "取消收藏" : "收藏");
        actions.add(() -> {
            boolean now = toggleFavorite(store, song);
            toast(now ? "已收藏：" + safe(song.name) : "已取消收藏：" + safe(song.name));
            if ("favorite".equals(detailKind)) loadDetail(true);
            else if (supplier != null && supplier.get() != null) supplier.get().notifyDataSetChanged();
            refreshMyCounts();
        });
        boolean localSong = "local".equals(song.source);
        LxDownload.Item downloaded = localSong ? null : LxDownload.find(this, song, null);
        if (!localSong && downloaded == null) {
            labels.add("下载歌曲");
            actions.add(() -> downloadSong(song));
        }
        if (downloaded != null) {
            labels.add("删除下载");
            actions.add(() -> new RoundedDialogBuilder()
                    .setTitle("删除下载")
                    .setMessage("确定删除「" + safe(song.name) + "」的本地文件？")
                    .setPositiveButton("删除", (dialog, which) -> {
                        boolean ok = LxDownload.delete(this, downloaded);
                        toast(ok ? "已删除下载" : "删除失败");
                        if ("download".equals(detailKind)) loadDetail(true);
                        refreshMyCounts();
                    })
                    .setNegativeButton("取消", null)
                    .show());
        }
        new RoundedDialogBuilder()
                .setTitle(safe(song.name))
                .setItems(labels.toArray(new String[0]),
                        (dialog, which) -> actions.get(which).run())
                .show();
    }

    private void downloadSong(LxSong song) {
        toast("开始下载：" + safe(song.name));
        LxDownload.download(this, song, quality(store), new LxDownload.Callback() {
            @Override public void onProgress(LxSong s, long downloaded, long total, int percent) { }
            @Override public void onSuccess(LxDownload.Item item) {
                ui(() -> {
                    toast("已下载：" + safe(song.name));
                    if ("download".equals(detailKind)) loadDetail(true);
                    refreshMyCounts();
                });
            }
            @Override public void onError(LxSong s, String message) {
                ui(() -> toast("下载失败：" + message));
            }
        });
    }

    // ------------------------------------------------------------------ 收藏 / 设置（与播放页共用）

    static String songKey(LxSong song) {
        if (song == null) return "";
        return safe(song.source) + "|" + safe(song.songmid) + "|" + safe(song.hash);
    }

    static List<LxSong> loadFavorites(LxStore store) {
        List<LxSong> result = new ArrayList<>();
        try {
            JsonObject root = JsonParser.parseString(store.read(LxStore.PLAYLISTS, "{}")).getAsJsonObject();
            if (!root.has("favorites")) return result;
            JsonArray arr = root.getAsJsonArray("favorites");
            for (int i = 0; i < arr.size(); i++) result.add(songFromJson(arr.get(i).getAsJsonObject()));
        } catch (Exception ignored) {
        }
        return result;
    }

    static boolean isFavorite(LxStore store, LxSong song) {
        String key = songKey(song);
        for (LxSong fav : loadFavorites(store)) if (key.equals(songKey(fav))) return true;
        return false;
    }

    /** 切换收藏状态，返回切换后是否已收藏。 */
    static boolean toggleFavorite(LxStore store, LxSong song) {
        List<LxSong> favorites = loadFavorites(store);
        String key = songKey(song);
        boolean exists = false;
        List<LxSong> next = new ArrayList<>();
        for (LxSong fav : favorites) {
            if (key.equals(songKey(fav))) exists = true;
            else next.add(fav);
        }
        if (!exists) {
            if ("bottom".equals(store.getSettingString("list.addMusicLocationType", "top"))) {
                next.add(song);
            } else {
                next.add(0, song);
            }
        }
        saveFavorites(store, next);
        return !exists;
    }

    private static void saveFavorites(LxStore store, List<LxSong> favorites) {
        try {
            JsonObject root;
            try {
                root = JsonParser.parseString(store.read(LxStore.PLAYLISTS, "{}")).getAsJsonObject();
            } catch (Exception e) {
                root = new JsonObject();
            }
            JsonArray arr = new JsonArray();
            for (LxSong song : favorites) arr.add(songToJson(song));
            root.add("favorites", arr);
            store.write(LxStore.PLAYLISTS, root.toString());
        } catch (Exception ignored) {
        }
    }

    private static JsonObject songToJson(LxSong song) {
        JsonObject obj = new JsonObject();
        obj.addProperty("name", safe(song.name));
        obj.addProperty("singer", safe(song.singer));
        obj.addProperty("albumName", safe(song.albumName));
        obj.addProperty("albumId", safe(song.albumId));
        obj.addProperty("source", safe(song.source));
        obj.addProperty("songmid", safe(song.songmid));
        obj.addProperty("hash", safe(song.hash));
        obj.addProperty("duration", song.duration);
        obj.addProperty("img", safe(song.img));
        obj.addProperty("types", safe(song.types));
        if (song.hashes != null && !song.hashes.isEmpty()) {
            JsonObject hashes = new JsonObject();
            for (java.util.Map.Entry<String, String> entry : song.hashes.entrySet()) {
                if (entry.getKey() != null && entry.getValue() != null) {
                    hashes.addProperty(entry.getKey(), entry.getValue());
                }
            }
            obj.add("hashes", hashes);
        }
        return obj;
    }

    private static LxSong songFromJson(JsonObject obj) {
        LxSong song = new LxSong();
        song.name = jsonStr(obj, "name");
        song.singer = jsonStr(obj, "singer");
        song.albumName = jsonStr(obj, "albumName");
        song.albumId = jsonStr(obj, "albumId");
        song.source = jsonStr(obj, "source");
        song.songmid = jsonStr(obj, "songmid");
        song.hash = jsonStr(obj, "hash");
        song.img = jsonStr(obj, "img");
        song.types = jsonStr(obj, "types");
        try {
            if (obj.has("hashes") && obj.get("hashes").isJsonObject()) {
                JsonObject hashes = obj.getAsJsonObject("hashes");
                for (String key : hashes.keySet()) {
                    song.putHash(key, jsonStr(hashes, key));
                }
            }
        } catch (Exception ignored) {
        }
        try {
            if (obj.has("duration")) song.duration = obj.get("duration").getAsInt();
        } catch (Exception ignored) {
        }
        return song;
    }

    private static String jsonStr(JsonObject obj, String key) {
        try {
            return obj.has(key) && !obj.get(key).isJsonNull() ? obj.get(key).getAsString() : "";
        } catch (Exception e) {
            return "";
        }
    }

    /** 优先音质：官方键 player.playQuality 优先，回退旧键 quality，默认 320k（保老用户）。 */
    static String quality(LxStore store) {
        String quality = store.getSettingString("player.playQuality", "");
        if (!isValidQuality(quality)) quality = store.getSettingString("quality", "");
        return isValidQuality(quality) ? quality : "320k";
    }

    private static boolean isValidQuality(String quality) {
        if (quality == null) return false;
        for (String item : QUALITIES) if (item.equals(quality)) return true;
        return false;
    }

    static void setQuality(LxStore store, String quality) {
        store.putSetting("player.playQuality", quality);
        store.putSetting("quality", quality);
    }

    // ------------------------------------------------------------------ 适配器

    private class SongAdapter extends BaseAdapter {
        private final List<LxSong> data;
        AdapterSupplier menuSupplier;
        /** 榜单详情序号前三特殊色（openDetail 按 kind 设置，搜索/歌单详情为 false）。 */
        boolean rankColors = false;

        SongAdapter(List<LxSong> data) {
            this.data = data;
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
            SongHolder holder;
            if (convertView == null) {
                convertView = buildSongRow();
                holder = (SongHolder) convertView.getTag();
            } else {
                holder = (SongHolder) convertView.getTag();
            }
            LxSong song = data.get(position);
            holder.qualityBadge.setTextSize(sp(9));
            holder.sourceBadge.setTextSize(sp(9));
            holder.more.setTextSize(sp(16));
            holder.name.setTextSize(sp(15));
            holder.sub.setTextSize(sp(12));
            holder.duration.setTextSize(sp(12));
            holder.sn.setText(String.valueOf(position + 1));
            // 榜单前三：金/银/铜加粗放大，其余中性灰（复用行必须每绑重置）
            if (rankColors && position < 3) {
                int[] rankColor = {Color.rgb(222, 158, 24), Color.rgb(145, 152, 160),
                        Color.rgb(184, 115, 51)};
                holder.sn.setTextSize(sp(16));
                holder.sn.setTextColor(rankColor[position]);
                holder.sn.setTypeface(Typeface.DEFAULT_BOLD);
            } else {
                holder.sn.setTextSize(sp(13));
                holder.sn.setTextColor(TEXT_SUB);
                holder.sn.setTypeface(Typeface.DEFAULT);
            }
            holder.name.setText(safe(song.name));
            // 徽标：音质 HQ/SQ/24bit（官方 Badge size 9）+ 来源短名
            String quality = qualityBadgeText(song);
            holder.qualityBadge.setText(quality);
            holder.qualityBadge.setVisibility(quality.isEmpty() ? View.GONE : View.VISIBLE);
            String sourceName = "local".equals(song.source) ? "" : shortSourceName(safe(song.source));
            holder.sourceBadge.setText(sourceName);
            holder.sourceBadge.setVisibility(sourceName.isEmpty() ? View.GONE : View.VISIBLE);
            StringBuilder sub = new StringBuilder(safe(song.singer));
            if (showAlbumName && song.albumName != null && !song.albumName.isEmpty()) {
                if (sub.length() > 0) sub.append(" · ");
                sub.append(song.albumName);
            }
            holder.sub.setText(sub.toString());
            holder.duration.setVisibility(showInterval ? View.VISIBLE : View.GONE);
            holder.duration.setText(showInterval ? formatDuration(song.duration) : "");
            // 已下载多选：行首勾选态 + 整行淡底，⋮ 也改切换勾选；复用行每绑重置
            boolean multi = this == detailAdapter && downloadMultiSelect
                    && "download".equals(detailKind);
            if (multi) {
                boolean checked = downloadSelectedIds.contains(downloadSelectKey(position));
                holder.check.setVisibility(View.VISIBLE);
                holder.check.setText(checked ? "☑" : "☐");
                holder.check.setTextColor(checked ? primary() : TEXT_SUB);
                int p = primary();
                convertView.setBackgroundColor(checked
                        ? Color.argb(22, Color.red(p), Color.green(p), Color.blue(p))
                        : Color.TRANSPARENT);
                holder.more.setOnClickListener(v -> toggleDownloadSelected(position));
            } else {
                holder.check.setVisibility(View.GONE);
                convertView.setBackgroundColor(Color.TRANSPARENT);
                holder.more.setOnClickListener(v -> showSongMenu(song, menuSupplier));
            }
            loadSongCover(holder.cover, song, 6);
            preloadAhead(position);
            return convertView;
        }

        /** 预加载下一屏歌曲封面（44dp 行按 48 档；img 为空靠可视行 pic 补查，不预发请求）。 */
        private void preloadAhead(int position) {
            if (position % 6 != 0) return;
            int from = position + 10;
            int to = Math.min(data.size(), from + 12);
            for (int i = from; i < to; i++) {
                preloadCover(data.get(i).img, 6, 48);
            }
        }
    }
    /** 官方 useQualityTag：flac24bit→24bit、flac→SQ、320k→HQ，无信息不显示。 */
    private static String qualityBadgeText(LxSong song) {
        String types = song == null ? "" : safe(song.types);
        if (types.contains("flac24bit")) return "24bit";
        if (types.contains("flac")) return "SQ";
        if (types.contains("320k")) return "HQ";
        return "";
    }

    private static class SongHolder {
        TextView check;
        TextView sn;
        ImageView cover;
        TextView name;
        TextView qualityBadge;
        TextView sourceBadge;
        TextView sub;
        TextView duration;
        TextView more;
    }

    private View buildSongRow() {
        // 歌曲行最小高 60、高度随文字自适应：旧版固定 60dp + includeFontPadding=false，
        // 字号倍率（设置字体大小 × 系统字体）放大后标题/副行总高超出行高，
        // CENTER_VERTICAL 负偏移使文字与上下行重叠错位。改为 WRAP_CONTENT+minHeight，
        // 文字保留 font padding，行高只涨不挤。
        // 左距 12、序号宽 38 居中、封面 44 圆角 6、标题 15、副行（徽标 9 + 歌手 12）
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setPadding(dp(12), dp(8), dp(4), dp(8));
        row.setMinimumHeight(dp(60));
        row.setLayoutParams(new AbsListView.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        SongHolder holder = new SongHolder();
        // 多选勾选指示（仅已下载批量删除模式显示，平时 GONE 不占宽）
        holder.check = new TextView(this);
        holder.check.setText("☐");
        holder.check.setTextSize(sp(20));
        holder.check.setTextColor(TEXT_SUB);
        holder.check.setGravity(Gravity.CENTER);
        holder.check.setIncludeFontPadding(false);
        holder.check.setVisibility(View.GONE);
        row.addView(holder.check, new LinearLayout.LayoutParams(dp(30),
                ViewGroup.LayoutParams.WRAP_CONTENT));
        holder.sn = new TextView(this);
        holder.sn.setTextSize(sp(13));
        holder.sn.setTextColor(TEXT_SUB);
        holder.sn.setGravity(Gravity.CENTER);
        holder.sn.setSingleLine(true);
        holder.sn.setMaxLines(1);
        holder.sn.setEllipsize(TextUtils.TruncateAt.END);
        holder.sn.setIncludeFontPadding(true);
        holder.sn.setPadding(dp(2), 0, dp(2), 0);
        row.addView(holder.sn, new LinearLayout.LayoutParams(dp(38), ViewGroup.LayoutParams.WRAP_CONTENT));
        holder.cover = new ImageView(this);
        holder.cover.setScaleType(ImageView.ScaleType.CENTER_CROP);
        holder.cover.setBackground(rounded(coverPlaceholderBg(), dp(6)));
        clipRounded(holder.cover, 6);
        row.addView(holder.cover, new LinearLayout.LayoutParams(dp(44), dp(44)));
        LinearLayout texts = new LinearLayout(this);
        texts.setOrientation(LinearLayout.VERTICAL);
        texts.setGravity(Gravity.CENTER_VERTICAL);
        texts.setPadding(dp(10), 0, dp(6), 0);
        holder.name = new TextView(this);
        holder.name.setTextSize(sp(15));
        holder.name.setTextColor(TEXT_MAIN);
        holder.name.setSingleLine(true);
        holder.name.setMaxLines(1);
        holder.name.setEllipsize(TextUtils.TruncateAt.END);
        holder.name.setIncludeFontPadding(true);
        texts.addView(holder.name, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        LinearLayout subLine = new LinearLayout(this);
        subLine.setOrientation(LinearLayout.HORIZONTAL);
        subLine.setGravity(Gravity.CENTER_VERTICAL);
        LinearLayout.LayoutParams subLineLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        subLineLp.topMargin = dp(3);
        holder.qualityBadge = badgeView(primaryDark());
        subLine.addView(holder.qualityBadge);
        holder.sourceBadge = badgeView(TEXT_SUB);
        subLine.addView(holder.sourceBadge);
        holder.sub = new TextView(this);
        holder.sub.setTextSize(sp(12));
        holder.sub.setTextColor(TEXT_SUB);
        holder.sub.setSingleLine(true);
        holder.sub.setMaxLines(1);
        holder.sub.setEllipsize(TextUtils.TruncateAt.END);
        holder.sub.setIncludeFontPadding(true);
        subLine.addView(holder.sub, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
        texts.addView(subLine, subLineLp);
        row.addView(texts, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
        holder.duration = new TextView(this);
        holder.duration.setTextSize(sp(12));
        holder.duration.setTextColor(TEXT_SUB);
        holder.duration.setSingleLine(true);
        holder.duration.setMaxLines(1);
        holder.duration.setEllipsize(TextUtils.TruncateAt.END);
        holder.duration.setIncludeFontPadding(true);
        holder.duration.setPadding(dp(4), 0, dp(2), 0);
        row.addView(holder.duration);
        holder.more = new TextView(this);
        holder.more.setText("⋮");
        holder.more.setTextSize(sp(16));
        holder.more.setTextColor(TEXT_SUB);
        holder.more.setGravity(Gravity.CENTER);
        holder.more.setIncludeFontPadding(true);
        holder.more.setMinimumHeight(dp(44));
        row.addView(holder.more, new LinearLayout.LayoutParams(
                dp(36), ViewGroup.LayoutParams.WRAP_CONTENT));
        row.setTag(holder);
        return row;
    }

    /** 官方 Badge：字号 9、右间距 5、无底色纯文字。 */
    private TextView badgeView(int color) {
        TextView badge = new TextView(this);
        badge.setTextSize(sp(9));
        badge.setTextColor(color);
        badge.setSingleLine(true);
        badge.setMaxLines(1);
        badge.setIncludeFontPadding(true);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.rightMargin = dp(5);
        badge.setLayoutParams(lp);
        return badge;
    }

    /**
     * 歌单/榜单/专辑/歌手适配器，三种形态：
     * MODE_GRID 歌单广场三列卡片（ListView 每行三卡，卡片自带点击，尾行不足三张占位）；
     * MODE_BOARD 排行榜卡片行（封面异步补榜单图，卡片自带点击）；
     * MODE_ROW 搜索专辑/歌手普通行（点击走 ListView item click）。
     */
    private class PlaylistAdapter extends BaseAdapter {
        static final int MODE_ROW = 0;
        static final int MODE_GRID = 1;
        static final int MODE_BOARD = 2;

        private final List<LxPlaylist> data;
        private final int mode;

        PlaylistAdapter(List<LxPlaylist> data, int mode) {
            this.data = data;
            this.mode = mode;
        }

        @Override
        public int getCount() {
            return mode == MODE_GRID ? (data.size() + 2) / 3 : data.size();
        }

        @Override
        public Object getItem(int position) {
            int index = mode == MODE_GRID ? position * 3 : position;
            return data.get(Math.min(index, data.size() - 1));
        }

        @Override
        public long getItemId(int position) {
            return position;
        }

        @Override
        public View getView(int position, View convertView, ViewGroup parent) {
            if (mode == MODE_GRID) {
                GridHolder holder;
                if (convertView == null) {
                    convertView = buildPlaylistGridRow();
                    holder = (GridHolder) convertView.getTag();
                } else {
                    holder = (GridHolder) convertView.getTag();
                }
                for (int i = 0; i < holder.cells.length; i++) {
                    int index = position * 3 + i;
                    if (index < data.size()) {
                        holder.cells[i].card.setVisibility(View.VISIBLE);
                        bindPlaylistCard(holder.cells[i], data.get(index));
                    } else {
                        // 尾行占位：保留等宽 INVISIBLE 占位防卡片拉伸，
                        // 并清掉复用残留的点击/封面，防点到旧歌单
                        holder.cells[i].card.setVisibility(View.INVISIBLE);
                        holder.cells[i].card.setOnClickListener(null);
                        holder.cells[i].cover.setTag(null);
                        loadCover(holder.cells[i].cover, "", 8);
                    }
                }
            } else {
                PlaylistHolder holder;
                if (convertView == null) {
                    convertView = mode == MODE_BOARD ? buildBoardRow() : buildPlaylistRow();
                    holder = (PlaylistHolder) convertView.getTag();
                } else {
                    holder = (PlaylistHolder) convertView.getTag();
                }
                bindPlaylistCard(holder, data.get(position));
            }
            preloadPlaylistCovers(position);
            return convertView;
        }

        /** 预加载下一屏封面（三列大卡按 112 档、行/榜单 52~56dp 按 56 档，与 loadCover 分档一致）。 */
        private void preloadPlaylistCovers(int position) {
            if (position % 3 != 0) return;
            int from = mode == MODE_GRID ? (position + 4) * 3 : position + 10;
            int to = Math.min(data.size(), from + 12);
            int bucketDp = mode == MODE_GRID ? 112 : 56;
            for (int i = from; i < to; i++) {
                preloadCover(data.get(i).img, 8, bucketDp);
            }
        }

        private void bindPlaylistCard(PlaylistHolder holder, LxPlaylist playlist) {
            holder.name.setText(safe(playlist.name));
            String sourceName = shortSourceName(safe(playlist.source));
            holder.sourceLabel.setText(sourceName);
            holder.sourceLabel.setVisibility(sourceName.isEmpty() ? View.GONE : View.VISIBLE);
            String playCount = countText(playlist.playCount);
            String total = countText(playlist.total);
            if (mode == MODE_GRID) {
                holder.name.setTextSize(sp(13));
                holder.sub.setTextSize(sp(11));
                holder.playBadge.setText(playCount.isEmpty() ? "" : "▶ " + playCount);
                holder.playBadge.setVisibility(playCount.isEmpty() ? View.GONE : View.VISIBLE);
                String sub = !total.isEmpty() ? "共 " + total + " 首" : safe(playlist.desc);
                holder.sub.setText(sub);
                holder.sub.setVisibility(sub.isEmpty() ? View.INVISIBLE : View.VISIBLE);
                loadCover(holder.cover, playlist.img, 8);
                holder.card.setOnClickListener(v -> openDetail("playlist",
                        safe(playlist.source).isEmpty() ? playlistSource : playlist.source,
                        playlist.id, playlist.name));
            } else if (mode == MODE_BOARD) {
                holder.name.setTextSize(sp(15));
                holder.sub.setTextSize(sp(12));
                String sub = playlist.desc != null && !playlist.desc.isEmpty()
                        ? playlist.desc : "点击查看完整榜单";
                holder.sub.setText(sub);
                loadBoardCover(holder.cover, playlist, 8);
                holder.card.setOnClickListener(v -> openDetail("board",
                        safe(playlist.source).isEmpty() ? boardSource : playlist.source,
                        playlist.id, playlist.name));
            } else {
                holder.name.setTextSize(sp(15));
                holder.sub.setTextSize(sp(12));
                StringBuilder sub = new StringBuilder();
                if (!playCount.isEmpty()) sub.append("播放 ").append(playCount);
                if (!total.isEmpty()) {
                    if (sub.length() > 0) sub.append(" · ");
                    sub.append(total).append(" 首");
                }
                if (playlist.desc != null && !playlist.desc.isEmpty()) {
                    if (sub.length() > 0) sub.append(" · ");
                    sub.append(playlist.desc);
                }
                holder.sub.setText(sub.toString());
                loadCover(holder.cover, playlist.img, 8);
            }
            holder.sourceLabel.setTextSize(sp(mode == MODE_GRID ? 8 : 9));
            if (holder.playBadge != null) {
                holder.playBadge.setTextSize(sp(mode == MODE_GRID ? 10 : 11));
            }
        }
    }

    private static class PlaylistHolder {
        View card;
        ImageView cover;
        TextView sourceLabel;
        TextView playBadge;
        TextView name;
        TextView sub;
    }

    private static class GridHolder {
        final PlaylistHolder[] cells = new PlaylistHolder[3];
    }

    /** 来源角标：右上、白字、半透明黑底（官方 Songlist sourceLabel 形态）。 */
    private TextView coverSourceLabel() {
        TextView label = new TextView(this);
        label.setTextSize(sp(9));
        label.setTextColor(Color.WHITE);
        label.setSingleLine(true);
        label.setIncludeFontPadding(false);
        label.setPadding(dp(5), dp(2), dp(5), dp(3));
        GradientDrawable bg = new GradientDrawable();
        bg.setColor(Color.argb(96, 0, 0, 0));
        bg.setCornerRadii(new float[]{0, 0, dp(8), dp(8), 0, 0, dp(6), dp(6)});
        label.setBackground(bg);
        return label;
    }

    /** 播放量角标：封面左下、白字半透明黑底圆角。 */
    private TextView coverPlayBadge() {
        TextView badge = new TextView(this);
        badge.setTextSize(sp(11));
        badge.setTextColor(Color.WHITE);
        badge.setSingleLine(true);
        badge.setIncludeFontPadding(false);
        badge.setPadding(dp(6), dp(2), dp(6), dp(3));
        badge.setBackground(rounded(Color.argb(96, 0, 0, 0), dp(6)));
        return badge;
    }

    /** 正方形容器（三列卡片封面）：高随宽。 */
    private class SquareFrameLayout extends FrameLayout {
        SquareFrameLayout(android.content.Context context) {
            super(context);
        }

        @Override
        protected void onMeasure(int widthMeasureSpec, int heightMeasureSpec) {
            int width = MeasureSpec.getSize(widthMeasureSpec);
            super.onMeasure(widthMeasureSpec,
                    MeasureSpec.makeMeasureSpec(width, MeasureSpec.EXACTLY));
        }
    }

    /** 歌单三列一行：左右边距 12、卡间距 8、行距 8，三卡等宽。 */
    private View buildPlaylistGridRow() {
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setPadding(dp(12), dp(4), dp(12), dp(4));
        row.setClipChildren(false);
        row.setClipToPadding(false);
        GridHolder holder = new GridHolder();
        for (int i = 0; i < holder.cells.length; i++) {
            holder.cells[i] = buildPlaylistCard();
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                    0, ViewGroup.LayoutParams.WRAP_CONTENT, 1);
            if (i > 0) lp.leftMargin = dp(4);
            if (i < holder.cells.length - 1) lp.rightMargin = dp(4);
            row.addView(holder.cells[i].card, lp);
        }
        row.setTag(holder);
        return row;
    }

    /** 歌单卡片：圆角卡底 + 正方形大封面（来源/播放量角标）+ 两行歌单名 + 副行。 */
    private PlaylistHolder buildPlaylistCard() {
        PlaylistHolder holder = new PlaylistHolder();
        LinearLayout card = new LinearLayout(this);
        card.setOrientation(LinearLayout.VERTICAL);
        card.setBackground(cardBackground(12));
        clipRounded(card, 12);
        card.setElevation(dp(1));
        card.setPadding(dp(8), dp(8), dp(8), dp(10));
        holder.card = card;

        SquareFrameLayout coverWrap = new SquareFrameLayout(this);
        holder.cover = new ImageView(this);
        holder.cover.setScaleType(ImageView.ScaleType.CENTER_CROP);
        holder.cover.setBackground(rounded(coverPlaceholderBg(), dp(8)));
        clipRounded(coverWrap, 8);
        coverWrap.addView(holder.cover, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        holder.sourceLabel = coverSourceLabel();
        coverWrap.addView(holder.sourceLabel, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT,
                Gravity.TOP | Gravity.END));
        holder.playBadge = coverPlayBadge();
        FrameLayout.LayoutParams badgeLp = new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT,
                Gravity.BOTTOM | Gravity.START);
        badgeLp.leftMargin = dp(6);
        badgeLp.bottomMargin = dp(6);
        coverWrap.addView(holder.playBadge, badgeLp);
        card.addView(coverWrap, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        holder.name = new TextView(this);
        holder.name.setTextSize(sp(13));
        holder.name.setTextColor(TEXT_MAIN);
        holder.name.setMaxLines(2);
        holder.name.setMinLines(2);
        holder.name.setEllipsize(TextUtils.TruncateAt.END);
        // 保留 font padding：关掉后中文字形上下沿被裁、与相邻行视觉重叠
        holder.name.setIncludeFontPadding(true);
        holder.name.setLineSpacing(dp(1), 1f);
        LinearLayout.LayoutParams nameLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        nameLp.topMargin = dp(6);
        card.addView(holder.name, nameLp);

        holder.sub = new TextView(this);
        holder.sub.setTextSize(sp(11));
        holder.sub.setTextColor(TEXT_SUB);
        holder.sub.setSingleLine(true);
        holder.sub.setMaxLines(1);
        holder.sub.setEllipsize(TextUtils.TruncateAt.END);
        holder.sub.setIncludeFontPadding(true);
        LinearLayout.LayoutParams subLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        subLp.topMargin = dp(3);
        card.addView(holder.sub, subLp);
        return holder;
    }

    /** 榜单卡片行：左右边距 16、行距 10，封面 56 圆角 8 + 榜名/副信息 + 箭头。
     *  行高 WRAP_CONTENT 随文字涨（不固定高），榜名/副行 MATCH_PARENT 单行省略，
     *  保留 font padding，杜绝大字号下文字重叠/错位。 */
    private View buildBoardRow() {
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setPadding(dp(16), dp(5), dp(16), dp(5));
        row.setClipChildren(false);
        row.setClipToPadding(false);
        row.setLayoutParams(new AbsListView.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        PlaylistHolder holder = new PlaylistHolder();
        LinearLayout card = new LinearLayout(this);
        card.setOrientation(LinearLayout.HORIZONTAL);
        card.setGravity(Gravity.CENTER_VERTICAL);
        card.setBackground(cardBackground(12));
        clipRounded(card, 12);
        card.setElevation(dp(1));
        card.setPadding(dp(12), dp(10), dp(8), dp(10));
        holder.card = card;

        FrameLayout coverWrap = new FrameLayout(this);
        holder.cover = new ImageView(this);
        holder.cover.setScaleType(ImageView.ScaleType.CENTER_CROP);
        holder.cover.setBackground(rounded(coverPlaceholderBg(), dp(8)));
        clipRounded(coverWrap, 8);
        coverWrap.addView(holder.cover, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        holder.sourceLabel = coverSourceLabel();
        coverWrap.addView(holder.sourceLabel, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT,
                Gravity.TOP | Gravity.END));
        card.addView(coverWrap, new LinearLayout.LayoutParams(dp(56), dp(56)));

        LinearLayout texts = new LinearLayout(this);
        texts.setOrientation(LinearLayout.VERTICAL);
        texts.setGravity(Gravity.CENTER_VERTICAL);
        texts.setPadding(dp(12), 0, dp(4), 0);
        holder.name = new TextView(this);
        holder.name.setTextSize(sp(15));
        holder.name.setTypeface(Typeface.DEFAULT_BOLD);
        holder.name.setTextColor(TEXT_MAIN);
        holder.name.setSingleLine(true);
        holder.name.setMaxLines(1);
        holder.name.setEllipsize(TextUtils.TruncateAt.END);
        holder.name.setIncludeFontPadding(true);
        texts.addView(holder.name, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        holder.sub = new TextView(this);
        holder.sub.setTextSize(sp(12));
        holder.sub.setTextColor(TEXT_SUB);
        holder.sub.setSingleLine(true);
        holder.sub.setMaxLines(1);
        holder.sub.setEllipsize(TextUtils.TruncateAt.END);
        holder.sub.setIncludeFontPadding(true);
        LinearLayout.LayoutParams subLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        subLp.topMargin = dp(4);
        texts.addView(holder.sub, subLp);
        card.addView(texts, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));

        TextView chevron = new TextView(this);
        chevron.setText("›");
        chevron.setTextSize(sp(18));
        chevron.setTextColor(TEXT_SUB);
        chevron.setGravity(Gravity.CENTER);
        chevron.setIncludeFontPadding(false);
        card.addView(chevron, new LinearLayout.LayoutParams(dp(24), ViewGroup.LayoutParams.WRAP_CONTENT));

        row.addView(card, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        row.setTag(holder);
        return row;
    }

    /** 搜索专辑/歌手行：封面 52 圆角 8 + 来源角标，标题 15、副标题 12、右箭头。 */
    private View buildPlaylistRow() {
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setPadding(dp(16), dp(8), dp(8), dp(8));
        row.setMinimumHeight(dp(68));
        row.setLayoutParams(new AbsListView.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        PlaylistHolder holder = new PlaylistHolder();
        holder.card = row;
        FrameLayout coverWrap = new FrameLayout(this);
        holder.cover = new ImageView(this);
        holder.cover.setScaleType(ImageView.ScaleType.CENTER_CROP);
        holder.cover.setBackground(rounded(coverPlaceholderBg(), dp(8)));
        clipRounded(coverWrap, 8);
        coverWrap.addView(holder.cover, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        holder.sourceLabel = coverSourceLabel();
        coverWrap.addView(holder.sourceLabel, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT,
                Gravity.TOP | Gravity.END));
        row.addView(coverWrap, new LinearLayout.LayoutParams(dp(52), dp(52)));
        LinearLayout texts = new LinearLayout(this);
        texts.setOrientation(LinearLayout.VERTICAL);
        texts.setGravity(Gravity.CENTER_VERTICAL);
        texts.setPadding(dp(12), 0, dp(4), 0);
        holder.name = new TextView(this);
        holder.name.setTextSize(sp(15));
        holder.name.setTextColor(TEXT_MAIN);
        holder.name.setSingleLine(true);
        holder.name.setMaxLines(1);
        holder.name.setEllipsize(TextUtils.TruncateAt.END);
        holder.name.setIncludeFontPadding(true);
        texts.addView(holder.name, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        holder.sub = new TextView(this);
        holder.sub.setTextSize(sp(12));
        holder.sub.setTextColor(TEXT_SUB);
        holder.sub.setSingleLine(true);
        holder.sub.setMaxLines(1);
        holder.sub.setEllipsize(TextUtils.TruncateAt.END);
        holder.sub.setIncludeFontPadding(true);
        LinearLayout.LayoutParams subLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        subLp.topMargin = dp(4);
        texts.addView(holder.sub, subLp);
        row.addView(texts, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
        TextView chevron = new TextView(this);
        chevron.setText("›");
        chevron.setTextSize(sp(18));
        chevron.setTextColor(TEXT_SUB);
        chevron.setGravity(Gravity.CENTER);
        chevron.setIncludeFontPadding(false);
        row.addView(chevron, new LinearLayout.LayoutParams(dp(24), ViewGroup.LayoutParams.WRAP_CONTENT));
        row.setTag(holder);
        return row;
    }

    // ------------------------------------------------------------------ 封面加载

    /** Glide 加载封面（默认圆角 8）。 */
    void loadCover(ImageView imageView, String url) {
        loadCover(imageView, url, 8);
    }

    /**
     * 封面解码尺寸档（dp）：按列表实际显示尺寸分档封顶 112——
     * 歌曲行/迷你栏 44 -> 48、搜索行 52/榜单 56 -> 56、三列大卡约 100 -> 112。
     * 分档而非精确像素：同一封面在同档列表间共享 Glide 缓存，预加载也按同档，
     * 避免 176dp 一刀切的大图解码与逐行不同尺寸的缓存碎片。
     */
    private int coverBucketPx(ImageView imageView) {
        int width = imageView == null ? 0 : imageView.getWidth();
        if (width <= 0 && imageView != null && imageView.getLayoutParams() != null) {
            width = imageView.getLayoutParams().width;
        }
        if (width <= 0) return dp(112); // 三列大卡首绑未测量，按封顶档
        int[] buckets = {48, 56, 80, 112};
        for (int bucket : buckets) {
            if (width <= dp(bucket)) return dp(bucket);
        }
        return dp(112);
    }

    /** 封面统一 RequestOptions：磁盘全缓存 + 内存缓存 + 分档 override + 圆角裁切。 */
    private RequestOptions coverOptions(int radiusDp, int sizePx) {
        return new RequestOptions()
                .diskCacheStrategy(DiskCacheStrategy.ALL)
                .skipMemoryCache(false)
                .override(sizePx, sizePx)
                .centerCrop()
                .dontAnimate()
                .transform(new RoundedCorners(dp(radiusDp)));
    }

    /**
     * 预加载下一屏封面（适配器绑定时提前一屏触发）：与 loadCover 同 URL 归一化、
     * 同圆角同尺寸档，Glide 缓存键一致，滚到时直接命中内存/磁盘缓存。
     * key 去重防滚动中重复 preload；本地文件/空 URL 不预加载。
     */
    void preloadCover(String url, int radiusDp, int bucketDp) {
        if (!alive() || url == null || url.trim().isEmpty()) return;
        String img = LxApi.normalizeImgUrl(url);
        if (img.isEmpty()) return;
        String key = img + "|" + radiusDp + "|" + bucketDp;
        synchronized (coverPreloaded) {
            if (coverPreloaded.size() > 800) coverPreloaded.clear();
            if (!coverPreloaded.add(key)) return;
        }
        try {
            Glide.with(getApplicationContext())
                    .load(img)
                    .apply(coverOptions(radiusDp, dp(bucketDp)))
                    .preload();
        } catch (Exception ignored) {
        }
    }

    /**
     * Glide 加载封面：URL 先归一化（// 补 https、http 升 https、{size} 换 200，
     * 兼容旧收藏里存的原始地址）；占位/错误/空 URL 统一中性灰底 + 音符图标，
     * 不再用主题浅底（红色主题下整片粉块）。解码尺寸按显示分档，见 coverBucketPx。
     */
    void loadCover(ImageView imageView, String url, int radiusDp) {
        if (!alive() || imageView == null) return;
        int sizePx = coverBucketPx(imageView);
        // 本地文件封面（本地音乐/下载）不走 URL 归一化（会被判相对路径丢弃成占位）
        String raw = url == null ? "" : url.trim();
        if (raw.startsWith("/") || raw.startsWith("file://")) {
            Glide.with(getApplicationContext())
                    .load(raw.startsWith("/") ? new File(raw) : raw)
                    .placeholder(coverPlaceholder(radiusDp))
                    .error(coverPlaceholder(radiusDp))
                    .apply(coverOptions(radiusDp, sizePx))
                    .into(imageView);
            return;
        }
        String img = LxApi.normalizeImgUrl(url);
        if (img.isEmpty()) {
            Glide.with(getApplicationContext()).clear(imageView);
            imageView.setImageDrawable(coverPlaceholder(radiusDp));
            return;
        }
        Glide.with(getApplicationContext())
                .load(img)
                .placeholder(coverPlaceholder(radiusDp))
                .error(coverPlaceholder(radiusDp))
                .apply(coverOptions(radiusDp, sizePx))
                .into(imageView);
    }

    /** 占位图复用：按圆角/底色/深浅缓存原型，取用时 ConstantState 派生新实例
     *  （共享同一 Drawable 会因 bounds/callback 互相覆盖而错位，故不直接共享实例）。 */
    private CoverPlaceholderDrawable coverPlaceholder(int radiusDp) {
        int bg = coverPlaceholderBg();
        int note = isDarkBg() ? Color.rgb(128, 128, 138) : Color.rgb(176, 180, 188);
        String key = radiusDp + "|" + bg + "|" + note;
        CoverPlaceholderDrawable prototype = coverPlaceholderCache.get(key);
        if (prototype == null) {
            prototype = new CoverPlaceholderDrawable(bg, note, dp(radiusDp), dp(72));
            coverPlaceholderCache.put(key, prototype);
        }
        return (CoverPlaceholderDrawable) prototype.getConstantState().newDrawable();
    }

    /** 封面占位图：中性灰圆角底 + 居中双八分音符（自绘，不依赖资源）。 */
    private static class CoverPlaceholderDrawable extends Drawable {
        private final int bgColor;
        private final int noteColor;
        private final int radiusPx;
        private final int noteMaxPx;
        private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private int alpha = 255;

        CoverPlaceholderDrawable(int bgColor, int noteColor, int radiusPx, int noteMaxPx) {
            this.bgColor = bgColor;
            this.noteColor = noteColor;
            this.radiusPx = radiusPx;
            this.noteMaxPx = noteMaxPx;
        }

        @Override
        public void draw(Canvas canvas) {
            android.graphics.Rect b = getBounds();
            if (b.width() <= 0 || b.height() <= 0) return;
            paint.setStyle(Paint.Style.FILL);
            paint.setColor(bgColor);
            paint.setAlpha(alpha);
            canvas.drawRoundRect(new RectF(b), radiusPx, radiusPx, paint);
            float cx = b.exactCenterX();
            float cy = b.exactCenterY();
            float u = Math.min(Math.min(b.width(), b.height()), noteMaxPx) / 56f;
            paint.setColor(noteColor);
            paint.setAlpha(alpha);
            // 双八分音符：两符头 + 两符干 + 连梁
            canvas.drawOval(new RectF(cx - 15.5f * u, cy + 6.2f * u,
                    cx - 2.5f * u, cy + 15.8f * u), paint);
            canvas.drawOval(new RectF(cx + 1.5f * u, cy + 3.2f * u,
                    cx + 14.5f * u, cy + 12.8f * u), paint);
            canvas.drawRect(cx - 4.5f * u, cy - 13f * u, cx - 2.5f * u, cy + 11f * u, paint);
            canvas.drawRect(cx + 12.5f * u, cy - 16f * u, cx + 14.5f * u, cy + 8f * u, paint);
            Path beam = new Path();
            beam.moveTo(cx - 4.5f * u, cy - 13f * u);
            beam.lineTo(cx + 14.5f * u, cy - 16f * u);
            beam.lineTo(cx + 14.5f * u, cy - 11f * u);
            beam.lineTo(cx - 4.5f * u, cy - 8f * u);
            beam.close();
            canvas.drawPath(beam, paint);
        }

        @Override
        public ConstantState getConstantState() {
            final int bg = bgColor;
            final int note = noteColor;
            final int radius = radiusPx;
            final int noteMax = noteMaxPx;
            return new ConstantState() {
                @Override
                public Drawable newDrawable() {
                    return new CoverPlaceholderDrawable(bg, note, radius, noteMax);
                }

                @Override
                public int getChangingConfigurations() {
                    return 0;
                }
            };
        }

        @Override public void setAlpha(int alpha) { this.alpha = alpha; }
        @Override public void setColorFilter(android.graphics.ColorFilter colorFilter) {
            paint.setColorFilter(colorFilter);
        }
        @Override public int getOpacity() { return android.graphics.PixelFormat.TRANSLUCENT; }
    }

    /** 补查 key：有平台 id 用 id；id 全空时用歌名+歌手，避免不同歌共用缓存串图。 */
    private static String picKey(LxSong song) {
        if (!safe(song.songmid).isEmpty() || !safe(song.hash).isEmpty()
                || !safe(song.albumId).isEmpty()) {
            return "song:" + songKey(song) + "|" + safe(song.albumId);
        }
        return "song:" + safe(song.source) + "|" + safe(song.name)
                + "|" + safe(song.singer);
    }

    private void addPicWaiter(Map<String, List<PicWaiter>> waiters, String key,
                              ImageView imageView, int radiusDp) {
        synchronized (waiters) {
            List<PicWaiter> list = waiters.get(key);
            if (list == null) {
                list = new ArrayList<>();
                waiters.put(key, list);
            }
            for (PicWaiter waiter : list) {
                if (waiter.view.get() == imageView) return;
            }
            list.add(new PicWaiter(imageView, radiusDp));
        }
    }

    /** 补查完成回填全部等待者（tag 已被复用改绑的跳过，防错图）。须在主线程调用。 */
    private void notifyPicWaiters(Map<String, List<PicWaiter>> waiters,
                                  String key, String result) {
        List<PicWaiter> list;
        synchronized (waiters) {
            list = waiters.remove(key);
        }
        if (list == null) return;
        for (PicWaiter waiter : list) {
            ImageView view = waiter.view.get();
            if (view != null && key.equals(view.getTag())) {
                loadCover(view, result, waiter.radiusDp);
            }
        }
    }

    /**
     * 歌曲行/迷你栏封面：img 已有直接加载；为空时异步 LxApi.pic(song) 补查
     * （可视行/迷你栏触发、线程池限流、成功缓存、失败 15 秒退避后可重试、
     * 成功回填 song.img 并通知全部等待者）。酷我等 img 空的歌只要有 songmid
     * 必触发补查；列表复用靠 ImageView tag 校验，销毁靠 alive()/ui() 守卫。
     */
    void loadSongCover(ImageView imageView, LxSong song, int radiusDp) {
        if (!alive() || imageView == null) return;
        if (song == null) {
            imageView.setTag(null);
            loadCover(imageView, "", radiusDp);
            return;
        }
        final String key = picKey(song);
        boolean sameTag = key.equals(imageView.getTag());
        imageView.setTag(key);
        if (!safe(song.img).trim().isEmpty()) {
            loadCover(imageView, song.img, radiusDp);
            return;
        }
        String cached = songPicCache.get(key);
        if (cached != null && !cached.isEmpty()) {
            song.img = cached;
            loadCover(imageView, cached, radiusDp);
            return;
        }
        if (!canPic(song)) {
            if (!sameTag) loadCover(imageView, "", radiusDp);
            return;
        }
        if (songPicInFlight.contains(key)) {
            // 已有同歌补查在途：登记等待回填，不再像旧逻辑直接放弃变永久占位
            addPicWaiter(songPicWaiters, key, imageView, radiusDp);
            if (!sameTag) loadCover(imageView, "", radiusDp);
            return;
        }
        Long failAt = songPicFailAt.get(key);
        if (failAt != null
                && System.currentTimeMillis() - failAt < PIC_RETRY_MS) {
            if (!sameTag) loadCover(imageView, "", radiusDp);
            return;
        }
        if (!songPicInFlight.add(key)) {
            addPicWaiter(songPicWaiters, key, imageView, radiusDp);
            if (!sameTag) loadCover(imageView, "", radiusDp);
            return;
        }
        addPicWaiter(songPicWaiters, key, imageView, radiusDp);
        if (!sameTag) loadCover(imageView, "", radiusDp);
        try {
            songPicExecutor.execute(() -> {
                String img = "";
                try {
                    img = LxApi.pic(song);
                } catch (Exception ignored) {
                }
                songPicInFlight.remove(key);
                if (img != null && !img.isEmpty()) {
                    songPicCache.put(key, img);
                    songPicFailAt.remove(key);
                    song.img = img;
                } else {
                    // 失败不缓存空串，只记时刻退避，过期后可重试
                    songPicFailAt.put(key, System.currentTimeMillis());
                }
                final String result = img == null ? "" : img;
                ui(() -> notifyPicWaiters(songPicWaiters, key, result));
            });
        } catch (Exception ignored) {
            songPicInFlight.remove(key);
            songPicFailAt.put(key, System.currentTimeMillis());
            synchronized (songPicWaiters) {
                songPicWaiters.remove(key);
            }
        }
    }

    /** 是否值得补查封面（本地歌曲不发请求；其余只要有任一可用标识就触发）。 */
    private static boolean canPic(LxSong song) {
        String source = safe(song.source);
        if ("local".equals(source) || source.isEmpty()) return false;
        if ("tx".equals(source)) {
            return !safe(song.albumId).isEmpty() || !safe(song.songmid).isEmpty();
        }
        if ("kw".equals(source) || "kg".equals(source)
                || "wy".equals(source) || "mg".equals(source)) {
            return !safe(song.songmid).isEmpty() || !safe(song.name).isEmpty();
        }
        return false;
    }

    /**
     * 榜单封面：boards 内置表无图，可视行异步 LxApi.boardPic 补（榜单首曲封面），
     * 线程池限流 + 结果缓存（含失败），成功回填 playlist.img，失败保持占位。
     */
    void loadBoardCover(ImageView imageView, LxPlaylist board, int radiusDp) {
        if (!alive() || imageView == null) return;
        if (board == null) {
            imageView.setTag(null);
            loadCover(imageView, "", radiusDp);
            return;
        }
        final String key = "board:" + safe(board.source) + "|" + safe(board.id);
        boolean sameTag = key.equals(imageView.getTag());
        imageView.setTag(key);
        if (!safe(board.img).trim().isEmpty()) {
            loadCover(imageView, board.img, radiusDp);
            return;
        }
        String cached = boardPicCache.get(key);
        if (cached != null && !cached.isEmpty()) {
            board.img = cached;
            loadCover(imageView, cached, radiusDp);
            return;
        }
        if (safe(board.id).isEmpty()) {
            if (!sameTag) loadCover(imageView, "", radiusDp);
            return;
        }
        if (boardPicInFlight.contains(key)) {
            addPicWaiter(boardPicWaiters, key, imageView, radiusDp);
            if (!sameTag) loadCover(imageView, "", radiusDp);
            return;
        }
        Long failAt = boardPicFailAt.get(key);
        if (failAt != null
                && System.currentTimeMillis() - failAt < PIC_RETRY_MS) {
            if (!sameTag) loadCover(imageView, "", radiusDp);
            return;
        }
        if (!boardPicInFlight.add(key)) {
            addPicWaiter(boardPicWaiters, key, imageView, radiusDp);
            if (!sameTag) loadCover(imageView, "", radiusDp);
            return;
        }
        addPicWaiter(boardPicWaiters, key, imageView, radiusDp);
        if (!sameTag) loadCover(imageView, "", radiusDp);
        final String source = safe(board.source);
        final String id = safe(board.id);
        try {
            boardPicExecutor.execute(() -> {
                String img = "";
                try {
                    img = LxApi.boardPic(source, id);
                } catch (Exception ignored) {
                }
                boardPicInFlight.remove(key);
                if (img != null && !img.isEmpty()) {
                    boardPicCache.put(key, img);
                    boardPicFailAt.remove(key);
                    board.img = img;
                } else {
                    boardPicFailAt.put(key, System.currentTimeMillis());
                }
                final String result = img == null ? "" : img;
                ui(() -> notifyPicWaiters(boardPicWaiters, key, result));
            });
        } catch (Exception ignored) {
            boardPicInFlight.remove(key);
            boardPicFailAt.put(key, System.currentTimeMillis());
            synchronized (boardPicWaiters) {
                boardPicWaiters.remove(key);
            }
        }
    }

    // ------------------------------------------------------------------ 小控件

    private LinearLayout pageLayout() {
        LinearLayout page = new LinearLayout(this);
        page.setOrientation(LinearLayout.VERTICAL);
        page.setBackgroundColor(pageBg());
        return page;
    }

    private LinearLayout.LayoutParams weightLp() {
        return new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1);
    }

    private LinearLayout.LayoutParams chipLp() {
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.rightMargin = dp(10);
        return lp;
    }

    /** 歌曲列表统一：极淡分割线 1px、选中底主题色 10% 透明（不用 CHIP_BG 实底，
     *  红色主题下会整行粉）、无滚动条/边缘光晕。 */
    private void styleList(ListView list) {
        list.setDivider(new ColorDrawable(DIVIDER));
        list.setDividerHeight(1);
        int p = primary();
        list.setSelector(new ColorDrawable(
                Color.argb(26, Color.red(p), Color.green(p), Color.blue(p))));
        list.setCacheColorHint(Color.TRANSPARENT);
        list.setVerticalScrollBarEnabled(false);
        list.setFadingEdgeLength(0);
        list.setOverScrollMode(View.OVER_SCROLL_NEVER);
    }

    /** 卡片列表（歌单三列/排行榜）：无分割线靠卡片间距、无整行选中底（卡片自带按下态）。 */
    private void styleCardList(ListView list) {
        list.setDivider(null);
        list.setDividerHeight(0);
        list.setSelector(new ColorDrawable(Color.TRANSPARENT));
        list.setCacheColorHint(Color.TRANSPARENT);
        list.setVerticalScrollBarEnabled(false);
        list.setFadingEdgeLength(0);
        list.setOverScrollMode(View.OVER_SCROLL_NEVER);
        list.setPadding(0, dp(2), 0, dp(8));
        list.setClipToPadding(false);
    }

    /** 横向滚动包裹（平台/分类/排序 tab 行）：不挤压、不竖排，隐藏滚动条。 */
    private HorizontalScrollView scrollWrap(LinearLayout row) {
        HorizontalScrollView scroll = new HorizontalScrollView(this);
        scroll.setHorizontalScrollBarEnabled(false);
        scroll.setOverScrollMode(View.OVER_SCROLL_NEVER);
        scroll.addView(row, new ViewGroup.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        return scroll;
    }

    private TextView statusView() {
        TextView status = new TextView(this);
        status.setTextSize(sp(12));
        status.setTextColor(TEXT_SUB);
        status.setSingleLine(true);
        status.setEllipsize(TextUtils.TruncateAt.END);
        status.setIncludeFontPadding(false);
        status.setPadding(dp(16), dp(7), dp(16), dp(7));
        return status;
    }

    /** 状态行旁的小药丸动作钮（播放全部/批量删除/添加目录等）。 */
    private TextView smallActionButton(String text) {
        TextView button = new TextView(this);
        button.setText(text);
        button.setTextSize(sp(13));
        button.setTextColor(primaryDark());
        button.setTypeface(Typeface.DEFAULT_BOLD);
        button.setGravity(Gravity.CENTER);
        button.setSingleLine(true);
        button.setIncludeFontPadding(false);
        button.setBackground(rounded(CHIP_BG, dp(14)));
        button.setPadding(dp(12), dp(6), dp(12), dp(6));
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.leftMargin = dp(8);
        button.setLayoutParams(lp);
        return button;
    }

    /** 搜索页「播放全部」可见性：仅歌曲分类且有结果时显示。 */
    private void refreshSearchPlayAll() {
        if (searchPlayAllBtn == null) return;
        searchPlayAllBtn.setVisibility("song".equals(searchKind) && !searchSongs.isEmpty()
                ? View.VISIBLE : View.GONE);
    }

    private TextView sectionTitle(String text) {
        TextView title = new TextView(this);
        title.setText(text);
        title.setTextSize(sp(13));
        title.setTypeface(Typeface.DEFAULT_BOLD);
        title.setTextColor(TEXT_SUB);
        title.setIncludeFontPadding(false);
        title.setPadding(dp(4), dp(22), 0, dp(8));
        title.setTag("lx_section");
        return title;
    }

    /**
     * 设置页分组卡片化（照网页播放器 .set-block）：把「我的」页已建好的子视图
     * 按分区标题切段，每段收进一张圆角 16 近白卡（柔和投影、内边距 16），
     * 段内原有分割线保留为极淡行分隔，段首尾多余分割线去掉。
     * 分区顺序/条目/控件一个不动，只换容器呈现。
     */
    private void groupSettingsCards(LinearLayout page) {
        List<View> children = new ArrayList<>();
        for (int i = 0; i < page.getChildCount(); i++) children.add(page.getChildAt(i));
        page.removeAllViews();
        LinearLayout card = null;
        for (View child : children) {
            if ("lx_section".equals(child.getTag())) {
                page.addView(child);
                card = new LinearLayout(this);
                card.setOrientation(LinearLayout.VERTICAL);
                card.setBackground(rounded(cardBg(), dp(16)));
                clipRounded(card, 16);
                card.setElevation(dp(2));
                card.setPadding(dp(16), dp(8), dp(16), dp(12));
                // 卡片投影不被父容器方形裁切露灰方边（changes22 边角清理）
                page.setClipChildren(false);
                page.setClipToPadding(false);
                page.addView(card, new LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT,
                        ViewGroup.LayoutParams.WRAP_CONTENT));
            } else if (card != null) {
                card.addView(child);
            } else {
                page.addView(child);
            }
        }
        // 去掉每张卡首尾的分割线（1px 高的纯色 View）
        for (int i = 0; i < page.getChildCount(); i++) {
            View v = page.getChildAt(i);
            if (!(v instanceof LinearLayout)) continue;
            LinearLayout c = (LinearLayout) v;
            while (c.getChildCount() > 0 && isHairline(c.getChildAt(0))) {
                c.removeViewAt(0);
            }
            while (c.getChildCount() > 0 && isHairline(c.getChildAt(c.getChildCount() - 1))) {
                c.removeViewAt(c.getChildCount() - 1);
            }
        }
    }

    private boolean isHairline(View view) {
        ViewGroup.LayoutParams lp = view.getLayoutParams();
        return lp != null && lp.height == 1 && view.getClass() == View.class;
    }

    private Button primaryButton(String text) {
        Button button = new Button(this);
        button.setText(text);
        button.setTextSize(sp(14));
        button.setTextColor(onPrimary());
        button.setBackground(rounded(primary(), dp(10)));
        button.setAllCaps(false);
        button.setSingleLine(true);
        button.setIncludeFontPadding(false);
        button.setMinWidth(0);
        button.setMinimumWidth(0);
        button.setMinHeight(dp(40));
        button.setMinimumHeight(dp(40));
        button.setPadding(dp(16), 0, dp(16), 0);
        return button;
    }

    /** 列表底部指示：自动加载时小菊花+「加载中…」，到底「没有更多了」，失败可下滑重试。 */
    private static class LoadFooter {
        LinearLayout root;
        ProgressBar spinner;
        TextView text;
    }

    private LoadFooter buildLoadFooter() {
        LoadFooter footer = new LoadFooter();
        footer.root = new LinearLayout(this);
        footer.root.setOrientation(LinearLayout.HORIZONTAL);
        footer.root.setGravity(Gravity.CENTER);
        footer.root.setPadding(0, dp(14), 0, dp(14));
        footer.root.setLayoutParams(new AbsListView.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        footer.spinner = new ProgressBar(this);
        footer.spinner.setIndeterminate(true);
        footer.spinner.setIndeterminateTintList(ColorStateList.valueOf(primary()));
        footer.root.addView(footer.spinner, new LinearLayout.LayoutParams(dp(18), dp(18)));
        footer.text = new TextView(this);
        footer.text.setTextSize(sp(12));
        footer.text.setTextColor(TEXT_SUB);
        footer.text.setSingleLine(true);
        footer.text.setIncludeFontPadding(false);
        LinearLayout.LayoutParams textLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        textLp.leftMargin = dp(8);
        footer.root.addView(footer.text, textLp);
        footer.root.setVisibility(View.GONE);
        return footer;
    }

    /**
     * 刷新底部指示。首屏加载走顶部细进度条+状态行（showLoading=false 时不占底栏），
     * 只有已有数据后的自动加载才在底部转菊花；无数据时不显示「没有更多了」。
     */
    private void updateLoadFooter(LoadFooter footer, boolean showLoading,
                                  boolean hasMore, boolean hasData, boolean failed) {
        if (footer == null) return;
        // 数据变化的各分支都会走到这里，顺带刷新播放全部/详情动作钮可见性
        if (footer == searchFooter) refreshSearchPlayAll();
        else if (footer == detailFooter) refreshDetailActions();
        if (showLoading && hasData) {
            footer.spinner.setVisibility(View.VISIBLE);
            footer.text.setText("加载中…");
            footer.root.setVisibility(View.VISIBLE);
        } else if (failed && hasData) {
            footer.spinner.setVisibility(View.GONE);
            footer.text.setText("加载失败，继续下滑重试");
            footer.root.setVisibility(View.VISIBLE);
        } else if (!hasMore && hasData) {
            footer.spinner.setVisibility(View.GONE);
            footer.text.setText("没有更多了");
            footer.root.setVisibility(View.VISIBLE);
        } else {
            footer.root.setVisibility(View.GONE);
        }
    }

    /**
     * 下滑接近底部自动加载下一页（替代「加载更多」按钮）：剩余行数 <= threshold
     * 即触发；防重复/防并发/防串页由各 load 方法内的 loading+hasMore+seq 守卫负责，
     * 本监听只负责在滚动与静止（短列表不满屏）时发出尝试。
     */
    private void attachAutoLoad(final ListView list, final int threshold,
                                final Runnable tryLoadMore) {
        list.setOnScrollListener(new AbsListView.OnScrollListener() {
            @Override
            public void onScrollStateChanged(AbsListView view, int scrollState) {
                // changes23：快速滚动时暂停封面请求防卡顿，停稳后恢复补图
                if (scrollState == AbsListView.OnScrollListener.SCROLL_STATE_FLING) {
                    Glide.with(getApplicationContext()).pauseRequests();
                } else if (scrollState == AbsListView.OnScrollListener.SCROLL_STATE_IDLE) {
                    Glide.with(getApplicationContext()).resumeRequests();
                    checkAutoLoad(list, threshold, tryLoadMore);
                }
            }

            @Override
            public void onScroll(AbsListView view, int firstVisibleItem,
                                 int visibleItemCount, int totalItemCount) {
                if (totalItemCount > 0
                        && firstVisibleItem + visibleItemCount >= totalItemCount - threshold) {
                    tryLoadMore.run();
                }
            }
        });
    }

    /** 无自动加载的列表（榜单/通用歌曲列表）同样滚动暂停封面、停稳恢复。 */
    private void pauseCoverOnScroll(ListView list) {
        list.setOnScrollListener(new AbsListView.OnScrollListener() {
            @Override
            public void onScrollStateChanged(AbsListView view, int scrollState) {
                if (scrollState == AbsListView.OnScrollListener.SCROLL_STATE_FLING) {
                    Glide.with(getApplicationContext()).pauseRequests();
                } else if (scrollState == AbsListView.OnScrollListener.SCROLL_STATE_IDLE) {
                    Glide.with(getApplicationContext()).resumeRequests();
                }
            }

            @Override
            public void onScroll(AbsListView view, int firstVisibleItem,
                                 int visibleItemCount, int totalItemCount) {
            }
        });
    }

    private void checkAutoLoad(ListView list, int threshold, Runnable tryLoadMore) {
        int total = list.getCount();
        if (total > 0 && list.getLastVisiblePosition() >= total - 1 - threshold) {
            tryLoadMore.run();
        }
    }

    private interface ChipListener {
        void onSelected(String code);
    }

    /**
     * 平台下拉钮（歌单/排行榜页，不再独占横滚行）：「平台名 ▾」15sp 主色粗体，
     * 当前平台 code 存 tag；点击弹五平台列表，选中更新文案并回调 listener。
     */
    private TextView buildSourceDropdown(String selected, ChipListener listener) {
        TextView btn = new TextView(this);
        btn.setTextSize(sp(15));
        btn.setTextColor(primary());
        btn.setTypeface(Typeface.DEFAULT_BOLD);
        btn.setGravity(Gravity.CENTER);
        btn.setSingleLine(true);
        btn.setIncludeFontPadding(false);
        btn.setPadding(dp(14), 0, dp(10), 0);
        btn.setTag(selected);
        refreshSourceDropdownLabel(btn);
        btn.setOnClickListener(v -> showSourceDropdownDialog(btn, listener));
        return btn;
    }

    /** 刷新平台下拉钮文案（按 tag 里的当前 code 与来源名称设置）。 */
    private void refreshSourceDropdownLabel(TextView btn) {
        if (btn == null || !(btn.getTag() instanceof String)) return;
        btn.setText(LxSettingsUi.sourceName((String) btn.getTag(),
                LxSettingsUi.isRealSourceName(store)) + " ▾");
    }

    /**
     * 平台选择（changes20）：底部弹出圆角 16 卡片，当前项红字粗体+
     * 左侧红圆点，不再用 ✓ 打钩；行高 56、极淡分割线、按下水波纹，
     * 点行即切换并收起，点卡片外或「取消」关闭。
     */
    private void showSourceDropdownDialog(TextView btn, ChipListener listener) {
        if (!alive()) return;
        String current = btn.getTag() instanceof String ? (String) btn.getTag() : "";
        boolean realName = LxSettingsUi.isRealSourceName(store);

        Dialog dialog = new Dialog(this);
        dialog.requestWindowFeature(Window.FEATURE_NO_TITLE);
        dialog.setCancelable(true);
        dialog.setCanceledOnTouchOutside(true); // 点卡片外空白关闭

        // changes26：边缘下滑收起已撤，普通容器 + 点空白关闭
        LinearLayout card = new LinearLayout(this);
        card.setOrientation(LinearLayout.VERTICAL);
        card.setClickable(true); // 卡内空白不穿透到 wrap 的关闭点击
        card.setBackground(rounded(cardBg(), dp(16)));
        clipRounded(card, 16);
        card.setElevation(dp(8));
        card.setPadding(0, dp(8), 0, dp(8));

        TextView title = new TextView(this);
        title.setText("选择平台");
        title.setTextSize(sp(15));
        title.setTypeface(Typeface.DEFAULT_BOLD);
        title.setTextColor(TEXT_MAIN);
        title.setGravity(Gravity.CENTER);
        title.setPadding(dp(20), dp(10), dp(20), dp(10));
        card.addView(title);

        for (String code : SOURCES) {
            boolean selected = code.equals(current);
            LinearLayout row = new LinearLayout(this);
            row.setOrientation(LinearLayout.HORIZONTAL);
            row.setGravity(Gravity.CENTER_VERTICAL);
            row.setMinimumHeight(dp(56));
            row.setPadding(dp(24), 0, dp(24), 0);
            android.util.TypedValue ripple = new android.util.TypedValue();
            if (getTheme().resolveAttribute(
                    android.R.attr.selectableItemBackground, ripple, true)) {
                row.setBackgroundResource(ripple.resourceId);
            }
            View dot = new View(this);
            dot.setBackground(rounded(selected ? primary() : Color.TRANSPARENT, dp(4)));
            LinearLayout.LayoutParams dotLp = new LinearLayout.LayoutParams(dp(8), dp(8));
            dotLp.rightMargin = dp(14);
            row.addView(dot, dotLp);
            TextView name = new TextView(this);
            name.setText(LxSettingsUi.sourceName(code, realName));
            name.setTextSize(sp(16));
            name.setTextColor(selected ? primary() : TEXT_MAIN);
            if (selected) name.setTypeface(Typeface.DEFAULT_BOLD);
            row.addView(name, new LinearLayout.LayoutParams(
                    0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
            row.setOnClickListener(v -> {
                dialog.dismiss();
                btn.setTag(code);
                refreshSourceDropdownLabel(btn);
                listener.onSelected(code);
            });
            card.addView(row);
            View line = divider();
            LinearLayout.LayoutParams lineLp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, 1);
            lineLp.leftMargin = dp(46);
            lineLp.rightMargin = dp(24);
            line.setLayoutParams(lineLp);
            card.addView(line);
        }

        TextView cancel = new TextView(this);
        cancel.setText("取消");
        cancel.setTextSize(sp(16));
        cancel.setTextColor(TEXT_SUB);
        cancel.setGravity(Gravity.CENTER);
        cancel.setPadding(dp(20), dp(16), dp(20), dp(12));
        cancel.setOnClickListener(v -> dialog.dismiss());
        card.addView(cancel);

        FrameLayout wrap = new FrameLayout(this);
        wrap.setPadding(dp(12), dp(12), dp(12), dp(12));
        // wrap 的留白区在 Dialog 窗口内，canceledOnTouchOutside 管不到，
        // 点留白手动关闭；卡片本体 clickable 消费，不误关
        wrap.setOnClickListener(v -> dialog.dismiss());
        wrap.addView(card, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        dialog.setContentView(wrap);
        Window window = dialog.getWindow();
        if (window != null) {
            window.setBackgroundDrawable(new ColorDrawable(Color.TRANSPARENT));
            window.setGravity(Gravity.BOTTOM);
            window.setLayout(ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT);
            window.addFlags(WindowManager.LayoutParams.FLAG_DIM_BEHIND);
            window.setDimAmount(0.35f);
            window.setWindowAnimations(android.R.style.Animation_InputMethod);
        }
        dialog.show();
    }

    /** 来源名称（原名/别名）切换后刷新三处平台文案：搜索/歌单/排行榜三处下拉钮。 */
    private void refreshSourceChipLabels() {
        refreshSourceDropdownLabel(searchSourceBtn);
        refreshSourceDropdownLabel(playlistSourceBtn);
        refreshSourceDropdownLabel(boardSourceBtn);
    }

    /**
     * 下划线 tab 项（平台/分类/排序共用）：字号 15、横向内边距 14（官方 SortTab button）、
     * 单行不换行（杜绝竖排）、高 38 对齐官方 HeaderBar。
     */
    private TextView chipView(String text, String code) {
        TextView chip = new TextView(this);
        chip.setText(text);
        chip.setTextSize(sp(15));
        chip.setGravity(Gravity.CENTER);
        chip.setSingleLine(true);
        chip.setIncludeFontPadding(false);
        chip.setPadding(dp(14), dp(9), dp(14), dp(9));
        chip.setTag(code);
        chip.setLayoutParams(new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, dp(38)));
        return chip;
    }

    /** 标签/词条按钮（官方 TagGroup：字号 13、内边距 12/8、圆角 4 由调用方设底）。 */
    private TextView pillChipView(String text, String code) {
        TextView chip = new TextView(this);
        chip.setText(text);
        chip.setTextSize(sp(13));
        chip.setGravity(Gravity.CENTER);
        chip.setSingleLine(true);
        chip.setIncludeFontPadding(false);
        chip.setPadding(dp(12), dp(8), dp(12), dp(8));
        chip.setTag(code);
        return chip;
    }

    /** 下划线 tab 选中态（官方 SortTab/SearchTypeSelector：选中主色字 + 1.4dp 主色下划线）。 */
    private void refreshTabChips(LinearLayout row, String selected) {
        if (row == null) return;
        for (int i = 0; i < row.getChildCount(); i++) {
            View child = row.getChildAt(i);
            if (!(child instanceof TextView)) continue;
            boolean isSelected = selected != null && selected.equals(child.getTag());
            TextView chip = (TextView) child;
            chip.setTextColor(isSelected ? primary() : TEXT_MAIN);
            chip.setBackground(isSelected
                    ? new TabUnderlineDrawable(primary(), dp(14), Math.max(2, dp(1) * 3 / 2))
                    : null);
        }
    }

    /** 药丸/标签选中态（保留给非 tab 场景）。 */
    private void refreshChips(LinearLayout row, String selected) {
        if (row == null) return;
        for (int i = 0; i < row.getChildCount(); i++) {
            View child = row.getChildAt(i);
            if (!(child instanceof TextView)) continue;
            boolean isSelected = selected != null && selected.equals(child.getTag());
            TextView chip = (TextView) child;
            chip.setBackground(rounded(isSelected ? primary() : CHIP_BG, dp(4)));
            chip.setTextColor(isSelected ? onPrimary() : TEXT_MAIN);
        }
    }

    /** tab 下划线：只画文字下方一条线（左右内缩 = tab 横向内边距）。 */
    private static class TabUnderlineDrawable extends Drawable {
        private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final int insetPx;
        private final int heightPx;

        TabUnderlineDrawable(int color, int insetPx, int heightPx) {
            paint.setColor(color);
            this.insetPx = insetPx;
            this.heightPx = heightPx;
        }

        @Override
        public void draw(Canvas canvas) {
            android.graphics.Rect bounds = getBounds();
            canvas.drawRect(bounds.left + insetPx, bounds.bottom - heightPx,
                    bounds.right - insetPx, bounds.bottom, paint);
        }

        @Override public void setAlpha(int alpha) { paint.setAlpha(alpha); }
        @Override public void setColorFilter(android.graphics.ColorFilter colorFilter) {
            paint.setColorFilter(colorFilter);
        }
        @Override public int getOpacity() { return android.graphics.PixelFormat.TRANSLUCENT; }
    }

    /**
     * 自绘矢量图标（底栏/迷你栏）：搜索/歌单/排行榜/我的/播放/暂停/下一首，
     * 线宽约 1.8dp、圆角端点，不依赖字体字形与壳子资源。
     */
    private static class NavIconDrawable extends Drawable {
        static final int SEARCH = 0;
        static final int ALBUM = 1;
        static final int CHART = 2;
        static final int PERSON = 3;
        static final int PLAY = 4;
        static final int PAUSE = 5;
        static final int NEXT = 6;
        static final int HEART = 7;
        static final int PREV = 8;

        private final int type;
        private final int sizePx;
        private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);

        NavIconDrawable(int type, int color, int sizePx) {
            this.type = type;
            this.sizePx = sizePx;
            paint.setColor(color);
            paint.setStyle(Paint.Style.STROKE);
            paint.setStrokeCap(Paint.Cap.ROUND);
            paint.setStrokeJoin(Paint.Join.ROUND);
        }

        @Override
        public int getIntrinsicWidth() { return sizePx; }

        @Override
        public int getIntrinsicHeight() { return sizePx; }

        @Override
        public void draw(Canvas canvas) {
            android.graphics.Rect b = getBounds();
            float w = b.width();
            float h = b.height();
            float cx = b.left + w / 2f;
            float cy = b.top + h / 2f;
            float u = Math.min(w, h) / 24f; // 24 单位网格
            paint.setStrokeWidth(Math.max(1.5f, 1.8f * u));
            switch (type) {
                case SEARCH: {
                    canvas.drawCircle(cx - 2.5f * u, cy - 2.5f * u, 6.5f * u, paint);
                    canvas.drawLine(cx + 2.2f * u, cy + 2.2f * u, cx + 8f * u, cy + 8f * u, paint);
                    break;
                }
                case ALBUM: {
                    RectF rect = new RectF(cx - 8f * u, cy - 8f * u, cx + 8f * u, cy + 8f * u);
                    canvas.drawRoundRect(rect, 2f * u, 2f * u, paint);
                    canvas.drawCircle(cx, cy, 3f * u, paint);
                    break;
                }
                case CHART: {
                    float base = cy + 8f * u;
                    canvas.drawLine(cx - 7f * u, base, cx + 7f * u, base, paint);
                    canvas.drawLine(cx - 5f * u, base, cx - 5f * u, cy + 1f * u, paint);
                    canvas.drawLine(cx, base, cx, cy - 4f * u, paint);
                    canvas.drawLine(cx + 5f * u, base, cx + 5f * u, cy - 8f * u, paint);
                    break;
                }
                case PERSON: {
                    canvas.drawCircle(cx, cy - 4.5f * u, 4f * u, paint);
                    Path path = new Path();
                    path.moveTo(cx - 8f * u, cy + 8.5f * u);
                    path.cubicTo(cx - 8f * u, cy + 2.5f * u, cx - 4f * u, cy + 0.5f * u, cx, cy + 0.5f * u);
                    path.cubicTo(cx + 4f * u, cy + 0.5f * u, cx + 8f * u, cy + 2.5f * u, cx + 8f * u, cy + 8.5f * u);
                    canvas.drawPath(path, paint);
                    break;
                }
                case PLAY: {
                    paint.setStyle(Paint.Style.FILL);
                    Path path = new Path();
                    path.moveTo(cx - 5f * u, cy - 8f * u);
                    path.lineTo(cx + 8f * u, cy);
                    path.lineTo(cx - 5f * u, cy + 8f * u);
                    path.close();
                    canvas.drawPath(path, paint);
                    paint.setStyle(Paint.Style.STROKE);
                    break;
                }
                case PAUSE: {
                    paint.setStyle(Paint.Style.FILL);
                    canvas.drawRoundRect(new RectF(cx - 7f * u, cy - 8f * u, cx - 2f * u, cy + 8f * u),
                            1.5f * u, 1.5f * u, paint);
                    canvas.drawRoundRect(new RectF(cx + 2f * u, cy - 8f * u, cx + 7f * u, cy + 8f * u),
                            1.5f * u, 1.5f * u, paint);
                    paint.setStyle(Paint.Style.STROKE);
                    break;
                }
                case NEXT: {
                    paint.setStyle(Paint.Style.FILL);
                    Path path = new Path();
                    path.moveTo(cx - 8f * u, cy - 7f * u);
                    path.lineTo(cx + 3f * u, cy);
                    path.lineTo(cx - 8f * u, cy + 7f * u);
                    path.close();
                    canvas.drawPath(path, paint);
                    canvas.drawRoundRect(new RectF(cx + 5f * u, cy - 7f * u, cx + 8f * u, cy + 7f * u),
                            1.2f * u, 1.2f * u, paint);
                    paint.setStyle(Paint.Style.STROKE);
                    break;
                }
                case PREV: {
                    paint.setStyle(Paint.Style.FILL);
                    Path path = new Path();
                    path.moveTo(cx + 8f * u, cy - 7f * u);
                    path.lineTo(cx - 3f * u, cy);
                    path.lineTo(cx + 8f * u, cy + 7f * u);
                    path.close();
                    canvas.drawPath(path, paint);
                    canvas.drawRoundRect(new RectF(cx - 8f * u, cy - 7f * u, cx - 5f * u, cy + 7f * u),
                            1.2f * u, 1.2f * u, paint);
                    paint.setStyle(Paint.Style.STROKE);
                    break;
                }
                case HEART: {
                    Path path = new Path();
                    path.moveTo(cx, cy + 7f * u);
                    path.cubicTo(cx - 9f * u, cy + 1f * u, cx - 7.5f * u, cy - 7f * u,
                            cx - 3.5f * u, cy - 7f * u);
                    path.cubicTo(cx - 1.2f * u, cy - 7f * u, cx, cy - 5.2f * u, cx, cy - 3.6f * u);
                    path.cubicTo(cx, cy - 5.2f * u, cx + 1.2f * u, cy - 7f * u,
                            cx + 3.5f * u, cy - 7f * u);
                    path.cubicTo(cx + 7.5f * u, cy - 7f * u, cx + 9f * u, cy + 1f * u,
                            cx, cy + 7f * u);
                    path.close();
                    canvas.drawPath(path, paint);
                    break;
                }
                default:
                    break;
            }
        }

        @Override public void setAlpha(int alpha) { paint.setAlpha(alpha); }
        @Override public void setColorFilter(android.graphics.ColorFilter colorFilter) {
            paint.setColorFilter(colorFilter);
        }
        @Override public int getOpacity() { return android.graphics.PixelFormat.TRANSLUCENT; }
    }

    /** 竖分割线（筛选栏内隔开平台下拉/排序/分类，高 20 居中）。 */
    private View vDivider() {
        View view = new View(this);
        view.setBackgroundColor(DIVIDER);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(1, dp(20));
        lp.leftMargin = dp(2);
        lp.rightMargin = dp(2);
        view.setLayoutParams(lp);
        return view;
    }

    private View divider() {
        View view = new View(this);
        view.setBackgroundColor(DIVIDER);
        view.setLayoutParams(new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 1));
        return view;
    }


    /**
     * 圆角对话框 Builder（changes20）：全站 AlertDialog 统一走这里，
     * create 后套 LxTheme.styleRoundedDialog 圆角 16 卡片+柔和投影；
     * decor post 再套一次，防 show 时窗口重置背景把圆角冲掉。
     * 不占用 OnShowListener，原有监听逻辑不受影响。
     */
    private class RoundedDialogBuilder extends AlertDialog.Builder {
        RoundedDialogBuilder() {
            super(LxActivity.this);
        }

        @Override
        public AlertDialog create() {
            AlertDialog dialog = super.create();
            LxTheme.styleRoundedDialog(dialog, cardBg(), dp(16));
            if (dialog.getWindow() != null) {
                dialog.getWindow().getDecorView().post(
                        () -> LxTheme.styleRoundedDialog(dialog, cardBg(), dp(16)));
            }
            return dialog;
        }
    }

    /**
     * 卡片圆角裁切（changes21 根治边角不圆滑）：只给背景设圆角不够——
     * 子视图（封面位图/行按下底/角标）是方角，会盖住卡片四角露出方边，
     * 底部行尤其明显。统一给卡片/封面容器设同半径 OutlineProvider +
     * clipToOutline，子内容与投影都按圆角裁，底部方角不再露出。
     */
    private void clipRounded(View view, int radiusDp) {
        final int radius = dp(radiusDp);
        view.setOutlineProvider(new ViewOutlineProvider() {
            @Override
            public void getOutline(View v, Outline outline) {
                outline.setRoundRect(0, 0, v.getWidth(), v.getHeight(), radius);
            }
        });
        view.setClipToOutline(true);
    }

    private GradientDrawable rounded(int color, int radius) {
        GradientDrawable drawable = new GradientDrawable();
        drawable.setColor(color);
        drawable.setCornerRadius(radius);
        return drawable;
    }

    private void setLoading(boolean loading) {
        if (progress != null) progress.setVisibility(loading ? View.VISIBLE : View.GONE);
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

    static String safe(String text) {
        return text == null ? "" : text;
    }

    private static String msg(Exception e) {
        return e.getMessage() == null ? e.getClass().getSimpleName() : e.getMessage();
    }

    /** 播放量/总数可能是数字或字符串，统一转文本，0/空不显示。 */
    private static String countText(Object value) {
        if (value == null) return "";
        String text = String.valueOf(value).trim();
        if (text.isEmpty() || "0".equals(text) || "0.0".equals(text) || "null".equals(text)) return "";
        return text;
    }

    static String formatDuration(int seconds) {
        if (seconds <= 0) return "";
        return String.format("%d:%02d", seconds / 60, seconds % 60);
    }

    int dp(int value) {
        return (int) (value * getResources().getDisplayMetrics().density + 0.5f);
    }
}
