package com.cfty.tv.modules;

import android.app.AlertDialog;
import android.graphics.Color;
import android.graphics.Outline;
import android.graphics.drawable.GradientDrawable;
import android.view.View;
import android.view.ViewGroup;
import android.view.ViewOutlineProvider;
import android.view.Window;
import android.view.WindowManager;
import android.widget.Button;
import android.widget.ListView;
import android.widget.TextView;

/** 第一百一十一刀：模块全部弹窗统一圆角——菜单/详情/导入/信任确认/
 *  错误/入口选择等都走这里，窗口背景圆角 + decor 按圆角裁剪，
 *  红白/黑色双主题跟随天扬应用主题，标题/正文/按钮/列表字色同步，
 *  不再直角白框。按钮自身圆角（第一百零五刀 smooth）保持不变。 */
final class ModuleDialogs {
    private ModuleDialogs() {}

    static AlertDialog show(AlertDialog.Builder builder) {
        return show(builder.create());
    }

    static AlertDialog show(AlertDialog dialog) {
        dialog.show();
        round(dialog);
        return dialog;
    }

    private static void round(AlertDialog dialog) {
        Window window = dialog.getWindow();
        if (window == null) return;
        boolean light = dialog.getContext()
                .getSharedPreferences("ty_app_theme", 0).getBoolean("light", true);
        float density = dialog.getContext().getResources().getDisplayMetrics().density;
        int radius = (int) (20 * density + 0.5f);
        int card = light ? Color.WHITE : 0xFF33333F;
        int stroke = light ? 0xFFE3E3E8 : 0xFF444452;
        int fg = light ? 0xFF222222 : Color.WHITE;
        int fg2 = light ? 0xFF777777 : 0xFFAAAAAA;
        GradientDrawable bg = new GradientDrawable();
        bg.setColor(card);
        bg.setCornerRadius(radius);
        bg.setStroke(Math.max(1, (int) density), stroke);
        window.setBackgroundDrawable(bg);
        View decor = window.getDecorView();
        decor.setClipToOutline(true);
        decor.setOutlineProvider(new ViewOutlineProvider() {
            @Override public void getOutline(View view, Outline outline) {
                outline.setRoundRect(0, 0, view.getWidth(), view.getHeight(), radius);
            }
        });
        // 左右留边，不贴屏幕边缘，圆角才看得出来。
        WindowManager.LayoutParams lp = window.getAttributes();
        int screen = dialog.getContext().getResources().getDisplayMetrics().widthPixels;
        lp.width = (int) (screen * 0.92f);
        window.setAttributes(lp);
        // 标题/正文/按钮字色跟主题，黑色主题下不再黑字压深底。
        TextView title = decor.findViewById(android.R.id.title);
        if (title != null) title.setTextColor(fg);
        TextView message = decor.findViewById(android.R.id.message);
        if (message != null) message.setTextColor(fg);
        Button positive = dialog.getButton(AlertDialog.BUTTON_POSITIVE);
        if (positive != null) positive.setTextColor(0xFFEC4141);
        Button negative = dialog.getButton(AlertDialog.BUTTON_NEGATIVE);
        if (negative != null) negative.setTextColor(fg2);
        Button neutral = dialog.getButton(AlertDialog.BUTTON_NEUTRAL);
        if (neutral != null) neutral.setTextColor(fg2);
        // 单选列表（入口位置/模块入口/choose）条目字色跟主题，
        // 布局完成后子行才齐，post 里再刷一遍。
        decor.post(() -> recolorLists(decor, fg));
    }

    private static void recolorLists(View view, int fg) {
        if (view instanceof ListView list) {
            for (int i = 0; i < list.getChildCount(); i++) {
                View child = list.getChildAt(i);
                if (child instanceof TextView text) text.setTextColor(fg);
            }
        }
        if (view instanceof ViewGroup group) {
            for (int i = 0; i < group.getChildCount(); i++)
                recolorLists(group.getChildAt(i), fg);
        }
    }
}
