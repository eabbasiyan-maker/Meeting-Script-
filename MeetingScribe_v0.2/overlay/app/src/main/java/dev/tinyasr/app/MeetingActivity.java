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
import android.text.InputType;
import android.view.Gravity;
import android.view.View;
import android.widget.Button;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;


import java.io.File;
import java.io.FileInputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Date;
import java.util.Locale;

/**
 * Meeting-focused screen using TinyASR's *actual* streaming engine.
 * Speaker labels in v0.1 are deliberately manual: no fake diarization.
 */
public final class MeetingActivity extends Activity {
    private static final int MIC_REQUEST = 501;
    private static final int EXPORT_TXT = 502;
    private static final int EXPORT_WAV = 503;
    private static final int NOTIFY_REQUEST = 504;
    private static final int EXPORT_LATENCY = 505;

    private final Handler ui = new Handler(Looper.getMainLooper());
    private MeetingState state;
    private File folder, wav;
    private String packPath, lang;
    private MeetingCaptureSession session;
    private boolean capturing, busy, screenVisible, sessionCompleted;
    private long seenRevision = -1;
    private boolean saveError;
    private volatile boolean diarizationBusy;
    private MediaPlayer player;
    private TextView status, partial, timer, micWarning, soundMeter;
    private AudioMeterView graphicalMeter;
    private final Runnable capturePoll = new Runnable() {
        @Override public void run() {
            if (!screenVisible) return;
            refreshSessionUi();
            ui.postDelayed(this, 100);
        }
    };
    private LinearLayout rows;
    private Button startStop, newSpeaker, rename, exportWav, participantCount, qualityExport;

    @Override protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        ModelStore.dir(this);
        String existing = getIntent().getStringExtra("meetingFolder");
        if (existing == null && savedInstanceState != null)
            existing = savedInstanceState.getString("activeMeetingFolder");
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
                session = MeetingCaptureService.sessionFor(folder);
                if (session != null) {
                    state = session.state;
                    packPath = session.packPath;
                    capturing = session.capturing;
                    busy = session.busy;
                } else {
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
                if (session == null) {
                    MeetingWav.repair(wav);
                    if ("RECORDING".equals(state.recordingState)
                            || "SAVING".equals(state.recordingState)) {
                        state.recordingState = "INTERRUPTED";
                        // Recover actual saved PCM duration; wall clock at the last checkpoint may be stale.
                        if (wav.length() >= 44) state.durationMs = (wav.length() - 44) * 1000L / 32000L;
                        saveState();
                    }
                }
                }
            } catch (Exception e) { toast("جلسه باز نشد: " + e.getMessage()); finish(); return; }
        } else {
            String activeFolder = MeetingCaptureService.activeFolder();
            if (activeFolder != null) {
                startActivity(new Intent(this, MeetingActivity.class).putExtra("meetingFolder", activeFolder));
                finish();
                return;
            }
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
        refreshSessionUi();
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
        startStop = AppUi.button(this, saved ?
                ("INTERRUPTED".equals(state.recordingState) ? "جلسه ناتمام" : "جلسه ذخیره شده")
                : "🎙  شروع ضبط جلسه", true);
        startStop.setEnabled(!saved);
        recording.addView(startStop);
        startStop.setOnClickListener(v -> { if (capturing) stopMeeting(); else requestStart(); });
        micWarning = AppUi.text(this, saved ? "می‌توانی متن و گویندگان را اصلاح کنی." :
                "ضبط با اعلان قابل‌مشاهده ادامه دارد؛ می‌توانی از اعلان، ضبط را پایان بدهی.",
                12, false, AppUi.MUTED);
        recording.addView(micWarning, AppUi.margins(this, 12, 0));

        LinearLayout people = AppUi.card(this);
        root.addView(people, AppUi.margins(this, 0, 14));
        people.addView(AppUi.text(this, "گویندگان جلسه", 19, true, AppUi.INK));
        people.addView(AppUi.text(this,
                "تعداد شرکت‌کنندگان برای تحلیل آفلاین بعد از ضبط است؛ انتساب نامطمئن را می‌توانی اصلاح کنی.",
                12, false, AppUi.MUTED), AppUi.margins(this, 8, 12));
        participantCount = AppUi.button(this, "تعداد شرکت‌کنندگان: " + (state.expectedSpeakers == 0 ? "نامشخص" : state.expectedSpeakers), false);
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
        newSpeaker.setOnClickListener(v -> { if (busy || diarizationBusy) return; state.newSpeaker(); render(); checkpoint(); });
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
        qualityExport = AppUi.button(this, "گزارش کیفیت (بدون متن و صدا)", false);
        downloads.addView(qualityExport, AppUi.margins(this, 6, 0));
        qualityExport.setOnClickListener(v -> export(EXPORT_LATENCY, "meeting-quality.json", "application/json"));
        refreshQualityReport();
    }

    private void requestStart() {
        if (busy || capturing || sessionCompleted) return;
        if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            requestPermissions(new String[]{Manifest.permission.RECORD_AUDIO}, MIC_REQUEST);
        } else if (android.os.Build.VERSION.SDK_INT >= 33 && checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) {
            requestPermissions(new String[]{Manifest.permission.POST_NOTIFICATIONS}, NOTIFY_REQUEST);
        } else startMeeting();
    }

    @Override public void onRequestPermissionsResult(int req, String[] permissions, int[] results) {
        super.onRequestPermissionsResult(req, permissions, results);
        if (req == MIC_REQUEST || req == NOTIFY_REQUEST) {
            if (results.length > 0 && results[0] == PackageManager.PERMISSION_GRANTED) requestStart();
            else toast(req == MIC_REQUEST ? "برای ضبط جلسه باید اجازه میکروفون بدهی."
                    : "برای ضبط قابل‌مشاهده در پس‌زمینه، اجازه اعلان لازم است.");
        }
    }

    private void startMeeting() {
        if (busy || capturing || sessionCompleted) return;
        try {
            session = MeetingCaptureService.start(this, folder, packPath, state);
            seenRevision = -1;
            refreshSessionUi();
        } catch (Exception e) {
            busy = false; capturing = false;
            status.setText("⚠️ ضبط شروع نشد: " + e.getMessage());
            toast("برای شروع، مجوز میکروفون و اعلان را بررسی کن.");
            startStop.setEnabled(true);
        }
    }

    private void stopMeeting() {
        if (session != null && session.active()) {
            session.requestStop();
            refreshSessionUi();
        }
    }

    private void refreshQualityReport() {
        if (qualityExport == null || folder == null) return;
        boolean ready = !busy && !capturing && new File(folder, "latency.json").isFile();
        qualityExport.setVisibility(ready ? View.VISIBLE : View.GONE);
        qualityExport.setEnabled(ready);
    }

    /** UI is a detachable observer. It never owns or stops the microphone. */
    private void refreshSessionUi() {
        if (folder == null || status == null) return;
        if (session == null) session = MeetingCaptureService.sessionFor(folder);
        if (session == null) { refreshQualityReport(); return; }
        MeetingCaptureSession s = session;
        MeetingState before = state;
        boolean oldCapture = capturing, oldBusy = busy;
        state = s.state;
        capturing = s.capturing;
        busy = s.busy || s.analyzing;
        timer.setText(formatTime(s.active() ? s.durationMs() : state.durationMs));
        status.setText(s.status);
        graphicalMeter.setRecording(capturing);
        if (participantCount != null) {
            participantCount.setEnabled(!capturing && !busy && !diarizationBusy);
            participantCount.setText("تعداد شرکت‌کنندگان: " + (state.expectedSpeakers == 0 ? "نامشخص" : state.expectedSpeakers));
        }
        if (capturing) {
            graphicalMeter.pushLevel(s.liveMicLevel);
            soundMeter.setText("● ضبط فعال");
            soundMeter.setTextColor(Color.rgb(194,45,55));
            startStop.setText("■ پایان و ذخیره جلسه");
            startStop.setEnabled(true);
            if (s.dropped() > 0)
                micWarning.setText("⚠️ تبدیل زنده عقب افتاده؛ پس از ضبط، صوت اصلی دوباره پردازش می‌شود.");
            else if (s.pending() >= MeetingCaptureSession.MAX_QUEUED / 2)
                micWarning.setText("در حال پردازش گفتارهای قبلی…");
            else micWarning.setText("ضبط ادامه دارد؛ از اعلان برنامه هم می‌توانی پایان بدهی.");
        } else if (s.active()) {
            micWarning.setText("INTERRUPTED".equals(state.recordingState)
                    ? "ضبط قطع شد؛ صدای ذخیره‌شده را بررسی کن." : "");
            soundMeter.setText("◌ آماده‌سازی / تکمیل متن");
            soundMeter.setTextColor(AppUi.MUTED);
            startStop.setText("در حال پردازش");
            startStop.setEnabled(false);
        } else {
            sessionCompleted = true;
            soundMeter.setText("SAVED".equals(state.recordingState) ? "✓ ضبط پایان یافت" : "⚠ وضعیت ذخیره را بررسی کن");
            soundMeter.setTextColor(AppUi.MUTED);
            startStop.setText("جلسه پایان یافت");
            startStop.setEnabled(false);
            micWarning.setText("می‌توانی گویندگان را بازبینی کنی و خروجی بگیری.");
        }
        if (seenRevision != s.revision() || before != state || oldCapture != capturing || oldBusy != busy) {
            seenRevision = s.revision();
            render();
        } else {
            synchronized (state) { partial.setText(state.partial); }
        }
        if (!s.active()) session = null;
        refreshQualityReport();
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
        synchronized (state) { partial.setText(state.partial); }
        if (newSpeaker != null) newSpeaker.setText("+ گوینده جدید (فعلی: "
                + state.speakerName(state.currentSpeaker) + ")");
    }

    private void editSegment(int index) {
        if (busy || diarizationBusy) return;
        ArrayList<String> ids = new ArrayList<>(state.speakers.keySet());
        String[] labels = new String[ids.size() + 2];
        for (int i = 0; i < ids.size(); i++) labels[i] = state.speakerName(ids.get(i));
        labels[ids.size()] = "+ گوینده جدید";
        labels[ids.size() + 1] = "▶ پخش صدای این جمله";
        new AlertDialog.Builder(this).setTitle("اصلاح گوینده این بخش")
                .setItems(labels, (dialog, which) -> {
                    if (busy || diarizationBusy) return;
                    if (which < ids.size()) state.reassign(index, ids.get(which));
                    else if (which == ids.size()) state.reassign(index, state.newSpeaker());
                    else { MeetingState.Segment s = state.segments.get(index); play(s.fromMs, s.toMs); return; }
                    render(); checkpoint();
                }).setNegativeButton("انصراف", null).show();
    }

    private void chooseCurrentSpeaker() {
        if (busy || diarizationBusy) return;
        ArrayList<String> ids = new ArrayList<>(state.speakers.keySet());
        String[] names = new String[ids.size()];
        for (int i = 0; i < ids.size(); i++) names[i] = state.speakerName(ids.get(i));
        new AlertDialog.Builder(this).setTitle("چه کسی الان صحبت می‌کند؟")
                .setItems(names, (d, idx) -> {
                    if (busy || diarizationBusy) return;
                    state.useSpeaker(ids.get(idx));
                    render(); checkpoint();
                }).setNegativeButton("انصراف", null).show();
    }

    private void selectSpeakerForRename() {
        if (busy || diarizationBusy) return;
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
                    if (busy || diarizationBusy) return;
                    state.renameSpeaker(id, edit.getText().toString());
                    render(); checkpoint();
                }).setNegativeButton("انصراف", null).show();
    }

    private void editTitle(TextView view) {
        if (busy || diarizationBusy) return;
        EditText edit = new EditText(this); edit.setSingleLine(true); edit.setText(state.title);
        new AlertDialog.Builder(this).setTitle("عنوان جلسه").setView(edit)
                .setPositiveButton("ذخیره", (d,w) -> {
                    if (busy || diarizationBusy) return;
                    if (!edit.getText().toString().trim().isEmpty()) {
                        state.title = edit.getText().toString().trim();
                        view.setText(state.title); checkpoint();
                    }
                }).setNegativeButton("انصراف", null).show();
    }

    private void play(long start, long end) {
        if (capturing || busy) { toast("برای پخش، ضبط را پایان بده."); return; }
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
        if (code == EXPORT_LATENCY && !new File(folder, "latency.json").isFile()) {
            toast("گزارش کیفیت هنوز آماده نیست."); return;
        }
        if (code != EXPORT_LATENCY) saveState();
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
            if (req == EXPORT_LATENCY) {
                try (InputStream input = new FileInputStream(new File(folder, "latency.json"))) {
                    byte[] buf = new byte[4096]; int n;
                    while ((n = input.read(buf)) != -1) out.write(buf, 0, n);
                }
            }
            if (req == EXPORT_WAV) {
                try (InputStream input = new FileInputStream(wav)) {
                    byte[] buf = new byte[65536]; int n;
                    while ((n = input.read(buf)) != -1) out.write(buf, 0, n);
                }
            }
            toast("فایل ذخیره شد.");
        } catch (Exception e) { toast("خطای خروجی: " + e.getMessage()); }
    }

    private void checkpoint() { saveState(); }

    private void saveState() {
        if (state == null || folder == null) return;
        MeetingCaptureSession live = MeetingCaptureService.sessionFor(folder);
        if (live != null) { live.checkpoint(); return; }
        // A completed replay may have replaced the state since the UI last polled.
        if (session != null) state = session.state;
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
        if (session != null && session.active()) {
            new AlertDialog.Builder(this).setTitle("جلسه فعال")
                    .setMessage("ضبط می‌تواند با اعلان قابل‌مشاهده در پس‌زمینه ادامه یابد.")
                    .setPositiveButton("پایان و ذخیره", (d,w) -> { stopMeeting(); finish(); })
                    .setNeutralButton("ادامه در پس‌زمینه", (d,w) -> moveTaskToBack(true))
                    .setNegativeButton("بازگشت به جلسه", null).show();
            return;
        }
        super.onBackPressed();
    }

    @Override protected void onSaveInstanceState(Bundle out) {
        if (folder != null && (session != null || sessionCompleted))
            out.putString("activeMeetingFolder", folder.getAbsolutePath());
        super.onSaveInstanceState(out);
    }

    @Override protected void onResume() {
        super.onResume();
        screenVisible = true;
        ui.removeCallbacks(capturePoll);
        ui.post(capturePoll);
    }

    @Override protected void onStop() {
        // UI detachment is deliberately not a recording stop.
        screenVisible = false;
        ui.removeCallbacks(capturePoll);
        stopPlaying();
        super.onStop();
    }

    @Override protected void onDestroy() {
        screenVisible = false;
        ui.removeCallbacks(capturePoll);
        stopPlaying();
        // No stale Activity checkpoint may overwrite a service-owned meeting.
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
