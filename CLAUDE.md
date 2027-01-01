# Darkloom

Android camera, gallery and photo and video editor. Kotlin, Compose, Android 14 (API 34) and newer.
Everything stays on the phone: no account, cloud or analytics.

## Modules

- `core`: plain Kotlin, no Android. `Look` (settings), `look.glsl` (GPU), `LookMath` (CPU reference), `TestChart`.
- `engine`: Android library that runs the look. `PhotoRenderer` (bitmaps, tiled), `LookVideoEffect`
  (Media3 playback and export), `LookCameraEffect` (CameraX preview), `PathCheck` (compares all three).
- `camera`: `CameraModel` runs CameraX and holds the screen's state. Only `ManualControls` and `RawFiles` use Camera2.
  It has no looks yet, so preview and saved photo match.
- `gallery`: `MediaLibrary` reads MediaStore, `GalleryViewModel` joins it with the user's albums (Room, ids only),
  `Place` says what a grid shows. Thumbnails come from Android's own cache.
- `video-editor`: `VideoEdit` is the whole edit and all its rules, in plain Kotlin. `toComposition` turns it into what Media3
  previews and exports. `CaptionPainter` draws captions for both. `VideoEditorModel` holds the player, undo and saving.
- `search`: `PhotoIndex` reads labels and writing in photos with ML Kit's bundled models, into its own database. Off until
  the user turns it on. `gallery` reaches it through its own `PhotoSearch` interface, which `app` fills in.
- `cutout`: `CutOutScreen` cuts the subject out of a photo with a bundled model (LiteRT) and saves it as a PNG. Only
  `SubjectModel` knows which model it is. `assets/README.md` has its licence.
- `updater`: `UpdateModel` checks GitHub Releases, downloads and installs. The only part that uses the internet.
- `app`: `MainActivity` joins the parts. The stage 1 test screen is under Gallery > More > Engine test.

Put each new part in its own module (next: `photo-editor`), depending on
`engine` and never on each other. `app` joins them.

## Rules

- Filters and adjustments go in `core` and reach the screen through `engine`. Never write a second version for one path.
- Change `look.glsl` and `LookMath.kt` together. New settings go in `Look`, and in `Look.TEST` so the tests cover them.
- Edits are stored as settings, never as pixels. Never overwrite an original; save a copy.
- SDR colour reaches the shader sRGB-encoded. Media3 supplies HDR as linear BT.2020 (`uLinearHdr`), which has no test yet.
- A photo's Ultra HDR gain map must survive every edit. Today it is copied unchanged.
- The activity handles its own configuration changes, so turning the phone never stops a recording.
- A recording goes on while the app is hidden or the screen is off. `RecordingService` makes Android allow it, and
  `CameraLifecycle` keeps the camera open. Nothing may give the preview a new surface meanwhile: that restarts the camera.
- Favourites and trash are Android's own, so other apps see them. Android asks the user unless they allow "manage media".
- Checking for updates sends nothing about the user or phone. Nothing else in the app may use the internet.
- `EglSession` never terminates the EGL display, because Media3 shares it.
- ML Kit's usage reports are cut off in `search`'s manifest and in `OnPhoneContext`, which keeps it away from
  Play services. Start ML Kit only through that, and check for reports before adding any other Google library.
- Everything must work on a phone without Google Play services. Use only libraries that carry their own
  models and code. ML Kit's two in `search` do; its `play-services-*` and `genai-*` ones do not. CI tests on plain Android.
- RAW photos are saved as DNG beside a JPEG of the same name. That JPEG is not Ultra HDR, because CameraX cannot do both.
  `RawFiles` writes them, because CameraX 1.7.0 gives every DNG the settings of the first photo taken.
  Android opens a DNG lying on its side, so open one through `RawPictures` in `engine`.
- Versions live in `gradle/libs.versions.toml`. Stable releases only.
- Media3's `CompositionPlayer` is experimental, so the video editor has one video track. Music in the preview has its own
  player (`MusicPreview`), because a second sequence made a phone drop half the frames.
- Changing the player's composition rebuilds it, so slider and trim drags wait for the finger to lift. Looks change live.
- Edited videos are always saved as SDR. Media3 makes HLG clips too dark, so `HlgBrightness` puts that right first.
  An unfinished edit is kept as JSON per original, so give new fields a default.

## Build and test

    python tools/build.py    # unit tests, lint and debug app; --install puts it on a phone. CI runs this too
    ./gradlew :engine:connectedDebugAndroidTest :gallery:connectedDebugAndroidTest :video-editor:connectedDebugAndroidTest :camera:connectedDebugAndroidTest :search:connectedDebugAndroidTest :cutout:connectedDebugAndroidTest    # needs a phone or emulator

`tools/publish.py` signs a build and publishes it to GitHub Releases. Only run it without `--dry-run` when the user asks.
The version is the release tag; it is not stored in the code. Only published builds know the update address.
The release key lives in `~/.darkloom` on the user's PC. Never copy it into the repository, a log or a message.
`tools/update_test.py` tries the updater on an emulator without publishing.
`tools/no_google_test.py` uses the whole app on an emulator without Google Play services. CI runs it.
`tools/scroll_test.py` fills an emulator with 10,000 photos and measures the gallery grid.
`tools/check_shader.py` checks the shader without an Android SDK; its header says how to run it.
Claude's cloud machines need `dl.google.com` allowed to build the Android modules.
