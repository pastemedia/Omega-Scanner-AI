# ScanAI 0.9.1 audit

The focus of this preview is protecting print on wrinkled pages and making it easier to inspect the result before saving. All changes run offline. The six OCR models and the camera geometry network are unchanged. The image measurements below come from synthetic pages processed on desktop with the app’s Kotlin code and OpenCV 4.10. The Android build uses OpenCV 4.12. These fixtures helped guide development and do not estimate accuracy on real camera captures.

## Corrections and remaining limits

### Tables and tilt

ScanAI now looks for long straight rules, repeating printed strokes and persistent gaps between independent columns before changing the shape of the page. It can still rotate a tilted page even when the lines are straight. A regression check covers short tilted lines with wide margins, where too strict a stroke count prevented rotation in an intermediate build.

| Flat page layout | Cases | False bends in 0.9 | False bends in 0.9.1 |
|---|---:|---:|---:|
| Ruled tables | 45 | 14 | 0 |
| Tilted ruled tables | 135 | 27 | 0 |
| Unruled tables | 45 | 13 | 0 |
| Decorative waves | 20 | 13 | 0 |
| Total | 245 | 67 | 0 |

The count measures nonlinear changes after Smart lighting. Testing just the curvature stage on the raw drawings gave 65 false bends in 0.9 and zero in 0.9.1. Whole-page rotation is separate. All 135 tilted tables in 0.9.1 had the intended angle to within 0.1°. Of the 110 upright examples, two unruled tables and three decorative patterns still rotated unnecessarily. This can happen when the spacing of cells or the pattern resembles tilted text.

The new check is deliberately conservative. In a separate test of the curvature stage on intentionally bent tables, it attempted correction on 11 of 12 ruled examples but only one of nine unruled examples. If a page has several columns with different baselines, the app may leave the bend alone.

### Ink and folds

The 0.9 filter could wash out a pale line running across a crease. The new lighting estimate checks how a slope continues beyond its center and looks along a likely crease to distinguish crossing ink from paper. A 6-pixel gray rule across a simulated fold previously turned white at the crossing. Its center is now gray at 179 out of 255. The Android regression test also checks a softened 10-pixel rule on flat and folded pages in both orientations.

| Repeated synthetic test | 0.8 | 0.9 | 0.9.1 |
|---|---:|---:|---:|
| Mean darkness of blank paper inside folds, 24 cases | 54.15 | 0.98 | 1.74 |
| Mean per-page 95th percentile of fold darkness | 101.79 | 7.67 | 11.79 |
| Faint print contrast, 24 cases | 118.41 | 118.43 | 118.41 |
| Gray row darkness on three folded forms, target 53 | 8.12 | 44.45 | 44.53 |
| Deviation from straight text, 18 cases | 5.60 px | 0.45 px | 0.45 px |

Zero darkness means white. Preserving more ink can leave a visible crease. In the hardest example, overlapping creases from seed 149183, the mean darkness in the fold rose from 1.72 to 11.10. Heavy blur can still cause ink loss. All 12 flat controls were pixel-identical to 0.9. Turning **Smooth wrinkles** off reproduced 0.8 on all 18 examples from seed 149183. On those 18 pages with correction on, the median desktop CPU time rose from 115 ms per page in 0.9 to 136 ms in 0.9.1. Each image was processed three times and the median was used. This test excludes decoding and writing files. Phone performance will vary.

The perspective checks retained 288 of 288 edge marks with 70 correct automatic crops on 72 simulated photos. Both misses were pale sheets against pale backgrounds. All six negative controls were rejected. The two standalone photo controls remained unchanged.

The separate 64-page desktop OCR test matched the previous totals. English had zero errors in 1,342 characters, Bengali zero in 960 and direct Meitei Mayek five in 20,183. This comparison does not measure recognition on real folded documents.

## Review and storage

- **Zoom** or a double tap magnifies the review. Pinch to adjust the view up to 6× and drag to pan. The view stays in place when comparing wrinkle correction. **Fit** restores the whole page. Magnification has no effect on the saved image.
- Short landscape windows put the controls beside the page. The library exposes a clear-search button and frees space for results when the keyboard opens. The camera remembers the Auto capture switch across rotation.
- A failed rename keeps the dialog open. The scanner stores the compressed page in a private temporary file during OCR, then moves it into place as part of saving the database entry. A failed transaction cleans up the new file. A sudden process stop between the move and database commit can still leave an unreferenced private JPEG.
- Startup cleanup targets recognized temporary capture, import, staging and sharing files older than 24 hours. It does not delete library photos based on age. Export important documents before uninstalling or clearing app data.

## Reproduce the layout check

Compile debug classes for the 0.9 source at commit 26a182a and set OLD_CLASSES to their directory. Use a separate checkout for 0.9.1. Install Pillow and DejaVu Sans, set OPENCV_JAR and OPENCV_NATIVE for matching desktop libraries and run with a JDK and the Gradle Kotlin standard library. Use a fresh layouts directory and the same PNGs for both versions.

```sh
./gradlew :app:compileDebugKotlin
python tools/layout_eval.py make layouts
python tools/layout_eval.py score layouts "$OLD_CLASSES" old-layout.json --smart
python tools/layout_eval.py score layouts app/build/tmp/kotlin-classes/debug new-layout.json --smart
```

Omit --smart for a curvature-only check. Use the wrinkle comparison commands in the 0.9 section of TESTING.md with the same three seeds to repeat the lighting and line checks.

## Android verification

All 59 JVM tests and 34 Android tests passed. The signed universal APK launched on an offline Android 9 x86-64 emulator. Its installed APK hash matched the universal download. The Android tests cover gray lines across folds, table geometry, tilted print, all five filters, import scaling, EXIF, database migration, the three printed scripts and searchable PDF export. A separate walkthrough on a pre-final 0.9.1 build used a 320 dp wide emulator. It exercised preview, zoom, switching wrinkle correction while magnified, returning to fit, saving a page with OCR and viewing the saved page in landscape.

Both development-signed APKs have the same signing certificate as 0.9. Both passed checks for packaged OCR model hashes, the camera network parameters, native architectures, 64-bit library alignment and absence of Internet permission. Android lint reported zero errors and two existing warnings covering Room annotation processing and the ARM-only configuration. The ARM64 APK has not been run on a physical phone. Camera capture, shutter behavior across rotation and difficult real sheets still need hardware testing.

# ScanAI 0.9 automatic wrinkle correction

## What Smart does

With **Smooth wrinkles** on, Smart checks a rectified page for narrow shadows missed by its usual lighting estimate. It looks for gradual brightness changes on neutral paper at a finer scale, up to 1,024 pixels on the longer side. Nearby slopes must agree before the app adjusts the local white point. A small morphological closing bridges ink strokes. The algorithm checks for sharp, paired edges across a form so a shaded row crossing a fold can keep its tone. It adjusts the light falling on the page without filling in letters.

After cleanup the app compares the rows of ink in 24 vertical strips. It fits a smooth displacement across the width and checks whether the corrected lines align better than both the original and a straight tilt. Both halves of the page need evidence from multiple lines. It rejects large jumps, such as mismatched columns of text. When a bend is supported, a single vertical remap corrects the bend and tilt together, fading to zero at the top and bottom edges. Coordinates are built in 64-row bands. Otherwise the usual straight-line deskew still runs. A page with no reliable paper reference bypasses both corrections.

The correction uses local image measurements. The camera geometry network and six OCR models are unchanged. Preview and save use the same corrected image, including for OCR and PDF alignment. Selecting a different filter or turning the switch off renders again from the source. Previously saved documents stay unchanged.

## Measured results

The desktop test ran the app’s compiled Smart processor on full-frame synthetic pages at 1,024 × 1,360 pixels. Development used seed 9081. The final comparison used three new seeds with varied folds, 149183, 550932 and 791683. These are 54 generated cases from the same scene families, with repeated layouts and some identical control artwork. The variations include typeface, size, bend, shadow depth, angle, width and position. They do not represent independent phone photos.

| Measurement | 0.8 | 0.9 |
|---|---:|---:|
| Mean darkness on blank paper inside folds, 24 cases | 54.15 | 0.98 |
| Mean of the per-page 95th percentiles of that darkness | 101.79 | 7.67 |
| Dark print contrast, 24 cases | 206.02 | 207.50 |
| Faint print contrast, 24 cases | 118.41 | 118.43 |
| Thin rule contrast, 24 cases | 154.69 | 156.64 |
| Gray row darkness, three folded forms, reference 53 | 8.12 | 44.45 |
| Stamp channel spread, six folded forms | 122.57 | 122.20 |
| Mean deviation from straight lines, 18 curved cases | 5.60 px | 0.45 px |
| Mean correlation with reference text, 18 curved cases | 0.901 | 0.957 |

Darkness is 255 minus brightness. Zero means white. The shadow metric uses pixels below 89% simulated fold illumination with no print in the surrounding 11 × 11 pixels. Contrast is the difference from nearby blank paper. Stamp channel spread is the largest RGB value minus the smallest and does not establish color accuracy. For curvature, the scorer matches small printed patches to the original in five paragraphs, removes linear tilt per paragraph, then takes the root mean square of the remaining vertical errors. Each case has equal weight in its group.

Shadow darkness improved on 21 cases and stayed the same on the three broad folds. All 18 curved cases improved. All 12 flat controls, including the ruled gray chart, matched 0.8 pixel for pixel. With the switch off, the 18 images from seed 149183 also reproduced the 0.8 output exactly. The median desktop CPU time across those 18 cases was 51 ms off and 103 ms on, using the median of three passes on each image. Phone performance may differ. The preview may take longer on a large page.

The original 72 simulated perspective photos still gave 70 correct automatic crops, the same two pale-on-pale misses and 288 visible edge marks. Both standalone photo controls in the lighting test were unchanged. The separate 64-page OCR regression set matched the 0.8 error counts. English and Bengali had zero character errors in 2,302 characters. Direct Meitei Mayek had five errors in 20,183 characters. Those OCR pages are separate from the new wrinkle examples. This test does not establish increased OCR accuracy on wrinkled documents.

## Limits and manual checks

A single photo cannot show text hidden inside a fold. Narrow dark creases can leave traces. Gray rows may lighten, and curves near the edges may remain. Sparse pages, competing bends, multi-column layouts and tightly bound books may not have enough consistent lines for geometric correction. Color-critical artwork, ruled originals and documents with faint markings deserve a comparison with **Original**.

1. Capture or import an upright test page with a light fold across print. Choose **Smart**, leave **Smooth wrinkles** on and tap **Preview page**.
2. Toggle the switch on the review screen. Check faint strokes, digits, colored stamps, gray backgrounds and all four margins. Choose the better image before saving. Compare **Original** for diagrams.
3. Select the printed language. Save the page and export a searchable PDF. Verify a word across the fold and check the position of its text selection. Repeat with a flat page.
4. For hard creases, flatten the sheet gently and use diffuse light before scanning again.

## Reproduce the synthetic comparison

Use Python with NumPy, SciPy, Pillow and DejaVu Sans and Serif fonts. The Java adapter needs a JDK, Kotlin standard library, and a matching desktop OpenCV Java jar and native library. Set OPENCV_JAR and OPENCV_NATIVE to their paths. The test used OpenCV 4.10 on desktop. Android uses 4.12. Set OLD_CLASSES to the compiled debug classes from commit 195636b. Run from the 0.9 project in a fresh output directory.

```sh
./gradlew :app:compileDebugKotlin
for seed in 149183 550932 791683
do
  pages="wrinkle-tests/$seed"
  python tools/wrinkle_eval.py make "$pages" --seed "$seed" --vary
  python tools/wrinkle_eval.py process "$pages" "$OLD_CLASSES" "$pages/old"
  python tools/wrinkle_eval.py process "$pages" app/build/tmp/kotlin-classes/debug "$pages/new"
  python tools/wrinkle_eval.py score "$pages" "$pages/old" "$pages/new"
done
```

## Android verification

All 53 JVM tests and 29 Android tests passed. The signed universal preview upgraded 0.8 on an offline Android 9 x86-64 emulator and launched without a default network route. Tests covered bending plus tilt, flat and conflicting lines, top and bottom margin marks, a crease across a faint rule and stamp, other filters, perspective correction, all three printed scripts, database migration and searchable PDF export. The 18 preview outputs for seed 791683 also matched the debug outputs on desktop.

Both APKs passed signature, architecture, model and manifest checks. The optional ARM64 build was inspected but has not been run on an ARM phone. Lint reported zero errors and two existing warnings for Room annotation processing and the optional ARM-only build. Testing with real creased sheets on phone cameras is still needed.

# ScanAI 0.8 perspective correction

## What the measurements mean

Photographing a rectangle at an angle makes the far edge shorter and can compress one dimension. Even a perfectly straightened page can look stretched if the output proportions are wrong. The new estimator infers the page's width-to-height ratio before the scanner warps the original pixels.

These tests cover flat printed sheets. They do not establish equivalence to a calibrated scanner, optical resolution, color accuracy or reliable physical dimensions on a phone. Curled book pages, lens distortion, motion blur, glare and cropped photos can defeat the model. If the paper and desk look alike, check the outline and use the corner handles. A4, Letter and Legal are shape overrides, with no guarantee of physical print size. Use Original for color-critical material.

## End-to-end comparison

The final test used 72 simulated photos with known corners and sheet proportions, plus six controls without a visible sheet. It was generated with seed 91457203 after the perspective model was trained. The geometry code was fixed before scoring this set. Later changes to Smart cleanup were driven by the separate A4 chart. Rerunning the final build produced the same geometric results. The first 72 photos, seed 8130421, were used for detector development and are reported separately.

| Final test | 0.7 | 0.8 |
|---|---:|---:|
| Correct automatic outlines | 70/72 | 70/72 |
| False crops on printed controls | 0/6 | 0/6 |
| Mean corner distance on detected sheets | 3.03 px | 1.55 px |
| Worst corner distance on detected sheets | 15.07 px | 1.97 px |
| Mean aspect error, same 70 sheets | 6.31% | 0.28% |
| 90th percentile aspect error, same 70 sheets | 18.07% | 0.61% |
| Mean aspect error, all 25 views at 30° or steeper | 13.55% | 0.48% |
| Mean aspect error including both missed crops | 8.32% | 2.45% |
| Median aspect error including both missed crops | 3.40% | 0.16% |
| Visible registration marks, all pages | 287/288 | 288/288 |

The scanner missed the same pale portrait sheet and pale receipt on a light desk in both versions. These remain full-frame images until manual cropping. The uncropped receipt alone had a 150.66% aspect error. The worst 0.8 error on an automatically cropped sheet was 3.42%. The separate live luma path also found 70/72 and rejected all six controls on both versions. This is a desktop simulation of the camera buffer.

A hit requires all four predicted corners to be within 3% of the image short side from the correct points. Aspect error is 100 times the absolute difference between the output ratio divided by the true ratio and one. Metrics use the final Smart image including any text deskew. At least two pixels of teal ink must survive within a window near each projected registration mark. This test checks visibility only. Marks also remain visible on full images when detection fails.

Both sets have 24 portrait pages, 24 landscape pages and 24 receipts, with lighting gradients, blur, noise, JPEG compression, wood patterns, clutter, shadows and pale desks. All examples are synthetic. The test calls the app's compiled Kotlin detector and Smart processor with a desktop bitmap adapter, OpenCV 4.10 and no EXIF hint. Android uses OpenCV 4.12. Desktop numbers cannot predict speed, battery use or real-world accuracy on your phone.

## Training the perspective model

The 6 → 16 → 8 → 1 neural network learns to predict log focal length in units of the long image side. It has 257 learned coefficients including biases. It does not infer text or invent missing content. The weights live in CameraWeights.kt and run with Kotlin math offline. The six OCR files are unchanged.

- Starting from 260,000 simulated projections of random rectangles, 138,135 valid views were retained. Training used 124,321 and early-stopping validation used 13,814. The trainer ran for 57 epochs and restored the best validation weights. Variations include focal length, rotation, tilt, viewing distance, offsets in the optical center and corner noise. No photos or user documents were used in fitting.
- A unit-square homography gives the two page directions. Orthogonality constrains focal length, but a near-parallel pair of edges makes direct division unstable. The network uses the magnitudes of the two perspective terms, their product, the signed angle term, a bounded focal estimate and the shortest projected side. The app also considers a consistent 35 mm equivalent focal length from EXIF, when available. The metric page ratio comes from the lengths of the two recovered 3D directions. Implausible geometry falls back to the previous edge-length estimate.
- On 21,183 separate simulated projections with noisy corners, median aspect error was 7.06% with the previous estimate, 1.34% with a fixed focal length and 0.48% with the network. The 90th percentile fell from 33.46% with edge lengths to 3.96% with the trained network. This isolates the model equations in Python before Android safeguards and rounding. It does not measure page detection.
- The deployment check verified all 257 coefficients inside both APKs. The compiled Kotlin estimator matched NumPy on all 21,183 projections to within 2 × 10⁻¹³ in normalized focal units. Running the complete Kotlin aspect calculation, including input rounding and fallback checks, gave median error 0.48% and 90th percentile error 4.02% on these projections.
- Repeating training in the same environment reproduced CameraWeights.kt byte for byte. Training used NumPy 2.3.5 and scikit-learn 1.8.0. Different library versions and CPUs can affect optimization.

## Edge and cleanup checks

The still detector searches at a 720 pixel long edge and retries at up to 1,080 pixels on a miss. A lighting estimate from the frame corners can separate pale paper from a smooth background gradient. A bounded line search recovers interrupted edges. Full-resolution refinement fits up to 64 profiles per side and validates support near both ends. It runs only on automatic proposals. If refinement is unreliable, the previous coarse outline is kept. The live luma analysis stays capped at 640 pixels. Manual corners and Full page remain available.

- On the development photos, hits rose from 69/72 to 72/72. All six controls were rejected. The existing crop suite remained at 18/18 sheets and 8/8 controls on both paths.
- On a separate development stress set of broken borders, interruptions and difficult shadows, still-image hits rose from 9 to 18 of 20, live luma from 12 to 18. Both 0.8 paths rejected 10/10 controls, up from 8/10. Two difficult sheets were still missed.
- Smart cleanup now keeps broad printed fills from serving as their own white reference. It excludes shadow bands connected to the page boundary and checks for thin strokes before reducing the contrast boost. Across eight cleanup charts, mean color error (ΔE76, lower is better) for the printed color panel improved from 12.96 to 8.92. Marker error improved from 8.05 to 7.16. Stamp error stayed at 8.73. The two photo controls were unchanged and the eight-chart text-block error rate stayed at 0.097%.
- On the existing OCR regression pages, automatic Smart recognition again made five errors in 20,183 Meitei Mayek characters, zero in 1,342 English characters and zero in 960 Bengali characters. These checks used already framed inputs to isolate cleanup from changes to camera geometry.

## A4 test chart

Print the supplied A4 sheet at actual size. Measure the 100 mm ruler on the print, then photograph it straight on and at an angle. Check all four crosshairs, grid spacing, the outer circle, color patches and small type in the saved scan. A printer or PDF reader can scale the page. Use the reference print for comparison.

For the included simulated photo, the 300 dpi reference render was projected at 35.34° tilt onto a 2,400 × 3,200 image, with blur, a lighting gradient and compression. The automatic result measured 1,829 × 2,588 with 0.049% aspect error. The largest corner error was 1.66 pixels. An ellipse fit on the Smart image measured the outer circle at 348.57 × 348.77 pixels. The ratio of opposite crosshair separations was within 0.034% of the intended ratio. Gray patch centers remained in increasing order, although the two palest patches were nearly indistinguishable.

The searchable sample PDF uses the compiled app exporter with a desktop Android adapter and unedited OCR. The chart includes a grid and fine rules that resemble characters. Small labels, ruler numbers, line patterns and reading order contain OCR errors. The raw recognized text differs from the source PDF text by 192 edits in 1,088 characters after whitespace normalization. This includes reading-order differences. Compare the visible image with the original before relying on text search. A 300 dpi input render does not establish 300 dpi of resolved camera detail.

## Reproduction

Run from the source root with Python 3, NumPy, scikit-learn and Pillow. Scoring also requires a built Android project, a JDK and desktop OpenCV Java bindings. Set OPENCV_JAR and OPENCV_NATIVE to the matching jar and native library. Put the latter's dependencies on the system library path. Use fresh output directories.

```sh
python tools/train_perspective.py /tmp/scanai-camera
cmp /tmp/scanai-camera/CameraWeights.kt app/src/main/java/org/scanai/CameraWeights.kt
./gradlew testDebugUnitTest assembleDebugAndroidTest lintDebug assemblePreview
classes=app/build/tmp/kotlin-classes/debug
python tools/perspective_eval.py /tmp/scanai-test --seed 91457203
python tools/score_perspective.py /tmp/scanai-test "$classes" /tmp/scanai-scored
python tools/edge_stress.py /tmp/scanai-stress
python tools/crop_eval.py score /tmp/scanai-stress "$classes" /tmp/scanai-edges
```

## Android verification

The signed preview APKs use version code 10, package org.scanai and the same development signing certificate as 0.7. Both passed signature checks and ABI checks, with the six OCR hashes verified and no internet permission. The universal APK contains ARM64, ARMv7 and x86-64 libraries. All 53 JVM tests passed. Android lint reported zero errors and the existing two warnings about kapt and optional ARM-only packaging.

An upgrade from 0.7 to the first 0.8 preview succeeded offline. After the cleanup revision, all 25 Android instrumentation tests passed with the final signed universal APK on an Android 9 x86-64 emulator without a default network route. The app launched offline. The suite covers oblique sheets, corner marks, interrupted edges, a lighting gradient, gray patches, OCR, migration and searchable PDF export. The ARM64 APK received package checks only. Physical phone and scanner comparisons remain outstanding.

# ScanAI 0.7 training and performance

## Printed Meitei Mayek

ScanAI 0.7 updates both native-script models and keeps all six OCR models in the APK. Smart cleanup and the automatic reader ran on the same synthetic pages in 0.6 and 0.7. A character error is an insertion, deletion or substitution of a Unicode code point after NFC normalization and whitespace collapsing. An exact page has no such errors. A digit error compares just the native digit sequences in reading order.

| Test | 0.6 | 0.7 |
|---|---:|---:|
| Errors on 24 previously used prose pages, 13,570 characters | 4 | 2 |
| Errors on 20 new pages of sample records, 6,613 characters | 9 | 3 |
| Total errors over 20,183 characters | 13 | 5 |
| Character error rate | 0.0644% | 0.0248% |
| Pages matching the reference exactly | 32/44 | 40/44 |
| Native digit errors | 1/1,265 | 0/1,265 |
| Errors in the Fast pass before retries | 83 | 57 |
| Pages requiring a second pass | 20 | 18 |

The new test has 280 unique lines containing numbers, dates, parentheses and punctuation in two weights of Noto Sans Meetei Mayek at 21–45 pixels. It includes shaded, tilted, blurred, worn and clean pages. The older set has 405 distinct lines. Neither set was used to choose these model weights. Some words and typefaces recur across sets. The older set was used when developing Smart cleanup in 0.6. These tests do not estimate real-world accuracy. All results use synthetic single-column print. The five remaining errors involve vowel signs and question marks. Review important names, punctuation and numbers.

Smart cleanup matters. Without it, single-block desktop Tesseract made 1,300 errors with Fast and 1,211 with Deep on the 6,613-character document set. The corresponding 0.6 counts were 1,348 and 1,225. These raw, single-pass measurements omit the automatic reader's retries. On the separate Smart regression set of 10 English and 10 Bengali pages, the automatic reader matched all 2,302 characters. Those four models are unchanged.

## Training and validation

We verified that integer exports of the two 0.5 float checkpoints exactly reproduced the 0.6 Mayek files. Both LSTM networks continued for 4,800 iterations at learning rate 0.00035. The first training pool contained 6,144 generated lines of small print, vowel and final-letter combinations, numbers, punctuation and varied print quality. Because no Fast candidate met the previous validation limits, the Fast network then continued for 2,400 iterations at 0.00030 on 2,048 additional clean lines mixed with 1,792 lines from the first stage. No user documents were used. None of the 8,192 distinct new training lines matched any of the 1,408 development lines or 685 page test lines.

Evaluate integer exports every 1,200 iterations in the first stage and 800 iterations in the second. A candidate can lose at most 0.10 percentage points on each of the three older validation sets. Give equal weight to the two new sets as a group and the three legacy sets as a group. Keep the lowest eligible score, including the old model as a fallback. The Fast checkpoint came from the second stage at 1,600 additional iterations, or 6,400 total beyond 0.6. The selected Deep checkpoint was at 4,800 iterations.

| Development set | Fast 0.6 | Fast 0.7 | Deep 0.6 | Deep 0.7 |
|---|---:|---:|---:|---:|
| Printed text, 384 lines | 0.734% | 0.415% | 0.418% | 0.185% |
| Numbers, 256 lines | 2.067% | 0.546% | 1.362% | 0.333% |
| Clean print, 128 lines | 0.297% | 0.318% | 0.269% | 0.195% |
| Degraded print, 384 lines | 1.002% | 0.760% | 0.640% | 0.568% |
| Punctuation, 256 lines | 0.583% | 0.389% | 0.199% | 0.229% |

These values are the BCER reported by Tesseract lstmeval. Lower is better. Fast lost 0.021 percentage points on clean print, and Deep lost 0.030 on punctuation. Both retrained models have the original alphabet. Together they occupy 201,478 bytes.

Use the accompanying training kit's `parents` folder or the 0.5 kit's `checkpoints` folder. Use a fresh output directory for each run. Install Tesseract 5.5 training tools, Pillow with RAQM, NumPy and Noto Sans Meetei Mayek Regular and Bold. The starter files must reproduce the original 0.6 digests. Use the preserved float trainers to continue training. The Android integer assets are for inference.

```sh
python tools/train_print.py /path/to/parents /tmp/scanai-print
python tools/mayek_documents.py /tmp/scanai-records
python tools/mayek_holdout.py score /tmp/scanai-records /tmp/scanai-print/selected/tessdata /tmp/scanai-fast
python tools/mayek_holdout.py score /tmp/scanai-records /tmp/scanai-print/selected/accurate/tessdata /tmp/scanai-deep
(cd app/src/main/assets && sha256sum -c models.sha256)
```

The training kit includes the generators, pre-training and selected checkpoints, model exports, test images, transcripts, per-page measurements and desktop adapters. The app's compiled Kotlin runs with Java2D, Linux OpenCV 4.10 and Tesseract 5.5 for the automatic comparison. The separate two-page sample uses document-12 and page-17 with unedited OCR text. All 152 extracted words matched the source text.

## Code performance

- Smart verifies the whole page before switching to a single grayscale channel. Even a small colored mark between exposure samples keeps the color path active. Flat white-point maps use a lookup table. All 57 Smart comparisons matched 0.6 pixel checksums, including mixed color charts and photos.
- Full Smart cleanup and deskew on 44 grayscale fixtures (24 Mayek prose pages, 10 English and 10 Bengali) averaged 35.27 ms per page, down from 52.17 ms. This is single-thread desktop CPU time, averaging per-page medians over five interleaved runs per version. It excludes file I/O and OCR. Additional peak resident memory during enhancement alone on a synthetic 2,598 × 3,464 grayscale input fell from 34.5 MiB to 16.7 MiB.
- The strip planner reads up to 32,768 pixels at a time for standard page widths and stops counting after confirming three dark pixels and their outer bounds. On a synthetic 2,480 × 3,508 page it requested 270 bitmap reads instead of 3,508. Median desktop CPU time for that step went from 24.66 to 10.30 ms in 21 timed runs. The nine strips and the output of 65 additional randomized cases matched the previous planner.
- A failed enlargement reuses the original Deep result when one is available. A Fast attempt can still fall back to full-size Deep OCR. Partial strips never replace a full reading.

These are measurements of individual processing stages. Phone speed, battery use and the effect of real camera noise remain unverified.

## Android checks for 0.7

Both preview APKs use version code 9, contain six verified model files and omit the internet permission. They share the development signing certificate used by 0.6. All 48 JVM tests passed. Android lint reported no errors and two existing warnings about kapt and the optional ARM-only build. The ARM64 package received signature, model, ABI and ELF alignment checks. Physical-device testing is still needed.

All 17 Android instrumentation tests passed on an Android 9 x86-64 emulator after installing the signed universal APK over 0.6. There was no default network route, and the app launched offline. Tests covered colored marks between sampled rows, Mayek text coordinates on large pages, page detection, library migration and searchable PDF export.

# ScanAI 0.6 scan quality and evaluation

## Page boundaries

Both versions ran on the same 18 generated photographs and eight controls. The desktop adapter runs the app's compiled Kotlin photo detector and the preview detector on an independently generated padded luminance buffer. Each of the four corners must be in the correct order and within 3% of the shorter image side, or 36 pixels. The test images are 1,200 × 1,600 pixels or the landscape equivalent.

| Test | 0.5 | 0.6 |
|---|---:|---:|
| Still photos within tolerance | 14/18 | 18/18 |
| Preview frames within tolerance | 14/18 | 18/18 |
| Correctly rejected controls, both paths | 8/8 | 8/8 |
| Largest corner error among successful photos | 19.0 px | 4.9 px |
| Largest corner error among successful preview frames | 18.6 px | 2.1 px |

The previous photo detector missed pale wood and a cluttered desk. Two shadowed pages were outside tolerance. The controls include an empty desk, printed borders, dense text, a blank page, lines and tables. The updated detector fits lines to sample points on each side. Still photos move the crop approximately one detection pixel inward to reduce visible desk fringes. Always check print that comes very close to a page edge. The perspective correction estimates the aspect ratio from both pairs of sides. Exact page dimensions require a known reference.

## Lighting and print

Eight 1,152 × 1,536 variants of one generated test chart simulate warm and cool light, a lighting gradient, a fold, uneven shade, compression, noise and blur. The measurements below use full-frame Smart output. Brightness and local contrast use a 0–255 scale. Background variation is the standard deviation of blank paper brightness. Color cast is the mean difference between the largest and smallest RGB channel values on blank paper. Lower color errors indicate closer agreement with the original chart.

| Mean over eight charts | 0.5 | 0.6 |
|---|---:|---:|
| Paper brightness | 249.43 | 254.70 |
| Paper color cast | 15.75 | 0.07 |
| Background variation | 2.63 | 1.49 |
| Dark text contrast | 216.34 | 218.11 |
| Faded text contrast | 63.96 | 125.13 |
| Fine rule contrast | 122.42 | 160.73 |
| Red and blue stamp error ΔE76 | 12.31 | 8.73 |
| Highlighter error ΔE76 | 9.56 | 8.05 |
| Embedded photograph error ΔE76 | 19.78 | 12.96 |
| Single-thread desktop CPU time | 51.5 ms | 63.8 ms |

Both standalone photo controls kept their original pixels in 0.6. Smart can still change photos and paper tints. Use Original when color fidelity matters. CPU time is the mean of per-chart medians of five runs excluding image decoding and encoding. A separate 2,598 × 3,464 desktop test completed the full-frame and perspective paths. The high-resolution path can require substantially more memory.

On the chart's eight-line English block alone, desktop Tesseract PSM 6 made 976 errors in 2,064 characters with 0.5, largely from skipping the four faded lines. With 0.6 it made two errors. This test uses repeated text and a single pass. It measures readability of this specific design. The app also performs layout selection and retries.

The app's Smart and automatic OCR path matched all 2,302 reference characters on 10 English and 10 Bengali generated pages. On the 24 Mayek pages below, the new result was four errors out of 13,570 (20 exact pages), compared with two errors previously (22 exact pages). All six OCR models are unchanged. The image sets were used while tuning the filter. These desktop checks use OpenCV 4.10 and Tesseract 5.5, and cannot predict real camera accuracy, capture speed, memory use or battery life on a phone.

## Reproduce the image checks

Build the debug Kotlin classes with Gradle. Use Python 3.10 or newer, NumPy, Pillow, SciPy, scikit-learn, DejaVu Sans, a JDK compatible with the desktop OpenCV jar and its matching native library. The cleanup generator reads two local scikit-learn sample photographs. The optional OCR measurement uses desktop Tesseract and the bundled English model. Set `OPENCV_JAR` and `OPENCV_NATIVE` to the two OpenCV files. Make the native dependencies available to the loader. Pass `--kotlin` if the Kotlin 2.0.21 standard library is outside the usual Gradle cache. Use new output directories. Reuse the generated inputs across versions and check the fixture hashes in each scores.json.

```sh
./gradlew testDebugUnitTest
python tools/crop_eval.py generate /tmp/scanai-photos
python tools/crop_eval.py score /tmp/scanai-photos app/build/tmp/kotlin-classes/debug /tmp/scanai-crops
python tools/cleanup_eval.py generate /tmp/scanai-charts
python tools/cleanup_eval.py score /tmp/scanai-charts app/build/tmp/kotlin-classes/debug /tmp/scanai-clean --repeat 5 --ocr
```

The separate one-page sample PDF uses the synthetic window-shadow scene, automatic detection, Smart correction, 96-quality JPEG encoding, English OCR and the app's PDF export code on desktop adapters. The PDF kept the 1,006 × 1,452 JPEG. All 202 extracted words matched the 23 source lines after collapsing whitespace. The side-by-side comparison PDF uses the same automatic scans for its right-hand pages and a separate comparison layout.

## Android verification for 0.6

All 45 JVM tests and 16 Android instrumentation tests passed. The Android 9 x86-64 software emulator updated in place from 0.5 to the signed universal 0.6 APK with no network route. The app launched offline. The tests covered broken edges, rejection of a printed grid, warm paper, faint lines, stamps, a dark photo, a 1,700 × 800 JPEG decoded to 1,200 × 565 before rotation, all three OCR languages, searchable PDF export and library upgrades. Lint reported no errors and two warnings for kapt and optional ARM-only packaging. Both signed preview APKs use the same certificate as 0.5, contain the six expected model files with verified SHA-256 digests, and omit the internet permission. The ARM64 APK received package checks only. Test auto capture, crop placement, the drag magnifier, speed and memory pressure on physical phones before a production release.

# ScanAI 0.5 training and evaluation

Both printed Meitei Mayek models were retrained. Recognition remains offline and uses the same alphabet. The supported input is upright, single-column modern print with native digits. Handwriting, historical letters, mixed scripts, Western numerals and unfamiliar typefaces still require manual review. Use **Smart** on photographs. No user documents were used for training.

## Results on pages kept out of training

These are desktop regression tests on synthetic print. The two versions received identical images. Error counts are character insertions, deletions and substitutions over 13,570 Unicode code points after NFC normalization and whitespace collapsing. Percentages are pooled across all 24 pages. They do not estimate accuracy on real photographs.

| Recognition path | 0.4.1 errors | 0.5 errors | Exact pages in 0.5 |
|---|---:|---:|---:|
| Smart cleanup and automatic OCR | 77 (0.567%) | 2 (0.015%) | 22 of 24 |
| Automatic OCR without cleanup | 2,517 (18.55%) | 2,122 (15.64%) | 11 of 24 |
| Fast model alone, original JPEG | 3,152 (23.23%) | 2,453 (18.08%) | 8 of 24 |
| Deep model alone, original JPEG | 2,571 (18.95%) | 2,123 (15.64%) | 10 of 24 |

The two remaining Smart errors both occurred on faint pages. All 47 native reference digits survived the Smart workflow in sequence, with no extra native digits. On unprocessed JPEGs, 1,990 of the new automatic errors came from the six faint pages, and 131 came from tilted pages. Inspect the preview and correct the crop and lighting before relying on text search.

The set contains 405 distinct lines in Noto Sans Meetei Mayek Regular and Bold with 21–53 pixel type, three page sizes and four conditions covering clean, blurred, unevenly lit and tilted pages. No complete test line matched the base or new training and development lines. Words and font families can overlap. The fixtures were fixed before candidate evaluation. The model selection rule below used line-level development sets only.

The automatic comparison ran the compiled Kotlin OfflineReader against Tesseract 5.5.0 via a Linux desktop adapter with Java2D bitmap scaling. The Smart comparison ran the compiled full-frame filter and straightener through OpenCV 4.10. The app uses Android OpenCV 4.12. Model-only tests used Tesseract LSTM single-block layout (PSM 6). The training kit contains test images, checksums, individual results and desktop adapter source. These measurements cover OCR of the selected page. They do not test live edge detection.

## Training

The original float checkpoints were verified against both 0.4.1 integer model files. The additional training introduced 7,168 generated lines across two stages. Separate development batches measured difficult print and punctuation. All optimization used the original alphabet and two existing LSTM architectures.

1. Train each network for 8,000 additional iterations at learning rate 0.0006. Mix 5,120 newly rendered lines with 2,560 original training lines. Include small rasters, lighter ink, variable stroke weight, Gaussian blur, compression and bilinear enlargement.
2. Train three more intervals of 1,000 iterations at learning rate 0.00045. Mix 2,048 new lines containing the native full stop ꯫ or genuine parentheses with 3,072 prior lines. This addresses an observed confusion between mid-line ꯫ and a closing parenthesis. No substitution rules or automatic spelling corrections were added.
3. At each interval, export integer weights. Select the lowest unweighted mean Tesseract BCER across the three development sets for each network. Fast selected interval 3, Deep selected interval 1. Re-exporting the preserved float checkpoints reproduced both shipped files byte for byte.

| Development set | 0.4.1 Fast | 0.5 Fast | 0.4.1 Deep | 0.5 Deep |
|---|---:|---:|---:|---:|
| Original 128 lines | 0.421% | 0.297% | 0.740% | 0.269% |
| 384 degraded lines | 5.581% | 1.002% | 5.165% | 0.640% |
| 256 punctuation lines | 8.309% | 0.583% | 8.946% | 0.199% |

BCER here is the metric reported by Tesseract's lstmeval. It is distinct from the end-to-end page metric. The training scripts use Python, Pillow with RAQM, NumPy, Tesseract training tools and the fonts listed in the 0.4 notes below. The working directories must be new.

```sh
python tools/train_mayek.py /tmp/scanai-initial
python tools/refine_mayek.py /tmp/scanai-initial /tmp/scanai-refined
python tools/mayek_holdout.py generate /tmp/mayek-pages
python tools/mayek_holdout.py score /tmp/mayek-pages app/src/main/assets/tessdata /tmp/fast-results
python tools/mayek_holdout.py score /tmp/mayek-pages app/src/main/assets/accurate/tessdata /tmp/deep-results
(cd app/src/main/assets && sha256sum -c models.sha256)
```

## Algorithm and regression checks

The app looks for closely spaced strokes in uncovered regions. When small Mayek text occupies most detected lines, automatic OCR retries below a confidence of 86. An empty reading with visible strokes can trigger enlargement as well. On larger pages the app finds the text area from line boxes and ink, splits only through clear horizontal gaps, then doubles each crop independently. Each enlarged bitmap is capped at four megapixels. If a safe split is unavailable, the reader uses the original resolution. An incomplete set of strips is discarded. The app maps the new boxes back to the source page and combines scores by text length.

On 13 development pages at 1600 × 2200, total errors fell from 668 to 2 across 16,226 characters. These examples helped guide the algorithm and contain repeated text. The five-page Mayek sample PDF is based on recognized text. Its extracted text matched all 74 words of the exported TXT. The 20 cleaned English and Bengali regression pages remained exact across 2,302 characters. The English and Bengali models were unchanged.

## Android verification

All 40 JVM tests and all 11 Android instrumentation tests passed. An Android 9 x86-64 emulator running 0.4.1 received the signed 0.5 universal APK in place. It launched with no default network. The tests checked all six model hashes after use, recognized text and line confidence in the three scripts, extracted PDF and TXT text, and checked that four small Mayek lines on a 1200 × 1500 page remained ordered and located within their source area. Android lint reported zero errors and two build warnings about the optional ARM-only architecture and kapt.

Both APKs use the previous development certificate, have version code 7 and request no internet permission. The ARM64 build was checked for signatures, contents and library alignment only. Performance on a physical device and accuracy on real paper remain unverified. Test with local printed materials before production use.

# ScanAI 0.4.1 audit

These historical results and the three-file conversion check apply to the 0.4.1 source. The two Mayek models were replaced in 0.5.

This Android preview keeps recognition on the device. The main gains are smaller APKs and lower memory use when processing and exporting scans. Printed Meitei Mayek recognition is experimental. The camera, recognition of real printed pages and ARM64 performance need testing on physical phones.

## Package checks

| Package | 0.4 bytes | 0.4.1 bytes | Reduction |
|---|---:|---:|---:|
| ARM64 | 56,399,724 | 31,015,942 | 45.0% |
| Universal | 94,511,033 | 69,127,247 | 26.9% |

Both APKs have package ID `org.scanai`, version code 6, minimum API 26 and target API 35. Both pass APK signature verification with the 0.4 preview certificate. This is a development signing key. The universal build includes ARM64, ARMv7 and x86-64. ELF load segments in all packaged 64-bit libraries have at least 16 KiB alignment. A physical 16 KiB device was not tested.

Neither APK requests internet permission. All six OCR files in each APK match `assets/models.sha256`. Before loading a model for the first time, ScanAI checks its local copy. It verifies replacements before an atomic rename, so an incomplete copy leaves the old file intact. A previously loaded model can be reused in the same process. Saved page text is never rewritten on upgrade.

The app now uses AndroidX EXIF for imported photos. The dependency on Bouncy Castle for PDF public-key encryption was removed. The scanner writes ordinary searchable PDFs. Android cloud backups and device transfers exclude private scan files and the library. Copies a user exports or shares are outside these rules.

## OCR tradeoffs

The three Deep models use integer weights derived from the 0.4 models. The fast models are unchanged. CPU times below are medians from single-threaded desktop Tesseract 5.5.0 on x86-64. The tests used synthetic pages. They do not predict battery use, end-to-end timing or accuracy on a phone.

| Deep OCR regression set | 0.4 CPU | 0.4.1 CPU | Normalized character edits in each version |
|---|---:|---:|---:|
| 10 cleaned English pages | 5.494 s | 3.949 s | 0 of 1,342 |
| 10 cleaned Bengali pages | 5.216 s | 3.473 s | 0 of 960 |
| 5 Mayek pages and 6 alphabet charts | 1.475 s | 1.085 s | 9 of 1,190 |

The first two rows used the existing Smart-filtered fixtures, automatic layout (PSM 3), one process per image and three interleaved paired runs. The 20-page median fell from 10.710 to 7.422 CPU seconds. On the same synthetic scenes before cleanup the two networks made 937 and 935 edits, respectively. The last row used single-block layout (PSM 6), one process per batch and four interleaved pairs. All 11 single-block outputs were identical between versions. The five Mayek pages alone had two edits across 386 code points. The six alphabet charts had seven across 804. In alternate automatic layout the five Mayek pages had 43 errors in 0.4 and 41 in 0.4.1.

There is a small regression on the separate 128-line Mayek validation set. Tesseract's BCER went from 0.694% to 0.740% and BWER from 2.995% to 3.229%. Check vowel signs, punctuation and numbers against the scan before publishing. Deep OCR can make a different mistake from the first reading. The editor keeps both versions available for review.

A separate end-to-end desktop check reused five Smart-filtered Mayek fixtures. Tesseract reads and confidence values went through the compiled Kotlin selection and export code. It kept four fast results and used an enlarged Deep OCR retry on the small-print page. All five selected readings matched the reference strings. The sample PDF was generated from those readings. Extraction with `pdftotext` returned the same 74 words as the TXT.

## Memory, storage and reliability

- A desktop JVM running the compiled export routine with Android resource and image metadata adapters reproduced a 0.4 heap failure with `-Xmx48m` and 72 copies of a roughly 1 MB JPEG. With the same settings 0.4.1 exported 72 pages in 75,380,834 bytes. Text extraction recovered the expected Mayek word on every page. The first embedded JPEG matched the input byte for byte and no PDFBox scratch files remained. PDFBox now uses an 8 MiB memory threshold for stream storage and spills to private cache. That threshold is only for streams. Allow disk space for scratch, output and a destination copy.
- A desktop OpenCV adapter measured the increase in process peak resident memory after creating a 2400 × 2400 input. Original dropped from 43.8 to 22.4 MiB, Gray from 45.4 to 29.1, B&W from 45.6 to 28.8, Enhance from 45.6 to 39.7 and Smart from 45.4 to 41.0. Two perspective-corrected cases stayed around 43 MiB. Pixel checksums matched across all seven comparisons.
- The library now loads titles, folders, dates, cover IDs and page counts. An in-memory SQLite fixture of 200 documents with ten pages each returned 200 rows for the list, down from 2,200 rows. The sum of the UTF-8 field lengths fell from 5,346,380 to 15,180 bytes in this fixture with 2,000 characters and 40 line boxes per page. This measures returned field data only. Literal substring search still scans text, now on a background thread after a 150 ms delay.
- Database updates change only the edited fields. Reordering preserves corrections. A conversion based on an outdated source cannot overwrite a newer one. Failed saves leave the review open. Review drafts survive rotation but can still be lost if Android kills the process. Exports keep the chosen page and type while the system file picker is open.
- Preview, analysis and capture now share a viewport. The auto shutter requires a fresh outline within the visible preview and resets after focus, torch and lifecycle changes. Verify alignment on physical phones with different aspect ratios.

## Tests completed

The project passed 35 JVM tests. Android lint reported zero errors and two warnings. The ARM64-only option excludes x86-64 by design. Use the universal APK for x86-64. The other warning recommends moving Room's annotation processor from kapt to KSP. A narrow resource-type suppression covers reading the bundled binary Mayek TTF as a byte stream for PDFBox. Direct and converted text extraction are covered by Android tests.

An Android 9 x86-64 software emulator was updated in place from 0.4 with Wi-Fi and data disabled. The first 0.4.1 build passed eight tests including a hash check on all six installed model files. The final universal APK passed all ten AndroidJUnitRunner tests and launched its main activity with no default network. The new tests include a JPEG with 90-degree EXIF rotation and an export of 69 repeated pages, verifying text on the final page after PDFBox spills to disk. The ARM64 variant received signature, package and model checks only.

## Reproduce the checks

Use the build setup in README.md. With Tesseract 5.5.0 training tools installed, run the converter on an extracted 0.4 source tree. The output directory must be new. It verifies the three source hashes before generating integer models.

```sh
python3 tools/quantize_ocr.py /path/to/0.4/app/src/main/assets/accurate/tessdata /tmp/scanai-deep-int
diff -r /tmp/scanai-deep-int app/src/main/assets/accurate/tessdata
(cd app/src/main/assets && sha256sum -c models.sha256)
./gradlew testDebugUnitTest lintDebug assemblePreview
./gradlew connectedDebugAndroidTest
```

Use the page checks below for the Mayek test images. The current training script exports integer weights for both networks. Keep the floating-point checkpoints outside the app if you intend to continue training. After replacing a verified model, regenerate the manifest with `(cd app/src/main/assets && sha256sum tessdata/*.traineddata accurate/tessdata/*.traineddata > models.sha256)` and rerun the tests. ScanAI never downloads a model.

For an upgrade check, use the same signing certificate in both builds. Run both engines in each script in 0.4, leave the private files in place, turn off Wi-Fi and mobile data, then update in place. Run `OfflineTest.readAndExport` to check recognition, installed model hashes, line confidence, and text extraction. Use `FileDeviceTest` to check rotation and the PDF spill path. Real camera testing should include low light, focus and torch changes, rapid closing and reopening, rotating during text review, manual adjustments after a missed crop, and long exports with limited disk space.

# ScanAI 0.4 test notes

## Direct Meitei Mayek OCR

Choose **Printed text** and **Meitei Mayek** for modern printed Mayek on a single-column page. The code `mni` selects the custom Mayek models in this app. Manipuri written in Bengali script still uses `ben` plus an optional editable conversion. Direct reads are stored in the original page text and require no conversion. Existing databases do not need a migration.

The models recognize the modern letters, final forms and marks U+ABC0–U+ABED, native numerals U+ABF0–U+ABF9, spaces and limited punctuation `, - : ( ) ? !`. They were trained from scratch on synthetic print. Historical extensions, handwriting, Western numerals, other scripts, multiple columns and unusual typefaces are outside the training scope. Review all text against the source image. No real-camera accuracy claim is made.

### Rebuild the models

Use Python 3, Pillow with RAQM, NumPy for the evaluation script and Tesseract 5 including its training tools and the `lstm.train` config. The preview used Tesseract 5.5.0 and Pillow 13.0.0 on Linux. Install Noto Sans Meetei Mayek Regular and Bold (Debian fonts-noto-core) or set `--font-dir` to their directory. The trainer also uses the bundled Mayek and Latin fonts. All source fonts are SIL OFL. The trainer does not use an existing OCR checkpoint, scans, third-party dictionaries or network requests.

```sh
python tools/train_mayek.py /tmp/scanai-mayek-training
python tools/mayek_eval.py --tessdata-dir /tmp/scanai-mayek-training/tessdata --output /tmp/fast-eval
python tools/mayek_eval.py --tessdata-dir /tmp/scanai-mayek-training/accurate/tessdata --output /tmp/deep-eval
```

Start with a fresh training directory. The trainer renders 5,120 training lines and 128 separate validation lines using fixed seeds, 110 illustrative tokens, randomized syllables and digits, two weights, size variation, horizontal scaling, blur and slight rotation. The tokens supply glyph examples only. The engine has no dictionary and does not replace unfamiliar text with a known word. The identity recoder has no need for Han radical data or external script property tables. Tesseract may warn about the missing optional tables and config during preparation. Validate the emitted models before updating the two corresponding `mni.traineddata` files under `app/src/main/assets`. Keep the training folder outside the APK. CPU, library and font differences may affect results.

The fast network uses 28-pixel line height, 18,000 iterations and integer weights. In 0.4, Deep OCR used a 36-pixel network, 20,000 iterations and floating-point weights. Version 0.4.1 exports that network with integer weights. Mayek defaults to single-block segmentation. Automatic layout sometimes reordered short, aligned lines. If the initial result warrants a retry and most line boxes are under 34 pixels tall on an image of up to one megapixel, the retry uses twice the width and height. The app maps line positions back to the saved image.

### Reproduce the desktop page checks

```sh
python tools/mayek_eval.py --output /tmp/mayek-fast
python tools/mayek_eval.py --tessdata-dir app/src/main/assets/accurate/tessdata --output /tmp/mayek-deep
```

Each run renders five JPEGs and writes their references, predictions and scores.json. These pages were excluded from training and used during layout and retry development. The script measures raw Tesseract single-block (PSM 6) and automatic (PSM 3) results. It counts insertions, deletions and substitutions of Unicode code points after NFC normalization and whitespace collapsing. The small sample covers 20 lines in one font family, including blur, uneven lighting, tilt and native digits. Individual words may overlap with the synthetic training vocabulary.

| Model | Single-block errors on 386 code points | Automatic layout errors on 386 code points | Tesseract validation BCER on 128 synthetic lines |
|---|---:|---:|---:|
| Fast | 14 (3.63%) | 58 (15.03%) | 0.421% |
| Deep 0.4 | 2 (0.52%) | 43 (11.14%) | 0.694% |
| Deep 0.4.1 | 2 (0.52%) | 41 (10.62%) | 0.740% |

The sets test different properties. The validation lines use randomized content and the same rendering process as training. The five independent page layouts include longer lines and more pronounced tilt. Deep OCR can still introduce errors, so compare versions before saving.

A separate desktop check ran the app's compiled crop and Smart filter through an OpenCV 4.10 bitmap adapter, then passed desktop Tesseract reads into the app's Kotlin retry, selection and export code. The selected text matched all five references. The small-print page triggered an enlarged retry. Text extraction with pdftotext matched all 74 words in the five-page sample TXT, including the native digits. The sample PDF contains actual OCR text, with no preset transcript or conversion. This check uses a desktop adapter and does not measure phone camera performance.

For a separate alphabet and digit stress test, add `--alphabet-font-dir /usr/share/fonts/truetype/noto` to either page command and choose another output directory. This repeats one 134-character chart in Regular and Bold at 22, 38 and 56 pixels. With single-block segmentation the fast model made 31 errors across 804 code points. Deep OCR made 7, all at 22 pixels, including 6 on the smallest bold chart. Scan a smaller section of the page if the type is hard to distinguish.

### Android checks

Run `./gradlew testDebugUnitTest` for the JVM tests. The direct Mayek cases cover Unicode search and original-text exports, script preference, orphan marks, native digits, bounded enlargement and coordinate mapping. `./gradlew connectedDebugAndroidTest` also exercises the bundled models on a four-line Mayek JPEG, confidence boxes, search and mixed-script PDF/TXT exports.

The preview passed 25 JVM tests and 7 Android instrumentation tests. The signed universal 0.4 APK (version code 5) and test APK were installed on a fresh Android 9 x86-64 software emulator with mobile data and Wi-Fi disabled and no default network route. AndroidJUnitRunner reported 7 completed, 0 failures, 0 ignored. Native logs confirmed two `mni` initializations. The direct test reads the Mayek fixture with both engines, checks the four lines and confidence boxes, searches the library and extracts a recognized word from the mixed-document exports. The APK signatures match the prior 0.3 preview. The ARM64 APK was checked for packaging and signature only. Live camera capture, recognition accuracy on printed photographs and physical-device speed remain unverified.

# ScanAI 0.3 test notes

## Offline Manipuri conversion

- The Kotlin conversion was compared with the forward direction of training/mayekscript.py in pastemedia/Manipuri-AI. Across 2,135 test inputs the resulting strings and review flags matched. These tests check consistency with the reference implementation. Linguistic accuracy still needs review by a fluent speaker.
- The desktop test ran Tesseract 5.5 against the synthetic printed words in app/src/androidTest/assets/manipuri.jpg. The fast model dropped a vowel mark in মৈতৈলোন. The larger model preserved the word, so the Manipuri workflow uses that model first. To reproduce, run `tesseract app/src/androidTest/assets/manipuri.jpg stdout -l ben --tessdata-dir app/src/main/assets/accurate/tessdata` and compare against `app/src/main/assets/tessdata`.
- Host tests cover explicit spelling suggestions, sign handling, mixed text, draft retention, library search and export selection. An SQLite migration check applied the two schema updates to a populated copy of the prior table layout. Existing rows, text, box coordinates and cascading deletion were preserved.
- A desktop PDFBox harness using the compiled export routine and an Android resource adapter produced a sample PDF. Text extraction returned the saved Mayek words and digits. Regular PDF extraction returned the Bengali-script originals. A PDF font inspection confirmed embedded Unicode mappings.
- The Android test package includes migration, printed word OCR, text conversion, PDF and TXT checks. These device tests were compiled only. Before production, test in airplane mode on real phones, including upgrades from v0.2, manual changes to the draft, source edits after conversion, mixed documents, unsupported characters, dark mode and keyboard input in both scripts.

# ScanAI 0.2 test notes

## Desktop results

The test used generated English and Bengali text printed in Noto Sans fonts. These cases were used to tune the app. Results describe this small regression set only. Expect errors in real photographs, especially on faded text, dense tables, complex scripts and unusual fonts.

| Synthetic pages | Characters | 0.1 default errors | 0.2 Smart, fast model errors | 0.2 after selective retries |
|---|---:|---:|---:|---:|
| Eight clean, shadowed, tilted and short pages | 988 | 135 | 2 | 0 |
| Twelve more pages with different text, angles and font sizes | 1,314 | 206 | 145 | 0 |

The desktop harness exercised the compiled Kotlin crop and filter routines through a bitmap adapter with Linux OpenCV 4.10. It compared 0.1 Enhance with 0.2 Smart. The current Android build uses OpenCV 4.12. Desktop Tesseract 5.5 ran the bundled models with manual language selection. The fast model used automatic page segmentation. The harness generated both sets of predictions, then supplied line boxes, confidence and pixels to the Kotlin retry and selection functions. Those functions picked the larger model on seven pages. No phone performance or battery measurements were made.

The metric counts Unicode character insertions, deletions and substitutions after NFC normalization and whitespace collapsing. The first pass missed a final line on several Bengali pages, despite high confidence. This led to the image coverage check. No corrections are generated by a language model. Retry candidates come from OCR of the actual pixels.

A separate synthetic page boundary test checked a dark surface, a light surface, printed paper, shadow, a printed border, dense text, reversed contrast and a blank frame. The previous detector passed four cases. The new one passed all eight. The desktop export check extracted English and Bengali text from a two-page PDF. The two-page sample uses the new fast model on a tilted English page and a shadowed Bengali page.

## How to test

- Run `./gradlew testDebugUnitTest` for geometry, capture timing, focus and lighting hints, skew, alternate recognition selection, missed lines, backward-compatible boxes, edits, search and filenames.
- Run `./gradlew connectedDebugAndroidTest` on a test device with no sensitive library data. This exercises Android native OCR and PDF export as well as page detection and filters.
- With Python, NumPy, Pillow with RAQM, and Tesseract 5 installed, run `python tools/ocr_eval.py` to generate the initial eight fixtures and measure raw unfiltered images. Run `python tools/ocr_eval.py --images DIRECTORY` to evaluate processed PNGs or use `--predictions DIRECTORY` to score matching UTF-8 text files. Raw input results are not the app comparison. The second set can be generated with `python tools/extra_pages.py`.
- On an actual Android phone, check the two camera modes, manual override, focus and torch, dark and low-contrast paper, rotation, filtering, zoom and highlighting. Test fresh install in airplane mode and an update of a 0.1 installation with saved scans. Verify original and new documents can be opened, edited, reordered and exported.
