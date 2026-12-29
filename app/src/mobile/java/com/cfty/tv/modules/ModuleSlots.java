package com.cfty.tv.modules;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.Context;
import android.content.Intent;
import android.graphics.Color;
import android.graphics.drawable.Drawable;
import android.text.TextUtils;
import android.util.Log;
import android.view.View;
import android.view.ViewGroup;
import android.widget.FrameLayout;
import android.widget.HorizontalScrollView;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;
import android.widget.Toast;

import com.fongmi.android.tv.ui.activity.VideoActivity;
import com.fongmi.android.tv.utils.ImgUtil;
import com.fongmi.vodplus.module.ExternalResult;
import com.fongmi.vodplus.module.ModuleEnvironment;
import com.fongmi.vodplus.module.ModulePage;
import com.fongmi.vodplus.module.PageHost;
import com.fongmi.vodplus.module.PageProvider;
import com.fongmi.vodplus.module.PageWidgets;
import com.fongmi.vodplus.module.VpnControl;
import com.fongmi.vodplus.module.detail.DetailHost;
import com.fongmi.vodplus.module.detail.DetailProvider;
import com.fongmi.vodplus.module.detail.DetailSlot;
import com.fongmi.vodplus.module.player.PlayerSurface;
import com.fongmi.vodplus.module.slot.SlotHost;
import com.fongmi.vodplus.module.slot.SlotInfo;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.Callable;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.function.Consumer;
import java.util.function.IntConsumer;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;

/**
 * 第一百零二刀：详情插槽宿主侧。只接四个位置：
 * comment.actions 出按钮、点击开底板（旧式无 presentations 与 SDK 12 显式
 * sheet/page 都走 PageProvider，selection 静态注入 TyModulePageActivity）；
 * description.after / related.recommendations / detail.bottom 内嵌挂载
 * （旧式走 DetailProvider.create(route, detailHost)，显式 presentations 含
 * inline 走 PageProvider.create(route, instanceId)，主工厂为空时互为兜底）。
 * 其余位置（toolbar/title/episodes/related.tabs/detail.content/自定义位置）
 * 一律不接。DetailHost 不给播放控制：playback 空对象、selectEpisode/control
 * 不执行、slots/descriptionHeader 为 null，不声明 detail.playback。
 * 全部 try/catch，模块出任何错只隐藏自己的插槽，不崩详情页。
 */
public final class ModuleSlots {

    private static final String TAG = "TyModuleSlots";

    private ModuleSlots() {
    }

    /**
     * 按已启用模块的 detailSlots 声明组装详情插槽容器，可直接挂进详情滚动容器。
     * 没有可接的声明返回 null。应在主线程调用；内嵌页后台加载、主线程挂载，
     * 返回 null/加载失败的内嵌插槽自动隐藏。media 为影片快照
     * （site/id/title/year/type/director/actors/poster/doubanId/description 等）。
     */
    public static View mount(Activity activity, JSONObject media) {
        try {
            if (activity == null || media == null) return null;
            ModuleRegistry reg = new ModuleRegistry(activity);
            List<Decl> decls = collect(reg, media);
            if (decls.isEmpty()) return null;
            decls.sort(Comparator.comparingInt((Decl d) -> rank(d.position))
                    .thenComparingInt(d -> d.order)
                    .thenComparing((Decl d) -> d.item.id == null ? "" : d.item.id)
                    .thenComparing((Decl d) -> d.route));

            Mount mount = new Mount(activity, reg, copy(media));
            LinearLayout container = new LinearLayout(activity);
            container.setOrientation(LinearLayout.VERTICAL);
            container.setLayoutParams(new LinearLayout.LayoutParams(-1, -2));
            container.setTag(mount);
            mount.container = container;

            // comment.actions：按钮行，点击开底板（显式只有 page 时开独立页）。
            List<Decl> actions = new ArrayList<>();
            List<Decl> inlines = new ArrayList<>();
            for (Decl decl : decls) {
                if (DetailSlot.COMMENT_ACTIONS.equals(decl.position)) actions.add(decl);
                else inlines.add(decl);
            }
            if (!actions.isEmpty()) {
                container.addView(actionRow(mount, actions),
                        new LinearLayout.LayoutParams(-1, -2));
                mount.hasButtons = true;
            }
            int generation = mount.generation;
            for (Decl decl : inlines) {
                FrameLayout frame = new FrameLayout(activity);
                frame.setVisibility(View.GONE);
                container.addView(frame, new LinearLayout.LayoutParams(-1, -2));
                InlineSlot slot = new InlineSlot(decl, frame);
                mount.slots.add(slot);
                mount.pendingInline++;
                mount.executor.execute(() -> loadInline(mount, slot, generation));
            }
            if (container.getChildCount() == 0) {
                mount.executor.shutdownNow();
                return null;
            }
            return container;
        } catch (Throwable e) {
            Log.w(TAG, "mount failed", e);
            return null;
        }
    }

    /**
     * 释放 mount 返回的容器：迟到回调按 generation 丢弃（已创建的页面就地销毁），
     * 已挂载页面依次 onHidden + destroy，请求线程池关闭。可重复调用。
     */
    public static void destroy(View view) {
        try {
            if (view == null || !(view.getTag() instanceof Mount mount)) return;
            view.setTag(null);
            if (mount.destroyed) return;
            mount.destroyed = true;
            mount.generation++;
            mount.executor.shutdownNow();
            for (InlineSlot slot : new ArrayList<>(mount.slots)) {
                slot.destroyed = true;
                if (slot.host != null) slot.host.close();
                ModulePage page = slot.page;
                slot.page = null;
                if (page != null) {
                    if (slot.visible) {
                        slot.visible = false;
                        try {
                            page.onHidden();
                        } catch (Throwable ignored) {
                        }
                    }
                    try {
                        page.destroy();
                    } catch (Throwable ignored) {
                    }
                }
                try {
                    slot.frame.removeAllViews();
                    slot.frame.setVisibility(View.GONE);
                } catch (Throwable ignored) {
                }
            }
            mount.slots.clear();
            if (view instanceof ViewGroup group) group.removeAllViews();
        } catch (Throwable e) {
            Log.w(TAG, "destroy failed", e);
        }
    }

    // ---- 声明收集 ----

    private static int rank(String position) {
        return switch (position) {
            case DetailSlot.COMMENT_ACTIONS -> 0;
            case DetailSlot.AFTER_DESCRIPTION -> 1;
            case DetailSlot.RECOMMENDATIONS -> 2;
            case DetailSlot.DETAIL_BOTTOM -> 3;
            default -> 4;
        };
    }

    private static List<Decl> collect(ModuleRegistry reg, JSONObject media) {
        List<Decl> out = new ArrayList<>();
        String site = media.optString("site");
        for (ModuleRegistry.Item item : reg.items()) {
            try {
                if (item == null || !item.enabled || TextUtils.isEmpty(item.entry)) continue;
                JSONObject declared = declarations(reg, item);
                if (declared == null) continue;
                int sdk = declared.optInt("sdk", 0); // declarations 不带 sdk 时为 0（未知）
                if (sdk > 0 && sdk < 10) continue; // detailSlots 自 SDK 10 起
                JSONArray slots = declared.optJSONArray("detailSlots");
                if (slots == null) continue;
                for (int i = 0; i < Math.min(32, slots.length()); i++) {
                    JSONObject slot = slots.optJSONObject(i);
                    if (slot == null) continue;
                    String position = slot.optString("position");
                    String route = slot.optString("route");
                    if (route.isEmpty() || rank(position) == 4) continue;
                    // homeOnly 只在该模块担任默认首页时生效，天扬未接默认首页，不展示。
                    if (slot.optBoolean("homeOnly", false)) continue;
                    String slotSite = slot.optString("site");
                    if (!slotSite.isEmpty() && !site.isEmpty() && !slotSite.equals(site)) continue;
                    Set<String> modes = presentations(slot, sdk);
                    if (modes != null && modes.isEmpty()) continue; // 显式声明但无合法展示方式
                    boolean comment = DetailSlot.COMMENT_ACTIONS.equals(position);
                    if (comment) {
                        // 旧式默认 sheet；显式只有 inline 的声明不产生按钮入口。
                        if (modes != null && !modes.contains(SlotInfo.SHEET)
                                && !modes.contains(SlotInfo.PAGE)) continue;
                    } else if (modes != null && !modes.contains(SlotInfo.INLINE)) {
                        continue; // 内嵌位置只接受可内嵌内容
                    }
                    String title = slot.optString("title");
                    out.add(new Decl(item, position, route,
                            title.isEmpty() ? item.name : title,
                            slot.optInt("order", 100), modes));
                }
            } catch (Throwable e) {
                Log.w(TAG, "collect failed: " + (item == null ? "?" : item.id), e);
            }
        }
        return out;
    }

    /** null 表示旧式（未声明 presentations，或 SDK 12 之前声明了也不算数）。 */
    private static Set<String> presentations(JSONObject slot, int sdk) {
        JSONArray array = slot.optJSONArray("presentations");
        if (array == null || (sdk > 0 && sdk < 12)) return null;
        Set<String> modes = new LinkedHashSet<>();
        for (int i = 0; i < Math.min(3, array.length()); i++) {
            String mode = array.optString(i);
            if (SlotInfo.SHEET.equals(mode) || SlotInfo.INLINE.equals(mode)
                    || SlotInfo.PAGE.equals(mode)) modes.add(mode);
        }
        return modes;
    }

    /**
     * 优先读注册表 declarations（detailSlots+handlers 的 JSON 字符串，安装时写入）；
     * 为空/解析失败/无 detailSlots 键时读模块包 zip 内 manifest.json 兜底
     * （第一百零二刀之前装的模块没有 declarations）。
     */
    private static JSONObject declarations(ModuleRegistry reg, ModuleRegistry.Item item) {
        String text = item.declarations;
        if (text != null && !text.trim().isEmpty()) {
            try {
                JSONObject declared = new JSONObject(text);
                if (declared.has("detailSlots")) return declared;
            } catch (Throwable ignored) {
            }
        }
        try (ZipFile zip = new ZipFile(reg.archive(item))) {
            ZipEntry entry = zip.getEntry("manifest.json");
            if (entry == null) return null;
            try (InputStream in = zip.getInputStream(entry);
                 ByteArrayOutputStream out = new ByteArrayOutputStream()) {
                byte[] buffer = new byte[8192];
                for (int n; (n = in.read(buffer)) >= 0; ) {
                    out.write(buffer, 0, n);
                    if (out.size() > 4 * 1024 * 1024) return null;
                }
                return new JSONObject(out.toString(StandardCharsets.UTF_8.name()));
            }
        } catch (Throwable e) {
            Log.w(TAG, "manifest fallback failed: " + item.id, e);
            return null;
        }
    }

    // ---- comment.actions 按钮 ----

    private static View actionRow(Mount mount, List<Decl> actions) {
        HorizontalScrollView scroll = new HorizontalScrollView(mount.activity);
        scroll.setHorizontalScrollBarEnabled(false);
        LinearLayout row = new LinearLayout(mount.activity);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setPadding(mount.widgets.dp(4), mount.widgets.dp(6),
                mount.widgets.dp(4), mount.widgets.dp(6));
        for (Decl decl : actions) {
            boolean sheet = decl.modes == null || decl.modes.contains(SlotInfo.SHEET);
            TextView button = mount.widgets.chip(decl.title, () -> openAction(mount, decl, sheet));
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-2, -2);
            lp.rightMargin = mount.widgets.dp(8);
            row.addView(button, lp);
        }
        scroll.addView(row);
        return scroll;
    }

    private static void openAction(Mount mount, Decl decl, boolean sheet) {
        if (mount.destroyed || mount.activity.isFinishing()
                || mount.activity.isDestroyed()) return;
        try {
            // selection 静态注入：TyModulePageActivity.onCreate 取走，
            // 页面经 PageHost.selection() 读 site/id/title/poster/doubanId/detail。
            TyModulePageActivity.pendingSelection = selection(mount.media);
            Intent intent = new Intent(mount.activity, TyModulePageActivity.class);
            intent.putExtra("id", decl.item.id);
            intent.putExtra("route", decl.route);
            intent.putExtra("instance", mount.media.optString("id"));
            intent.putExtra("sheet", sheet);
            intent.putExtra("inline", false);
            mount.activity.startActivity(intent);
        } catch (Throwable e) {
            Log.w(TAG, "open action failed: " + decl.item.id + "/" + decl.route, e);
            try {
                Toast.makeText(mount.activity, "打开失败", Toast.LENGTH_SHORT).show();
            } catch (Throwable ignored) {
            }
        }
    }

    // ---- 内嵌插槽加载 ----

    private static void loadInline(Mount mount, InlineSlot slot, int generation) {
        ModulePage page = null;
        InlineHost host = null;
        try {
            ModuleRuntime.Loaded loaded = ModuleRuntime.loadFull(
                    mount.activity, mount.reg, slot.decl.item);
            host = new InlineHost(mount, slot.decl, loaded);
            page = createPage(mount, slot.decl, loaded);
            if (page == null) {
                host.close();
                finishInline(mount);
                return;
            }
            ModulePage created = page;
            InlineHost pageHost = host;
            mount.activity.runOnUiThread(() -> attach(mount, slot, created, pageHost, generation));
        } catch (Throwable e) {
            Log.w(TAG, "inline load failed: " + slot.decl.item.id + "/" + slot.decl.route, e);
            if (host != null) host.close();
            destroyQuietly(page);
            finishInline(mount);
        }
    }

    /**
     * 后台创建页面：旧式走 DetailProvider，显式 presentations 走 PageProvider；
     * 主工厂缺失/返回 null/抛错时用另一工厂兜底，两边都没有返回 null 隐藏。
     */
    private static ModulePage createPage(Mount mount, Decl decl, ModuleRuntime.Loaded loaded) {
        boolean legacy = decl.modes == null;
        for (int attempt = 0; attempt < 2; attempt++) {
            boolean detail = legacy == (attempt == 0);
            try {
                ModulePage page;
                if (detail) {
                    DetailProvider provider = loaded.entry.detail();
                    if (provider == null) continue;
                    page = provider.create(decl.route, new DetailHostImpl(mount));
                } else {
                    PageProvider provider = loaded.entry.pages();
                    if (provider == null) continue;
                    page = provider.create(decl.route, mount.media.optString("id"));
                }
                if (page != null) return page;
            } catch (Throwable e) {
                Log.w(TAG, "create failed: " + decl.item.id + "/" + decl.route
                        + (detail ? " (detail)" : " (pages)"), e);
            }
        }
        return null;
    }

    private static void attach(Mount mount, InlineSlot slot, ModulePage page,
                               InlineHost host, int generation) {
        try {
            if (mount.destroyed || slot.destroyed || generation != mount.generation
                    || mount.activity.isFinishing() || mount.activity.isDestroyed()) {
                host.close();
                destroyQuietly(page);
                return;
            }
            View view = page.createView(host, null);
            if (view == null) {
                host.close();
                destroyQuietly(page);
                return;
            }
            if (view.getParent() instanceof ViewGroup parent) parent.removeView(view);
            slot.page = page;
            slot.host = host;
            slot.frame.removeAllViews();
            slot.frame.addView(view, new FrameLayout.LayoutParams(-1, -2));
            slot.frame.setVisibility(View.VISIBLE);
            slot.visible = true;
            page.onVisible();
        } catch (Throwable e) {
            Log.w(TAG, "inline attach failed: " + slot.decl.item.id + "/" + slot.decl.route, e);
            slot.visible = false;
            slot.page = null;
            slot.host = null;
            host.close();
            destroyQuietly(page);
            try {
                slot.frame.removeAllViews();
                slot.frame.setVisibility(View.GONE);
            } catch (Throwable ignored) {
            }
        } finally {
            finishInline(mount);
        }
    }

    /** 内嵌全部落定后若无按钮且无一挂上，整容器隐藏不留空白。 */
    private static void finishInline(Mount mount) {
        try {
            mount.activity.runOnUiThread(() -> {
                if (--mount.pendingInline > 0 || mount.destroyed || mount.hasButtons
                        || mount.activity.isFinishing() || mount.activity.isDestroyed()) return;
                for (InlineSlot slot : mount.slots)
                    if (slot.frame.getVisibility() == View.VISIBLE) return;
                if (mount.container != null) mount.container.setVisibility(View.GONE);
            });
        } catch (Throwable ignored) {
        }
    }

    private static void destroyQuietly(ModulePage page) {
        if (page == null) return;
        try {
            page.destroy();
        } catch (Throwable ignored) {
        }
    }

    private static JSONObject copy(JSONObject source) {
        try {
            return new JSONObject(source.toString());
        } catch (Throwable e) {
            return source;
        }
    }

    private static JSONObject selection(JSONObject media) {
        JSONObject selection = copy(media);
        try {
            selection.put("detail", true);
        } catch (Throwable ignored) {
        }
        return selection;
    }

    // ---- 数据 ----

    private static final class Decl {
        final ModuleRegistry.Item item;
        final String position, route, title;
        final int order;
        /** null 为旧式无 presentations；非空为 SDK 12 显式展示方式。 */
        final Set<String> modes;

        Decl(ModuleRegistry.Item item, String position, String route, String title,
             int order, Set<String> modes) {
            this.item = item;
            this.position = position;
            this.route = route;
            this.title = title;
            this.order = order;
            this.modes = modes;
        }
    }

    private static final class Mount {
        final Activity activity;
        final ModuleRegistry reg;
        final JSONObject media;
        final ModuleWidgets widgets;
        final ExecutorService executor = Executors.newCachedThreadPool();
        final List<InlineSlot> slots = new ArrayList<>();
        LinearLayout container;
        boolean hasButtons;
        int pendingInline;
        volatile boolean destroyed;
        volatile int generation;

        Mount(Activity activity, ModuleRegistry reg, JSONObject media) {
            this.activity = activity;
            this.reg = reg;
            this.media = media;
            this.widgets = new ModuleWidgets(activity);
        }
    }

    private static final class InlineSlot {
        final Decl decl;
        final FrameLayout frame;
        ModulePage page;
        InlineHost host;
        boolean visible;
        volatile boolean destroyed;

        InlineSlot(Decl decl, FrameLayout frame) {
            this.decl = decl;
            this.frame = frame;
        }
    }

    /** 详情快照宿主：只给 media，不给播放控制与子插槽。 */
    private static final class DetailHostImpl implements DetailHost {
        private final Mount mount;

        DetailHostImpl(Mount mount) {
            this.mount = mount;
        }

        @Override
        public JSONObject media() {
            return copy(mount.media);
        }

        @Override
        public JSONObject playback() {
            return new JSONObject();
        }

        @Override
        public View descriptionHeader() {
            return null;
        }

        @Override
        public SlotHost slots() {
            return null;
        }

        @Override
        public PlayerSurface playerSurface() {
            return PlayerSurface.NONE;
        }

        @Override
        public void selectEpisode(int line, int episode) {
            Log.w(TAG, "selectEpisode ignored: detail.playback not provided");
        }

        @Override
        public void control(String action, long value) {
            Log.w(TAG, "control ignored: detail.playback not provided");
        }
    }

    /**
     * 内嵌页的 PageHost：selection 给影片快照、isInlineSlot 为 true，
     * openPage/openSheet 转独立页容器，request 随插槽销毁取消回调。
     * launch 无 Activity 结果回路（只启动、回调取消）、permissions 一律不授予，
     * navigation/slots/openMedia/listen 等保持 SDK 默认抛错，不假装。
     */
    private static final class InlineHost implements PageHost {
        private final Mount mount;
        private final Decl decl;
        private final ModuleRuntime.Loaded loaded;
        private final ExecutorService executor = Executors.newCachedThreadPool();
        private volatile boolean destroyed;

        InlineHost(Mount mount, Decl decl, ModuleRuntime.Loaded loaded) {
            this.mount = mount;
            this.decl = decl;
            this.loaded = loaded;
        }

        void close() {
            destroyed = true;
            executor.shutdownNow();
        }

        private boolean alive() {
            // 第一百零六刀：宿主 Activity 已退出/销毁时同样不弹不跳。
            return !destroyed && !mount.destroyed
                    && !mount.activity.isFinishing() && !mount.activity.isDestroyed();
        }

        @Override
        public Context context() {
            return mount.activity;
        }

        @Override
        public ModuleEnvironment environment() {
            return loaded.env;
        }

        @Override
        public String instanceId() {
            return mount.media.optString("id");
        }

        @Override
        public boolean isInlineSlot() {
            return true;
        }

        @Override
        public JSONObject selection() {
            return ModuleSlots.selection(mount.media);
        }

        @Override
        public Map<String, Integer> themeColors() {
            ModuleWidgets widgets = mount.widgets;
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
        public void openPage(String route, String instanceId) {
            open(route, instanceId, false);
        }

        @Override
        public void openSheet(String route, String instanceId) {
            open(route, instanceId, true);
        }

        private void open(String route, String instanceId, boolean sheet) {
            if (!alive()) return;
            try {
                TyModulePageActivity.pendingSelection = ModuleSlots.selection(mount.media);
                    Intent intent = new Intent(mount.activity, TyModulePageActivity.class);
                intent.putExtra("id", decl.item.id);
                intent.putExtra("route", route == null ? "" : route);
                intent.putExtra("instance", instanceId == null ? "" : instanceId);
                intent.putExtra("sheet", sheet);
                intent.putExtra("inline", false);
                mount.activity.startActivity(intent);
            } catch (Throwable e) {
                Log.w(TAG, "open page failed: " + decl.item.id + "/" + route, e);
            }
        }

        @Override
        public void back() {
            // 内嵌在详情里没有自己的页面栈，返回不关详情。
        }

        @Override
        public void openDetail(String sourceKey, String mediaId, String title, String poster) {
            if (alive()) VideoActivity.start(mount.activity, sourceKey, mediaId, title, poster);
        }

        @Override
        public void openContent(JSONObject item) {
            if (item == null || !alive()) return;
            try {
                if (ModuleContent.dispatchItem(mount.activity, item)) return;
            } catch (Throwable e) {
                Log.w(TAG, "openContent dispatch failed", e);
            }
            openDetail(item.optString("site"), item.optString("id"),
                    item.optString("title"), item.optString("poster"));
        }

        @Override
        public void play(String url, String title) {
            if (!alive()) return;
            if (TextUtils.isEmpty(url)) {
                message("播放地址为空");
                return;
            }
            VideoActivity.start(mount.activity, url);
        }

        @Override
        public void message(String text) {
            if (!alive() || text == null) return;
            mount.activity.runOnUiThread(() -> {
                if (alive())
                    Toast.makeText(mount.activity, text, Toast.LENGTH_SHORT).show();
            });
        }

        @Override
        public void image(String url, ImageView target) {
            if (target == null || TextUtils.isEmpty(url)) return;
            ImgUtil.load("", url, target);
        }

        @Override
        public void style(View view) {
            if (view == null) return;
            ModuleWidgets widgets = mount.widgets;
            Object tag = view.getTag();
            if (tag instanceof String name) {
                switch (name) {
                    case "theme:surface" -> view.setBackground(widgets.rounded(widgets.card, 12));
                    case "theme:action_primary" ->
                            view.setBackground(widgets.rounded(ModuleWidgets.RED, 12));
                    case "theme:control_row" -> view.setBackground(widgets.rounded(widgets.chip, 12));
                    case "theme:text_action" -> view.setBackgroundColor(Color.TRANSPARENT);
                    default -> {
                    }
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
        public PageWidgets widgets() {
            return mount.widgets;
        }

        @Override
        public VpnControl vpn() {
            throw new UnsupportedOperationException("VPN 不接");
        }

        @Override
        public void launch(Intent intent, Consumer<ExternalResult> result) {
            // 第一百刀同款拦截：vodplus://module 安装深链接回天扬，不外发给影视➕。
            android.net.Uri data = intent == null ? null : intent.getData();
            if (data != null && "vodplus".equals(data.getScheme())
                    && "module".equals(data.getHost())) {
                Intent install = new Intent(mount.activity, TyModuleActivity.class);
                install.setData(data);
                intent = install;
            }
            try {
                mount.activity.startActivity(intent);
            } catch (Throwable e) {
                if (result != null)
                    result.accept(new ExternalResult(Activity.RESULT_CANCELED, null));
                throw e instanceof RuntimeException runtime ? runtime
                        : new IllegalStateException(e);
            }
            // 内嵌宿主没有 Activity 结果回路，启动后按取消回调，模块自行降级。
            if (result != null && alive())
                mount.activity.runOnUiThread(() -> {
                    if (alive())
                        result.accept(new ExternalResult(Activity.RESULT_CANCELED, null));
                });
        }

        @Override
        public void permissions(String[] permissions, Consumer<Map<String, Boolean>> result) {
            Map<String, Boolean> granted = new HashMap<>();
            if (permissions != null) for (String permission : permissions)
                granted.put(permission, false);
            if (result != null) result.accept(granted);
        }

        @Override
        public void dialog(String title, View content, String action, Runnable confirm) {
            if (!alive()) return;
            mount.activity.runOnUiThread(() -> {
                if (!alive()) return;
                AlertDialog.Builder builder = new AlertDialog.Builder(mount.activity)
                        .setTitle(title);
                if (content != null) {
                    if (content.getParent() instanceof ViewGroup parent)
                        parent.removeView(content);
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
            });
        }

        @Override
        public void choose(String title, String[] items, IntConsumer result) {
            if (!alive()) return;
            mount.activity.runOnUiThread(() -> {
                if (!alive()) return;
                ModuleDialogs.show(new AlertDialog.Builder(mount.activity)
                        .setTitle(title)
                        .setItems(items, (d, w) -> {
                            if (result != null) result.accept(w);
                        })
                        );
            });
        }

        @Override
        public void actions(String title, String[] items, Drawable[] icons,
                            IntConsumer result) {
            choose(title, items, result);
        }

        @Override
        public <T> void request(Callable<T> action, Consumer<T> success,
                                Consumer<Throwable> failure) {
            if (!alive()) return;
            try {
                executor.execute(() -> {
                    try {
                        T value = action.call();
                        mount.activity.runOnUiThread(() -> {
                            if (alive() && success != null) success.accept(value);
                        });
                    } catch (Throwable e) {
                        mount.activity.runOnUiThread(() -> {
                            if (alive() && failure != null) failure.accept(e);
                        });
                    }
                });
            } catch (Throwable e) {
                // 线程池已随销毁关闭，迟到请求直接丢弃。
                Log.w(TAG, "request rejected: " + decl.item.id, e);
            }
        }
    }
}
