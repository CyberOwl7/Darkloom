"""Measures how smoothly the gallery grid scrolls through a 10,000-photo library.

Fills an emulator (or a spare phone) with small generated photos, opens the gallery, flings through
it and prints Android's own frame statistics. Needs Python 3 with Pillow, and adb on the PATH.

    ./gradlew :app:installBenchmark
    python tools/scroll_test.py --fill      # first run on a device: adds the photos
    python tools/scroll_test.py --fill --moving    # instead, makes every third one an animation or a video
    python tools/scroll_test.py             # measure again
    python tools/scroll_test.py --clean     # remove the photos
    python tools/scroll_test.py --any-library    # use the photos already on a phone and add none

It uses a running emulator, even when a phone is connected too. Add --phone to use the phone instead.
Only files in DCIM/100SCROL are added or removed.
"""

import argparse
import io
import os
import re
import subprocess
import sys
import tarfile
import tempfile
import time
from pathlib import Path

PACKAGE = "app.darkloom"
# Named as cameras name their folders, because the timeline shows only those.
FOLDER = "/sdcard/DCIM/100SCROL"
COUNT = 10_000
SAMPLES = Path(__file__).resolve().parent.parent / "gallery/src/androidTest/assets"
MOVING = ["moving.gif", "moving.mp4", "moving.webp", "moving.png"]


def adb(*args, check=True):
    result = subprocess.run(["adb", *args], capture_output=True, text=True, encoding="utf-8", errors="replace")
    if check and result.returncode:
        sys.exit(f"adb {' '.join(args)} failed:\n{result.stdout}{result.stderr}")
    return result.stdout


def fill(moving):
    from PIL import Image, ImageDraw

    print(f"Making {COUNT} photos")
    with tempfile.TemporaryDirectory() as temp:
        archive = Path(temp) / "photos.tar"
        with tarfile.open(archive, "w") as tar:
            for i in range(COUNT):
                sample = SAMPLES / MOVING[i // 3 % len(MOVING)] if moving and i % 3 == 0 else None
                image = Image.new("RGB", (1200, 900), ((i * 37) % 256, (i * 91) % 256, (i * 53) % 256))
                ImageDraw.Draw(image).text((40, 40), str(i), fill="white", font_size=300)
                data = io.BytesIO()
                if sample:
                    data.write(sample.read_bytes())
                else:
                    image.save(data, "JPEG", quality=70)
                info = tarfile.TarInfo(f"scroll_{i:05}{sample.suffix if sample else '.jpg'}")
                info.size = data.tell()
                # Three photos a day, so the library covers about nine years.
                info.mtime = int(time.time()) - i * 8 * 3600
                data.seek(0)
                tar.addfile(info, data)
        adb("shell", "mkdir", "-p", FOLDER)
        adb("push", str(archive), f"{FOLDER}/photos.tar")
    adb("shell", f"cd {FOLDER} && tar xf photos.tar && rm photos.tar")
    print("Waiting for Android to list them")
    adb("shell", "content", "call", "--uri", "content://media", "--method", "scan_volume", "--arg", "external_primary")
    print(f"{count()} photos listed")


def count():
    rows = adb(
        "shell",
        "content query --uri content://media/external/file --projection _id "
        "--where \"relative_path='DCIM/100SCROL/'\"",
    )
    return rows.count("Row:")


def clean():
    adb("shell", "rm", "-rf", FOLDER)
    adb("shell", "content", "call", "--uri", "content://media", "--method", "scan_volume", "--arg", "external_primary")
    print(f"{count()} photos left")


def tap(description):
    """Presses the control that has this text or description."""
    for _ in range(10):
        adb("shell", "uiautomator", "dump", "/sdcard/window.xml", check=False)
        screen = adb("shell", "cat", "/sdcard/window.xml", check=False)
        for node in re.findall(r"<node [^>]*>", screen):
            if f'content-desc="{description}"' in node or f'text="{description}"' in node:
                x1, y1, x2, y2 = map(int, re.search(r'bounds="\[(\d+),(\d+)\]\[(\d+),(\d+)\]"', node).groups())
                adb("shell", "input", "tap", str((x1 + x2) // 2), str((y1 + y2) // 2))
                return
        time.sleep(0.5)
    sys.exit(f"'{description}' is not on the screen")


def measure(any_library):
    listed = count()
    if listed < COUNT and not any_library:
        sys.exit(f"Only {listed} of {COUNT} photos are on the device. Run with --fill first.")
    for permission in ("CAMERA", "READ_MEDIA_IMAGES", "READ_MEDIA_VIDEO"):
        adb("shell", "pm", "grant", PACKAGE, f"android.permission.{permission}")
    # Compiled the way Google Play would install it.
    adb("shell", "cmd", "package", "compile", "-m", "speed", "-f", PACKAGE)
    adb("shell", "am", "force-stop", PACKAGE)
    adb("shell", "am", "start", "-W", "-n", f"{PACKAGE}/.MainActivity")
    tap("Open gallery")
    time.sleep(4)
    width, height = map(int, re.findall(r"(\d+)x(\d+)", adb("shell", "wm", "size"))[-1])
    x, low, high = str(width // 3), str(height * 3 // 4), str(height // 4)
    adb("shell", "dumpsys", "gfxinfo", PACKAGE, "reset")
    for _ in range(12):
        adb("shell", "input", "swipe", x, low, x, high, "120")
        time.sleep(1)
    for _ in range(6):
        adb("shell", "input", "swipe", x, high, x, low, "120")
        time.sleep(1)
    report = adb("shell", "dumpsys", "gfxinfo", PACKAGE)
    wanted = ("Total frames", "Janky frames", "50th", "90th", "95th", "99th", "Number Frame deadline")
    for line in report.split("Profile data")[0].splitlines():
        if line.strip().startswith(wanted):
            print(line.strip())


parser = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
parser.add_argument("--fill", action="store_true")
parser.add_argument("--moving", action="store_true")
parser.add_argument("--clean", action="store_true")
parser.add_argument("--any-library", action="store_true")
parser.add_argument("--phone", action="store_true")
options = parser.parse_args()
devices = re.findall(r"^(\S+)\s+device\b", adb("devices"), re.MULTILINE)
devices = [name for name in devices if name.startswith("emulator-") != options.phone]
if not devices:
    sys.exit("No phone is connected." if options.phone else "No emulator is running. Add --phone to fill and measure a phone.")
# Every adb command from here on goes to this device.
os.environ["ANDROID_SERIAL"] = devices[0]
if options.clean:
    clean()
else:
    if options.fill:
        fill(options.moving)
    measure(options.any_library)
