package com.fongmi.android.tv.ui.dialog;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import androidx.media3.common.C;
import androidx.media3.common.MimeTypes;

import com.fongmi.android.tv.bean.Sub;
import com.fongmi.android.tv.bean.Track;
import com.fongmi.android.tv.subtitle.model.SubtitleAsset;

import org.junit.Test;

import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

public class TrackDialogTest {



    @Test
    public void selectedSubtitleFallbackTrack_marksAppliedSubtitleSelected() {
        Sub sub = Sub.create("Manual", "/tmp/manual.srt", "zh-Hans", MimeTypes.APPLICATION_SUBRIP);

        Track track = TrackDialog.selectedSubtitleFallbackTrack(sub, C.TRACK_TYPE_TEXT);

        assertNotNull(track);
        assertEquals("Manual", track.getName());
        assertEquals("Manual,zh-Hans,application/x-subrip", track.getFormat());
        assertTrue(track.isSelected());
    }







    private static String read(Path path) throws Exception {
        return new String(Files.readAllBytes(path), StandardCharsets.UTF_8);
    }

    private static Path moduleRoot() {
        Path moduleRelative = Path.of("src", "main", "java");
        if (Files.exists(moduleRelative)) return Path.of(".");
        return Path.of("app");
    }
}
