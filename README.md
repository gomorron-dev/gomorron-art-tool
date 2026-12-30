# Gomorron Art-Tool

A private tracing assistant for Android. Rest the phone above your paper: the rear camera shows the
paper, your picture lies over it half see-through, and you draw what you see.

No account, no ads, no analytics, and **no internet permission**.

## What it does

- **Place**: drag, pinch and twist; fine nudge, size and turn buttons; mirror, flip, centre, reset; four-corner
  perspective; real size in centimetres after measuring a ruler or bank card.
- **Look**: ten quick styles, brightness, contrast, midtones, saturation, sharpen, smooth, grayscale, invert,
  monochrome stencil, 2-8 shading steps with single-tone view, colour filter, see-through whites.
- **Lines**: ink, pencil, contour and clean scan, with detail, weight, speck removal and line colour.
- **Cutout**: optional on-device background removal, with tap-to-remove and erase/restore brushes.
- **Crop**: free crop, common shapes, quarter turns. Always reversible.
- **Guides**: grid, thirds, diagonals, centre lines, level, and a grid drawn into the picture.
- **Camera**: zoom, brightness, held exposure, light, tap to focus, and two kinds of steadying:
  *Smooth camera* (the phone's own stabilisation) and *Follow paper* (the guide sticks to the paper).
- **Trace Mode**: only the camera and the guide; the screen stays awake. Optional volume-key opacity, full
  brightness, bump buzz and fade in/out.
- **Sessions**: saved automatically, with rename, duplicate, delete, 30-day recovery, undo and redo.

**Leaving Trace Mode:** press Back twice within three seconds, or hold one finger in the chosen corner
(top left by default) for two seconds.

## Build

Needs JDK 17 or 21 and Android SDK 36. Runs on Android 9 (API 28) and newer.

    ./gradlew testDebugUnitTest
    ./gradlew assembleRelease

The APK lands in `app/build/outputs/apk/release/`. Without a `keystore.properties` file (`storeFile`,
`storePassword`, `keyAlias`, `keyPassword`) it is signed with the local debug key: fine for installing
yourself, not for a store. Changing the key later means uninstalling first, which deletes saved sessions.

## Code

| Path | Purpose |
| --- | --- |
| `model/` | Saved settings, geometry, undo |
| `imaging/` | Image engine (plain Kotlin) |
| `steady/` | Paper tracker (plain Kotlin) |
| `data/` | Session storage, image decoding |
| `camera/` | CameraX and motion sensors |
| `ui/` | Compose screens |

## Known limits

- Background removal goes by colour. Busy backdrops need tapping and brushing.
- Follow paper needs visible detail; pencil small crosses near the corners of blank paper.
- Real size assumes the phone is parallel to the paper and has not moved since measuring.
