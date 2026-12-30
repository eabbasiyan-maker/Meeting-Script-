package dev.tinyasr.app;

import android.app.Activity;
import android.content.Intent;
import android.os.Bundle;
import android.view.View;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import java.io.File;
import java.text.SimpleDateFormat;
import java.util.Arrays;
import java.util.Comparator;
import java.util.Date;
import java.util.Locale;

/** Shows human-readable meeting titles and recovery states, not file-system IDs. */
public final class MeetingHistoryActivity extends Activity {
    @Override protected void onCreate(Bundle state) {
        super.onCreate(state);
        ScrollView scroll = new ScrollView(this);
        scroll.setBackgroundColor(AppUi.BG);
        LinearLayout root = AppUi.column(this);
        root.setPadding(AppUi.dp(this, 19), AppUi.dp(this, 26),
                AppUi.dp(this, 19), AppUi.dp(this, 26));
        scroll.addView(root);
        setContentView(scroll);
        root.addView(AppUi.text(this, "جلسه‌های قبلی", 27, true, AppUi.INK));
        root.addView(AppUi.text(this, "صوت و متن روی همین گوشی نگهداری می‌شوند.",
                14, false, AppUi.MUTED), AppUi.margins(this, 8, 22));
        File base = new File(getFilesDir(), "meetings");
        File[] meetings = base.listFiles(f -> f.isDirectory() && (
                new File(f, "meeting.json").isFile() ||
                new File(f, "meeting.json.bak").isFile() ||
                new File(f, "audio.wav").length() > 44));
        if (meetings == null || meetings.length == 0) {
            LinearLayout empty = AppUi.card(this);
            root.addView(empty);
            empty.addView(AppUi.text(this, "هنوز جلسه‌ای ضبط نکرده‌ای.", 17, true, AppUi.INK));
            empty.addView(AppUi.text(this, "از صفحه اصلی یک جلسه جدید شروع کن.",
                    13, false, AppUi.MUTED), AppUi.margins(this, 9, 0));
            return;
        }
        Arrays.sort(meetings, Comparator.comparingLong(File::lastModified).reversed());
        for (File folder : meetings) {
            LinearLayout item = AppUi.card(this);
            root.addView(item, AppUi.margins(this, 0, 12));
            try {
                MeetingCaptureSession live = MeetingCaptureService.sessionFor(folder);
                MeetingState meeting = live != null ? live.state : MeetingStorage.read(folder);
                String title = meeting.title == null || meeting.title.trim().isEmpty()
                        ? "جلسه بدون عنوان" : meeting.title;
                item.addView(AppUi.text(this, title, 17, true, AppUi.INK));
                boolean incomplete = !"SAVED".equals(meeting.recordingState);
                String label = PersianDates.display(meeting.startedAt) + "  •  "
                        + meeting.segments.size() + " بخش متن";
                if (live != null) label += "  •  جلسه فعال";
                else if (incomplete) label += "  •  نیازمند بررسی";
                item.addView(AppUi.text(this, label, 12, false,
                        incomplete ? AppUi.RED : AppUi.MUTED), AppUi.margins(this, 8, 0));
            } catch (Exception ignored) {
                item.addView(AppUi.text(this, "⚠️ جلسه نیازمند بازیابی", 17, true, AppUi.RED));
                item.addView(AppUi.text(this, "اگر صوت موجود باشد، هنگام بازکردن تعمیر می‌شود.",
                        12, false, AppUi.MUTED), AppUi.margins(this, 6, 0));
            }
            Button open = AppUi.button(this, "بازکردن جلسه", false);
            item.addView(open, AppUi.margins(this, 13, 0));
            open.setOnClickListener(v -> {
                Intent intent = new Intent(this, MeetingActivity.class);
                intent.putExtra("meetingFolder", folder.getAbsolutePath());
                startActivity(intent);
            });
        }
    }
}
