package dev.tinyasr.app;

import android.Manifest;
import android.app.Activity;
import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.content.pm.ServiceInfo;
import android.os.Build;
import android.os.IBinder;
import java.io.File;

/** User-visible, explicitly started, single-owner microphone foreground service. */
public final class MeetingCaptureService extends Service {
    private static final int NOTIFICATION_ID = 4821;
    private static final String CHANNEL = "meeting_recording";
    private static final String ACTION_START = "dev.tinyasr.app.MEETING_START";
    private static final String ACTION_STOP = "dev.tinyasr.app.MEETING_STOP";
    private static final String EXTRA_TOKEN = "recording_token";
    private static volatile MeetingCaptureSession active;
    private MeetingCaptureSession owned;
    private boolean foreground;

    static MeetingCaptureSession sessionFor(File folder) {
        MeetingCaptureSession s = active;
        if (s == null || !s.active() || folder == null) return null;
        try { return s.folder.getCanonicalFile().equals(folder.getCanonicalFile()) ? s : null; }
        catch (Exception e) { return null; }
    }
    static String activeFolder() {
        MeetingCaptureSession s = active;
        return s != null && s.active() ? s.folder.getAbsolutePath() : null;
    }
    static boolean notificationsAvailable(Context c) {
        NotificationManager manager = (NotificationManager)c.getSystemService(Context.NOTIFICATION_SERVICE);
        return manager != null && (Build.VERSION.SDK_INT < 24 || manager.areNotificationsEnabled());
    }

    // Only called from a visible Activity after an explicit user's start action.
    static synchronized MeetingCaptureSession start(Activity caller, File folder, String packPath, MeetingState state) throws Exception {
        if (activeFolder() != null) throw new IllegalStateException("جلسه دیگری در حال ضبط است.");
        if (caller.checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED)
            throw new SecurityException("مجوز میکروفون لازم است.");
        if (!notificationsAvailable(caller)) throw new SecurityException("برای ضبط با صفحه قفل‌شده، اعلان برنامه را فعال کن.");
        File canonical = folder.getCanonicalFile();
        File root = new File(caller.getFilesDir(), "meetings").getCanonicalFile();
        if (!root.equals(canonical.getParentFile()) || !canonical.isDirectory())
            throw new SecurityException("مسیر جلسه معتبر نیست.");
        MeetingCaptureSession s = new MeetingCaptureSession(caller, canonical, packPath, state);
        active = s;
        Intent i = new Intent(caller, MeetingCaptureService.class).setAction(ACTION_START).putExtra(EXTRA_TOKEN,s.token);
        try {
            if (Build.VERSION.SDK_INT >= 26) caller.startForegroundService(i);
            else caller.startService(i);
            return s;
        } catch (RuntimeException e) {
            active = null; s.abort(); throw e;
        }
    }
    static synchronized void clear(MeetingCaptureSession s) { if (active == s) active = null; }

    @Override public int onStartCommand(Intent intent,int flags,int startId) {
        MeetingCaptureSession s = active;
        if (intent == null || s == null || !s.active() || !s.token.equals(intent.getStringExtra(EXTRA_TOKEN))) {
            // A stopped/killed session cannot be restarted by a stale notification.
            if (owned == null) stopSelf(startId);
            return START_NOT_STICKY;
        }
        if (ACTION_STOP.equals(intent.getAction())) {
            s.requestStop();
            return START_NOT_STICKY;
        }
        if (!ACTION_START.equals(intent.getAction()) || owned != null) return START_NOT_STICKY;
        owned = s;
        try {
            if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED
                    || !notificationsAvailable(this))
                throw new SecurityException("Microphone or notification permission unavailable");
            Notification notification = notification(s);
            if (Build.VERSION.SDK_INT >= 30)
                startForeground(NOTIFICATION_ID, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE);
            else startForeground(NOTIFICATION_ID,notification);
            foreground = true;
            s.start(() -> finishService(s), () -> refreshNotification(s));
        } catch (RuntimeException e) {
            s.abort();
            finishService(s);
        }
        return START_NOT_STICKY;
    }
    private Notification notification(MeetingCaptureSession s) {
        NotificationManager nm = (NotificationManager)getSystemService(NOTIFICATION_SERVICE);
        if (Build.VERSION.SDK_INT >= 26) {
            NotificationChannel c = new NotificationChannel(CHANNEL, "ضبط جلسه", NotificationManager.IMPORTANCE_LOW);
            c.setDescription("نمایش ضبط فعال و امکان پایان ضبط");
            nm.createNotificationChannel(c);
            if (nm.getNotificationChannel(CHANNEL).getImportance() == NotificationManager.IMPORTANCE_NONE)
                throw new SecurityException("Recording notification channel disabled");
        }
        Intent open = new Intent(this, MeetingActivity.class)
                .putExtra("meetingFolder",s.folder.getAbsolutePath()).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
        Intent stop = new Intent(this, MeetingCaptureService.class).setAction(ACTION_STOP).putExtra(EXTRA_TOKEN,s.token);
        int flags = PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE;
        PendingIntent show = PendingIntent.getActivity(this,s.token.hashCode(),open,flags);
        PendingIntent end = PendingIntent.getService(this,s.token.hashCode()+1,stop,flags);
        Notification.Builder b = Build.VERSION.SDK_INT >=26 ? new Notification.Builder(this,CHANNEL) : new Notification.Builder(this);
        b.setSmallIcon(android.R.drawable.ic_btn_speak_now).setContentTitle("MeetingScribe • جلسه فعال")
                .setContentText(s.status).setContentIntent(show).setOngoing(true).setOnlyAlertOnce(true);
        if (s.capturing || s.lifecycle.phase() == MeetingCaptureLifecycle.Phase.STARTING)
            b.addAction(new Notification.Action.Builder(android.R.drawable.ic_media_pause,"پایان و ذخیره",end).build());
        return b.build();
    }
    private void refreshNotification(MeetingCaptureSession s) {
        if (foreground && owned == s && s.active()) {
            try { ((NotificationManager)getSystemService(NOTIFICATION_SERVICE)).notify(NOTIFICATION_ID,notification(s)); }
            catch (RuntimeException e) { s.requestStop(); }
        }
    }
    private void finishService(MeetingCaptureSession s) {
        clear(s);
        if (owned == s) owned = null;
        if (foreground) { stopForeground(true); foreground = false; }
        stopSelf();
    }
    @Override public void onTaskRemoved(Intent rootIntent) {
        // User explicitly removed the app task. The ongoing notification still
        // shows SAVING until we safely finalize; never resume without user action.
        if (owned != null) owned.requestStop();
        super.onTaskRemoved(rootIntent);
    }
    @Override public void onDestroy() {
        MeetingCaptureSession s=owned;
        owned=null;
        if (s != null && s.active()) { s.abort(); clear(s); }
        if (foreground) { stopForeground(true); foreground=false; }
        super.onDestroy();
    }
    @Override public IBinder onBind(Intent intent) { return null; }
}
