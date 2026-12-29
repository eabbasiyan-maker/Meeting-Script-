"""Offline sanity tests for the patch anchors and source content."""
from pathlib import Path
import sys
import unittest
sys.path.insert(0, str(Path(__file__).resolve().parents[1]))
from apply_to_tinyasr import replace_once

class PatchTests(unittest.TestCase):
    def test_once(self):
        self.assertEqual(replace_once("a b", "a", "x", "f"), "x b")
    def test_idempotent(self):
        self.assertEqual(replace_once("a x", "a", "x", "f"), "a x")
    def test_fail_unsafe_upstream_change(self):
        with self.assertRaises(RuntimeError): replace_once("no anchor", "MISSING", "x", "f")
    def test_source_contracts(self):
        base = Path(__file__).resolve().parents[1] / "overlay/app/src/main/java/dev/tinyasr/app"
        a = (base / "MeetingActivity.java").read_text()
        assert "writer.append(pcm, length)" in a
        assert "nativeSessionPush" in a
        assert "state.renameSpeaker" in a
        assert "new MeetingHistoryActivity" not in a
        assert "android.permission.INTERNET" not in a

if __name__ == '__main__': unittest.main()
