# Darkloom

Android camera, gallery and photo and video editor. Kotlin, Compose, Android 14 (API 34) and newer.
Everything stays on the phone: no account, cloud or analytics.

## Modules

- `core`: plain Kotlin, no Android. `Look` (settings), `look.glsl` (GPU), `LookMath` (CPU reference), `TestChart`.
- `engine`: Android library that runs the look. `PhotoRenderer` (bitmaps, tiled), `LookVideoEffect`
  (Media3 playback and export), `LookCameraEffect` (CameraX preview), `PathCheck` (compares all three).
- `camera`: `CameraModel` runs CameraX and holds the screen's state. `ManualControls` is the only file using Camera2.
  It has no looks yet, so preview and saved photo match.
- `gallery`: `MediaLibrary` reads MediaStore, `GalleryViewModel` joins it with the user's albums (Room, ids only),
  `Place` says what a grid shows. Thumbnails come from Android's own cache.
- `search`: `PhotoIndex` reads labels and writing in photos with ML Kit's bundled models, into its own database. Off until
  the user turns it on. `gallery` reaches it through its own `PhotoSearch` interface, which `app` fills in.
- `app`: `MainActivity` joins the parts. The stage 1 test screen is under Gallery > More > Engine test.

Put each new part in its own module (next: `photo-editor`, `video-editor`), depending on
`engine` and never on each other. `app` joins them.

## Rules

- Filters and adjustments go in `core` and reach the screen through `engine`. Never write a second version for one path.
- Change `look.glsl` and `LookMath.kt` together. New settings go in `Look`, and in `Look.TEST` so the tests cover them.
- Edits are stored as settings, never as pixels. Never overwrite an original; save a copy.
- SDR colour reaches the shader sRGB-encoded. Media3 supplies HDR as linear BT.2020 (`uLinearHdr`), which has no test yet.
- A photo's Ultra HDR gain map must survive every edit. Today it is copied unchanged.
- The activity handles its own configuration changes, so turning the phone never stops a recording.
- Favourites and trash are Android's own, so other apps see them. Android asks the user unless they allow "manage media".
- `EglSession` never terminates the EGL display, because Media3 shares it.
- ML Kit's usage reports are cut off in `search`'s manifest. Check that before adding any other Google library.
- RAW photos are saved as DNG beside a JPEG of the same name. That JPEG is not Ultra HDR, because CameraX cannot do both.
- Versions live in `gradle/libs.versions.toml`. Stable releases only.
- Media3's `CompositionPlayer` is experimental, so the video editor starts with one video track.

## Build and test

    ./gradlew :core:test :camera:testDebugUnitTest :gallery:testDebugUnitTest :search:testDebugUnitTest :app:assembleDebug
    ./gradlew :engine:connectedDebugAndroidTest :gallery:connectedDebugAndroidTest :search:connectedDebugAndroidTest    # needs a phone or emulator

`tools/scroll_test.py` fills an emulator with 10,000 photos and measures the gallery grid.
`tools/check_shader.py` checks the shader without an Android SDK; its header says how to run it.
Claude's cloud machines need `dl.google.com` allowed to build the Android modules.
