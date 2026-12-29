package com.cfty.tv.modules;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.widget.Toast;

import androidx.core.content.pm.ShortcutInfoCompat;
import androidx.core.content.pm.ShortcutManagerCompat;
import androidx.core.graphics.drawable.IconCompat;

import com.cfty.tv.lx.LxActivity;
import com.fongmi.android.tv.R;
import com.fongmi.android.tv.api.config.LiveConfig;
import com.fongmi.android.tv.ui.activity.HistoryActivity;
import com.fongmi.android.tv.ui.activity.HomeActivity;
import com.fongmi.android.tv.ui.activity.LiveActivity;
import com.fongmi.android.tv.ui.activity.SearchActivity;
import com.fongmi.vodplus.module.ModuleEntry;
import com.fongmi.vodplus.module.ModuleTab;
import com.fongmi.vodplus.module.navigation.NavigationEntry;
import com.fongmi.vodplus.module.navigation.NavigationHost;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.File;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.List;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;

/**
 * 第一百零三刀：皮肤互斥/默认首页、底栏模块标签、NavigationHost、
 * 桌面快捷与动态快捷方式的宿主实现。
 *
 * 底栏是 Material BottomNavigationView，上限 5 项且已被官方五格
 * （点播/直播/音乐/应用/设置）占满，不能加第 6 项。模块 tabs()
 * 声明的标签由用户在模块详情里开关，开启后长按底栏「应用」弹出
 * 已启用模块标签列表点开对应 route；详情开关文案写清这个入口。
 * 皮肤只接管它自己的页面，不改红白/黑色主题与壁纸。
 */
public final class ModuleHost103 {

    public static final String EXTRA_ORIGINAL_HOME = "ty_original_home";
    private static final String PREFS = "ty_module_host";
    private static volatile boolean skinJumpDone;
    private static final java.util.Set<String> BACKFILLED =
            java.util.concurrent.ConcurrentHashMap.newKeySet();

    private ModuleHost103() { }

    // ---- 注册表兜底回填（旧装模块没有 103 字段时读包内 manifest） ----

    /**
     * 旧装模块的 homeRoute/skinExclusive/icon/sdk 未持久化时，
     * 读 .vpm 内 manifest.json 回填一次并落盘；新装模块安装时已写，
     * host103 标记为真直接跳过。每进程每模块只查一次。
     */
    static void ensure(Context context, ModuleRegistry reg) {
        boolean changed = false;
        for (ModuleRegistry.Item item : reg.items()) {
            if (item.host103 && item.host104 && item.host105) continue;
            if (!BACKFILLED.add(item.id + ":" + item.digest)) continue;
            try {
                File archive = reg.archive(item);
                if (archive.isFile()) {
                    try (ZipFile zip = new ZipFile(archive)) {
                        ZipEntry entry = zip.getEntry("manifest.json");
                        if (entry != null) {
                            try (InputStream in = zip.getInputStream(entry)) {
                                java.io.ByteArrayOutputStream buffer =
                                        new java.io.ByteArrayOutputStream();
                                byte[] chunk = new byte[8192];
                                for (int n; (n = in.read(chunk)) >= 0; )
                                    buffer.write(chunk, 0, n);
                                JSONObject json = new JSONObject(new String(
                                        buffer.toByteArray(),
                                        java.nio.charset.StandardCharsets.UTF_8));
                                item.homeRoute = json.optString("homeRoute", "").trim();
                                item.icon = json.optString("icon", "").trim();
                                item.sdk = json.optInt("sdk", item.sdk);
                                if (item.desktopRoute == null || item.desktopRoute.isEmpty())
                                    item.desktopRoute = json.optString("desktopRoute", "").trim();
                                // 与 ModuleSkin.resolve 一致：sdk>=10、入口非空、
                                // homeRoute 非空即占用完整皮肤互斥名额。
                                item.skinExclusive = item.sdk >= 10
                                        && item.entry != null && !item.entry.isEmpty()
                                        && !item.homeRoute.isEmpty();
                                item.description = json.optString("description", "").trim();
                                item.developer = json.optString("developer", "").trim();
                                item.abi = json.optString("abi", "").trim();
                                item.website = json.optString("website", "").trim();
                                // 第一百零五刀：categories/tags 声明回填，标签动态生成用。
                                StringBuilder cats = new StringBuilder();
                                for (String field : new String[]{"categories", "tags"}) {
                                    JSONArray arr = json.optJSONArray(field);
                                    if (arr == null) continue;
                                    for (int i = 0; i < arr.length(); i++) {
                                        String v = arr.optString(i, "").trim();
                                        if (!v.isEmpty()) {
                                            if (cats.length() > 0) cats.append(",");
                                            cats.append(v);
                                        }
                                    }
                                }
                                item.categories = cats.toString();
                            }
                        }
                    }
                }
            } catch (Throwable e) {
                android.util.Log.w("TyModule", item.id + " backfill failed", e);
            }
            item.host103 = true;
            item.host104 = true;
            item.host105 = true;
            changed = true;
        }
        if (changed) reg.save();
    }

    /** 模块加载后把 tabs() 声明持久化，导航/长按列表免每次加载模块。 */
    static void captureTabs(ModuleRegistry reg, ModuleRegistry.Item item, ModuleEntry entry) {
        try {
            List<ModuleTab> tabs = entry.tabs();
            JSONArray array = new JSONArray();
            if (tabs != null) for (ModuleTab tab : tabs) {
                if (tab == null || tab.route == null) continue;
                JSONObject o = new JSONObject();
                o.put("id", tab.id == null ? tab.route : tab.id);
                o.put("title", tab.title == null ? tab.route : tab.title);
                o.put("route", tab.route);
                o.put("iconPath", tab.iconPath == null ? "" : tab.iconPath);
                array.put(o);
            }
            String json = array.toString();
            if (!json.equals(item.tabsJson) || !item.tabsKnown) {
                item.tabsJson = json;
                item.tabsKnown = true;
                reg.save();
            }
        } catch (Throwable e) {
            android.util.Log.w("TyModule", item.id + " tabs() failed", e);
        }
    }

    static List<ModuleTab> tabsOf(ModuleRegistry.Item item) {
        List<ModuleTab> tabs = new ArrayList<>();
        try {
            JSONArray array = new JSONArray(
                    item.tabsJson == null || item.tabsJson.isEmpty() ? "[]" : item.tabsJson);
            for (int i = 0; i < array.length(); i++) {
                JSONObject o = array.getJSONObject(i);
                tabs.add(new ModuleTab(o.optString("id"), o.optString("title"),
                        o.optString("route"), o.optString("iconPath")));
            }
        } catch (Throwable ignored) {
        }
        return tabs;
    }

    // ---- 皮肤互斥与默认首页 ----

    private static SharedPreferences prefs(Context context) {
        return context.getApplicationContext().getSharedPreferences(PREFS, Context.MODE_PRIVATE);
    }

    static String defaultHomeId(Context context) {
        return prefs(context).getString("default_home_id", "");
    }

    static void setDefaultHomeId(Context context, String moduleId) {
        prefs(context).edit().putString("default_home_id",
                moduleId == null ? "" : moduleId).apply();
        refreshShortcuts(context);
    }

    /** 当前默认皮肤：已启用且声明完整皮肤才算，停用/卸载后返回 null 回官方。 */
    static ModuleRegistry.Item defaultSkin(Context context, ModuleRegistry reg) {
        ensure(context, reg);
        String id = defaultHomeId(context);
        if (id == null || id.isEmpty()) return null;
        ModuleRegistry.Item item = reg.find(id);
        if (item == null || !item.enabled || !item.skinExclusive
                || item.homeRoute == null || item.homeRoute.isEmpty()) return null;
        return item;
    }

    /** 已启用的另一套完整皮肤（互斥冲突对象），没有返回 null。 */
    static ModuleRegistry.Item enabledSkinOther(ModuleRegistry reg, String excludeId) {
        for (ModuleRegistry.Item item : reg.items()) {
            if (item.enabled && item.skinExclusive && !item.id.equals(excludeId)) return item;
        }
        return null;
    }

    /**
     * 冷启动皮肤跳转：默认皮肤已启用且非「原始首页」入口时，
     * 每进程只跳一次到皮肤页；返回键回官方首页，不循环。
     * 调用方（HomeActivity）只在冷启动、普通启动入口时调用。
     */
    public static boolean maybeJumpToSkin(Activity activity, Intent intent) {
        if (skinJumpDone) return false;
        if (intent != null && intent.getBooleanExtra(EXTRA_ORIGINAL_HOME, false)) {
            // 桌面长按「原始首页」临时恢复：本进程不再跳皮肤，默认选择不变。
            skinJumpDone = true;
            intent.removeExtra(EXTRA_ORIGINAL_HOME);
            return false;
        }
        String action = intent == null ? null : intent.getAction();
        if (action != null && !Intent.ACTION_MAIN.equals(action)) return false;
        ModuleRegistry reg = new ModuleRegistry(activity);
        ModuleRegistry.Item skin = defaultSkin(activity, reg);
        if (skin == null) return false;
        skinJumpDone = true;
        Intent page = new Intent(activity, TyModulePageActivity.class);
        page.putExtra("id", skin.id);
        page.putExtra("route", skin.homeRoute);
        page.putExtra("instance", "");
        page.putExtra("ty_skin_home", true);
        activity.startActivity(page);
        return true;
    }

    // ---- 底栏模块标签（长按「应用」弹出） ----

    /** 长按底栏「应用」：列出已启用且开关打开的模块标签，点开对应 route。 */
    public static void showModuleTabs(Activity activity) {
        if (activity == null || activity.isFinishing() || activity.isDestroyed()) return;
        ModuleRegistry reg = new ModuleRegistry(activity);
        ensure(activity, reg);
        List<ModuleRegistry.Item> candidates = new ArrayList<>();
        for (ModuleRegistry.Item item : reg.items()) {
            if (!item.enabled) continue;
            String pos = item.effectiveEntryPos();
            if ("bottom".equals(pos) || "more".equals(pos)) candidates.add(item);
        }
        if (candidates.isEmpty()) {
            Toast.makeText(activity,
                    "还没有模块入口。在应用页「模块插件」长按模块，把入口位置设为「更多菜单」或「底栏标签」后，长按底栏「应用」就能在这里打开。",
                    Toast.LENGTH_LONG).show();
            return;
        }
        // tabs 声明可能还没持久化（旧装模块未加载过），后台补抓再弹窗。
        new Thread(() -> {
            List<String> labels = new ArrayList<>();
            List<Intent> intents = new ArrayList<>();
            for (ModuleRegistry.Item item : candidates) {
                if ("more".equals(item.effectiveEntryPos())) {
                    labels.add(item.name);
                    Intent page = new Intent(activity, TyModulePageActivity.class);
                    page.putExtra("id", item.id);
                    page.putExtra("route", item.desktopRoute == null ? "" : item.desktopRoute);
                    page.putExtra("instance", "");
                    intents.add(page);
                    continue;
                }
                if (tabsOf(item).isEmpty()) {
                    try {
                        ModuleRuntime.load(activity, reg, item);
                    } catch (Throwable ignored) {
                    }
                }
                for (ModuleTab tab : tabsOf(item)) {
                    labels.add(item.name + " · " + tab.title);
                    Intent page = new Intent(activity, TyModulePageActivity.class);
                    page.putExtra("id", item.id);
                    page.putExtra("route", tab.route);
                    page.putExtra("instance", "");
                    intents.add(page);
                }
            }
            activity.runOnUiThread(() -> {
                if (activity.isFinishing() || activity.isDestroyed()) return;
                if (labels.isEmpty()) {
                    Toast.makeText(activity, "这些模块没有可打开的入口",
                            Toast.LENGTH_LONG).show();
                    return;
                }
                ModuleDialogs.show(new AlertDialog.Builder(activity)
                        .setTitle("模块入口")
                        .setItems(labels.toArray(new String[0]),
                                (dialog, which) -> activity.startActivity(intents.get(which)))
                        .setNegativeButton("取消", null)
                        );
            });
        }).start();
    }

    // ---- NavigationHost ----

    static NavigationHost navigation(Activity activity, ModuleRegistry.Item current,
                                     String currentRoute) {
        return new NavigationHost() {
            @Override
            public List<NavigationEntry> entries() {
                List<NavigationEntry> entries = new ArrayList<>();
                entries.add(new NavigationEntry("host.home", "原始首页", "", "", false));
                entries.add(new NavigationEntry("host.vod", "点播", "", "", false));
                entries.add(new NavigationEntry("host.live", "直播", "", "", false));
                entries.add(new NavigationEntry("host.music", "音乐", "", "", false));
                entries.add(new NavigationEntry("host.app", "应用", "", "", false));
                entries.add(new NavigationEntry("host.settings", "设置", "", "", false));
                entries.add(new NavigationEntry("host.modules", "扩展模块", "", "", false));
                entries.add(new NavigationEntry("host.search", "搜索", "", "", false));
                entries.add(new NavigationEntry("host.history", "历史", "", "", false));
                ModuleRegistry reg = new ModuleRegistry(activity);
                ensure(activity, reg);
                for (ModuleRegistry.Item item : reg.items()) {
                    if (!item.enabled || !"bottom".equals(item.effectiveEntryPos())) continue;
                    for (ModuleTab tab : tabsOf(item)) {
                        boolean selected = item.id.equals(current.id)
                                && tab.route.equals(currentRoute);
                        entries.add(new NavigationEntry(
                                "module:" + item.id + ":" + tab.id,
                                tab.title, item.id, tab.iconPath, selected));
                    }
                }
                return entries;
            }

            @Override
            public void open(String id) {
                if (id == null) return;
                switch (id) {
                    case "host.home", "host.vod" -> openOfficial(0);
                    case "host.settings" -> openOfficial(1);
                    case "host.live" -> LiveActivity.start(activity);
                    case "host.music" -> LxActivity.start(activity);
                    case "host.app" -> com.cfty.tv.app.TyAppActivity.start(activity);
                    case "host.modules" ->
                            activity.startActivity(new Intent(activity, TyModuleActivity.class));
                    case "host.search" -> SearchActivity.start(activity);
                    case "host.history" -> HistoryActivity.start(activity);
                    default -> {
                        if (id.startsWith("module:")) openModuleTab(id);
                    }
                }
            }

            private void openOfficial(int position) {
                Intent home = new Intent(activity, HomeActivity.class);
                home.addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP
                        | Intent.FLAG_ACTIVITY_SINGLE_TOP);
                home.putExtra(HomeActivity.EXTRA_NAV_POSITION, position);
                activity.startActivity(home);
            }

            private void openModuleTab(String entryId) {
                String[] parts = entryId.split(":", 3);
                if (parts.length < 3) return;
                ModuleRegistry reg = new ModuleRegistry(activity);
                ensure(activity, reg);
                ModuleRegistry.Item item = reg.find(parts[1]);
                if (item == null || !item.enabled) {
                    Toast.makeText(activity, "模块已停用或卸载", Toast.LENGTH_SHORT).show();
                    return;
                }
                for (ModuleTab tab : tabsOf(item)) {
                    if (tab.id.equals(parts[2])) {
                        Intent page = new Intent(activity, TyModulePageActivity.class);
                        page.putExtra("id", item.id);
                        page.putExtra("route", tab.route);
                        page.putExtra("instance", "");
                        activity.startActivity(page);
                        return;
                    }
                }
            }

            @Override
            public void openLive(String group, String channel) {
                Intent live = new Intent(activity, LiveActivity.class);
                live.putExtra("empty", LiveConfig.isEmpty());
                live.putExtra("ty_group", group == null ? "" : group);
                live.putExtra("ty_channel", channel == null ? "" : channel);
                activity.startActivity(live);
            }

            /** 回官方首页：皮肤 custom 导航下随时能回点播/设置/模块管理。 */
            @Override
            public void showAll() {
                openOfficial(0);
            }

            @Override
            public boolean isDefaultHome() {
                return current.id.equals(defaultHomeId(activity));
            }

            @Override
            public void setDefaultHome(boolean enabled) {
                ModuleRegistry reg = new ModuleRegistry(activity);
                ensure(activity, reg);
                ModuleRegistry.Item item = reg.find(current.id);
                if (!enabled) {
                    if (current.id.equals(defaultHomeId(activity)))
                        setDefaultHomeId(activity, "");
                    return;
                }
                if (item == null || !item.skinExclusive)
                    throw new UnsupportedOperationException("只有完整皮肤模块可以设为默认首页");
                if (!item.enabled)
                    throw new IllegalStateException("先在模块插件页启用这个皮肤，再设为默认首页");
                setDefaultHomeId(activity, item.id);
            }
        };
    }

    // ---- 桌面快捷与动态快捷方式 ----

    /**
     * 添加到桌面：route 取 desktopRoute，无则 tabs 首个，再无则空 route。
     * 图标优先模块 icon（包内 assets 图片），取不到用应用图标。
     * 点击经 TyModuleActivity 中转（页面 Activity 不对外导出），
     * 模块已卸载/停用时中转页提示，不崩。
     */
    static void requestDesktopShortcut(Activity activity, ModuleRegistry reg,
                                       ModuleRegistry.Item item) {
        // 第一百零六刀：添加桌面常在后台加载后回调，页面已销毁不再 Toast。
        if (activity == null || activity.isFinishing() || activity.isDestroyed()) return;
        ensure(activity, reg);
        String route = item.desktopRoute == null ? "" : item.desktopRoute;
        if (route.isEmpty()) {
            List<ModuleTab> tabs = tabsOf(item);
            if (!tabs.isEmpty()) route = tabs.get(0).route;
        }
        Intent target = new Intent(activity, TyModuleActivity.class);
        target.setAction(Intent.ACTION_VIEW);
        target.putExtra("open_module_id", item.id);
        target.putExtra("open_module_route", route);
        target.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TOP);
        ShortcutInfoCompat info = new ShortcutInfoCompat.Builder(
                activity, "module:" + item.id)
                .setShortLabel(item.name)
                .setLongLabel(item.name)
                .setIcon(moduleIcon(activity, reg, item))
                .setIntent(target)
                .build();
        boolean ok = ShortcutManagerCompat.requestPinShortcut(activity, info, null);
        Toast.makeText(activity, ok ? "已请求添加「" + item.name + "」到桌面，请在桌面确认"
                : "当前桌面不支持添加快捷方式", Toast.LENGTH_LONG).show();
    }

    private static IconCompat moduleIcon(Context context, ModuleRegistry reg,
                                         ModuleRegistry.Item item) {
        try {
            String icon = item.icon == null ? "" : item.icon.trim();
            if (!icon.isEmpty() && !icon.startsWith("http://") && !icon.startsWith("https://")) {
                File file = new File(reg.root(item), icon);
                if (file.isFile()) {
                    Bitmap bitmap = BitmapFactory.decodeFile(file.getPath());
                    if (bitmap != null) return IconCompat.createWithBitmap(bitmap);
                }
            }
        } catch (Throwable ignored) {
        }
        return IconCompat.createWithResource(context, R.mipmap.ic_launcher);
    }

    /**
     * 动态快捷方式（长按应用图标）：「原始首页」带 extra 跳过皮肤，
     * 「扩展模块」进模块管理。默认皮肤变化/启停/安装卸载后刷新。
     */
    public static void refreshShortcuts(Context context) {
        try {
            Context app = context.getApplicationContext();
            Intent original = new Intent(app, HomeActivity.class);
            original.setAction(Intent.ACTION_VIEW);
            original.putExtra(EXTRA_ORIGINAL_HOME, true);
            original.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TOP);
            ShortcutInfoCompat originalInfo = new ShortcutInfoCompat.Builder(app, "ty_original_home")
                    .setShortLabel("原始首页")
                    .setLongLabel("原始首页（临时跳过皮肤）")
                    .setIcon(IconCompat.createWithResource(app, R.mipmap.ic_launcher))
                    .setIntent(original)
                    .build();
            Intent modules = new Intent(app, TyModuleActivity.class);
            modules.setAction(Intent.ACTION_VIEW);
            modules.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TOP);
            ShortcutInfoCompat modulesInfo = new ShortcutInfoCompat.Builder(app, "ty_modules")
                    .setShortLabel("扩展模块")
                    .setLongLabel("扩展模块管理")
                    .setIcon(IconCompat.createWithResource(app, R.mipmap.ic_launcher))
                    .setIntent(modules)
                    .build();
            ShortcutManagerCompat.setDynamicShortcuts(app,
                    java.util.Arrays.asList(originalInfo, modulesInfo));
        } catch (Throwable e) {
            android.util.Log.w("TyModule", "refresh shortcuts failed", e);
        }
    }
}
