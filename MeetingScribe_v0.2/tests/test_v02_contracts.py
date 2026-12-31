"""Deterministic source contract tests. Android behavior additionally needs a device test."""
from pathlib import Path
import unittest
from apply_to_tinyasr import replace_once

ROOT = Path(__file__).resolve().parents[1]
JAVA = ROOT / "overlay/app/src/main/java/dev/tinyasr/app"

class ContractTests(unittest.TestCase):
    def test_patch_anchor_validation(self):
        self.assertEqual(replace_once("abc", "a", "x", "test"), "xbc")
        with self.assertRaises(RuntimeError):
            replace_once("xxx", "absent", "present", "test")

    def test_persian_is_fixed(self):
        home = (JAVA / "MeetingHomeActivity.java").read_text()
        activity = (JAVA / "MeetingActivity.java").read_text() + "\n" + (JAVA / "MeetingCaptureSession.java").read_text()
        self.assertIn('PERSIAN_PACK = "en-fa.tzf"', home)
        self.assertIn('intent.putExtra("lang", "fa")', home)
        self.assertIn('lang = "fa";', activity)
        self.assertNotIn('android.permission.INTERNET', home)

    def test_only_enduser_home(self):
        script = (ROOT / "apply_to_tinyasr.py").read_text()
        self.assertIn('android:name=".MeetingHomeActivity"', script)
        self.assertIn('android:name=".MainActivity" android:exported="false"', script)
        home = (JAVA / "MeetingHomeActivity.java").read_text()
        self.assertNotIn('Spinner', home)
        self.assertNotIn('importModels(', home)

    def test_audio_and_transcript_same_recording(self):
        activity = (JAVA / "MeetingActivity.java").read_text() + "\n" + (JAVA / "MeetingCaptureSession.java").read_text()
        self.assertIn('writer.append(pcm, length)', activity)
        self.assertIn('TinyAsr.nativeSessionPush', activity)
        self.assertIn('mic.start(this::onMicChunk, () -> {', activity)
        self.assertIn('MeetingStorage.write(folder, state)', activity)
        self.assertIn('mic.stop()', activity)

    def test_crash_recovery_and_manual_speakers(self):
        activity = (JAVA / "MeetingActivity.java").read_text() + "\n" + (JAVA / "MeetingCaptureSession.java").read_text()
        storage = (JAVA / "MeetingStorage.java").read_text()
        model = (JAVA / "MeetingState.java").read_text()
        self.assertIn('new AtomicFile(', storage)
        self.assertIn('atomic.failWrite(', storage)
        self.assertIn('MeetingWav.repair(wav)', activity)
        self.assertIn('"INTERRUPTED"', activity)
        self.assertIn('ui.postDelayed(this, 5000)', activity)
        self.assertIn('state.reassign(', activity)
        self.assertIn('state.renameSpeaker(', activity)
        self.assertIn('state.useSpeaker(', activity)
        self.assertIn('root.put("recordingState"', model)
        self.assertIn('root.put("durationMs"', model)

    def test_rc2_diarization_and_audio_meter(self):
        activity = (JAVA / "MeetingActivity.java").read_text() + "\n" + (JAVA / "MeetingCaptureSession.java").read_text()
        diarizer = (JAVA / "OfflineDiarizer.java").read_text()
        state = (JAVA / "MeetingState.java").read_text()
        workflow = (ROOT.parent / ".github/workflows/build-v02.yml").read_text()
        self.assertIn("OfflineDiarizer.analyze(app, wav, count)", activity)
        self.assertIn("state.applySpeakerTurns(turns)", activity)
        self.assertIn("liveMicLevel =", activity)
        self.assertIn("graphicalMeter.pushLevel(s.liveMicLevel)", activity)
        self.assertIn("PersianDates.display(state.startedAt)", activity)
        self.assertIn("droppedAsrChunks.get() > 0", activity)
        self.assertIn("expectedSpeakers", state)
        self.assertIn("diarizationState", state)
        self.assertIn("sampleRate()", diarizer)
        self.assertIn("assets/diarization/segmentation.onnx", workflow)
        self.assertIn("sherpa-onnx-2.0.4.aar", workflow)

    def test_rc4_replay_recovers_dropped_live_audio(self):
        activity = (JAVA / "MeetingActivity.java").read_text() + "\n" + (JAVA / "MeetingCaptureSession.java").read_text()
        state = (JAVA / "MeetingState.java").read_text()
        notes = (JAVA / "ReleaseNotes.java").read_text()
        self.assertIn("droppedAsrChunks.get() > 0", activity)
        self.assertIn("replayAudioForCompleteTranscript()", activity)
        self.assertIn("new FileInputStream(wav)", activity)
        self.assertIn("Engine.pcm16ToFloat(pcm, filled)", activity)
        self.assertIn("TinyAsr.nativeSessionFinish(replaySession)", activity)
        self.assertIn("MeetingState.read(state.snapshot())", activity)
        self.assertIn("rebuilt.clearTranscriptForReplay()", activity)
        self.assertIn("state = rebuilt", activity)
        self.assertIn("clearTranscriptForReplay()", state)
        self.assertIn("0.2 RC7", notes)
        self.assertIn("RC6", notes)
        self.assertIn("اعلان", notes)

if __name__ == "__main__":
    unittest.main()
