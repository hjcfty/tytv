package com.cfty.tv.lx;

import android.content.Context;
import android.content.res.Configuration;

import java.util.Arrays;
import java.util.Collections;
import java.util.List;

/**
 * 落雪官方主题色（lyswhut/lx-music-mobile v1.9.4，src/theme/themes/createThemes.js）。
 *
 * 16 个内置主题的 id/名称/主色/字色/深浅与官方逐一对应；派生色按官方
 * colorUtils.js 的 RGB_Linear_Shade 线性明暗算法 + utils.js 的步进规则复刻：
 * 浅色主题 dark 档每步 -0.1、light 档每步 +0.2，深色主题（black）反之。
 *
 * 当前主题存 LxStore settings 的 "theme.id"（官方同名 key，默认 green，
 * 随全量备份/WebDAV 同步）；另支持官方的 "auto"：系统深色时用 black，否则 green。
 *
 * 用法：LxTheme theme = new LxTheme(context); int c = theme.primaryColor();
 * 选主题 UI 用 LxTheme.all() 列表（每项 theme.primaryColor 可直接画色块），
 * 点选后 theme.setCurrent(id) 并重绘界面。所有颜色均为 ARGB int，可直接喂
 * TextView.setTextColor / View.setBackgroundColor / GradientDrawable 等。
 */
public class LxTheme {

    /** settings 里存当前主题 id 的 key（与官方一致）。 */
    public static final String KEY_THEME_ID = "theme.id";
    /** 官方默认主题。 */
    public static final String DEFAULT_ID = "green";
    /** 跟随系统深浅（官方 auto：深色 black / 浅色 green）。 */
    public static final String AUTO_ID = "auto";

    /** 单个主题：官方主色 + 字色，派生色现算。 */
    public static final class Theme {
        public final String id;
        public final String name;
        public final boolean dark;
        /** 官方 primary，ARGB。 */
        public final int primaryColor;
        /** 官方 font（正文字色），ARGB。 */
        public final int fontColor;
        /** 官方背景图文件名（无图为空串）；本壳未内置这些图片，UI 可忽略或自行配图。 */
        public final String bgImage;

        Theme(String id, String name, boolean dark, int primaryColor, int fontColor, String bgImage) {
            this.id = id;
            this.name = name;
            this.dark = dark;
            this.primaryColor = primaryColor;
            this.fontColor = fontColor;
            this.bgImage = bgImage;
        }

        /** 主色十六进制，如 "#4DAF7C"，供需要字符串色值的场合。 */
        public String primaryHex() {
            return String.format("#%06X", primaryColor & 0xFFFFFF);
        }

        /**
         * 官方 c-primary-dark-N（step 1~10）：浅色主题逐档变暗，深色主题逐档变亮。
         * step 越界自动钳到 1~10。
         */
        public int primaryDarkColor(int step) {
            int s = clamp(step, 1, 10);
            int color = primaryColor;
            for (int i = 0; i < s; i++) color = shade(dark ? 0.2 : -0.1, color);
            return color;
        }

        /**
         * 官方 c-primary-light-N（step 1~10）：浅色主题逐档变亮（第 10 档为纯白），
         * 深色主题逐档变暗。step 越界自动钳到 1~10。
         */
        public int primaryLightColor(int step) {
            int s = clamp(step, 1, 10);
            int color = primaryColor;
            for (int i = 0; i < Math.min(s, 9); i++) color = shade(dark ? -0.1 : 0.2, color);
            if (s == 10) color = shade(dark ? -0.35 : 1, color);
            return color;
        }

        /** 主色带透明度，alpha 0~255。对应官方 c-primary-alpha-*。 */
        public int primaryColorWithAlpha(int alpha) {
            return withAlpha(primaryColor, alpha);
        }

        /** 主色浅色底（官方 c-primary-background = light-400 alpha 0.3），适合选中行/标签底。 */
        public int primaryBackgroundColor() {
            return withAlpha(primaryLightColor(4), 77);
        }

        /** 官方 c-main-background：浅色主题纯白，深色主题 rgb(19,19,19)。 */
        public int mainBackgroundColor() {
            return dark ? rgb(19, 19, 19) : rgb(255, 255, 255);
        }

        /** 官方 c-app-background 近似：浅色主题为 light-600 alpha 0.3 的淡主色，深色主题透明黑。 */
        public int appBackgroundColor() {
            return dark ? 0x00000000 : withAlpha(primaryLightColor(6), 77);
        }

        /**
         * 官方字色灰阶 c-N（level 0~1000，1000=正文字色，越小越淡）：
         * 浅色主题 shade(0.05 * (1000-level)/50)，深色主题逐档 -0.05。
         * 常用：正文 1000、次要文字约 450~550、占位/禁用约 250~350。
         */
        public int fontShadeColor(int level) {
            int lv = clamp(level, 0, 1000);
            int steps = (1000 - lv) / 50;
            if (!dark) return shade(0.05 * steps, fontColor);
            int color = fontColor;
            for (int i = 0; i < steps; i++) color = shade(-0.05, color);
            return color;
        }

        /** 次要文字色（官方 c-450）。 */
        public int secondaryFontColor() {
            return fontShadeColor(450);
        }

        /** 压在主色上的文字色：按主色亮度取白或黑，保证可读（black 主题主色为浅灰，取黑）。 */
        public int onPrimaryColor() {
            double luminance = (0.299 * red(primaryColor)
                    + 0.587 * green(primaryColor) + 0.114 * blue(primaryColor)) / 255.0;
            return luminance > 0.65 ? rgb(33, 33, 33) : rgb(255, 255, 255);
        }
    }

    /** 官方 16 个内置主题，顺序与官方一致。 */
    private static final List<Theme> THEMES = Collections.unmodifiableList(Arrays.asList(
            new Theme("green", "绿意盎然", false, rgb(77, 175, 124), rgb(33, 33, 33), ""),
            new Theme("blue", "蓝田生玉", false, rgb(52, 152, 219), rgb(33, 33, 33), ""),
            new Theme("blue_plus", "蛋雅深蓝", false, rgb(77, 131, 175), rgb(33, 33, 33), ""),
            new Theme("orange", "橙黄橘绿", false, rgb(245, 171, 53), rgb(33, 33, 33), ""),
            new Theme("brown", "泥牛入海", false, rgb(188, 128, 68), rgb(33, 33, 33), ""),
            new Theme("red", "热情似火", false, rgb(214, 69, 65), rgb(33, 33, 33), ""),
            new Theme("pink", "粉装玉琢", false, rgb(241, 130, 141), rgb(33, 33, 33), ""),
            new Theme("purple", "重斤球紫", false, rgb(155, 89, 182), rgb(33, 33, 33), ""),
            new Theme("grey", "灰常美丽", false, rgb(108, 122, 137), rgb(33, 33, 33), ""),
            new Theme("ming", "青出于黑", false, rgb(51, 110, 123), rgb(33, 33, 33), ""),
            new Theme("blue2", "清热板蓝", false, rgb(79, 98, 208), rgb(33, 33, 33), ""),
            new Theme("black", "黑灯瞎火", true, rgb(190, 190, 190), rgb(255, 255, 255), "landingMoon.png"),
            new Theme("mid_autumn", "月里嫦娥", false, rgb(74, 55, 82), rgb(33, 33, 33), "jqbg.jpg"),
            new Theme("naruto", "木叶之村", false, rgb(87, 144, 167), rgb(33, 33, 33), "myzcbg.jpg"),
            new Theme("china_ink", "近墨者黑", false, rgb(47, 47, 47), rgb(33, 33, 33), "china_ink.jpg"),
            new Theme("happy_new_year", "新年快乐", false, rgb(192, 57, 43), rgb(33, 33, 33), "xnkl.png")
    ));

    /** 全部内置主题（不可变列表），供选主题 UI 直接遍历。 */
    public static List<Theme> all() {
        return THEMES;
    }

    /** 按 id 查主题；未知 id / "auto" 返回默认 green（auto 的解析见实例 current()）。 */
    public static Theme byId(String id) {
        if (id != null) {
            for (Theme theme : THEMES) if (theme.id.equals(id)) return theme;
        }
        return THEMES.get(0);
    }

    public static boolean isValidId(String id) {
        if (AUTO_ID.equals(id)) return true;
        if (id == null) return false;
        for (Theme theme : THEMES) if (theme.id.equals(id)) return true;
        return false;
    }

    // ---------- 当前主题（实例） ----------

    private final LxStore store;
    /** 判系统深色用；用 LxStore 构造时为 null，"auto" 一律解析为 green。 */
    private final Context context;

    public LxTheme(Context context) {
        this.context = context == null ? null : context.getApplicationContext();
        this.store = new LxStore(context);
    }

    public LxTheme(LxStore store) {
        this.context = null;
        this.store = store;
    }

    /** settings 里存的原始 id（可能是 "auto"），未设置返回 "green"。 */
    public String currentId() {
        String id = store.getSettingString(KEY_THEME_ID, DEFAULT_ID);
        return isValidId(id) ? id : DEFAULT_ID;
    }

    public boolean isAuto() {
        return AUTO_ID.equals(currentId());
    }

    /** 当前实际生效的主题（"auto" 按系统深浅解析为 black/green）。 */
    public Theme current() {
        String id = currentId();
        if (AUTO_ID.equals(id)) return byId(isSystemDark() ? "black" : DEFAULT_ID);
        return byId(id);
    }

    /** 保存当前主题（id 可为 16 个内置 id 或 "auto"），非法 id 返回 false 且不改。 */
    public boolean setCurrent(String id) {
        if (!isValidId(id)) return false;
        return store.putSetting(KEY_THEME_ID, id);
    }

    private boolean isSystemDark() {
        if (context == null) return false;
        int mode = context.getResources().getConfiguration().uiMode
                & Configuration.UI_MODE_NIGHT_MASK;
        return mode == Configuration.UI_MODE_NIGHT_YES;
    }

    // ---------- 当前主题色快捷取（供 UI 直接用） ----------

    public int primaryColor() {
        return current().primaryColor;
    }

    public int primaryDarkColor(int step) {
        return current().primaryDarkColor(step);
    }

    public int primaryLightColor(int step) {
        return current().primaryLightColor(step);
    }

    public int primaryColorWithAlpha(int alpha) {
        return current().primaryColorWithAlpha(alpha);
    }

    public int primaryBackgroundColor() {
        return current().primaryBackgroundColor();
    }

    public int onPrimaryColor() {
        return current().onPrimaryColor();
    }

    public int fontColor() {
        return current().fontColor;
    }

    public int secondaryFontColor() {
        return current().secondaryFontColor();
    }

    public int fontShadeColor(int level) {
        return current().fontShadeColor(level);
    }

    public int mainBackgroundColor() {
        return current().mainBackgroundColor();
    }

    public int appBackgroundColor() {
        return current().appBackgroundColor();
    }

    public boolean isDark() {
        return current().dark;
    }

    // ---------- 颜色工具（官方 RGB_Linear_Shade 复刻） ----------

    static int rgb(int r, int g, int b) {
        return 0xFF000000 | (clamp(r, 0, 255) << 16) | (clamp(g, 0, 255) << 8) | clamp(b, 0, 255);
    }

    static int withAlpha(int color, int alpha) {
        return (clamp(alpha, 0, 255) << 24) | (color & 0x00FFFFFF);
    }

    private static int red(int color) {
        return (color >> 16) & 0xFF;
    }

    private static int green(int color) {
        return (color >> 8) & 0xFF;
    }

    private static int blue(int color) {
        return color & 0xFF;
    }

    /** 官方 RGB_Linear_Shade：p<0 向黑、p>0 向白，|p| 为混合比例。 */
    static int shade(double p, int color) {
        double t = p < 0 ? 0 : 255 * p;
        double factor = p < 0 ? 1 + p : 1 - p;
        int r = (int) Math.round(red(color) * factor + t);
        int g = (int) Math.round(green(color) * factor + t);
        int b = (int) Math.round(blue(color) * factor + t);
        return (color & 0xFF000000) | (clamp(r, 0, 255) << 16)
                | (clamp(g, 0, 255) << 8) | clamp(b, 0, 255);
    }

    private static int clamp(int value, int min, int max) {
        return Math.max(min, Math.min(max, value));
    }
}
