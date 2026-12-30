package dev.tinyasr.app;

import android.Manifest;
import android.app.Activity;
import android.app.AlertDialog;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.graphics.Color;
import android.media.MediaPlayer;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.text.InputType;
import android.view.Gravity;
import android.view.View;
import android.view.WindowManager;
import android.widget.Button;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import org.json.JSONObject;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Date;
import java.util.Locale;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * Meeting-focused screen using TinyASR's *actual* streaming engine.
 * Speaker labels in v0.1 are deliberately manual: no fake diarization.
 */
public final class MeetingActivity extends Activity {
    private static final int MIC_REQUEST = 501;
    private static final int EXPORT_TXT = 502;
    private static final int EXPORT_WAV = 503;
    private static final int MAX_QUEUED = 12;

    private final Handler ui = new Handler(Looper.getMainLooper());
    private final MicCapture mic = new MicCapture();
    private final AtomicInteger queued = new AtomicInteger();
    private final Object audioLock = new Object();
    private MeetingState state;
    private File folder, wav;
    private MeetingWav writer;
    private String packPath, lang;
    private volatile long asrSession;
    private volatile boolean capturing;
    private boolean busy;
    private long recordingStarted;
    private long lastCheckpoint;
    private boolean repaintScheduled;
    private final AtomicInteger droppedAsrChunks = new AtomicInteger();
    private MediaPlayer player;
    private TextView status, partial, timer, micWarning, soundMeter;
    private AudioMeterView graphicalMeter;
    private final Runnable meterTicker = new Runnable() {
        @Override public void run() {
            if (!capturing) return;
            if (graphicalMeter != null) graphicalMeter.pushLevel(liveMicLevel);
            ui.postDelayed(this, 100);
        }
    };
    private volatile float liveMicLevel;
    private float displayedMicLevel;
    private boolean exitAfterSave;
    private boolean autoStopped;
    private boolean saveError;
    // Audio write/finalization failure survives a successful metadata checkpoint.
    private volatile boolean audioError;
    private volatile boolean diarizationBusy;
    private final Runnable ticker = new Runnable() {
        @Override public void run() {
            if (!capturing) return;
            state.durationMs = Math.max(0, SystemClock.elapsedRealtime() - recordingStarted);
            timer.setText(formatTime(state.durationMs));

            if (droppedAsrChunks.get() > 0) {
                micWarning.setText("⚠️ تبدیل زنده از صدا عقب افتاده و بخشی از گفتار ممکن است در متن نباشد. فایل صوتی کامل ذخیره می‌شود.");
            } else if (queued.get() >= MAX_QUEUED / 2) {
                micWarning.setText("در حال پردازش گفتارهای قبلی… صوت در حال ذخیره است.");
            } else if (state.durationMs > 12000 && state.segments.isEmpty()) {
                micWarning.setText("اگر صحبت می‌کنی و متنی نمی‌بینی، میکروفون و فاصله صدا را بررسی کن.");
            } else if (!state.segments.isEmpty()) {
                micWarning.setText("متن فارسی هم‌زمان در حال ثبت است.");
            }
            if (SystemClock.elapsedRealtime() - lastCheckpoint >= 5000) checkpoint();
            ui.postDelayed(this, 1000);
        }
    };
    private LinearLayout rows;
    private Button startStop, newSpeaker, rename, exportWav;

    @Override protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        ModelStore.dir(this);
        String existing = getIntent().getStringExtra("meetingFolder");
        packPath = getIntent().getStringExtra("packPath");
        // Language is fixed for this product; ignore old user preferences.
        lang = "fa";
        if (existing != null) {
            try {
                folder = new File(existing);
                if (!folder.getCanonicalPath().startsWith(
                        new File(getFilesDir(), "meetings").getCanonicalPath() + File.separator))
                    throw new IllegalArgumentException("invalid meeting path");
                wav = new File(folder, "audio.wav");
                try {
                    state = MeetingStorage.read(folder);
                } catch (Exception unreadable) {
                    if (!wav.isFile() || wav.length() <= 44) throw unreadable;
                    // Recover the audio even if both metadata snapshots are unusable.
                    state = new MeetingState();
                    state.title = "جلسه بازیابی‌شده";
                    state.recordingState = "INTERRUPTED";
                }
                // Migrate only automatically generated Gregorian titles; leave user titles untouched.
                if (state.title != null
                        && state.title.matches("جلسه \\d{4}/\\d{2}/\\d{2} \\d{2}:\\d{2}")) {
                    state.title = "جلسه " + PersianDates.display(state.startedAt);
                    saveState();
                }
                MeetingWav.repair(wav);
                if ("RECORDING".equals(state.recordingState)
                        || "SAVING".equals(state.recordingState)) {
                    state.recordingState = "INTERRUPTED";
                    saveState();
                }
            } catch (Exception e) { toast("جلسه باز نشد: " + e.getMessage()); finish(); return; }
        } else {
            if (packPath == null || !new File(packPath).isFile() || !ModelStore.hasVad(this)) {
                toast("تشخیص فارسی آماده نیست. از صفحه اصلی دوباره تلاش کن."); finish(); return;
            }
            String id = new SimpleDateFormat("yyyyMMdd_HHmmss_SSS", Locale.US).format(new Date());
            folder = new File(new File(getFilesDir(), "meetings"), "meeting_" + id);
            if (!folder.mkdirs()) { toast("ساخت پوشه جلسه ممکن نیست."); finish(); return; }
            wav = new File(folder, "audio.wav");
            state = new MeetingState();
            state.title = "جلسه " + PersianDates.display(state.startedAt);
            saveState();
        }
        buildUi(existing != null);
        render();
    }

    private void buildUi(boolean saved) {
        ScrollView scroll = new ScrollView(this);
        scroll.setFillViewport(true);
        scroll.setBackgroundColor(AppUi.BG);
        LinearLayout root = AppUi.column(this);
        root.setPadding(dp(18), dp(21), dp(18), dp(28));
        scroll.addView(root);
        setContentView(scroll);

        TextView heading = AppUi.text(this, "جلسه", 13, false, AppUi.BLUE);
        root.addView(heading);
        TextView title = AppUi.text(this, state.title + "  ✎", 23, true, AppUi.INK);
        root.addView(title, AppUi.margins(this, 8, 6));
        title.setOnClickListener(v -> editTitle(title));
        root.addView(AppUi.text(this, "عنوان جلسه را لمس کن تا تغییر کند.", 12, false,
                AppUi.MUTED), AppUi.margins(this, 0, 14));

        LinearLayout recording = AppUi.card(this);
        root.addView(recording, AppUi.margins(this, 0, 14));
        status = AppUi.text(this, saved ?
                ("INTERRUPTED".equals(state.recordingState)
                        ? "⚠️ جلسه ناتمام؛ صوت قابل‌بازیابی است" : "✓ جلسه ذخیره‌شده")
                : "آماده ضبط فارسی", 15, true, AppUi.INK);
        recording.addView(status);
        timer = AppUi.text(this, formatTime(state.durationMs), 31, true, AppUi.BLUE);
        recording.addView(timer, AppUi.margins(this, 11, 13));
        soundMeter = AppUi.text(this, "○  میکروفون آماده است", 15, true, AppUi.MUTED);
        recording.addView(soundMeter, AppUi.margins(this, 5, 10));
        graphicalMeter = new AudioMeterView(this);
        recording.addView(graphicalMeter, AppUi.margins(this, 5, 8));
        startStop = AppUi.button(this, saved ? "جلسه ذخیره شده" : "🎙  شروع ضبط جلسه", true);
        startStop.setEnabled(!saved);
        recording.addView(startStop);
        startStop.setOnClickListener(v -> { if (capturing) stopMeeting(); else requestStart(); });
        micWarning = AppUi.text(this, saved ? "می‌توانی متن و گویندگان را اصلاح کنی." :
                "صدا و متن با هم ذخیره می‌شوند. هنگام ضبط صفحه را روشن نگه دار.",
                12, false, AppUi.MUTED);
        recording.addView(micWarning, AppUi.margins(this, 12, 0));

        LinearLayout people = AppUi.card(this);
        root.addView(people, AppUi.margins(this, 0, 14));
        people.addView(AppUi.text(this, "گویندگان جلسه", 19, true, AppUi.INK));
        people.addView(AppUi.text(this,
                "تعداد شرکت‌کنندگان را می‌توانی برای تحلیل آفلاین پس از ضبط مشخص کنی. در نسخه فعلی انتساب دستی است.",
                12, false, AppUi.MUTED), AppUi.margins(this, 8, 12));
        Button participantCount = AppUi.button(this, "تعداد شرکت‌کنندگان: " + (state.expectedSpeakers == 0 ? "نامشخص" : state.expectedSpeakers), false);
        people.addView(participantCount, AppUi.margins(this, 0, 6));
        participantCount.setEnabled(!capturing && !busy && !diarizationBusy);
        participantCount.setOnClickListener(v -> {
            String[] choices = {"نامشخص (تشخیص خودکار)", "۱ نفر", "۲ نفر", "۳ نفر", "۴ نفر", "۵ نفر", "۶ نفر", "۷ نفر", "۸ نفر"};
            new AlertDialog.Builder(this).setTitle("تعداد شرکت‌کنندگان جلسه")
                    .setSingleChoiceItems(choices, Math.min(8, state.expectedSpeakers), (d, index) -> {
                        if (capturing || busy || diarizationBusy) { d.dismiss(); return; }
                        state.expectedSpeakers = index;
                        participantCount.setText("تعداد شرکت‌کنندگان: " + (index == 0 ? "نامشخص" : index));
                        checkpoint();
                        if (saved) toast("تعداد ذخیره شد؛ شناسایی آفلاین را دوباره اجرا کن.");
                        d.dismiss();
                    }).setNegativeButton("انصراف", null).show();
        });
        newSpeaker = AppUi.button(this, "+ گوینده جدید", false);
        rename = AppUi.button(this, "نام‌گذاری گوینده", false);
        people.addView(newSpeaker, AppUi.margins(this, 0, 6));
        Button analyzeSpeakers = AppUi.button(this, "شناسایی آفلاین گویندگان از روی صدا", false);
        people.addView(analyzeSpeakers, AppUi.margins(this, 0, 6));
        analyzeSpeakers.setOnClickListener(v -> startDiarization());
        Button chooseCurrent = AppUi.button(this, "انتخاب گوینده فعال", false);
        people.addView(chooseCurrent, AppUi.margins(this, 0, 6));
        people.addView(rename);
        newSpeaker.setOnClickListener(v -> { state.newSpeaker(); render(); checkpoint(); });
        chooseCurrent.setOnClickListener(v -> chooseCurrentSpeaker());
        rename.setOnClickListener(v -> selectSpeakerForRename());

        LinearLayout transcript = AppUi.card(this);
        root.addView(transcript, AppUi.margins(this, 0, 14));
        transcript.addView(AppUi.text(this, "متن جلسه", 20, true, AppUi.INK));
        transcript.addView(AppUi.text(this,
                "روی هر بخش بزن تا گوینده‌اش را اصلاح کنی؛ لمس طولانی برای پخش صدا.",
                12, false, AppUi.MUTED), AppUi.margins(this, 7, 12));
        rows = AppUi.column(this);
        transcript.addView(rows);
        partial = AppUi.text(this, "", 15, false, AppUi.BLUE);
        transcript.addView(partial, AppUi.margins(this, 8, 0));

        LinearLayout downloads = AppUi.card(this);
        root.addView(downloads);
        downloads.addView(AppUi.text(this, "خروجی جلسه", 18, true, AppUi.INK));
        Button export = AppUi.button(this, "دریافت متن (TXT)", false);
        exportWav = AppUi.button(this, "دریافت صدای جلسه (WAV)", false);
        downloads.addView(export, AppUi.margins(this, 10, 6));
        downloads.addView(exportWav);
        export.setOnClickListener(v -> export(EXPORT_TXT, "meeting.txt", "text/plain"));
        exportWav.setOnClickListener(v -> export(EXPORT_WAV, "meeting.wav", "audio/wav"));
    }

    private void requestStart() {
        if (busy || capturing) return;
        if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            requestPermissions(new String[]{Manifest.permission.RECORD_AUDIO}, MIC_REQUEST);
        } else startMeeting();
    }

    @Override public void onRequestPermissionsResult(int req, String[] permissions, int[] results) {
        super.onRequestPermissionsResult(req, permissions, results);
        if (req == MIC_REQUEST) {
            if (results.length > 0 && results[0] == PackageManager.PERMISSION_GRANTED) startMeeting();
            else toast("برای ضبط جلسه باید اجازه میکروفون بدهی.");
        }
    }

    private void startMeeting() {
        if (busy || capturing) return;
        busy = true;
        audioError = false;
        status.setText("در حال آماده‌سازی ضبط فارسی…");
        startStop.setEnabled(false);
        try {
            synchronized (audioLock) { writer = new MeetingWav(wav); }
        } catch (Exception e) {
            busy = false;
            startStop.setEnabled(true);
            status.setText("امکان شروع ضبط وجود ندارد؛ فضای ذخیره‌سازی را بررسی کن.");
            toast("ضبط شروع نشد. حافظه گوشی را بررسی کن.");
            return;
        }
        Engine.get().submit(packPath, h -> {
            TinyAsr.nativePinFast();
            String requested = lang.equals("auto") ? null : lang;
            String supported = android.text.TextUtils.join(",", h.langs());
            asrSession = TinyAsr.nativeSessionNew(h.models(), supported, requested, 0);
            if (asrSession == 0) throw new IllegalStateException("مدل زبان انتخاب‌شده را نپذیرفت.");
        }, error -> ui.post(() -> {
            if (isFinishing()) { closeWriter(); return; }
            busy = false;
            if (error != null) {
                closeWriter();
                startStop.setEnabled(true);
                status.setText("تشخیص فارسی آماده نشد. دوباره تلاش کن.");
                android.util.Log.e("MeetingScribe", "ASR start: " + error);
                return;
            }
            try {
                capturing = true;
                recordingStarted = SystemClock.elapsedRealtime();
                mic.start(this::onMicChunk);
                state.recordingState = "RECORDING";
                lastCheckpoint = 0;
                checkpoint();
                getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
                status.setText("🔴 در حال ضبط و تبدیل گفتار فارسی");
                soundMeter.setText("●  ضبط فعال؛ منتظر دریافت صدا…");
                soundMeter.setTextColor(Color.rgb(194, 45, 55));
                startStop.setText("■ پایان و ذخیره جلسه");
                startStop.setEnabled(true);
                graphicalMeter.setRecording(true);
                ui.post(meterTicker);
                ui.post(ticker);
            } catch (Exception e) {
                capturing = false;
                closeWriter();
                state.recordingState = "INTERRUPTED";
                saveState();
                finishAsr();
                status.setText("میکروفون فعال نشد. مجوز ضبط را بررسی کن.");
                android.util.Log.e("MeetingScribe", "Mic start", e);
            }
        }));
    }

    private void onMicChunk(byte[] pcm, int length, float level) {
        if (!capturing) return;
        liveMicLevel = Math.max(0f, Math.min(1f, level));
        try {
            // Must persist ORIGINAL audio before inference or dropping ASR chunks.
            synchronized (audioLock) { if (writer != null) writer.append(pcm, length); }
        } catch (Exception e) {
            audioError = true;
            ui.post(() -> { toast("ذخیره صوت متوقف شد: " + e.getMessage()); stopMeeting(); });
            return;
        }
        if (asrSession == 0 || queued.get() >= MAX_QUEUED) {
            droppedAsrChunks.incrementAndGet();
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
                if (error != null) droppedAsrChunks.incrementAndGet();
                queued.decrementAndGet();
                if (error != null) android.util.Log.e("MeetingScribe", "ASR chunk: " + error);
            });
        } catch (RuntimeException error) {
            // Synchronous submission/conversion failure: the PCM was already saved.
            droppedAsrChunks.incrementAndGet();
            queued.decrementAndGet();
            android.util.Log.e("MeetingScribe", "Unable to submit live ASR chunk: " + error);
        }
    }

    private void acceptEvents(String events) {
        try {
            long ms = Math.max(0, SystemClock.elapsedRealtime() - recordingStarted);
            boolean changed = state.consume(events, ms);
            if (changed) {
                // TinyASR emits frequent partials. Updating every transcript row for
                // each partial causes avoidable UI jank during continuous speech.
                if (events.contains("\"commit\"") || events.contains("\"eou\"")) {
                    ui.post(this::scheduleRepaint);
                } else {
                    String currentPartial = state.partial;
                    ui.post(() -> {
                        if (!isFinishing() && partial != null) partial.setText(currentPartial);
                    });
                }
            }
        } catch (Exception e) { android.util.Log.w("MeetingScribe", "Bad ASR events", e); }
    }

    private void scheduleRepaint() {
        if (repaintScheduled) return;
        repaintScheduled = true;
        ui.postDelayed(() -> {
            repaintScheduled = false;
            if (isFinishing()) return;
            render();
            if (SystemClock.elapsedRealtime() - lastCheckpoint > 12000) checkpoint();
        }, 650);
    }

    private void stopMeeting() {
        if (!capturing || busy) return;
        busy = true;
        capturing = false;
        status.setText("در حال ذخیره جلسه…");
        soundMeter.setText("◌  ضبط متوقف شد؛ در حال ذخیره…");
        soundMeter.setTextColor(AppUi.MUTED);
        startStop.setEnabled(false);
        ui.removeCallbacks(ticker);
        ui.removeCallbacks(meterTicker);
        if (graphicalMeter != null) graphicalMeter.setRecording(false);
        state.durationMs = Math.max(state.durationMs,
                SystemClock.elapsedRealtime() - recordingStarted);
        state.recordingState = "SAVING";
        mic.stop();
        closeWriter();
        saveState();
        getWindow().clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        finishAsr();
    }

    private void finishAsr() {
        final long id = asrSession;
        if (id == 0) {
            onAsrFinished(null);
            return;
        }
        Engine.get().submit(packPath, h -> {
            try { acceptEvents(TinyAsr.nativeSessionFinish(id)); }
            finally { TinyAsr.nativeSessionFree(id); asrSession = 0; }
        }, error -> ui.post(() -> onAsrFinished(error)));
    }

    private void onAsrFinished(String error) {
        if (droppedAsrChunks.get() > 0 && error == null && !saveError && !audioError) {
            status.setText("در حال تکمیل متن از فایل صوتی اصلی…");
            micWarning.setText("پردازش زنده عقب افتاد؛ اکنون متن کامل دوباره از روی صدای ذخیره‌شده ساخته می‌شود.");
            replayAudioForCompleteTranscript();
            return;
        }
        completeSaving(error);
    }

    /**
     * Replay is queued on Engine's OWN thread, and reads from the saved WAV in
     * bounded chunks. The original state is never mutated until replay succeeds.
     * Thus an OOM, model error, or interrupted replay preserves the live text.
     */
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
            state = rebuilt;
        }, error -> ui.post(() -> {
            if (error == null) droppedAsrChunks.set(0);
            completeSaving(error == null ? null : "Audio replay failed: " + error);
        }));
    }

    private void completeSaving(String error) {
        busy = false;
        startStop.setText("جلسه پایان یافت");
        startStop.setEnabled(false);
        state.recordingState = error == null && !audioError ? "SAVED" : "INTERRUPTED";
        state.partial = "";
        saveState();
        render();
        soundMeter.setText(error == null && !saveError && !audioError ? "✓ ضبط پایان یافت و ذخیره شد" : "⚠ وضعیت ذخیره را بررسی کن");
        status.setText(audioError ? "⚠️ ضبط صوت کامل نشد؛ بخش ذخیره‌شده برای بازیابی حفظ شد."
                : saveError ? "⚠️ ذخیره کامل نشد؛ فضای گوشی را بررسی کن."
                : error != null ? "⚠️ فایل صوتی محفوظ است؛ تکمیل متن موفق نشد."
                : autoStopped ? "✓ خروج از صفحه باعث پایان ضبط شد؛ جلسه ذخیره شد."
                : "✓ صوت و متن جلسه ذخیره شدند.");
        if (error == null && !saveError && !audioError && !autoStopped && !exitAfterSave)
            startDiarization();
        if (exitAfterSave) finish();
    }

    private void startDiarization() {
        if (capturing || busy || diarizationBusy || !wav.isFile() || wav.length() <= 44) {
            if (capturing || busy) toast("ابتدا ضبط و ذخیره جلسه را تمام کن.");
            return;
        }
        diarizationBusy = true;
        state.diarizationState = "RUNNING";
        saveState();
        status.setText("در حال تشخیص آفلاین گویندگان…");
        final int count = state.expectedSpeakers;
        final android.content.Context app = getApplicationContext();
        new Thread(() -> {
            try {
                java.util.List<OfflineDiarizer.Turn> turns =
                        OfflineDiarizer.analyze(app, wav, count);
                boolean mapped = state.applySpeakerTurns(turns);
                if (!mapped) {
                    state.diarizationState = "FAILED";
                    throw new IllegalStateException("بازه صوتی قابل‌انتساب به متن پیدا نشد.");
                }
                saveState();
                ui.post(() -> {
                    diarizationBusy = false;
                    if (isFinishing() || isDestroyed()) return;
                    render();
                    status.setText("✓ جلسه ذخیره شد؛ گویندگان از صدا تشخیص داده شدند.");
                });
            } catch (Throwable error) {
                state.diarizationState = "FAILED";
                saveState();
                android.util.Log.e("MeetingScribe", "Offline speaker diarization", error);
                ui.post(() -> {
                    diarizationBusy = false;
                    if (isFinishing() || isDestroyed()) return;
                    status.setText("⚠️ تشخیص خودکار کامل نشد؛ صوت و متن اصلی محفوظ‌اند.");
                    toast("برای تلاش مجدد، دکمه شناسایی آفلاین گویندگان را بزن.");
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

    private void render() {
        if (rows == null) return;
        rows.removeAllViews();
        ArrayList<MeetingState.Segment> list;
        synchronized (state) { list = new ArrayList<>(state.segments); }
        for (int i = 0; i < list.size(); i++) {
            final int index = i;
            MeetingState.Segment s = list.get(i);
            TextView t = text(formatTime(s.fromMs) + "  " + state.speakerName(s.speaker) + "\n" + s.text, 15, false);
            t.setPadding(dp(12), dp(12), dp(12), dp(12));
            int speakerColor = Math.abs(s.speaker.hashCode()) % 3;
            int bg = speakerColor == 0 ? Color.rgb(234, 241, 253)
                    : speakerColor == 1 ? Color.rgb(232, 247, 240) : Color.rgb(250, 240, 229);
            t.setBackground(AppUi.shape(this, bg, 12, 0));
            t.setTextColor(AppUi.INK);
            rows.addView(t, AppUi.margins(this, 4, 8));
            t.setOnClickListener(v -> editSegment(index));
            t.setOnLongClickListener(v -> { play(s.fromMs, s.toMs); return true; });
        }
        if (list.isEmpty()) rows.addView(AppUi.text(this,
                capturing ? "در حال گوش‌دادن به گفتار فارسی…" : "هنوز متنی ثبت نشده است.",
                14, false, AppUi.MUTED));
        partial.setText(state.partial);
        if (newSpeaker != null) newSpeaker.setText("+ گوینده جدید (فعلی: "
                + state.speakerName(state.currentSpeaker) + ")");
    }

    private void editSegment(int index) {
        ArrayList<String> ids = new ArrayList<>(state.speakers.keySet());
        String[] labels = new String[ids.size() + 2];
        for (int i = 0; i < ids.size(); i++) labels[i] = state.speakerName(ids.get(i));
        labels[ids.size()] = "+ گوینده جدید";
        labels[ids.size() + 1] = "▶ پخش صدای این جمله";
        new AlertDialog.Builder(this).setTitle("اصلاح گوینده این بخش")
                .setItems(labels, (dialog, which) -> {
                    if (which < ids.size()) state.reassign(index, ids.get(which));
                    else if (which == ids.size()) state.reassign(index, state.newSpeaker());
                    else { MeetingState.Segment s = state.segments.get(index); play(s.fromMs, s.toMs); return; }
                    render(); checkpoint();
                }).setNegativeButton("انصراف", null).show();
    }

    private void chooseCurrentSpeaker() {
        ArrayList<String> ids = new ArrayList<>(state.speakers.keySet());
        String[] names = new String[ids.size()];
        for (int i = 0; i < ids.size(); i++) names[i] = state.speakerName(ids.get(i));
        new AlertDialog.Builder(this).setTitle("چه کسی الان صحبت می‌کند؟")
                .setItems(names, (d, idx) -> {
                    state.useSpeaker(ids.get(idx));
                    render(); checkpoint();
                }).setNegativeButton("انصراف", null).show();
    }

    private void selectSpeakerForRename() {
        ArrayList<String> ids = new ArrayList<>(state.speakers.keySet());
        String[] names = new String[ids.size()];
        for (int i = 0; i < ids.size(); i++) names[i] = state.speakerName(ids.get(i));
        new AlertDialog.Builder(this).setTitle("کدام گوینده را نام‌گذاری می‌کنی؟")
                .setItems(names, (d, idx) -> renameSpeaker(ids.get(idx)))
                .setNegativeButton("انصراف", null).show();
    }

    private void renameSpeaker(String id) {
        EditText edit = new EditText(this);
        edit.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_CAP_SENTENCES);
        edit.setSingleLine(true); edit.setText(state.speakerName(id));
        new AlertDialog.Builder(this).setTitle("نام گوینده")
                .setView(edit).setPositiveButton("ذخیره", (d, w) -> {
                    state.renameSpeaker(id, edit.getText().toString());
                    render(); checkpoint();
                }).setNegativeButton("انصراف", null).show();
    }

    private void editTitle(TextView view) {
        EditText edit = new EditText(this); edit.setSingleLine(true); edit.setText(state.title);
        new AlertDialog.Builder(this).setTitle("عنوان جلسه").setView(edit)
                .setPositiveButton("ذخیره", (d,w) -> {
                    if (!edit.getText().toString().trim().isEmpty()) {
                        state.title = edit.getText().toString().trim();
                        view.setText(state.title); checkpoint();
                    }
                }).setNegativeButton("انصراف", null).show();
    }

    private void play(long start, long end) {
        if (!wav.isFile()) { toast("فایل صوتی پیدا نشد."); return; }
        stopPlaying();
        try {
            player = new MediaPlayer();
            player.setDataSource(wav.getAbsolutePath());
            player.prepare();
            player.seekTo((int) Math.min(start, Integer.MAX_VALUE));
            player.start();
            long duration = Math.max(700, Math.min(30000, end - start + 400));
            MediaPlayer playing = player;
            ui.postDelayed(() -> { if (player == playing) stopPlaying(); }, duration);
        } catch (Exception e) { stopPlaying(); toast("پخش نشد: " + e.getMessage()); }
    }

    private void stopPlaying() {
        if (player != null) {
            try { player.stop(); } catch (Exception ignored) { }
            player.release(); player = null;
        }
    }

    private void export(int code, String filename, String mime) {
        if (capturing || busy) { toast("ابتدا ضبط را تمام کن."); return; }
        saveState();
        Intent intent = new Intent(Intent.ACTION_CREATE_DOCUMENT);
        intent.addCategory(Intent.CATEGORY_OPENABLE);
        intent.setType(mime); intent.putExtra(Intent.EXTRA_TITLE, filename);
        startActivityForResult(intent, code);
    }

    @Override protected void onActivityResult(int req, int result, Intent data) {
        super.onActivityResult(req, result, data);
        if (result != RESULT_OK || data == null || data.getData() == null) return;
        try (OutputStream out = getContentResolver().openOutputStream(data.getData())) {
            if (out == null) throw new Exception("No destination stream");
            if (req == EXPORT_TXT) out.write(state.plainText().getBytes(StandardCharsets.UTF_8));
            if (req == EXPORT_WAV) {
                try (InputStream input = new FileInputStream(wav)) {
                    byte[] buf = new byte[65536]; int n;
                    while ((n = input.read(buf)) != -1) out.write(buf, 0, n);
                }
            }
            toast("فایل ذخیره شد.");
        } catch (Exception e) { toast("خطای خروجی: " + e.getMessage()); }
    }

    private void checkpoint() { lastCheckpoint = SystemClock.elapsedRealtime(); saveState(); }

    private void saveState() {
        if (state == null || folder == null) return;
        try {
            MeetingStorage.write(folder, state);
            saveError = false;
        } catch (Exception e) {
            saveError = true;
            android.util.Log.e("MeetingScribe", "Meeting checkpoint failed", e);
            ui.post(() -> {
                if (status != null) status.setText("⚠️ ذخیره جلسه کامل نشد؛ فضای گوشی را بررسی کن.");
            });
        }
    }

    @Override public void onBackPressed() {
        if (capturing || busy) {
            new AlertDialog.Builder(this).setTitle("جلسه در حال ضبط است")
                    .setMessage("با خروج، ضبط پایان می‌یابد و فایل ذخیره می‌شود.")
                    .setPositiveButton("پایان و ذخیره", (d, w) -> {
                        exitAfterSave = true;
                        stopMeeting();
                    })
                    .setNegativeButton("ادامه ضبط", null).show();
            return;
        }
        super.onBackPressed();
    }

    @Override protected void onStop() {
        // Background capture requires a foreground service and is out of v0.2 scope.
        if (capturing && !busy) {
            autoStopped = true;
            stopMeeting();
        }
        super.onStop();
    }

    @Override protected void onDestroy() {
        ui.removeCallbacks(ticker);
        ui.removeCallbacks(meterTicker);
        if (capturing) stopMeeting();
        stopPlaying();
        saveState();
        super.onDestroy();
    }

    private TextView text(String s, int size, boolean bold) {
        TextView v = new TextView(this); v.setText(s); v.setTextSize(size);
        v.setTextDirection(View.TEXT_DIRECTION_FIRST_STRONG);
        v.setTextColor(Color.rgb(35, 44, 55));
        if (bold) v.setTypeface(null, android.graphics.Typeface.BOLD);
        v.setPadding(dp(2), dp(7), dp(2), dp(7)); return v;
    }
    private Button button(String s) { Button b = new Button(this); b.setAllCaps(false); b.setText(s); return b; }
    private void space(LinearLayout root, int d) { View v = new View(this); root.addView(v, new LinearLayout.LayoutParams(1,dp(d))); }
    private int dp(int d) { return Math.round(d * getResources().getDisplayMetrics().density); }
    private void toast(String s) { Toast.makeText(this, s, Toast.LENGTH_LONG).show(); }
    private static String formatTime(long ms) {
        long s = ms / 1000;
        return String.format(Locale.US, "%02d:%02d:%02d", s/3600, (s%3600)/60, s%60);
    }
}
