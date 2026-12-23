# RAW pipeline

Field Camera stores originals and recipes on the device. **Export → Save JPEG copy** saves a baked copy to `Pictures/Field Camera RAW`. **Export → Save original DNG** saves an exact copy to `Download/Field Camera RAW`. The gallery always reopens the editable photograph.

The viewfinder applies a hardware colour transform to the camera preview as soon as you select a look. It approximates the look's colour, warmth, and contrast during composition. The editor develops its preview from the DNG after capture, including the full tone curve and detail treatment. The other two looks and device-specific tuning come after evaluating Natural on the Pixel.

The gallery editor develops a bounded set of linear samples once per opened DNG. It reuses them to draw new preview frames in the background as adjustments change. Preview updates follow the latest settings, and recipe saves happen separately. A full-size JPEG export still develops the original DNG at full resolution.

Style strength blends the base RAW development at 0% with the selected look and Colour/Tone adjustments at 100%. Editing exposure applies at every strength. New captures use the version 4 blend. An existing recipe keeps its rendering until you change its look, Colour/Tone, or strength. **Restore capture** restores the capture-time recipe and its original look version.

## Capture and storage

The app queries Android for rear physical cameras with RAW_SENSOR outputs, ranks them by closeness to a 24 mm-equivalent main lens, and pins preview and RAW to the selected sensor if it is behind a logical camera. It uses the largest RAW output the selected sensor advertises in default pixel mode. It pairs the RAW buffer with that physical camera's capture result by sensor timestamp before creating the DNG. The app reports unsupported capabilities and session failures in the viewfinder. A processed JPEG never enters this pipeline as a master.

Camera2 pairs a pinned physical camera's sensor characteristics and per-shot physical results with the RAW buffer before passing them to `DngCreator`. The CameraX JPEG fallback binds after the RAW session has released the camera. Maximum-resolution sensor mode and simultaneous camera JPEG are deferred. The reported dimensions reflect the selected sensor's output in default pixel mode.

Each capture has a read-only `original.dng`, an immutable capture recipe, replaceable current recipe, and capture metadata in a private asset directory. The recipe includes schema, look ID and look version, colour, tone, strength, and editing EV. Complete captures become visible after an atomic directory move. The preview and thumbnail caches are keyed by recipe and can be regenerated. A failed or interrupted capture stays outside the gallery. Exported copies are independent. The app records pending exports so that it can clean up unfinished rows on a later export.

## Development pipeline

- **LibRaw 0.22.3** unpacks the CFA DNG, uses embedded black and white levels, white balance and colour matrices, and develops into 16-bit linear ProPhoto D65. Full-resolution Bayer rendering requests AHD demosaicing and highlight blending. Smaller editor previews can use half-size decoding.
- The renderer works in floating point through linear sRGB conversion, editing exposure, the colour and tone controls, a continuous highlight shoulder, and hue-preserving gamut compression. Natural preserves fine detail with light shadow chroma smoothing, restrained colour and zero grain. Muted reduces saturation and adds a deeper toe, subtle warmth, and low-amplitude deterministic grain.
- **libjpeg-turbo 3.1.3** writes conventional 8-bit sRGB JPEGs at quality 96 with full chroma sampling. It encodes one scanline at a time. Each export develops the immutable DNG using the selected recipe.

LibRaw was chosen for its mature CFA/DNG decoding, calibration metadata, supported Bayer development, and manageable NDK integration. Adobe's DNG SDK is a candidate if a real Pixel sample needs additional opcode, gain-map, or profile support. This build does not run the Adobe DNG SDK or implement geometric lens correction or a separate lens-shading gain-map stage. Check corner colour and brightness on the Pixel before judging Natural. [Third-party sources and licenses](third_party/README.md)

## Host tests

The same native renderer builds and runs on Linux with CMake, Ninja, a C/C++ compiler, and Python 3.

```sh
cmake -S app/src/main/cpp -B build/host -G Ninja -DCMAKE_BUILD_TYPE=Release
cmake --build build/host
python3 tools/check_renderer.py build/host/fieldraw
```

The native test generates its own CFA DNG. It checks byte-identical repeated JPEGs, distinct looks, adjustment changes from a single editor decode, strength-zero agreement, portrait orientation, full-resolution export, downscaled preview, JPEG input rejection, and preservation of the source DNG. JVM tests cover atomic capture publication, recipe replacement and reopen, interrupted captures, and deletion with an independent export.

## Measurement and Pixel verification

The Linux x86-64 host developed one generated 4000 × 3000 DNG into a full-size Natural JPEG in **2.02 s** with roughly **124 MiB** peak process RSS. Its 1280 × 960 Natural preview took **0.23 s**. These are single host measurements on synthetic data. The app reports shutter-to-DNG-save time and full-resolution development time for device testing.

On the Pixel 9 Pro, capture and export one DNG before starting the quality comparison. With a colourful subject in the live viewfinder, switch Natural and Muted in both orientations. Check that the colours change without losing the preview or shifting the frame, and that the selected look opens in the editor. In the editor, drag colour, tone, and strength slowly in both directions and check that the image follows without waiting for your finger to lift. Confirm the selected sensor ID, DNG dimensions, orientation, and capture metadata in an external editor. Reopen a photo after relaunch and compare the DNG before and after editing by checksum. Verify that JPEG and DNG exports open outside the app.

Walk the same scenes with the Pixel camera app and Field Camera. Use the same main-camera framing, comparable metering points, and the same viewing brightness.

| Scene | Compare at normal viewing size and 100% |
| --- | --- |
| Daylight | Neutral grey, believable foliage, fine detail, and texture rather than edge halos |
| High contrast | Highlight hue and roll-off, shadow separation, and corner colour |
| Portrait | Skin hue, specular highlights, and texture in hair and skin |
| Indoor or mixed light | White balance, shadow chroma noise, and whether movement remains sharp |

Record several capture and full-resolution render times per lighting condition. Real Pixel RAW capture, camera-session compatibility, physical orientation, memory use, and image quality against the Pixel JPEG remain unverified in the workspace.
