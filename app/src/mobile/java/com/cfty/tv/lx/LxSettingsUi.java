package com.cfty.tv.lx;

import android.content.Context;
import android.view.View;
import android.view.ViewGroup;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;

import java.io.File;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Date;
import java.util.List;
import java.util.Locale;

/**
 * 落雪设置页辅助：官方设置键的默认值读取、字体倍率、来源名称（原名/别名）、
 * 桌面歌词配色组合、不喜欢规则、资源缓存统计/清理、错误日志内存缓冲，
 * 以及设置页单选/色块用的自动换行布局。
 *
 * 设置统一存 LxStore settings.json，键名照官方扁平键（见 settings_official.md）。
 */
public final class LxSettingsUi {

    private LxSettingsUi() {
    }

    // ---------- 字体大小（官方 @font_size，本壳存 settings 键 fontSize） ----------

    public static final String KEY_FONT_SIZE = "fontSize";
    /** 官方六档：更小/小/标准/大/更大/非常大。 */
    public static final String[] FONT_SIZE_VALUES = {"0.8", "0.9", "1", "1.1", "1.2", "1.3"};
    public static final String[] FONT_SIZE_NAMES = {"更小", "小", "标准", "大", "更大", "非常大"};

    /** 读字体倍率，兼容字符串/数字两种存法，非法回退 1。 */
    public static float fontScale(LxStore store) {
        try {
            JsonObject settings = store.loadSettings();
            if (settings.has(KEY_FONT_SIZE) && !settings.get(KEY_FONT_SIZE).isJsonNull()) {
                JsonElement el = settings.get(KEY_FONT_SIZE);
                float value = Float.parseFloat(el.isJsonPrimitive()
                        ? el.getAsString() : el.toString());
                if (value >= 0.5f && value <= 2f) return value;
            }
        } catch (Exception ignored) {
        }
        return 1f;
    }

    /** 当前倍率对应的官方档位值字符串（取最接近的一档）。 */
    public static String fontSizeValue(LxStore store) {
        float scale = fontScale(store);
        String best = "1";
        float bestDiff = Float.MAX_VALUE;
        for (String value : FONT_SIZE_VALUES) {
            float diff = Math.abs(Float.parseFloat(value) - scale);
            if (diff < bestDiff) {
                bestDiff = diff;
                best = value;
            }
        }
        return best;
    }

    // ---------- 歌曲来源名称（common.sourceNameType：real 原名 / alias 别名） ----------

    /** 官方 zh-cn 文案：source_real_* / source_alias_*。 */
    public static String sourceName(String code, boolean real) {
        if (code == null) return "";
        switch (code) {
            case "kw": return real ? "酷我音乐" : "小蜗音乐";
            case "kg": return real ? "酷狗音乐" : "小枸音乐";
            case "tx": return real ? "企鹅音乐" : "小秋音乐";
            case "wy": return real ? "网易音乐" : "小芸音乐";
            case "mg": return real ? "咪咕音乐" : "小蜜音乐";
            case "bd": return real ? "百度音乐" : "小杜音乐";
            case "local": return "本地音乐";
            default: return code;
        }
    }

    public static boolean isRealSourceName(LxStore store) {
        return "real".equals(store.getSettingString("common.sourceNameType", "alias"));
    }

    // ---------- 桌面歌词主题色（官方 9 组 已播放色/阴影色） ----------

    /** 每组 {已播放色, 阴影色}，存 desktopLyric.style.lyricPlayedColor / lyricShadowColor。 */
    public static final String[][] DESKTOP_LYRIC_COLORS = {
            {"#08e664", "rgba(0, 0, 0, 0.6)"},
            {"#fffa12", "rgba(0, 0, 0, 0.6)"},
            {"#019ce4", "rgba(0, 0, 0, 0.6)"},
            {"#ff1222", "rgba(0, 0, 0, 0.6)"},
            {"#ef6976", "rgba(0, 0, 0, 0.6)"},
            {"#c851d4", "rgba(0, 0, 0, 0.6)"},
            {"#ffa600", "rgba(0, 0, 0, 0.6)"},
            {"#000000", "#ffffff"},
            {"#ffffff", "rgba(0, 0, 0, 0.6)"},
    };

    /** 解析 #RRGGBB / rgba(r,g,b,a) 为 ARGB，失败返回 fallback。 */
    public static int parseColor(String text, int fallback) {
        if (text == null) return fallback;
        String s = text.trim();
        try {
            if (s.startsWith("#")) {
                long value = Long.parseLong(s.substring(1), 16);
                if (s.length() == 7) return (int) (0xFF000000L | value);
                if (s.length() == 9) return (int) value;
                return fallback;
            }
            if (s.startsWith("rgb")) {
                int open = s.indexOf('(');
                int close = s.indexOf(')', open);
                if (open < 0 || close < 0) return fallback;
                String[] parts = s.substring(open + 1, close).split(",");
                if (parts.length < 3) return fallback;
                int r = clamp255(Integer.parseInt(parts[0].trim()));
                int g = clamp255(Integer.parseInt(parts[1].trim()));
                int b = clamp255(Integer.parseInt(parts[2].trim()));
                int a = 255;
                if (parts.length > 3) {
                    double alpha = Double.parseDouble(parts[3].trim());
                    a = clamp255((int) Math.round(alpha <= 1 ? alpha * 255 : alpha));
                }
                return (a << 24) | (r << 16) | (g << 8) | b;
            }
        } catch (Exception ignored) {
        }
        return fallback;
    }

    private static int clamp255(int value) {
        return Math.max(0, Math.min(255, value));
    }

    // ---------- 「不喜欢的歌曲」规则（dislike.rules，一行一条 歌名@歌手） ----------

    public static final String KEY_DISLIKE_RULES = "dislike.rules";

    public static String dislikeRules(LxStore store) {
        String rules = store.getSettingString(KEY_DISLIKE_RULES, "");
        return rules == null ? "" : rules;
    }

    public static int dislikeRuleCount(String rules) {
        if (rules == null) return 0;
        int count = 0;
        for (String line : rules.split("\n")) {
            if (!line.trim().isEmpty()) count++;
        }
        return count;
    }

    /**
     * 规则匹配（官方语义）：「歌名@歌手」指定某歌手的某首歌、「歌名」指定某首歌、
     * 「@歌手」指定某歌手；名字里的 @ 在规则里写成 #。
     */
    public static boolean matchesDislikeRule(String rules, String name, String singer) {
        if (rules == null || rules.trim().isEmpty()) return false;
        String songName = name == null ? "" : name.trim().replace('@', '#');
        String artist = singer == null ? "" : singer.trim().replace('@', '#');
        for (String raw : rules.split("\n")) {
            String line = raw.trim();
            if (line.isEmpty()) continue;
            int at = line.indexOf('@');
            if (at < 0) {
                if (line.equals(songName)) return true;
            } else {
                String ruleName = line.substring(0, at).trim();
                String ruleSinger = line.substring(at + 1).trim();
                boolean nameOk = ruleName.isEmpty() || ruleName.equals(songName);
                boolean singerOk = ruleSinger.isEmpty() || ruleSinger.equals(artist);
                if (nameOk && singerOk && (!ruleName.isEmpty() || !ruleSinger.isEmpty())) {
                    return true;
                }
            }
        }
        return false;
    }

    // ---------- 资源缓存统计 / 清理 ----------

    public static long dirSize(File file) {
        if (file == null || !file.exists()) return 0;
        if (file.isFile()) return file.length();
        long total = 0;
        File[] children = file.listFiles();
        if (children != null) {
            for (File child : children) total += dirSize(child);
        }
        return total;
    }

    /** 删除目录内容（保留目录本身），返回删除的文件数。 */
    public static int clearDir(File file) {
        if (file == null || !file.exists()) return 0;
        if (file.isFile()) return file.delete() ? 1 : 0;
        int count = 0;
        File[] children = file.listFiles();
        if (children != null) {
            for (File child : children) {
                count += clearDir(child);
                if (child.isDirectory()) child.delete();
            }
        }
        return count;
    }

    public static String formatSize(long bytes) {
        if (bytes < 1024) return bytes + " B";
        if (bytes < 1024 * 1024) {
            return String.format(Locale.getDefault(), "%.1f KiB", bytes / 1024f);
        }
        if (bytes < 1024L * 1024 * 1024) {
            return String.format(Locale.getDefault(), "%.1f MiB", bytes / 1024f / 1024f);
        }
        return String.format(Locale.getDefault(), "%.2f GiB", bytes / 1024f / 1024f / 1024f);
    }

    /** 应用缓存目录（内部 + 外部），资源缓存管理统计/清理的对象。 */
    public static List<File> cacheDirs(Context context) {
        List<File> dirs = new ArrayList<>();
        try {
            File internal = context.getCacheDir();
            if (internal != null) dirs.add(internal);
        } catch (Exception ignored) {
        }
        try {
            File external = context.getExternalCacheDir();
            if (external != null && !dirs.contains(external)) dirs.add(external);
        } catch (Exception ignored) {
        }
        return dirs;
    }

    // ---------- 错误日志（官方两开关为内存变量不持久化，日志内存缓冲） ----------

    /** 记录同步日志（官方 global.lx.isEnableSyncLog，每次启动重置）。 */
    public static volatile boolean syncLogEnabled = false;
    /** 记录自定义源日志（官方 global.lx.isEnableUserApiLog，每次启动重置）。 */
    public static volatile boolean userApiLogEnabled = false;

    private static final int MAX_LOG_LINES = 300;
    private static final List<String> LOG_LINES = new ArrayList<>();

    public static void logSync(String message) {
        if (syncLogEnabled) appendLog("sync", message);
    }

    public static void logUserApi(String message) {
        if (userApiLogEnabled) appendLog("userApi", message);
    }

    /** 通用错误：任一日志开关开着才记录。 */
    public static void logError(String message) {
        if (syncLogEnabled || userApiLogEnabled) appendLog("error", message);
    }

    private static void appendLog(String tag, String message) {
        String time = new SimpleDateFormat("MM-dd HH:mm:ss", Locale.getDefault())
                .format(new Date());
        synchronized (LOG_LINES) {
            LOG_LINES.add(0, time + " [" + tag + "] " + (message == null ? "" : message));
            while (LOG_LINES.size() > MAX_LOG_LINES) {
                LOG_LINES.remove(LOG_LINES.size() - 1);
            }
        }
    }

    /** 日志文本，最新在前（官方查看日志弹窗顺序）。 */
    public static String logText() {
        synchronized (LOG_LINES) {
            if (LOG_LINES.isEmpty()) return "";
            StringBuilder sb = new StringBuilder();
            for (String line : LOG_LINES) sb.append(line).append('\n');
            return sb.toString().trim();
        }
    }

    public static void clearLog() {
        synchronized (LOG_LINES) {
            LOG_LINES.clear();
        }
    }

    // ---------- 自动换行布局（官方单选列表横排换行 / 主题色块网格） ----------

    /** 简单流式布局：子 View 按行排布，超宽换行，行距/列距固定像素。 */
    public static class FlowLayout extends ViewGroup {
        private final int horizontalSpacing;
        private final int verticalSpacing;

        public FlowLayout(Context context, int horizontalSpacing, int verticalSpacing) {
            super(context);
            this.horizontalSpacing = horizontalSpacing;
            this.verticalSpacing = verticalSpacing;
        }

        @Override
        protected void onMeasure(int widthMeasureSpec, int heightMeasureSpec) {
            int width = MeasureSpec.getSize(widthMeasureSpec);
            int available = width - getPaddingLeft() - getPaddingRight();
            int x = 0;
            int y = 0;
            int rowHeight = 0;
            for (int i = 0; i < getChildCount(); i++) {
                View child = getChildAt(i);
                if (child.getVisibility() == GONE) continue;
                measureChild(child, widthMeasureSpec, heightMeasureSpec);
                int childWidth = child.getMeasuredWidth();
                int childHeight = child.getMeasuredHeight();
                if (x > 0 && x + childWidth > available) {
                    x = 0;
                    y += rowHeight + verticalSpacing;
                    rowHeight = 0;
                }
                x += childWidth + horizontalSpacing;
                rowHeight = Math.max(rowHeight, childHeight);
            }
            int height = getPaddingTop() + getPaddingBottom() + y + rowHeight;
            setMeasuredDimension(width, resolveSize(height, heightMeasureSpec));
        }

        @Override
        protected void onLayout(boolean changed, int l, int t, int r, int b) {
            int available = r - l - getPaddingLeft() - getPaddingRight();
            int x = getPaddingLeft();
            int y = getPaddingTop();
            int rowHeight = 0;
            for (int i = 0; i < getChildCount(); i++) {
                View child = getChildAt(i);
                if (child.getVisibility() == GONE) continue;
                int childWidth = child.getMeasuredWidth();
                int childHeight = child.getMeasuredHeight();
                if (x > getPaddingLeft() && x - getPaddingLeft() + childWidth > available) {
                    x = getPaddingLeft();
                    y += rowHeight + verticalSpacing;
                    rowHeight = 0;
                }
                child.layout(x, y, x + childWidth, y + childHeight);
                x += childWidth + horizontalSpacing;
                rowHeight = Math.max(rowHeight, childHeight);
            }
        }
    }
}
