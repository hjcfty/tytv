/* 完整首页由声明和实际首页入口判断。目录分类与框架名称均不决定是否独占。 */
package com.cfty.tv.modules;

record ModuleSkin(boolean exclusive, boolean bundled) {
    static ModuleSkin resolve(int sdk, String entry, String route, boolean declared, String runtime) {
        boolean home = sdk >= 10 && !entry.isEmpty() && !route.trim().isEmpty();
        boolean bundled = "bundled".equals(runtime);
        if (!runtime.equals("shared") && !bundled) throw new IllegalArgumentException("未知模块运行方式");
        if (bundled && (sdk < 11 || entry.isEmpty()))
            throw new IllegalArgumentException("独立运行库需要 SDK 11 和模块入口");
        if (declared && !home) throw new IllegalArgumentException("完整皮肤必须提供 homeRoute 和模块入口");
        return new ModuleSkin(home, bundled);
    }

    boolean conflicts(ModuleSkin other) { return exclusive && other.exclusive; }
}
