# MeetingScribe v0.2 RC2 — device test candidate

**Scope clarification:** Automatic offline diarization is part of the originally expected speaker separation behavior, not an unrelated feature request.

## RC2 changes from RC1

- Real microphone level indicator, recording/saving/done statuses and timer. Recording continues through silence.
- Optional known participant count (0 = automatically estimate; 1–8 explicit).
- Offline speaker diarization **after** the original WAV is finalized using a pinned sherpa-onnx Android AAR, converted pyannote segmentation and 3D-Speaker embeddings.
- Diarization turns are associated with TinyASR timestamped text; speakers are numbered in first-appearance order, and the same model cluster maps back to the same ID.
- Manual speaker rename and segment correction remain available. The original WAV and ASR transcript are saved independently. If analysis fails, the recorded audio and existing text remain accessible and analysis may be retried.
- The diarization can split ASR segments by approximate word positions when a model-derived speaker boundary lies within one segment. This is **not forced alignment** and may misattribute text near transitions.
- No INTERNET permission or model download on device; models ship inside full-flavor APK.

## Limitations / required testing

- Model correctness and runtime performance on a Pixel 8 have **not** been verified.
- Processing runs after recording; speaker IDs are not updated in real time.
- Engine reads up to 30 minutes of mono 16-kHz PCM into memory. Longer audio remains preserved but offline analysis is refused, with a manual correction fallback.
- Overlapping speech and very short speaker turns may not be reliable. A specified participant count is an estimate/constraint, not proof of distinct voices.
- Automatically assigned segments can be corrected manually; re-running analysis will regenerate automatic assignments and may override user corrections. Avoid rerunning after manual edits.
- If Android kills the process during analysis, the saved WAV and transcript remain but diarization can be restarted.
- Build pass does not prove device correctness: test at least 2- and 3-speaker Persian meetings, A → B → A, silence, overlap, 10–15 minute sessions, reopen, export WAV/TXT and interrupted recording.
- License and distribution review required for the chosen ONNX conversion and pretrained model before any public release. Sherpa-onnx code: Apache-2.0; pyannote segmentation-3.0 model: MIT; verify 3D-Speaker weights terms separately.
- Debug APKs use ephemeral signatures; **export important meetings before installing an APK that may require uninstalling the older one**.

## Reproducible build

Pinned tinyasr base: `e4f4c4e3058c0dac6dbb001262967ef576d7899d`.
Pinned sherpa AAR: 2.0.4 / SHA-256 `1a0408dd0b315e20c2f7a340476c56e5581e923f44e0dc38e9f7750640905efc`.

```bash
PYTHONPATH=MeetingScribe_v0.2 python3 -m unittest discover -s MeetingScribe_v0.2/tests -p 'test_*.py' -v
```

The GitHub workflow builds the native TinyASR engine, downloads and packages offline diarization models, compiles the Android APK, and verifies packaged model assets.
