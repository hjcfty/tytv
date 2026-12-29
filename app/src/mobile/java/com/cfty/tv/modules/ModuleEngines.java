package com.cfty.tv.modules;

import android.content.Context;
import android.util.Log;

import com.fongmi.android.tv.App;
import com.fongmi.android.tv.bean.Site;
import com.fongmi.vodplus.module.CrawlerEngine;
import com.fongmi.vodplus.module.SourceRequest;
import com.github.catvod.crawler.Spider;

import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * 第九十九刀：模块引擎分发，接点播主链路。main 源集经 ModuleBridge 反射调用本类
 * （方法签名只用 main 类型，R8 已保 com.cfty.**）。
 *
 * 加载顺序（不破坏现有源）：cat → py → js → csp(jar) → 模块引擎 → SpiderNull；
 * html 源走 WebHome 不问引擎。引擎只处理其 supports() 声明的 api，逐个启用模块
 * 按注册顺序问：supports 抛错跳过、create 返回 null 继续下一个、create 抛错记录后
 * 继续，最终无人接管回 SpiderNull，原错误流程不变。
 * Spider 类型身份：com.github.catvod.crawler.Spider 与 spider-api.jar 同包同签名
 * （第九十九刀已补 commentContent/recommendContent/getLogo），模块类加载器父共享
 * com.github.catvod.*，返回的 Spider 与宿主同一 Class，可直接进分类/详情/搜索/播放。
 */
public final class ModuleEngines {

    private static final String TAG = "TyModuleEngine";
    /** slot(namespace@@@key) -> Spider，与现有 loader 同槽位键形。 */
    private static final Map<String, Spider> SPIDERS = new ConcurrentHashMap<>();
    private static final Map<String, String> OWNERS = new ConcurrentHashMap<>();

    private ModuleEngines() {
    }

    private static Context app() {
        return App.get();
    }

    public static Spider createSpider(String namespace, String key, String api,
                                      String ext, String jar) {
        String slot = namespace == null || namespace.isEmpty() ? key : namespace + "@@@" + key;
        Spider cached = SPIDERS.get(slot);
        if (cached != null) {
            String owner = OWNERS.get(slot);
            ModuleRegistry.Item item = owner == null ? null
                    : new ModuleRegistry(app()).find(owner);
            if (item != null && item.enabled) return cached;
            // 模块已停用/卸载：销毁缓存，不再分发。
            SPIDERS.remove(slot);
            OWNERS.remove(slot);
            destroyQuietly(cached);
        }
        SourceRequest request = new SourceRequest(key, api, ext, jar, "");
        ModuleRegistry reg = new ModuleRegistry(app());
        for (ModuleRegistry.Item item : reg.items()) {
            if (!item.enabled || !item.isEngine() || item.entry == null || item.entry.isEmpty())
                continue;
            try {
                ModuleRuntime.Loaded loaded = ModuleRuntime.loadFull(app(), reg, item);
                CrawlerEngine engine = ModuleRuntime.engineOf(loaded);
                if (engine == null) continue;
                boolean supports;
                try {
                    supports = engine.supports(request);
                } catch (Throwable e) {
                    Log.w(TAG, item.id + " supports failed api=" + api, e);
                    continue;
                }
                if (!supports) continue;
                Spider spider;
                try {
                    spider = engine.create(request);
                } catch (Throwable e) {
                    Log.w(TAG, item.id + " create failed api=" + api, e);
                    continue;
                }
                if (spider == null) continue;
                spider.siteKey = key;
                try {
                    spider.init(loaded.env.context(), ext == null ? "" : ext);
                } catch (Throwable e) {
                    Log.w(TAG, item.id + " spider init failed key=" + key, e);
                    destroyQuietly(spider);
                    continue;
                }
                SPIDERS.put(slot, spider);
                OWNERS.put(slot, item.id);
                return spider;
            } catch (Throwable e) {
                // 模块加载失败不挡其他模块与原流程。
                Log.w(TAG, item.id + " load failed", e);
            }
        }
        return null;
    }

    public static List<Site> moduleSites() {
        return ModuleSources.sites(app());
    }

    public static Site moduleSite(String key) {
        if (key == null) return null;
        for (Site site : moduleSites()) if (key.equals(site.getKey())) return site;
        return null;
    }

    /** 现有配置解析失败时才被调用；第一个返回非空 JSON 的引擎接管。 */
    public static String normalizeConfig(String content, String sourceUrl) {
        ModuleRegistry reg = new ModuleRegistry(app());
        for (ModuleRegistry.Item item : reg.items()) {
            if (!item.enabled || !item.isEngine() || item.entry == null || item.entry.isEmpty())
                continue;
            try {
                CrawlerEngine engine = ModuleRuntime.engineOf(
                        ModuleRuntime.loadFull(app(), reg, item));
                if (engine == null) continue;
                String normalized = engine.normalizeConfig(content, sourceUrl);
                if (normalized != null && !normalized.trim().isEmpty()) return normalized;
            } catch (Throwable e) {
                Log.w(TAG, item.id + " normalizeConfig failed", e);
            }
        }
        return null;
    }

    /** 配置清理：销毁缓存 Spider 并通知已加载引擎 clear（不为清理新加载模块）。 */
    public static void clearEngines() {
        for (Spider spider : SPIDERS.values()) destroyQuietly(spider);
        SPIDERS.clear();
        OWNERS.clear();
        for (ModuleRuntime.Loaded loaded : ModuleRuntime.loadedAll()) {
            CrawlerEngine engine = ModuleRuntime.engineOf(loaded);
            if (engine == null) continue;
            try {
                engine.clear();
            } catch (Throwable e) {
                Log.w(TAG, loaded.item.id + " engine clear failed", e);
            }
        }
    }

    /** 停用/卸载/换版某模块：销毁它的缓存 Spider 并 release。 */
    static void evictModule(String moduleId) {
        for (Map.Entry<String, String> e : OWNERS.entrySet()) {
            if (!moduleId.equals(e.getValue())) continue;
            Spider spider = SPIDERS.remove(e.getKey());
            OWNERS.remove(e.getKey());
            destroyQuietly(spider);
            ModuleRuntime.Loaded loaded = ModuleRuntime.loaded(moduleId);
            CrawlerEngine engine = ModuleRuntime.engineOf(loaded);
            if (engine != null) {
                try {
                    engine.release(e.getKey());
                } catch (Throwable ignored) {
                }
            }
        }
    }

    public static void recent(String key) {
        for (ModuleRuntime.Loaded loaded : ModuleRuntime.loadedAll()) {
            CrawlerEngine engine = ModuleRuntime.engineOf(loaded);
            if (engine == null) continue;
            try {
                engine.recent(key);
            } catch (Throwable ignored) {
            }
        }
    }

    /**
     * 点播配置就绪后通知声明 lifecycle 的启用模块 onHostReady，每进程每版本一次。
     * 在配置加载线程调用（工作线程，符合 SDK 约定）；失败只记录不挡点播。
     * 第九十七/九十八刀已装模块注册表没有 lifecycle 字段，默认 false，
     * 重装/更新后才会被主动通知；页面与引擎按需加载不受影响。
     */
    public static void hostReady() {
        ModuleRegistry reg = new ModuleRegistry(app());
        for (ModuleRegistry.Item item : reg.items()) {
            if (!item.enabled || !item.lifecycle || item.entry == null || item.entry.isEmpty())
                continue;
            if (!ModuleRuntime.markReady(item)) continue;
            try {
                ModuleRuntime.load(app(), reg, item).onHostReady();
            } catch (Throwable e) {
                ModuleRuntime.clearReady(item.id);
                Log.w(TAG, item.id + " onHostReady failed", e);
            }
        }
    }

    private static void destroyQuietly(Spider spider) {
        if (spider == null) return;
        try {
            spider.destroy();
        } catch (Throwable ignored) {
        }
    }
}
