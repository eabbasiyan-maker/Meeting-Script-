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
import java.util.Arrays;
import java.util.Comparator;

/** Opens saved meetings (audio, transcript, and corrected speaker assignments). */
public final class MeetingHistoryActivity extends Activity {
    @Override protected void onCreate(Bundle state) {
        super.onCreate(state);
        ScrollView scroll = new ScrollView(this);
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setPadding(24, 24, 24, 24);
        root.setLayoutDirection(View.LAYOUT_DIRECTION_RTL);
        scroll.addView(root); setContentView(scroll);
        TextView title = new TextView(this); title.setText("جلسه‌های ذخیره‌شده");
        title.setTextSize(22); root.addView(title);
        File base = new File(getFilesDir(), "meetings");
        File[] meetings = base.listFiles(f -> f.isDirectory() && new File(f, "meeting.json").isFile());
        if (meetings == null || meetings.length == 0) {
            TextView empty = new TextView(this); empty.setText("هنوز جلسه‌ای ذخیره نشده."); root.addView(empty);
            return;
        }
        Arrays.sort(meetings, Comparator.comparingLong(File::lastModified).reversed());
        for (File folder : meetings) {
            Button item = new Button(this); item.setAllCaps(false);
            item.setText(folder.getName().replace("meeting_", "جلسه ").replace('_', ' '));
            root.addView(item);
            item.setOnClickListener(v -> {
                Intent open = new Intent(this, MeetingActivity.class);
                open.putExtra("meetingFolder", folder.getAbsolutePath());
                startActivity(open);
            });
        }
    }
}
