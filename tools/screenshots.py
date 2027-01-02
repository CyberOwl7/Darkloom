"""Takes a picture of every screen, to check the design.

    ./gradlew :app:installDebug
    python tools/screenshots.py --into screenshots

Runs on an emulator only, never on a phone: this adds generated photos in DCIM/100SHOTS, Pictures/Screenshots
and Download, and clears the app's data.
Needs Python 3 with Pillow, and adb on the PATH. A screen it cannot reach is named at the end.
"""

import argparse
import base64
import io
import json
import math
import os
import re
import subprocess
import sys
import tarfile
import tempfile
import time
from pathlib import Path

from PIL import Image, ImageDraw

PACKAGE = "app.darkloom"
# Named as cameras name their folders, because the timeline shows only those.
FOLDER = "/sdcard/DCIM/100SHOTS"
SKIES = [((20, 30, 72), (244, 148, 92)), ((88, 150, 214), (226, 238, 244)), ((60, 30, 80), (236, 110, 120)),
         ((24, 64, 88), (160, 214, 200)), ((214, 170, 110), (250, 232, 196))]


def adb(*args, check=True, binary=False):
    try:
        result = subprocess.run(["adb", *args], capture_output=True, timeout=120)
    except subprocess.TimeoutExpired:
        raise RuntimeError(f"adb {' '.join(args)} did not answer") from None
    if check and result.returncode:
        raise RuntimeError(f"adb {' '.join(args)}: {result.stderr.decode(errors='replace')}")
    return result.stdout if binary else result.stdout.decode(errors="replace")


def landscape(i):
    """Hills under a coloured sky."""
    width, height = (1200, 900) if i % 3 else (900, 1200)
    top, low = SKIES[i % len(SKIES)]
    image = Image.new("RGB", (width, height))
    draw = ImageDraw.Draw(image)
    for y in range(height):
        part = min(1, y / height * 1.5)
        draw.line([(0, y), (width, y)], tuple(round(a + (b - a) * part) for a, b in zip(top, low)))
    sun = width * (0.2 + 0.13 * (i % 5))
    draw.ellipse([sun, height * 0.3, sun + 110, height * 0.3 + 110], (255, 240, 210))
    for hill in range(3):
        level, shade = height * (0.55 + 0.14 * hill), 0.6 - 0.2 * hill
        line = [(x, level + 70 * math.sin(x / (150 + 40 * hill) + i * 1.7 + hill)) for x in range(0, width + 20, 20)]
        draw.polygon([(0, height), *line, (width, height)], tuple(round(c * shade) for c in top[::-1]))
    return image


def fill():
    with tempfile.TemporaryDirectory() as temp:
        archive = Path(temp) / "photos.tar"
        with tarfile.open(archive, "w") as tar:
            for i in range(36):
                data = io.BytesIO()
                landscape(i).save(data, "JPEG", quality=88)
                info = tarfile.TarInfo(f"view_{i:02}.jpg")
                info.size = data.tell()
                info.mtime = int(time.time()) - i * 3 * 86400
                data.seek(0)
                tar.addfile(info, data)
        adb("shell", "mkdir", "-p", FOLDER)
        adb("push", str(archive), f"{FOLDER}/photos.tar")
    adb("shell", f"cd {FOLDER} && tar xf photos.tar && rm photos.tar")
    for other, some in (("Pictures/Screenshots", "view_0*"), ("Download", "view_1[0-4]*")):
        adb("shell", f"mkdir -p /sdcard/{other} && cp -p {FOLDER}/{some} /sdcard/{other}/")
    adb("shell", "content", "call", "--uri", "content://media", "--method", "scan_volume", "--arg", "external_primary")


def places(name):
    """Where the controls with this text or description are."""
    adb("shell", "uiautomator", "dump", "/sdcard/window.xml", check=False)
    screen = adb("shell", "cat", "/sdcard/window.xml", check=False)
    found = []
    for node in re.findall(r"<node [^>]*>", screen):
        if re.search(rf'(content-desc|text)="{name}"', node):
            x1, y1, x2, y2 = map(int, re.search(r'bounds="\[(\d+),(\d+)\]\[(\d+),(\d+)\]"', node).groups())
            found.append(((x1 + x2) // 2, (y1 + y2) // 2))
    return found


def close_message():
    """A slow emulator's home screen can report that it isn't responding, which covers the app and takes its taps."""
    for x, y in places("Wait")[:1]:
        adb("shell", "input", "tap", str(x), str(y))
        time.sleep(1)


def tap(name, which=0, hold=False):
    for _ in range(8):
        found = places(name)
        if len(found) > max(which, 0):
            x, y = map(str, found[which])
            adb("shell", "input", *(("swipe", x, y, x, y, "800") if hold else ("tap", x, y)))
            time.sleep(1.5)
            return
        close_message()
    raise RuntimeError(f"'{name}' is not on the screen")


def wait_for(name):
    """A slow emulator can still be busy when the picture is taken."""
    for _ in range(4):
        if places(name):
            return
        time.sleep(1)
    raise RuntimeError(f"'{name}' did not appear")


def tool(name):
    """Taps one of the video editor's tools, and scrolls their row to it first if need be."""
    for _ in range(4):
        if places(name):
            break
        seen = places("Split|Speed|Volume|Filters|Light|Colour|Text|Music|Add video|Start here|Edit text")
        if not seen:
            break
        # Not the last one. A swipe that starts at the screen's edge means "back".
        x, y = seen[-2:][0]
        adb("shell", "input", "swipe", *map(str, (x, y, max(x - 500, 40), y, 300)))
        time.sleep(1)
    tap(name, which=-1)


def drag_left(name):
    found = places(name)
    if not found:
        raise RuntimeError(f"'{name}' is not on the screen")
    x, y = found[0]
    adb("shell", "input", "swipe", *map(str, (x + 300, y, x - 300, y, 600)))
    time.sleep(2)


def swipe_left(name, until):
    """Scrolls the row that [name] is in until [until] shows. A slow emulator can cut a swipe short, so one may not be enough."""
    for _ in range(4):
        found = places(name)
        if not found:
            break
        x, y = found[0]
        adb("shell", "input", "swipe", *map(str, (x, y, max(x - 600, 60), y, 600)))
        time.sleep(1.5)
        if places(until):
            return
    raise RuntimeError(f"'{until}' did not appear beside '{name}'")


def swipe_up(start):
    """Scrolls what is at [start], a part of the screen's height."""
    width, height = map(int, re.findall(r"(\d+)x(\d+)", adb("shell", "wm", "size"))[-1])
    adb("shell", "input", "swipe", *(str(round(v)) for v in (width / 6, height * start, width / 6, height * (start - 0.2), 300)))
    time.sleep(1)


def back():
    adb("shell", "input", "keyevent", "BACK")
    time.sleep(1.5)


def turn(quarters=1):
    """Turns the screen. Only outside the camera: it stays upright, and reading the screen there locks it that way."""
    adb("shell", "settings", "put", "system", "accelerometer_rotation", "0")
    adb("shell", "settings", "put", "system", "user_rotation", str(quarters))
    time.sleep(3)


def hold(roll=0, lean=0):
    """Holds the emulated phone, in degrees: turned clockwise, and with the screen looking up."""
    r, l = math.radians(roll), math.radians(lean)
    up = (-math.sin(r) * math.cos(l), math.cos(r) * math.cos(l), math.sin(l))
    adb("emu", "sensor", "set", "acceleration", ":".join(f"{9.81 * part:.3f}" for part in up))
    # Android mixes gravity in slowly.
    time.sleep(5)


def remember_codes():
    """The emulator's camera has no QR code to look at, so these are put into the history. Debug builds allow it."""
    codes = ["https://www.example.com/menu?table=12", "https://paypal.com.secure-check.ru/login", "http://bit.ly/3xYz",
             "WIFI:T:WPA;S:Café Guest;P:espresso1;;"]
    now = int(time.time() * 1000)
    data = base64.b64encode(json.dumps([{"text": text, "timeMs": now - i * 7_200_000} for i, text in enumerate(codes)]).encode()).decode()
    adb("shell", "am", "force-stop", PACKAGE)
    adb("shell", f"run-as {PACKAGE} sh -c 'mkdir -p files && echo {data} | base64 -d > files/codes.json'")


def start(screen="camera"):
    adb("shell", "am", "force-stop", PACKAGE)
    adb("shell", "am", "start", "-W", "-n", f"{PACKAGE}/.MainActivity")
    time.sleep(4)
    close_message()
    if screen != "camera":
        tap("Open gallery")
        time.sleep(2)
    if screen in ("editor", "video editor"):
        tap("Photo, .*", which=1) if screen == "editor" else tap("Video, .*")
        tap("Edit")
        time.sleep(3)


def main():
    parser = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    parser.add_argument("--into", type=Path, default=Path("screenshots"))
    folder = parser.parse_args().into
    folder.mkdir(parents=True, exist_ok=True)
    missing = []
    emulators = re.findall(r"^(emulator-\d+)\s+device$", adb("devices").replace("\r", ""), re.MULTILINE)
    if not emulators:
        sys.exit("No emulator is running.")
    # Every adb command from here on goes to the emulator, also when a phone is connected.
    os.environ["ANDROID_SERIAL"] = emulators[0]

    def shot(name, *steps):
        """Does the steps, then saves the screen, even when a step failed, to show why."""
        print(name, flush=True)
        try:
            for step in steps:
                step()
        except RuntimeError as problem:
            missing.append(f"{name}: {problem}")
        try:
            (folder / f"{name}.png").write_bytes(adb("exec-out", "screencap", "-p", binary=True))
        except RuntimeError as problem:
            missing.append(f"{name}: {problem}")

    # Stops new messages about other apps. One may be on the screen already, so see close_message too.
    adb("shell", "settings", "put", "global", "hide_error_dialogs", "1")
    fill()
    adb("shell", "pm", "clear", PACKAGE)
    shot("01-camera-permission", start)
    for permission in ("CAMERA", "RECORD_AUDIO", "POST_NOTIFICATIONS", "READ_MEDIA_IMAGES", "READ_MEDIA_VIDEO"):
        adb("shell", "pm", "grant", PACKAGE, f"android.permission.{permission}")
    shot("02-camera-natural", start, lambda: time.sleep(8))
    shot("03-camera-enhanced", lambda: tap("Enhanced"), lambda: time.sleep(3))
    shot("04-camera-controls", lambda: tap("Camera controls"))
    # Below the fold of the panel. A camera without settings of its own has none, and shows the panel's end instead.
    shot("05-camera-manual", lambda: swipe_up(0.6), lambda: places("Manual controls") and tap("Manual controls"), lambda: swipe_up(0.6))
    shot("05b-camera-codes", remember_codes, start, lambda: tap("Camera controls"), lambda: swipe_up(0.6), lambda: swipe_up(0.6))
    shot("05c-code-history", lambda: swipe_left("Keep history", until="Show history"), lambda: tap("Show history"))
    shot("05d-code-link", lambda: tap("www.example.com"))
    shot("05e-code-dangerous", back, lambda: tap("paypal.com.secure-check.ru"))
    shot("05f-code-short-link", back, lambda: tap("bit.ly"))
    shot("05g-code-wifi", back, lambda: tap("Wi-Fi: .*"))
    shot("06-camera-video", start, lambda: tap("Video"), lambda: time.sleep(2))
    shot("07-camera-recording", lambda: tap("Start recording"), lambda: time.sleep(3))
    shot("08-camera-after-photo", lambda: tap("Stop recording"), lambda: tap("Photo"), lambda: time.sleep(3),
         lambda: tap("Take photo"), lambda: time.sleep(4))
    shot("09-photos", lambda: start("gallery"))
    shot("10-albums", lambda: tap("Albums"))
    shot("11-empty-trash", lambda: tap("Trash"))
    shot("10b-folders", lambda: start("gallery"), lambda: tap("Folders"))
    shot("10c-choose-folders", lambda: tap("See folders"))
    shot("10d-folder-added", lambda: tap("Add Screenshots"), lambda: tap("Add Download"))
    shot("10e-folder", back, lambda: tap("Screenshots"))
    shot("10f-private-question", lambda: tap("Make private"))
    # Android leaves the private screen itself black in pictures, as it should.
    shot("10g-after-private", lambda: tap("Make private"), lambda: time.sleep(1))
    shot("10h-gallery-icon", lambda: adb("shell", "am", "force-stop", PACKAGE),
         lambda: adb("shell", "am", "start", "-W", "-n", f"{PACKAGE}/.Gallery"), lambda: time.sleep(4), close_message)
    shot("12-selected", lambda: start("gallery"), lambda: tap("Photo, .*", hold=True), lambda: tap("Photo, .*", which=2))
    shot("13-search", lambda: start("gallery"), lambda: tap("Search"))
    shot("14-viewer-photo", lambda: start("gallery"), lambda: tap("Photo, .*", which=1))
    shot("14b-cut-out", lambda: tap("Cut out subject"), lambda: time.sleep(15))
    shot("15-viewer-video", back, back, lambda: tap("Video, .*"), lambda: time.sleep(2))
    shot("16-menu", lambda: start("gallery"), lambda: tap("More"))
    shot("17-editor-filters", lambda: start("editor"))
    for i, name in enumerate(("Light", "Colour", "Curves", "Crop", "Markup"), 18):
        shot(f"{i}-editor-{name.lower()}", lambda: tap(name))
    shot("22b-saved-copy", lambda: start("editor"), lambda: tap("Vivid"), lambda: tap("Save"), lambda: time.sleep(5))
    shot("13b-search-results", lambda: start("gallery"), lambda: tap("Search"),
         lambda: adb("shell", "input", "text", "december"), lambda: time.sleep(2))
    # The search runs again after saving. The photo must still be open.
    shot("13c-saved-from-search", back, lambda: tap("Photo, .*"), lambda: tap("Edit"), lambda: time.sleep(3), lambda: tap("Vivid"),
         lambda: tap("Save"), lambda: time.sleep(5))
    adb("shell", "settings", "put", "system", "font_scale", "1.5")
    shot("23-large-text-camera", start, lambda: tap("Camera controls"))
    shot("24-large-text-photos", lambda: start("gallery"))
    shot("25-large-text-viewer", lambda: tap("Photo, .*", which=1))
    shot("25b-large-text-folders", back, lambda: tap("Folders"), lambda: tap("Choose folders"))
    shot("26-large-text-editor", lambda: start("editor"), lambda: tap("Light"))
    adb("shell", "settings", "put", "system", "font_scale", "1.0")
    shot("27-camera-grid-and-countdown", start, lambda: tap("Camera controls"), lambda: tap("Thirds"), lambda: tap("10 s"),
         lambda: tap("Camera controls"), lambda: tap("Take photo"))
    shot("28-countdown-stopped", lambda: tap("Take photo"))
    shot("43-camera-not-level", start, lambda: hold(roll=6, lean=5))
    shot("43b-camera-level", lambda: hold(roll=0.2))
    shot("43c-camera-sideways", lambda: hold(roll=96))
    shot("43d-camera-looking-down", lambda: hold(lean=86))
    shot("44-video-crooked", lambda: hold(roll=8), lambda: tap("Video"), lambda: tap("Start recording"), lambda: time.sleep(1))
    shot("44b-video-crooked-sideways", lambda: tap("Stop recording"), lambda: hold(roll=98), lambda: tap("Start recording"),
         lambda: time.sleep(1))
    shot("44c-controls-after-video", lambda: tap("Stop recording"), lambda: tap("Photo"), hold, lambda: tap("Camera controls"),
         lambda: wait_for("Guides"))
    shot("29-viewer-bars-hidden", lambda: start("gallery"), lambda: tap("Photo, .*", which=1),
         lambda: adb("shell", "input", "tap", "500", "1000"), lambda: time.sleep(1))
    shot("34-video-editor", lambda: start("video editor"))
    shot("35-video-filters", lambda: tool("Filters"), lambda: time.sleep(4), lambda: tap("Vivid"))
    shot("35b-video-light", lambda: tool("Light"))
    shot("36-video-speed", lambda: tool("Speed"))
    shot("37-video-volume", lambda: tool("Volume"))
    shot("38-video-clip-selected", lambda: tap("Timeline"))
    shot("39-video-text", lambda: tool("Text"), lambda: adb("shell", "input", "text", "Hello"), lambda: tap("Done"), lambda: tool("Style"))
    shot("30-sideways-photos", lambda: start("gallery"), turn)
    shot("31-sideways-viewer", lambda: tap("Photo, .*", which=1))
    shot("32-sideways-editor", lambda: tap("Edit"), lambda: time.sleep(3), lambda: tap("Light"))
    shot("33-sideways-curves", lambda: tap("Curves"))
    shot("40-sideways-video-editor", lambda: start("video editor"), turn)
    # Further into the video, where the clips are on both sides of the playhead.
    shot("40b-sideways-video-later", lambda: drag_left("Timeline"))
    shot("41-sideways-video-light", lambda: tool("Light"))
    # The keyboard must not hide the buttons.
    shot("41b-sideways-words", lambda: tool("Text"), lambda: time.sleep(2))
    turn(0)
    adb("shell", "settings", "put", "system", "font_scale", "1.5")
    shot("42-large-text-video-editor", lambda: start("video editor"), lambda: tool("Light"))
    adb("shell", "settings", "put", "system", "font_scale", "1.0")
    print(f"Saved in {folder}")
    if missing:
        sys.exit("Not reached:\n" + "\n".join(missing))


if __name__ == "__main__":
    main()
