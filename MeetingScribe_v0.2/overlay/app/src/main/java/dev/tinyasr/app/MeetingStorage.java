package dev.tinyasr.app;

import android.util.AtomicFile;

import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;

/** Crash-safe meeting metadata; retained .bak is automatically recovered by AtomicFile. */
final class MeetingStorage {
    private MeetingStorage() { }

    static MeetingState read(File folder) throws Exception {
        AtomicFile atomic = new AtomicFile(new File(folder, "meeting.json"));
        try (InputStream in = atomic.openRead(); ByteArrayOutputStream buf = new ByteArrayOutputStream()) {
            byte[] chunk = new byte[8192];
            int n;
            while ((n = in.read(chunk)) != -1) {
                if (buf.size() + n > 16_000_000) throw new Exception("فایل جلسه بیش از حد بزرگ است");
                buf.write(chunk, 0, n);
            }
            return MeetingState.read(new JSONObject(buf.toString("UTF-8")));
        }
    }

    static void write(File folder, MeetingState state) throws Exception {
        AtomicFile atomic = new AtomicFile(new File(folder, "meeting.json"));
        FileOutputStream out = null;
        try {
            out = atomic.startWrite();
            out.write(state.snapshot().toString(2).getBytes(StandardCharsets.UTF_8));
            atomic.finishWrite(out);
        } catch (Exception e) {
            if (out != null) atomic.failWrite(out);
            throw e;
        }
        // A derived human-readable copy; authoritative content is meeting.json.
        try (FileOutputStream txt = new FileOutputStream(new File(folder, "meeting.txt"))) {
            txt.write(state.plainText().getBytes(StandardCharsets.UTF_8));
            txt.getFD().sync();
        }
    }
}
