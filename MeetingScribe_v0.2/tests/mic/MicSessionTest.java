package dev.tinyasr.app;

import android.media.AudioRecord;
import android.os.Handler;
import java.nio.file.Files;
import java.util.concurrent.TimeUnit;

class MicSessionTest {
    static void check(boolean value, String why) {
        if (!value) {
            System.err.println("FAIL " + why + " reads=" + AudioRecord.reads);
            System.exit(1);
        }
    }
    static Runnable next() throws Exception {
        Runnable task = Handler.queue.poll(2, TimeUnit.SECONDS);
        check(task != null, "missing main-thread transition");
        return task;
    }
    public static void main(String[] args) throws Exception {
        int result = AudioRecord.result = Integer.parseInt(args[0]);
        boolean normal = result > 0;
        MeetingCaptureSession s = new MeetingCaptureSession(new android.content.Context(),
                new java.io.File("."), "dummy", new MeetingState());
        int[] finished = {0};
        s.start(() -> finished[0]++, () -> {});
        next().run(); // engine ready, open microphone
        next().run(); // initial checkpoint
        AudioRecord.ready.countDown();
        if (normal) {
            check(AudioRecord.blocked.await(2, TimeUnit.SECONDS), "no blocked read");
            s.requestStop();
        } else {
            Runnable failure = next();
            if (args.length > 1) s.requestStop(); // Stop overtakes queued error
            failure.run();
        }
        check(!s.capturing, "stale recording indicator");
        next().run(); // ASR flush
        s.requestStop();
        check(!s.active() && finished[0] == 1 && Handler.queue.isEmpty(), "duplicate callback");
        check(AudioRecord.stops == 1 && AudioRecord.releases == 1, "cleanup count");
        check((normal ? "SAVED" : "INTERRUPTED").equals(MeetingStorage.saved), "wrong checkpoint");
        check(normal == s.status.startsWith("✓"), "misleading status");
        if (result < 0) check(AudioRecord.reads == 2, "retried terminal error");
        if (result == 0 || result == 1)
            check(android.os.SystemClock.delay > 0 && AudioRecord.reads <= 101, "zero spin");
        byte[] wav = Files.readAllBytes(s.wav.toPath());
        int bytes = result == 1 ? 6400 : 3200;
        check(wav.length == 44 + bytes && java.nio.ByteBuffer.wrap(wav)
                .order(java.nio.ByteOrder.LITTLE_ENDIAN).getInt(40) == bytes, "WAV size");
        for (int i = 0; i < bytes; ++i)
            check(wav[i + 44] == (i < 3200 ? 1 : 3), "lost PCM");
        System.out.println("PASS " + java.util.Arrays.toString(args) + " " + MeetingStorage.saved
                + " PCM=" + bytes + " reads=" + AudioRecord.reads + " releases=1");
    }
}

// Synchronous engine double. Handler posts are drained explicitly by the main thread.
class Engine {
    static final int CHUNK_SAMPLES = 1600;
    interface Job { void run(Engine h) throws Exception; }
    static Engine get() { return new Engine(); }
    long models() { return 1; }
    String[] langs() { return new String[]{"fa"}; }
    static float[] pcm16ToFloat(byte[] b, int n) { return new float[n/2]; }
    void submit(String pack, Job job, java.util.function.Consumer<String> done) {
        try { job.run(this); } catch (Exception e) { throw new AssertionError(e); }
        done.accept(null);
    }
}
class TinyAsr {
    static void nativePinFast() {}
    static long nativeSessionNew(Object... args) { return 1; }
    static String nativeSessionPush(Object... args) { return null; }
    static String nativeSessionFinish(long id) { return null; }
    static void nativeSessionFree(long id) {}
}
class MeetingStorage {
    static String saved;
    static void write(java.io.File f, MeetingState s) { saved = s.recordingState; }
}
class MeetingState {
    String recordingState, partial, diarizationState;
    long durationMs;
    int expectedSpeakers;
    java.util.List<String> segments = new java.util.ArrayList<>();
    boolean consume(String events, long ms) { return false; }
    MeetingState snapshot() { return this; }
    static MeetingState read(MeetingState s) { return s; }
    void clearTranscriptForReplay() { throw new AssertionError("unexpected replay"); }
    boolean applySpeakerTurns(Object turns) { return false; }
}
class OfflineDiarizer {
    static class Turn {}
    static java.util.List<Turn> analyze(Object... args) { throw new AssertionError(); }
}
