package com.cfty.tv.lx;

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
    /** 酷狗取链需要的 hash，其它平台为空 */
    public String hash;
    /** 时长秒 */
    public int duration;
    /** 封面图 URL */
    public String img;
    /** 可用音质，如 128k/320k/flac */
    public String types;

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
