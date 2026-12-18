package com.fongmi.android.tv.utils;

/**
 * 更新通道地址。包内不内置任何仓库地址，全部返回空串：
 * 调用方（Updater）拿到空地址后走既有的失败/跳过分支，不发网络请求、不崩溃。
 * 方法签名保留，避免牵动调用方。
 */
public class Github {

    public static String getChannelAsset(String name) {
        return "";
    }

    public static String getCnbMirrorAsset(String name) {
        return "";
    }

    public static String getCnbAsset(String name) {
        return "";
    }

    public static String getGithubLatestAsset(String name) {
        return "";
    }

    public static String getGithubReleaseAsset(String tag, String name) {
        return "";
    }

    public static String getJson(String name) {
        return "";
    }

    public static String getJson(String name, String channel) {
        return "";
    }

    public static String getApk(String name) {
        return "";
    }

    public static String getApk(String name, String channel) {
        return "";
    }

    public static String getAsset(String name, String channel) {
        return "";
    }

    public static String getReleaseApi(String tag) {
        return "";
    }

    public static String getReleasesApi() {
        return "";
    }

    public static String getLatestReleaseApi() {
        return "";
    }

    public static String getReleaseAssetApi(long id) {
        return "";
    }
}
