package com.fongmi.android.tv.api.loader;

import com.fongmi.android.tv.bean.Site;
import com.github.catvod.crawler.Spider;
import com.github.catvod.crawler.SpiderDebug;

import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.util.Collections;
import java.util.List;

/**
 * 第九十九刀：模块引擎桥。模块运行时只在 mobile 源集（com.cfty.tv.modules），
 * main 源集（leanback 也编译）不能直接引用，故反射调用 mobile 的 ModuleEngines。
 * leanback 或模块运行时缺失时全部返回空值，调用方回退原有流程（SpiderNull/无模块站），
 * 现有 py/js/html/csp/cat 源的加载顺序与行为不变。
 */
public final class ModuleBridge {

    private static final String TARGET = "com.cfty.tv.modules.ModuleEngines";
    private static volatile Class<?> target;
    private static volatile boolean absent;

    private ModuleBridge() {
    }

    private static Method method(String name, Class<?>... types) {
        if (absent) return null;
        try {
            Class<?> clazz = target;
            if (clazz == null) {
                clazz = Class.forName(TARGET);
                target = clazz;
            }
            return clazz.getMethod(name, types);
        } catch (ClassNotFoundException e) {
            absent = true;
            return null;
        } catch (Throwable e) {
            SpiderDebug.log("module-bridge", "lookup failed method=%s error=%s", name, e.toString());
            return null;
        }
    }

    private static Object call(String name, Class<?>[] types, Object... args) {
        Method method = method(name, types);
        if (method == null) return null;
        try {
            return method.invoke(null, args);
        } catch (InvocationTargetException e) {
            SpiderDebug.log("module-bridge", "call failed method=%s error=%s", name,
                    String.valueOf(e.getCause()));
            return null;
        } catch (Throwable e) {
            SpiderDebug.log("module-bridge", "call failed method=%s error=%s", name, e.toString());
            return null;
        }
    }

    /** 现有类型（cat/py/js/csp/html）都未命中时才问模块引擎；无引擎接管返回 null。 */
    public static Spider createSpider(String namespace, String key, String api, String ext, String jar) {
        Object result = call("createSpider",
                new Class<?>[]{String.class, String.class, String.class, String.class, String.class},
                namespace, key, api, ext, jar);
        return result instanceof Spider spider ? spider : null;
    }

    /** 已注册的模块站源（只读持久化清单，不加载模块代码）。 */
    @SuppressWarnings("unchecked")
    public static List<Site> moduleSites() {
        Object result = call("moduleSites", new Class<?>[0]);
        return result instanceof List ? (List<Site>) result : Collections.emptyList();
    }

    /** 按 module:<模块ID>:<实例ID> 键找模块站，找不到返回 null。 */
    public static Site moduleSite(String key) {
        Object result = call("moduleSite", new Class<?>[]{String.class}, key);
        return result instanceof Site site ? site : null;
    }

    /** 现有配置解析失败时才问引擎 normalizeConfig；不接管返回 null。 */
    public static String normalizeConfig(String content, String sourceUrl) {
        Object result = call("normalizeConfig",
                new Class<?>[]{String.class, String.class}, content, sourceUrl);
        return result instanceof String text && !text.isEmpty() ? text : null;
    }

    /** 配置清理时同步释放引擎缓存的 Spider。 */
    public static void clearEngines() {
        call("clearEngines", new Class<?>[0]);
    }

    /** 模块站被选用时通知引擎 recent。 */
    public static void recent(String key) {
        call("recent", new Class<?>[]{String.class}, key);
    }

    /** 点播配置就绪后通知声明 lifecycle 的模块（每进程每模块一次，mobile 侧去重）。 */
    public static void hostReady() {
        call("hostReady", new Class<?>[0]);
    }
}
