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
import android.view.ViewGroup;
import android.view.ViewOutlineProvider;
import android.view.Window;
import android.view.WindowInsetsController;
import android.view.WindowManager;

import android.widget.EditText;
import android.widget.TextView;

import java.util.Arrays;
import java.util.Collections;
import java.util.List;

/**
 * 落雪主题色（源自 lyswhut/lx-music-mobile v1.9.4，src/theme/themes/createThemes.js）。
 *
 * changes25 老楚定版精简：内置主题只留 2 个——red「天扬红」（亮）与
 * black「天扬灰」（暗，changes29 由「暗黑」改名，id 沿用官方 black 以兼容旧存与跟随系统逻辑），
 * 其余 14 个官方主题删除。旧存 theme.id 是已删主题时 isValidId 返回
 * false，selectedId()/byId() 一律回退天扬红，不需要迁移步骤。
 * 天扬灰 primary 不用官方浅灰、改天扬红点缀：播放页当前行/指示点等
 * 直接取 primaryColor，暗色下仍是红系，与 accentColor 统一；
 * 开关/分段等选中填充走 selectedBackgroundColor（changes30 白底深字）。
 * 派生色按官方 colorUtils.js 的 RGB_Linear_Shade 线性明暗算法 +
 * utils.js 的步进规则复刻：浅色主题 dark 档每步 -0.1、light 档
 * 每步 +0.2，深色主题（black）反之。
 *
 * 当前主题存 LxStore settings 的 "theme.id"（官方同名 key，默认 red「天扬红」，
 * 随全量备份/WebDAV 同步）。跟随系统有两种等价写法、互通读取：
 * 官方写法 "common.isAutoTheme"=true（此时 "theme.id" 保留所选亮色主题，
 * 系统深色用 black、亮色用 theme.id），与本壳旧写法 "theme.id"="auto"
 * （亮色回退默认天扬红）。任一成立即 isAuto()；本类写操作会把两种写法
 * 归一化（theme.id 写回具体主题 + isAutoTheme 写布尔），旧数据读到即生效、
 * 下次写主题时自动迁移，不需要单独迁移步骤。
 *
 *
 * changes27：已删设置 theme.hideBgDark / theme.dynamicBg / theme.fontShadow
 * 的读写入口整套移除，旧存值不再被读取（存键保留、备份兼容）。
 *
 * 沉浸式系统栏：applySystemBars(activity, 页面背景色) 让内容延伸到状态栏/
 * 导航栏之下、系统栏透明，并按背景明暗自动切深/浅图标（浅底深图标、
 * 深底浅图标），避免白底白图标看不清；调用方须自己给内容加安全区 padding
 * （WindowInsets），别让顶栏/底排按钮被系统栏遮住。
 *
 * changes26：底部弹层边缘下滑收回整套已撤（真机多次不生效且与进度条
 * 手势互相干扰，老楚定版放弃），弹层统一点空白处关闭，不再提供拖拽容器。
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

        /** 主色浅色底（官方 c-primary-background = light-400 alpha 0.3），适合选中行/标签底。
         *  天扬灰（changes31）：红只留播放键与当前歌词，选中行底改白 alpha。 */
        public int primaryBackgroundColor() {
            return dark ? withAlpha(rgb(245, 245, 247), 30)
                    : withAlpha(primaryLightColor(4), 77);
        }

        /** c-main-background：浅色主题纯白，天扬灰深灰蓝 #3A3A4A（changes28，
         *  老楚定版：纯黑太费眼，换深灰蓝柔和底，全站暗色统一这一档）。 */
        public int mainBackgroundColor() {
            return dark ? rgb(58, 58, 74) : rgb(255, 255, 255);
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

        /** 压在主色上的文字色：按主色亮度取白或黑，保证可读（两主题主色同为天扬红，取白）。 */
        // ---------- 设计系统变量（照网页播放器 Apple Music 式配色） ----------
        // 一套变量收敛全站：浅灰底/近白卡片/标志红点缀/三级文字灰度/极淡分割线，
        // 暗色整套切换。主题色块只决定明暗，点缀色统一标志红，不再涂满顶栏。

        /** 页面底 --bg。天扬灰为深灰蓝 #3A3A4A（changes28，不再纯黑）。 */
        public int bgColor() { return dark ? rgb(58, 58, 74) : rgb(243, 243, 246); }

        /** 卡片底 --surface。天扬灰比页面底亮一档 #454556，卡片与底分得开。 */
        public int surfaceColor() { return dark ? rgb(69, 69, 86) : rgb(250, 250, 252); }

        /** 次级卡片/按下态 --surface-2。天扬灰再亮一档 #525264。 */
        public int surface2Color() { return dark ? rgb(82, 82, 100) : rgb(238, 238, 239); }

        /** 胶囊/输入框填充 --fill。 */
        public int fillColor() { return dark ? argb(64, 186, 186, 206) : argb(31, 120, 120, 128); }

        /** 一级文字 --label。 */
        public int labelColor() { return dark ? rgb(245, 245, 247) : rgb(28, 28, 30); }

        /** 二级文字 --label-2。 */
        public int label2Color() { return dark ? argb(173, 235, 235, 245) : argb(184, 60, 60, 67); }

        /** 三级文字/说明 --label-3。 */
        public int label3Color() { return dark ? argb(140, 235, 235, 245) : argb(140, 60, 60, 67); }

        /** 天扬红 --accent（网易云式正红 #EC4141），与播放页 ACCENT 同色。
         *  天扬红主题全站一种红；天扬灰（changes31 老楚定版）红只留
         *  播放大键与当前歌词两处焦点，其余控件/点缀走 controlColor 白。 */
        public int accentColor() { return rgb(236, 65, 65); }

        /**
         * 控件/点缀色（changes31）：滑杆线与滑块、勾选框、迷你栏三键与
         * 进度、底栏选中、平台/标签选中、弹窗按钮、加载圈等统一走这里——
         * 天扬灰白色 #F5F5F7（与选中态白底同档），天扬红保持品牌红。
         * LxActivity.PRIMARY/PRIMARY_DARK 静态色即由此派生，一处改全站。
         */
        public int controlColor() { return dark ? rgb(245, 245, 247) : accentColor(); }

        /** 控件深一档（链接小字/迷你栏图标/音质徽章）：天扬灰同白，亮色红深档。 */
        public int controlDarkColor() { return dark ? rgb(245, 245, 247) : accentDarkColor(); }

        /** 控件色带透明度（滑杆未播段等）：天扬灰白 alpha、亮色红 alpha。 */
        public int controlColorWithAlpha(int alpha) {
            return withAlpha(controlColor(), alpha);
        }

        /** 天扬红深一档（按下/小字链接）。 */
        public int accentDarkColor() { return rgb(204, 42, 42); }

        /** 极淡分割线 --separator。 */
        public int separatorColor() { return dark ? argb(110, 150, 150, 170) : argb(46, 60, 60, 67); }

        /** 毛玻璃底 --glass（无真模糊时的半透明近似）。 */
        public int glassColor() { return dark ? argb(210, 69, 69, 86) : argb(199, 255, 255, 255); }

        /**
         * 普通按钮底色（changes29 老楚定版）：天扬灰下大红按钮铺满太刺眼，
         * 改深灰底（surface2 一档）+ 白字；天扬红（亮）主题保持红底白字，
         * 品牌色不丢。选中态见 selectedBackgroundColor（changes30）。
         */
        public int buttonBackgroundColor() { return dark ? rgb(82, 82, 100) : accentColor(); }

        /** 普通按钮按下态：天扬灰再亮一档，亮色用天扬红深一档。 */
        public int buttonPressedColor() { return dark ? rgb(96, 96, 116) : accentDarkColor(); }

        /** 普通按钮字色：两主题都白字（深灰底/红底都压得住）。 */
        public int buttonTextColor() { return rgb(255, 255, 255); }

        /**
         * 选中态底色（changes30 老楚定版）：天扬灰下开关/分段选中段
         * 满红太别扭，照大厂深色做法改白底深字，红只留播放键/当前行/
         * 收藏等点缀；天扬红（亮）主题保持红底白字不变。
         * 全站选中填充（设置分段/开关、播放页设置 chips 等）统一走这里。
         */
        public int selectedBackgroundColor() {
            return dark ? rgb(245, 245, 247) : accentColor();
        }

        /** 选中态字色：与 selectedBackgroundColor 配对（天扬灰深字、亮色白字）。 */
        public int selectedTextColor() {
            return dark ? rgb(28, 28, 30) : rgb(255, 255, 255);
        }

        public int onPrimaryColor() {
            double luminance = (0.299 * red(primaryColor)
                    + 0.587 * green(primaryColor) + 0.114 * blue(primaryColor)) / 255.0;
            return luminance > 0.65 ? rgb(33, 33, 33) : rgb(255, 255, 255);
        }
    }

    /** 2 个内置主题（changes25 精简）：天扬红排第一且为默认，天扬灰为唯一暗色（changes29 改名）。 */
    private static final List<Theme> THEMES = Collections.unmodifiableList(Arrays.asList(
            new Theme("red", "天扬红", false, rgb(236, 65, 65), rgb(33, 33, 33), ""),
            // 天扬灰 primary 用天扬红点缀（非官方浅灰）：暗色下选中态仍红系，
            // 与 accentColor 同色；明暗区分靠 dark 标志与整套设计变量。
            new Theme("black", "天扬灰", true, rgb(236, 65, 65), rgb(255, 255, 255), "landingMoon.png")
    ));

    /** 全部内置主题（不可变列表），供选主题 UI 直接遍历。 */
    public static List<Theme> all() {
        return THEMES;
    }

    /** 按 id 查主题；未知/已删 id / "auto" 返回默认天扬红（auto 的解析见实例 current()）。 */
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

    /** settings 里 theme.id 的原始值，未设置/非法/已删主题返回 null（内部判旧写法用）。 */
    private String rawThemeId() {
        String id = store.getSettingString(KEY_THEME_ID, null);
        return isValidId(id) ? id : null;
    }

    /**
     * 所选的具体主题 id（跟随系统时的亮色主题），永远是 2 个内置 id 之一：
     * theme.id 为具体 id 时即它本身；theme.id 为旧写法 "auto"、未设置、非法
     * 或已删主题时回退默认天扬红。设置页画主题色块选中态用这个，不要用 currentId()。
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
     * 只接受 2 个具体 id，传 "auto"/非法/已删主题返回 false 且不改。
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
    public static void styleRoundedDialog(Dialog dialog, int bgColor, int radiusPx,
                                          int textColor, int subTextColor, int accentColor) {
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
        // changes28 根治天扬灰弹窗一片黑看不清：AlertDialog 自带标题/正文/
        // 列表项/输入框文字走的是壳子亮色主题默认深色字，旧版只换了卡片
        // 底色没换字色，深底压深字。现遍历 decor 把「与底色同明暗」的
        // 默认字色换成主题 label 色（已按主题设过的红/灰字不动），
        // 对话框按钮（button1/2/3）统一天扬红，不再是系统蓝。
        recolorDialogText(decor, bgColor, textColor, subTextColor, accentColor);
        // setItems 列表项在 show 后布局时才建出来，create 时遍历不到；
        // 延迟再刷一次，列表项（回收复用）也跟上主题色。
        decor.postDelayed(() -> recolorDialogText(decor, bgColor, textColor,
                subTextColor, accentColor), 120);
        decor.setOutlineProvider(new ViewOutlineProvider() {
            @Override
            public void getOutline(View view, Outline outline) {
                outline.setRoundRect(0, 0, view.getWidth(), view.getHeight(), radiusPx);
            }
        });
        decor.setClipToOutline(true);
    }

    /** 递归给弹窗内文字上主题色（见 styleRoundedDialog 说明）。 */
    private static void recolorDialogText(View view, int bgColor, int textColor,
                                          int subTextColor, int accentColor) {
        if (view == null) return;
        if (view instanceof TextView) {
            TextView text = (TextView) view;
            int id = text.getId();
            if (id == android.R.id.button1 || id == android.R.id.button2
                    || id == android.R.id.button3) {
                text.setTextColor(accentColor);
            } else if (text instanceof EditText) {
                // 输入框默认深色字+灰提示，暗底下同样看不清，整行跟主题
                text.setTextColor(textColor);
                text.setHintTextColor(subTextColor);
            } else {
                int current = text.getCurrentTextColor();
                boolean bgDark = luminance(bgColor) < 0.5;
                double lum = luminance(current);
                // 只救与底色撞明暗的默认字：深底上的深字 / 浅底上的近白字。
                // 已按主题设的次要灰（中亮度）、天扬红选中字不在此列，不动。
                if ((bgDark && lum < 0.35) || (!bgDark && lum > 0.85)) {
                    text.setTextColor(textColor);
                }
            }
        }
        if (view instanceof ViewGroup) {
            ViewGroup group = (ViewGroup) view;
            for (int i = 0; i < group.getChildCount(); i++) {
                recolorDialogText(group.getChildAt(i), bgColor, textColor,
                        subTextColor, accentColor);
            }
        }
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
}
