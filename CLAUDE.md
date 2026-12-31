# Darkloom

Android camera, gallery and photo and video editor. Kotlin, Compose, Android 14 (API 34) and newer.
Everything stays on the phone: no account, cloud or analytics.

## Modules

- `core`: plain Kotlin, no Android. `Look` (settings), `look.glsl` (GPU), `LookMath` (CPU reference), `TestChart`.
- `engine`: Android library that runs the look. `PhotoRenderer` (bitmaps, tiled), `LookVideoEffect`
  (Media3 playback and export), `LookCameraEffect` (CameraX preview), `PathCheck` (compares all three).
- `app`: currently a test screen with Camera, Photo, Video and Check tabs.

Put each new part in its own module (`camera`, `gallery`, `photo-editor`, `video-editor`), depending on
`engine` and never on each other. `app` joins them.

## Rules

- Filters and adjustments go in `core` and reach the screen through `engine`. Never write a second version for one path.
- Change `look.glsl` and `LookMath.kt` together. New settings go in `Look`, and in `Look.TEST` so the tests cover them.
- Edits are stored as settings, never as pixels. Never overwrite an original; save a copy.
- SDR colour reaches the shader sRGB-encoded. Media3 supplies HDR as linear BT.2020 (`uLinearHdr`), which has no test yet.
- A photo's Ultra HDR gain map must survive every edit. Today it is copied unchanged.
- `EglSession` never terminates the EGL display, because Media3 shares it.
- Versions live in `gradle/libs.versions.toml`. Stable releases only.
- Media3's `CompositionPlayer` is experimental, so the video editor starts with one video track.

## Build and test

    ./gradlew :core:test :app:assembleDebug
    ./gradlew :engine:connectedDebugAndroidTest    # needs a phone or emulator

`tools/check_shader.py` checks the shader without an Android SDK; its header says how to run it.
Claude's cloud machines need `dl.google.com` allowed to build the Android modules.
