# Darkloom

An Android camera, gallery and photo and video editor. Supports Android 14 and newer,
with or without Google Play services.

So far it has a camera, a gallery, a photo editor and one filter engine for photos, video and the live camera.

| Module | Holds |
| --- | --- |
| `core` | What a look is, the shader, and the CPU reference it is tested against. No Android code. |
| `engine` | The photo, video and camera paths that run the shader. |
| `camera` | Photo and video capture with manual controls, and two photo styles: Natural and Enhanced. |
| `codes` | Reads QR codes and shows where a link really leads before it opens, without asking anyone. Optional history. |
| `gallery` | Photo grid, viewer, folders to browse, private folders, albums, favourites and trash. |
| `photo-editor` | Filters, light, colour, curves, crop, markup, undo and saved looks. |
| `search` | Finds photos by what is in them, on the phone. |
| `updater` | Finds and installs new versions. |
| `app` | Joins the parts. Also holds the engine test screen. |

## Build and test

    python tools/build.py              # test and build
    python tools/build.py --install    # and put it on a connected phone
    ./gradlew :engine:connectedDebugAndroidTest :gallery:connectedDebugAndroidTest :photo-editor:connectedDebugAndroidTest :video-editor:connectedDebugAndroidTest :camera:connectedDebugAndroidTest :search:connectedDebugAndroidTest :cutout:connectedDebugAndroidTest   # needs a phone or emulator

The look is defined twice on purpose: `look.glsl` for the GPU and `LookMath.kt` for the CPU. Change
both together, or the tests fail.

## Publish a new version

    python tools/publish.py --dry-run    # try it without publishing
    python tools/publish.py              # publish the next version

This signs the app and adds it to GitHub Releases. Published copies look for a new version there once a
day, when the gallery is opened, and under Gallery > More > Check for updates. They can only reach it
while this repository is public.

The first run makes the release key in `.darkloom` in your home folder. Back that folder up and keep it
private: without it, installed copies can never be updated.
