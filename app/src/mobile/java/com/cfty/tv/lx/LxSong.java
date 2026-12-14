package com.cfty.tv.lx;

import java.util.LinkedHashMap;
import java.util.Map;

/**
 * 落雪歌曲模型，对应官方 lx-music-mobile MusicInfo 的核心字段。
 * 逻辑移植自 lyswhut/lx-music-mobile v1.9.4（Apache-2.0）。
 */
public class LxSong {

    public String name;
    public String singer;
    public String albumName;
    public String albumId;
    /** 平台：kw 酷我 / kg 酷狗 / tx QQ / wy 网易 / mg 咪咕 */
    public String source;
    public String songmid;
    /** 酷狗取链需要的 hash（128k），其它平台为空；各音质 hash 见 {@link #hashes} */
    public String hash;
    /**
     * 各音质 hash（酷狗专用，对应官方 types[].hash / _types[type].hash）：
     * key 为音质名 128k/320k/flac/flac24bit，value 为该音质文件 hash。
     * 取链脚本按音质取 hash 时用 {@link #hashFor(String)}，不要只用 {@link #hash}
     * （那是 128k 的，拿去取 flac 会取错文件）。旧数据反序列化后可能为 null，
     * 读写请走 hashFor/putHash 做空守卫。
     */
    public Map<String, String> hashes = new LinkedHashMap<>();
    /** 时长秒 */
    public int duration;
    /** 封面图 URL */
    public String img;
    /** 可用音质，如 128k/320k/flac */
    public String types;

    /** 取指定音质的 hash；无该音质记录时回退到 128k 的 {@link #hash}（可能为空串）。 */
    public String hashFor(String quality) {
        if (hashes != null && quality != null) {
            String h = hashes.get(quality);
            if (h != null && !h.isEmpty()) return h;
        }
        return hash == null ? "" : hash;
    }

    /** 记录某音质的 hash；128k 同时同步到 {@link #hash} 保持旧逻辑兼容。 */
    public void putHash(String quality, String value) {
        if (quality == null || value == null || value.isEmpty()) return;
        if (hashes == null) hashes = new LinkedHashMap<>();
        hashes.put(quality, value);
        if ("128k".equals(quality)) hash = value;
    }

    public String intervalText() {
        if (duration <= 0) return "";
        return String.format("%d:%02d", duration / 60, duration % 60);
    }

    @Override
    public String toString() {
        StringBuilder sb = new StringBuilder();
        sb.append(name);
        if (singer != null && !singer.isEmpty()) sb.append(" - ").append(singer);
        if (albumName != null && !albumName.isEmpty()) sb.append("  《").append(albumName).append("》");
        String t = intervalText();
        if (!t.isEmpty()) sb.append("  ").append(t);
        return sb.toString();
    }
}
