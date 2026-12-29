# MeetingScribe v0.2 — Release candidate

**User-confirmed scope:** seven requirements, all required before acceptance: no TinyASR developer UI, dedicated end-user home, automatic Persian language and bundled pack, single session recording + live text, crash-recoverable audio/transcript, understandable Persian errors, and manual speaker assignment.

**Not in scope:** automatic speaker diarization, background/locked-screen recording, AI summaries.

**Build is NOT acceptance:** all T01–T15 tests from the user-approved acceptance plan must be checked, including a 10–15-minute two-speaker session on the target Pixel 8. We cannot claim these device tests passed until the user runs them.

- Product UI always selects `en-fa.tzf` and hardcodes `fa` for meeting recognition.
- App launches `MeetingHomeActivity`; TinyASR model/transcription interfaces are not reachable through the app launcher. Models are installed from bundled assets into private storage.
- Same microphone PCM chunks are written as WAV and submitted to TinyASR. ASR may fall behind; original audio must still be persisted.
- Metadata checkpoint is atomic; recording state and duration are persisted every 5s independently of ASR events. WAV headers can be repaired when reopening an interrupted meeting. The last 5 seconds of *text*, not WAV audio, may be lost after a hard process death.
- Speaker assignment remains manual; renaming speaker IDs affects all associated segments.
- Security: offline, no INTERNET permission; exported launcher only. Original upstream GPL-3.0-or-later license applies; verify model redistribution rights separately.
- This GitHub workflow creates a **debug APK with ephemeral signing**. Updating an APK from a different build may require uninstall, which deletes local meeting data. Do NOT uninstall until you have exported all important session audio/text. For distributable updates, use a persistent securely stored signing key before release.

## Automated checks

`PYTHONPATH=MeetingScribe_v0.2 python3 -m unittest discover -s MeetingScribe_v0.2/tests -p 'test_*.py' -v`

The Actions workflow additionally builds native Android, checks APK assets, and uses a real JVM test for WAV validity and header repair. On-device UI, crash, 30-minute and 2-person tests remain a release gate.
