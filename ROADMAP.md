# Velveta Camera roadmap

## Next milestone

- [ ] Validate the combined app on the Pixel 9 Pro. Confirm that AE/AF lock holds during RAW capture, a tap releases it, existing DNGs reopen after the update, and exported JPEG framing matches the viewfinder in both orientations. Check direct JPEG capture and camera handoff on the [fallback path](README.md#pixel-9-pro-checklist).

## Velveta looks

Use the film references as creative starting points. Judge the results on the same RAW scenes across the viewfinder, editor and JPEG export.

| Look | Inspiration | What to check on a photo walk |
| --- | --- | --- |
| Daylight (default) | Fujifilm Provia 100F | Balanced colour, neutral whites and believable contrast in mixed light |
| Marigold | Kodak Gold 200 | Golden sunlight, cheerful yellows and gentle blacks without orange shadows |
| Linen | Kodak Portra 400 | Soft highlights, pastel colour and natural skin across different complexions |
| Postcard | Kodachrome 64 | Rich reds, deep blues and crisp shadow separation in travel scenes |
| Slate | Fujifilm Classic Chrome | Cool shadows, earthy reds and restrained foliage in street scenes |
| Alpine | Fujifilm Velvia 50 | Luminous greens and blues with detail in saturated landscapes |
| Silver | Ilford HP5 Plus | Separated greys, textured midtones and a useful red/blue filter |

- [ ] Compare all seven at 0%, 50% and 100% strength on the Pixel 9 Pro. Include portraits, foliage, backlit windows and night scenes. Check that older photos still reopen and restore their original look.
- [ ] Tune the collection from matched samples before adding more choices. Keep the old renderer during evaluation.
- [ ] After sign-off, retire all four previous looks and remove their rendering code. Map Natural to Daylight, Warm to Marigold, Muted to Slate and Monochrome to Silver. Verify both capture and edit recipes, invalidate obsolete caches and preserve DNGs, adjustments and exported JPEGs.

## Future look ideas

| Candidate | Inspiration | What it would add |
| --- | --- | --- |
| Neon | CineStill 800T | Tungsten-balanced nights and restrained halation around bright lights |
| Evergreen | Fujifilm Superia 400 | Everyday colour with distinctive greens and cool shadows |
| Vermilion | Kodak Ektar 100 | Fine grain and saturated reds for bright daylight |
| Carbon | Kodak Tri-X 400 | Punchier monochrome with coarser grain |
| Pearl | Fujifilm Acros 100 | Delicate monochrome with smooth gradations and very fine grain |

## Planned shooting controls

- [ ] **Zoom and lens shortcuts.** Add thumb-reachable focal-length presets within the camera's supported zoom range. Verify which physical rear lenses the Pixel exposes before offering direct lens selection.
- [ ] **Rule-of-thirds grid.** Add an optional overlay aligned to the saved JPEG frame in portrait and landscape.
- [ ] **Flash.** Offer off, auto, and on when the rear camera supports flash.
- [ ] **Self-timer.** Add a short, cancellable countdown for tripod shots.
- [ ] **White balance.** Add daylight, cloudy, and tungsten presets and a white-balance lock where the camera supports them.

## Later candidates

- **Manual shutter speed, ISO, and focus distance.** Revisit after the automatic shooting workflow has been tested on the Pixel. Use the camera's reported capabilities to determine which controls are available.
