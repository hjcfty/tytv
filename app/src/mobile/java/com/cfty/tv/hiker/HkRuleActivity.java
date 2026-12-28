package com.cfty.tv.hiker;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.content.Intent;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Color;
import android.graphics.Outline;
import android.graphics.Typeface;
import android.graphics.drawable.ColorDrawable;
import android.graphics.drawable.GradientDrawable;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.text.Html;
import android.text.TextUtils;
import android.util.LruCache;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.View;
import android.view.ViewGroup;
import android.view.ViewOutlineProvider;
import android.view.Window;
import android.view.inputmethod.EditorInfo;
import android.widget.Button;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.HorizontalScrollView;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ProgressBar;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;
import android.webkit.CookieManager;
import android.webkit.WebResourceRequest;
import android.webkit.WebResourceResponse;
import android.webkit.WebView;
import android.webkit.WebViewClient;

import com.fongmi.android.tv.ui.activity.VideoActivity;
import com.fongmi.android.tv.web.WebHomeInlineVodStore;
import com.google.gson.JsonArray;
import com.google.gson.JsonObject;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.lang.ref.WeakReference;
import java.net.HttpURLConnection;
import java.net.URL;
import java.net.URLDecoder;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * 海阔规则页（第九十一、九十二刀）：规则首页分类、find_rule 渲染、
 * 常用 col_type 版式、二级详情；播放整包选集交主壳 inline 通道、
 * 切集回调现解直链；收藏/历史独立存储。红白/黑色双主题与本地源页
 * 同一套配色，读同一份 ty_app_theme 偏好。规则页不自带搜索框，
 * 只留规则自带的 input 搜索条目（第九十一刀重复搜索框已去掉）。
 */
public class HkRuleActivity extends Activity {

    public static final String EXTRA_TITLE = "hk_rule_title";
    public static final String EXTRA_ITEM_URL = "hk_item_url";
    public static final String EXTRA_ITEM_TITLE = "hk_item_title";
    public static final String EXTRA_ITEM_PIC = "hk_item_pic";
    public static final String EXTRA_SEARCH = "hk_search_keyword";
    public static final String EXTRA_ITEM_JSON = "hk_item_json";

    private static final int RED = 0xFFEC4141;
    private boolean lightTheme = true;
    private int BG = 0xFFF7F7F9;
    private int CARD = 0xFFFFFFFF;
    private int FG = 0xFF222222;
    private int FG2 = 0xFF666666;
    private int FG3 = 0xFF999999;
    private int CHIP_BG = 0xFFF0F0F2;
    private int INPUT_BG = 0xFFFFFFFF;
    private int STROKE = 0xFFE1E1E4;
    private int SELECT_BG = 0xFFFDECEC;

    private enum Kind { HOME, DETAIL, SEARCH, PAGE, JS, ENCODED, PICS }

    private static final class PageState {
        Kind kind;
        String title = "";
        String url = "";
        String code = "";
        String path = "";
        String keyword = "";
        String input = "";
        int page = 1;
        List<HkEngine.Item> items = new ArrayList<>();
        String error = "";
        boolean loaded;
        boolean noMore;
    }

    private HkRuleStore.Rule rule;
    private final List<PageState> stack = new ArrayList<>();
    private final ExecutorService executor = Executors.newCachedThreadPool(r -> {
        Thread thread = new Thread(r, "hk-rule");
        thread.setDaemon(true);
        return thread;
    });
    private int generation;
    private boolean loading;

    private TextView titleText;
    private LinearLayout categoryBox;
    private LinearLayout contentBox;
    private ScrollView contentScroll;
    private ProgressBar progress;
    private Toast currentToast;

    // 首页分类（class/area/sort/year 四组，& 分隔；选中下标）
    private final List<List<String>> categoryNames = new ArrayList<>();
    private final List<List<String>> categoryUrls = new ArrayList<>();
    private final int[] categorySelected = new int[4];

    public static void start(Context context, String ruleTitle) {
        Intent intent = new Intent(context, HkRuleActivity.class);
        intent.putExtra(EXTRA_TITLE, ruleTitle);
        context.startActivity(intent);
    }

    /** 收藏/历史/跨规则搜索结果重进：打开规则并直达该条目。 */
    public static void startItem(Context context, String ruleTitle, String itemTitle,
                                 String itemUrl, String itemPic) {
        Intent intent = new Intent(context, HkRuleActivity.class);
        intent.putExtra(EXTRA_TITLE, ruleTitle);
        intent.putExtra(EXTRA_ITEM_TITLE, itemTitle);
        intent.putExtra(EXTRA_ITEM_URL, itemUrl);
        intent.putExtra(EXTRA_ITEM_PIC, itemPic);
        context.startActivity(intent);
    }

    /** 完整条目 JSON（title/url/pic/desc/colType/extra），跨规则搜索点开不丢字段。 */
    public static String itemJson(HkEngine.Item item) {
        try {
            JSONObject obj = new JSONObject();
            obj.put("title", item.title == null ? "" : item.title);
            obj.put("url", item.url == null ? "" : item.url);
            obj.put("picUrl", item.picUrl == null ? "" : item.picUrl);
            obj.put("desc", item.desc == null ? "" : item.desc);
            obj.put("colType", item.colType == null ? "" : item.colType);
            if (item.extra != null) obj.put("extra", item.extra);
            return obj.toString();
        } catch (Exception e) {
            return "";
        }
    }

    public static void startItem(Context context, String ruleTitle, String itemJson) {
        Intent intent = new Intent(context, HkRuleActivity.class);
        intent.putExtra(EXTRA_TITLE, ruleTitle);
        intent.putExtra(EXTRA_ITEM_JSON, itemJson);
        context.startActivity(intent);
    }

    /** 跨规则搜索：打开规则并直接进该规则的搜索结果页。 */
    public static void startSearch(Context context, String ruleTitle, String keyword) {
        Intent intent = new Intent(context, HkRuleActivity.class);
        intent.putExtra(EXTRA_TITLE, ruleTitle);
        intent.putExtra(EXTRA_SEARCH, keyword);
        context.startActivity(intent);
    }

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        loadTheme();
        applyBarColors();
        registerBackCallback();
        String title = getIntent() == null ? "" : getIntent().getStringExtra(EXTRA_TITLE);
        for (HkRuleStore.Rule candidate : HkRuleStore.loadRules(this)) {
            if (candidate.title.equals(title)) {
                rule = candidate;
                break;
            }
        }
        buildUi();
        if (rule == null) {
            toast("没找到这条小程序，可能已被删除");
            finish();
            return;
        }
        initCategories();
        PageState home = new PageState();
        home.kind = Kind.HOME;
        home.title = rule.title;
        stack.add(home);
        renderChrome();
        Intent intent = getIntent();
        String itemUrl = intent == null ? "" : intent.getStringExtra(EXTRA_ITEM_URL);
        String itemJson = intent == null ? "" : intent.getStringExtra(EXTRA_ITEM_JSON);
        String keyword = intent == null ? "" : intent.getStringExtra(EXTRA_SEARCH);
        boolean direct = (itemJson != null && !itemJson.isEmpty())
                || (itemUrl != null && !itemUrl.isEmpty())
                || (keyword != null && !keyword.isEmpty());
        // 第九十五刀按原版直达：带条目/搜索进页不预加载首页，
        // 否则 loading 守卫吞掉点开、首页回头覆盖详情。返回时再加载首页。
        if (!direct) loadPage(home, false);
        if (itemJson != null && !itemJson.isEmpty()) {
            onItemClick(itemFromJson(itemJson));
        } else if (itemUrl != null && !itemUrl.isEmpty()) {
            HkEngine.Item item = new HkEngine.Item();
            item.title = intent.getStringExtra(EXTRA_ITEM_TITLE);
            item.url = itemUrl;
            item.picUrl = intent.getStringExtra(EXTRA_ITEM_PIC);
            if (item.title == null) item.title = "";
            if (item.picUrl == null) item.picUrl = "";
            onItemClick(item);
        } else if (keyword != null && !keyword.isEmpty()) {
            PageState state = new PageState();
            state.kind = Kind.SEARCH;
            state.title = "搜索：" + keyword;
            state.keyword = keyword;
            pushPage(state);
        }
    }

    @Override
    protected void onDestroy() {
        generation++;
        executor.shutdownNow();
        super.onDestroy();
    }

    private void loadTheme() {
        lightTheme = getSharedPreferences("ty_app_theme", MODE_PRIVATE)
                .getBoolean("light", true);
        if (lightTheme) {
            BG = 0xFFF7F7F9; CARD = 0xFFFFFFFF; FG = 0xFF222222; FG2 = 0xFF666666;
            FG3 = 0xFF999999; CHIP_BG = 0xFFF0F0F2; INPUT_BG = 0xFFFFFFFF;
            STROKE = 0xFFE1E1E4; SELECT_BG = 0xFFFDECEC;
        } else {
            BG = 0xFF23232E; CARD = 0xFF33333F; FG = Color.WHITE; FG2 = 0xFFBBBBBB;
            FG3 = 0xFF999999; CHIP_BG = 0xFF33333F; INPUT_BG = 0xFF23232E;
            STROKE = 0xFF55556A; SELECT_BG = 0xFF4A2E35;
        }
    }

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

    private void registerBackCallback() {
        if (Build.VERSION.SDK_INT < 33) return;
        getOnBackInvokedDispatcher().registerOnBackInvokedCallback(
                android.window.OnBackInvokedDispatcher.PRIORITY_DEFAULT, this::goBack);
    }

    @Override
    public void onBackPressed() {
        goBack();
    }

    @Override
    public boolean onKeyDown(int keyCode, KeyEvent event) {
        if (keyCode == KeyEvent.KEYCODE_BACK) {
            goBack();
            return true;
        }
        return super.onKeyDown(keyCode, event);
    }

    private void goBack() {
        if (stack.size() > 1) {
            generation++;
            loading = false;
            stack.remove(stack.size() - 1);
            renderChrome();
            PageState below = current();
            if (below != null && !below.loaded && below.items.isEmpty()) {
                loadPage(below, false);
            } else {
                renderItems(below);
            }
            contentScroll.scrollTo(0, 0);
        } else {
            finish();
        }
    }

    private PageState current() {
        return stack.isEmpty() ? null : stack.get(stack.size() - 1);
    }

    // ---------- 界面骨架 ----------

    private int dp(int v) {
        return (int) (v * getResources().getDisplayMetrics().density + 0.5f);
    }

    private GradientDrawable rounded(int color, int radiusDp) {
        GradientDrawable d = new GradientDrawable();
        d.setColor(color);
        d.setCornerRadius(dp(radiusDp));
        return d;
    }

    private GradientDrawable cardBg(int radiusDp) {
        GradientDrawable d = rounded(CARD, radiusDp);
        d.setStroke(dp(1), STROKE);
        return d;
    }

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

    private TextView text(String s, float size, int color, boolean bold) {
        TextView t = new TextView(this);
        t.setText(s == null ? "" : s);
        t.setTextSize(size);
        t.setTextColor(color);
        if (bold) t.setTypeface(Typeface.DEFAULT_BOLD);
        return t;
    }

    private Button redButton(String label, View.OnClickListener click) {
        Button b = new Button(this);
        b.setText(label);
        b.setTextColor(Color.WHITE);
        b.setTextSize(15);
        b.setAllCaps(false);
        b.setBackground(rounded(RED, 12));
        b.setStateListAnimator(null);
        b.setMinWidth(0);
        b.setMinimumWidth(0);
        b.setMinHeight(0);
        b.setMinimumHeight(0);
        applyRoundedOutline(b, 12);
        b.setOnClickListener(click);
        return b;
    }

    private void buildUi() {
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setBackgroundColor(BG);
        root.setPadding(dp(16), dp(34), dp(16), dp(14));

        LinearLayout header = new LinearLayout(this);
        header.setOrientation(LinearLayout.HORIZONTAL);
        header.setGravity(Gravity.CENTER_VERTICAL);
        TextView back = text("‹ 返回", 16, FG, false);
        back.setPadding(dp(2), dp(8), dp(12), dp(8));
        back.setOnClickListener(v -> goBack());
        header.addView(back);
        titleText = text("", 19, FG, true);
        titleText.setSingleLine(true);
        titleText.setEllipsize(TextUtils.TruncateAt.END);
        titleText.setGravity(Gravity.CENTER);
        header.addView(titleText,
                new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
        TextView refresh = text("刷新", 15, RED, true);
        refresh.setPadding(dp(12), dp(8), dp(2), dp(8));
        refresh.setOnClickListener(v -> {
            PageState state = current();
            if (state != null && !loading) {
                state.page = 1;
                loadPage(state, false);
            }
        });
        header.addView(refresh);
        root.addView(header);

        categoryBox = new LinearLayout(this);
        categoryBox.setOrientation(LinearLayout.VERTICAL);
        root.addView(categoryBox);

        FrameLayout frame = new FrameLayout(this);
        contentScroll = new ScrollView(this);
        contentBox = new LinearLayout(this);
        contentBox.setOrientation(LinearLayout.VERTICAL);
        contentBox.setPadding(0, dp(8), 0, dp(10));
        contentScroll.addView(contentBox);
        frame.addView(contentScroll, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        progress = new ProgressBar(this);
        progress.setVisibility(View.GONE);
        FrameLayout.LayoutParams progressLp = new FrameLayout.LayoutParams(dp(44), dp(44));
        progressLp.gravity = Gravity.CENTER;
        frame.addView(progress, progressLp);
        root.addView(frame, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1));

        // 第九十三刀：去加载更多按钮，滑动到底自动下一页。
        contentScroll.setOnScrollChangeListener((v, x, y, ox, oy) -> {
            if (loading || y <= oy) return;
            View child = contentScroll.getChildAt(0);
            if (child == null) return;
            int remain = child.getHeight() - (y + contentScroll.getHeight());
            PageState state = current();
            if (remain < dp(600) && state != null && canLoadMore(state)) {
                state.page++;
                loadPage(state, true);
            }
        });

        setContentView(root);
    }

    private void renderChrome() {
        PageState state = current();
        if (state == null || rule == null) return;
        titleText.setText(state.title.isEmpty() ? rule.title : state.title);
        boolean home = state.kind == Kind.HOME;
        categoryBox.setVisibility(home && hasCategories() ? View.VISIBLE : View.GONE);
        if (home) renderCategories();
        updateLoadMore(state);
    }

    private boolean canLoadMore(PageState state) {
        return state != null && state.loaded && !state.noMore && !state.items.isEmpty()
                && state.kind != Kind.PICS
                && (state.kind != Kind.DETAIL || HkEngine.field(rule, "url").contains("fypage"));
    }

    private void updateLoadMore(PageState state) {
        // 滑动自动下一页，无按钮；保留调用点兼容。
    }

    // ---------- 首页分类 ----------

    private void initCategories() {
        String[][] fields = {
                {"class_name", "class_url"}, {"area_name", "area_url"},
                {"sort_name", "sort_url"}, {"year_name", "year_url"}};
        for (String[] pair : fields) {
            List<String> names = HkEngine.splitAmp(HkEngine.field(rule, pair[0]));
            List<String> urls = HkEngine.splitAmp(HkEngine.field(rule, pair[1]));
            if (urls.size() < names.size()) {
                // class_url 缺段时用分类名本身顶替（原版常见写法）。
                List<String> filled = new ArrayList<>(urls);
                while (filled.size() < names.size()) filled.add(names.get(filled.size()));
                urls = filled;
            }
            categoryNames.add(names);
            categoryUrls.add(urls);
        }
    }

    private boolean hasCategories() {
        for (List<String> names : categoryNames) {
            if (names.size() > 1 || (names.size() == 1 && !names.get(0).isEmpty())) return true;
        }
        return false;
    }

    private String categoryValue(int group) {
        List<String> urls = categoryUrls.get(group);
        if (urls.isEmpty()) return "";
        int index = Math.min(categorySelected[group], urls.size() - 1);
        return urls.get(Math.max(0, index));
    }

    private void renderCategories() {
        categoryBox.removeAllViews();
        for (int group = 0; group < categoryNames.size(); group++) {
            List<String> names = categoryNames.get(group);
            if (names.isEmpty() || (names.size() == 1 && names.get(0).isEmpty())) continue;
            final int groupIndex = group;
            LinearLayout row = new LinearLayout(this);
            row.setOrientation(LinearLayout.HORIZONTAL);
            row.setPadding(0, dp(6), 0, 0);
            for (int i = 0; i < names.size(); i++) {
                final int index = i;
                boolean selected = categorySelected[group] == i;
                TextView chip = text(names.get(i), 14, selected ? Color.WHITE : FG, selected);
                chip.setSingleLine(true);
                chip.setBackground(rounded(selected ? RED : CHIP_BG, 16));
                applyRoundedOutline(chip, 16);
                chip.setPadding(dp(14), dp(7), dp(14), dp(7));
                chip.setOnClickListener(v -> {
                    if (loading || categorySelected[groupIndex] == index) return;
                    categorySelected[groupIndex] = index;
                    renderCategories();
                    PageState home = current();
                    if (home != null && home.kind == Kind.HOME) {
                        home.page = 1;
                        loadPage(home, false);
                    }
                });
                LinearLayout.LayoutParams chipLp = new LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
                chipLp.rightMargin = dp(8);
                row.addView(chip, chipLp);
            }
            HorizontalScrollView scroll = new HorizontalScrollView(this);
            scroll.setHorizontalScrollBarEnabled(false);
            scroll.addView(row);
            categoryBox.addView(scroll);
        }
    }

    // ---------- 加载 ----------

    private void loadPage(PageState state, boolean append) {
        if (rule == null) return;
        loading = true;
        progress.setVisibility(View.VISIBLE);
        updateLoadMore(state);
        if (!append) {
            state.noMore = false;
            contentBox.removeAllViews();
            TextView loadingText = text("正在加载…", 15, FG2, false);
            loadingText.setGravity(Gravity.CENTER);
            loadingText.setPadding(dp(8), dp(36), dp(8), dp(36));
            contentBox.addView(loadingText);
        }
        final int gen = ++generation;
        final HkRuleStore.Rule ruleRef = rule;
        executor.execute(() -> {
            HkEngine.Result result;
            try {
                result = execute(state, ruleRef);
            } catch (Throwable e) {
                result = new HkEngine.Result();
                result.error = e.getMessage() == null ? e.toString() : e.getMessage();
            }
            final HkEngine.Result finalResult = result;
            runOnUiThread(() -> {
                if (gen != generation || isDestroyed() || isFinishing()) return;
                loading = false;
                progress.setVisibility(View.GONE);
                for (String message : finalResult.toasts) {
                    if (!message.trim().isEmpty()) toastShort(message.trim());
                }
                if (finalResult.refresh && !append
                        && (state.kind == Kind.ENCODED || state.kind == Kind.JS)
                        && stack.size() > 1 && current() == state) {
                    // 分类按钮等动作只 putVar 后 refreshPage：退回原页并重载，
                    // 不能重载动作本身（会自循环）。渲染期 refreshPage 忽略。
                    stack.remove(stack.size() - 1);
                    PageState below = current();
                    renderChrome();
                    if (below != null) {
                        below.page = 1;
                        loadPage(below, false);
                    }
                    return;
                }
                if (!finalResult.lazyValue.isEmpty() && finalResult.items.isEmpty()) {
                    // 二级页执行直接返回直链/图片集：退回上一页并处理返回值。
                    if (stack.size() > 1 && current() == state) {
                        stack.remove(stack.size() - 1);
                        renderChrome();
                        renderItems(current());
                    }
                    handleLazy(finalResult.lazyValue, state.title);
                    return;
                }
                if (append) {
                    // 规则不认 MY_PAGE 时下一页会原样重复：全重复视为没有更多。
                    java.util.Set<String> seen = new java.util.HashSet<>();
                    for (HkEngine.Item old : state.items) {
                        seen.add(old.title + "\n" + old.url);
                    }
                    List<HkEngine.Item> fresh = new ArrayList<>();
                    for (HkEngine.Item item : finalResult.items) {
                        if (seen.add(item.title + "\n" + item.url)) fresh.add(item);
                    }
                    if (fresh.isEmpty()) {
                        state.page = Math.max(1, state.page - 1);
                        state.noMore = true;
                        if (!finalResult.error.isEmpty()) {
                            toastShort("加载更多失败：" + finalResult.error);
                        }
                    } else {
                        state.items.addAll(fresh);
                    }
                } else {
                    state.items = finalResult.items;
                    state.error = finalResult.error;
                    state.loaded = true;
                }
                renderChrome();
                renderItems(state);
                if (!append) contentScroll.scrollTo(0, 0);
            });
        });
    }

    private HkEngine.Result execute(PageState state, HkRuleStore.Rule ruleRef) {
        switch (state.kind) {
            case HOME: {
                String url = HkEngine.buildPageUrl(HkEngine.field(ruleRef, "url"),
                        categoryValue(0), categoryValue(1), categoryValue(2),
                        categoryValue(3), state.page, null);
                if (url.isEmpty()) url = "hiker://empty";
                return HkEngine.home(this, ruleRef, url, state.page);
            }
            case DETAIL:
                return HkEngine.detail(this, ruleRef, state.url, state.page);
            case SEARCH:
                return HkEngine.search(this, ruleRef, state.keyword, state.page);
            case PAGE:
                return HkEngine.page(this, ruleRef, state.path, state.page, state.input);
            case JS:
                return HkEngine.js(this, ruleRef, state.code, state.url, state.page, state.input);
            case ENCODED:
                return HkEngine.encoded(this, ruleRef, state.url, state.page, state.input);
            case PICS:
            default: {
                HkEngine.Result result = new HkEngine.Result();
                result.items.addAll(state.items);
                return result;
            }
        }
    }

    private void pushPage(PageState state) {
        stack.add(state);
        renderChrome();
        loadPage(state, false);
    }

    // ---------- 条目渲染 ----------

    private void renderItems(PageState state) {
        contentBox.removeAllViews();
        if (state == null) return;
        if (state.items.isEmpty()) {
            LinearLayout card = new LinearLayout(this);
            card.setOrientation(LinearLayout.VERTICAL);
            card.setBackground(cardBg(14));
            applyRoundedOutline(card, 14);
            card.setPadding(dp(18), dp(22), dp(18), dp(22));
            String message = state.error.isEmpty()
                    ? "这一页没有内容" : "加载失败\n\n" + state.error;
            TextView body = text(message, 15, FG2, false);
            body.setGravity(Gravity.CENTER);
            card.addView(body);
            Button retry = redButton("重试", v -> {
                state.page = 1;
                loadPage(state, false);
            });
            LinearLayout.LayoutParams retryLp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, dp(46));
            retryLp.topMargin = dp(16);
            card.addView(retry, retryLp);
            contentBox.addView(card);
            updateLoadMore(state);
            return;
        }
        List<HkEngine.Item> items = state.items;
        int i = 0;
        while (i < items.size()) {
            HkEngine.Item item = items.get(i);
            String col = item.colType == null ? "" : item.colType;
            if ("scroll_button".equals(col)) {
                List<HkEngine.Item> group = new ArrayList<>();
                while (i < items.size() && "scroll_button".equals(items.get(i).colType)) {
                    group.add(items.get(i));
                    i++;
                }
                contentBox.addView(scrollButtonRow(group));
                continue;
            }
            int denominator = denominator(col);
            if (denominator > 1) {
                List<HkEngine.Item> rowItems = new ArrayList<>();
                while (i < items.size() && rowItems.size() < denominator
                        && denominator(items.get(i).colType) == denominator
                        && !"scroll_button".equals(items.get(i).colType)) {
                    rowItems.add(items.get(i));
                    i++;
                }
                contentBox.addView(gridRow(rowItems, denominator));
                continue;
            }
            contentBox.addView(fullWidthCell(item));
            i++;
        }
        updateLoadMore(state);
    }

    private int denominator(String colType) {
        if (colType == null) return 1;
        if (colType.endsWith("_2") || colType.contains("_2_")) return 2;
        if (colType.endsWith("_3") || colType.contains("_3_")) return 3;
        if (colType.endsWith("_4") || colType.contains("_4_")) return 4;
        if (colType.endsWith("_5") || colType.contains("_5_")) return 5;
        return 1;
    }

    private View scrollButtonRow(List<HkEngine.Item> group) {
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setPadding(0, dp(4), 0, dp(4));
        for (HkEngine.Item item : group) {
            boolean selected = item.extraBool("selected");
            TextView chip = text(clean(item.title), 14, selected ? Color.WHITE : FG, selected);
            chip.setSingleLine(true);
            chip.setBackground(rounded(selected ? RED : CHIP_BG, 16));
            applyRoundedOutline(chip, 16);
            chip.setPadding(dp(14), dp(7), dp(14), dp(7));
            chip.setOnClickListener(v -> onItemClick(item));
            LinearLayout.LayoutParams chipLp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            chipLp.rightMargin = dp(8);
            row.addView(chip, chipLp);
        }
        HorizontalScrollView scroll = new HorizontalScrollView(this);
        scroll.setHorizontalScrollBarEnabled(false);
        scroll.addView(row);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.bottomMargin = dp(6);
        scroll.setLayoutParams(lp);
        return scroll;
    }

    private View gridRow(List<HkEngine.Item> rowItems, int denominator) {
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        for (int i = 0; i < denominator; i++) {
            LinearLayout.LayoutParams cellLp = new LinearLayout.LayoutParams(
                    0, ViewGroup.LayoutParams.WRAP_CONTENT, 1);
            if (i > 0) cellLp.leftMargin = dp(10);
            if (i < rowItems.size()) {
                row.addView(gridCell(rowItems.get(i), denominator), cellLp);
            } else {
                row.addView(new View(this), cellLp);
            }
        }
        LinearLayout.LayoutParams rowLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        rowLp.bottomMargin = dp(12);
        row.setLayoutParams(rowLp);
        return row;
    }

    private View gridCell(HkEngine.Item item, int denominator) {
        String col = item.colType == null ? "" : item.colType;
        if (col.startsWith("text_") || col.startsWith("flex_button")
                || col.startsWith("button")) {
            boolean selected = item.extraBool("selected");
            TextView cell = text(clean(item.title), 14, selected ? Color.WHITE : FG, selected);
            cell.setGravity(Gravity.CENTER);
            cell.setSingleLine(true);
            cell.setEllipsize(TextUtils.TruncateAt.END);
            cell.setBackground(selected ? rounded(RED, 12) : cardBg(12));
            applyRoundedOutline(cell, 12);
            cell.setPadding(dp(6), dp(12), dp(6), dp(12));
            cell.setOnClickListener(v -> onItemClick(item));
            cell.setOnLongClickListener(v -> {
                showUrlDialog(item);
                return true;
            });
            return cell;
        }
        LinearLayout cell = new LinearLayout(this);
        cell.setOrientation(LinearLayout.VERTICAL);
        cell.setBackground(cardBg(12));
        applyRoundedOutline(cell, 12);
        ImageView image = new ImageView(this);
        image.setScaleType(ImageView.ScaleType.CENTER_CROP);
        image.setBackgroundColor(CHIP_BG);
        int imageHeight = denominator == 2 ? 108 : 128;
        cell.addView(image, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(imageHeight)));
        loadImage(image, item.picUrl);
        TextView title = text(clean(item.title), 14, FG, false);
        title.setMaxLines(2);
        title.setEllipsize(TextUtils.TruncateAt.END);
        title.setPadding(dp(8), dp(7), dp(8), 0);
        cell.addView(title);
        String desc = clean(item.desc);
        if (!desc.isEmpty()) {
            TextView descText = text(desc, 12, FG3, false);
            descText.setSingleLine(true);
            descText.setEllipsize(TextUtils.TruncateAt.END);
            descText.setPadding(dp(8), dp(2), dp(8), dp(8));
            cell.addView(descText);
        } else {
            title.setPadding(dp(8), dp(7), dp(8), dp(8));
        }
        cell.setOnClickListener(v -> onItemClick(item));
        cell.setOnLongClickListener(v -> {
            showUrlDialog(item);
            return true;
        });
        return cell;
    }

    private View fullWidthCell(HkEngine.Item item) {
        String col = item.colType == null ? "" : item.colType;
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.bottomMargin = dp(10);
        View cell;
        switch (col) {
            case "line": {
                View line = new View(this);
                line.setBackgroundColor(STROKE);
                lp.height = dp(1);
                lp.topMargin = dp(4);
                lp.bottomMargin = dp(14);
                cell = line;
                break;
            }
            case "line_blank":
            case "blank_block": {
                View blank = new View(this);
                lp.height = dp(14);
                lp.bottomMargin = dp(4);
                cell = blank;
                break;
            }
            case "input":
                cell = inputCell(item);
                break;
            case "rich_text":
            case "long_text": {
                TextView body = text(clean(item.title), 15, FG, false);
                body.setLineSpacing(dp(4), 1f);
                body.setPadding(dp(4), dp(6), dp(4), dp(6));
                cell = body;
                break;
            }
            case "text_center_1": {
                boolean selected = item.extraBool("selected");
                TextView body = text(clean(item.title), 16, selected ? RED : FG, true);
                body.setGravity(Gravity.CENTER);
                body.setPadding(dp(10), dp(12), dp(10), dp(12));
                if (!item.url.isEmpty() && !"hiker://empty".equals(item.url)) {
                    body.setBackground(cardBg(12));
                    applyRoundedOutline(body, 12);
                    body.setOnClickListener(v -> onItemClick(item));
                }
                cell = body;
                break;
            }
            case "avatar":
            case "icon_1":
            case "text_icon": {
                LinearLayout row = horizontalCard(item, dp(46), true);
                cell = row;
                break;
            }
            case "movie_1_vertical_pic":
            case "movie_1_vertical_pic_blur":
            case "card_pic_1":
            case "pic_1": {
                LinearLayout box = new LinearLayout(this);
                box.setOrientation(LinearLayout.VERTICAL);
                box.setBackground(cardBg(14));
                applyRoundedOutline(box, 14);
                ImageView image = new ImageView(this);
                image.setScaleType(ImageView.ScaleType.CENTER_CROP);
                image.setBackgroundColor(CHIP_BG);
                box.addView(image, new LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT, dp(190)));
                loadImage(image, item.picUrl);
                if (!clean(item.title).isEmpty()) {
                    TextView title = text(clean(item.title), 16, FG, true);
                    title.setPadding(dp(14), dp(10), dp(14), dp(2));
                    box.addView(title);
                }
                String desc = clean(item.desc);
                if (!desc.isEmpty()) {
                    TextView descText = text(desc, 13, FG2, false);
                    descText.setMaxLines(3);
                    descText.setEllipsize(TextUtils.TruncateAt.END);
                    descText.setPadding(dp(14), dp(2), dp(14), dp(12));
                    box.addView(descText);
                }
                box.setOnClickListener(v -> onItemClick(item));
                box.setOnLongClickListener(v -> {
                    showUrlDialog(item);
                    return true;
                });
                cell = box;
                break;
            }
            default: {
                // movie_1 / text_1 / 未知版式：有图横卡、无图文本行，绝不空白。
                if (!item.picUrl.isEmpty() && !col.startsWith("text_")) {
                    cell = horizontalCard(item, dp(118), false);
                } else {
                    boolean selected = item.extraBool("selected");
                    LinearLayout box = new LinearLayout(this);
                    box.setOrientation(LinearLayout.VERTICAL);
                    box.setBackground(selected ? rounded(SELECT_BG, 12) : cardBg(12));
                    applyRoundedOutline(box, 12);
                    box.setPadding(dp(14), dp(12), dp(14), dp(12));
                    TextView title = text(clean(item.title), 15,
                            selected ? RED : FG, selected);
                    box.addView(title);
                    String desc = clean(item.desc);
                    if (!desc.isEmpty()) {
                        TextView descText = text(desc, 13, FG2, false);
                        descText.setPadding(0, dp(3), 0, 0);
                        box.addView(descText);
                    }
                    box.setOnClickListener(v -> onItemClick(item));
                    box.setOnLongClickListener(v -> {
                        showUrlDialog(item);
                        return true;
                    });
                    cell = box;
                }
                break;
            }
        }
        cell.setLayoutParams(lp);
        return cell;
    }

    private LinearLayout horizontalCard(HkEngine.Item item, int imageWidth, boolean round) {
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setBackground(cardBg(14));
        applyRoundedOutline(row, 14);
        row.setPadding(dp(10), dp(10), dp(12), dp(10));
        ImageView image = new ImageView(this);
        image.setScaleType(ImageView.ScaleType.CENTER_CROP);
        image.setBackgroundColor(CHIP_BG);
        if (round) {
            image.setOutlineProvider(new ViewOutlineProvider() {
                @Override public void getOutline(View v, Outline outline) {
                    outline.setOval(0, 0, v.getWidth(), v.getHeight());
                }
            });
            image.setClipToOutline(true);
        } else {
            applyRoundedOutline(image, 10);
        }
        int imageHeight = round ? imageWidth : dp(76);
        row.addView(image, new LinearLayout.LayoutParams(imageWidth, imageHeight));
        loadImage(image, item.picUrl);
        LinearLayout info = new LinearLayout(this);
        info.setOrientation(LinearLayout.VERTICAL);
        info.setPadding(dp(12), 0, 0, 0);
        TextView title = text(clean(item.title), 16, FG, true);
        title.setMaxLines(2);
        title.setEllipsize(TextUtils.TruncateAt.END);
        info.addView(title);
        String desc = clean(item.desc);
        if (!desc.isEmpty()) {
            TextView descText = text(desc, 13, FG2, false);
            descText.setMaxLines(2);
            descText.setEllipsize(TextUtils.TruncateAt.END);
            descText.setPadding(0, dp(4), 0, 0);
            info.addView(descText);
        }
        row.addView(info, new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
        row.setOnClickListener(v -> onItemClick(item));
        row.setOnLongClickListener(v -> {
            showUrlDialog(item);
            return true;
        });
        return row;
    }

    private View inputCell(HkEngine.Item item) {
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        EditText edit = new EditText(this);
        String hint = clean(item.desc);
        if (hint.isEmpty()) hint = clean(item.title);
        edit.setHint(hint.isEmpty() ? "输入" : hint);
        edit.setHintTextColor(FG3);
        edit.setTextColor(FG);
        edit.setTextSize(15);
        edit.setSingleLine(true);
        GradientDrawable inputBg = rounded(INPUT_BG, 12);
        inputBg.setStroke(dp(1), STROKE);
        edit.setBackground(inputBg);
        applyRoundedOutline(edit, 12);
        edit.setPadding(dp(14), dp(10), dp(14), dp(10));
        edit.setImeOptions(EditorInfo.IME_ACTION_SEARCH);
        row.addView(edit, new LinearLayout.LayoutParams(0, dp(48), 1));
        Button submit = redButton("确定", v -> submitInput(item, edit.getText().toString().trim()));
        LinearLayout.LayoutParams submitLp = new LinearLayout.LayoutParams(dp(76), dp(48));
        submitLp.leftMargin = dp(10);
        row.addView(submit, submitLp);
        edit.setOnEditorActionListener((v, actionId, event) -> {
            submitInput(item, edit.getText().toString().trim());
            return true;
        });
        return row;
    }

    private void submitInput(HkEngine.Item item, String value) {
        if (value.isEmpty()) {
            toastShort("先输入内容");
            return;
        }
        String url = item.url == null ? "" : item.url.trim();
        if (url.startsWith("hiker://search")) {
            HkEngine.Item copy = new HkEngine.Item();
            copy.title = value;
            copy.url = url;
            onItemClick(copy, value);
            return;
        }
        if (url.isEmpty()) {
            PageState state = new PageState();
            state.kind = Kind.SEARCH;
            state.title = "搜索：" + value;
            state.keyword = value;
            pushPage(state);
            return;
        }
        HkEngine.Item copy = new HkEngine.Item();
        copy.title = value;
        copy.url = url.replace("**", value);
        copy.colType = item.colType;
        copy.extra = item.extra;
        onItemClick(copy, value);
    }

    /** 标题/描述清洗：去海阔标记与 HTML 标签，保留换行。 */
    private String clean(String value) {
        if (value == null) return "";
        String text = value.replace("““””", "").replace("““", "").replace("””", "");
        text = text.replaceAll("(?i)<br\\s*/?>", "\n");
        text = text.replaceAll("(?i)</?(middle|small|big|strong|b|i|u|font[^>]*)>", "");
        if (text.contains("<")) {
            try {
                text = Html.fromHtml(text).toString();
            } catch (Exception ignored) {
            }
        }
        return text.trim();
    }

    // ---------- 点击与二级页 ----------

    private HkEngine.Item itemFromJson(String json) {
        HkEngine.Item item = new HkEngine.Item();
        try {
            JSONObject obj = new JSONObject(json);
            item.title = obj.optString("title", "");
            item.url = obj.optString("url", "");
            item.picUrl = obj.optString("picUrl", "");
            item.desc = obj.optString("desc", "");
            item.colType = obj.optString("colType", "");
            item.extra = obj.optJSONObject("extra");
        } catch (Exception ignored) {
        }
        return item;
    }

    /** 分类/导航标签：非详情页的 text 版式且集名形态不对，点击换列表不播放。 */
    private boolean isNavigationChip(HkEngine.Item item) {
        PageState here = current();
        return item.colType != null && item.colType.startsWith("text_")
                && (here == null || here.kind != Kind.DETAIL)
                && !isEpisodeTitle(clean(item.title))
                && !(item.extra != null && item.extra.optBoolean("isVideo", false));
    }

    private void onItemClick(HkEngine.Item item) {
        onItemClick(item, "");
    }

    private void onItemClick(HkEngine.Item item, String inputValue) {
        if (loading) return;
        String url = item.url == null ? "" : item.url.trim();
        String title = clean(item.title);
        if (url.isEmpty() || "hiker://empty".equals(url)) return;
        if (url.startsWith("toast://")) {
            toastShort(decode(url.substring("toast://".length())));
            return;
        }
        if (url.startsWith("copy://")) {
            copyText(decode(url.substring("copy://".length())));
            toastShort("已复制");
            return;
        }
        if (url.startsWith("pics://")) {
            pushPics(url.substring("pics://".length()), title);
            return;
        }
        // 第九十五刀：分类标签优先导航（encoded/js/hiker 分支换列表），
        // 不因 url 带 @lazyRule= 就当选集进播放详情。
        if (isPlayable(item, url) && !isNavigationChip(item)) {
            playItem(item);
            return;
        }
        if (HkEngine.isEncoded(url)) {
            PageState state = new PageState();
            state.kind = Kind.ENCODED;
            state.title = title.isEmpty() ? rule.title : title;
            state.url = url;
            state.input = inputValue;
            pushPage(state);
            return;
        }
        if (HkEngine.isJsRule(url)) {
            PageState state = new PageState();
            state.kind = Kind.JS;
            state.title = title.isEmpty() ? rule.title : title;
            state.code = url;
            state.url = "hiker://empty";
            state.input = inputValue;
            pushPage(state);
            return;
        }
        if (url.startsWith("hiker://page/")) {
            String path = decode(url.substring("hiker://page/".length()).split("\\?")[0]);
            PageState state = new PageState();
            state.kind = Kind.PAGE;
            state.title = title.isEmpty() ? path : title;
            state.path = path;
            state.input = inputValue;
            pushPage(state);
            return;
        }
        if (url.startsWith("hiker://search")) {
            // 第九十四刀按原版分流：rule= 直进该规则结果页不可切换；
            // 无 rule 才跨规则（本页内预填关键词进搜索页）；
            // group 预选分组、simple=false 自动开始，均在此收口。
            Uri uri = Uri.parse(url);
            String keyword = inputValue;
            if (keyword.isEmpty()) {
                keyword = uri.getQueryParameter("s");
                if (keyword == null) keyword = uri.getQueryParameter("kw");
                if (keyword == null) keyword = uri.getQueryParameter("keyword");
                if (keyword == null || keyword.contains("**")) keyword = title;
                keyword = decode(keyword);
            }
            String targetRule = uri.getQueryParameter("rule");
            if (targetRule != null && !targetRule.trim().isEmpty()
                    && !decode(targetRule).equals(rule.title)) {
                startSearch(this, decode(targetRule), keyword);
                return;
            }
            PageState state = new PageState();
            state.kind = Kind.SEARCH;
            state.title = "搜索：" + keyword;
            state.keyword = keyword;
            pushPage(state);
            return;
        }
        if (url.startsWith("hiker://")) {
            toast("这个海阔内部地址本刀还不支持：" + url);
            return;
        }
        if (url.startsWith("http://") || url.startsWith("https://")) {
            if (HkEngine.looksLikeVideo(url)) {
                showPlayDialog(title, singleList(url));
                return;
            }
            boolean hasDetail = !HkEngine.field(rule, "detail_find_rule").isEmpty();
            PageState here = current();
            boolean episodeButton = item.colType != null && item.colType.startsWith("text_")
                    && here != null && here.kind == Kind.DETAIL;
            if (hasDetail && !episodeButton) {
                HkLibraryStore.addHistory(this, rule.title, title, url, item.picUrl, clean(item.desc));
                PageState state = new PageState();
                state.kind = Kind.DETAIL;
                state.title = title.isEmpty() ? rule.title : title;
                state.url = url;
                pushPage(state);
                return;
            }
            showPlayDialog(title, singleList(url));
            return;
        }
        openExternal(url);
    }

    private List<String> singleList(String url) {
        List<String> list = new ArrayList<>();
        list.add(url);
        return list;
    }

    private void pushPics(String body, String title) {
        PageState state = new PageState();
        state.kind = Kind.PICS;
        state.title = title.isEmpty() ? "图片" : title;
        state.loaded = true;
        for (String part : body.split("&&")) {
            String pic = part.trim();
            if (pic.isEmpty()) continue;
            HkEngine.Item item = new HkEngine.Item();
            item.title = "";
            item.picUrl = pic;
            item.url = pic;
            item.colType = "movie_2";
            state.items.add(item);
        }
        stack.add(state);
        renderChrome();
        renderItems(state);
        contentScroll.scrollTo(0, 0);
    }

    /** lazy 返回值处理：{urls:[…]} / 直链 / pics:// / toast:// / 编码函数。 */
    private void handleLazy(String value, String title) {
        String text = value == null ? "" : value.trim();
        if (text.isEmpty()) return;
        if (text.startsWith("{")) {
            try {
                JSONObject obj = new JSONObject(text);
                List<String> urls = new ArrayList<>();
                JSONArray array = obj.optJSONArray("urls");
                if (array != null) {
                    for (int i = 0; i < array.length(); i++) {
                        String u = array.optString(i, "").trim();
                        if (!u.isEmpty()) urls.add(u);
                    }
                }
                String single = obj.optString("url", "").trim();
                if (!single.isEmpty()) urls.add(single);
                if (!urls.isEmpty()) {
                    playUrls(title, urls, lazyHeaders(obj));
                    return;
                }
            } catch (Exception ignored) {
            }
        }
        if (text.startsWith("pics://")) {
            pushPics(text.substring("pics://".length()), title);
            return;
        }
        if (text.startsWith("toast://")) {
            toastShort(decode(text.substring("toast://".length())));
            return;
        }
        if (HkEngine.isEncoded(text) || HkEngine.isJsRule(text)
                || text.startsWith("hiker://page/")) {
            HkEngine.Item item = new HkEngine.Item();
            item.title = title;
            item.url = text;
            onItemClick(item);
            return;
        }
        if (text.startsWith("video://") || text.startsWith("http://")
                || text.startsWith("https://")) {
            playUrls(title, singleList(text), null);
            return;
        }
        showTextDialog(title.isEmpty() ? rule.title : title, text);
    }

    private void showPlayDialog(String title, List<String> urls) {
        StringBuilder body = new StringBuilder();
        body.append("已取到链接（非视频直链，先给链接）：\n");
        for (String url : urls) body.append("\n").append(url);
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        final AlertDialog[] holder = new AlertDialog[1];
        Button copy = redButton("复制链接", v -> {
            copyText(urls.get(0));
            toastShort("已复制");
            if (holder[0] != null) holder[0].dismiss();
        });
        row.addView(copy, new LinearLayout.LayoutParams(0, dp(48), 1));
        Button open = redButton("外部打开", v -> {
            if (holder[0] != null) holder[0].dismiss();
            openExternal(urls.get(0));
        });
        LinearLayout.LayoutParams openLp = new LinearLayout.LayoutParams(0, dp(48), 1);
        openLp.leftMargin = dp(10);
        row.addView(open, openLp);
        holder[0] = showBox(title == null || title.isEmpty() ? rule.title : title,
                text(body.toString(), 14, FG, false), row);
    }

    private void showUrlDialog(HkEngine.Item item) {
        String body = "标题：" + clean(item.title)
                + "\n版式：" + item.colType
                + "\n地址：" + item.url
                + (item.picUrl.isEmpty() ? "" : "\n图片：" + item.picUrl);
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        final AlertDialog[] holder = new AlertDialog[1];
        boolean fav = HkLibraryStore.isFavorite(this, rule.title, item.url);
        Button favBtn = redButton(fav ? "取消收藏" : "收藏", v -> {
            boolean now = HkLibraryStore.toggleFavorite(this, rule.title, clean(item.title),
                    item.url, item.picUrl, clean(item.desc));
            toastShort(now ? "已收藏" : "已取消收藏");
            if (holder[0] != null) holder[0].dismiss();
        });
        row.addView(favBtn, new LinearLayout.LayoutParams(0, dp(48), 1));
        Button ok = redButton("知道了", v -> {
            if (holder[0] != null) holder[0].dismiss();
        });
        LinearLayout.LayoutParams okLp = new LinearLayout.LayoutParams(0, dp(48), 1);
        okLp.leftMargin = dp(10);
        row.addView(ok, okLp);
        holder[0] = showBox(rule.title, text(body, 14, FG, false), row);
    }

    // ---------- 播放对接主壳（第九十二刀） ----------

    /** 可直接播放的条目：lazy 编码函数、视频直链、详情页选集按钮。 */
    private boolean isPlayable(HkEngine.Item item, String url) {
        if (url == null || url.isEmpty()) return false;
        if (url.contains("@tylazy=") || url.contains("@lazyRule=")) return true;
        if (url.startsWith("video://")) return true;
        if (url.matches("(?i).*\\.(jpg|jpeg|png|gif|webp|bmp)(\\?.*)?$")) return false;
        if ((url.startsWith("http://") || url.startsWith("https://"))
                && HkEngine.looksLikeVideo(url)) return true;
        PageState here = current();
        return (url.startsWith("http://") || url.startsWith("https://"))
                && item.colType != null && item.colType.startsWith("text_")
                && here != null && here.kind == Kind.DETAIL;
    }

    /** 点选集整包交主壳：同页可播条目作选集，切集回调现解直链。 */
    private void playItem(HkEngine.Item clicked) {
        PageState here = current();
        List<HkEngine.Item> episodes = new ArrayList<>();
        // 第九十三刀：选集只拉本集。仅当点的是集名型按钮（第X集/纯数字/EP/线路）
        // 且同版式连续成组时才整包选集；点的是片名（熊猫单集）只播本集，
        // 不把整页推荐/图片/外链拉成选集。
        if (here != null) {
            // 第九十五刀按原版：只取被点条目所在连续段、cls 精确相等
            // （playlist1/playlist2 两组不合并），遇不符合即断，不全页扫描；
            // t0 丢标题条目，集号去重排序只作保险。
            String cls = clicked.extra == null ? "" : clicked.extra.optString("cls", "");
            boolean grouped = !cls.isEmpty();
            boolean episodeLike = isEpisodeTitle(clean(clicked.title))
                    || (clicked.extra != null && clicked.extra.optBoolean("isVideo", false));
            int at = here.items.indexOf(clicked);
            if (at >= 0 && (grouped || episodeLike)) {
                int from = at;
                while (from > 0 && isSegmentItem(here.items.get(from - 1), clicked, cls)) from--;
                int to = at;
                while (to + 1 < here.items.size()
                        && isSegmentItem(here.items.get(to + 1), clicked, cls)) to++;
                java.util.Set<String> seenEp = new java.util.HashSet<>();
                java.util.Set<Integer> seenNo = new java.util.HashSet<>();
                for (int i = from; i <= to; i++) {
                    HkEngine.Item item = here.items.get(i);
                    if (!chapterFilter(item) && item != clicked) continue;
                    if (item != clicked && isTitleEntry(item, here)) continue;
                    String key = normalizeEpUrl(item.url);
                    int no = episodeNumber(clean(item.title));
                    if (!seenEp.add(key)) continue;
                    if (no > 0 && !seenNo.add(no) && item != clicked) continue;
                    episodes.add(item);
                }
                boolean allNumbered = episodes.size() > 1;
                for (HkEngine.Item item : episodes) {
                    if (episodeNumber(clean(item.title)) <= 0) allNumbered = false;
                }
                if (allNumbered) {
                    episodes.sort(java.util.Comparator.comparingInt(
                            item -> episodeNumber(clean(item.title))));
                }
            }
        }
        if (!episodes.contains(clicked) || episodes.size() < 2) {
            episodes.clear();
            episodes.add(clicked);
        }
        String vodName = here != null && here.kind != Kind.HOME && !here.title.isEmpty()
                ? here.title : clean(clicked.title);
        if (vodName.isEmpty()) vodName = rule.title;
        String pic = clicked.picUrl == null ? "" : clicked.picUrl;
        JsonArray array = new JsonArray();
        for (int i = 0; i < episodes.size(); i++) {
            HkEngine.Item item = episodes.get(i);
            if (pic.isEmpty() && item.picUrl != null) pic = item.picUrl;
            JsonObject ep = new JsonObject();
            String name = clean(item.title);
            ep.addProperty("name", name.isEmpty() ? "第" + (i + 1) + "集" : name);
            ep.addProperty("pageUrl", item.url.trim());
            ep.addProperty("resolve", true);
            ep.addProperty("hkTitle", clean(item.title));
            if (item.extra != null) ep.addProperty("hkExtra", item.extra.toString());
            array.add(ep);
        }
        JsonObject payload = inlinePayload(vodName, pic, array);
        String clickedName = clean(clicked.title);
        if (clickedName.isEmpty()) clickedName = "第" + (episodes.indexOf(clicked) + 1) + "集";
        HkLibraryStore.addHistory(this, rule.title, vodName, clicked.url,
                clicked.picUrl, clean(clicked.desc));
        startInline(payload, vodName, pic, clickedName, clicked.url.trim(), true);
    }

    private boolean isEpisodeTitle(String title) {
        String t = title == null ? "" : title.trim();
        return t.matches("(?i)(第\\s*\\d+\\s*[集话期回]|\\d{1,4}|ep\\s*\\d+|线路\\s*\\d+|\\d+\\s*集)");
    }

    private boolean isEpisodeItem(HkEngine.Item item, HkEngine.Item clicked) {
        String url = item.url == null ? "" : item.url.trim();
        if (!isPlayable(item, url)) return false;
        if (item.picUrl != null && !item.picUrl.trim().isEmpty()
                && item.colType != null && item.colType.startsWith("movie_")) return false;
        String col = item.colType == null ? "" : item.colType;
        String clickedCol = clicked.colType == null ? "" : clicked.colType;
        if (!col.equals(clickedCol)) return false;
        return isEpisodeTitle(clean(item.title))
                || url.contains("@tylazy=") || url.contains("@lazyRule=");
    }

    private boolean isSegmentItem(HkEngine.Item item, HkEngine.Item clicked, String cls) {
        if (!chapterFilter(item)) return false;
        if (!cls.isEmpty()) {
            String itemCls = item.extra == null ? "" : item.extra.optString("cls", "");
            return cls.equals(itemCls);
        }
        return isEpisodeItem(item, clicked);
    }

    /** t0：与当前页地址相同、text 版式的标题入口条目丢弃。 */
    private boolean isTitleEntry(HkEngine.Item item, PageState here) {
        String col = item.colType == null ? "" : item.colType;
        if (!col.startsWith("text_") && !col.equals("rich_text")
                && !col.equals("long_text")) return false;
        return here != null && !here.url.isEmpty()
                && normalizeEpUrl(item.url).equals(normalizeEpUrl(here.url));
    }

    private String normalizeEpUrl(String url) {
        String text = url == null ? "" : stripHkTags(url.trim());
        if (text.startsWith("video://")) text = text.substring("video://".length());
        return text;
    }

    private int episodeNumber(String title) {
        java.util.regex.Matcher m = java.util.regex.Pattern
                .compile("(?i)(?:第\\s*)?(\\d{1,4})\\s*(?:集|话|期|回)?$")
                .matcher(title == null ? "" : title.trim());
        if (!m.find()) {
            m = java.util.regex.Pattern.compile("(?i)ep\\s*(\\d{1,4})")
                    .matcher(title == null ? "" : title.trim());
            if (!m.find()) return 0;
        }
        try {
            return Integer.parseInt(m.group(1));
        } catch (Exception e) {
            return 0;
        }
    }

    /** lazy 已返回直链组：多链接作线路选集直接播。 */
    private void playUrls(String title, List<String> urls, JsonObject headers) {
        String vodName = title == null || title.isEmpty() ? rule.title : title;
        JsonArray array = new JsonArray();
        for (int i = 0; i < urls.size(); i++) {
            JsonObject ep = new JsonObject();
            ep.addProperty("name", urls.size() > 1 ? "线路" + (i + 1) : vodName);
            String one = urls.get(i).trim();
            if (one.startsWith("video://") || !HkEngine.looksLikeVideo(stripHkTags(one))) {
                ep.addProperty("pageUrl", one);
                ep.addProperty("resolve", true);
            } else {
                ep.addProperty("mediaUrl", stripHkTags(one));
            }
            if (headers != null) ep.add("headers", headers);
            array.add(ep);
        }
        JsonObject payload = inlinePayload(vodName, "", array);
        HkLibraryStore.addHistory(this, rule.title, vodName, urls.get(0), "", "");
        startInline(payload, vodName, "", urls.size() > 1 ? "线路1" : vodName, urls.get(0), true);
    }

    private JsonObject inlinePayload(String vodName, String pic, JsonArray episodes) {
        JsonObject payload = new JsonObject();
        payload.addProperty("vod_id", "hk-" + rule.title + "-" + vodName);
        payload.addProperty("vod_name", vodName);
        payload.addProperty("vod_pic", pic == null ? "" : pic);
        payload.addProperty("vod_play_from", rule.title);
        payload.add("episodes", episodes);
        return payload;
    }

    private void startInline(JsonObject payload, String vodName, String pic,
                             String episodeName, String episodeUrl, boolean resolve) {
        final HkRuleStore.Rule ruleRef = rule;
        final Context appContext = getApplicationContext();
        String id = WebHomeInlineVodStore.put(payload, resolve ? ep -> {
            String hkUrl = ep.has("pageUrl") ? ep.get("pageUrl").getAsString() : "";
            String hkExtra = ep.has("hkExtra") ? ep.get("hkExtra").getAsString() : "";
            return resolvePlayUrl(appContext, ruleRef, hkUrl, hkExtra);
        } : null);
        VideoActivity.startDirect(this, WebHomeInlineVodStore.KEY, id, vodName, pic,
                episodeName, rule.title, episodeName, episodeUrl);
    }

    /** 切集现解：lazy/编码函数执行取直链与 headers，直链原样返回。 */
    private JsonObject resolvePlayUrl(Context context, HkRuleStore.Rule ruleRef, String url,
                                     String extraJson)
            throws Exception {
        String text = url == null ? "" : url.trim();
        JSONObject extra = null;
        try {
            if (extraJson != null && !extraJson.isEmpty()) extra = new JSONObject(extraJson);
        } catch (Exception ignored) {
        }
        if (text.startsWith("video://")) {
            String page = text.substring("video://".length()).trim();
            if (HkEngine.looksLikeVideo(stripHkTags(page))) {
                JsonObject out = new JsonObject();
                out.addProperty("url", stripHkTags(page));
                return out;
            }
            return sniffVideo(page, extra);
        }
        if ((text.startsWith("http://") || text.startsWith("https://"))
                && HkEngine.looksLikeVideo(stripHkTags(text))) {
            JsonObject out = new JsonObject();
            out.addProperty("url", stripHkTags(text));
            if (stripHkTags(text).toLowerCase(Locale.ROOT).contains(".m3u8")) {
                out.addProperty("format", "application/x-mpegURL");
            }
            return out;
        }
        HkEngine.Result result;
        if (HkEngine.isJsRule(text)) {
            result = HkEngine.js(context, ruleRef, text, "hiker://empty", 1, "");
        } else if (HkEngine.isEncoded(text)) {
            result = HkEngine.encoded(context, ruleRef, text, 1, "");
        } else if (text.startsWith("http://") || text.startsWith("https://")) {
            // 详情选集按钮的网页地址：先当直链交播放器嗅探。
            JsonObject out = new JsonObject();
            out.addProperty("url", text);
            return out;
        } else {
            throw new Exception("不支持的播放地址：" + text);
        }
        if (!result.error.isEmpty()) throw new Exception(result.error);
        String lazy = result.lazyValue == null ? "" : result.lazyValue.trim();
        if (lazy.startsWith("{")) {
            JSONObject obj = new JSONObject(lazy);
            JSONArray array = obj.optJSONArray("urls");
            String play = array != null && array.length() > 0 ? array.optString(0, "") : "";
            if (play.isEmpty()) play = obj.optString("url", "");
            if (play.isEmpty()) throw new Exception("规则没返回播放链接");
            if (play.startsWith("video://")) {
                return resolvePlayUrl(context, ruleRef, play, extraJson);
            }
            JsonObject out = new JsonObject();
            out.addProperty("url", stripHkTags(play));
            JsonObject headers = lazyHeaders(obj);
            if (headers != null) out.add("headers", headers);
            String format = obj.optString("format", "");
            if (!format.isEmpty()) out.addProperty("format", format);
            return out;
        }
        if (lazy.startsWith("video://")) {
            return resolvePlayUrl(context, ruleRef, lazy, extraJson);
        }
        if (lazy.startsWith("http://") || lazy.startsWith("https://")) {
            JsonObject out = new JsonObject();
            out.addProperty("url", stripHkTags(lazy));
            return out;
        }
        for (HkEngine.Item item : result.items) {
            String itemUrl = item.url == null ? "" : item.url.trim();
            if (itemUrl.startsWith("http") && HkEngine.looksLikeVideo(itemUrl)) {
                JsonObject out = new JsonObject();
                out.addProperty("url", itemUrl);
                return out;
            }
        }
        throw new Exception("规则没返回播放链接");
    }

    /** lazy 返回的 headers：对象形态或 JSON 字符串形态统一成 JsonObject。 */
    private JsonObject lazyHeaders(JSONObject obj) {
        try {
            JSONObject headers = obj.optJSONObject("headers");
            if (headers == null) {
                String text = obj.optString("header", "");
                if (!text.isEmpty()) headers = new JSONObject(text);
            }
            if (headers == null || headers.length() == 0) return null;
            JsonObject out = new JsonObject();
            java.util.Iterator<String> keys = headers.keys();
            while (keys.hasNext()) {
                String key = keys.next();
                out.addProperty(key, headers.optString(key, ""));
            }
            return out;
        } catch (Exception e) {
            return null;
        }
    }


    /** 原版 ChapterFilter 谓词：排除 header/pics/hiker 协议/@rule/图片等非选集条目。 */
    private boolean chapterFilter(HkEngine.Item item) {
        String url = item.url == null ? "" : item.url.trim();
        if (url.isEmpty() || "hiker://empty".equals(url) || "hiker://home".equals(url)) return false;
        if (url.startsWith("pics://") || url.startsWith("toast://")) return false;
        if (url.contains("@rule=") && !url.contains("@lazyRule=")) return false;
        if (item.extra != null && (item.extra.optBoolean("ignoreVideo", false)
                || item.extra.optBoolean("ignoreMusic", false))) return false;
        String col = item.colType == null ? "" : item.colType;
        if (col.equals("header") || col.equals("line") || col.equals("line_blank")) return false;
        if (url.matches("(?i).*\\.(jpg|jpeg|png|gif|webp|bmp)(\\?.*)?$")
                && !url.contains("#isVideo=true#")) return false;
        return isPlayable(item, url);
    }

    /** 剥海阔 #标签#（如 #isVideo=true#），保留真实地址。 */
    static String stripHkTags(String url) {
        if (url == null) return "";
        return url.replaceAll("#[^#]*#", "").trim();
    }

    /**
     * video:// 网页嗅探（第九十四刀按原版）：先抓页面正则找媒体直链，
     * 没有再隐藏 WebView 拦截媒体请求；认 extra 的
     * blockRules/videoRules/videoExcludeRules，带 Referer/Cookie。
     */
    private JsonObject sniffVideo(String pageUrl, JSONObject extra) throws Exception {
        String page = stripHkTags(pageUrl);
        java.util.List<String> candidates = new java.util.ArrayList<>();
        try {
            String html = httpGetText(page);
            java.util.regex.Matcher m = java.util.regex.Pattern.compile(
                    "https?:\\\\/\\\\/[^\"'\\\\s<>]+?\\\\.(?:m3u8|mp4)(?:\\\\?[^\"'\\\\s<>]*)?",
                    java.util.regex.Pattern.CASE_INSENSITIVE).matcher(html.replace("\\\\/", "/"));
            while (m.find()) candidates.add(m.group());
        } catch (Exception ignored) {
        }
        String picked = pickCandidate(candidates, extra);
        if (picked.isEmpty()) picked = webViewSniff(page, extra);
        if (picked.isEmpty()) throw new Exception("网页里没嗅探到视频地址：" + page);
        JsonObject out = new JsonObject();
        out.addProperty("url", picked);
        JsonObject headers = new JsonObject();
        headers.addProperty("Referer", page);
        headers.addProperty("User-Agent",
                "Mozilla/5.0 (Linux; Android 13) AppleWebKit/537.36 Chrome/120 Mobile Safari/537.36");
        try {
            String cookie = CookieManager.getInstance().getCookie(page);
            if (cookie != null && !cookie.isEmpty()) headers.addProperty("Cookie", cookie);
        } catch (Exception ignored) {
        }
        out.add("headers", headers);
        if (picked.toLowerCase(Locale.ROOT).contains(".m3u8")) out.addProperty("format", "application/x-mpegURL");
        return out;
    }

    private String pickCandidate(java.util.List<String> candidates, JSONObject extra) {
        String block = extra == null ? "" : extra.optString("blockRules", "");
        String exclude = extra == null ? "" : extra.optString("videoExcludeRules", "");
        String prefer = extra == null ? "" : extra.optString("videoRules", "");
        String fallback = "";
        for (String c : candidates) {
            String u = stripHkTags(c);
            if (!block.isEmpty() && u.contains(block)) continue;
            if (!exclude.isEmpty() && u.contains(exclude)) continue;
            if (!prefer.isEmpty() && u.contains(prefer)) return u;
            if (fallback.isEmpty()) fallback = u;
        }
        return fallback;
    }

    private String httpGetText(String url) throws Exception {
        HttpURLConnection conn = (HttpURLConnection) new URL(url).openConnection();
        conn.setConnectTimeout(10000);
        conn.setReadTimeout(10000);
        conn.setRequestProperty("User-Agent",
                "Mozilla/5.0 (Linux; Android 13) AppleWebKit/537.36 Chrome/120 Mobile Safari/537.36");
        try (InputStream in = conn.getInputStream();
             ByteArrayOutputStream out = new ByteArrayOutputStream()) {
            byte[] buf = new byte[8192];
            int n;
            while ((n = in.read(buf)) > 0 && out.size() < 2_000_000) out.write(buf, 0, n);
            return out.toString("UTF-8");
        } finally {
            conn.disconnect();
        }
    }

    private String webViewSniff(String page, JSONObject extra) {
        final java.util.concurrent.CountDownLatch latch =
                new java.util.concurrent.CountDownLatch(1);
        final String[] found = {""};
        final WebView[] holder = new WebView[1];
        runOnUiThread(() -> {
            try {
                WebView web = new WebView(getApplicationContext());
                holder[0] = web;
                web.getSettings().setJavaScriptEnabled(true);
                web.getSettings().setDomStorageEnabled(true);
                web.setWebViewClient(new WebViewClient() {
                    @Override
                    public WebResourceResponse shouldInterceptRequest(
                            WebView view, WebResourceRequest request) {
                        String u = request.getUrl() == null ? "" : request.getUrl().toString();
                        if (HkEngine.looksLikeVideo(stripHkTags(u))) {
                            String picked = pickCandidate(singleList(u), extra);
                            if (!picked.isEmpty() && found[0].isEmpty()) {
                                found[0] = picked;
                                latch.countDown();
                            }
                        }
                        return super.shouldInterceptRequest(view, request);
                    }
                });
                String js = extra == null ? "" : extra.optString("js", "");
                web.loadUrl(page);
                if (!js.isEmpty()) {
                    web.postDelayed(() -> {
                        try { web.evaluateJavascript(js, null); } catch (Exception ignored) { }
                    }, 1500);
                }
            } catch (Exception e) {
                latch.countDown();
            }
        });
        try {
            latch.await(12, java.util.concurrent.TimeUnit.SECONDS);
        } catch (Exception ignored) {
        }
        runOnUiThread(() -> {
            try {
                if (holder[0] != null) {
                    holder[0].stopLoading();
                    holder[0].destroy();
                }
            } catch (Exception ignored) {
            }
        });
        return found[0];
    }

    private void showTextDialog(String title, String body) {
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        final AlertDialog[] holder = new AlertDialog[1];
        Button ok = redButton("知道了", v -> {
            if (holder[0] != null) holder[0].dismiss();
        });
        row.addView(ok, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(48)));
        holder[0] = showBox(title, text(body, 14, FG, false), row);
    }

    private AlertDialog showBox(String title, View content, View buttonRow) {
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setBackground(rounded(lightTheme ? Color.WHITE : 0xFF2E2E3A, 18));
        applyRoundedOutline(box, 18);
        box.setPadding(dp(20), dp(18), dp(20), dp(18));
        TextView titleView = text(title, 18, FG, true);
        titleView.setSingleLine(true);
        titleView.setEllipsize(TextUtils.TruncateAt.END);
        box.addView(titleView);
        ScrollView scroll = new ScrollView(this);
        LinearLayout.LayoutParams scrollLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        scrollLp.topMargin = dp(12);
        scroll.addView(content);
        box.addView(scroll, scrollLp);
        if (buttonRow != null) {
            LinearLayout.LayoutParams rowLp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            rowLp.topMargin = dp(16);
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

    private void copyText(String value) {
        ClipboardManager manager = (ClipboardManager) getSystemService(CLIPBOARD_SERVICE);
        if (manager != null) {
            manager.setPrimaryClip(ClipData.newPlainText("hiker", value));
        }
    }

    private void openExternal(String url) {
        try {
            Intent intent = new Intent(Intent.ACTION_VIEW, Uri.parse(url));
            startActivity(intent);
        } catch (Exception e) {
            toast("打不开这个地址：" + url);
        }
    }

    private String decode(String value) {
        try {
            return URLDecoder.decode(value, "UTF-8");
        } catch (Exception e) {
            return value;
        }
    }

    private void toast(String message) {
        showToast(message, Toast.LENGTH_LONG);
    }

    private void toastShort(String message) {
        showToast(message, Toast.LENGTH_SHORT);
    }

    private void showToast(String message, int duration) {
        if (currentToast != null) currentToast.cancel();
        currentToast = Toast.makeText(this, message, duration);
        currentToast.show();
    }

    // ---------- 封面图加载（自带缓存，带 Referer 后缀解析） ----------

    private static final LruCache<String, Bitmap> IMAGE_CACHE =
            new LruCache<String, Bitmap>(24 * 1024 * 1024) {
                @Override protected int sizeOf(String key, Bitmap value) {
                    return value.getByteCount();
                }
            };
    private static final ExecutorService IMAGE_EXECUTOR =
            Executors.newFixedThreadPool(4, r -> {
                Thread thread = new Thread(r, "hk-image");
                thread.setDaemon(true);
                return thread;
            });

    private void loadImage(ImageView image, String rawUrl) {
        String url = rawUrl == null ? "" : rawUrl.trim();
        String referer = "";
        int refererAt = url.indexOf("@Referer=");
        if (refererAt >= 0) {
            referer = url.substring(refererAt + "@Referer=".length());
            url = url.substring(0, refererAt);
        }
        int headersAt = url.indexOf("@Headers=");
        if (headersAt >= 0) url = url.substring(0, headersAt);
        if (url.startsWith("//")) url = "https:" + url;
        image.setTag(url);
        if (!url.startsWith("http://") && !url.startsWith("https://")) return;
        Bitmap cached = IMAGE_CACHE.get(url);
        if (cached != null) {
            image.setImageBitmap(cached);
            return;
        }
        final String finalUrl = url;
        final String finalReferer = referer;
        final WeakReference<ImageView> ref = new WeakReference<>(image);
        IMAGE_EXECUTOR.execute(() -> {
            Bitmap bitmap = downloadBitmap(finalUrl, finalReferer);
            if (bitmap == null) return;
            IMAGE_CACHE.put(finalUrl, bitmap);
            runOnUiThread(() -> {
                ImageView target = ref.get();
                if (target != null && finalUrl.equals(target.getTag())) {
                    target.setImageBitmap(bitmap);
                }
            });
        });
    }

    private Bitmap downloadBitmap(String url, String referer) {
        HttpURLConnection conn = null;
        try {
            conn = (HttpURLConnection) new URL(url).openConnection();
            conn.setConnectTimeout(10000);
            conn.setReadTimeout(15000);
            conn.setRequestProperty("User-Agent", HkEngine.MOBILE_UA);
            if (!referer.isEmpty()) conn.setRequestProperty("Referer", referer);
            if (conn.getResponseCode() != 200) return null;
            byte[] bytes;
            try (InputStream in = conn.getInputStream()) {
                ByteArrayOutputStream out = new ByteArrayOutputStream();
                byte[] buf = new byte[8192];
                int n;
                while ((n = in.read(buf)) > 0) {
                    out.write(buf, 0, n);
                    if (out.size() > 6 * 1024 * 1024) return null;
                }
                bytes = out.toByteArray();
            }
            BitmapFactory.Options bounds = new BitmapFactory.Options();
            bounds.inJustDecodeBounds = true;
            BitmapFactory.decodeByteArray(bytes, 0, bytes.length, bounds);
            int sample = 1;
            while (bounds.outWidth / sample > 720 || bounds.outHeight / sample > 720) {
                sample *= 2;
            }
            BitmapFactory.Options options = new BitmapFactory.Options();
            options.inSampleSize = sample;
            return BitmapFactory.decodeByteArray(bytes, 0, bytes.length, options);
        } catch (Exception e) {
            return null;
        } finally {
            if (conn != null) conn.disconnect();
        }
    }
}
