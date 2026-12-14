package com.cfty.tv.lx;

import android.app.Activity;
import android.content.Intent;
import android.database.Cursor;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.ColorDrawable;
import android.graphics.drawable.GradientDrawable;
import android.net.Uri;
import android.os.Bundle;
import android.provider.OpenableColumns;
import android.text.TextUtils;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.inputmethod.EditorInfo;
import android.widget.BaseAdapter;
import android.widget.Button;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ListView;
import android.widget.ProgressBar;
import android.widget.ScrollView;
import android.widget.Switch;
import android.widget.TextView;
import android.widget.Toast;

import androidx.appcompat.app.AlertDialog;
import androidx.appcompat.app.AppCompatActivity;

import com.bumptech.glide.Glide;
import com.bumptech.glide.load.resource.bitmap.RoundedCorners;
import com.bumptech.glide.request.RequestOptions;
import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 落雪音乐主页（天扬影视音乐模块，独立包 com.cfty.tv.lx）。
 * 官方 lx-music-mobile 结构复刻：顶部标题+搜索，底部导航四页签
 * （搜索 / 歌单 / 排行榜 / 我的），green 主题 c-primary rgb(77,175,124)。
 * 界面全部程序化构建，不依赖壳子资源，避免与上游资源冲突。
 * 数据层走并行开发的 LxApi / LxScriptEngine / LxPlayer / LxStore。
 */
public class LxActivity extends AppCompatActivity {

    // 官方 green 主题（src/theme/themes/themes.ts）
    static final int PRIMARY = Color.rgb(77, 175, 124);
    static final int PRIMARY_DARK = Color.rgb(62, 142, 101);
    static final int TEXT_MAIN = Color.rgb(51, 51, 51);
    static final int TEXT_SUB = Color.rgb(153, 153, 153);
    static final int DIVIDER = Color.rgb(238, 238, 238);
    static final int CHIP_BG = Color.rgb(240, 240, 240);

    static final String[] SOURCES = {"kw", "kg", "tx", "wy", "mg"};
    static final String[] SOURCE_NAMES = {"酷我", "酷狗", "QQ", "网易", "咪咕"};
    static final String[] QUALITIES = {"128k", "320k", "flac", "flac24bit"};
    static final String[] QUALITY_NAMES = {"128k", "320k", "FLAC", "FLAC 24bit"};

    private static final int REQ_SCRIPT_FILE = 1001;
    private static final int REQ_BACKUP_EXPORT = 1002;
    private static final int REQ_BACKUP_IMPORT = 1003;
    private static final int PAGE_LIMIT = 30;

    private LxScriptEngine engine;
    private LxStore store;

    private FrameLayout content;
    private View searchRow;
    private View bottomNav;
    private final List<TextView> tabViews = new ArrayList<>();
    private View[] pages;
    private int currentTab = 0;

    // 搜索页
    private EditText searchInput;
    private String searchSource = "kw";
    private String keyword = "";
    private int searchPage = 1;
    private final List<LxSong> searchSongs = new ArrayList<>();
    private SongAdapter searchAdapter;
    private TextView searchStatus;
    private Button searchMore;
    private LinearLayout searchChips;

    // 歌单页
    private String playlistSource = "kw";
    private int playlistPage = 1;
    private final List<LxPlaylist> playlists = new ArrayList<>();
    private PlaylistAdapter playlistAdapter;
    private TextView playlistStatus;
    private Button playlistMore;
    private LinearLayout playlistChips;
    private boolean playlistLoaded = false;

    // 排行榜页
    private String boardSource = "kw";
    private final List<LxPlaylist> boards = new ArrayList<>();
    private PlaylistAdapter boardAdapter;
    private TextView boardStatus;
    private LinearLayout boardChips;
    private boolean boardLoaded = false;

    // 详情页（歌单详情 / 榜单详情 / 我的收藏共用）
    private LinearLayout detailPage;
    private TextView detailTitle;
    private final List<LxSong> detailSongs = new ArrayList<>();
    private SongAdapter detailAdapter;
    private TextView detailStatus;
    private Button detailMore;
    private String detailKind = ""; // playlist / board / favorite
    private String detailSource = "";
    private String detailId = "";
    private int detailPageNo = 1;

    // 我的页
    private TextView favoriteCount;
    private LinearLayout scriptList;
    private LinearLayout qualityChips;

    private ProgressBar progress;

    public static void start(Activity activity) {
        activity.startActivity(new Intent(activity, LxActivity.class));
    }

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        engine = new LxScriptEngine(this);
        LxPlayer.get(this).setUrlProvider((song, callback) ->
                engine.requestMusicUrl(song, quality(store), new LxScriptEngine.Callback() {
                    @Override public void onResult(String url) { callback.onUrl(url); }
                    @Override public void onError(String message) { callback.onError(message); }
                }));
        store = new LxStore(this);
        getWindow().setStatusBarColor(PRIMARY);
        setContentView(buildUi());
        showTab(0);
        int count = engine.scriptNames().size();
        searchStatus.setText(count > 0
                ? "已导入音源 " + count + " 个，搜索歌曲开始听"
                : "未导入音源脚本（播放需要 LX 音源，去「我的」导入）");
    }

    // ------------------------------------------------------------------ UI 骨架

    private View buildUi() {
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setBackgroundColor(Color.WHITE);

        // 顶部标题栏（官方 Home header，绿色主题）
        LinearLayout header = new LinearLayout(this);
        header.setOrientation(LinearLayout.HORIZONTAL);
        header.setGravity(Gravity.CENTER_VERTICAL);
        header.setBackgroundColor(PRIMARY);
        header.setPadding(dp(16), dp(12), dp(8), dp(12));
        TextView title = new TextView(this);
        title.setText("落雪音乐");
        title.setTextSize(20);
        title.setTypeface(Typeface.DEFAULT_BOLD);
        title.setTextColor(Color.WHITE);
        header.addView(title, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
        Button nowPlaying = new Button(this);
        nowPlaying.setText("正在播放");
        nowPlaying.setTextColor(Color.WHITE);
        nowPlaying.setTextSize(14);
        nowPlaying.setBackgroundColor(Color.TRANSPARENT);
        nowPlaying.setOnClickListener(v -> {
            LxSong current = null;
            try {
                current = LxPlayer.get(this).currentSong();
            } catch (Exception ignored) {
            }
            if (current != null) LxPlayActivity.start(this);
            else toast("还没有播放的歌曲");
        });
        header.addView(nowPlaying);
        root.addView(header);

        // 搜索栏（常驻顶部，提交后跳到搜索页签）
        searchRow = buildSearchRow();
        root.addView(searchRow);

        // 加载指示
        progress = new ProgressBar(this);
        progress.setVisibility(View.GONE);
        LinearLayout progressRow = new LinearLayout(this);
        progressRow.setGravity(Gravity.CENTER);
        progressRow.addView(progress, new LinearLayout.LayoutParams(dp(28), dp(28)));
        root.addView(progressRow);

        // 四页签内容
        content = new FrameLayout(this);
        pages = new View[]{buildSearchPage(), buildPlaylistPage(), buildBoardPage(), buildMyPage()};
        for (View page : pages) {
            page.setVisibility(View.GONE);
            content.addView(page, new FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        }
        detailPage = buildDetailPage();
        detailPage.setVisibility(View.GONE);
        content.addView(detailPage, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        root.addView(content, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1));

        // 底部导航
        root.addView(divider());
        bottomNav = buildBottomNav();
        root.addView(bottomNav);
        return root;
    }

    private View buildSearchRow() {
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setPadding(dp(12), dp(8), dp(12), dp(4));
        searchInput = new EditText(this);
        searchInput.setHint("搜索歌曲 / 歌手");
        searchInput.setSingleLine(true);
        searchInput.setTextSize(15);
        searchInput.setBackground(rounded(CHIP_BG, dp(18)));
        searchInput.setPadding(dp(14), dp(8), dp(14), dp(8));
        searchInput.setImeOptions(EditorInfo.IME_ACTION_SEARCH);
        searchInput.setOnEditorActionListener((v, actionId, event) -> {
            if (actionId == EditorInfo.IME_ACTION_SEARCH) {
                doSearch(true);
                return true;
            }
            return false;
        });
        row.addView(searchInput, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
        Button search = primaryButton("搜索");
        search.setOnClickListener(v -> doSearch(true));
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.leftMargin = dp(8);
        row.addView(search, lp);
        return row;
    }

    private View buildBottomNav() {
        LinearLayout nav = new LinearLayout(this);
        nav.setOrientation(LinearLayout.HORIZONTAL);
        nav.setBackgroundColor(Color.WHITE);
        String[] names = {"搜索", "歌单", "排行榜", "我的"};
        for (int i = 0; i < names.length; i++) {
            final int index = i;
            TextView tab = new TextView(this);
            tab.setText(names[i]);
            tab.setTextSize(15);
            tab.setGravity(Gravity.CENTER);
            tab.setPadding(0, dp(12), 0, dp(12));
            tab.setOnClickListener(v -> showTab(index));
            tabViews.add(tab);
            nav.addView(tab, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
        }
        return nav;
    }

    private void showTab(int index) {
        currentTab = index;
        closeDetail();
        for (int i = 0; i < pages.length; i++) {
            pages[i].setVisibility(i == index ? View.VISIBLE : View.GONE);
            TextView tab = tabViews.get(i);
            tab.setTextColor(i == index ? PRIMARY : TEXT_SUB);
            tab.setTypeface(i == index ? Typeface.DEFAULT_BOLD : Typeface.DEFAULT);
        }
        if (index == 1 && !playlistLoaded) loadPlaylists(true);
        if (index == 2 && !boardLoaded) loadBoards();
        if (index == 3) refreshMyPage();
    }

    // ------------------------------------------------------------------ 搜索页

    private View buildSearchPage() {
        LinearLayout page = pageLayout();
        searchChips = buildSourceChips(searchSource, code -> {
            searchSource = code;
            refreshChips(searchChips, code);
            if (!keyword.isEmpty()) doSearch(true);
        });
        page.addView(searchChips);
        searchStatus = statusView();
        page.addView(searchStatus);
        ListView list = songListView(searchSongs, () -> searchAdapter);
        searchAdapter = new SongAdapter(searchSongs);
        list.setAdapter(searchAdapter);
        page.addView(list, weightLp());
        searchMore = moreButton(v -> doSearch(false));
        page.addView(searchMore);
        return page;
    }

    private void doSearch(boolean firstPage) {
        String kw = searchInput.getText().toString().trim();
        if (kw.isEmpty()) {
            toast("先输入关键词");
            return;
        }
        if (firstPage) {
            keyword = kw;
            searchPage = 1;
            showTab(0);
        }
        final String source = searchSource;
        final String word = keyword;
        final int pageNo = searchPage;
        setLoading(true);
        searchStatus.setText("搜索中…");
        new Thread(() -> {
            try {
                List<LxSong> result = LxApi.search(source, word, pageNo, PAGE_LIMIT);
                ui(() -> {
                    setLoading(false);
                    if (pageNo == 1) searchSongs.clear();
                    if (result != null) searchSongs.addAll(result);
                    searchAdapter.notifyDataSetChanged();
                    searchPage = pageNo + 1;
                    searchStatus.setText("共 " + searchSongs.size() + " 首（长按收藏）");
                    searchMore.setVisibility(result != null && result.size() >= PAGE_LIMIT
                            ? View.VISIBLE : View.GONE);
                });
            } catch (Exception e) {
                ui(() -> {
                    setLoading(false);
                    searchStatus.setText("搜索失败：" + msg(e));
                });
            }
        }).start();
    }

    // ------------------------------------------------------------------ 歌单页

    private View buildPlaylistPage() {
        LinearLayout page = pageLayout();
        playlistChips = buildSourceChips(playlistSource, code -> {
            playlistSource = code;
            refreshChips(playlistChips, code);
            loadPlaylists(true);
        });
        page.addView(playlistChips);
        playlistStatus = statusView();
        page.addView(playlistStatus);
        ListView list = new ListView(this);
        list.setDivider(new ColorDrawable(DIVIDER));
        list.setDividerHeight(1);
        playlistAdapter = new PlaylistAdapter(playlists);
        list.setAdapter(playlistAdapter);
        list.setOnItemClickListener((parent, view, position, id) -> {
            if (position >= playlists.size()) return;
            LxPlaylist pl = playlists.get(position);
            openDetail("playlist", playlistSource, pl.id, pl.name);
        });
        page.addView(list, weightLp());
        playlistMore = moreButton(v -> loadPlaylists(false));
        page.addView(playlistMore);
        return page;
    }

    private void loadPlaylists(boolean firstPage) {
        if (firstPage) playlistPage = 1;
        final String source = playlistSource;
        final int pageNo = playlistPage;
        setLoading(true);
        playlistStatus.setText("加载歌单中…");
        new Thread(() -> {
            try {
                List<LxPlaylist> result = LxApi.songLists(source, pageNo);
                ui(() -> {
                    setLoading(false);
                    playlistLoaded = true;
                    if (pageNo == 1) playlists.clear();
                    if (result != null) playlists.addAll(result);
                    playlistAdapter.notifyDataSetChanged();
                    playlistPage = pageNo + 1;
                    playlistStatus.setText("共 " + playlists.size() + " 个歌单");
                    playlistMore.setVisibility(result != null && !result.isEmpty()
                            ? View.VISIBLE : View.GONE);
                });
            } catch (Exception e) {
                ui(() -> {
                    setLoading(false);
                    playlistStatus.setText("歌单加载失败：" + msg(e));
                });
            }
        }).start();
    }

    // ------------------------------------------------------------------ 排行榜页

    private View buildBoardPage() {
        LinearLayout page = pageLayout();
        boardChips = buildSourceChips(boardSource, code -> {
            boardSource = code;
            refreshChips(boardChips, code);
            loadBoards();
        });
        page.addView(boardChips);
        boardStatus = statusView();
        page.addView(boardStatus);
        ListView list = new ListView(this);
        list.setDivider(new ColorDrawable(DIVIDER));
        list.setDividerHeight(1);
        boardAdapter = new PlaylistAdapter(boards);
        list.setAdapter(boardAdapter);
        list.setOnItemClickListener((parent, view, position, id) -> {
            if (position >= boards.size()) return;
            LxPlaylist board = boards.get(position);
            openDetail("board", boardSource, board.id, board.name);
        });
        page.addView(list, weightLp());
        return page;
    }

    private void loadBoards() {
        final String source = boardSource;
        setLoading(true);
        boardStatus.setText("加载排行榜中…");
        new Thread(() -> {
            try {
                List<LxPlaylist> result = LxApi.boards(source);
                ui(() -> {
                    setLoading(false);
                    boardLoaded = true;
                    boards.clear();
                    if (result != null) boards.addAll(result);
                    boardAdapter.notifyDataSetChanged();
                    boardStatus.setText("共 " + boards.size() + " 个榜单");
                });
            } catch (Exception e) {
                ui(() -> {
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
        page.setBackgroundColor(Color.WHITE);
        LinearLayout bar = new LinearLayout(this);
        bar.setOrientation(LinearLayout.HORIZONTAL);
        bar.setGravity(Gravity.CENTER_VERTICAL);
        bar.setPadding(dp(4), dp(6), dp(12), dp(6));
        Button back = new Button(this);
        back.setText("‹ 返回");
        back.setTextColor(PRIMARY_DARK);
        back.setTextSize(15);
        back.setBackgroundColor(Color.TRANSPARENT);
        back.setOnClickListener(v -> closeDetail());
        bar.addView(back);
        detailTitle = new TextView(this);
        detailTitle.setTextSize(17);
        detailTitle.setTypeface(Typeface.DEFAULT_BOLD);
        detailTitle.setTextColor(TEXT_MAIN);
        detailTitle.setSingleLine(true);
        detailTitle.setEllipsize(TextUtils.TruncateAt.END);
        bar.addView(detailTitle, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
        page.addView(bar);
        page.addView(divider());
        detailStatus = statusView();
        detailStatus.setPadding(dp(12), dp(6), dp(12), dp(6));
        page.addView(detailStatus);
        ListView list = songListView(detailSongs, () -> detailAdapter);
        detailAdapter = new SongAdapter(detailSongs);
        list.setAdapter(detailAdapter);
        page.addView(list, weightLp());
        detailMore = moreButton(v -> loadDetail(false));
        page.addView(detailMore);
        return page;
    }

    private void openDetail(String kind, String source, String id, String title) {
        detailKind = kind;
        detailSource = source == null ? "" : source;
        detailId = id == null ? "" : id;
        detailPageNo = 1;
        detailTitle.setText(title == null ? "" : title);
        detailSongs.clear();
        detailAdapter.notifyDataSetChanged();
        detailMore.setVisibility(View.GONE);
        detailPage.setVisibility(View.VISIBLE);
        searchRow.setVisibility(View.GONE);
        bottomNav.setVisibility(View.GONE);
        loadDetail(true);
    }

    private void closeDetail() {
        if (detailPage == null || detailPage.getVisibility() != View.VISIBLE) return;
        detailPage.setVisibility(View.GONE);
        searchRow.setVisibility(View.VISIBLE);
        bottomNav.setVisibility(View.VISIBLE);
        detailKind = "";
        if (currentTab == 3) refreshMyPage();
    }

    private void loadDetail(boolean firstPage) {
        if ("favorite".equals(detailKind)) {
            detailSongs.clear();
            detailSongs.addAll(loadFavorites(store));
            detailAdapter.notifyDataSetChanged();
            detailStatus.setText("共 " + detailSongs.size() + " 首（长按取消收藏）");
            detailMore.setVisibility(View.GONE);
            return;
        }
        if (firstPage) detailPageNo = 1;
        final String kind = detailKind;
        final String source = detailSource;
        final String id = detailId;
        final int pageNo = detailPageNo;
        setLoading(true);
        detailStatus.setText("加载中…");
        new Thread(() -> {
            try {
                List<LxSong> result = "board".equals(kind)
                        ? LxApi.boardDetail(source, id, pageNo)
                        : LxApi.songListDetail(source, id);
                ui(() -> {
                    setLoading(false);
                    if (pageNo == 1) detailSongs.clear();
                    if (result != null) detailSongs.addAll(result);
                    detailAdapter.notifyDataSetChanged();
                    detailPageNo = pageNo + 1;
                    detailStatus.setText("共 " + detailSongs.size() + " 首（长按收藏）");
                    // 只有榜单详情支持分页
                    detailMore.setVisibility("board".equals(kind) && result != null && !result.isEmpty()
                            ? View.VISIBLE : View.GONE);
                });
            } catch (Exception e) {
                ui(() -> {
                    setLoading(false);
                    detailStatus.setText("加载失败：" + msg(e));
                });
            }
        }).start();
    }

    @Override
    @SuppressWarnings("deprecation")
    public void onBackPressed() {
        if (detailPage != null && detailPage.getVisibility() == View.VISIBLE) {
            closeDetail();
            return;
        }
        super.onBackPressed();
    }

    // ------------------------------------------------------------------ 我的页

    private View buildMyPage() {
        ScrollView scroll = new ScrollView(this);
        LinearLayout page = new LinearLayout(this);
        page.setOrientation(LinearLayout.VERTICAL);
        page.setPadding(dp(16), dp(12), dp(16), dp(24));
        scroll.addView(page);

        page.addView(sectionTitle("我的歌单"));
        LinearLayout favRow = new LinearLayout(this);
        favRow.setOrientation(LinearLayout.HORIZONTAL);
        favRow.setGravity(Gravity.CENTER_VERTICAL);
        favRow.setPadding(0, dp(10), 0, dp(10));
        TextView favName = new TextView(this);
        favName.setText("我的收藏");
        favName.setTextSize(16);
        favName.setTextColor(TEXT_MAIN);
        favRow.addView(favName, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
        favoriteCount = new TextView(this);
        favoriteCount.setTextSize(14);
        favoriteCount.setTextColor(TEXT_SUB);
        favRow.addView(favoriteCount);
        favRow.setOnClickListener(v -> openDetail("favorite", "", "", "我的收藏"));
        page.addView(favRow);
        page.addView(divider());

        page.addView(sectionTitle("音源管理"));
        TextView scriptHint = new TextView(this);
        scriptHint.setText("落雪官方不提供取链，播放需要导入 LX 音源脚本");
        scriptHint.setTextSize(13);
        scriptHint.setTextColor(TEXT_SUB);
        page.addView(scriptHint);
        LinearLayout importRow = new LinearLayout(this);
        importRow.setOrientation(LinearLayout.HORIZONTAL);
        importRow.setPadding(0, dp(10), 0, dp(4));
        Button byFile = primaryButton("文件导入");
        byFile.setOnClickListener(v -> pickFile(REQ_SCRIPT_FILE));
        Button byLink = primaryButton("链接导入");
        byLink.setOnClickListener(v -> showLinkImportDialog());
        Button byPaste = primaryButton("粘贴脚本");
        byPaste.setOnClickListener(v -> showPasteImportDialog());
        importRow.addView(byFile, chipLp());
        importRow.addView(byLink, chipLp());
        importRow.addView(byPaste, chipLp());
        page.addView(importRow);
        scriptList = new LinearLayout(this);
        scriptList.setOrientation(LinearLayout.VERTICAL);
        page.addView(scriptList);
        page.addView(divider());

        page.addView(sectionTitle("音质选择"));
        qualityChips = new LinearLayout(this);
        qualityChips.setOrientation(LinearLayout.HORIZONTAL);
        qualityChips.setPadding(0, dp(8), 0, dp(4));
        for (int i = 0; i < QUALITIES.length; i++) {
            final String quality = QUALITIES[i];
            TextView chip = chipView(QUALITY_NAMES[i], quality);
            chip.setOnClickListener(v -> {
                setQuality(store, quality);
                refreshChips(qualityChips, quality);
                toast("音质已设为 " + quality);
            });
            qualityChips.addView(chip, chipLp());
        }
        page.addView(qualityChips);
        page.addView(divider());

        page.addView(sectionTitle("本地备份"));
        TextView backupHint = new TextView(this);
        backupHint.setText("全量备份音源、歌单与设置，可导出文件后在其它设备恢复");
        backupHint.setTextSize(13);
        backupHint.setTextColor(TEXT_SUB);
        page.addView(backupHint);
        LinearLayout backupRow = new LinearLayout(this);
        backupRow.setOrientation(LinearLayout.HORIZONTAL);
        backupRow.setPadding(0, dp(10), 0, 0);
        Button exportBtn = primaryButton("导出备份");
        exportBtn.setOnClickListener(v -> {
            Intent intent = new Intent(Intent.ACTION_CREATE_DOCUMENT);
            intent.addCategory(Intent.CATEGORY_OPENABLE);
            intent.setType("application/json");
            intent.putExtra(Intent.EXTRA_TITLE, "lx-backup.json");
            startActivityForResult(intent, REQ_BACKUP_EXPORT);
        });
        Button importBtn = primaryButton("导入恢复");
        importBtn.setOnClickListener(v -> pickFile(REQ_BACKUP_IMPORT));
        backupRow.addView(exportBtn, chipLp());
        backupRow.addView(importBtn, chipLp());
        page.addView(backupRow);
        return scroll;
    }

    private void refreshMyPage() {
        if (favoriteCount == null) return;
        favoriteCount.setText(loadFavorites(store).size() + " 首 ›");
        refreshChips(qualityChips, quality(store));
        scriptList.removeAllViews();
        List<String> names = engine.scriptNames();
        if (names.isEmpty()) {
            TextView empty = new TextView(this);
            empty.setText("暂无音源脚本");
            empty.setTextSize(14);
            empty.setTextColor(TEXT_SUB);
            empty.setPadding(0, dp(8), 0, dp(8));
            scriptList.addView(empty);
            return;
        }
        for (String name : names) {
            LinearLayout row = new LinearLayout(this);
            row.setOrientation(LinearLayout.HORIZONTAL);
            row.setGravity(Gravity.CENTER_VERTICAL);
            row.setPadding(0, dp(8), 0, dp(8));
            TextView nameView = new TextView(this);
            nameView.setText(name);
            nameView.setTextSize(15);
            nameView.setTextColor(TEXT_MAIN);
            nameView.setSingleLine(true);
            nameView.setEllipsize(TextUtils.TruncateAt.END);
            row.addView(nameView, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
            Switch toggle = new Switch(this);
            boolean enabled = true;
            try {
                enabled = engine.isEnabled(name);
            } catch (Exception ignored) {
            }
            toggle.setChecked(enabled);
            toggle.setOnCheckedChangeListener((buttonView, isChecked) -> {
                try {
                    engine.setEnabled(name, isChecked);
                } catch (Exception e) {
                    toast("设置失败：" + msg(e));
                }
            });
            row.addView(toggle);
            Button delete = new Button(this);
            delete.setText("删除");
            delete.setTextColor(Color.rgb(220, 53, 69));
            delete.setTextSize(14);
            delete.setBackgroundColor(Color.TRANSPARENT);
            delete.setOnClickListener(v -> new AlertDialog.Builder(this)
                    .setTitle("删除音源")
                    .setMessage("确定删除「" + name + "」？")
                    .setPositiveButton("删除", (dialog, which) -> {
                        try {
                            engine.deleteScript(name);
                        } catch (Exception e) {
                            toast("删除失败：" + msg(e));
                        }
                        refreshMyPage();
                    })
                    .setNegativeButton("取消", null)
                    .show());
            row.addView(delete);
            scriptList.addView(row);
            scriptList.addView(divider());
        }
    }

    // ------------------------------------------------------------------ 音源导入

    private void pickFile(int requestCode) {
        Intent intent = new Intent(Intent.ACTION_OPEN_DOCUMENT);
        intent.addCategory(Intent.CATEGORY_OPENABLE);
        intent.setType("*/*");
        startActivityForResult(intent, requestCode);
    }

    private void showLinkImportDialog() {
        EditText input = new EditText(this);
        input.setHint("粘贴音源脚本链接（https://…/xxx.js）");
        input.setSingleLine(true);
        new AlertDialog.Builder(this)
                .setTitle("链接导入音源")
                .setView(input)
                .setPositiveButton("下载导入", (dialog, which) -> {
                    String url = input.getText().toString().trim();
                    if (url.isEmpty()) {
                        toast("先粘贴链接");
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
        new AlertDialog.Builder(this)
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
                    toast("下载失败：" + msg(e));
                });
            }
        }).start();
    }

    private void importScript(String name, String script) {
        try {
            engine.importScript(name, script);
            try {
                engine.setEnabled(name, true);
            } catch (Exception ignored) {
            }
            toast("音源「" + name + "」已导入");
        } catch (Exception e) {
            toast("导入失败：" + msg(e));
        }
        refreshMyPage();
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
        if (resultCode != RESULT_OK || data == null || data.getData() == null) return;
        Uri uri = data.getData();
        if (requestCode == REQ_SCRIPT_FILE) {
            new Thread(() -> {
                try {
                    String script;
                    try (InputStream in = getContentResolver().openInputStream(uri)) {
                        if (in == null) throw new Exception("打不开文件");
                        script = readAll(in);
                    }
                    String name = parseScriptName(script);
                    if (name.isEmpty()) name = displayName(uri);
                    final String finalName = name;
                    ui(() -> importScript(finalName, script));
                } catch (Exception e) {
                    ui(() -> toast("导入失败：" + msg(e)));
                }
            }).start();
        } else if (requestCode == REQ_BACKUP_EXPORT) {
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
            new Thread(() -> {
                try {
                    String json;
                    try (InputStream in = getContentResolver().openInputStream(uri)) {
                        if (in == null) throw new Exception("打不开文件");
                        json = readAll(in);
                    }
                    store.importBackup(json);
                    ui(() -> {
                        toast("备份已恢复");
                        refreshMyPage();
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

    /** 点歌：音源脚本取链 → LxPlayer 播放 → 打开播放页。 */
    void playSong(List<LxSong> queue, int index) {
        if (index < 0 || index >= queue.size()) return;
        LxSong song = queue.get(index);
        toast("取链中：" + safe(song.name));
        engine.requestMusicUrl(song, quality(store), new LxScriptEngine.Callback() {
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

    /** 歌曲列表：点击播放，长按收藏/取消收藏。 */
    private ListView songListView(List<LxSong> songs, AdapterSupplier supplier) {
        ListView list = new ListView(this);
        list.setDivider(new ColorDrawable(DIVIDER));
        list.setDividerHeight(1);
        list.setOnItemClickListener((parent, view, position, id) -> playSong(songs, position));
        list.setOnItemLongClickListener((parent, view, position, id) -> {
            if (position >= songs.size()) return true;
            LxSong song = songs.get(position);
            boolean nowFavorite = toggleFavorite(store, song);
            toast(nowFavorite ? "已收藏：" + safe(song.name) : "已取消收藏：" + safe(song.name));
            if ("favorite".equals(detailKind)) loadDetail(true);
            else if (supplier.get() != null) supplier.get().notifyDataSetChanged();
            return true;
        });
        return list;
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
        if (!exists) next.add(0, song);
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

    static String quality(LxStore store) {
        try {
            JsonObject root = JsonParser.parseString(store.read(LxStore.SETTINGS, "{}")).getAsJsonObject();
            String quality = jsonStr(root, "quality");
            if (!quality.isEmpty()) return quality;
        } catch (Exception ignored) {
        }
        return "320k";
    }

    static void setQuality(LxStore store, String quality) {
        try {
            JsonObject root;
            try {
                root = JsonParser.parseString(store.read(LxStore.SETTINGS, "{}")).getAsJsonObject();
            } catch (Exception e) {
                root = new JsonObject();
            }
            root.addProperty("quality", quality);
            store.write(LxStore.SETTINGS, root.toString());
        } catch (Exception ignored) {
        }
    }

    // ------------------------------------------------------------------ 适配器

    private class SongAdapter extends BaseAdapter {
        private final List<LxSong> data;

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
            holder.name.setText(safe(song.name));
            StringBuilder sub = new StringBuilder(safe(song.singer));
            if (song.albumName != null && !song.albumName.isEmpty()) {
                if (sub.length() > 0) sub.append(" · ");
                sub.append(song.albumName);
            }
            holder.sub.setText(sub.toString());
            holder.duration.setText(formatDuration(song.duration));
            loadCover(holder.cover, song.img);
            return convertView;
        }
    }

    private static class SongHolder {
        ImageView cover;
        TextView name;
        TextView sub;
        TextView duration;
    }

    private View buildSongRow() {
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setPadding(dp(12), dp(8), dp(12), dp(8));
        SongHolder holder = new SongHolder();
        holder.cover = new ImageView(this);
        holder.cover.setScaleType(ImageView.ScaleType.CENTER_CROP);
        holder.cover.setBackground(rounded(CHIP_BG, dp(6)));
        row.addView(holder.cover, new LinearLayout.LayoutParams(dp(48), dp(48)));
        LinearLayout texts = new LinearLayout(this);
        texts.setOrientation(LinearLayout.VERTICAL);
        texts.setPadding(dp(12), 0, dp(8), 0);
        holder.name = new TextView(this);
        holder.name.setTextSize(16);
        holder.name.setTextColor(TEXT_MAIN);
        holder.name.setSingleLine(true);
        holder.name.setEllipsize(TextUtils.TruncateAt.END);
        texts.addView(holder.name);
        holder.sub = new TextView(this);
        holder.sub.setTextSize(13);
        holder.sub.setTextColor(TEXT_SUB);
        holder.sub.setSingleLine(true);
        holder.sub.setEllipsize(TextUtils.TruncateAt.END);
        texts.addView(holder.sub);
        row.addView(texts, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
        holder.duration = new TextView(this);
        holder.duration.setTextSize(13);
        holder.duration.setTextColor(TEXT_SUB);
        row.addView(holder.duration);
        row.setTag(holder);
        return row;
    }

    private class PlaylistAdapter extends BaseAdapter {
        private final List<LxPlaylist> data;

        PlaylistAdapter(List<LxPlaylist> data) {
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
            PlaylistHolder holder;
            if (convertView == null) {
                convertView = buildPlaylistRow();
                holder = (PlaylistHolder) convertView.getTag();
            } else {
                holder = (PlaylistHolder) convertView.getTag();
            }
            LxPlaylist playlist = data.get(position);
            holder.name.setText(safe(playlist.name));
            StringBuilder sub = new StringBuilder();
            String playCount = countText(playlist.playCount);
            if (!playCount.isEmpty()) sub.append("播放 ").append(playCount);
            String total = countText(playlist.total);
            if (!total.isEmpty()) {
                if (sub.length() > 0) sub.append(" · ");
                sub.append(total).append(" 首");
            }
            if (playlist.desc != null && !playlist.desc.isEmpty()) {
                if (sub.length() > 0) sub.append(" · ");
                sub.append(playlist.desc);
            }
            holder.sub.setText(sub.toString());
            loadCover(holder.cover, playlist.img);
            return convertView;
        }
    }

    private static class PlaylistHolder {
        ImageView cover;
        TextView name;
        TextView sub;
    }

    private View buildPlaylistRow() {
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setPadding(dp(12), dp(8), dp(12), dp(8));
        PlaylistHolder holder = new PlaylistHolder();
        holder.cover = new ImageView(this);
        holder.cover.setScaleType(ImageView.ScaleType.CENTER_CROP);
        holder.cover.setBackground(rounded(CHIP_BG, dp(6)));
        row.addView(holder.cover, new LinearLayout.LayoutParams(dp(56), dp(56)));
        LinearLayout texts = new LinearLayout(this);
        texts.setOrientation(LinearLayout.VERTICAL);
        texts.setPadding(dp(12), 0, 0, 0);
        holder.name = new TextView(this);
        holder.name.setTextSize(16);
        holder.name.setTextColor(TEXT_MAIN);
        holder.name.setSingleLine(true);
        holder.name.setEllipsize(TextUtils.TruncateAt.END);
        texts.addView(holder.name);
        holder.sub = new TextView(this);
        holder.sub.setTextSize(13);
        holder.sub.setTextColor(TEXT_SUB);
        holder.sub.setSingleLine(true);
        holder.sub.setEllipsize(TextUtils.TruncateAt.END);
        texts.addView(holder.sub);
        row.addView(texts, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
        row.setTag(holder);
        return row;
    }

    /** Glide 加载封面（壳子基线 Glide 5.0.7，用法同壳子内 Glide.with(ctx).load(url).into(iv)）。 */
    void loadCover(ImageView imageView, String url) {
        if (!alive() || imageView == null) return;
        if (url == null || url.isEmpty()) {
            Glide.with(getApplicationContext()).clear(imageView);
            imageView.setImageDrawable(new ColorDrawable(CHIP_BG));
            return;
        }
        Glide.with(getApplicationContext())
                .load(url)
                .placeholder(new ColorDrawable(CHIP_BG))
                .error(new ColorDrawable(CHIP_BG))
                .apply(RequestOptions.bitmapTransform(new RoundedCorners(dp(6))))
                .centerCrop()
                .into(imageView);
    }

    // ------------------------------------------------------------------ 小控件

    private LinearLayout pageLayout() {
        LinearLayout page = new LinearLayout(this);
        page.setOrientation(LinearLayout.VERTICAL);
        page.setBackgroundColor(Color.WHITE);
        return page;
    }

    private LinearLayout.LayoutParams weightLp() {
        return new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1);
    }

    private LinearLayout.LayoutParams chipLp() {
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.rightMargin = dp(8);
        return lp;
    }

    private TextView statusView() {
        TextView status = new TextView(this);
        status.setTextSize(13);
        status.setTextColor(TEXT_SUB);
        status.setPadding(dp(12), dp(4), dp(12), dp(4));
        return status;
    }

    private TextView sectionTitle(String text) {
        TextView title = new TextView(this);
        title.setText(text);
        title.setTextSize(17);
        title.setTypeface(Typeface.DEFAULT_BOLD);
        title.setTextColor(PRIMARY_DARK);
        title.setPadding(0, dp(14), 0, dp(4));
        return title;
    }

    private Button primaryButton(String text) {
        Button button = new Button(this);
        button.setText(text);
        button.setTextSize(14);
        button.setTextColor(Color.WHITE);
        button.setBackground(rounded(PRIMARY, dp(18)));
        button.setPadding(dp(16), dp(6), dp(16), dp(6));
        button.setAllCaps(false);
        return button;
    }

    private Button moreButton(View.OnClickListener listener) {
        Button button = new Button(this);
        button.setText("加载更多");
        button.setTextSize(14);
        button.setTextColor(PRIMARY_DARK);
        button.setBackgroundColor(Color.TRANSPARENT);
        button.setVisibility(View.GONE);
        button.setOnClickListener(listener);
        return button;
    }

    private interface ChipListener {
        void onSelected(String code);
    }

    private LinearLayout buildSourceChips(String selected, ChipListener listener) {
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setPadding(dp(12), dp(8), dp(12), dp(2));
        for (int i = 0; i < SOURCES.length; i++) {
            final String code = SOURCES[i];
            TextView chip = chipView(SOURCE_NAMES[i], code);
            chip.setOnClickListener(v -> listener.onSelected(code));
            row.addView(chip, chipLp());
        }
        refreshChips(row, selected);
        return row;
    }

    private TextView chipView(String text, String code) {
        TextView chip = new TextView(this);
        chip.setText(text);
        chip.setTextSize(14);
        chip.setGravity(Gravity.CENTER);
        chip.setPadding(dp(14), dp(6), dp(14), dp(6));
        chip.setTag(code);
        return chip;
    }

    private void refreshChips(LinearLayout row, String selected) {
        if (row == null) return;
        for (int i = 0; i < row.getChildCount(); i++) {
            View child = row.getChildAt(i);
            if (!(child instanceof TextView)) continue;
            boolean isSelected = selected != null && selected.equals(child.getTag());
            TextView chip = (TextView) child;
            chip.setBackground(rounded(isSelected ? PRIMARY : CHIP_BG, dp(16)));
            chip.setTextColor(isSelected ? Color.WHITE : TEXT_MAIN);
        }
    }

    private View divider() {
        View view = new View(this);
        view.setBackgroundColor(DIVIDER);
        view.setLayoutParams(new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 1));
        return view;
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
