"""Tries the updater on a connected emulator or phone, without publishing anything.

    python tools/update_test.py

Builds two debug versions, installs 0.0.1, and offers it 0.0.2 from this computer. Then, on the
device, open Gallery > More > Check for updates. Press Ctrl+C here to stop.
"""

import functools
import http.server
import shutil

import build
import publish

PORT = 8123


def main():
    folder = build.ROOT / "build/update-test"
    apk = build.APK_FOLDER / "debug/app-debug.apk"
    url = f"http://localhost:{PORT}/{publish.FEED}"
    build.gradle(":app:assembleDebug", version="0.0.2", update_url=url)
    publish.describe(apk, "0.0.2", folder)
    build.gradle(":app:assembleDebug", version="0.0.1", update_url=url)
    build.adb("install", "-r", "-d", apk)
    build.adb("reverse", f"tcp:{PORT}", f"tcp:{PORT}")
    print("Ready. On the device, open Gallery > More > Check for updates.", flush=True)
    handler = functools.partial(http.server.SimpleHTTPRequestHandler, directory=folder)
    try:
        http.server.ThreadingHTTPServer(("127.0.0.1", PORT), handler).serve_forever()
    except KeyboardInterrupt:
        pass
    finally:
        build.adb("reverse", "--remove", f"tcp:{PORT}")
        shutil.rmtree(folder, ignore_errors=True)


if __name__ == "__main__":
    main()
