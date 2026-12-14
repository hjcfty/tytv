package com.cfty.tv.lx;

/**
 * 落雪歌单/排行榜模型，对应官方 lx-music-mobile songList/leaderboard 的列表项。
 * 逻辑移植自 lyswhut/lx-music-mobile v1.9.4（Apache-2.0）。
 */
public class LxPlaylist {

    /** 歌单 id（原样传给 LxApi.songListDetail）；排行榜时为 bangid（传给 LxApi.boardDetail） */
    public String id;
    public String name;
    /** 封面图 URL，可能为空 */
    public String img;
    /** 简介，可能为空 */
    public String desc;
    /** 平台：kw 酷我 / kg 酷狗 / tx QQ / wy 网易 / mg 咪咕 */
    public String source;
    /** 歌曲总数，未知时为 0 */
    public int total;
    /** 播放量文本，如 "123.4万"，未知时为空 */
    public String playCount;

    @Override
    public String toString() {
        return name == null ? "" : name;
    }
}
