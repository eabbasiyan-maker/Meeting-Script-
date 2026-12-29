# MeetingScribe Android

Persian offline meeting recording and live transcription based on [ampl0/tinyasr](https://github.com/ampl0/tinyasr) at commit `e4f4c4e3058c0dac6dbb001262967ef576d7899d`.

## Build

GitHub Actions builds an unsigned-for-store **debug APK** with the Persian model. Open **Actions → Build MeetingScribe Android APK** to see results and download the APK from the run's artifact after success.

This is an early experimental MVP. Speaker naming and reassignment are manual; automatic speaker diarization is **not implemented**. Recording in background or with locked screen is not supported. Device testing and reliability hardening remain necessary before using in important meetings.

Source overlay / build instructions: [README_FA.md](MeetingScribe_Android_v0.1/README_FA.md).

Upstream TinyASR engine: GPL-3.0-or-later. See the upstream repository for notices and model licensing considerations.
