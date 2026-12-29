package com.cfty.tv.modules;

import android.app.Activity;
import android.app.AlertDialog;

/** 第九十八刀：模块失败原因完整弹窗，不再用 toast 截断异常信息。 */
final class ModuleErrors {
    private ModuleErrors() {}

    /** 中文阶段说明 + 异常类名/信息 + 完整 cause 链。 */
    static String describe(String stage, Throwable error) {
        StringBuilder text = new StringBuilder(stage);
        if (error == null) return text.toString();
        text.append("\n\n");
        for (Throwable cause = error; cause != null; cause = cause.getCause()) {
            if (cause != error) text.append("\n由以下原因引起：\n");
            text.append(cause.getClass().getName());
            String message = cause.getMessage();
            if (message != null && !message.isEmpty()) text.append("\n").append(message);
            // cause 链自引用时避免死循环
            if (cause.getCause() == cause) break;
        }
        return text.toString();
    }

    static void show(Activity activity, String title, String stage, Throwable error) {
        show(activity, title, describe(stage, error), (Runnable) null);
    }

    static void show(Activity activity, String title, String message, Runnable onConfirm) {
        if (activity == null || activity.isFinishing() || activity.isDestroyed()) {
            if (onConfirm != null) onConfirm.run();
            return;
        }
        ModuleDialogs.show(new AlertDialog.Builder(activity)
                .setTitle(title)
                .setMessage(message)
                .setPositiveButton("知道了", (dialog, which) -> {
                    if (onConfirm != null) onConfirm.run();
                })
                .setOnCancelListener(dialog -> {
                    if (onConfirm != null) onConfirm.run();
                })
                );
    }
}
