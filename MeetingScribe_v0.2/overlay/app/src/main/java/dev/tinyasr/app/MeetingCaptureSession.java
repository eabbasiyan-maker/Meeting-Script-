package dev.tinyasr.app;

import android.content.Context;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import java.io.File;
import java.io.FileInputStream;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;

/** One user-started recording. Owned by the foreground service, never an Activity. */
final class MeetingCaptureSession {
    static final int MAX_QUEUED = 12;
    final String token = UUID.randomUUID().toString();
    final File folder, wav;
    final String packPath;
    final MeetingCaptureLifecycle lifecycle = new MeetingCaptureLifecycle();
    private final Context app;
    private final Handler ui = new Handler(Looper.getMainLooper());
    private final MicCapture mic = new MicCapture();
    private final AtomicInteger queued = new AtomicInteger();
    private final Object audioLock = new Object();
    private final AtomicInteger droppedAsrChunks = new AtomicInteger();
    private final AtomicLong recordedBytes = new AtomicLong();
    private final MeetingLatency latency = new MeetingLatency();
    private final AtomicLong revision = new AtomicLong();
    volatile MeetingState state;
    private MeetingWav writer;
    private volatile long asrSession;
    volatile boolean capturing;
    volatile boolean busy = true;
    volatile boolean analyzing;
    volatile float liveMicLevel;
    volatile String status = "در حال آماده‌سازی ضبط فارسی…";
    private volatile boolean audioError;
    private boolean saveError, persistedSuccessfully;
    private volatile boolean destroyed;
    private Runnable onFinished;
    private Runnable onStatus;

    MeetingCaptureSession(Context app, File folder, String packPath, MeetingState state) {
        this.app = app.getApplicationContext();
        this.folder = folder; this.wav = new File(folder, "audio.wav");
        this.packPath = packPath; this.state = state;
    }
    boolean active() { return lifecycle.phase() != MeetingCaptureLifecycle.Phase.DONE; }
    long revision() { return revision.get(); }
    int dropped() { return droppedAsrChunks.get(); }
    int pending() { return queued.get(); }
    long durationMs() { return recordedBytes.get() * 1000L / 32000L; }
    private void changed(String message) {
        status = message; revision.incrementAndGet();
        if (onStatus != null) onStatus.run();
    }
    private final Runnable checkpointTicker = new Runnable() {
        @Override public void run() {
            if (!capturing) return;
            checkpoint();
            ui.postDelayed(this, 5000);
        }
    };

    // Called only after the service is in foreground with microphone permission.
    void start(Runnable finished, Runnable statusChanged) {
        this.onFinished = finished; this.onStatus = statusChanged;
        if (lifecycle.phase() != MeetingCaptureLifecycle.Phase.STARTING || destroyed) {
            completeSaving("Recording canceled before start");
            return;
        }
        try {
            synchronized (audioLock) { writer = new MeetingWav(wav); }
        } catch (Exception e) {
            audioError = true;
            completeSaving("Unable to open WAV");
            return;
        }
        // State is persisted before we open the microphone. A process death is
        // recoverable, never silently resumed.
        state.recordingState = "RECORDING";
        checkpoint();
        Engine.get().submit(packPath, h -> {
            TinyAsr.nativePinFast();
            String supported = android.text.TextUtils.join(",", h.langs());
            asrSession = TinyAsr.nativeSessionNew(h.models(), supported, "fa", 0);
            if (asrSession == 0) throw new IllegalStateException("Persian model did not start");
        }, error -> ui.post(() -> {
            if (destroyed) { freeAbortedAsr(); return; }
            if (error != null || !lifecycle.beginRecording()) {
                closeWriter();
                if (asrSession != 0) {
                    final long id = asrSession;
                    Engine.get().submit(packPath, h -> { if (asrSession == id) { asrSession = 0; TinyAsr.nativeSessionFree(id); } },
                            ignored -> ui.post(() -> completeSaving("Recording did not start")));
                } else completeSaving("Recording did not start");
                return;
            }
            try {
                capturing = true;
                mic.start(this::onMicChunk, () -> {
                    // Publish before stop() can return, even if a notification
                    // Stop reaches the main thread before this post.
                    audioError = true;
                    ui.post(this::requestStop);
                });
                busy = false;
                changed("🔴 در حال ضبط و تبدیل گفتار فارسی");
                ui.post(checkpointTicker);
            } catch (Exception e) {
                audioError = true;
                stopMeeting();
            }
        }));
    }

    void requestStop() {
        MeetingCaptureLifecycle.Stop decision = lifecycle.requestStop();
        if (decision == MeetingCaptureLifecycle.Stop.STOP_MIC) {
            capturing = false;
            busy = true;
            ui.removeCallbacks(checkpointTicker);
            state.durationMs = durationMs();
            state.recordingState = "SAVING";
            mic.stop();
            if (audioError) state.recordingState = "INTERRUPTED";
            changed(audioError ? "⚠️ ضبط قطع شد؛ در حال حفظ صدای ضبط‌شده…"
                    : "در حال ذخیره جلسه…");
            closeWriter();
            checkpoint();
            finishAsr();
        } else if (decision == MeetingCaptureLifecycle.Stop.WAIT_START) {
            // The start callback will see STOPPING and must not open the mic.
            busy = true;
            changed("در حال لغو شروع ضبط…");
        }
    }
    private void stopMeeting() { requestStop(); }
    private void toast(String s) { android.util.Log.w("MeetingScribe", s); }

    private void onMicChunk(byte[] pcm, int length, float level) {
        if (!capturing) return;
        final long callbackMs = SystemClock.elapsedRealtime();
        liveMicLevel = Math.max(0f, Math.min(1f, level));
        try {
            // Must persist ORIGINAL audio before inference or dropping ASR chunks.
            synchronized (audioLock) {
                if (writer == null) throw new java.io.IOException("WAV writer unavailable");
                writer.append(pcm, length);
                recordedBytes.addAndGet(length);
                latency.capture(durationMs(), callbackMs);
            }
        } catch (Exception e) {
            audioError = true;
            ui.post(() -> { toast("ذخیره صوت متوقف شد: " + e.getMessage()); stopMeeting(); });
            return;
        }
        if (asrSession == 0 || queued.get() >= MAX_QUEUED) {
            droppedAsrChunks.incrementAndGet();
            latency.markGap();
            return;
        }
        queued.incrementAndGet();
        try {
            float[] samples = Engine.pcm16ToFloat(pcm, length);
            final long id = asrSession;
            Engine.get().submit(packPath, h -> {
                if (id == 0 || id != asrSession)
                    throw new IllegalStateException("Live ASR session is no longer active");
                String events = TinyAsr.nativeSessionPush(id, samples, samples.length);
                acceptEvents(events);
            }, error -> {
                // Engine guarantees done(error) even if loading failed BEFORE the job.
                // Release the slot exactly once in this completion boundary.
                if (error != null) { droppedAsrChunks.incrementAndGet(); latency.markGap(); }
                queued.decrementAndGet();
                if (error != null) android.util.Log.e("MeetingScribe", "ASR chunk: " + error);
            });
        } catch (RuntimeException error) {
            // Synchronous submission/conversion failure: the PCM was already saved.
            droppedAsrChunks.incrementAndGet();
            latency.markGap();
            queued.decrementAndGet();
            android.util.Log.e("MeetingScribe", "Unable to submit live ASR chunk: " + error);
        }
    }

    private void acceptEvents(String events) throws Exception {
        if (destroyed) return;
        boolean changed = state.consume(events, durationMs());
        // Stop/flush and WAV replay are not live latency measurements.
        if (capturing) observeLatency(events);
        if (changed && events != null && (events.contains("\"commit\"") || events.contains("\"eou\""))) revision.incrementAndGet();
    }

    private void observeLatency(String events) {
        if (events == null || events.length() < 3) return;
        try {
            org.json.JSONArray batch = new org.json.JSONArray(events);
            for (int i=0; i<batch.length(); i++) {
                org.json.JSONObject e = batch.optJSONObject(i);
                if (e == null) continue;
                String type = e.optString("type");
                if ("commit".equals(type)) {
                    org.json.JSONArray words = e.optJSONArray("words");
                    org.json.JSONObject last = words == null || words.length()==0 ? null :
                            words.optJSONObject(words.length()-1);
                    double seconds = last == null ? Double.NaN : last.optDouble("end", Double.NaN);
                    latency.commit(!Double.isNaN(seconds) && !Double.isInfinite(seconds) && seconds > 0 ?
                            (long)(seconds * 1000) : -1);
                } else if ("eou".equals(type)) {
                    latency.endUtterance(SystemClock.elapsedRealtime());
                }
            }
        } catch (Exception ignored) { latency.markGap(); }
    }

    private void finishAsr() {
        final long id = asrSession;
        if (id == 0) { onAsrFinished("Missing ASR session"); return; }
        Engine.get().submit(packPath, h -> {
            if (asrSession != id) return;
            try { acceptEvents(TinyAsr.nativeSessionFinish(id)); }
            finally { asrSession = 0; TinyAsr.nativeSessionFree(id); }
        }, error -> ui.post(() -> onAsrFinished(error)));
    }
    private void onAsrFinished(String error) {
        if (destroyed) return;
        if (error != null) latency.markGap();
        if ((droppedAsrChunks.get() > 0 || error != null) && !saveError && !audioError && recordedBytes.get() > 0) {
            changed("در حال تکمیل متن از فایل صوتی اصلی…");
            replayAudioForCompleteTranscript();
            return;
        }
        completeSaving(error);
    }

    private void replayAudioForCompleteTranscript() {
        Engine.get().submit(packPath, h -> {
            MeetingState rebuilt = MeetingState.read(state.snapshot());
            rebuilt.clearTranscriptForReplay();
            long replaySession = TinyAsr.nativeSessionNew(h.models(),
                    android.text.TextUtils.join(",", h.langs()), "fa", 0);
            if (replaySession == 0) throw new IllegalStateException("Cannot start replay ASR");
            try {
                try (FileInputStream source = new FileInputStream(wav)) {
                    byte[] header = new byte[44];
                    int offset = 0;
                    while (offset < header.length) {
                        int n = source.read(header, offset, header.length - offset);
                        if (n < 0) throw new java.io.IOException("Invalid WAV header");
                        offset += n;
                    }
                    byte[] pcm = new byte[Engine.CHUNK_SAMPLES * 2];
                    long bytes = 0;
                    while (true) {
                        if (destroyed) throw new java.io.IOException("Recording session interrupted");
                        // FileInputStream.read may return a short read. Collect full PCM frames.
                        int filled = 0;
                        while (filled < pcm.length) {
                            int n = source.read(pcm, filled, pcm.length - filled);
                            if (n < 0) break;
                            if (n == 0) continue;
                            filled += n;
                        }
                        if (filled == 0) break;
                        if ((filled & 1) != 0) throw new java.io.IOException("Truncated PCM16 frame");
                        bytes += filled;
                        String events = TinyAsr.nativeSessionPush(replaySession,
                                Engine.pcm16ToFloat(pcm, filled), filled / 2);
                        rebuilt.consume(events, bytes * 1000L / (16000L * 2L));
                    }
                    if (bytes == 0) throw new java.io.IOException("Empty WAV");
                    rebuilt.consume(TinyAsr.nativeSessionFinish(replaySession),
                            bytes * 1000L / (16000L * 2L));
                }
            } finally {
                TinyAsr.nativeSessionFree(replaySession);
            }
            if (rebuilt.segments.isEmpty()) throw new IllegalStateException("Replay produced no text");
            rebuilt.partial = "";
            if (!destroyed) { state = rebuilt; revision.incrementAndGet(); }
        }, error -> ui.post(() -> {
            if (destroyed) return;
            if (error == null) droppedAsrChunks.set(0);
            completeSaving(error == null ? null : "Audio replay failed: " + error);
        }));
    }

    private void completeSaving(String error) {
        if (destroyed || !active()) return;
        capturing = false;
        ui.removeCallbacks(checkpointTicker);
        state.durationMs = durationMs();
        state.recordingState = error == null && !audioError ? "SAVED" : "INTERRUPTED";
        state.partial = "";
        checkpoint();
        persistedSuccessfully = !audioError && !saveError && error == null;
        if (saveError) state.recordingState = "INTERRUPTED";
        if (audioError || saveError || error != null) {
            changed(audioError ? "⚠️ ضبط صوت کامل نشد؛ بخش ذخیره‌شده برای بازیابی حفظ شد."
                    : saveError ? "⚠️ ذخیره کامل نشد؛ فضای گوشی را بررسی کن."
                    : "⚠️ جلسه ناتمام است؛ صوت ذخیره‌شده را بررسی کن.");
            finish();
            return;
        }
        changed("✓ صوت و متن جلسه ذخیره شدند.");
        if (wav.isFile() && wav.length() > 44 && !state.segments.isEmpty()) startDiarization();
        else finish();
    }

    private void startDiarization() {
        analyzing = true;
        state.diarizationState = "RUNNING";
        checkpoint();
        changed("در حال تشخیص آفلاین گویندگان…");
        final int count = state.expectedSpeakers;
        new Thread(() -> {
            try {
                java.util.List<OfflineDiarizer.Turn> turns = OfflineDiarizer.analyze(app, wav, count);
                ui.post(() -> {
                    if (destroyed) return;
                    if (!state.applySpeakerTurns(turns)) {
                        state.diarizationState = "FAILED";
                        changed("⚠️ تشخیص خودکار کامل نشد؛ صوت و متن اصلی محفوظ‌اند.");
                    } else changed("✓ جلسه ذخیره شد؛ گویندگان از صدا تشخیص داده شدند.");
                    checkpoint(); finish();
                });
            } catch (Throwable e) {
                ui.post(() -> {
                    if (destroyed) return;
                    state.diarizationState = "FAILED";
                    checkpoint();
                    changed("⚠️ تشخیص خودکار کامل نشد؛ صوت و متن اصلی محفوظ‌اند.");
                    finish();
                });
            }
        }, "meeting-speaker-analysis").start();
    }

    private void closeWriter() {
        synchronized (audioLock) {
            if (writer != null) {
                try { writer.close(); }
                catch (Exception e) {
                    audioError = true;
                    toast("ذخیره WAV: " + e.getMessage());
                }
                writer = null;
            }
        }
    }

    void checkpoint() {
        if (destroyed) return;
        state.durationMs = durationMs();
        try { MeetingStorage.write(folder, state); saveError = false; }
        catch (Exception e) {
            saveError = true;
            android.util.Log.e("MeetingScribe", "Meeting checkpoint failed", e);
        }
    }

    private void finish() {
        capturing = false; busy = false; analyzing = false;
        if (lifecycle.finish()) {
            if (audioError || saveError || destroyed) latency.markGap();
            persistLatency();
            revision.incrementAndGet();
            Runnable f = onFinished; onFinished = null; onStatus = null;
            if (f != null) f.run();
        }
    }

    // Diagnostics never interfere with saving audio / transcript.
    private void persistLatency() {
        android.util.AtomicFile file = new android.util.AtomicFile(new File(folder, "latency.json"));
        java.io.FileOutputStream out = null;
        try {
            out = file.startWrite();
            out.write(latency.toJson().getBytes(java.nio.charset.StandardCharsets.UTF_8));
            file.finishWrite(out);
        } catch (Exception error) {
            if (out != null) file.failWrite(out);
            android.util.Log.w("MeetingScribe", "Local latency report not saved");
        }
    }

    // Service destroyed or start failed. Never reopen the microphone on redelivery.
    void abort() {
        if (!active()) return;
        destroyed = true; capturing = false;
        ui.removeCallbacks(checkpointTicker);
        try { mic.stop(); } catch (RuntimeException ignored) {}
        closeWriter();
        if (!persistedSuccessfully) state.recordingState = "INTERRUPTED";
        if ("RUNNING".equals(state.diarizationState)) state.diarizationState = "FAILED";
        state.durationMs = durationMs();
        try { MeetingStorage.write(folder, state); } catch (Exception ignored) {}
        freeAbortedAsr();
        status = "⚠️ ضبط متوقف شد؛ صوت ذخیره‌شده را بررسی کن.";
        finish();
    }

    private void freeAbortedAsr() {
        if (asrSession == 0) return;
        // Free only from the engine thread, after earlier queued work. A
        // concurrent finish/abort therefore cannot release the native handle twice.
        Engine.get().submit(packPath, h -> {
            long id = asrSession;
            if (id != 0) { asrSession = 0; TinyAsr.nativeSessionFree(id); }
        }, ignored -> {});
    }
}
