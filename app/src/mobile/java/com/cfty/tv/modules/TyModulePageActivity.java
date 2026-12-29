package com.cfty.tv.modules;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.Intent;
import android.graphics.Color;
import android.graphics.drawable.Drawable;
import android.graphics.Rect;
import android.os.Bundle;
import android.text.TextUtils;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.WindowInsets;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;
import android.widget.Toast;

import com.fongmi.android.tv.ui.activity.VideoActivity;
import com.fongmi.android.tv.utils.ImgUtil;
import com.fongmi.vodplus.module.ExternalResult;
import com.fongmi.vodplus.module.ModuleEntry;
import com.fongmi.vodplus.module.ModuleEnvironment;
import com.fongmi.vodplus.module.ModulePage;
import com.fongmi.vodplus.module.PageHost;
import com.fongmi.vodplus.module.PageProvider;
import com.fongmi.vodplus.module.PageWidgets;
import com.fongmi.vodplus.module.VpnControl;
import com.fongmi.vodplus.module.content.ContentHost;

import org.json.JSONObject;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.Callable;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.function.Consumer;
import java.util.function.IntConsumer;

/**
 * 第九十七刀页面容器，第九十九刀完善为 PageSession：
 * openPage 压栈逐级返回、openSheet 底部面板、showHostToolbar 工具栏、
 * edgeToEdge 安全区与监听、systemBars、themeColors、widgets、
 * openDetail/play 直达宿主详情与推送播放、request 随页面销毁取消回调、
 * launch/permissions 多请求按请求码分发且销毁后不回调。
 * 第一百零二刀：selection 静态注入（详情插槽底板）、openContent 先问
 * ModuleContent 分发未接住才降级详情、sheet/inline 由 intent extra 决定。
 * 第一百零三刀：navigation（官方五入口+模块标签/showAll 回官方/
 * 默认首页）、vpn（真 VpnService 授权与会话）、requestDesktopShortcut、
 * moduleViewContext（bundled 独立资源）真接。
 * 未接：slots/openMedia/listen/showDialog 面板/showCategories/
 * showFilters/musicPlayer/playTrailer，保持 SDK 默认抛错或返回 false。
 */
public final class TyModulePageActivity extends Activity {

    /**
     * 第一百零二刀静态注入：打开底板/页面前由 ModuleSlots 设置影片快照，
     * onCreate 取走并清空，避免串到下一个页面；页面经 PageHost.selection() 读取。
     * 内容会话注入走 ModuleContent.pendingContent，不在此重复。
     */
    public static JSONObject pendingSelection;

    private JSONObject selection;
    private boolean inline;
    private ModuleRegistry reg;
    private ModuleRegistry.Item item;
    private ModuleEntry entry;
    private ModuleRuntime.Env env;
    private ModuleWidgets widgets;
    private final Deque<Session> stack = new ArrayDeque<>();
    private final Map<Integer, Consumer<ExternalResult>> pendingLaunch = new HashMap<>();
    private final Map<Integer, Consumer<Map<String, Boolean>>> pendingPerm = new HashMap<>();
    private int nextRequestCode = 9710;
    private boolean failed;
    // 第一百零二刀：内容处理器注入的会话（ModuleContent.pendingContent 取走后持有）。
    private ModuleContent.Pending pending;
    private boolean contentClosed;
    private int defaultStatusColor;
    private int defaultNavColor;
    private int defaultUiVisibility;

    @Override
    protected void onCreate(Bundle state) {
        super.onCreate(state);
        selection = pendingSelection;
        pendingSelection = null;
        inline = getIntent().getBooleanExtra("inline", false);
        boolean sheet = getIntent().getBooleanExtra("sheet", false)
                || "sheet".equals(getIntent().getStringExtra("presentation"));
        reg = new ModuleRegistry(this);
        ModuleHost103.ensure(this, reg);
        widgets = new ModuleWidgets(this);
        // 第一百零七刀：状态栏/导航键栏默认与本地源同色（随红白/黑色主题），
        // 模块 systemBars 改过后恢复也回主题色，不再回系统白。
        boolean light = getSharedPreferences("ty_app_theme", 0).getBoolean("light", true);
        defaultStatusColor = defaultNavColor = light ? 0xFFF7F7F9 : 0xFF23232E;
        defaultUiVisibility = getWindow().getDecorView().getSystemUiVisibility();
        if (light) defaultUiVisibility |= android.view.View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR
                | android.view.View.SYSTEM_UI_FLAG_LIGHT_NAVIGATION_BAR;
        else defaultUiVisibility &= ~(android.view.View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR
                | android.view.View.SYSTEM_UI_FLAG_LIGHT_NAVIGATION_BAR);
        restoreSystemBars();
        registerBackCallback();
        item = reg.find(getIntent().getStringExtra("id"));
        if (item == null || !item.enabled) {
            ModuleErrors.show(this, "模块打开失败",
                    item == null ? "找不到这个模块，可能已卸载。"
                            : "模块「" + item.name + "」已停用，先在模块插件页启用。",
                    this::finish);
            return;
        }
        String route = getIntent().getStringExtra("route");
        String instance = getIntent().getStringExtra("instance");
        pending = ModuleContent.takePendingContent(item.id);
        new Thread(() -> {
            try {
                ModuleRuntime.Loaded loaded = ModuleRuntime.loadFull(this, reg, item);
                entry = loaded.entry;
                env = loaded.env;
                runOnUiThread(() -> {
                    if (isFinishing() || isDestroyed()) return;
                    // 内容会话已由 onContentOpen 给出页面，直接以它为根会话，
                    // 不再走 provider.create(route, instance) 重建。
                    if (pending != null) pushPage(pending.page, pending.instance, state);
                    else push(route == null ? "" : route,
                            instance == null ? "" : instance, sheet, state);
                });
            } catch (Exception | LinkageError e) {
                runOnUiThread(() -> { if (!isFinishing() && !isDestroyed()) fail(e); });
            }
        }).start();
    }

    private void push(String route, String instance, boolean sheet, Bundle state) {
        try {
            PageProvider provider = entry.pages();
            if (provider == null) {
                fail(new IllegalStateException("模块没有页面"));
                return;
            }
            ModulePage page = provider.create(route, instance == null ? "" : instance);
            if (page == null) throw new IllegalStateException("模块页面为空 route=" + route);
            pushSession(page, route, instance, sheet, state);
        } catch (RuntimeException | LinkageError e) {
            fail(e);
        }
    }

    /** 第一百零二刀：内容处理器页面为根会话，PageHost.content() 返回其会话。 */
    private void pushPage(ModulePage page, String instance, Bundle state) {
        try {
            if (page == null) throw new IllegalStateException("模块内容页面为空");
            pushSession(page, "", instance, false, state);
        } catch (RuntimeException | LinkageError e) {
            fail(e);
        }
    }

    private void pushSession(ModulePage page, String route, String instance,
                             boolean sheet, Bundle state) {
        Session current = stack.peek();
        if (current != null) current.hide();
        Session session = new Session(page, route, instance, sheet);
        if (pending != null && page == pending.page) session.contentHost = pending.content;
        stack.push(session);
        session.build(state);
        session.show();
    }

    private void closeContent() {
        if (pending == null || contentClosed) return;
        contentClosed = true;
        try {
            pending.entry.onContentClose(pending.content);
        } catch (Throwable ignored) {
        }
    }

    private void pop() {
        Session current = stack.poll();
        if (current != null) current.destroy();
        restoreSystemBars();
        Session next = stack.peek();
        if (next == null) {
            finish();
            return;
        }
        next.restore();
        next.show();
    }

    @Override
    protected void onResume() {
        super.onResume();
        Session current = stack.peek();
        if (current != null && current.built) current.show();
    }

    @Override
    protected void onPause() {
        Session current = stack.peek();
        if (current != null) current.hide();
        super.onPause();
    }

    @Override
    protected void onSaveInstanceState(Bundle state) {
        Session current = stack.peek();
        if (current != null && current.page != null) {
            try {
                current.page.saveState(state);
            } catch (Throwable ignored) {
            }
        }
        super.onSaveInstanceState(state);
    }

    @Override
    protected void onDestroy() {
        while (!stack.isEmpty()) stack.poll().destroy();
        closeContent();
        pendingLaunch.clear();
        pendingPerm.clear();
        super.onDestroy();
    }

    /**
     * 第一百零九刀：Manifest 开了预测性返回（enableOnBackInvokedCallback），
     * Android 13+ 导航键/手势返回绕过 onBackPressed 直接 finish 整页，
     * 模块内子页（如插件市场详情）一按就回主界面。注册回调统一走
     * handleBack：先问当前页 onBack，再退子页，根页才关整页回应用页。
     */
    private void registerBackCallback() {
        if (android.os.Build.VERSION.SDK_INT < 33) return;
        getOnBackInvokedDispatcher().registerOnBackInvokedCallback(
                android.window.OnBackInvokedDispatcher.PRIORITY_DEFAULT,
                this::handleBack);
    }

    @Override
    public void onBackPressed() {
        handleBack();
    }

    // 第一百一十刀：正在替模块点它自己的内部返回按钮时防重入。
    private boolean clickingInternalBack;

    private void handleBack() {
        if (clickingInternalBack) {
            finish();
            return;
        }
        Session current = stack.peek();
        if (current != null && current.page != null) {
            try {
                if (current.page.onBack()) return;
            } catch (Throwable e) {
                fail(e);
                return;
            }
            // 第一百一十刀实证根因：仓库模块（org.vodplus.repohub 1.51.0）
            // 详情不是 openPage 子页、也不重写 onBack，而是同一页面内
            // installRoot GONE / installDetail VISIBLE 切换，宿主栈恒为
            // 一层，第一百零九刀的 pop 永远轮不到，一按返回就 finish
            // 回应用页。模块详情里自带可见的「‹ 返回」按钮（closeDetail），
            // 只是没接 onBack。宿主在退栈/关页前，先替用户点当前页内容里
            // 可见的内部返回按钮，走模块自己的返回动作；列表态详情已
            // GONE、按钮不在可见子树里，不会误触，再按才关页回应用页。
            // 另一个插件市场同为模块内换 View，同链覆盖。
            View internalBack = findInternalBack(current.content);
            if (internalBack != null) {
                clickingInternalBack = true;
                try {
                    if (internalBack.performClick()) return;
                } catch (Throwable ignored) {
                } finally {
                    clickingInternalBack = false;
                }
            }
        }
        if (stack.size() > 1) pop();
        else finish();
    }

    /**
     * 在模块内容视图的可见子树里找内部返回按钮：可点击、文字或无障碍
     * 描述是「‹ 返回 / 返回 / ‹ / Back」这类完整返回文案（「返回顶部」
     * 等不算）。只搜模块 content，不碰宿主工具栏返回键；GONE/INVISIBLE
     * 子树整棵跳过。多处命中取深度遍历最后一个——详情覆盖层通常挂在
     * 视图树后部，优先于持久顶栏的返回。
     */
    private View findInternalBack(View root) {
        View[] found = new View[1];
        collectInternalBack(root, found);
        return found[0];
    }

    private void collectInternalBack(View view, View[] found) {
        if (view == null || view.getVisibility() != View.VISIBLE) return;
        if (view.isClickable() && isBackLabel(backLabel(view))) found[0] = view;
        if (view instanceof ViewGroup group) {
            for (int i = 0; i < group.getChildCount(); i++) {
                collectInternalBack(group.getChildAt(i), found);
            }
        }
    }

    private String backLabel(View view) {
        if (view instanceof TextView text && text.getText() != null
                && text.getText().length() > 0) {
            return text.getText().toString();
        }
        CharSequence description = view.getContentDescription();
        return description == null ? "" : description.toString();
    }

    private boolean isBackLabel(String label) {
        String value = label == null ? "" : label.trim();
        return value.equals("‹") || value.equals("←")
                || value.equals("返回") || value.equals("‹ 返回")
                || value.equals("← 返回") || value.equals("< 返回")
                || value.equalsIgnoreCase("back") || value.equalsIgnoreCase("‹ back");
    }

    @Override
    protected void onActivityResult(int requestCode, int resultCode, Intent data) {
        super.onActivityResult(requestCode, resultCode, data);
        // 第一百零三刀：VPN 系统授权结果先分发，取消回调 false 不启动。
        if (ModuleVpnService.onPrepareResult(this, requestCode, resultCode)) return;
        Consumer<ExternalResult> callback = pendingLaunch.remove(requestCode);
        if (callback != null) callback.accept(new ExternalResult(resultCode, data));
    }

    @Override
    public void onRequestPermissionsResult(int requestCode, String[] permissions, int[] grants) {
        super.onRequestPermissionsResult(requestCode, permissions, grants);
        Consumer<Map<String, Boolean>> callback = pendingPerm.remove(requestCode);
        if (callback == null) return;
        Map<String, Boolean> result = new HashMap<>();
        for (int i = 0; i < permissions.length; i++) {
            result.put(permissions[i], grants.length > i
                    && grants[i] == android.content.pm.PackageManager.PERMISSION_GRANTED);
        }
        callback.accept(result);
    }

    private void restoreSystemBars() {
        getWindow().setStatusBarColor(defaultStatusColor);
        getWindow().setNavigationBarColor(defaultNavColor);
        getWindow().getDecorView().setSystemUiVisibility(defaultUiVisibility);
    }

    private void fail(Throwable e) {
        if (failed || isFinishing() || isDestroyed()) return;
        failed = true;
        ModuleErrors.show(this, "模块打开失败",
                ModuleErrors.describe(
                        "模块页面没有打开。返回后可以重试，或在模块插件页停用/卸载这个模块。", e),
                this::finish);
    }

    /** 一个页面会话：视图、工具栏、安全区、请求与回调随页面销毁一起释放。 */
    private final class Session implements PageHost {
        final ModulePage page;
        final String route;
        final String instance;
        ContentHost contentHost;
        final boolean sheet;
        final ExecutorService executor = Executors.newCachedThreadPool();
        final List<Consumer<Rect>> insetsListeners = new ArrayList<>();
        View content;
        View root;
        LinearLayout toolbarActions;
        boolean built;
        boolean shown;
        boolean destroyed;
        Rect insets = new Rect();

        Session(ModulePage page, String route, String instance, boolean sheet) {
            this.page = page;
            this.route = route == null ? "" : route;
            this.instance = instance == null ? "" : instance;
            this.sheet = sheet;
        }

        void build(Bundle state) {
            content = page.createView(this, state);
            if (content == null) content = new View(TyModulePageActivity.this);
            root = wrap(content);
            root.setOnApplyWindowInsetsListener((view, windowInsets) -> {
                if (page.edgeToEdge()) {
                    insets = new Rect(
                            windowInsets.getSystemWindowInsetLeft(),
                            windowInsets.getSystemWindowInsetTop(),
                            windowInsets.getSystemWindowInsetRight(),
                            windowInsets.getSystemWindowInsetBottom());
                } else {
                    insets = new Rect();
                }
                for (Consumer<Rect> listener : new ArrayList<>(insetsListeners)) {
                    listener.accept(new Rect(insets));
                }
                return windowInsets;
            });
            getWindow().getDecorView().setFitsSystemWindows(!page.edgeToEdge());
            setContentView(root);
            built = true;
        }

        private View wrap(View pageView) {
            LinearLayout column = new LinearLayout(TyModulePageActivity.this);
            column.setOrientation(LinearLayout.VERTICAL);
            column.setBackgroundColor(widgets.bg);
            if (!sheet && page.showHostToolbar()) column.addView(toolbar());
            if (sheet) {
                FrameLayout overlay = new FrameLayout(TyModulePageActivity.this);
                overlay.setBackgroundColor(0x66000000);
                overlay.setOnClickListener(v -> back());
                LinearLayout sheetBox = new LinearLayout(TyModulePageActivity.this);
                sheetBox.setOrientation(LinearLayout.VERTICAL);
                sheetBox.setBackground(widgets.rounded(widgets.card, 18));
                sheetBox.setOnClickListener(v -> { });
                sheetBox.addView(pageView, new LinearLayout.LayoutParams(-1, -2));
                FrameLayout.LayoutParams lp = new FrameLayout.LayoutParams(-1, -2);
                lp.gravity = Gravity.BOTTOM;
                lp.setMargins(widgets.dp(10), widgets.dp(48), widgets.dp(10), widgets.dp(10));
                overlay.addView(sheetBox, lp);
                column.addView(overlay, new LinearLayout.LayoutParams(-1, 0, 1));
            } else {
                column.addView(pageView, new LinearLayout.LayoutParams(-1, 0, 1));
            }
            return column;
        }

        private View toolbar() {
            LinearLayout bar = new LinearLayout(TyModulePageActivity.this);
            bar.setOrientation(LinearLayout.HORIZONTAL);
            bar.setGravity(Gravity.CENTER_VERTICAL);
            bar.setBackgroundColor(widgets.card);
            bar.setPadding(widgets.dp(8), widgets.dp(10), widgets.dp(12), widgets.dp(10));
            TextView back = widgets.text("‹", PageWidgets.Text.TITLE);
            back.setGravity(Gravity.CENTER);
            back.setPadding(widgets.dp(10), 0, widgets.dp(10), 0);
            back.setOnClickListener(v -> onBackPressed());
            bar.addView(back, new LinearLayout.LayoutParams(-2, -2));
            String title = page.title();
            TextView titleView = widgets.text(
                    TextUtils.isEmpty(title) ? item.name : title, PageWidgets.Text.HEADING);
            titleView.setSingleLine(true);
            titleView.setEllipsize(TextUtils.TruncateAt.END);
            bar.addView(titleView, new LinearLayout.LayoutParams(0, -2, 1));
            toolbarActions = new LinearLayout(TyModulePageActivity.this);
            toolbarActions.setOrientation(LinearLayout.HORIZONTAL);
            toolbarActions.setGravity(Gravity.CENTER_VERTICAL);
            bar.addView(toolbarActions, new LinearLayout.LayoutParams(-2, -2));
            return bar;
        }

        void restore() {
            if (root != null) {
                getWindow().getDecorView().setFitsSystemWindows(!page.edgeToEdge());
                setContentView(root);
            }
        }

        void show() {
            if (destroyed || shown) return;
            shown = true;
            try {
                page.onVisible();
            } catch (Throwable e) {
                fail(e);
            }
        }

        void hide() {
            if (!shown) return;
            shown = false;
            restoreSystemBars();
            try {
                page.onHidden();
            } catch (Throwable ignored) {
            }
        }

        void destroy() {
            if (destroyed) return;
            hide();
            destroyed = true;
            insetsListeners.clear();
            executor.shutdownNow();
            try {
                page.destroy();
            } catch (Throwable ignored) {
            }
        }

        // ---- PageHost ----
        @Override public android.content.Context context() {
            return TyModulePageActivity.this;
        }

        @Override public ModuleEnvironment environment() { return env; }

        /** 第一百零二刀：仅内容路由打开的根页面拥有本次会话。 */
        @Override public ContentHost content() { return contentHost; }
        @Override public String instanceId() { return instance; }

        /** 第一百零二刀：详情插槽底板带入的影片快照，无注入返回空对象。 */
        @Override
        public JSONObject selection() {
            if (selection == null) return new JSONObject();
            try {
                return new JSONObject(selection.toString());
            } catch (Throwable e) {
                return selection;
            }
        }

        /** 第一百零二刀：按 intent extra inline 返回，内嵌布局页面据此收紧高度。 */
        @Override
        public boolean isInlineSlot() {
            return inline;
        }

        /**
         * 第一百零二刀：先问内容分发（handlers 命中则 ModuleContent 接管打开
         * 处理器页面），返回 true 不再降级；未接住或分发抛错时降级宿主详情，
         * 不让点击没反应。
         */
        @Override
        public void openContent(JSONObject item) {
            if (item == null || !alive()) return;
            try {
                if (ModuleContent.dispatchItem(TyModulePageActivity.this, item)) return;
            } catch (Throwable e) {
                android.util.Log.w("TyModule", "openContent dispatch failed", e);
            }
            openDetail(item.optString("site"), item.optString("id"),
                    item.optString("title"), item.optString("poster"));
        }

        @Override
        public Map<String, Integer> themeColors() {
            Map<String, Integer> colors = new HashMap<>();
            colors.put("primary", ModuleWidgets.RED);
            colors.put("onPrimary", Color.WHITE);
            colors.put("secondary", widgets.chip);
            colors.put("onSecondary", widgets.fg);
            colors.put("background", widgets.bg);
            colors.put("onBackground", widgets.fg);
            colors.put("surface", widgets.card);
            colors.put("onSurface", widgets.fg);
            colors.put("surfaceVariant", widgets.chip);
            colors.put("onSurfaceVariant", widgets.fg2);
            return colors;
        }

        @Override
        public Rect safeInsets() {
            return page.edgeToEdge() ? new Rect(insets) : new Rect();
        }

        @Override
        public AutoCloseable onSafeInsetsChanged(Consumer<Rect> listener) {
            insetsListeners.add(listener);
            listener.accept(safeInsets());
            return () -> insetsListeners.remove(listener);
        }

        @Override
        public boolean setToolbarActions(View actions) {
            if (toolbarActions == null || actions == null) return false;
            if (actions.getParent() instanceof ViewGroup parent) parent.removeView(actions);
            toolbarActions.removeAllViews();
            toolbarActions.addView(actions, new LinearLayout.LayoutParams(-2, -2));
            return true;
        }

        @Override
        public void openPage(String route, String instanceId) {
            if (alive()) push(route == null ? "" : route, instanceId, false, null);
        }

        @Override
        public void openSheet(String route, String instanceId) {
            if (alive()) push(route == null ? "" : route, instanceId, true, null);
        }

        @Override
        public void back() {
            if (stack.size() > 1) pop();
            else finish();
        }

        /** 直达宿主详情/播放页；sourceKey 为站 key（含 module: 键）。 */
        @Override
        public void openDetail(String sourceKey, String mediaId, String title, String poster) {
            if (!alive()) return;
            VideoActivity.start(TyModulePageActivity.this, sourceKey, mediaId, title, poster);
        }

        /** 直接链接走宿主推送播放（标题由链接解析，宿主推送入口不单独收标题）。 */
        @Override
        public void play(String url, String title) {
            if (!alive()) return;
            if (TextUtils.isEmpty(url)) {
                message("播放地址为空");
                return;
            }
            VideoActivity.start(TyModulePageActivity.this, url);
        }

        @Override
        public boolean systemBars(int status, int navigation, boolean darkIcons) {
            if (destroyed || !shown) return false;
            getWindow().setStatusBarColor(status);
            getWindow().setNavigationBarColor(navigation);
            int visibility = getWindow().getDecorView().getSystemUiVisibility();
            if (darkIcons) visibility |= View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR
                    | View.SYSTEM_UI_FLAG_LIGHT_NAVIGATION_BAR;
            else visibility &= ~(View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR
                    | View.SYSTEM_UI_FLAG_LIGHT_NAVIGATION_BAR);
            getWindow().getDecorView().setSystemUiVisibility(visibility);
            return true;
        }

        /** 第一百零六刀：会话与页面双守卫，异步回调后不弹 Dialog/Toast、不启动页面。 */
        private boolean alive() {
            return !destroyed && !isFinishing() && !isDestroyed();
        }

        @Override
        public void message(String text) {
            if (alive() && text != null)
                Toast.makeText(TyModulePageActivity.this, text, Toast.LENGTH_SHORT).show();
        }

        @Override
        public void image(String url, ImageView target) {
            if (target == null || TextUtils.isEmpty(url)) return;
            ImgUtil.load("", url, target);
        }

        /** 给模块控件套天扬应用主题：文字色、ModuleUi 的 theme: 标签底色。 */
        @Override
        public void style(View view) {
            if (view == null) return;
            Object tag = view.getTag();
            if (tag instanceof String name) {
                switch (name) {
                    case "theme:surface" -> view.setBackground(widgets.rounded(widgets.card, 12));
                    case "theme:action_primary" -> view.setBackground(widgets.rounded(ModuleWidgets.RED, 12));
                    case "theme:control_row" -> view.setBackground(widgets.rounded(widgets.chip, 12));
                    case "theme:text_action" -> view.setBackgroundColor(Color.TRANSPARENT);
                    default -> { }
                }
            }
            if (view instanceof TextView text) {
                boolean primary = "theme:action_primary".equals(tag);
                text.setTextColor(primary ? Color.WHITE : widgets.fg);
            }
            if (view instanceof ViewGroup group) {
                for (int i = 0; i < group.getChildCount(); i++) style(group.getChildAt(i));
            }
        }

        @Override
        public PageWidgets widgets() { return widgets; }

        /** 第一百零三刀：真 VpnService，授权/会话/通知断开见 ModuleVpnService。 */
        @Override
        public VpnControl vpn() {
            return ModuleVpnService.control(TyModulePageActivity.this, item, () -> shown);
        }

        /** 第一百零三刀：官方入口+已启用模块标签，showAll 回官方首页。 */
        @Override
        public com.fongmi.vodplus.module.navigation.NavigationHost navigation() {
            return ModuleHost103.navigation(TyModulePageActivity.this, item, route);
        }

        /** 第一百零三刀：桌面快捷，route 取 desktopRoute/tabs 首个/空。 */
        @Override
        public void requestDesktopShortcut() {
            if (!alive()) return;
            ModuleHost103.requestDesktopShortcut(TyModulePageActivity.this, reg, item);
        }

        private android.content.Context moduleViewContext;

        /**
         * 第一百零三刀 ui.bundled：独立运行库资源上下文。模块包内
         * assets/runtime-resources.apk 用 AssetManager.addAssetPath 挂载，
         * 控件 LayoutInflater/R 引用走模块自己的资源表；宿主控件仍用
         * context()。无 bundled 资源时退回宿主上下文。
         */
        @Override
        public android.content.Context moduleViewContext() {
            if (moduleViewContext != null) return moduleViewContext;
            moduleViewContext = TyModulePageActivity.this;
            try {
                java.io.File resources = new java.io.File(
                        env.rootDir(), "assets/runtime-resources.apk");
                if (resources.isFile()) {
                    android.content.res.AssetManager assets =
                            android.content.res.AssetManager.class
                                    .getDeclaredConstructor().newInstance();
                    java.lang.reflect.Method addAssetPath =
                            android.content.res.AssetManager.class
                                    .getMethod("addAssetPath", String.class);
                    int cookie = (Integer) addAssetPath.invoke(assets, resources.getPath());
                    if (cookie != 0) {
                        android.content.res.Resources moduleResources =
                                new android.content.res.Resources(assets,
                                        getResources().getDisplayMetrics(),
                                        getResources().getConfiguration());
                        moduleViewContext = new android.content.ContextWrapper(
                                TyModulePageActivity.this) {
                            @Override
                            public android.content.res.Resources getResources() {
                                return moduleResources;
                            }

                            @Override
                            public android.content.res.AssetManager getAssets() {
                                return assets;
                            }

                            @Override
                            public ClassLoader getClassLoader() {
                                return entry.getClass().getClassLoader();
                            }
                        };
                    }
                }
            } catch (Throwable e) {
                android.util.Log.w("TyModule", item.id + " moduleViewContext failed", e);
                moduleViewContext = TyModulePageActivity.this;
            }
            return moduleViewContext;
        }

        @Override
        public void launch(Intent intent, Consumer<ExternalResult> result) {
            if (!alive()) return;
            // 第一百刀：仓库模块把安装拼成 vodplus://module?url=… 隐式 VIEW 交给宿主，
            // 设计上假设当前宿主就是该 scheme 注册者。天扬不拦截时系统解析给唯一注册者
            // 影视➕，模块就装去了影视➕。这里确定性接回天扬自己的安装流程
            // （下载→验签→信任确认），不外发；其余 Intent 照常。
            android.net.Uri data = intent == null ? null : intent.getData();
            if (data != null && "vodplus".equals(data.getScheme())
                    && "module".equals(data.getHost())) {
                Intent install = new Intent(TyModulePageActivity.this, TyModuleActivity.class);
                install.setData(data);
                intent = install;
            }
            int code = nextRequestCode++;
            pendingLaunch.put(code, value -> {
                if (alive() && result != null) result.accept(value);
            });
            try {
                startActivityForResult(intent, code);
            } catch (Throwable e) {
                pendingLaunch.remove(code);
                throw e instanceof RuntimeException runtime ? runtime
                        : new IllegalStateException(e);
            }
        }

        @Override
        public void permissions(String[] permissions, Consumer<Map<String, Boolean>> result) {
            if (!alive()) return;
            int code = nextRequestCode++;
            pendingPerm.put(code, value -> {
                if (alive() && result != null) result.accept(value);
            });
            requestPermissions(permissions, code);
        }

        @Override
        public void dialog(String title, View content, String action, Runnable confirm) {
            if (!alive()) return;
            AlertDialog.Builder builder = new AlertDialog.Builder(TyModulePageActivity.this)
                    .setTitle(title);
            if (content != null) {
                if (content.getParent() instanceof ViewGroup parent) parent.removeView(content);
                builder.setView(content);
            }
            if (confirm == null) {
                builder.setPositiveButton("关闭", null);
            } else {
                builder.setNegativeButton("取消", null);
                builder.setPositiveButton(TextUtils.isEmpty(action) ? "确定" : action,
                        (d, w) -> confirm.run());
            }
            ModuleDialogs.show(builder);
        }

        @Override
        public void choose(String title, String[] items, IntConsumer result) {
            if (!alive()) return;
            ModuleDialogs.show(new AlertDialog.Builder(TyModulePageActivity.this)
                    .setTitle(title)
                    .setItems(items, (d, w) -> {
                        if (result != null) result.accept(w);
                    })
                    );
        }

        @Override
        public void actions(String title, String[] items, Drawable[] icons, IntConsumer result) {
            if (!alive()) return;
            // 图标菜单用列表行呈现，顺序与回调下标一致；无图标时等同 choose。
            if (icons == null) {
                choose(title, items, result);
                return;
            }
            android.widget.ArrayAdapter<String> adapter =
                    new android.widget.ArrayAdapter<>(TyModulePageActivity.this,
                            android.R.layout.simple_list_item_1, items);
            ModuleDialogs.show(new AlertDialog.Builder(TyModulePageActivity.this)
                    .setTitle(title)
                    .setAdapter(adapter, (d, w) -> {
                        if (result != null) result.accept(w);
                    })
                    );
        }

        @Override
        public <T> void request(Callable<T> action, Consumer<T> success,
                                Consumer<Throwable> failure) {
            if (!alive()) return;
            executor.execute(() -> {
                try {
                    T value = action.call();
                    runOnUiThread(() -> {
                        if (alive() && success != null) success.accept(value);
                    });
                } catch (Throwable e) {
                    runOnUiThread(() -> {
                        if (alive() && failure != null) failure.accept(e);
                    });
                }
            });
        }
    }
}
