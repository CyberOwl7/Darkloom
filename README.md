# Darkloom

An Android camera, gallery and photo and video editor. Supports Android 14 and newer.

So far it has a camera, a gallery and one filter engine for photos, video and the live camera.

| Module | Holds |
| --- | --- |
| `core` | What a look is, the shader, and the CPU reference it is tested against. No Android code. |
| `engine` | The photo, video and camera paths that run the shader. |
| `camera` | Photo and video capture with manual controls. |
| `gallery` | Photo grid, viewer, albums, favourites and trash. |
| `search` | Finds photos by what is in them, on the phone. |
| `app` | Joins the parts. Also holds the engine test screen. |

## Build and test

    ./gradlew :core:test :camera:testDebugUnitTest :gallery:testDebugUnitTest :search:testDebugUnitTest :app:assembleDebug
    ./gradlew :engine:connectedDebugAndroidTest :gallery:connectedDebugAndroidTest :search:connectedDebugAndroidTest   # needs a phone or emulator

The look is defined twice on purpose: `look.glsl` for the GPU and `LookMath.kt` for the CPU. Change
both together, or the tests fail.
