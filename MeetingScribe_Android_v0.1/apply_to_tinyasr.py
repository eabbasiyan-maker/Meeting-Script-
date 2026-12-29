#!/usr/bin/env python3
"""Add the meeting MVP to a pinned ampl0/tinyasr source checkout.

Usage: python3 apply_to_tinyasr.py /path/to/ampl0-tinyasr-clone
Does not download models or modify any GitHub repository.
"""
from pathlib import Path
import argparse
import shutil

BASE_SHA = "e4f4c4e3058c0dac6dbb001262967ef576d7899d"
ROOT = Path(__file__).resolve().parent


def replace_once(text: str, before: str, after: str, name: str) -> str:
    if after in text:
        return text
    if text.count(before) != 1:
        raise RuntimeError(f"{name}: expected 1 anchor; got {text.count(before)}. Use pinned base {BASE_SHA}.")
    return text.replace(before, after, 1)


def patch_file(root: Path, rel: str, transforms):
    path = root / rel
    value = path.read_text(encoding="utf-8")
    for before, after in transforms:
        value = replace_once(value, before, after, rel)
    path.write_text(value, encoding="utf-8")


def main():
    parser = argparse.ArgumentParser()
    parser.add_argument("repository", help="Path to ampl0/tinyasr source checkout")
    args = parser.parse_args()
    repo = Path(args.repository).resolve()
    if not (repo / "app/src/main/java/dev/tinyasr/app/MainActivity.java").is_file():
        raise SystemExit("Expected a clone of https://github.com/ampl0/tinyasr")

    # Copy before patching; no upstream source is included in this kit.
    src = ROOT / "overlay"
    for file in src.rglob("*"):
        if file.is_file():
            dest = repo / file.relative_to(src)
            dest.parent.mkdir(parents=True, exist_ok=True)
            shutil.copy2(file, dest)

    activity = "app/src/main/java/dev/tinyasr/app/MainActivity.java"
    patch_file(repo, activity, [
        ("private Button liveView;", "private Button liveView;\n    private Button meetingsView;\n    private Button historyView;"),
        ("liveView = findViewById(R.id.live);", "liveView = findViewById(R.id.live);\n        meetingsView = findViewById(R.id.meetingNew);\n        historyView = findViewById(R.id.meetingHistory);"),
        ("liveView.setOnClickListener(v -> toggleLive());", "liveView.setOnClickListener(v -> toggleLive());\n        meetingsView.setOnClickListener(v -> openMeeting());\n        historyView.setOnClickListener(v -> startActivity(new Intent(this, MeetingHistoryActivity.class)));"),
        ("    // --- live streaming ------------------------------------------------------",
         "    /** Opens a private offline meeting; models are selected in the original UI. */\n"
         "    private void openMeeting() {\n"
         "        File pack = null;\n"
         "        for (File candidate : packFiles) {\n"
         "            if (\\"en-fa.tzf\\".equalsIgnoreCase(candidate.getName())) {\n"
         "                pack = candidate;\n"
         "                break;\n"
         "            }\n"
         "        }\n"
         "        if (pack == null || !ModelStore.hasVad(this) || prefs.safeMode()) {\n"
         "            fail(\"امکان شروع ضبط وجود ندارد. برنامه را دوباره اجرا کن.\");\n"
         "            return;\n"
         "        }\n"
         "        Intent i = new Intent(this, MeetingActivity.class);\n"
         "        i.putExtra(\"packPath\", pack.getAbsolutePath());\n"
         "        i.putExtra(\"lang\", \"fa\");\n"
         "        startActivity(i);\n"
         "    }\n\n"
         "    // --- live streaming ------------------------------------------------------"),
        # The model card is invisible. Always choose the bundled Persian pack
        # and the Persian decoding path, including when a prior install cached "en".
        ("        statusView.setText(ModelStore.describe(this));",
         "        statusView.setText(\"آماده ضبط و تبدیل گفتار به متن\");"),
        ("        showLanguagesFor(packs.get(Math.max(0, packView.getSelectedItemPosition())));",
         "        int preferredPackIndex = 0;\n"
         "        for (int i = 0; i < packs.size(); i++) {\n"
         "            if (\"en-fa.tzf\".equalsIgnoreCase(packs.get(i).getName())) { preferredPackIndex = i; break; }\n"
         "        }\n"
         "        packView.setSelection(preferredPackIndex);\n"
         "        showLanguagesFor(packs.get(preferredPackIndex));"),
        ("        String cachedLang = prefs.choiceFor(pack);",
         "        for (int i = 0; i < codes.size(); i++) {\n"
         "            if (\"fa\".equalsIgnoreCase(codes.get(i))) { langView.setSelection(i); return; }\n"
         "        }\n"
         "        String cachedLang = prefs.choiceFor(pack);"),
        ("liveView.setEnabled(live || canStart);", "liveView.setEnabled(live || canStart);\n        meetingsView.setEnabled(canStart);\n        historyView.setEnabled(!isFinishing());"),
        ("        Engine.get().unload(null);\n        io.shutdownNow();",
         "        // The meeting Activity may still be recording on the engine thread.\n"
         "        // Keep the process-scoped model alive until the process exits.\n"
         "        io.shutdownNow();"),
    ])

    layout = "app/src/main/res/layout/activity_main.xml"
    patch_file(repo, layout, [
        # Preserve these views for the internal model-loading code, but hide them.
        ('        <!-- models -->\n        <LinearLayout\n            style="@style/Card"',
         '        <!-- models: bundled and configured automatically -->\n        <LinearLayout\n            style="@style/Card"\n            android:visibility="gone"'),
        # Do not let end users delete the bundled recognition assets.
        ('        <!-- maintenance -->\n        <LinearLayout\n            android:layout_width="match_parent"',
         '        <!-- maintenance: hidden engineering actions -->\n        <LinearLayout\n            android:visibility="gone"\n            android:layout_width="match_parent"'),
        ('        <!-- result -->',
         '        <!-- offline meeting recording + speaker corrections -->\n'
         '        <LinearLayout\n'
         '            style="@style/Card"\n'
         '            android:layout_width="match_parent"\n'
         '            android:layout_height="wrap_content"\n'
         '            android:layout_marginTop="12dp">\n'
         '            <Button\n'
         '                android:id="@+id/meetingNew"\n'
         '                style="@style/Button"\n'
         '                android:layout_width="match_parent"\n'
         '                android:layout_height="wrap_content"\n'
         '                android:text="جلسه جدید: ضبط + متن زنده" />\n'
         '            <Button\n'
         '                android:id="@+id/meetingHistory"\n'
         '                style="@style/Button"\n'
         '                android:layout_width="match_parent"\n'
         '                android:layout_height="wrap_content"\n'
         '                android:text="جلسه‌های ذخیره‌شده" />\n'
         '        </LinearLayout>\n\n'
         '        <!-- result -->'),
    ])

    manifest = "app/src/main/AndroidManifest.xml"
    patch_file(repo, manifest, [
        ('        <activity\n            android:name=".MainActivity"',
         '        <activity android:name=".MeetingActivity" android:exported="false" />\n'
         '        <activity android:name=".MeetingHistoryActivity" android:exported="false" />\n\n'
         '        <activity\n            android:name=".MainActivity"'),
    ])

    # Original app has calls Engine.submit(null, ...) for an already-loaded model.
    # The main-thread convenience API must accept null rather than dereference it.
    engine = "app/src/main/java/dev/tinyasr/app/Engine.java"
    patch_file(repo, engine, [
        ('                ensure(packPath);\n                if (models == 0)',
         '                if (packPath != null) ensure(packPath);\n                if (models == 0)'),
    ])
    print(f"MeetingScribe overlay installed in: {repo}")
    print("Next: ./gradlew assembleFullDebug (after upstream scripts/build-engine.sh)")
    print("License: GPL-3.0-or-later; automatic speaker diarization NOT included in v0.1")


if __name__ == "__main__":
    main()
