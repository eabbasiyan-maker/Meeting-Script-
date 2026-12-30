"""Independent host WAV storage checks; does not assert Android microphone behavior."""
from pathlib import Path
import shutil
import subprocess
import tempfile
import unittest

ROOT = Path(__file__).resolve().parents[1]
JAVA = ROOT / "overlay/app/src/main/java/dev/tinyasr/app"

class WavRecoveryTest(unittest.TestCase):
    @unittest.skipUnless(shutil.which("javac") and shutil.which("java"), "JDK required")
    def test_complete_pcm_survives_15_minutes_and_interrupted_final_sample(self):
        with tempfile.TemporaryDirectory() as tmp:
            subprocess.run(["javac", "-encoding", "UTF-8", "-d", tmp,
                            str(JAVA / "MeetingWav.java"),
                            str(ROOT / "tests/java/dev/tinyasr/app/MeetingWavRC7Test.java")], check=True)
            subprocess.run(["java", "-cp", tmp, "dev.tinyasr.app.MeetingWavRC7Test"], check=True)

if __name__ == "__main__":
    unittest.main()
