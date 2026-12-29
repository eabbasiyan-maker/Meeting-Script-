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
    private volatile int droppedAsrChunks;
    private MediaPlayer player;
    private TextView status, partial;
    private LinearLayout rows;
    private Button startStop, newSpeaker, rename, exportWav;

    @Override protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        ModelStore.dir(this);
        String existing = getIntent().getStringExtra("meetingFolder");
        packPath = getIntent().getStringExtra("packPath");
        lang = getIntent().getStringExtra("lang");
        if (lang == null || lang.trim().isEmpty()) lang = "fa";
        if (existing != null) {
            try {
                folder = new File(existing);
                if (!folder.getCanonicalPath().startsWith(
                        new File(getFilesDir(), "meetings").getCanonicalPath() + File.separator))
                    throw new IllegalArgumentException("invalid meeting path");
                wav = new File(folder, "audio.wav");
                state = MeetingState.read(new JSONObject(readString(new File(folder, "meeting.json"))));
                MeetingWav.repair(wav);
            } catch (Exception e) { toast("جلسه باز نشد: " + e.getMessage()); finish(); return; }
        } else {
            if (packPath == null || !new File(packPath).isFile() || !ModelStore.hasVad(this)) {
                toast("اول مدل فارسی و VAD را از صفحه اصلی انتخاب کن."); finish(); return;
            }
            String id = new SimpleDateFormat("yyyyMMdd_HHmmss_SSS", Locale.US).format(new Date());
            folder = new File(new File(getFilesDir(), "meetings"), "meeting_" + id);
            if (!folder.mkdirs()) { toast("ساخت پوشه جلسه ممکن نیست."); finish(); return; }
            wav = new File(folder, "audio.wav");
            state = new MeetingState();
            state.title = "جلسه " + new SimpleDateFormat("yyyy/MM/dd HH:mm", Locale.US).format(new Date());
            saveState();
        }
        buildUi(existing != null);
        render();
    }

    private void buildUi(boolean saved) {
        ScrollView scroll = new ScrollView(this);
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setPadding(dp(16), dp(18), dp(16), dp(24));
        root.setLayoutDirection(View.LAYOUT_DIRECTION_RTL);
        scroll.addView(root);
        setContentView(scroll);

        TextView title = text(state.title, 21, true);
        root.addView(title);
        title.setOnClickListener(v -> editTitle(title));
        root.addView(text("متن زنده فارسی • ضبط صوت اصلی • نام‌گذاری دستی گویندگان", 12, false));

        status = text(saved ? "جلسه ذخیره‌شده" : "آماده ضبط جلسه", 13, false);
        space(root, 12); root.addView(status);

        startStop = button(saved ? "جلسه ذخیره شده" : "🎙 شروع ضبط جلسه");
        startStop.setEnabled(!saved);
        root.addView(startStop);
        startStop.setOnClickListener(v -> {
            if (capturing) stopMeeting(); else requestStart();
        });

        LinearLayout tools = new LinearLayout(this);
        tools.setOrientation(LinearLayout.HORIZONTAL);
        root.addView(tools);
        newSpeaker = button("+ گوینده جدید");
        rename = button("نام‌گذاری گوینده");
        tools.addView(newSpeaker, new LinearLayout.LayoutParams(0, -2, 1));
        tools.addView(rename, new LinearLayout.LayoutParams(0, -2, 1));
        newSpeaker.setOnClickListener(v -> {
            state.newSpeaker(); render(); checkpoint();
        });
        rename.setOnClickListener(v -> selectSpeakerForRename());

        root.addView(text("برای تغییر گویندهٔ یک جمله، روی همان جمله لمس کن.", 12, false));
        root.addView(text("⚠️ تفکیک خودکار صداها هنوز فعال نیست؛ نام‌گذاری و اصلاح دستی فعال است.", 12, false));
        space(root, 12);
        root.addView(text("متن جلسه", 18, true));
        rows = new LinearLayout(this);
        rows.setOrientation(LinearLayout.VERTICAL);
        root.addView(rows);
        partial = text("", 15, false); partial.setTextColor(Color.rgb(36, 129, 162));
        root.addView(partial);
        space(root, 16);
        Button export = button("خروجی متن TXT");
        exportWav = button("خروجی صدای WAV");
        root.addView(export); root.addView(exportWav);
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
        status.setText("در حال بارگذاری مدل فارسی...");
        try {
            synchronized (audioLock) { writer = new MeetingWav(wav); }
        } catch (Exception e) { busy = false; toast("خطای ضبط: " + e.getMessage()); return; }
        Engine.get().submit(packPath, h -> {
            TinyAsr.nativePinFast();
            String requested = lang.equals("auto") ? null : lang;
            String supported = android.text.TextUtils.join(",", h.langs());
            asrSession = TinyAsr.nativeSessionNew(h.models(), supported, requested, 0);
            if (asrSession == 0) throw new IllegalStateException("مدل زبان انتخاب‌شده را نپذیرفت.");
        }, error -> ui.post(() -> {
            if (isFinishing()) return;
            busy = false;
            if (error != null) {
                closeWriter();
                status.setText("مدل بارگذاری نشد");
                toast(error);
                return;
            }
            try {
                capturing = true;
                recordingStarted = SystemClock.elapsedRealtime();
                mic.start(this::onMicChunk);
                getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
                status.setText("🔴 در حال ضبط و تبدیل زنده به متن");
                startStop.setText("■ پایان جلسه و ذخیره");
            } catch (Exception e) {
                capturing = false;
                closeWriter();
                finishAsr();
                toast("میکروفون در دسترس نیست: " + e.getMessage());
            }
        }));
    }

    private void onMicChunk(byte[] pcm, int length, float level) {
        if (!capturing) return;
        try {
            // Must persist ORIGINAL audio before inference or dropping ASR chunks.
            synchronized (audioLock) { if (writer != null) writer.append(pcm, length); }
        } catch (Exception e) {
            ui.post(() -> { toast("ذخیره صوت متوقف شد: " + e.getMessage()); stopMeeting(); });
            return;
        }
        if (asrSession == 0) return;
        if (queued.get() >= MAX_QUEUED) {
            droppedAsrChunks++;
            return;
        }
        queued.incrementAndGet();
        float[] samples = Engine.pcm16ToFloat(pcm, length);
        final long id = asrSession;
        Engine.get().submit(packPath, h -> {
            try {
                if (id != 0 && id == asrSession) {
                    String events = TinyAsr.nativeSessionPush(id, samples, samples.length);
                    acceptEvents(events);
                }
            } finally { queued.decrementAndGet(); }
        }, error -> {
            if (error != null) android.util.Log.e("MeetingScribe", "ASR chunk: " + error);
        });
    }

    private void acceptEvents(String events) {
        try {
            long ms = Math.max(0, SystemClock.elapsedRealtime() - recordingStarted);
            boolean changed = state.consume(events, ms);
            if (changed) ui.post(this::scheduleRepaint);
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
        }, 250);
    }

    private void stopMeeting() {
        if (!capturing || busy) return;
        busy = true;
        capturing = false;
        status.setText("در حال نهایی‌سازی متن و صوت...");
        mic.stop();
        closeWriter();
        getWindow().clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        finishAsr();
    }

    private void finishAsr() {
        final long id = asrSession;
        if (id == 0) {
            busy = false; saveState(); render(); return;
        }
        Engine.get().submit(packPath, h -> {
            try { acceptEvents(TinyAsr.nativeSessionFinish(id)); }
            finally { TinyAsr.nativeSessionFree(id); asrSession = 0; }
        }, error -> ui.post(() -> {
            busy = false;
            startStop.setText("جلسه ذخیره شد");
            startStop.setEnabled(false);
            if (error != null) toast("اشکال در نهایی‌سازی متن: " + error);
            status.setText(droppedAsrChunks > 0
                    ? "⚠️ جلسه ذخیره شد؛ مدل در " + droppedAsrChunks + " بخش عقب افتاد و زمان‌بندی برخی جمله‌ها ممکن است دقیق نباشد."
                    : "✅ جلسه ذخیره شد؛ برای اصلاح گویندگان، روی متن بزن.");
            state.partial = "";
            saveState(); render();
        }));
    }

    private void closeWriter() {
        synchronized (audioLock) {
            if (writer != null) {
                try { writer.close(); } catch (Exception e) { toast("ذخیره WAV: " + e.getMessage()); }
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
            t.setBackgroundColor(i % 2 == 0 ? Color.rgb(239, 245, 249) : Color.rgb(248, 249, 250));
            t.setTextColor(Color.rgb(30, 38, 45));
            rows.addView(t);
            t.setOnClickListener(v -> editSegment(index));
            t.setOnLongClickListener(v -> { play(s.fromMs, s.toMs); return true; });
        }
        if (list.isEmpty()) rows.addView(text("هنوز متنی ثبت نشده است.", 14, false));
        partial.setText(state.partial);
        if (newSpeaker != null) newSpeaker.setText("+ گوینده جدید (فعلی: " + state.speakerName(state.currentSpeaker) + ")");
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
            File temp = new File(folder, "meeting.json.tmp");
            writeString(temp, state.snapshot().toString(2));
            File target = new File(folder, "meeting.json");
            if (!temp.renameTo(target)) {
                if (!target.delete() || !temp.renameTo(target))
                    throw new Exception("Cannot atomically save meeting");
            }
            writeString(new File(folder, "meeting.txt"), state.plainText());
        } catch (Exception e) { android.util.Log.e("MeetingScribe", "Checkpoint", e); }
    }

    private static String readString(File file) throws Exception {
        try (FileInputStream in = new FileInputStream(file)) {
            byte[] b = new byte[(int) Math.min(file.length(), 8_000_000)];
            int off = 0, n;
            while (off < b.length && (n = in.read(b, off, b.length-off)) > 0) off += n;
            return new String(b, 0, off, StandardCharsets.UTF_8);
        }
    }
    private static void writeString(File file, String text) throws Exception {
        try (FileOutputStream out = new FileOutputStream(file)) {
            out.write(text.getBytes(StandardCharsets.UTF_8)); out.getFD().sync();
        }
    }

    @Override public void onBackPressed() {
        if (capturing || busy) {
            new AlertDialog.Builder(this).setTitle("جلسه در حال ضبط است")
                    .setMessage("با خروج، ضبط پایان می‌یابد و فایل ذخیره می‌شود.")
                    .setPositiveButton("پایان ضبط", (d, w) -> stopMeeting())
                    .setNegativeButton("ادامه ضبط", null).show();
            return;
        }
        super.onBackPressed();
    }

    @Override protected void onDestroy() {
        if (capturing) stopMeeting();
        stopPlaying(); saveState();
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
