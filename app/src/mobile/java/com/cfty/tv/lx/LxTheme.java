package com.cfty.tv.lx;

import android.app.Activity;
import android.app.Dialog;
import android.content.Context;
import android.content.res.Configuration;
import android.graphics.Color;
import android.graphics.Outline;
import android.graphics.drawable.ColorDrawable;
import android.graphics.drawable.GradientDrawable;
import android.os.Build;
import android.view.View;
import android.view.ViewOutlineProvider;
import android.view.Window;
import android.view.WindowInsetsController;
import android.view.MotionEvent;
import android.view.VelocityTracker;
import android.view.ViewConfiguration;
import android.view.ViewGroup;
import android.view.WindowManager;
import android.widget.AbsListView;
import android.widget.LinearLayout;
import android.widget.ScrollView;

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
 * 当前主题存 LxStore settings 的 "theme.id"（官方同名 key，默认 red「天扬红」，
 * 随全量备份/WebDAV 同步）。跟随系统有两种等价写法、互通读取：
 * 官方写法 "common.isAutoTheme"=true（此时 "theme.id" 保留所选亮色主题，
 * 系统深色用 black、亮色用 theme.id），与本壳旧写法 "theme.id"="auto"
 * （亮色回退默认天扬红）。任一成立即 isAuto()；本类写操作会把两种写法
 * 归一化（theme.id 写回具体主题 + isAutoTheme 写布尔），旧数据读到即生效、
 * 下次写主题时自动迁移，不需要单独迁移步骤。
 *
 * 另有官方三个主题开关只提供读写供 UI 用（本类不绘制）：
 * "theme.hideBgDark"（仅暗色主题隐藏背景图）、"theme.dynamicBg"（动态背景）、
 * "theme.fontShadow"（字体阴影，桌面歌词阴影强弱也读它）。
 *
 * 沉浸式系统栏：applySystemBars(activity, 页面背景色) 让内容延伸到状态栏/
 * 导航栏之下、系统栏透明，并按背景明暗自动切深/浅图标（浅底深图标、
 * 深底浅图标），避免白底白图标看不清；调用方须自己给内容加安全区 padding
 * （WindowInsets），别让顶栏/底排按钮被系统栏遮住。
 *
 * 用法：LxTheme theme = new LxTheme(context); int c = theme.primaryColor();
 * 选主题 UI 用 LxTheme.all() 列表（每项 theme.primaryColor 可直接画色块），
 * 点选后 theme.setCurrent(id) 并重绘界面。所有颜色均为 ARGB int，可直接喂
 * TextView.setTextColor / View.setBackgroundColor / GradientDrawable 等。
 */
public class LxTheme {

    /** settings 里存当前主题 id 的 key（与官方一致）。 */
    public static final String KEY_THEME_ID = "theme.id";
    /** 官方「跟随系统亮、暗模式切换主题」开关 key。 */
    public static final String KEY_AUTO_THEME = "common.isAutoTheme";
    /** 官方「隐藏黑色主题背景」开关 key。 */
    public static final String KEY_HIDE_BG_DARK = "theme.hideBgDark";
    /** 官方「使用动态背景」开关 key。 */
    public static final String KEY_DYNAMIC_BG = "theme.dynamicBg";
    /** 官方「启用字体阴影」开关 key。 */
    public static final String KEY_FONT_SHADOW = "theme.fontShadow";
    /** 默认主题：天扬红（老楚定版，网易云式正红；用户已选主题不覆盖，
     *  仅未设置/非法/auto 亮色回退时生效）。 */
    public static final String DEFAULT_ID = "red";
    /** 跟随系统时系统深色强制使用的主题（官方写死 black）。 */
    public static final String DARK_ID = "black";
    /** 本壳旧写法：theme.id 存 "auto" 表示跟随系统（与 common.isAutoTheme 互通）。 */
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
        // ---------- 设计系统变量（照网页播放器 Apple Music 式配色） ----------
        // 一套变量收敛全站：浅灰底/近白卡片/标志红点缀/三级文字灰度/极淡分割线，
        // 暗色整套切换。主题色块只决定明暗，点缀色统一标志红，不再涂满顶栏。

        /** 页面底 --bg。 */
        public int bgColor() { return dark ? rgb(0, 0, 0) : rgb(243, 243, 246); }

        /** 卡片底 --surface。 */
        public int surfaceColor() { return dark ? rgb(28, 28, 30) : rgb(250, 250, 252); }

        /** 次级卡片/按下态 --surface-2。 */
        public int surface2Color() { return dark ? rgb(44, 44, 46) : rgb(238, 238, 239); }

        /** 胶囊/输入框填充 --fill。 */
        public int fillColor() { return dark ? argb(82, 120, 120, 128) : argb(31, 120, 120, 128); }

        /** 一级文字 --label。 */
        public int labelColor() { return dark ? rgb(245, 245, 247) : rgb(28, 28, 30); }

        /** 二级文字 --label-2。 */
        public int label2Color() { return dark ? argb(173, 235, 235, 245) : argb(184, 60, 60, 67); }

        /** 三级文字/说明 --label-3。 */
        public int label3Color() { return dark ? argb(115, 235, 235, 245) : argb(140, 60, 60, 67); }

        /** 天扬红 --accent（网易云式正红 #EC4141），只做点缀（选中态/分段器/进度），
         *  与播放页 ACCENT 同色，全站统一一种红。 */
        public int accentColor() { return rgb(236, 65, 65); }

        /** 天扬红深一档（按下/小字链接）。 */
        public int accentDarkColor() { return rgb(204, 42, 42); }

        /** 极淡分割线 --separator。 */
        public int separatorColor() { return dark ? argb(166, 84, 84, 88) : argb(46, 60, 60, 67); }

        /** 毛玻璃底 --glass（无真模糊时的半透明近似）。 */
        public int glassColor() { return dark ? argb(199, 28, 28, 30) : argb(199, 255, 255, 255); }

        public int onPrimaryColor() {
            double luminance = (0.299 * red(primaryColor)
                    + 0.587 * green(primaryColor) + 0.114 * blue(primaryColor)) / 255.0;
            return luminance > 0.65 ? rgb(33, 33, 33) : rgb(255, 255, 255);
        }
    }

    /** 16 个内置主题：天扬红排第一且为默认，其余官方主题顺序不变。 */
    private static final List<Theme> THEMES = Collections.unmodifiableList(Arrays.asList(
            new Theme("red", "天扬红", false, rgb(236, 65, 65), rgb(33, 33, 33), ""),
            new Theme("green", "绿意盎然", false, rgb(77, 175, 124), rgb(33, 33, 33), ""),
            new Theme("blue", "蓝田生玉", false, rgb(52, 152, 219), rgb(33, 33, 33), ""),
            new Theme("blue_plus", "蛋雅深蓝", false, rgb(77, 131, 175), rgb(33, 33, 33), ""),
            new Theme("orange", "橙黄橘绿", false, rgb(245, 171, 53), rgb(33, 33, 33), ""),
            new Theme("brown", "泥牛入海", false, rgb(188, 128, 68), rgb(33, 33, 33), ""),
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

    /** 按 id 查主题；未知 id / "auto" 返回默认天扬红（auto 的解析见实例 current()）。 */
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
    /** 判系统深色用；用 LxStore 构造时为 null，"auto" 一律解析为天扬红。 */
    private final Context context;

    public LxTheme(Context context) {
        this.context = context == null ? null : context.getApplicationContext();
        this.store = new LxStore(context);
    }

    public LxTheme(LxStore store) {
        this.context = null;
        this.store = store;
    }

    /** settings 里 theme.id 的原始值，未设置/非法返回 null（内部判旧写法用）。 */
    private String rawThemeId() {
        String id = store.getSettingString(KEY_THEME_ID, null);
        return isValidId(id) ? id : null;
    }

    /**
     * 所选的具体主题 id（跟随系统时的亮色主题），永远是 16 个内置 id 之一：
     * theme.id 为具体 id 时即它本身；theme.id 为旧写法 "auto"、未设置或非法时
     * 回退默认天扬红。设置页画主题色块选中态用这个，不要用 currentId()。
     */
    public String selectedId() {
        String id = rawThemeId();
        return id == null || AUTO_ID.equals(id) ? DEFAULT_ID : id;
    }

    /**
     * 是否跟随系统亮/暗：官方 common.isAutoTheme=true，或旧写法 theme.id="auto"，
     * 任一成立即为 true（两种写法互通，备份导入哪种都能读）。
     */
    public boolean isAuto() {
        return store.getSettingBoolean(KEY_AUTO_THEME, false)
                || AUTO_ID.equals(rawThemeId());
    }

    /** isAuto() 的官方键名别名，设置页读「跟随系统」开关状态用。 */
    public boolean isAutoTheme() {
        return isAuto();
    }

    /**
     * 当前 id 的旧 API 语义：跟随系统时返回 "auto"，否则返回所选具体 id。
     * 旧选主题弹窗靠它给「跟随系统」项打勾，保持不变；
     * 新设置页要所选亮色主题请用 selectedId()。
     */
    public String currentId() {
        return isAuto() ? AUTO_ID : selectedId();
    }

    /**
     * 当前实际生效的主题：跟随系统时系统深色用 black、亮色用所选 theme.id
     * （旧写法 theme.id="auto" 时亮色为天扬红）；不跟随时即所选主题。
     */
    public Theme current() {
        if (isAuto()) return byId(isSystemDark() ? DARK_ID : selectedId());
        return byId(selectedId());
    }

    /**
     * 保存当前主题（旧 API 语义，选主题弹窗用）：id 为 "auto" 表示跟随系统
     * （写 common.isAutoTheme=true，theme.id 归一化为所选亮色主题保留下来）；
     * id 为具体主题表示选它且退出跟随系统（写 theme.id + isAutoTheme=false）。
     * 非法 id 返回 false 且不改。
     * 设置页里「主题色块」与「跟随系统开关」是两个独立控件时不要用这个方法
     * 选色（会顺带关掉跟随系统），改用 setSelectedTheme() + setAutoTheme()。
     */
    public boolean setCurrent(String id) {
        if (!isValidId(id)) return false;
        if (AUTO_ID.equals(id)) {
            boolean a = store.putSetting(KEY_THEME_ID, selectedId());
            boolean b = store.putSetting(KEY_AUTO_THEME, true);
            return a && b;
        }
        boolean a = store.putSetting(KEY_THEME_ID, id);
        boolean b = store.putSetting(KEY_AUTO_THEME, false);
        return a && b;
    }

    /**
     * 只改所选主题（官方主题色块点选语义）：写 theme.id，不动跟随系统开关。
     * 跟随系统开着时它就是亮色主题，系统深色仍用 black；关着时立即为当前主题。
     * 只接受 16 个具体 id，传 "auto"/非法返回 false 且不改。
     */
    public boolean setSelectedTheme(String id) {
        if (id == null || AUTO_ID.equals(id) || !isValidId(id)) return false;
        return store.putSetting(KEY_THEME_ID, id);
    }

    /**
     * 设置跟随系统开关（官方 common.isAutoTheme）。开启时保留所选亮色主题；
     * 关闭时若 theme.id 还是旧写法 "auto"，归一化回具体主题（天扬红），
     * 保证关掉后 isAuto() 真的为 false。
     */
    public boolean setAutoTheme(boolean auto) {
        boolean a = store.putSetting(KEY_THEME_ID, selectedId());
        boolean b = store.putSetting(KEY_AUTO_THEME, auto);
        return a && b;
    }

    // ---------- 官方主题开关（只读写，绘制由 UI 决定） ----------

    /** 隐藏黑色主题背景（theme.hideBgDark，默认 false）。 */
    public boolean isHideBgDark() {
        return store.getSettingBoolean(KEY_HIDE_BG_DARK, false);
    }

    public boolean setHideBgDark(boolean hide) {
        return store.putSetting(KEY_HIDE_BG_DARK, hide);
    }

    /**
     * 当前是否应隐藏主题背景图：开关开且当前生效主题是暗色主题。
     * UI 画背景图前判这个即可（亮色主题下开关不生效，与官方一致）。
     */
    public boolean shouldHideBackground() {
        return isHideBgDark() && current().dark;
    }

    /** 使用动态背景（theme.dynamicBg，默认 false）。 */
    public boolean isDynamicBg() {
        return store.getSettingBoolean(KEY_DYNAMIC_BG, false);
    }

    public boolean setDynamicBg(boolean dynamic) {
        return store.putSetting(KEY_DYNAMIC_BG, dynamic);
    }

    /** 启用字体阴影（theme.fontShadow，默认 false）；桌面歌词阴影强弱也读它。 */
    public boolean isFontShadow() {
        return store.getSettingBoolean(KEY_FONT_SHADOW, false);
    }

    public boolean setFontShadow(boolean shadow) {
        return store.putSetting(KEY_FONT_SHADOW, shadow);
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

    // ---------- 沉浸式系统栏（背景明暗 -> 图标深浅） ----------

    /** 颜色相对亮度 0~1（忽略 alpha）；>0.6 视为浅色背景。 */
    public static double luminance(int color) {
        return (0.299 * red(color) + 0.587 * green(color) + 0.114 * blue(color)) / 255.0;
    }

    /**
     * 背景是否浅色（应配深色系统栏图标/深色文字）。
     * 近乎全透明的颜色没有可判的底色，按浅色处理（调用方应传实际页面底色，
     * 动态背景/模糊图+深色遮罩时传深色，如 Color.BLACK）。
     */
    public static boolean isLightColor(int color) {
        if (((color >>> 24) & 0xFF) < 128) return true;
        return luminance(color) > 0.6;
    }

    /**
     * 对话框统一圆角卡片（changes20）：窗口背景透明、decor 铺圆角 16
     * 卡片底并按同半径裁切子内容（AlertDialog 自带方角 panel 的四角
     * 一并裁掉）、窗口 elevation 柔和投影、背景压暗 35%。
     * 所有 AlertDialog 经各 Activity 的 RoundedDialogBuilder 走这里，
     * 不再逐个弹窗单独设样式。
     */
    public static void styleRoundedDialog(Dialog dialog, int bgColor, int radiusPx) {
        if (dialog == null) return;
        Window window = dialog.getWindow();
        if (window == null) return;
        window.setBackgroundDrawable(new ColorDrawable(Color.TRANSPARENT));
        window.addFlags(WindowManager.LayoutParams.FLAG_DIM_BEHIND);
        window.setDimAmount(0.35f);
        window.setElevation(radiusPx * 0.75f);
        View decor = window.getDecorView();
        GradientDrawable bg = new GradientDrawable();
        bg.setColor(bgColor);
        bg.setCornerRadius(radiusPx);
        decor.setBackground(bg);
        decor.setOutlineProvider(new ViewOutlineProvider() {
            @Override
            public void getOutline(View view, Outline outline) {
                outline.setRoundRect(0, 0, view.getWidth(), view.getHeight(), radiusPx);
            }
        });
        decor.setClipToOutline(true);
    }

    /**
     * 沉浸式系统栏：内容延伸到状态栏/导航栏之下，系统栏背景透明，
     * 图标颜色随 bgColor 明暗自动深浅——浅背景加 LIGHT_STATUS_BAR |
     * LIGHT_NAVIGATION_BAR（深图标），深背景去掉（浅图标）。
     * 只改窗口标志、不动布局：调用方须给内容加安全区 padding
     * （OnApplyWindowInsetsListener 读 systemWindowInsets），
     * 顶栏避状态栏、底排按钮避导航栏。
     * 低版本降级：LIGHT_NAVIGATION_BAR 需 API 26，之前导航栏图标恒为浅色，
     * 故 API <26 时导航栏不透明、直接用 bgColor 铺底保可读（状态栏仍透明沉浸，
     * LIGHT_STATUS_BAR 需 API 23，之前状态栏同样改铺 bgColor）。
     */
    public static void applySystemBars(Activity activity, int bgColor) {
        if (activity == null) return;
        Window window = activity.getWindow();
        if (window == null) return;
        boolean light = isLightColor(bgColor);
        if (Build.VERSION.SDK_INT >= 30) {
            // API 30+ 正规沉浸式：decor 不再替内容避系统栏，insets 交给调用方 padding
            try {
                window.setDecorFitsSystemWindows(false);
            } catch (Exception ignored) {
            }
        }
        window.addFlags(WindowManager.LayoutParams.FLAG_DRAWS_SYSTEM_BAR_BACKGROUNDS);
        window.clearFlags(WindowManager.LayoutParams.FLAG_TRANSLUCENT_STATUS
                | WindowManager.LayoutParams.FLAG_TRANSLUCENT_NAVIGATION);
        window.setStatusBarColor(Build.VERSION.SDK_INT >= 23 ? Color.TRANSPARENT : bgColor);
        window.setNavigationBarColor(Build.VERSION.SDK_INT >= 26 ? Color.TRANSPARENT : bgColor);
        if (Build.VERSION.SDK_INT >= 29) {
            // 关掉系统给透明导航栏自动加的对比度衬底，背景与页面一致
            try {
                window.setNavigationBarContrastEnforced(false);
            } catch (Exception ignored) {
            }
        }
        View decor = window.getDecorView();
        int visibility = decor.getSystemUiVisibility();
        visibility |= View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN
                | View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION
                | View.SYSTEM_UI_FLAG_LAYOUT_STABLE;
        visibility &= ~(View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR
                | View.SYSTEM_UI_FLAG_LIGHT_NAVIGATION_BAR);
        if (light) {
            visibility |= View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR
                    | View.SYSTEM_UI_FLAG_LIGHT_NAVIGATION_BAR;
        }
        decor.setSystemUiVisibility(visibility);
        if (Build.VERSION.SDK_INT >= 30) {
            // API 30+ 正规通道（systemUiVisibility 已废弃，上面保留作兜底）
            try {
                WindowInsetsController controller = window.getInsetsController();
                if (controller != null) {
                    int appearance = light
                            ? WindowInsetsController.APPEARANCE_LIGHT_STATUS_BARS
                                    | WindowInsetsController.APPEARANCE_LIGHT_NAVIGATION_BARS
                            : 0;
                    controller.setSystemBarsAppearance(appearance,
                            WindowInsetsController.APPEARANCE_LIGHT_STATUS_BARS
                                    | WindowInsetsController.APPEARANCE_LIGHT_NAVIGATION_BARS);
                }
            } catch (Exception ignored) {
            }
        }
    }

    // ---------- 颜色工具（官方 RGB_Linear_Shade 复刻） ----------

    static int argb(int a, int r, int g, int b) {
        return (clamp(a, 0, 255) << 24) | (clamp(r, 0, 255) << 16)
                | (clamp(g, 0, 255) << 8) | clamp(b, 0, 255);
    }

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

    /**
     * 可下滑收回的底部弹层容器（changes23，本次根治真机不生效）：
     * 任意底部弹层（播放页设置/定时/音质/收藏窗/更多菜单/播放列表、
     * 平台选择卡片）统一用它作根布局，公开 API 只有 bindDialog /
     * setScrollChild 两处登记，调用方无需改动。
     *
     * 旧版真机拖不动的根源（按杀伤排序）：
     * 1) 只靠 onInterceptTouchEvent 判拖拽：从把手/标题/空白等不消费
     *    ACTION_DOWN 的子 View 起手时没有 touch target，系统后续 MOVE
     *    根本不再询问 onInterceptTouchEvent，拖拽永远起不来——而把手区
     *    正是用户最自然的起手处。ScrollView/ListView/SeekBar 调用
     *    requestDisallowInterceptTouchEvent 时同样能掐断拦截。
     * 2) 位移用 ev.getY() - downY 局部坐标：整层 translationY 下移后
     *    局部 Y 反向减小，位移被反馈衰减成约半速阶梯跟手，速度采样
     *    同样失真。
     * 3) 松手阈值层高 1/4 太高：高弹层拖一大截松手仍回弹，看起来
     *    就像下滑收回没生效；把手区 56dp 偏小也难起手。
     *
     * 改法：override dispatchTouchEvent 在分发入口统一判手势（不受
     * touch target 与 disallowIntercept 影响），位移/速度全用 raw
     * 坐标 1:1 跟手无衰减；把手区扩大到顶部 96dp；拦截 slop 降到
     * 约 6dp；松手位移 >72dp 或下滑速度 >600dp/s 即收回，否则回弹。
     * 内容还能向顶滚（ScrollView scrollY>0 / 列表不在首行）时不抢，
     * 滚到顶继续下拉才接管且锚点重置不跳变；横向占优先锁定让行
     * （滑杆横拖不受影响）；上推不抢（内容正常上滚，反向拉回顶
     * 继续下拉仍可接管）；接管时给
     * 子 View 发 ACTION_CANCEL 清按下态/停滚动跟踪，点按不受影响。
     */
    public static class DragSheetLayout extends LinearLayout {
        private Dialog dialog;
        private View scrollChild;
        private float downRawX, downRawY;
        private float downLocalY;
        private float anchorRawY;
        private float baseTranslationY;
        private boolean dragging;
        /** 本次手势已让行（横滑/上推），锁定不再抢，避免中途偷手势。 */
        private boolean yielded;
        /** 多指放弃拖拽后吞掉剩余事件，避免子 View 收到半截手势。 */
        private boolean swallowRest;
        /** 接管前内容滚过（先滚回顶）：接管锚点重置到当前指位防跳变。 */
        private boolean scrolledDuringGesture;
        /** 动画代次：新触摸/新动画作废旧 end action，防误 dismiss。 */
        private int animGeneration;
        private VelocityTracker velocity;

        public DragSheetLayout(Context context) {
            super(context);
            setOrientation(VERTICAL);
        }

        /** 绑定所属 Dialog（拖拽关闭时 dismiss 它）。 */
        public void bindDialog(Dialog dialog) { this.dialog = dialog; }

        /** 登记可滚动内容（ScrollView/ListView），滚到顶才允许拖拽收回。 */
        public void setScrollChild(View view) { this.scrollChild = view; }

        private float dp(float value) {
            return value * getResources().getDisplayMetrics().density;
        }

        private boolean contentCanScrollUp() {
            View v = scrollChild;
            if (v == null) v = findScrollable(this);
            if (v instanceof AbsListView) {
                AbsListView list = (AbsListView) v;
                if (list.getFirstVisiblePosition() > 0) return true;
                View first = list.getChildAt(0);
                return first != null && first.getTop() < list.getPaddingTop();
            }
            if (v instanceof ScrollView) return v.getScrollY() > 0;
            return v != null && v.canScrollVertically(-1);
        }

        private static View findScrollable(View v) {
            if (v instanceof AbsListView || v instanceof ScrollView) return v;
            if (v instanceof ViewGroup) {
                ViewGroup g = (ViewGroup) v;
                for (int i = 0; i < g.getChildCount(); i++) {
                    View found = findScrollable(g.getChildAt(i));
                    if (found != null) return found;
                }
            }
            return null;
        }

        @Override
        public boolean dispatchTouchEvent(MotionEvent ev) {
            switch (ev.getActionMasked()) {
                case MotionEvent.ACTION_DOWN: {
                    // 先作废进行中动画的 end action 再 cancel，防回弹中
                    // 抓层或收回动画末段触摸触发误 dismiss
                    animGeneration++;
                    animate().cancel();
                    downRawX = ev.getRawX();
                    downRawY = ev.getRawY();
                    baseTranslationY = getTranslationY();
                    downLocalY = ev.getY() + baseTranslationY;
                    dragging = false;
                    yielded = false;
                    swallowRest = false;
                    scrolledDuringGesture = contentCanScrollUp();
                    recycleVelocity();
                    velocity = VelocityTracker.obtain();
                    addVelocity(ev);
                    return super.dispatchTouchEvent(ev);
                }
                case MotionEvent.ACTION_MOVE: {
                    if (swallowRest) return true;
                    if (yielded) return super.dispatchTouchEvent(ev);
                    addVelocity(ev);
                    float rawY = ev.getRawY();
                    if (dragging) {
                        setTranslationY(Math.max(0f,
                                baseTranslationY + rawY - anchorRawY));
                        return true;
                    }
                    float dy = rawY - downRawY;
                    float dx = ev.getRawX() - downRawX;
                    float slop = Math.max(dp(3f), Math.min(dp(6f),
                            ViewConfiguration.get(getContext())
                                    .getScaledTouchSlop() * 0.75f));
                    // 横向占优先锁定让行：滑杆横拖/横滑不被抢
                    if (Math.abs(dx) > slop && Math.abs(dx) >= Math.abs(dy)) {
                        yielded = true;
                        return super.dispatchTouchEvent(ev);
                    }
                    // 上推不抢也不锁定：内容正常上滚；若反向拉回顶继续
                    // 下拉，下面的接管判定仍可触发（锚点重置不跳变）
                    if (contentCanScrollUp()) scrolledDuringGesture = true;
                    // 顶部把手区（96dp 内）起手恒可拖；其余区域内容滚到顶才拖
                    boolean fromHandle = downLocalY < dp(96f);
                    if (dy > slop && dy > Math.abs(dx)
                            && (fromHandle || !contentCanScrollUp())) {
                        dragging = true;
                        // 内容先滚回顶才接管时锚点重置到当前指位，整层从
                        // 当前位置 1:1 跟手不跳变；其余锚在起手+slop，
                        // 位移扣掉 slop 起步同样不跳
                        anchorRawY = (scrolledDuringGesture && !fromHandle)
                                ? rawY : downRawY + slop;
                        MotionEvent cancel = MotionEvent.obtain(ev);
                        cancel.setAction(MotionEvent.ACTION_CANCEL);
                        super.dispatchTouchEvent(cancel);
                        cancel.recycle();
                        setTranslationY(Math.max(0f,
                                baseTranslationY + rawY - anchorRawY));
                        return true;
                    }
                    return super.dispatchTouchEvent(ev);
                }
                case MotionEvent.ACTION_POINTER_DOWN: {
                    if (dragging) {
                        // 第二指落下：放弃本次拖拽回弹，剩余事件全吞
                        dragging = false;
                        swallowRest = true;
                        recycleVelocity();
                        animate().translationY(0f).setDuration(200)
                                .withEndAction(null).start();
                        return true;
                    }
                    return super.dispatchTouchEvent(ev);
                }
                case MotionEvent.ACTION_UP:
                case MotionEvent.ACTION_CANCEL: {
                    if (swallowRest) {
                        swallowRest = false;
                        recycleVelocity();
                        return true;
                    }
                    if (!dragging) {
                        recycleVelocity();
                        return super.dispatchTouchEvent(ev);
                    }
                    boolean cancelled =
                            ev.getActionMasked() == MotionEvent.ACTION_CANCEL;
                    addVelocity(ev);
                    float vy = 0f;
                    if (velocity != null) {
                        velocity.computeCurrentVelocity(1000);
                        vy = velocity.getYVelocity();
                    }
                    recycleVelocity();
                    dragging = false;
                    yielded = true;
                    float translation = getTranslationY();
                    // 位移 >72dp 或下滑速度 >600dp/s（且已实际下移一小段，
                    // 防原地快抖误关）即收回；系统 CANCEL 只回弹不关闭
                    boolean dismiss = !cancelled
                            && (translation > dp(72f)
                            || (vy > dp(600f) && translation > dp(12f)));
                    if (dismiss && dialog != null) {
                        final int generation = ++animGeneration;
                        final Dialog target = dialog;
                        animate().translationY(getHeight()).setDuration(180)
                                .withEndAction(() -> {
                                    if (generation != animGeneration) return;
                                    target.dismiss();
                                    setTranslationY(0f);
                                }).start();
                    } else {
                        animate().translationY(0f).setDuration(200)
                                .withEndAction(null).start();
                    }
                    return true;
                }
                default:
                    return swallowRest || dragging
                            || super.dispatchTouchEvent(ev);
            }
        }

        // 手势判定全在 dispatchTouchEvent，拦截层不再参与，避免与
        // dispatch 状态打架；子 View 的 disallowIntercept 也不影响判定
        @Override
        public boolean onInterceptTouchEvent(MotionEvent ev) {
            return false;
        }

        @Override
        public boolean onTouchEvent(MotionEvent ev) {
            return dragging || super.onTouchEvent(ev);
        }

        /** 速度采样用 raw 坐标：局部坐标会被整层平移反馈衰减。 */
        private void addVelocity(MotionEvent ev) {
            if (velocity == null) return;
            MotionEvent copy = MotionEvent.obtain(ev);
            copy.setLocation(ev.getRawX(), ev.getRawY());
            velocity.addMovement(copy);
            copy.recycle();
        }

        private void recycleVelocity() {
            if (velocity != null) { velocity.recycle(); velocity = null; }
        }
    }
}
