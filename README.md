# Darkloom

An Android camera, gallery and photo and video editor. Supports Android 14 and newer.

This is stage 1: one filter engine shared by the live camera, photos and video.

| Module | Holds |
| --- | --- |
| `core` | What a look is, the shader, and the CPU reference it is tested against. No Android code. |
| `engine` | The photo, video and camera paths that run the shader. |
| `app` | A test screen with one set of sliders for all three paths. |

## Build and test

    ./gradlew :core:test :app:assembleDebug
    ./gradlew :engine:connectedDebugAndroidTest   # needs a phone or emulator

The look is defined twice on purpose: `look.glsl` for the GPU and `LookMath.kt` for the CPU. Change
both together, or the tests fail.
