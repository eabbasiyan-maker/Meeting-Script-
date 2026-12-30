"""Local host test for monotonic ASR utterance delay estimate (not device QA)."""
from pathlib import Path
import shutil, subprocess, tempfile, unittest
ROOT=Path(__file__).resolve().parents[1]
JAVA=ROOT/"overlay/app/src/main/java/dev/tinyasr/app"
class LatencyTest(unittest.TestCase):
    @unittest.skipUnless(shutil.which("javac") and shutil.which("java"),"JDK required")
    def test_utterance_estimate_is_honest(self):
        with tempfile.TemporaryDirectory() as tmp:
            subprocess.run(["javac","-d",tmp,str(JAVA/"MeetingLatency.java"),str(ROOT/"tests/java/dev/tinyasr/app/MeetingLatencyTest.java")],check=True)
            subprocess.run(["java","-cp",tmp,"dev.tinyasr.app.MeetingLatencyTest"],check=True)
    def test_live_only_wired_and_report_persisted(self):
        source=(JAVA/"MeetingCaptureSession.java").read_text()
        self.assertIn("latency.capture(",source)
        self.assertIn("latency.markGap()",source)
        self.assertIn("latency.endUtterance(",source)
        self.assertIn("latency.toJson()",source)
        self.assertIn("if (capturing)",source)
    def test_quality_export_is_optional_and_contains_no_transcript_or_audio(self):
        source=(JAVA/"MeetingActivity.java").read_text()
        self.assertIn("EXPORT_LATENCY",source)
        self.assertIn("گزارش کیفیت (بدون متن و صدا)",source)
        self.assertIn('new File(folder, "latency.json")',source)
        self.assertIn("if (req == EXPORT_LATENCY)",source)
        self.assertIn("if (code != EXPORT_LATENCY) saveState()",source)
