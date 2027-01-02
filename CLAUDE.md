# Darkloom

Android camera, gallery and photo and video editor. Kotlin, Compose, Android 14 (API 34) and newer.
Everything stays on the phone: no account, cloud or analytics.

## Modules

- `core`: plain Kotlin, no Android. `Look` (settings), `look.glsl` (GPU), `LookMath` (CPU reference), `TestChart`.
  `Scene` measures a picture and `AutoLook` picks a flattering look for it. `BurstMerge` makes one photo with little
  grain from several dark ones (`BurstAlign` lines them up, `BurstClean` takes out the rest, `BurstContrast` makes things stand out), on the processor.
  `RealBurstTest` tries it on real pictures; its header says how. Android runs it over ten times slower in a debug build.
  Also `Filters` (built in), `Curves` and `Framing` (turn, straighten, crop),
  and RAW: `Dng` reads the file, `RawDeveloper` makes the picture and `RawColour` does white balance.
  `CameraTuning` holds the camera settings judged by eye, one set per phone and general ones for the rest.
- `engine`: Android library that runs the look. `PhotoRenderer` (bitmaps, tiled), `PhotoPreview` (follows a slider),
  `GainMaps` (Ultra HDR), `LookStore` (the user's saved looks), `LookVideoEffect`
  (Media3 playback and export), `LookPreview` (the camera screen), `LookCameraEffect` (the engine test
  screen; CameraX refuses effects beside Ultra HDR and RAW photos), `PathCheck` (compares the paths).
- `design`: the look of every screen. `DarkloomTheme` (colours, type, corners), `Controls` (buttons, switches, sliders, empty screens), `TextDialog`.
- `camera`: `CameraModel` runs CameraX and holds the screen's state. Only `ManualControls` and `RawFiles` use Camera2.
  `PhotoStyle.NATURAL` asks the phone for the standard sRGB curve and no sharpening. `LightMeter` brightens that
  curve, because phones such as the Pixel expose low and count on their own curve to make up for it. `ENHANCED` keeps the phone's
  processing and adds `AutoLook`: live through `LookPreview` and `LiveViewfinder`, and on the saved photo through `PhotoDeveloper`,
  which measures the photo itself because it can differ from the preview (flash, HDR). RAW + JPEG always uses NATURAL. Video has no look yet.
  `Lenses` describes each lens from what the phone reports, so never assume a model's lenses. Android picks the lens itself.
  `ZoomGlide` moves every zoom, and `LensMatch` (`core`) hides what is left of the jump in video (tones, colour, size and
  position), then fades to nothing.
  `LensSwitchTest` measures the jumps on a real phone; the emulator has one lens.
  `SceneModes` decides when it is dark or close. Dark photos use the phone's own night mode (CameraX Extensions), which
  needs the camera for itself: the camera closes for one photo and opens again. Phones without one take an ordinary photo.
  `NightBurst` takes full-size pictures by hand for `BurstMerge` instead. It is off (`mergesOwn`) until it beats the phone's.
  Dark videos can use Android's low light boost, which is off until asked for because it leaves about 10 pictures a second. Close-ups zoom to just under 1x, which makes Android use the ultra-wide lens.
  With RAW on, each lens is opened by itself, because RAW from the combined camera always comes from the main one.
  The app has one `CameraModel` for two screens: `MainActivity`, and `LockScreenCamera` for the phone's camera shortcut while
  it is locked. `takeOver` hands the camera from one to the other. Nothing from before may be shown over the lock screen.
  `HardwareButtons` makes the volume keys the shutter (or zoom, or volume) and obeys camera and zoom keys.
  `Guides` draws the level lines and the small 3D phone that shows how to hold the real one. `Motion` reads the sensors, `Holding`
  turns them into angles and advice, `PhoneShape` is the 3D. Their limits are about hands, not phones, so they stay out of `CameraTuning`.
  A guide shows itself only when it helps, and gives up when ignored. `ShutterRing` shows every wait around the shutter button;
  `ShutterWait` guesses a night photo's length from the ones before, because Android does not say.
  `PhoneReportTest` writes to the log what a phone offers and its code name. Run it first on a new phone.
- `codes`: reads QR codes in photo mode, except with RAW. `QrReader` is ZXing, and `CodeModel` keeps the choices and the history
  (off until asked for, never over the lock screen). What a code says (`CodeContent`) and where a link leads (`LinkCheck`) are in `core`.
  `camera` hands it frames through its own `FrameReader`: from an image analysis, or from the live look's GPU copy when Enhanced,
  because cameras may refuse an analysis beside Ultra HDR.
- `gallery`: `MediaLibrary` reads MediaStore, `GalleryViewModel` joins it with the user's albums (Room, ids only),
  `Place` says what a grid shows. Thumbnails come from Android's own cache. `FolderSettings` says where each folder
  appears: camera folders are in the timeline, all others are off and only suggested. The app has a second icon that opens it.
  `MovingPictures` plays animations: Android's decoder does all but animated PNGs, which `AnimatedPng` (`core`) reads.
  `MovingThumbnails` moves what is on the screen once the grid rests, and only redraws. Videos show six moments, kept in the cache,
  except those of private videos, which are never stored.
- `photo-editor`: `Edit` is everything done to one photo. `EditorModel` holds the screen's state and undo `History`.
  `PhotoFiles` opens, saves and remembers the `Edit` behind each saved copy (`files/photo-edits`, by MediaStore id).
- `video-editor`: `VideoEdit` is the whole edit and all its rules, in plain Kotlin. `toComposition` turns it into what Media3
  previews and exports. `CaptionPainter` draws captions for both. `VideoEditorModel` holds the player, undo and saving.
- `search`: `PhotoIndex` reads labels and writing in photos with ML Kit's bundled models, into its own database. Off until
  the user turns it on. `gallery` reaches it through its own `PhotoSearch` interface, which `app` fills in.
- `cutout`: `CutOutScreen` cuts the subject out of a photo with a bundled model (LiteRT) and saves it as a PNG. Only
  `SubjectModel` knows which model it is. `assets/README.md` has its licence.
- `eraser`: `EraserModel` makes up what is behind a removed thing with a bundled model (LiteRT). `photo-editor` reaches it
  through its own `Eraser` interface. `assets/README.md` has its licence. `ObjectRemover` keeps what the model made up,
  so the saved photo matches the screen.
- `updater`: `UpdateModel` checks GitHub Releases, downloads and installs. The only part that uses the internet.
- `app`: `MainActivity` joins the parts. The stage 1 test screen is under Gallery > More > Engine test.

Put each new part in its own module, depending on
`engine` and `design` and never on each other. `app` joins them.

## Rules

- Filters and adjustments go in `core` and reach the screen through `engine`. Never write a second version for one path.
- Change `look.glsl` and `LookMath.kt` together. New settings go in `Look`, and in `Look.TEST` so the tests cover them.
- Camera values judged by eye go in `CameraTuning`, never in the code that uses them. Add a phone only after trying it.
  What the phone reports itself (lenses, limits, RAW colour) is always read from the phone.
- Edits are stored as settings, never as pixels. Never overwrite an original; save a copy.
- In `look.glsl`, never read a uniform array at a place worked out per pixel. Some drivers mix up neighbouring
  pixels' values. Use a small texture, as `uCurve` does.
- SDR colour reaches the shader sRGB-encoded. Media3 supplies HDR as linear BT.2020 (`uLinearHdr`), which has no test yet.
- A photo's Ultra HDR gain map must survive every edit. Crops move it, drawings cover it (`drawOnGainmap`), and
  looks that remove colour remove its colour. Other look settings leave it alone.
  `Canvas(bitmap)` silently removes the bitmap's gain map, so put it back after drawing.
- A look runs its `filter` first and then its own settings. New fields in `Look` and `Edit` need defaults, because
  both are saved as JSON.
- Marks are stored in places on the original photo, so they stay put when it is cropped later.
- The activity handles its own configuration changes, so turning the phone never stops a recording.
- A recording goes on while the app is hidden or the screen is off. `RecordingService` makes Android allow it, and
  `CameraLifecycle` keeps the camera open. Nothing may give the preview a new surface meanwhile: that restarts the camera.
- Favourites and trash are Android's own, so other apps see them. Android asks the user unless they allow "manage media".
- Load photos only from folders that are shown. Private folders are only hidden inside Darkloom, never moved or
  encrypted, and the app must keep saying so. Their photos stay in lists of their own in `Library`, and search forgets them.
- Checking for updates sends nothing about the user or phone. Nothing else in the app may use the internet.
- Nothing in a QR code may happen without a tap. Open only `LinkCheck.address`, never the text of the code: apps read odd links
  in different ways, so the one that was checked must be the one that opens. The check sends nothing anywhere.
- `EglSession` never terminates the EGL display, because Media3 shares it.
- ML Kit's usage reports are cut off in `search`'s manifest and in `OnPhoneContext`, which keeps it away from
  Play services. Start ML Kit only through that, and check for reports before adding any other Google library.
- Everything must work on a phone without Google Play services. Use only libraries that carry their own
  models and code. ML Kit's two in `search` do; its `play-services-*` and `genai-*` ones do not. CI tests on plain Android.
- RAW photos are saved as DNG beside a JPEG of the same name. That JPEG is not Ultra HDR, because CameraX cannot do both.
  `RawFiles` writes them, because CameraX 1.7.0 gives every DNG the settings of the first photo taken.
  The photo editor develops a DNG itself through `RawPhoto` in `engine`. Everywhere else, and for DNGs `Dng` cannot
  read, use `RawPictures`, because Android opens a DNG lying on its side.
- Versions live in `gradle/libs.versions.toml`. Stable releases only.
- Media3's `CompositionPlayer` is experimental, so the video editor has one video track. Music in the preview has its own
  player (`MusicPreview`), because a second sequence made a phone drop half the frames.
- Changing the player's composition rebuilds it, so slider and trim drags wait for the finger to lift. Looks change live.
- Edited videos are always saved as SDR. Media3 makes HLG clips too dark, so `HlgBrightness` puts that right first.
  An unfinished edit is kept as JSON per original, so give new fields a default.

## Screens

- Use the controls in `design` before Material's own, and add a shared one there rather than styling a button in one screen.
- The app is always dark with untinted greys, so the colours of a photo are seen as they are. Amber marks what is chosen; red is only for recording.
- Main controls sit at the bottom, in reach of a thumb. Settings few people need start hidden.
- In the camera, a tap beside open controls or going back closes them, and leaving the app takes going back twice.
- Icons are outlines on a 24 grid with round 1.8 strokes. An icon without a word beside it needs a description.

## Build and test

    python tools/build.py    # unit tests, lint and debug app; --install puts it on a phone. CI runs this too
    ./gradlew :engine:connectedDebugAndroidTest :gallery:connectedDebugAndroidTest :camera:connectedDebugAndroidTest :photo-editor:connectedDebugAndroidTest :video-editor:connectedDebugAndroidTest :search:connectedDebugAndroidTest :cutout:connectedDebugAndroidTest :eraser:connectedDebugAndroidTest    # needs a phone or emulator

`tools/publish.py` signs a build and publishes it to GitHub Releases. Only run it without `--dry-run` when the user asks.
The version is the release tag; it is not stored in the code. Only published builds know the update address.
The release key lives in `~/.darkloom` on the user's PC. Never copy it into the repository, a log or a message.
`tools/update_test.py` tries the updater on an emulator without publishing.
`tools/no_google_test.py` uses the whole app on an emulator without Google Play services. CI runs it.
`tools/moving_test.py` checks on an emulator that thumbnails and opened animations move. CI runs it.
`tools/scroll_test.py` fills an emulator with 10,000 photos and measures the gallery grid.
`tools/screenshots.py` takes a picture of every screen on an emulator. GitHub runs it when `design` changes and keeps the pictures.
`tools/check_shader.py` checks the shader without an Android SDK; its header says how to run it.
Claude's cloud machines need `dl.google.com` allowed to build the Android modules.
