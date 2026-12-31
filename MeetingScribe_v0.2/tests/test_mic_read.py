"""Compile the real capture loop, session, lifecycle and WAV against host doubles."""
from pathlib import Path
import subprocess
import tempfile
import unittest

TESTS = Path(__file__).resolve().parent
JAVA = TESTS.parent / "overlay/app/src/main/java/dev/tinyasr/app"
STUBS = {
    "android.annotation.SuppressLint": "@interface SuppressLint {String value();}",
    "android.media.AudioFormat": "class AudioFormat {public static int CHANNEL_IN_MONO, ENCODING_PCM_16BIT;}",
    "android.media.MediaRecorder": "class MediaRecorder {public static class AudioSource {public static int VOICE_RECOGNITION;}}",
    "android.content.Context": "class Context {public Context getApplicationContext(){return this;}}",
    "android.os.Process": "class Process {public static int THREAD_PRIORITY_URGENT_AUDIO; public static void setThreadPriority(int p){}}",
    "android.os.Looper": "class Looper {public static Looper getMainLooper(){return null;}}",
    "android.os.SystemClock": """class SystemClock {
        public static long delay;
        public static long elapsedRealtime(){return delay;}
        public static void sleep(long ms){delay += ms;}
    }""",
    "android.os.Handler": """class Handler {
        public static final java.util.concurrent.BlockingQueue<Runnable> queue =
            new java.util.concurrent.LinkedBlockingQueue<>();
        public Handler(Looper l){}
        public void post(Runnable r){queue.add(r);}
        public void removeCallbacks(Runnable r){queue.remove(r);}
        public void postDelayed(Runnable r,long ms){}
    }""",
    "android.util.Log": "class Log {public static void w(Object... a){} public static void e(Object... a){}}",
    "android.util.AtomicFile": """class AtomicFile {
        public AtomicFile(java.io.File f){}
        public java.io.FileOutputStream startWrite() throws java.io.IOException {return new java.io.FileOutputStream("quality");}
        public void finishWrite(java.io.FileOutputStream f) throws java.io.IOException {f.close();}
        public void failWrite(java.io.FileOutputStream f){}
    }""",
    "android.text.TextUtils": "class TextUtils {public static String join(Object... a){return \"fa\";}}",
    "org.json.JSONArray": "class JSONArray {public JSONArray(String s){} public int length(){return 0;} public JSONObject optJSONObject(int i){return null;}}",
    "org.json.JSONObject": """class JSONObject {
        public String optString(String s){return "";}
        public JSONArray optJSONArray(String s){return null;}
        public double optDouble(String s,double d){return d;}
    }""",
}


class MicReadTest(unittest.TestCase):
    @classmethod
    def setUpClass(cls):
        tmp = tempfile.TemporaryDirectory()
        cls.addClassCleanup(tmp.cleanup)
        cls.root = Path(tmp.name)
        for name, body in STUBS.items():
            package, simple = name.rsplit(".", 1)
            (cls.root / (simple + ".java")).write_text(f"package {package}; public {body}")
        sources = ["MicCapture", "MeetingCaptureSession", "MeetingCaptureLifecycle",
                   "MeetingWav", "MeetingLatency"]
        subprocess.run(["javac", "-encoding", "UTF-8", "-d", cls.root,
                        *cls.root.glob("*.java"), *(TESTS / "mic").glob("*.java"),
                        *(JAVA / (name + ".java") for name in sources)], check=True)

    def run_case(self, *args):
        subprocess.run(["java", "-cp", self.root, "dev.tinyasr.app.MicSessionTest", *args],
                       cwd=self.root, check=True, timeout=6)

    def test_dead_object(self):
        self.run_case("-6")

    def test_invalid_operation(self):
        self.run_case("-3")

    def test_failure_before_main_stop(self):
        self.run_case("-6", "race")

    def test_stop_during_read(self):
        self.run_case("2")

    def test_zero_then_valid(self):
        self.run_case("1")

    def test_persistent_zero(self):
        self.run_case("0")


class InterruptedUiTest(unittest.TestCase):
    def test_no_stale_recording_hint_while_finishing(self):
        source = (JAVA / "MeetingActivity.java").read_text()
        processing = source.split("} else if (s.active()) {", 1)[1].split("} else {", 1)[0]
        self.assertIn("micWarning.setText(", processing)
        self.assertNotIn("ضبط ادامه دارد", processing)
        self.assertIn('"INTERRUPTED".equals(state.recordingState)', processing)
