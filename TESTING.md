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

The fast network uses 28-pixel line height, 18,000 iterations and integer weights. Deep OCR uses a 36-pixel network, 20,000 iterations and floating point weights. Mayek defaults to single-block segmentation. Automatic layout sometimes reordered short, aligned lines. If the initial result warrants a retry and most line boxes are under 34 pixels tall on an image of up to one megapixel, the retry uses twice the width and height. The app maps line positions back to the saved image.

### Reproduce the desktop page checks

```sh
python tools/mayek_eval.py --output /tmp/mayek-fast
python tools/mayek_eval.py --tessdata-dir app/src/main/assets/accurate/tessdata --output /tmp/mayek-deep
```

Each run renders five JPEGs and writes their references, predictions and scores.json. These pages were excluded from training and used during layout and retry development. The script measures raw Tesseract single-block (PSM 6) and automatic (PSM 3) results. It counts insertions, deletions and substitutions of Unicode code points after NFC normalization and whitespace collapsing. The small sample covers 20 lines in one font family, including blur, uneven lighting, tilt and native digits. Individual words may overlap with the synthetic training vocabulary.

| Model | Single-block errors on 386 code points | Automatic layout errors on 386 code points | Tesseract validation BCER on 128 synthetic lines |
|---|---:|---:|---:|
| Fast | 14 (3.63%) | 58 (15.03%) | 0.421% |
| Deep | 2 (0.52%) | 43 (11.14%) | 0.694% |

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
