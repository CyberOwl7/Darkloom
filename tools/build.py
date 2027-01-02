"""Tests Darkloom and builds the debug app.

    python tools/build.py              # test, check and build
    python tools/build.py --install    # and put it on the connected phone or emulator

Needs JDK 17 or newer and the Android SDK. Android Studio brings both, and this finds them there.
"""

import argparse
import os
import shutil
import subprocess
import sys
from pathlib import Path

ROOT = Path(__file__).resolve().parent.parent
APK_FOLDER = ROOT / "app/build/outputs/apk"
MODULES = ["design", "engine", "camera", "codes", "gallery", "photo-editor", "video-editor", "search", "cutout", "eraser", "updater", "app"]
CHECKS = [
    ":core:test",
    *(f":{name}:testDebugUnitTest" for name in ("camera", "codes", "gallery", "photo-editor", "video-editor", "search", "cutout", "updater")),
    *(f":{name}:lintDebug" for name in MODULES),
]


def first_folder(what, places, contains):
    for place in places:
        if place and any((Path(place) / name).exists() for name in contains):
            return str(place)
    sys.exit(f"{what} was not found. Install Android Studio, or see the top of tools/build.py.")


def sdk():
    home = Path.home()
    return first_folder(
        "The Android SDK",
        [
            os.environ.get("ANDROID_HOME"),
            os.environ.get("ANDROID_SDK_ROOT"),
            home / "AppData/Local/Android/Sdk",
            home / "Library/Android/sdk",
            home / "Android/Sdk",
        ],
        ["platforms", "platform-tools"],
    )


def jdk():
    on_path = shutil.which("javac")
    return first_folder(
        "A JDK",
        [
            os.environ.get("JAVA_HOME"),
            Path(on_path).resolve().parent.parent if on_path else None,
            Path(os.environ.get("ProgramFiles", "C:/Program Files")) / "Android/Android Studio/jbr",
            "/Applications/Android Studio.app/Contents/jbr/Contents/Home",
            "/opt/android-studio/jbr",
        ],
        ["bin/javac", "bin/javac.exe"],
    )


def run(*command, **options):
    """Runs a command in the repository and stops the script if it fails."""
    result = subprocess.run([str(part) for part in command], cwd=ROOT, **options)
    if result.returncode:
        sys.exit(f"\n{Path(str(command[0])).name} failed. Nothing after it was run.")
    return result


def gradle(*tasks, version=None, update_url=None, env=None):
    settings = []
    if version:
        settings.append(f"-Pdarkloom.version={version}")
    if update_url:
        settings.append(f"-Pdarkloom.updateUrl={update_url}")
    wrapper = ROOT / ("gradlew.bat" if os.name == "nt" else "gradlew")
    run(wrapper, *tasks, *settings, env={**os.environ, "ANDROID_HOME": sdk(), "JAVA_HOME": jdk(), **(env or {})})


def adb(*args, **options):
    return run(Path(sdk()) / "platform-tools" / ("adb.exe" if os.name == "nt" else "adb"), *args, **options)


def main():
    parser = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    parser.add_argument("--install", action="store_true", help="install on the connected phone or emulator")
    options = parser.parse_args()
    gradle(*CHECKS, ":app:assembleDebug")
    apk = APK_FOLDER / "debug/app-debug.apk"
    if options.install:
        adb("install", "-r", apk)
    print(f"\nBuilt {apk}")


if __name__ == "__main__":
    main()
