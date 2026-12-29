package com.cfty.tv.modules;

import android.content.Context;

import com.fongmi.android.tv.api.config.VodConfig;
import com.fongmi.android.tv.bean.Site;
import com.fongmi.vodplus.module.ModuleSource;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.File;
import java.io.FileOutputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;

/**
 * 第九十九刀：HostServices.registerSource/removeSource 落地。
 * 注册信息持久化到 files/modules/sources.json，冷启动站表追加时只读清单、
 * 不加载模块代码；真正点开站源时引擎分发才加载模块。站 key 用协议约定
 * module:<模块ID>:<实例ID>（Emby 等模块 openDetail 传的正是这个键）。
 * 停用模块的站源不进站表，卸载删除其全部注册；账号凭据不在这里，
 * 仍归模块私有数据目录。
 */
final class ModuleSources {

    private static List<ModuleSource> cache;
    private static long cacheStamp = -1;

    private ModuleSources() {
    }

    private static File file(Context ctx) {
        File dir = new File(ctx.getApplicationContext().getFilesDir(), "modules");
        dir.mkdirs();
        return new File(dir, "sources.json");
    }

    static synchronized void register(Context ctx, ModuleSource source) {
        if (source == null || empty(source.moduleId) || empty(source.instanceId)
                || empty(source.api)) {
            throw new IllegalArgumentException("模块站源缺少 moduleId/instanceId/api");
        }
        List<ModuleSource> all = new ArrayList<>(load(ctx));
        all.removeIf(s -> s.moduleId.equals(source.moduleId)
                && s.instanceId.equals(source.instanceId));
        all.add(source);
        save(ctx, all);
        syncSites(ctx);
    }

    static synchronized void remove(Context ctx, String moduleId, String instanceId) {
        List<ModuleSource> all = new ArrayList<>(load(ctx));
        if (all.removeIf(s -> s.moduleId.equals(moduleId)
                && (instanceId == null || s.instanceId.equals(instanceId)))) {
            save(ctx, all);
        }
        syncSites(ctx);
    }

    static synchronized void removeModule(Context ctx, String moduleId) {
        remove(ctx, moduleId, null);
    }

    /** 启用模块的注册站源转 Site（type=3 走 Spider 链：分类/详情/搜索/播放）。 */
    static synchronized List<Site> sites(Context ctx) {
        ModuleRegistry reg = new ModuleRegistry(ctx);
        List<Site> out = new ArrayList<>();
        for (ModuleSource source : load(ctx)) {
            ModuleRegistry.Item item = reg.find(source.moduleId);
            if (item == null || !item.enabled || !"vod".equals(item.effectiveEntryPos())) continue;
            Site site = new Site();
            site.setKey(key(source));
            site.setName(empty(source.name) ? source.instanceId : source.name);
            site.setApi(source.api);
            site.setExt(source.extension == null ? "" : source.extension);
            site.setType(3);
            site.setSearchable(1);
            site.setChangeable(1);
            out.add(site);
        }
        return out;
    }

    static String key(ModuleSource source) {
        return "module:" + source.moduleId + ":" + source.instanceId;
    }

    /** 注册变化后同步当前站表；站表未加载时 VodConfig 侧自动跳过。 */
    static void syncSites(Context ctx) {
        try {
            VodConfig.get().syncModuleSites();
        } catch (Throwable ignored) {
            // 点播未就绪不挡注册，initSite 时会追加。
        }
    }

    private static List<ModuleSource> load(Context ctx) {
        File file = file(ctx);
        long stamp = file.isFile() ? file.lastModified() * 31 + file.length() : 0;
        if (cache != null && stamp == cacheStamp) return cache;
        List<ModuleSource> out = new ArrayList<>();
        try {
            if (file.isFile()) {
                JSONArray array = new JSONArray(
                        new String(ModuleRegistry.read(file), StandardCharsets.UTF_8));
                for (int i = 0; i < array.length(); i++) {
                    JSONObject o = array.getJSONObject(i);
                    out.add(new ModuleSource(o.optString("moduleId"),
                            o.optString("instanceId"), o.optString("name"),
                            o.optString("api"), o.optString("extension")));
                }
            }
        } catch (Exception ignored) {
            out.clear();
        }
        cache = out;
        cacheStamp = stamp;
        return out;
    }

    private static void save(Context ctx, List<ModuleSource> all) {
        try {
            JSONArray array = new JSONArray();
            for (ModuleSource s : all) {
                JSONObject o = new JSONObject();
                o.put("moduleId", s.moduleId);
                o.put("instanceId", s.instanceId);
                o.put("name", s.name == null ? "" : s.name);
                o.put("api", s.api);
                o.put("extension", s.extension == null ? "" : s.extension);
                array.put(o);
            }
            File file = file(ctx);
            File tmp = new File(file.getParentFile(), "sources.tmp");
            try (FileOutputStream out = new FileOutputStream(tmp)) {
                out.write(array.toString().getBytes(StandardCharsets.UTF_8));
            }
            if (!tmp.renameTo(file)) {
                try (FileOutputStream out = new FileOutputStream(file)) {
                    out.write(array.toString().getBytes(StandardCharsets.UTF_8));
                }
                tmp.delete();
            }
            cache = new ArrayList<>(all);
            cacheStamp = file.lastModified() * 31 + file.length();
        } catch (Exception e) {
            throw new IllegalStateException("模块站源保存失败", e);
        }
    }

    private static boolean empty(String value) {
        return value == null || value.trim().isEmpty();
    }
}
