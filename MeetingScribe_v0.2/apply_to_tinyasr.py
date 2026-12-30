#!/usr/bin/env python3
"""Reproducibly build MeetingScribe v0.2 RC from a pinned TinyASR checkout.

Only replaces the launcher and app branding, leaving the native speech engine pinned.
All editable product code lives in overlay/. This script is intentionally fail-fast.
"""
from pathlib import Path
import argparse
import shutil
import os

BASE_SHA = "e4f4c4e3058c0dac6dbb001262967ef576d7899d"
ROOT = Path(__file__).resolve().parent


def replace_once(text: str, before: str, after: str, name: str) -> str:
    if after in text:
        return text
    if text.count(before) != 1:
        raise RuntimeError(f"{name}: expected one anchor; found {text.count(before)}. Pin: {BASE_SHA}")
    return text.replace(before, after, 1)


def main():
    parser = argparse.ArgumentParser()
    parser.add_argument("repository")
    args = parser.parse_args()
    repo = Path(args.repository).resolve()
    manifest_file = repo / "app/src/main/AndroidManifest.xml"
    if not manifest_file.is_file():
        raise SystemExit("Expected the pinned ampl0/tinyasr Android checkout")
    overlay = ROOT / "overlay"
    for item in overlay.rglob("*"):
        if item.is_file():
            out = repo / item.relative_to(overlay)
            out.parent.mkdir(parents=True, exist_ok=True)
            shutil.copy2(item, out)

    manifest = manifest_file.read_text(encoding="utf-8")
    start = manifest.index('        <activity\n            android:name=".MainActivity"')
    end = manifest.index('\n        <!-- System-wide speech recognition', start)
    launcher = '''        <activity android:name=".MeetingHomeActivity" android:exported="true">
            <intent-filter>
                <action android:name="android.intent.action.MAIN" />
                <category android:name="android.intent.category.LAUNCHER" />
            </intent-filter>
        </activity>
        <activity android:name=".MeetingHistoryActivity" android:exported="false" />
        <service android:name=".MeetingCaptureService" android:exported="false"
            android:foregroundServiceType="microphone" />
        <activity android:name=".MeetingActivity" android:exported="false" />
        <!-- Legacy TinyASR activity is not shown to users. -->
        <activity android:name=".MainActivity" android:exported="false" />
'''
    manifest = manifest[:start] + launcher + manifest[end:]
    manifest = replace_once(manifest, '<uses-permission android:name="android.permission.RECORD_AUDIO" />',
        '<uses-permission android:name="android.permission.RECORD_AUDIO" />\n'
        '    <uses-permission android:name="android.permission.FOREGROUND_SERVICE" />\n'
        '    <uses-permission android:name="android.permission.FOREGROUND_SERVICE_MICROPHONE" />\n'
        '    <uses-permission android:name="android.permission.POST_NOTIFICATIONS" />',
        "foreground microphone permissions")
    manifest_file.write_text(manifest, encoding="utf-8")

    strings_file = repo / "app/src/main/res/values/strings.xml"
    strings = strings_file.read_text(encoding="utf-8")
    strings = replace_once(strings, '<string name="app_name">tinyasr</string>',
            '<string name="app_name">MeetingScribe</string>', "app_name")
    strings = replace_once(strings,
            '<string name="app_tagline">Offline speech recognition, on device</string>',
            '<string name="app_tagline">ضبط جلسه و متن زنده فارسی</string>', "app_tagline")
    strings_file.write_text(strings, encoding="utf-8")

    build_file = repo / "app/build.gradle"
    build = build_file.read_text(encoding="utf-8")
    build = replace_once(build, 'versionCode 4', 'versionCode 11', "versionCode")
    build = replace_once(build, 'versionName "2.1"',
                         'versionName "0.2.0-rc7"', "versionName")
    # The pinned Android project has no third-party dependencies by default.
    # Sherpa's upstream prebuilt Android AAR contains its offline native JNI.
    build += """
dependencies {
    implementation files('libs/sherpa-onnx-2.0.4.aar')
    implementation 'org.jetbrains.kotlin:kotlin-stdlib:2.0.21'
}
"""
    # Stable signing is configured from protected CI secrets; never commit a key.
    signing_vars = ["MEETINGSCRIBE_KEYSTORE_PATH", "MEETINGSCRIBE_KEYSTORE_PASSWORD",
                    "MEETINGSCRIBE_KEY_ALIAS", "MEETINGSCRIBE_KEY_PASSWORD"]
    if not all(os.environ.get(name) for name in signing_vars):
        if not (os.environ.get("GITHUB_ACTIONS") == "true" and os.environ.get("MEETINGSCRIBE_CI_INTERMEDIATE") == "1"):
            raise RuntimeError("Persistent signing is required. Configure the MeetingScribe signing secrets before building.")
        print("CI intermediate only: APK must be re-signed before distribution.")
    if all(os.environ.get(name) for name in signing_vars):
        build += """
android {
    signingConfigs {
        persistentTest {
            storeFile file(System.getenv('MEETINGSCRIBE_KEYSTORE_PATH'))
            storeType 'PKCS12'
            storePassword System.getenv('MEETINGSCRIBE_KEYSTORE_PASSWORD')
            keyAlias System.getenv('MEETINGSCRIBE_KEY_ALIAS')
            keyPassword System.getenv('MEETINGSCRIBE_KEY_PASSWORD')
        }
    }
    buildTypes {
        debug { signingConfig signingConfigs.persistentTest }
    }
}
"""
    build_file.write_text(build, encoding="utf-8")
    print("MeetingScribe v0.2 RC7: foreground recording candidate")


if __name__ == "__main__":
    main()
