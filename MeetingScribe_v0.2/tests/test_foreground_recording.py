"""Host/source checks; actual Android microphone/notification needs device QA."""
from pathlib import Path
import unittest, re
ROOT=Path(__file__).resolve().parents[1]
JAVA=ROOT/"overlay/app/src/main/java/dev/tinyasr/app"
class ForegroundOwnershipTest(unittest.TestCase):
    def test_screen_stop_does_not_stop_mic_or_repair_active_file(self):
        activity=(JAVA/"MeetingActivity.java").read_text()
        onstop=activity[activity.index("    @Override protected void onStop()"):activity.index("    @Override protected void onDestroy()")]
        self.assertNotIn("stopMeeting()",onstop,"Activity onStop currently ends recording when screen locks")
        ondestroy=activity[activity.index("    @Override protected void onDestroy()"):activity.index("    private TextView text(")]
        self.assertNotIn("stopMeeting()",ondestroy)
        self.assertIn("MeetingCaptureService.sessionFor(folder)",activity)
        self.assertIn("if (session == null)",activity)
    def test_foreground_explicit_start_type_and_stop(self):
        service=(JAVA/"MeetingCaptureService.java").read_text()
        patch=(ROOT/"apply_to_tinyasr.py").read_text()
        self.assertIn("android.permission.FOREGROUND_SERVICE_MICROPHONE",patch)
        self.assertIn('android:foregroundServiceType="microphone"',patch)
        self.assertIn('android:exported="false"',patch)
        self.assertIn("START_NOT_STICKY",service)
        self.assertIn("FOREGROUND_SERVICE_TYPE_MICROPHONE",service)
        self.assertIn("startForegroundService",service)
        self.assertIn("ACTION_STOP",service)
        self.assertIn("RECORD_AUDIO",service)
        self.assertIn("setOngoing(true)",service)
        self.assertNotIn("BOOT_COMPLETED",service)

import shutil, subprocess, tempfile
class LifecycleHostTest(unittest.TestCase):
    @unittest.skipUnless(shutil.which("javac") and shutil.which("java"),"JDK required")
    def test_stop_before_engine_ready_and_idempotence(self):
        source=JAVA/"MeetingCaptureLifecycle.java"
        with tempfile.TemporaryDirectory() as tmp:
            p=Path(tmp)/"LifecycleTest.java"
            p.write_text("""package dev.tinyasr.app;
public class LifecycleTest {
 static void check(boolean ok,String msg){if(!ok)throw new AssertionError(msg);}
 public static void main(String[] args){
  MeetingCaptureLifecycle a=new MeetingCaptureLifecycle();
  check(a.requestStop()==MeetingCaptureLifecycle.Stop.WAIT_START,"cancel during async engine start");
  check(!a.beginRecording(),"cancel during start must not open mic");
  check(a.requestStop()==MeetingCaptureLifecycle.Stop.NONE,"duplicate stop idempotent");
  check(a.finish()&&!a.finish(),"finish only once");
  MeetingCaptureLifecycle b=new MeetingCaptureLifecycle();
  check(b.beginRecording(),"begin recording");
  // Activity detachment has no transition or ownership in this class.
  check(b.phase()==MeetingCaptureLifecycle.Phase.RECORDING,"still active after UI gone");
  check(!b.beginRecording(),"double start blocked");
  check(b.requestStop()==MeetingCaptureLifecycle.Stop.STOP_MIC,"explicit stop");
  check(!b.beginRecording()&&b.requestStop()==MeetingCaptureLifecycle.Stop.NONE,"cannot restart on stale callback");
  check(b.finish(),"done");
  System.out.println("PASS cancel during start, duplicate start/stop and detached UI lifecycle");
 }
}""")
            subprocess.run(["javac","-encoding","UTF-8","-d",tmp,str(source),str(p)],check=True)
            subprocess.run(["java","-cp",tmp,"dev.tinyasr.app.LifecycleTest"],check=True)
