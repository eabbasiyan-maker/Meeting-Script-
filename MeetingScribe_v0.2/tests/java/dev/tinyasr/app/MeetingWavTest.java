package dev.tinyasr.app;

import java.io.File;
import java.io.RandomAccessFile;
import java.nio.file.Files;

/** Executed as a host Java integration test during the GitHub Actions build. */
public final class MeetingWavTest {
    public static void main(String[] args) throws Exception {
        File dir = Files.createTempDirectory("meeting-wav-").toFile();
        File output = new File(dir, "audio.wav");
        try (MeetingWav writer = new MeetingWav(output)) {
            byte[] pcm = new byte[32000]; // 1 second of 16k PCM16 mono
            writer.append(pcm, pcm.length);
            writer.append(pcm, pcm.length);
        }
        assertWav(output, 64000);
        // Crash scenario: corrupt header; recovery must use actual PCM length.
        try (RandomAccessFile f = new RandomAccessFile(output, "rw")) {
            f.seek(4); f.writeInt(0);
        }
        MeetingWav.repair(output);
        assertWav(output, 64000);
        boolean rejected = false;
        try (MeetingWav writer = new MeetingWav(new File(dir, "bad.wav"))) {
            try { writer.append(new byte[3], 3); }
            catch (java.io.IOException ex) { rejected = true; }
        }
        if (!rejected) throw new AssertionError("Odd-length PCM accepted");
        System.out.println("PASS: WAV format, repair, and invalid PCM input");
    }

    private static void assertWav(File wav, int pcmBytes) throws Exception {
        try (RandomAccessFile f = new RandomAccessFile(wav, "r")) {
            if (f.length() != pcmBytes + 44) throw new AssertionError("Wrong WAV length");
            byte[] bytes = new byte[44]; f.readFully(bytes);
            String riff = new String(bytes, 0, 4, "US-ASCII");
            String wave = new String(bytes, 8, 4, "US-ASCII");
            if (!"RIFF".equals(riff) || !"WAVE".equals(wave))
                throw new AssertionError("WAV header missing");
            int size = (bytes[40] & 255) | ((bytes[41] & 255) << 8)
                    | ((bytes[42] & 255) << 16) | ((bytes[43] & 255) << 24);
            if (size != pcmBytes) throw new AssertionError("Incorrect PCM data size: " + size);
        }
    }
}
