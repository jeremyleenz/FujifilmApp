# Field Camera

Field Camera is a rear-camera Android app built with Kotlin, Compose, Material 3, and CameraX. Swipe right on the EV dial to brighten the scene, swipe left to darken it, and tap the dial to reset. Tap the viewfinder to focus and meter. Touch and hold a subject until **AE/AF lock** appears to hold exposure and focus while you recompose. Tap the image to release the lock and meter at the new point. The thumbnail opens the latest JPEG in an installed photo viewer.

The viewfinder fits the full JPEG frame in the space beside or above the controls. CameraX matches preview and capture to their largest shared sensor area and selects the highest-resolution still stream it can bind. JPEGs are saved in `Pictures/Field Camera` through MediaStore.

See the [roadmap](ROADMAP.md) for planned shooting controls.

[Field Camera RAW](FieldCameraRaw/README.md) is a separate Android app for DNG capture, non-destructive looks, and full-resolution JPEG export.

## Build and install

Use JDK 21 with Android SDK Platform 37.2 and Build Tools 36.0.0. Point `ANDROID_HOME` to the SDK or let Android Studio generate `local.properties`.

```sh
./gradlew :app:assembleDebug :app:testDebugUnitTest :app:lintDebug
adb install -r app/build/outputs/apk/debug/app-debug.apk
```

The app supports Android 10 (API 29) and later.

## Pixel 9 Pro checklist

- Deny camera permission, then grant it and confirm the viewfinder recovers after backgrounding, locking, and returning from the photo viewer.
- Aim at a steady, evenly lit scene. Swipe to both EV limits and check the signed steps, haptics, and visible brightness change. Tap to reset. Shoot immediately after a swipe, then compare the JPEGs at negative, zero, and positive EV.
- Touch and hold a near subject against a bright background. Wait for **AE/AF lock**, recompose toward a distant or darker subject, and take a shot. Confirm exposure and focus hold. Tap the distant subject to release the lock and meter again.
- Put a visible object just inside each edge of the live image and shoot in portrait and landscape. Compare all four edges in each JPEG and check dimensions and orientation. Confirm the thumbnail survives a relaunch.
