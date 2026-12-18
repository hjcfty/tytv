package com.fongmi.android.tv.ui.dialog;

import android.content.Context;
import android.view.KeyEvent;
import android.view.LayoutInflater;
import android.view.View;
import android.view.Window;
import android.view.WindowManager;

import androidx.appcompat.app.AlertDialog;
import androidx.fragment.app.FragmentActivity;

import com.fongmi.android.tv.App;
import com.fongmi.android.tv.R;
import com.fongmi.android.tv.databinding.DialogGithubProxyBinding;
import com.fongmi.android.tv.setting.Setting;
import com.fongmi.android.tv.theme.WebHtvAlertDialogBuilder;
import com.fongmi.android.tv.ui.adapter.GithubProxyAdapter;
import com.fongmi.android.tv.utils.GithubProxy;
import com.fongmi.android.tv.utils.Notify;
import com.fongmi.android.tv.utils.Task;
import com.fongmi.android.tv.utils.Util;
import com.github.catvod.net.OkHttp;
import com.google.android.material.dialog.MaterialAlertDialogBuilder;

import java.util.List;
import java.util.concurrent.TimeUnit;

/**
 * GitHub 加速源设置。原在关于弹窗内，现入口在增强设置页（关于弹窗只留版本与声明）。
 */
public final class GithubProxyDialog {

    private static final long PROBE_TIMEOUT_MS = TimeUnit.SECONDS.toMillis(5);

    private GithubProxyDialog() {
    }

    public static void show(FragmentActivity activity) {
        MaterialAlertDialogBuilder builder = new WebHtvAlertDialogBuilder(activity, R.style.Theme_WebHTV_Dialog);
        Context context = builder.getContext();
        DialogGithubProxyBinding binding = DialogGithubProxyBinding.inflate(LayoutInflater.from(context));
        GithubProxyAdapter adapter = new GithubProxyAdapter(new GithubProxyAdapter.OnClickListener() {
            @Override
            public void onActive(String item) {
                Setting.putGithubProxy(GithubProxy.setActive(item));
                refreshGithubProxy(binding);
            }

            @Override
            public void onRemove(String item) {
                Setting.putGithubProxy(GithubProxy.removeSource(item));
                refreshGithubProxy(binding);
            }
        });
        binding.list.setAdapter(adapter);
        binding.list.setHasFixedSize(false);
        binding.modeGroup.addOnButtonCheckedListener((group, checkedId, isChecked) -> {
            if (isChecked) Setting.putGithubProxyMode(checkedId == R.id.modeStrip
                    ? GithubProxy.MODE_STRIP_SCHEME
                    : GithubProxy.MODE_FULL_URL);
        });
        binding.modeGroup.check(GithubProxy.MODE_STRIP_SCHEME.equals(Setting.getGithubProxyMode())
                ? R.id.modeStrip
                : R.id.modeFull);
        binding.enabled.setChecked(Setting.isGithubProxyEnabled());
        binding.enabled.setOnCheckedChangeListener((buttonView, isChecked) -> Setting.putGithubProxyEnabled(isChecked));
        refreshGithubProxy(binding);

        binding.add.setOnClickListener(v -> {
            String value = String.valueOf(binding.input.getText()).trim();
            if (!value.startsWith("http://") && !value.startsWith("https://")) {
                Notify.show(R.string.setting_github_proxy_invalid);
                return;
            }
            Setting.putGithubProxy(GithubProxy.addSource(value));
            binding.input.setText("");
            refreshGithubProxy(binding);
        });
        binding.reset.setOnClickListener(v -> {
            Setting.putGithubProxy(GithubProxy.defaultSources());
            refreshGithubProxy(binding);
        });
        binding.probe.setOnClickListener(v -> probeLatency(binding));

        View.OnKeyListener dpadNav = (v, keyCode, event) -> {
            if (event.getAction() != KeyEvent.ACTION_DOWN) return false;
            if (keyCode == KeyEvent.KEYCODE_DPAD_DOWN && v == binding.enabled) {
                return binding.modeGroup.requestFocus();
            }
            if (keyCode == KeyEvent.KEYCODE_DPAD_UP && v == binding.enabled) {
                return binding.list.requestFocus();
            }
            if (keyCode == KeyEvent.KEYCODE_DPAD_DOWN && v == binding.modeGroup) {
                return binding.input.requestFocus();
            }
            if (keyCode == KeyEvent.KEYCODE_DPAD_UP && v == binding.modeGroup) {
                return binding.enabled.requestFocus();
            }
            if (keyCode == KeyEvent.KEYCODE_DPAD_DOWN && v == binding.input) {
                return binding.reset.requestFocus();
            }
            if (keyCode == KeyEvent.KEYCODE_DPAD_UP && v == binding.input) {
                return binding.modeGroup.requestFocus();
            }
            if (keyCode == KeyEvent.KEYCODE_DPAD_UP && v == binding.reset) {
                return binding.input.requestFocus();
            }
            return false;
        };
        binding.enabled.setOnKeyListener(dpadNav);
        binding.probe.setOnKeyListener(dpadNav);
        binding.input.setOnKeyListener(dpadNav);
        binding.reset.setOnKeyListener(dpadNav);

        AlertDialog githubDialog = builder
                .setTitle(R.string.setting_github_proxy)
                .setView(binding.getRoot())
                .setPositiveButton(R.string.dialog_positive, null)
                .create();
        githubDialog.setOnShowListener(d -> {
            binding.list.post(() -> {
                GithubProxyAdapter a = (GithubProxyAdapter) binding.list.getAdapter();
                if (a != null && a.getItemCount() > 0) {
                    binding.list.scrollToPosition(a.getSelected());
                    binding.list.requestFocus();
                }
            });
        });
        githubDialog.show();
        LightDialog.apply(githubDialog);
        configureWindow(activity, githubDialog, binding);
    }

    private static void probeLatency(DialogGithubProxyBinding binding) {
        GithubProxyAdapter adapter = (GithubProxyAdapter) binding.list.getAdapter();
        if (adapter == null || adapter.isProbing()) return;
        List<String> sources = GithubProxy.getSources();
        adapter.startProbe(sources);
        for (String source : sources) {
            Task.submitLarge(() -> {
                long start = System.nanoTime();
                try (var response = OkHttp.newCall(OkHttp.client(PROBE_TIMEOUT_MS), GithubProxy.probeUrl(source), source).execute()) {
                    long elapsed = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - start);
                    String value = App.get().getString(R.string.setting_github_proxy_latency, elapsed);
                    App.post(() -> adapter.setLatency(source, value));
                } catch (Exception e) {
                    App.post(() -> adapter.setLatency(source, App.get().getString(R.string.setting_github_proxy_latency_failed)));
                }
            });
        }
    }

    private static void configureWindow(FragmentActivity activity, AlertDialog dialog, DialogGithubProxyBinding binding) {
        boolean leanback = Util.isLeanback();
        Window window = dialog.getWindow();
        if (window == null) return;
        // 手机与电视都铺满全屏：不再按屏幕比例手算宽高，列表改为吃掉剩余空间。
        // 这个弹窗经 MaterialAlertDialogBuilder.setView 装载，root 会被 AlertController
        // 以 MATCH_PARENT 塞进 @id/custom，窗口给满高度后列表即可自由伸展。
        WindowManager.LayoutParams params = window.getAttributes();
        params.width = WindowManager.LayoutParams.MATCH_PARENT;
        params.height = WindowManager.LayoutParams.WRAP_CONTENT;
        window.setAttributes(params);
        // 弹窗有 URL 输入框。小窗居中时系统还能上推窗口避让键盘，铺满全屏后没有余量，
        // 必须显式 ADJUST_RESIZE 让窗口自身缩小，否则输入框会被屏幕键盘盖住。
        window.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE);
        if (leanback) binding.list.requestFocus();
        else binding.list.post(() -> {
            for (int i = 0; i < binding.list.getChildCount(); i++) {
                View child = binding.list.getChildAt(i);
                child.findViewById(R.id.text).setFocusable(false);
                child.findViewById(R.id.remove).setFocusable(false);
            }
        });
    }

    private static void refreshGithubProxy(DialogGithubProxyBinding binding) {
        ((GithubProxyAdapter) binding.list.getAdapter()).setItems(GithubProxy.getSources(), GithubProxy.getActive());
    }
}
