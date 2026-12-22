# Field Camera

Field Camera is a rear-camera Android app built with Kotlin, Compose, Material 3, and CameraX. Swipe right on the EV dial to brighten the scene, swipe left to darken it, and tap the dial to reset. Tap the viewfinder to focus and meter. The thumbnail opens the latest JPEG in an installed photo viewer.

The viewfinder fills the screen. On displays taller or wider than the camera frame, it shows a center crop of the uncropped JPEG. CameraX selects the highest-resolution still stream it can bind alongside preview. JPEGs are saved in `Pictures/Field Camera` through MediaStore.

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
- Tap a near subject and then a distant one. Check the reticle and the resulting focus at each distance.
- Shoot in portrait and landscape. Check the thumbnail, JPEG dimensions, orientation, and location in `Pictures/Field Camera`. Confirm the thumbnail survives a relaunch.
