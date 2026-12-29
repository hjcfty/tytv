/*
 * 阅读书源交互协议，将规则引擎的验证请求交给宿主应用显示。
 */
package com.fongmi.legado;

import java.util.LinkedHashMap;
import java.util.Map;

/** 引擎不依赖具体 Activity，手机与电视端可共用同一套交互业务。 */
public final class LegadoInteraction {

    private static volatile Provider provider;

    private LegadoInteraction() {}

    public static void install(Provider value) {
        provider = value;
    }

    public static Provider require() {
        Provider value = provider;
        if (value == null) throw new IllegalStateException("阅读书源交互服务尚未初始化");
        return value;
    }

    public interface Provider {
        BrowserResult openBrowser(BrowserRequest request) throws Exception;

        void showBrowser(BrowserRequest request);

        String requestVerificationCode(VerificationCodeRequest request) throws Exception;
    }

    public record BrowserRequest(
            String sourceName,
            String url,
            String title,
            String html,
            String preloadJs,
            String method,
            String body,
            Map<String, String> headers,
            String cookie,
            boolean awaitResult) {

        public BrowserRequest {
            sourceName = value(sourceName);
            url = value(url);
            title = value(title);
            html = value(html);
            preloadJs = value(preloadJs);
            method = value(method).isEmpty() ? "GET" : method;
            body = value(body);
            headers = headers == null ? Map.of() : Map.copyOf(new LinkedHashMap<>(headers));
            cookie = value(cookie);
        }
    }

    public record BrowserResult(String url, String html, String cookie) {
        public BrowserResult {
            url = value(url);
            html = value(html);
            cookie = value(cookie);
        }
    }

    public record VerificationCodeRequest(String sourceName, byte[] image) {
        public VerificationCodeRequest {
            sourceName = value(sourceName);
            image = image == null ? new byte[0] : image.clone();
        }

        @Override
        public byte[] image() {
            return image.clone();
        }
    }

    private static String value(String input) {
        return input == null ? "" : input;
    }
}
