# RAW pipeline

Velveta stores originals and recipes on the device. **Export → Save JPEG copy** saves a baked copy to `Pictures/Field Camera RAW`. **Export → Save original DNG** saves an exact copy to `Download/Field Camera RAW`. The gallery always reopens the editable photograph.

With **Save JPEG to Photos** enabled, the capture commits a pending JPEG record alongside the new DNG. A background worker develops the immutable capture recipe and publishes the JPEG in `Pictures/Field Camera RAW`. Capture compensation is already represented in the DNG exposure. If the app process stops, pending jobs resume at launch. The worker checks the recorded MediaStore URI before restarting an interrupted save.

The viewfinder applies a hardware colour transform to the camera preview as soon as you select a look. It approximates the look's colour, warmth, and contrast during composition. The editor develops its preview from the DNG after capture, including the full tone curve and detail treatment.

The gallery editor measures its photo pane in physical pixels and limits the preview long edge to 960–1728 pixels, subject to the available DNG resolution. It averages the source area covered by each preview pixel in linear light. A calibrated preview uses the same regional fit across pane sizes. On larger panes, slider and colour pad changes can draw a 960-pixel frame while moving, followed by the detailed frame after 120 ms without another change. Opening a photo, switching looks and comparing with Base use the detailed frame directly. It reuses them to draw new preview frames in the background as adjustments change. Preview updates follow the latest settings, and recipe saves happen separately. A full-size JPEG export still develops the original DNG at full resolution.

Style strength blends the base RAW development at 0% with the selected look and Colour/Tone adjustments at 100%. Editing exposure applies at every strength. New captures use version 9. Versions 1–8 reopen with their saved rendering. Selecting a new look upgrades the edit to version 9. The original capture recipe still determines which calibration measurements are available. Exposure edits retain the version. Changes to colour, tone or strength on recipes older than version 4 adopt the version 4 blend. Hold to compare uses the matching calibration. **Restore capture** restores the capture-time recipe and its original look version.

## Capture and storage

The app queries Android for rear physical cameras with RAW_SENSOR outputs, ranks them by closeness to a 24 mm-equivalent main lens, and pins preview and RAW to the selected sensor if it is behind a logical camera. It uses the largest RAW output the selected sensor advertises in default pixel mode. It pairs the RAW buffer with that physical camera's capture result by sensor timestamp before creating the DNG. The app reports unsupported capabilities and session failures in the viewfinder. A processed JPEG never enters this pipeline as a master.

Camera2 pairs a pinned physical camera's sensor characteristics and per-shot physical results with the RAW buffer before passing them to `DngCreator`. The CameraX JPEG fallback binds after the RAW session has released the camera. Maximum-resolution sensor mode and simultaneous camera JPEG are deferred. The reported dimensions reflect the selected sensor's output in default pixel mode.

Each capture has a read-only `original.dng`, an immutable capture recipe, replaceable current recipe, and capture metadata in a private asset directory. The recipe includes schema, look ID and look version, colour, tone, strength, and editing EV. Complete captures become visible after an atomic directory move. The preview and thumbnail caches are keyed by recipe and can be regenerated. A failed or interrupted capture stays outside the gallery. Exported copies are independent. The app records pending exports so that it can clean up unfinished rows on a later export.

## Live viewfinder and capture matching

The live view keeps the camera texture on the GPU. On Android 13 and later an AGSL render effect applies the version 9 colour and tone transform in linear sRGB. The native RAW renderer shares the preset parameters and applies that transform to its developed base image. Older Android versions use a colour matrix approximation. Earlier looks remain readable while the new profiles are being evaluated.

At shutter press PixelCopy samples the ungraded camera texture at 128 × 128 before the display look. A camera still request also targets a small YUV reader when available. The still reference is accepted only when its timestamp matches both the RAW and sensor metadata. The app waits up to 150 ms after the RAW and metadata arrive and can retry without a rejected stream. The texture is preferred because the still output can have different processing. If the EV dial changed in the last 200 ms, the texture is missing or its median differs from the paired reading by more than 40 codes, the app uses the paired measurement when available. Without either reading it uses camera metadata.

The private capture record stores 15 sRGB percentiles per channel (1, 3, 5, 10 through 90 in tens, 95, 97, 99) alongside the older brightness measurements. New captures also store a 32 × 32 grid of average RGB values in the private asset metadata. This coarse grid can reveal the scene layout. The original camera texture and YUV buffer are discarded. The renderer takes a 96 × 96 sample grid from the cropped DNG after shadow filtering. It fits a monotone piecewise linear response per channel with bounded slopes, leaving headroom for editing EV before the highlight shoulder. Degenerate curves fall back to the brightness fit. The editor, thumbnails and full-size JPEG each use the same algorithm at their decode resolution. Calibration stays fixed while switching looks or changing strength. Captures made before version 8 lack the regional measurements and keep their original rendering.

Version 8 also compares those regional averages with the neutral DNG development. To account for different stream transforms, it checks rotations, reflections and translations of up to two regions. If the best luminance correlation score is below 0.84 it retains the global result. Otherwise it estimates a bounded correction field on a 12 × 12 grid with nine brightness bins, reducing the weight of outliers and differences across strong edges. One quarter of aligned regions are excluded from fitting the colour corrections. The field is enabled only if it reduces the estimated mean absolute RGB error on those regions by more than 3%. The check is a safeguard against bad corrections and does not establish an exact visual match.

**More → Photo details** reports the reference source and which correction the editor actually used. The renderer applies the gains to DNG samples before editing exposure and the selected look. It never warps the DNG to match a preview. Preview and export compute the fit at their own decode resolutions, so their corrections can differ slightly.

Shadow filtering estimates local colour with an edge-weighted grid of 8 × 8 sensor regions and retains finer luminance detail. Editor downsampling uses fractional source coverage in place of the fixed neighbourhood filter used by thumbnails. The editor caches the calibrated samples for slider updates. The DNG supplies all rendered pixels. Regional matching cannot exactly reproduce local contrast, multi-frame noise reduction or scene motion.

When supported, the app requests the same uncorrected sensor geometry for both streams with video stabilization off. It records the physical sensor's usable crop and centers the preview aspect ratio within it. The editor and JPEG export use the recorded crop after decoding, while the complete DNG remains available for export.

On a Pixel, frame a static scene with a backlit window. Use Daylight and Marigold and check **Photo details** for **Colour and tone from viewfinder** or **Colour and tone from still frame**. Compare window edges, room brightness, and shadow colour with the live view and exported JPEG. Repeat in daylight and under indoor light with skin tones. Confirm smooth preview motion, a quick shutter, and correct fallback behaviour after a rapid EV adjustment. The Pixel's local processing can still differ from single-frame RAW development.

## Development pipeline

- **LibRaw 0.22.3** unpacks the CFA DNG, uses embedded black and white levels, white balance and colour matrices, and develops into 16-bit linear ProPhoto D65. Full-resolution Bayer rendering requests AHD demosaicing and highlight blending. Smaller editor previews can use half-size decoding. For Bayer DNGs with compatible single-plane OpcodeList2 gain maps, the renderer corrects lens shading between black-level subtraction and white balance. It reserves processing headroom for corrected highlights and restores that scale in linear RGB.
- The renderer works in floating point through linear sRGB conversion, editing exposure, the colour and tone controls, a continuous highlight shoulder, and hue-preserving gamut compression. Version 5 compensates for the highlight headroom LibRaw reserves during white balance using the inverse of its normalized green multiplier, bounded to 1–4×. The gain applies before tone mapping. Shadow chroma smoothing uses horizontal and vertical neighbours with reduced weight across edges.
- **libjpeg-turbo 3.1.3** writes conventional 8-bit sRGB JPEGs at quality 96 with full chroma sampling. It encodes one scanline at a time. Each export develops the immutable DNG using the selected recipe.

| Look | Rendering at full strength |
| --- | --- |
| Daylight | Neutral whites, restrained saturation, gentle contrast and no added grain |
| Marigold | Warm highlights, softer greens, lifted blacks and fine grain |
| Linen | Lower contrast, subdued colour with red separation and a soft shoulder |
| Postcard | Pronounced shadows, rich reds and blues, restrained greens |
| Slate | Cool shadows, subdued blues and greens, earthy reds |
| Alpine | Selective green and blue saturation with a gentler response for reds |
| Silver | A 30/58/12 channel mix, pronounced tonal separation and luminance grain |

These are original, film-inspired profiles. The native table in `film.h` drives both JPEG paths, the editor and the Android 13+ shader. Each profile adjusts the neutral linear RGB image with a tone curve, separate shadow and highlight balance, selective primary saturation and shadow chroma attenuation. Near the gamut limit all three colour differences compress together to preserve hue. Detail comes from the DNG with the same edge-aware noise treatment across looks. There is no extra sharpening. Silver's colour filter shifts the weights towards red or blue while keeping their sum at one.

Grain is deterministic, neutral across channels and strongest in the midtones. It scales with strength. The finder omits grain to keep live frames stable. Viewfinder matching still depends on the quality of the camera's neutral reference.

LibRaw was chosen for its mature CFA/DNG decoding, calibration metadata, supported Bayer development, and manageable NDK integration. Adobe's DNG SDK is a candidate if a real Pixel sample needs additional opcode, gain-map, or profile support. This build does not run the Adobe DNG SDK or implement geometric lens correction beyond the sensor crop. Check corner colour and brightness on the Pixel before judging Daylight. [Third-party sources and licenses](third_party/README.md)

## Host tests

The same native renderer builds and runs on Linux with CMake, Ninja, a C/C++ compiler, and Python 3.

```sh
cmake -S app/src/main/cpp -B build/host -G Ninja -DCMAKE_BUILD_TYPE=Release
cmake --build build/host
python3 tools/check_renderer.py build/host/fieldraw
```

The native test generates its own CFA DNG. It measures full-frame pixel errors with simulated opposing tints, exercises rotated and shifted references with a moving patch, and checks that unrelated regional data leaves the global rendering unchanged. It also checks the RGB percentile fit against a simulated colour and contrast change, a malformed reference fallback and deterministic calibrated exports. It checks byte-identical repeated JPEGs, distinct looks, adjustment changes from a single editor decode, strength-zero agreement, portrait orientation, full-resolution export, downscaled preview, JPEG input rejection, and preservation of the source DNG. JVM tests cover atomic capture publication, recipe replacement and reopen, interrupted captures, and deletion with an independent export.

## Measurement and Pixel verification

The Linux x86-64 host developed one generated 4000 × 3000 DNG into a full-size Natural JPEG in **2.02 s** with roughly **124 MiB** peak process RSS. Its 1280 × 960 Natural preview took **0.23 s**. These are single host measurements on synthetic data. The app reports shutter-to-DNG-save time and full-resolution development time for device testing.

On the Pixel 9 Pro, capture and export one DNG before starting the quality comparison. With a colourful subject in the live viewfinder, switch between all seven looks in both orientations. Check that the colours change without losing the preview or shifting the frame, and that the selected look opens in the editor. In the editor, drag colour, tone, and strength slowly in both directions and check that the image follows without waiting for your finger to lift. Confirm the selected sensor ID, DNG dimensions, orientation, and capture metadata in an external editor. Reopen a photo after relaunch and compare the DNG before and after editing by checksum. Verify that JPEG and DNG exports open outside the app.

Walk the same scenes with the Pixel camera app and Velveta. Use the same main-camera framing, comparable metering points, and the same viewing brightness.

| Scene | Compare at normal viewing size and 100% |
| --- | --- |
| Daylight | Neutral grey, believable foliage, fine detail, and texture rather than edge halos |
| High contrast | Highlight hue and roll-off, shadow separation, and corner colour |
| Portrait | Skin hue, specular highlights, and texture in hair and skin |
| Indoor or mixed light | White balance, shadow chroma noise, and whether movement remains sharp |

A host check with a Pixel 9 Pro indoor DNG produced 3072 × 4080 JPEGs in 3.1–4.1 seconds across the four looks. The 723 × 960 editor preview took 234 ms to prepare and averaged 81 ms per adjustment in the same host test. The source checksum matched after export. Two looks across versions 1–4 reproduced the previous renderer's JPEG bytes at 47% strength on this sample.

Record several capture and full-resolution render times per lighting condition. Real Pixel RAW capture, camera-session compatibility, physical orientation, memory use, and image quality against the Pixel JPEG remain unverified in the workspace.
