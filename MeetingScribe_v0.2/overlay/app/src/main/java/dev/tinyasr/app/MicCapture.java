package dev.tinyasr.app;

import android.annotation.SuppressLint;
import android.media.AudioFormat;
import android.media.AudioRecord;
import android.media.MediaRecorder;
import android.os.Process;
import android.os.SystemClock;

/**
 * A live capture: the microphone is read on a plain thread and every 100 ms
 * chunk is handed to {@link Sink#onChunk} together with its level. The engine
 * call itself happens on the engine thread, so this class never blocks on it
 * for long: the sink may drop chunks if the recognizer falls behind.
 */
public final class MicCapture {

    private static final int RATE = 16000;

    public interface Sink {
        /** pcm is {@code length} bytes of 16 kHz mono PCM16LE; level is 0..1. */
        void onChunk(byte[] pcm, int length, float level);
    }

    private AudioRecord record;
    private volatile Thread thread;
    private volatile boolean running;

    /** Throws IllegalStateException when the microphone is unavailable. */
    public void start(final Sink sink) {
        start(sink, null);
    }

    // The failure hook only publishes a flag and posts to the owner. Never wait
    // for the owner here: it may be joining this reader in stop().
    @SuppressLint("MissingPermission")
    synchronized void start(final Sink sink, Runnable onFailure) {
        if (record != null) {
            return;
        }
        int min = AudioRecord.getMinBufferSize(RATE, AudioFormat.CHANNEL_IN_MONO,
                AudioFormat.ENCODING_PCM_16BIT);
        if (min <= 0) {
            min = 16384;
        }
        record = new AudioRecord(MediaRecorder.AudioSource.VOICE_RECOGNITION, RATE,
                AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT,
                Math.max(min, RATE * 2 * 2)); // 2 s of room
        if (record.getState() != AudioRecord.STATE_INITIALIZED) {            record.release();
            record = null;
            throw new IllegalStateException("microphone unavailable");
        }
        final AudioRecord input = record;
        try {
            input.startRecording();
            running = true;
            thread = new Thread(() -> read(input, sink, onFailure), "tinyasr-mic");
            thread.start();
        } catch (RuntimeException e) {
            running = false;
            thread = null;
            record = null;
            input.release();
            throw e;
        }
    }

    private void read(AudioRecord input, Sink sink, Runnable onFailure) {
        Process.setThreadPriority(Process.THREAD_PRIORITY_URGENT_AUDIO);
        byte[] buf = new byte[Engine.CHUNK_SAMPLES * 2];
        int emptyReads = 0;
        while (running && thread == Thread.currentThread()) {
            int n;
            try {
                n = input.read(buf, 0, buf.length);
            } catch (RuntimeException e) {
                n = -1;
            }
            if (n == 0 && ++emptyReads <= 50) {
                // Tolerate a transient empty read, but bound a stalled recorder.
                SystemClock.sleep(20);
                continue;
            }
            synchronized (this) {
                // stop() can itself cause a blocked read to return an error.
                if (!running || record != input) return;
                if (n <= 0) {
                    running = false;
                    if (onFailure != null) onFailure.run();
                    else stop(); // upstream callers have no error listener
                    return;
                }
            }
            emptyReads = 0;
            sink.onChunk(buf, n, level(buf, n));
        }
    }

    public boolean isRunning() {
        return running;
    }

    public void stop() {
        final AudioRecord input;
        final Thread reader;
        synchronized (this) {
            running = false;
            input = record;
            reader = thread;
            record = null;
            thread = null;
        }
        if (input == null) return;
        try {
            try {
                input.stop(); // unblock read before waiting, outside the monitor
            } catch (IllegalStateException ignored) {
                // already stopped
            }
            if (reader != null && reader != Thread.currentThread()) {
                try {
                    reader.join(2000);
                } catch (InterruptedException ignored) {
                    Thread.currentThread().interrupt();
                }
            }
        } finally {
            input.release();
        }
    }

    private static float level(byte[] pcm16, int length) {
        double sum = 0;
        int samples = length / 2;
        for (int i = 0; i < samples; i++) {
            int lo = pcm16[2 * i] & 0xff;
            int hi = pcm16[2 * i + 1];
            int v = (hi << 8) | lo;
            double x = v / 32768.0;
            sum += x * x;
        }
        if (samples == 0) {
            return 0;
        }
        double rms = Math.sqrt(sum / samples);
        double db = 20 * Math.log10(rms + 1e-7);
        return (float) Math.max(0, Math.min(1, (db + 50) / 40));
    }
}
