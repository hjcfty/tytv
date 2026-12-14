package com.cfty.tv.lx;

import android.content.Context;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;

/**
 * LX 自定义源脚本引擎骨架。
 * 协议：官方 user-api-preload.js（已随包放在 assets/lx/，Apache-2.0），
 * 脚本通过 lx 对象声明 sources，宿主派发 musicUrl/lyric/pic 请求，20 秒超时。
 *
 * 本刀状态：脚本的导入/存储/列表已通（存 LxStore.sources.json）；
 * QuickJS 执行层下一刀接入（壳子 quickjs 模块现为 Spider 专用封装，
 * 需补通用 eval 桥 + 6 个原生函数 set_timeout/str2b64/b642buf/str2md5/aes_encrypt/rsa_encrypt）。
 */
public class LxScriptEngine {

    public interface Callback {
        void onResult(String url);
        void onError(String message);
    }

    private final Context context;
    private final LxStore store;

    public LxScriptEngine(Context context) {
        this.context = context.getApplicationContext();
        this.store = new LxStore(context);
    }

    /** 读取随包的官方 preload 协议脚本。 */
    public String preloadScript() {
        try (InputStream in = context.getAssets().open("lx/user-api-preload.js")) {
            byte[] buf = new byte[in.available()];
            int off = 0;
            while (off < buf.length) {
                int n = in.read(buf, off, buf.length - off);
                if (n < 0) break;
                off += n;
            }
            return new String(buf, 0, off, StandardCharsets.UTF_8);
        } catch (Exception e) {
            return "";
        }
    }

    /** 已导入的音源脚本名称列表。 */
    public List<String> scriptNames() {
        List<String> names = new ArrayList<>();
        try {
            JsonArray arr = JsonParser.parseString(store.read(LxStore.SOURCES, "[]")).getAsJsonArray();
            for (int i = 0; i < arr.size(); i++) {
                JsonObject item = arr.get(i).getAsJsonObject();
                if (item.has("name")) names.add(item.get("name").getAsString());
            }
        } catch (Exception ignored) {
        }
        return names;
    }

    /** 导入一个音源脚本（名称 + 脚本全文），同名覆盖。 */
    public boolean importScript(String name, String script) {
        try {
            JsonArray arr = JsonParser.parseString(store.read(LxStore.SOURCES, "[]")).getAsJsonArray();
            JsonArray next = new JsonArray();
            for (int i = 0; i < arr.size(); i++) {
                JsonObject item = arr.get(i).getAsJsonObject();
                if (!name.equals(item.has("name") ? item.get("name").getAsString() : "")) next.add(item);
            }
            JsonObject item = new JsonObject();
            item.addProperty("name", name);
            item.addProperty("script", script);
            next.add(item);
            return store.write(LxStore.SOURCES, next.toString());
        } catch (Exception e) {
            return false;
        }
    }

    /**
     * 请求播放链接。quality 如 128k/320k/flac/flac24bit。
     * 执行层未接通前回调错误，界面据此提示导入音源/等待下一刀。
     */
    public void requestMusicUrl(LxSong song, String quality, Callback callback) {
        if (scriptNames().isEmpty()) {
            callback.onError("未导入音源脚本，落雪官方不提供取链，请先导入 LX 音源");
            return;
        }
        callback.onError("脚本执行层下一刀接通（preload 协议已就绪）");
    }
}
