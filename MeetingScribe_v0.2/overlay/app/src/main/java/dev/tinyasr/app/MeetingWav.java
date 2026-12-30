package dev.tinyasr.app;

import java.io.Closeable;
import java.io.File;
import java.io.IOException;
import java.io.RandomAccessFile;

/** PCM16 LE, mono, 16 kHz; stored continuously even if ASR falls behind. */
final class MeetingWav implements Closeable {
    private static final int SAMPLE_RATE = 16000;
    private final RandomAccessFile file;
    private long bytes;
    private boolean closed;

    MeetingWav(File destination) throws IOException {
        file = new RandomAccessFile(destination, "rw");
        file.setLength(0);
        file.write(new byte[44]);
    }

    synchronized void append(byte[] pcm, int length) throws IOException {
        if (closed) throw new IOException("recording closed");
        if (length < 0 || length > pcm.length || (length & 1) != 0)
            throw new IOException("invalid PCM16 chunk");
        if (bytes + length >= 0xffff0000L)
            throw new IOException("WAV 4 GB limit reached; end this meeting");
        file.write(pcm, 0, length);
        bytes += length;
        // Repairable even after an unexpected process death.
        if (bytes % (16000L * 2L * 10L) < length) {
            patchHeader();
            file.seek(44L + bytes);
        }
    }

    private void patchHeader() throws IOException {
        byte[] h = new byte[44];
        ascii(h, 0, "RIFF"); put32(h, 4, 36 + (int) bytes);
        ascii(h, 8, "WAVE"); ascii(h, 12, "fmt ");
        put32(h, 16, 16); put16(h, 20, 1); put16(h, 22, 1);
        put32(h, 24, SAMPLE_RATE); put32(h, 28, SAMPLE_RATE * 2);
        put16(h, 32, 2); put16(h, 34, 16);
        ascii(h, 36, "data"); put32(h, 40, (int) bytes);
        file.seek(0); file.write(h);
    }

    @Override public synchronized void close() throws IOException {
        if (closed) return;
        closed = true;
        try { patchHeader(); } finally { file.close(); }
    }

    static void repair(File destination) throws IOException {
        if (!destination.isFile() || destination.length() < 44) return;
        try (RandomAccessFile f = new RandomAccessFile(destination, "rw")) {
            long bytes = f.length() - 44;
            if (bytes >= 0xffff0000L) return;
            // A process or storage interruption may leave half a PCM16 sample.
            // Keep every whole sample, discard only an unusable trailing byte.
            if ((bytes & 1L) != 0L) {
                bytes--;
                f.setLength(44L + bytes);
            }
            byte[] h = new byte[44];
            ascii(h, 0, "RIFF"); put32(h, 4, (int) bytes + 36);
            ascii(h, 8, "WAVE"); ascii(h, 12, "fmt ");
            put32(h, 16, 16); put16(h, 20, 1); put16(h, 22, 1);
            put32(h, 24, SAMPLE_RATE); put32(h, 28, SAMPLE_RATE * 2);
            put16(h, 32, 2); put16(h, 34, 16);
            ascii(h, 36, "data"); put32(h, 40, (int) bytes);
            f.seek(0); f.write(h);
        }
    }

    private static void ascii(byte[] b, int off, String s) {
        for (int i = 0; i < s.length(); i++) b[off + i] = (byte) s.charAt(i);
    }
    private static void put16(byte[] b, int off, int n) {
        b[off] = (byte) n; b[off+1] = (byte) (n >>> 8);
    }
    private static void put32(byte[] b, int off, int n) {
        b[off] = (byte) n; b[off+1] = (byte) (n >>> 8);
        b[off+2] = (byte) (n >>> 16); b[off+3] = (byte) (n >>> 24);
    }
}
