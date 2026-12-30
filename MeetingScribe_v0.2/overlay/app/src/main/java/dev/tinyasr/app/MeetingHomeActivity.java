package dev.tinyasr.app;

import android.app.Activity;
import android.content.Intent;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.view.View;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import java.io.File;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/** Only end-user entry point. No model selection or developer controls. */
public final class MeetingHomeActivity extends Activity {
    private static final String PERSIAN_PACK = "en-fa.tzf";
    private final ExecutorService io = Executors.newSingleThreadExecutor();
    private final Handler ui = new Handler(Looper.getMainLooper());
    private Button newMeeting;
    private TextView readiness, count;
    private boolean ready;
    private volatile boolean destroyed;

    @Override protected void onCreate(Bundle state) {
        super.onCreate(state);
        ModelStore.dir(this);
        ScrollView scroll = new ScrollView(this);
        scroll.setFillViewport(true);
        scroll.setBackgroundColor(AppUi.BG);
        LinearLayout root = AppUi.column(this);
        root.setPadding(AppUi.dp(this, 22), AppUi.dp(this, 34),
                AppUi.dp(this, 22), AppUi.dp(this, 24));
        scroll.addView(root);
        setContentView(scroll);

        TextView title = AppUi.text(this, "MeetingScribe", 31, true, AppUi.INK);
        root.addView(title);
        Button changes = AppUi.button(this, "تغییرات نسخه • " + ReleaseNotes.VERSION, false);
        root.addView(changes, AppUi.margins(this, 12, 0));
        changes.setOnClickListener(v -> new android.app.AlertDialog.Builder(this)
                .setTitle("تغییرات MeetingScribe")
                .setMessage(ReleaseNotes.TEXT)
                .setPositiveButton("متوجه شدم", null).show());
        root.addView(AppUi.text(this, "جلسه‌نگار فارسی، ساده و آفلاین", 15, false, AppUi.MUTED),
                AppUi.margins(this, 6, 25));

        LinearLayout card = AppUi.card(this);
        root.addView(card, AppUi.margins(this, 0, 15));
        card.addView(AppUi.text(this, "🎙  آماده یک جلسه تازه‌ای؟", 21, true, AppUi.INK));
        card.addView(AppUi.text(this, "صدای جلسه و متن زنده با هم ثبت می‌شوند.", 14,
                false, AppUi.MUTED), AppUi.margins(this, 9, 17));
        newMeeting = AppUi.button(this, "شروع جلسه جدید", true);
        newMeeting.setEnabled(false);
        card.addView(newMeeting, AppUi.margins(this, 0, 8));
        newMeeting.setOnClickListener(v -> openNewMeeting());
        readiness = AppUi.text(this, "در حال آماده‌سازی تشخیص فارسی…", 13, false, AppUi.MUTED);
        card.addView(readiness, AppUi.margins(this, 8, 0));

        LinearLayout archive = AppUi.card(this);
        root.addView(archive, AppUi.margins(this, 0, 12));
        archive.addView(AppUi.text(this, "جلسه‌های قبلی", 20, true, AppUi.INK));
        count = AppUi.text(this, "در حال بررسی جلسات ذخیره‌شده", 13, false, AppUi.MUTED);
        archive.addView(count, AppUi.margins(this, 8, 14));
        Button history = AppUi.button(this, "بازکردن جلسه‌های ذخیره‌شده", false);
        archive.addView(history);
        history.setOnClickListener(v -> startActivity(new Intent(this, MeetingHistoryActivity.class)));

        root.addView(AppUi.text(this, "🔒  پردازش روی همین گوشی • زبان فارسی به‌صورت خودکار",
                13, false, AppUi.MUTED), AppUi.margins(this, 22, 0));
        root.addView(AppUi.text(this, "در این نسخه، گوینده‌ها را می‌توانی دستی نام‌گذاری کنی. "
                + "در زمان ضبط فعال، اعلان برنامه برای پایان ضبط در دسترس است.",
                12, false, AppUi.MUTED), AppUi.margins(this, 12, 0));
        preparePersian();
    }

    private void preparePersian() {
        newMeeting.setEnabled(false);
        readiness.setText("در حال آماده‌سازی تشخیص فارسی…");
        io.execute(() -> {
            String error = null;
            try {
                ModelStore.installBundled(this);
                File pack = new File(ModelStore.dir(this), PERSIAN_PACK);
                if (!pack.isFile() || pack.length() == 0 || !ModelStore.hasVad(this)) {
                    error = "مدل فارسی آماده نشد. فضای خالی گوشی را بررسی کن و برنامه را دوباره باز کن.";
                }
            } catch (Exception e) {
                error = "آماده‌سازی کامل نشد. فضای ذخیره‌سازی را بررسی کن و دوباره تلاش کن.";
                android.util.Log.e("MeetingScribe", "Persian model setup", e);
            }
            final String issue = error;
            ui.post(() -> {
                if (destroyed) return;
                ready = issue == null;
                newMeeting.setEnabled(ready || MeetingCaptureService.activeFolder() != null);
                readiness.setText(ready ? "✓ آماده ضبط و تبدیل زنده فارسی" : issue);
            });
        });
    }

    private void openNewMeeting() {
        String active = MeetingCaptureService.activeFolder();
        if (active != null) {
            startActivity(new Intent(this, MeetingActivity.class).putExtra("meetingFolder", active));
            return;
        }
        if (!ready) return;
        File pack = new File(ModelStore.dir(this), PERSIAN_PACK);
        if (!pack.isFile() || !ModelStore.hasVad(this)) {
            ready = false;
            preparePersian();
            return;
        }
        Intent intent = new Intent(this, MeetingActivity.class);
        intent.putExtra("packPath", pack.getAbsolutePath());
        intent.putExtra("lang", "fa");
        startActivity(intent);
    }

    @Override protected void onResume() {
        super.onResume();
        if (newMeeting != null) {
            String active = MeetingCaptureService.activeFolder();
            newMeeting.setText(active == null ? "شروع جلسه جدید" : "ادامه جلسه فعال");
            newMeeting.setEnabled(active != null || ready);
        }
        if (count != null) {
            File[] items = new File(getFilesDir(), "meetings").listFiles(
                    f -> f.isDirectory() && (new File(f, "meeting.json").isFile()
                            || new File(f, "meeting.json.bak").isFile()
                            || new File(f, "audio.wav").length() > 44));
            int n = items == null ? 0 : items.length;
            count.setText(n == 0 ? "هنوز جلسه‌ای ثبت نشده است." : n + " جلسه در گوشی ذخیره شده است");
        }
    }

    @Override protected void onDestroy() {
        destroyed = true;
        io.shutdownNow();
        super.onDestroy();
    }
}
