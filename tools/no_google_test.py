"""Uses the app on an emulator that has no Google Play services, to prove it needs none.

    python tools/no_google_test.py

Start an emulator with a plain Android ("AOSP") image first. This refuses to run on one with Google's services, and on
a phone. It takes a photo and a video, opens both, searches inside photos, hides a folder and installs an update. It clears the app's
data. What the search finds is checked by SearchTest, which the build runs on the same kind of emulator.
"""

import functools
import http.server
import os
import re
import subprocess
import sys
import threading
import time

import build
import publish

PACKAGE = "app.darkloom"
GOOGLE = ("com.google.android.gms", "com.google.android.gsf", "com.android.vending")
PORT = 8123
PIN = "2580"
PICTURE = build.ROOT / "build/no-google-failure.png"


def adb(*args):
    return build.adb(*args, stdout=subprocess.PIPE, text=True, encoding="utf-8", errors="replace").stdout


def choose_emulator():
    emulators = re.findall(r"^(emulator-\d+)\s+device$", adb("devices").replace("\r", ""), re.MULTILINE)
    if len(emulators) != 1:
        sys.exit(f"This needs exactly one running emulator, and found {len(emulators)}.")
    # Every adb command from here on goes to the emulator, also when a phone is connected.
    os.environ["ANDROID_SERIAL"] = emulators[0]
    installed = {line.strip().removeprefix("package:") for line in adb("shell", "pm", "list", "packages").splitlines()}
    found = installed.intersection(GOOGLE)
    if found:
        sys.exit(f"This emulator has Google's services ({', '.join(sorted(found))}), so the test would prove nothing.")


def nodes():
    # The dump fails while the screen is moving. The old one is removed so that it is not read again.
    adb("shell", "rm -f /sdcard/window.xml; uiautomator dump /sdcard/window.xml >/dev/null 2>&1; true")
    return re.findall(r"<node [^>]*>", adb("shell", "cat /sdcard/window.xml 2>/dev/null; true"))


def wait_for(name, seconds=30, package=PACKAGE):
    """Waits for the enabled control whose whole text or description matches, and returns its middle."""
    end = time.monotonic() + seconds
    while True:
        for node in nodes():
            if f'package="{package}"' in node and re.search(rf' (content-desc|text)="(?:{name})"', node) and ' enabled="true"' in node:
                x1, y1, x2, y2 = map(int, re.search(r'bounds="\[(\d+),(\d+)\]\[(\d+),(\d+)\]"', node).groups())
                return str((x1 + x2) // 2), str((y1 + y2) // 2)
        if time.monotonic() > end:
            fail(f"'{name}' is not on the screen.")


def tap(name, **options):
    place = wait_for(name, **options)
    adb("shell", "input", "tap", *place)
    print(f"Tapped '{name}' at {', '.join(place)}", flush=True)
    time.sleep(1)
    return place


def back():
    adb("shell", "input", "keyevent", "BACK")
    time.sleep(1)


def crashes():
    return adb("logcat", "-d", "-b", "crash")


def fail(problem):
    """Stops the test with everything that helps to explain it."""
    words = [word for node in nodes() for word in re.findall(r' (?:content-desc|text)="([^"]+)"', node)]
    windows = [line.strip() for line in adb("shell", "dumpsys", "window").splitlines() if "mCurrentFocus" in line]
    log = adb("logcat", "-d").splitlines()
    process = adb("shell", f"pidof {PACKAGE}; true").strip()
    app = [line for line in log if process and f" {process} " in line]
    system = [line for line in log if re.search(r"Input(Dispatcher|Reader|Manager)|ANR|not responding|WindowManager", line)]
    with open(PICTURE, "wb") as file:
        build.adb("exec-out", "screencap", "-p", stdout=file)
    print(*app[-150:], "", *system[-60:], "", crashes(), sep="\n")
    sys.exit(f"{problem}\nIn front: {windows}\nThe screen shows: {words}\nA picture of it is in {PICTURE}.")


def wait_for_media(kind):
    # Not by owner: Android hides from the shell which app saved a file.
    query = f"content query --uri content://media/external/{kind}/media --projection relative_path:_size:is_pending"
    end = time.monotonic() + 90
    while time.monotonic() < end:
        listed = adb("shell", query)
        if re.search(r"relative_path=DCIM/Darkloom/, _size=[1-9]\d*, is_pending=0", listed):
            return
        time.sleep(1)
    fail(f"The camera saved nothing in {kind}. Listed: {listed}")


def version():
    return re.search(r"versionName=(\S+)", adb("shell", "dumpsys", "package", PACKAGE))[1]


def use_app():
    adb("shell", "am", "start", "-W", "-n", f"{PACKAGE}/.MainActivity")
    # Pressed while the camera is still starting, so this also checks that an early press is kept.
    tap("Take photo", seconds=90)
    wait_for_media("images")
    print("Took a photo", flush=True)
    tap("Video")
    time.sleep(3)
    button = tap("Start recording")
    time.sleep(5)
    # The running time keeps the screen moving, so the button is pressed where it was.
    adb("shell", "input", "tap", *button)
    wait_for_media("video")
    print("Recorded a video", flush=True)

    tap("Open gallery")
    # The gallery looks for updates by itself and offers the one this test serves.
    tap("Later")
    for kind in ("Photo", "Video"):
        tap(f"{kind}, [^\"]*")
        time.sleep(2)
        back()
        wait_for("Search")
    print("Opened both in the gallery", flush=True)
    tap("Search")
    tap("Look inside my photos")
    wait_for("All photos and videos can be searched", seconds=120)
    print("Looked inside them", flush=True)
    # What pressing the power button twice sends, once the user has chosen Darkloom for it.
    adb("shell", "am", "start", "-W", "-a", "android.media.action.STILL_IMAGE_CAMERA", "-p", PACKAGE)
    wait_for("Take photo")
    print("The camera shortcut went from the gallery to the camera", flush=True)


def use_locked():
    """What pressing the power button twice does while the phone is locked with a PIN."""
    adb("shell", "locksettings", "set-pin", PIN)
    try:
        adb("shell", "input", "keyevent", "SLEEP")
        time.sleep(7)
        adb("shell", "am", "start", "-W", "-a", "android.media.action.STILL_IMAGE_CAMERA_SECURE", "-p", PACKAGE)
        wait_for("Take photo")
        # The window manager says "not locked" while a camera covers the lock screen.
        if "deviceLocked=1" not in adb("shell", "dumpsys", "trust"):
            fail("The phone is not locked, so this proves nothing.")
        tap("Take photo")
        time.sleep(5)
        tap("Open gallery")
        time.sleep(3)
        if any('text="Search"' in node or 'content-desc="Search"' in node for node in nodes()):
            fail("The gallery opened on a locked phone.")
        adb("shell", "input", "text", PIN)
        adb("shell", "input", "keyevent", "ENTER")
        wait_for("Search")
        # The gallery still has the search open from before. After that, going back leads to the camera.
        tap("Close search")
        back()
        wait_for("Take photo")
        print("The camera opened over the lock screen, and the gallery only after the PIN", flush=True)
    finally:
        adb("shell", "locksettings", "clear", "--old", PIN)


def check_hidden(name):
    if any(f'"{name}"' in node for node in nodes()):
        fail(f"'{name}' is on the screen, although it is private.")


def hide_folder():
    """Adds a folder, makes it private and opens it with a PIN. Leaving the app has to lock it again."""
    icon = ("shell", "am", "start", "-W", "-n", f"{PACKAGE}/.Gallery")
    adb("shell", "mkdir -p /sdcard/Pictures/Screenshots && cp /sdcard/DCIM/Darkloom/*.jpg /sdcard/Pictures/Screenshots/")
    adb("shell", "content", "call", "--uri", "content://media", "--method", "scan_volume", "--arg", "external_primary")
    adb("shell", "am", "force-stop", PACKAGE)
    adb(*icon)
    tap("Folders", seconds=60)
    check_hidden("Screenshots")
    tap("See folders")
    tap("Add Screenshots")
    back()
    tap("Screenshots")
    # Once on the lock, once in the question.
    tap("Make private")
    tap("Make private")
    wait_for("Private")
    check_hidden("Screenshots")
    adb("shell", "locksettings", "set-pin", "1234")
    try:
        tap("Private")
        wait_for("Open private folders", package="com.android.systemui")
        check_hidden("Screenshots")
        adb("shell", "input", "text", "1234")
        adb("shell", "input", "keyevent", "ENTER")
        wait_for("Screenshots")
        adb("shell", "input", "keyevent", "HOME")
        time.sleep(2)
        adb(*icon)
        wait_for("Private")
        check_hidden("Screenshots")
    finally:
        adb("shell", "locksettings", "clear", "--old", "1234")
    print("Hid a folder", flush=True)


def update():
    """Asks for the update that was put off before, and lets Android install it."""
    adb("shell", "am", "force-stop", PACKAGE)
    adb("shell", "appops", "set", PACKAGE, "REQUEST_INSTALL_PACKAGES", "allow")
    adb("shell", "am", "start", "-W", "-n", f"{PACKAGE}/.MainActivity")
    tap("Open gallery", seconds=60)
    tap("More")
    tap("Check for updates")
    tap("Update")
    tap("Update|UPDATE", seconds=90, package="com.android.packageinstaller")
    for _ in range(60):
        if version() == "0.0.2":
            print("Installed an update", flush=True)
            return
        time.sleep(1)
    fail("The update was not installed.")


def main():
    choose_emulator()
    folder = build.ROOT / "build/no-google-test"
    apk = build.APK_FOLDER / "debug/app-debug.apk"
    url = f"http://localhost:{PORT}/{publish.FEED}"
    build.gradle(":app:assembleDebug", version="0.0.2", update_url=url)
    publish.describe(apk, "0.0.2", folder)
    build.gradle(":app:assembleDebug", version="0.0.1", update_url=url)
    adb("shell", f"pm uninstall {PACKAGE} >/dev/null; true")
    # Grants every permission the app asks for, so that no question covers the screen.
    adb("install", "-g", apk)
    adb("logcat", "-b", "all", "-c")
    adb("reverse", f"tcp:{PORT}", f"tcp:{PORT}")
    handler = functools.partial(http.server.SimpleHTTPRequestHandler, directory=folder)
    server = http.server.ThreadingHTTPServer(("127.0.0.1", PORT), handler)
    threading.Thread(target=server.serve_forever, daemon=True).start()
    try:
        use_app()
        use_locked()
        hide_folder()
        update()
        if f"Process: {PACKAGE}" in crashes():
            sys.exit(f"The app crashed.\n{crashes()}")
        # What libraries say when they look for Google's services. Listed for the reader; the app has worked without.
        asked = [line for line in adb("logcat", "-d").splitlines() if re.search(r"GooglePlayServices|GoogleApiAvail|gms", line)]
        print("Mentions of Google Play services in the log:", *asked[:20] or ["none"], sep="\n")
    finally:
        adb("reverse", "--remove", f"tcp:{PORT}")
        server.shutdown()
    print("\nDarkloom works without Google Play services.")


if __name__ == "__main__":
    main()
