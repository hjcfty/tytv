/* 宿主契约共享类型，模块实现和私有依赖优先从自己的包加载。 */
package com.cfty.tv.modules;

import dalvik.system.DexClassLoader;
import java.net.URL;
import java.util.Collections;
import java.util.Enumeration;
import java.util.LinkedHashSet;

final class ModuleClassLoader extends DexClassLoader {
    private final boolean bundled;

    ModuleClassLoader(String archive, String cache, String nativePath, ClassLoader parent) {
        this(archive, cache, nativePath, parent, false);
    }

    ModuleClassLoader(String archive, String cache, String nativePath, ClassLoader parent, boolean bundled) {
        super(archive, cache, nativePath, parent);
        this.bundled = bundled;
    }

    @Override
    protected Class<?> loadClass(String name, boolean resolve) throws ClassNotFoundException {
        if (shared(name)) return super.loadClass(name, resolve);
        synchronized (this) {
            Class<?> value = findLoadedClass(name);
            if (value == null) {
                try {
                    value = findClass(name);
                } catch (ClassNotFoundException absent) {
                    value = super.loadClass(name, false);
                }
            }
            if (resolve) resolveClass(value);
            return value;
        }
    }

    @Override
    public URL getResource(String name) {
        URL local = findResource(name);
        return local == null ? super.getResource(name) : local;
    }

    @Override
    public Enumeration<URL> getResources(String name) throws java.io.IOException {
        LinkedHashSet<URL> urls = new LinkedHashSet<>(Collections.list(findResources(name)));
        // 私有 SPI 不能混用宿主的实现类，例如不同版本的协程调度器。
        if (!bundled || !name.startsWith("META-INF/services/") || urls.isEmpty())
            urls.addAll(Collections.list(getParent().getResources(name)));
        return Collections.enumeration(urls);
    }

    private boolean shared(String name) {
        // 独立运行库可以携带自己的 UI 框架。平台、宿主和 Spider 接口始终保持同一类型身份。
        if (!bundled && (name.startsWith("androidx.") || name.startsWith("kotlin.")
                || name.startsWith("j$.") || name.startsWith("okhttp3.") || name.startsWith("okio.")
                || name.startsWith("com.google.gson.") || name.startsWith("com.google.android.material."))) return true;
        return name.startsWith("java.")
                || name.startsWith("javax.")
                || name.startsWith("android.")
                || name.startsWith("org.json.")
                // QuickJS 与宿主共享同一个 JNI 类加载器，避免热更新时重复加载相同 so。
                || name.startsWith("com.whl.quickjs.")
                || name.startsWith("com.fongmi.vodplus.module.")
                || name.startsWith("com.github.catvod.")
                || name.startsWith("com.fongmi.android.tv.")
                || name.startsWith("com.fongmi.legado.LegadoInteraction")
                || name.equals("com.fongmi.legado.LegadoImageRequest");
    }
}
