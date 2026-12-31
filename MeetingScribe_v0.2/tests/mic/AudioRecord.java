package android.media;

import java.util.concurrent.CountDownLatch;

public class AudioRecord {
    public static final int STATE_INITIALIZED = 1;
    public static final int ERROR_DEAD_OBJECT = -6, ERROR_INVALID_OPERATION = -3;
    public static int result, stops, releases;
    public static volatile int reads;
    public static final CountDownLatch ready = new CountDownLatch(1);
    public static final CountDownLatch blocked = new CountDownLatch(1);
    private final CountDownLatch stopped = new CountDownLatch(1);

    public AudioRecord(int... args) {}
    public static int getMinBufferSize(int... args) { return 3200; }
    public int getState() { return STATE_INITIALIZED; }
    public void startRecording() {}
    public void stop() { stops++; stopped.countDown(); }
    public void release() { releases++; }

    public int read(byte[] pcm, int offset, int size) {
        try { ready.await(); } catch (InterruptedException e) { throw new AssertionError(e); }
        int n = ++reads;
        if (n == 1 || (result == 1 && n == 3)) {
            java.util.Arrays.fill(pcm, (byte)n);
            return size;
        }
        if (result == 1 && n == 2) return 0;
        if (result > 0) {
            blocked.countDown();
            try { stopped.await(); }
            catch (InterruptedException e) { throw new AssertionError(e); }
            return ERROR_INVALID_OPERATION; // read unblocked by intentional stop
        }
        return result;
    }
}
