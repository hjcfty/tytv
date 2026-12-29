/* 模块清单与运行条件，文件名仅用于分发，身份以签名清单为准。 */
package com.cfty.tv.modules;

import android.net.Uri;
import android.os.Build;
import org.json.JSONArray;
import org.json.JSONObject;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.Map;

public final class ModuleManifest {
    public final String id, name, version, abi, entry, kind, icon;
    public final String description, developer, desktopRoute, homeRoute;
    public final Uri website;
    public final int versionCode, sdk, minSdk;
    public final Map<String, String> files = new LinkedHashMap<>();
    public final JSONObject json;
    final java.util.List<ContentRule> handlers;
    final boolean lifecycle, inheritHostTheme;
    final ModuleSkin skin;

    public ModuleManifest(String content) throws Exception {
        json = new JSONObject(content);
        id = json.getString("id");
        if (!id.matches("[a-zA-Z0-9][a-zA-Z0-9._-]{1,95}"))
            throw new IllegalArgumentException("模块 ID 无效");
        name = json.getString("name");
        description = text("description");
        developer = text("developer");
        website = projectWebsite(text("website"));
        icon = json.optString("icon", "").trim();
        version = json.getString("version");
        versionCode = json.getInt("versionCode");
        abi = json.getString("abi");
        entry = json.optString("entry");
        desktopRoute = entry.isEmpty() ? "" : text("desktopRoute");
        kind = json.optString("kind", "engine");
        // 旧模块没有这个字段，一级页面默认保留模块自己的颜色。
        inheritHostTheme = Boolean.TRUE.equals(json.opt("inheritHostTheme"));
        sdk = json.getInt("sdk");
        minSdk = json.getInt("minSdk");
        if (minSdk > Build.VERSION.SDK_INT)
            throw new IllegalArgumentException("模块所需 Android 版本高于当前系统");
        if (versionCode < 1 || name.isEmpty() || name.length() > 160 || version.isEmpty())
            throw new IllegalArgumentException("模块版本或名称无效");
        if (!java.util.Arrays.asList("any", "arm64-v8a", "armeabi-v7a", "x86", "x86_64")
                .contains(abi)) throw new IllegalArgumentException("模块架构无效");
        if (!entry.isEmpty() && !entry.matches("[a-zA-Z_$][a-zA-Z0-9_$.]+"))
            throw new IllegalArgumentException("模块入口无效");
        if (entry.isEmpty() && !kind.equals("native") && !(sdk >= 10 && kind.equals("font")))
            throw new IllegalArgumentException("代码模块缺少入口");
        JSONObject inventory = json.getJSONObject("files");
        Iterator<String> keys = inventory.keys();
        while (keys.hasNext()) {
            String path = keys.next();
            ModulePackage.checkPath(path);
            String hash = inventory.getString(path);
            if (!hash.matches("[0-9a-f]{64}")
                    || java.util.Arrays.asList("manifest.json", "signer.pub", "signature.sig")
                            .contains(path)) throw new IllegalArgumentException("模块文件清单无效");
            files.put(path, hash);
        }
        if (kind.equals("font") && (!entry.isEmpty() || files.keySet().stream()
                .anyMatch(path -> !path.startsWith("assets/") && !path.startsWith("licenses/"))))
            throw new IllegalArgumentException("纯字体包只允许字体资源与许可文件");
        if (sdk >= 10) validateFonts();
        handlers = ModuleHandlers.parse(this);
        lifecycle = sdk >= 11 && !entry.isEmpty() && json.optBoolean("lifecycle", false);
        homeRoute = text("homeRoute");
        JSONObject spec = json.optJSONObject("skin");
        String runtime = json.optString("runtime", "shared");
        skin = ModuleSkin.resolve(sdk, entry, homeRoute, spec != null && spec.optBoolean("enabled", true),
                spec == null ? runtime : spec.optString("runtime", runtime));
        if (skin.bundled() && !files.containsKey("assets/runtime-resources.apk"))
            throw new IllegalArgumentException("独立运行库缺少已链接的资源，请使用独立运行库打包脚本");
    }

    private void validateFonts() throws Exception {
        JSONArray items = json.optJSONArray("fonts");
        if (kind.equals("font") && (items == null || items.length() == 0))
            throw new IllegalArgumentException("字体包缺少 fonts");
        if (items == null) return;
        java.util.Set<String> ids = new java.util.HashSet<>();
        for (int i = 0; i < items.length(); i++) {
            JSONObject item = items.getJSONObject(i);
            String face = item.getString("id");
            if (!face.matches("[a-zA-Z0-9._-]{1,80}") || !ids.add(face))
                throw new IllegalArgumentException("字体 ID 无效或重复");
            for (String style : new String[]{"regular", "medium", "bold"}) {
                if (!style.equals("regular") && !item.has(style)) continue;
                String path = item.getString(style);
                if (!path.startsWith("assets/") || !path.matches("(?i).+[.](ttf|otf|ttc)") || !files.containsKey(path))
                    throw new IllegalArgumentException("字体文件无效：" + path);
            }
        }
    }

    private String text(String key) {
        return json.opt(key) instanceof String value ? value.trim() : "";
    }

    /** 兼容已安装的旧清单：这些历史地址并非相应模块的项目主页。 */
    private Uri projectWebsite(String value) {
        if (value.isEmpty()) return null;
        Uri link = Uri.parse(value);
        if (!("https".equalsIgnoreCase(link.getScheme()) || "http".equalsIgnoreCase(link.getScheme()))
                || link.getHost() == null || link.getHost().isEmpty()) return null;
        String host = link.getHost();
        String path = link.getPath() == null ? "" : link.getPath().replaceFirst("/+$", "");
        if (id.startsWith("org.vodplus.") && "github.com".equalsIgnoreCase(host)
                && "/0o755/ys".equalsIgnoreCase(path)) return null;
        if ("org.vodplus.jellyfin".equals(id) && "jellyfin.org".equalsIgnoreCase(host) && path.isEmpty()) return null;
        if ("org.vodplus.gecko".equals(id) && "mozilla.github.io".equalsIgnoreCase(host)
                && "/geckoview".equalsIgnoreCase(path)) return null;
        return link;
    }

    /** 模块按路由选择紧凑面板，其余页面使用标准面板高度。 */
    boolean compactSheet(String route) {
        JSONArray routes = json.optJSONArray("compactSheets");
        if (routes == null || route == null || route.isEmpty()) return false;
        for (int i = 0; i < routes.length(); i++) if (route.equals(routes.opt(i))) return true;
        return false;
    }

    public boolean supportedSdk() {
        return sdk >= com.fongmi.vodplus.module.ModuleEntry.MIN_SUPPORTED_VERSION
                && sdk <= com.fongmi.vodplus.module.ModuleEntry.API_VERSION;
    }

    /** 原生库是否在用由运行时判断，清单只声明必须重启的运行方式。 */
    boolean hotReloadable() {
        return !json.optBoolean("restartRequired", kind.contains("browser"));
    }

    public void requireCurrentSdk() {
        if (!supportedSdk()) throw new IllegalArgumentException("模块需要 SDK " + sdk
                + "，当前宿主支持 SDK " + com.fongmi.vodplus.module.ModuleEntry.MIN_SUPPORTED_VERSION
                + " 至 " + com.fongmi.vodplus.module.ModuleEntry.API_VERSION);
    }
}
