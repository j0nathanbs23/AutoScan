# AutoScan

AutoScan is an offline Android app that scans one document or printed photo at a time. Point the phone at an item, hold still, and the app finds the item, crops it, straightens it, enhances it, and saves it to the gallery. Then it waits for you to remove the item before it scans the next one.

Automatic mode needs no shutter tap. You can also turn Auto off and use the shutter button.

## Features

- **Automatic capture:** finds one full item, waits for it to be steady, takes one photo, then waits until the item leaves or is replaced.
- **Crop and straighten:** finds the page or photo outline and corrects the perspective. If it cannot find a clear outline, it saves the full photo.
- **Three enhance modes:**
  - **Color:** lifts dim paper in shadows and adds a small lift to bright paper. Dark ink stays dark, and bright colour keeps its tint.
  - **Gray:** converts the scan to grayscale with a contrast stretch.
  - **B&W:** makes a black-and-white copy with a local threshold. White text on dark bands stays white.
- **Camera controls:** back or front lens, torch, Auto switch, and manual shutter.
- **Thumbnail and PDF:** shows the last saved scan. PDF export puts all saved scans from the session into one file, oldest first.
- **Offline:** the app does not ask for internet permission.
- **Save paths:**
  - JPEG scans: `Pictures/AutoScan/AutoScan_*.jpg`
  - PDF files: `Download/AutoScan/AutoScan_*.pdf`

## Requirements

- An Android phone with a camera, running Android 10 (API 29) or newer.
- To build: JDK 17 and Android SDK 34. The Gradle wrapper is included (Gradle 8.7).

## Build and test

1. Point Gradle at your Android SDK. Make a `local.properties` file in the project root:

   ```properties
   sdk.dir=/path/to/Android/Sdk
   ```

   You can also set the `ANDROID_HOME` environment variable.

2. Build the debug APK:

   ```bash
   ./gradlew :app:assembleDebug
   ```

   The APK is written to `app/build/outputs/apk/debug/app-debug.apk`.

3. Run the JVM unit tests:

   ```bash
   ./gradlew :app:testDebugUnitTest
   ```

A prebuilt debug APK is also in `artifacts/AutoScan-1.0.0-debug.apk`. Install it with:

```bash
adb install -r artifacts/AutoScan-1.0.0-debug.apk
```

You can also copy the APK to the phone and open it. Debug builds are for testing, not for store release.

## How to use

1. Open AutoScan and allow camera access.
2. Leave **Auto** on. Point the camera at one document or photo and keep all four corners inside the frame.
3. Hold still until the outline turns green. The app saves one scan and shows `Saved` or `Saved without crop`.
4. Remove the item or replace it with the next one. The app then looks for the next item.
5. Pick **Color**, **Gray**, or **B&W** before the scan. The choice is fixed for each saved scan.
6. Tap **PDF** to put the session scans into one PDF and open the share sheet. Tap the thumbnail to open the last saved scan.
7. Turn **Auto** off to stop automatic capture and use the shutter button. **Flip** changes the lens. **Torch** turns on the light when the camera has a flash.

## Project layout

- `app/src/main/java/com/autoscan/app/capture/` — camera frame analysis and the auto-capture state machine.
- `app/src/main/java/com/autoscan/app/imaging/` — document detector, geometry, gray frame conversion, and perspective correction.
- `app/src/main/java/com/autoscan/app/enhance/` — Color, Gray, and B&W enhancement.
- `app/src/main/java/com/autoscan/app/scan/` — capture pipeline, crop rules, and gallery save.
- `app/src/main/java/com/autoscan/app/pdf/` — PDF page layout and export.
- `app/src/main/java/com/autoscan/app/ui/` — camera screen, preview overlay, and controls.
- `app/src/main/java/com/autoscan/app/camera/` — permission state and lens rules.
- `app/src/test/java/com/autoscan/app/` — JVM unit tests for the pure Kotlin logic.
- `artifacts/` — archived debug APK.

## Testing notes

The JVM unit tests cover the scan trigger, document detector, perspective crop, edge fallback, enhancers, PDF layout, scan geometry, gray frames, and camera state rules.

A phone test is still needed for camera runtime behaviour: permission dialogs, auto-capture timing, crop quality, photo rotation, gallery save, PDF sharing, sound and vibration, and release builds with R8. Use a bright poster with dark bands, small print, and colour icons to check Color mode.
