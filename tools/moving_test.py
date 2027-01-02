"""Checks on an emulator that the gallery's thumbnails move while it rests, and that an opened animation plays.

    ./gradlew :app:installDebug
    python tools/moving_test.py

Adds the made-up samples of the gallery's tests in DCIM/100MOVIN and removes them again. Needs adb on the PATH.
"""

import re
import sys
import time

import build
import no_google_test as screen

PACKAGE = screen.PACKAGE
# Named as cameras name their folders, because the timeline shows only those.
FOLDER = "/sdcard/DCIM/100MOVIN"
SAMPLES = build.ROOT / "gallery/src/androidTest/assets"
FILES = ["moving.gif", "moving.webp", "moving.png", "moving.mp4", "still.png"]


def scan():
    screen.adb("shell", "content call --uri content://media --method scan_volume --arg external_primary")


def picture():
    """The screen as rows of pixels: width, height and the raw bytes."""
    raw = build.adb("exec-out", "screencap", stdout=-1).stdout
    width, height = (int.from_bytes(raw[at:at + 4], "little") for at in (0, 4))
    return width, height, raw[len(raw) - width * height * 4:]


def changes(seconds, left, top, right, bottom):
    """How many different pictures a part of the screen shows within some seconds."""
    seen = set()
    end = time.monotonic() + seconds
    while time.monotonic() < end:
        width, _, pixels = picture()
        seen.add(b"".join(pixels[(y * width + left) * 4:(y * width + right) * 4] for y in range(top, bottom, 8)))
    return len(seen)


def main():
    screen.choose_emulator()
    # Darkloom keeps thumbnails still when the user removed animations, which emulators for tests often do.
    screen.adb("shell", "settings put global animator_duration_scale 1")
    screen.adb("shell", f"rm -rf {FOLDER}; mkdir -p {FOLDER}")
    for name in FILES:
        screen.adb("push", str(SAMPLES / name), f"{FOLDER}/{name}")
        # A pushed file keeps its old date, which would put it behind what the camera took.
        screen.adb("shell", f"touch {FOLDER}/{name}")
        scan()
        # Listed in different seconds, so their order in the grid is known.
        time.sleep(1.5)
    for permission in ("CAMERA", "RECORD_AUDIO", "READ_MEDIA_IMAGES", "READ_MEDIA_VIDEO"):
        screen.adb("shell", f"pm grant {PACKAGE} android.permission.{permission}")
    try:
        screen.adb("shell", "am", "force-stop", PACKAGE)
        screen.adb("shell", "am", "start", "-W", "-n", f"{PACKAGE}/.MainActivity")
        screen.tap("Open gallery", seconds=90)
        screen.wait_for("Search")
        # The first time, the video's moments have to be made.
        time.sleep(10)
        found = check()
    finally:
        screen.adb("shell", f"rm -rf {FOLDER}")
        scan()
    if f"Process: {PACKAGE}" in screen.crashes():
        sys.exit(f"The app crashed.\n{screen.crashes()}")
    print(found)


def check():
    cells = []
    for node in screen.nodes():
        if re.search(r'content-desc="(Photo|Video), ', node):
            cells.append(tuple(map(int, re.search(r'bounds="\[(\d+),(\d+)\]\[(\d+),(\d+)\]"', node).groups())))
    # Newest first is what was added last, because pushed files have no date taken.
    names = list(reversed(FILES))
    if len(cells) < len(names):
        screen.fail(f"Only {len(cells)} of {len(names)} samples are in the grid.")
    counts = {name: changes(4, *cell) for name, cell in zip(names, cells)}
    print("Different pictures of each thumbnail in 4 seconds:", counts, flush=True)
    for name, count in counts.items():
        if (count > 1) == name.startswith("still"):
            screen.fail(f"{name} showed {count} pictures. All: {counts}")
    for name in ("moving.gif", "moving.png"):
        left, top, right, bottom = cells[names.index(name)]
        screen.adb("shell", "input", "tap", str((left + right) // 2), str((top + bottom) // 2))
        time.sleep(2)
        width, height, _ = picture()
        count = changes(3, width // 4, height * 2 // 5, width * 3 // 4, height * 3 // 5)
        print(f"{name}, opened, showed {count} different pictures in 3 seconds", flush=True)
        if count < 2:
            screen.fail(f"{name} does not play when opened.")
        screen.back()
        screen.wait_for("Search")
    return "Thumbnails and opened pictures move."


if __name__ == "__main__":
    main()
