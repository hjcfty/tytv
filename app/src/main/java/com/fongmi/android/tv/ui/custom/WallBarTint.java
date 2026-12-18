package com.fongmi.android.tv.ui.custom;

import android.app.Activity;
import android.graphics.Bitmap;
import android.graphics.Color;
import android.graphics.drawable.BitmapDrawable;
import android.graphics.drawable.ColorDrawable;
import android.graphics.drawable.Drawable;
import android.view.View;
import android.view.Window;
import android.widget.ImageView;

import androidx.core.view.WindowCompat;
import androidx.core.view.WindowInsetsControllerCompat;

import com.fongmi.android.tv.R;
import com.fongmi.android.tv.setting.Setting;

/**
 * 状态栏/导航键图标明暗跟随壁纸顶部/底部区域，与外观主题解耦。
 *
 * <p>壁纸铺满全屏并延伸到系统栏底下，图标颜色只跟主题走时，深色壁纸配浅色主题
 * （深色图标）或浅色壁纸配深色主题（白色图标）都会撞色看不清。这里在壁纸加载后
 * 按 centerCrop 的实际显示区域采样顶部/底部条带的平均明暗，缓存结论供各页面套用；
 * 没有可用采样时返回 null，调用方回退主题逻辑。
 */
public final class WallBarTint {

    private static volatile Boolean topLight;
    private static volatile Boolean bottomLight;

    private WallBarTint() {
    }

    /** 壁纸加载/更换后调用：重新采样并立即套用到宿主窗口。 */
    public static void update(CustomWallView wall) {
        if (wall == null) return;
        sample(wall);
        if (wall.getContext() instanceof Activity activity) apply(activity);
    }

    /** 把缓存的壁纸明暗结论套到窗口；无采样时返回 false，调用方回退主题逻辑。 */
    public static boolean apply(Activity activity) {
        Boolean top = topLight;
        Boolean bottom = bottomLight;
        if (activity == null || top == null || bottom == null) return false;
        Window window = activity.getWindow();
        WindowInsetsControllerCompat controller = WindowCompat.getInsetsController(window, window.getDecorView());
        controller.setAppearanceLightStatusBars(top);
        controller.setAppearanceLightNavigationBars(bottom);
        return true;
    }

    /** 壁纸顶部是否偏亮（true=用深色状态栏图标）；无采样返回 null。 */
    public static Boolean topLight() {
        return topLight;
    }

    /** 壁纸底部是否偏亮（true=用深色导航键图标）；无采样返回 null。 */
    public static Boolean bottomLight() {
        return bottomLight;
    }

    /** 任意颜色是否偏亮（true=在其上用深色图标）。 */
    public static boolean isLightColor(int color) {
        return luminance(Color.red(color), Color.green(color), Color.blue(color)) > 0.55;
    }

    private static void sample(CustomWallView wall) {
        try {
            ImageView image = wall.findViewById(R.id.image);
            Drawable drawable = image == null ? null : image.getDrawable();
            if (drawable instanceof ColorDrawable color) {
                boolean light = isLightColor(color.getColor());
                topLight = light;
                bottomLight = light;
                return;
            }
            Bitmap bitmap = drawable instanceof BitmapDrawable bitmapDrawable ? bitmapDrawable.getBitmap() : null;
            if (bitmap == null || bitmap.isRecycled() || bitmap.getWidth() <= 0 || bitmap.getHeight() <= 0) {
                // 视频/GIF 壁纸拿不到静态帧时用壁纸主色近似，总比只跟主题准。
                int fallback = Setting.getWallColor();
                if (fallback == 0) return;
                boolean light = isLightColor(fallback);
                topLight = light;
                bottomLight = light;
                return;
            }
            int viewWidth = wall.getWidth();
            int viewHeight = wall.getHeight();
            // centerCrop：按实际显示区域把屏幕顶部/底部条带映射回位图坐标再采样，
            // 避免裁掉的部分误导结论。视图还没量好时退化为位图自身上下条带。
            double scale = viewWidth > 0 && viewHeight > 0
                    ? Math.max((double) viewWidth / bitmap.getWidth(), (double) viewHeight / bitmap.getHeight())
                    : 1.0;
            double offsetY = viewHeight > 0 ? (viewHeight - bitmap.getHeight() * scale) / 2.0 : 0;
            double band = viewHeight > 0 ? Math.max(24, viewHeight * 0.04) : bitmap.getHeight() * 0.04;
            topLight = bandLight(bitmap, scale, offsetY, 0, band);
            bottomLight = viewHeight > 0
                    ? bandLight(bitmap, scale, offsetY, viewHeight - band, viewHeight)
                    : bandLight(bitmap, scale, offsetY, bitmap.getHeight() - band, bitmap.getHeight());
        } catch (RuntimeException ignored) {
            // 采样失败保持旧结论/回退主题，不能影响壁纸本身显示。
        }
    }

    private static boolean bandLight(Bitmap bitmap, double scale, double offsetY, double fromY, double toY) {
        int width = bitmap.getWidth();
        int height = bitmap.getHeight();
        int y0 = clamp((int) Math.round((fromY - offsetY) / scale), 0, height - 1);
        int y1 = clamp((int) Math.round((toY - offsetY) / scale), y0 + 1, height);
        long sum = 0;
        int count = 0;
        int stepX = Math.max(1, width / 48);
        int stepY = Math.max(1, (y1 - y0) / 12);
        for (int y = y0; y < y1; y += stepY) {
            for (int x = 0; x < width; x += stepX) {
                int pixel = bitmap.getPixel(x, y);
                sum += Math.round(luminance(Color.red(pixel), Color.green(pixel), Color.blue(pixel)) * 1000);
                count++;
            }
        }
        return count > 0 && (sum / (double) count) > 550;
    }

    private static double luminance(int r, int g, int b) {
        // 感知明度近似，足够区分图标该用黑还是白。
        return Math.sqrt(0.299 * r * r + 0.587 * g * g + 0.114 * b * b) / 255.0;
    }

    private static int clamp(int value, int min, int max) {
        return Math.max(min, Math.min(max, value));
    }
}
