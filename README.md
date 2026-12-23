# Field Camera

Field Camera is a rear-camera Android app built with Kotlin, Compose, and Material 3. It uses Camera2 to capture editable DNGs on compatible cameras. When RAW capture is unavailable, a labelled CameraX fallback saves camera JPEGs to Photos.

## Shoot and edit

1. Tap **Natural** or **Muted** beside the shutter to preview a look. Swipe the EV dial above the shutter to adjust capture exposure, or tap it to reset.
2. Tap the viewfinder to focus and meter. Brief brackets mark your tap. On supported cameras, hold until **AE/AF lock** appears and recompose. Tap again to release the lock and meter at the new point.
3. Press the shutter. With RAW available, Field Camera saves one editable photograph and opens it in the editor. Pick a look and tap **Strength**, **Colour & tone**, or **Exposure** to adjust it. Use **Hold to compare** to see Base at 0% style strength and the same editing exposure. Release to return to your edit. Use **More** to restore the capture, view details, or delete the photo.
4. Tap **Done** to save your edits and return. To make a separate file, choose **Export → Save JPEG copy** or **Export → Save original DNG**. Tap **Share** in the confirmation or **Share last export** in the Export menu. Reopen the photo from the gallery to continue editing.

JPEG fallback saves a JPEG immediately to `Pictures/Field Camera` through MediaStore. Its thumbnail opens the JPEG in a photo viewer. Tap **JPEG only** for details, access to your RAW gallery, or **Retry RAW** after a session failure.

The app updates the earlier Field Camera RAW package (`com.fieldcamera.raw`) and reuses its private originals and recipes. Photos previously saved by the original JPEG app are still available in Photos. [RAW pipeline](RAW_PIPELINE.md) · [Roadmap](ROADMAP.md)

## Build and install

Use JDK 21, Android SDK Platform 37.2, Build Tools 36.0.0, NDK 28.2.13676358, and CMake 3.22.1. Point `ANDROID_HOME` to the SDK or let Android Studio generate `local.properties`.

```sh
./gradlew :app:assembleDebug :app:testDebugUnitTest :app:lintDebug
adb install -r app/build/outputs/apk/debug/app-debug.apk
```

The app supports Android 10 (API 29) and later on arm64 devices.

## Pixel 9 Pro checklist

- Install over Field Camera RAW and reopen an existing DNG and recipe. Capture a new DNG, return to the camera, background the app, and reopen it.
- Swipe to both EV limits and check the signed steps, haptics, and brightness change. Tap to reset. Shoot immediately after changing EV and compare the exported JPEGs.
- Hold on a near subject until **AE/AF lock** appears, recompose, and shoot. Confirm exposure and focus hold. Tap the distant subject to unlock and meter again.
- Compare the frame edges and orientation in portrait and landscape. Switch between all three tools and check the photo stays still. Drag **Strength** and the **Colour & tone** pad, then press and release **Hold to compare**. Change **Exposure** and confirm it stays the same during comparison. Export a JPEG and reopen the DNG to keep editing.
- On a device without RAW, verify the **JPEG only** label, MediaStore save, full-frame CameraX preview, and latest-photo thumbnail. If RAW session creation fails on a compatible device, use the fallback and then retry RAW to check the camera handoff.
