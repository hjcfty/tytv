package com.cfty.tv.lx;

import android.content.Context;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.nio.charset.StandardCharsets;

/**
 * 落雪独立数据目录：filesDir/lx/ 下 JSON 文件。
 * playlists.json 歌单 / sources.json 音源脚本 / settings.json 设置。
 * 为本地全量备份 + 坚果云 WebDAV 同步预留：备份即打包这三个文件。
 */
public class LxStore {

    public static final String PLAYLISTS = "playlists.json";
    public static final String SOURCES = "sources.json";
    public static final String SETTINGS = "settings.json";

    private final File dir;

    public LxStore(Context context) {
        dir = new File(context.getFilesDir(), "lx");
        if (!dir.exists()) dir.mkdirs();
    }

    public File dir() {
        return dir;
    }

    public String read(String name, String def) {
        File file = new File(dir, name);
        if (!file.exists()) return def;
        try (FileInputStream in = new FileInputStream(file)) {
            byte[] buf = new byte[(int) file.length()];
            int off = 0;
            while (off < buf.length) {
                int n = in.read(buf, off, buf.length - off);
                if (n < 0) break;
                off += n;
            }
            return new String(buf, 0, off, StandardCharsets.UTF_8);
        } catch (Exception e) {
            return def;
        }
    }

    public boolean write(String name, String content) {
        File file = new File(dir, name);
        try (FileOutputStream out = new FileOutputStream(file)) {
            out.write(content.getBytes(StandardCharsets.UTF_8));
            return true;
        } catch (Exception e) {
            return false;
        }
    }
}
