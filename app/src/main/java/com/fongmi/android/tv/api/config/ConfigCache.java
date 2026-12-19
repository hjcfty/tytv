package com.fongmi.android.tv.api.config;

import android.text.TextUtils;

import com.github.catvod.utils.Path;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

import java.io.File;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;

/**
 * 配置落盘缓存：点播/直播配置拉取成功且校验通过后存一份，冷启动先用缓存进页面、
 * 后台拉新无感替换；网络掐流（gh-proxy+VPN 的 stream was reset: CANCEL）时不至于全空白。
 *
 * <p>按「类型 + 配置地址」分文件，地址对不上绝不用，切换接口不会串缓存。
 * 只存已经过 Decoder 相对路径修正、且剥掉订阅凭据后的文本；py 配置、猫 bundle、
 * 本地文件配置不进缓存（本地文件本身就是缓存）。写入走临时文件 + 改名，半截文件不会被读到。
 */
final class ConfigCache {

    private ConfigCache() {
    }

    private static File file(int type, String url) {
        return new File(Path.files("config-cache"), type + "-" + hash(url) + ".json");
    }

    private static String hash(String url) {
        try {
            byte[] digest = MessageDigest.getInstance("SHA-256").digest(url.trim().getBytes(StandardCharsets.UTF_8));
            StringBuilder sb = new StringBuilder();
            for (int i = 0; i < 16; i++) sb.append(String.format("%02x", digest[i]));
            return sb.toString();
        } catch (Exception e) {
            return String.valueOf(url.trim().hashCode());
        }
    }

    /** 读缓存文本；无缓存、地址不符、内容损坏都返回空串，调用方按无缓存处理。 */
    static String read(int type, String url) {
        if (TextUtils.isEmpty(url)) return "";
        try {
            File file = file(type, url);
            if (!file.isFile()) return "";
            JsonObject object = JsonParser.parseString(Path.read(file)).getAsJsonObject();
            if (!url.trim().equals(object.get("url").getAsString())) return "";
            String text = object.get("text").getAsString();
            return text == null ? "" : text;
        } catch (Exception e) {
            return "";
        }
    }

    /** 存缓存；失败静默（缓存只是兜底，不能拖垮正常加载）。 */
    static void write(int type, String url, String text) {
        if (TextUtils.isEmpty(url) || TextUtils.isEmpty(text)) return;
        try {
            JsonObject object = new JsonObject();
            object.addProperty("url", url.trim());
            object.addProperty("time", System.currentTimeMillis());
            object.addProperty("text", text);
            File file = file(type, url);
            File parent = file.getParentFile();
            if (parent != null && !parent.exists()) parent.mkdirs();
            File tmp = new File(parent, file.getName() + ".tmp");
            Path.write(tmp, object.toString().getBytes(StandardCharsets.UTF_8));
            if (!tmp.renameTo(file)) {
                Path.copy(tmp, file);
                tmp.delete();
            }
        } catch (Exception ignored) {
        }
    }
}
