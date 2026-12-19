package com.fongmi.android.tv.api;

import android.text.TextUtils;
import android.util.Base64;

import com.fongmi.android.tv.utils.UrlUtil;
import com.github.catvod.net.OkHttp;
import com.github.catvod.utils.Json;
import com.github.catvod.utils.Util;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import javax.crypto.Cipher;
import javax.crypto.spec.IvParameterSpec;
import javax.crypto.spec.SecretKeySpec;

import okhttp3.HttpUrl;
import okhttp3.OkHttpClient;
import okhttp3.Protocol;
import okhttp3.Response;

public class Decoder {

    private static final Pattern JS_URI = Pattern.compile("\"(\\.|\\.\\.)/(.?|.+?)\\.js\\?(.?|.+?)\"");

    /**
     * 拉配置：单独走 HTTP/1.1（小 JSON 无性能损失，绕开 HTTP/2 的 RST_STREAM 掐流，
     * 如 gh-proxy+VPN 下的 stream was reset: CANCEL）；瞬时网络错误间隔退避重试，
     * 重试前清连接池换新连接。被主动取消（切接口/新一轮加载）绝不重试。
     */
    public static String getJson(String url, String tag) throws Exception {
        OkHttpClient client = OkHttp.client().newBuilder().protocols(List.of(Protocol.HTTP_1_1)).build();
        Exception last = null;
        for (int attempt = 0; attempt < 3; attempt++) {
            if (attempt > 0) {
                OkHttp.client().connectionPool().evictAll();
                Thread.sleep(attempt * 1000L);
            }
            try (Response res = OkHttp.newCall(client, url, tag).execute()) {
                if (res.code() >= 500 || res.code() == 429) throw new IOException("HTTP " + res.code());
                HttpUrl httpUrl = res.request().url();
                int size = HttpUrl.parse(url).querySize();
                String effective = httpUrl.querySize() == size ? httpUrl.toString() : url;
                return verify(effective, res.body().string());
            } catch (Exception e) {
                if ("Canceled".equals(e.getMessage()) || e instanceof InterruptedException) throw e;
                if (!(e instanceof IOException) && !(e.getCause() instanceof IOException)
                        && !TextUtils.isEmpty(e.getMessage())) throw e;
                last = e;
            }
        }
        throw last;
    }

    private static String verify(String url, String data) throws Exception {
        if (data.isEmpty()) throw new Exception();
        if (Json.isObj(data)) return fix(url, data);
        if (data.contains("**")) data = base64(data);
        if (data.startsWith("2423")) data = cbc(data.replaceAll("\\s+", ""));
        return fix(url, data);
    }

    /**
     * 把配置文本里的 ./、../ 相对路径按配置所在目录拼成绝对地址。
     * py 配置生成的 JSON 与拉取的 json 配置共用同一拼法，相对 jar/api/ext 行为一致。
     */
    public static String fixRelative(String url, String data) {
        return fix(url, data);
    }

    private static String fix(String url, String data) {
        Matcher matcher = JS_URI.matcher(data);
        while (matcher.find()) data = replace(url, data, matcher.group());
        if (data.contains("../")) data = data.replace("../", UrlUtil.resolve(url, "../"));
        if (data.contains("./")) data = data.replace("./", UrlUtil.resolve(url, "./"));
        if (data.contains("__JS1__")) data = data.replace("__JS1__", "./");
        if (data.contains("__JS2__")) data = data.replace("__JS2__", "../");
        return data;
    }

    private static String replace(String url, String data, String ext) {
        String t = ext.replace("\"./", "\"" + UrlUtil.resolve(url, "./"));
        t = t.replace("\"../", "\"" + UrlUtil.resolve(url, "../"));
        t = t.replace("./", "__JS1__").replace("../", "__JS2__");
        return data.replace(ext, t);
    }

    private static String cbc(String data) throws Exception {
        String decode = new String(Util.hex2byte(data)).toLowerCase();
        String key = padEnd(decode.substring(decode.indexOf("$#") + 2, decode.indexOf("#$")));
        String iv = padEnd(decode.substring(decode.length() - 13));
        SecretKeySpec keySpec = new SecretKeySpec(key.getBytes(), "AES");
        IvParameterSpec ivSpec = new IvParameterSpec(iv.getBytes());
        Cipher cipher = Cipher.getInstance("AES/CBC/PKCS5Padding");
        cipher.init(Cipher.DECRYPT_MODE, keySpec, ivSpec);
        data = data.substring(data.indexOf("2324") + 4, data.length() - 26);
        byte[] decryptData = cipher.doFinal(Util.hex2byte(data));
        return new String(decryptData, StandardCharsets.UTF_8);
    }

    private static String base64(String data) {
        String extract = extract(data);
        if (extract.isEmpty()) return data;
        return new String(Base64.decode(extract, Base64.DEFAULT));
    }

    private static String extract(String data) {
        Matcher matcher = Pattern.compile("[A-Za-z0-9]{8}\\*\\*").matcher(data);
        return matcher.find() ? data.substring(data.indexOf(matcher.group()) + 10) : "";
    }

    private static String padEnd(String key) {
        return key + "0000000000000000".substring(key.length());
    }
}
