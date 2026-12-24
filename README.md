# Velveta Camera

Velveta is a rear-camera Android app built with Kotlin, Compose, and Material 3. It uses Camera2 to capture editable DNGs on compatible cameras. When RAW capture is unavailable, a labelled CameraX fallback saves camera JPEGs to Photos.

## Shoot and edit

1. Tap **Look** beside the shutter and choose **Daylight** (default), **Marigold**, **Linen**, **Postcard**, **Slate**, **Alpine** or **Silver**. The viewfinder previews the selected look. Swipe the EV dial above the shutter to adjust capture exposure, or tap it to reset.
2. Tap the viewfinder to focus and meter. Brief brackets mark your tap. On supported cameras, hold until **AE/AF lock** appears and recompose. Tap again to release the lock and meter at the new point.
3. Press the shutter. With RAW available, Velveta stays in the viewfinder and saves an editable DNG plus a full-resolution JPEG to Photos. The JPEG develops in the background using the look selected at capture. Tap the thumbnail and select a photograph to edit it. Swipe the row of looks horizontally, choose one and tap **Strength**, **Colour & tone**, or **Exposure** to adjust it. Use **Hold to compare** to see Base at 0% style strength and the same editing exposure. Release to return to your edit. Use **More** to restore the capture, view details, or delete the photo.
4. Tap **Done** to save your edits and return. To make a separate file, choose **Export → Save JPEG copy** or **Export → Save original DNG**. Tap **Share** in the confirmation or **Share last export** in the Export menu. Reopen the photo from the gallery to continue editing.

Open **Look → Capture settings** to turn off **Save JPEG to Photos** or turn on **Open editor after capture**. Capture JPEGs are independent copies. Use **Export → Save JPEG copy** to save a later edit.

The viewfinder runs the same look parameters as the RAW editor on Android 13 and later. New RAW captures measure colour and tone from the ungraded viewfinder at the shutter. **More → Photo details** shows **Colour and tone from viewfinder** when that reading is used. **Colour and tone from still frame** means the camera provided a processed reference with the same timestamp as the RAW. The app keeps a small grid of average colours in private capture metadata. **Regional correction applied** means the editor aligned those readings with the DNG and found that the adjustment improved its check on separate regions. **Global correction only** means the regional check did not pass. Both paths use the DNG for detail. Motion, local tone mapping and sensor noise can still make the two views differ.

**Exposure** in the editor shows a signed value from −4 to +4, starting at +0.0 for a new capture. **Photo details** records the exposure compensation used at capture. The RAW renderer also uses compatible DNG lens shading maps when reopening photos.

**Silver** renders black and white. Its **Colour & tone** pad acts like a colour filter on black-and-white film. Drag towards **Red** to lighten reds relative to blues, or towards **Blue** for the reverse. At full strength the output stays greyscale. Lower strengths blend colour back in.

Existing photos reopen with their saved rendering. The earlier Natural, Muted, Warm and Monochrome looks are available through saved recipes only. The new colour calibration requires measurements taken at capture, so use a new photo to evaluate it. **More → Restore capture** returns to the original look and rendering version.

JPEG fallback saves a JPEG immediately to `Pictures/Field Camera` through MediaStore. Its thumbnail opens the JPEG in a photo viewer. Tap **JPEG only** for details, access to your RAW gallery, or **Retry RAW** after a session failure.

Velveta updates the existing Field Camera package (`com.fieldcamera.raw`) and keeps its gallery and recipes. Photos saved by the original JPEG app are available in Photos. [RAW pipeline](RAW_PIPELINE.md) · [Roadmap](ROADMAP.md)

## Build and install

Use JDK 21, Android SDK Platform 37.2, Build Tools 36.0.0, NDK 28.2.13676358, and CMake 3.22.1. Point `ANDROID_HOME` to the SDK or let Android Studio generate `local.properties`.

```sh
./gradlew :app:assembleDebug :app:testDebugUnitTest :app:lintDebug
adb install -r app/build/outputs/apk/debug/app-debug.apk
```

The app supports Android 10 (API 29) and later on arm64 devices.

## Pixel 9 Pro checklist

- Install over Field Camera and reopen an existing DNG and recipe. Capture a new DNG, return to the camera, background the app, and reopen it.
- Swipe to both EV limits and check the signed steps, haptics, and brightness change. Tap to reset. Shoot immediately after changing EV and compare the exported JPEGs.
- Hold on a near subject until **AE/AF lock** appears, recompose, and shoot. Confirm exposure and focus hold. Tap the distant subject to unlock and meter again.
- Compare the frame edges and orientation in portrait and landscape. Switch between all three tools and check the photo stays still. Drag **Strength** and the **Colour & tone** pad, then press and release **Hold to compare**. Change **Exposure** and confirm it stays the same during comparison. Export a JPEG and reopen the DNG to keep editing.
- On a device without RAW, verify the **JPEG only** label, MediaStore save, full-frame CameraX preview, and latest-photo thumbnail. If RAW session creation fails on a compatible device, use the fallback and then retry RAW to check the camera handoff.
