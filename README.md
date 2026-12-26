# ScanAI 0.9.3 • Android preview

**Author** SB Luwang<br>
**Company** Omega Offset Printers<br>
**Website** [omegaoffsetprinters.in](https://omegaoffsetprinters.in)

Scan printed English, Bengali and Meitei Mayek pages into searchable PDFs. Direct Meitei Mayek recognition is experimental. All models ship in the APK, so the first scan works offline without sign-in or Google Play Services. ScanAI also converts Manipuri written in Bengali script into an editable Meitei Mayek draft.

## What's new in 0.9.3

- **Optional OCR**: Text recognition is now opt-in via the **Read text (OCR)** toggle on the Review screen (remembered across scans), so you can save clean scans instantly without waiting for OCR and run **Read text** anytime later from Document Detail.
- **Faster multi-page workflows**: Added **Batch** camera capture, multi-photo **Import**, horizontal page swiping in Document Detail, and **Compact (smaller file)** PDF export.
- **Safer & smoother editing**: Added discard confirmation on Back/Close, edge-midpoint crop handles, Review-preserving **Rotate**, cancellable processing dialogs, tap-to-focus visual ring + haptic feedback, landscape camera rail, one-tap **Copy** text, **Zoom/Fit** in Detail, and a compact scan preview that stays visible above the keyboard during OCR proofreading (plus a **Scan** toggle in Meitei Mayek review).
- **Imaging pipeline optimizations (0.9.2+)**: Improved auto-crop on pale/narrow-margin pages (`72/72` on held-out perspective set), blended two-axis perspective orthogonality (mean aspect error `0.23%`), cleaner JPEG/dim-light whitening (`cast 0.00`, `variation 0.38`, `0` OCR errors across all 8 cleanup charts), stronger narrow-crease fold lighting, and `0/245` false tilts or bends on upright layouts.

## Review and scan quality in 0.9.1

- On the review screen, tap **Zoom** to magnify the center or double-tap the area you want to read. Pinch to zoom up to 6× and drag to pan. Toggle **Smooth wrinkles** to compare the same area. Tap **Fit** to see the whole page. Zoom changes only the view.
- Smart protects gray rules that cross fold shadows. It also checks for straight table lines, separate columns and decorative patterns before bending the page. This can leave some shadow or curvature on difficult forms.
- On short landscape screens the controls move beside the page and scroll when needed. Rotating the phone keeps your Auto capture choice. A failed rename leaves the dialog open with your edits.
- ScanAI keeps new images in private temporary files during recognition. It checks for abandoned temporary files older than 24 hours on launch. Your existing scans and corrections stay as saved.

## Automatic wrinkle correction

1. Capture or import an upright page. Leave **Smart** and **Smooth wrinkles** on. Tap **Preview page**.
2. The app reduces narrow fold shadows and straightens text when several lines follow the same bend. Toggle **Smooth wrinkles** on the review screen to compare the same crop with the previous Smart processing. Choose **Original** for a faithful view of the paper and ink.
3. Inspect faint print, gray rows and stamps before saving. The selected preview becomes the scan used for text recognition and PDF export. Each new page starts with wrinkle correction on. Existing scans stay unchanged.

All correction runs offline. On the same synthetic pages, average fold darkness measured 54.15 out of 255 in 0.8, 0.98 in 0.9 and 1.74 in 0.9.1. Text-line deviation fell from 5.60 pixels in 0.8 to 0.45 in both later builds. See [tests and limits](TESTING.md). Deep creases may remain visible, and covered print cannot be recovered. For best results, flatten severe folds and use soft, even light.

## Automatic perspective correction in 0.8

1. Set a flat sheet on a contrasting surface with all four edges visible. Keep the camera as parallel to the page as possible for sharper detail. ScanAI now checks weak edges at a second resolution and refines each side on the full photo.
2. Check **Auto crop** or drag the handles into place. Leave **Auto shape** selected for automatic perspective correction. The bundled neural network estimates camera geometry so text keeps its proportions. If a page still looks stretched, tap **Auto shape** and choose **A4**, **Letter** or **Legal**. **Edge lengths** uses the previous estimate. These settings control proportions only.
3. Tap **Preview page**. Use **Smart** to reduce shadows and protect gray fills. Compare **Original** for charts, artwork or colored forms. If no boundary is detected, the editor keeps the whole image. Drag the corners to define a page. **Full page** skips perspective correction.

On 72 new simulated camera views, 0.7 and 0.8 both found 70 sheets. On those same sheets, mean error in the width-to-height ratio fell from 6.31% to 0.28%. Including both uncropped photos, the mean fell from 8.32% to 2.45%. Both misses were pale sheets on pale desks. See [measurements, training and limitations](TESTING.md). A physical scanner comparison is still needed. Automatic correction assumes a flat rectangular page and cannot recover detail lost to blur, glare or curved pages.

## Changes in 0.7

- Both direct **Meitei Mayek** models have been retrained for small printed text, native digits, dates and punctuation. No downloads are needed. Existing text and corrections stay as saved. To reprocess an older page, open **Edit text**, choose **Meitei Mayek**, and compare **Deep OCR** with your saved text before saving.
- **Smart** processes verified grayscale pages in one channel. A full-page check protects colored marks. Large-page retries read pixels in bands and avoid repeating a completed Deep read.
- On 44 synthetic Mayek pages the automatic Smart workflow reduced character errors from 13 to 5 out of 20,183. Grayscale cleanup and deskew used 32% less desktop CPU time on a separate mixed-language set. See [tests and tradeoffs](TESTING.md). Proofread vowel signs, question marks and numbers on real documents.

## Better crops and cleaner pages in 0.6

- **Auto crop** fits all four edges and checks the paper on both sides. It can follow faint or partially obscured edges, including rounded corners. It also checks for printed frames and table grids that can resemble the edge of the sheet. When the page is uncertain, you can set the corners yourself.
- **Smart** estimates the paper color and lighting across the sheet. It brightens shadows, neutralizes warm or cool light, and increases contrast around faded print. It applies less contrast around dark type, photos and colored stamps. Choose **Original** when the paper color or a faithful photograph matters.
- Capture now favors picture quality. The app keeps up to 3,508 pixels on the long side and about nine megapixels before deskew on higher-memory phones. Other phones use 2,880 or 2,400 pixels. Actual dimensions depend on the camera, source image and crop. A scan can take longer and occupy more storage.
- Drag a corner for a **3.5× magnifier**. **Auto crop** restores the detected outline after manual edits or rotation. **Full page** keeps the entire image. Check all edges before saving.

Version 0.6 used the same six OCR models as 0.5. In the [synthetic regression tests](TESTING.md), auto-crop found 18 of 18 pages, up from 14. The new Smart filter made faded text more legible, with two additional character errors on the Mayek test set. Review small print before sharing.

## Mayek training in 0.5

Both printed Mayek networks have been trained further on small print, blur, faint ink and punctuation. When tiny letters need another read on a large page, ScanAI enlarges the text in sections. It preserves the original scan and maps each line back into place for PDF search. The two bundled models occupy about 201 KB combined. The English and Bengali models are unchanged.

Use **Smart** for scanned pages, especially when one side is darker. Check the **꯫** sentence marks, vowel signs and digits before sharing. On a synthetic 24-page test, the 0.5 Smart workflow reduced character errors from 77 to 2 out of 13,570. Without cleanup the 0.5 reader made 2,122 errors on the same images. See [training and evaluation](TESTING.md) for limitations and instructions.

## Included from 0.4.1

- The 0.9.1 ARM64 download is 31.1 MB and the universal download is 69.2 MB. Both contain the fast and Deep OCR models for all three scripts. Model files are checked on first use after an update. Existing scans and corrections stay as saved.
- The library loads document summaries. Text search runs in the background. Review drafts survive rotation, and a failed save keeps your edits open. Save your work before closing the app.
- Auto capture uses the visible preview area and waits for a fresh, stable outline after focusing, changing the torch or resuming the camera.
- Long PDF exports use temporary private storage to reduce memory use. Leave enough free space for the PDF and temporary copies. Bengali and Mayek vowel signs are preserved in exported filenames.

## Install

1. Choose **ScanAI-0.9.1-arm64.apk** for a modern ARM64 phone with a 64-bit Android installation. Use **ScanAI-0.9.1-universal.apk** if unsure or for ARMv7 or x86-64. Both have identical OCR features and require Android 8.0 or later. Install only one APK.
2. Open the APK in Files. If Android requests permission, allow this installer to install unknown apps. You can turn that permission off immediately after installing.
3. If you installed the original ScanAI preview, choose **Update**. Both APKs share its app ID and signing certificate. Keep the installed app and its data. If Android refuses the update, try the universal APK or export your documents before considering a reinstall.
4. Start ScanAI in airplane mode. Choose **New scan** and allow camera access, or choose **Import** to select an image already on your phone.

## Read printed Meitei Mayek directly

1. Scan or import a clear, upright page. Fill the frame with one column of modern printed Meitei Mayek. For very small type, capture a closer section of the page. Check the crop, keep **Smart** selected and tap **Preview page**.
2. Open **Printed text**, select **Meitei Mayek** and tap **Save and read text**. Two custom on-device models recognize the printed characters directly. The app saves the Unicode result as the original page text.
3. Open **Edit text** or **Review**. Check each line against the image, especially vowel marks, digits and punctuation. Use **Deep OCR** to try the larger model. Compare with **Original**, edit and tap **Save** to keep the visible text. For an existing scan, choose **Meitei Mayek** in the text editor and run **Deep OCR**.
4. Search the library by a recognized word, or select **Export** and choose **Searchable PDF** or **All text · TXT**. The PDF keeps the image and embeds the recognized text. For a test, import [the printed example](app/src/androidTest/assets/mni.jpg) and search for ꯂꯥꯏꯔꯤꯛ.

The models were trained on generated Noto Sans Meetei Mayek print. Real photographs and other typefaces may give different results. Avoid mixed scripts, handwriting, multi-column layouts and historical characters. The models recognize native digits ꯰–꯹. Check any Western digits manually.

## Convert a Manipuri page to Meitei Mayek

1. Scan or import a page of **Manipuri written in Bengali script**. Review the crop and tap **Preview page**. Choose **Printed text** and **Manipuri · Bengali script** for this workflow. Use **Bengali · বাংলা** for ordinary Bengali-language documents.
2. Tap **Save and review Mayek**. The app saves the original page, reads Bengali characters using the larger offline model first, and prepares a draft using MayekScript rules. This changes the script of the same language. It cannot translate Bengali or English into Manipuri.
3. Check the source and draft together. The two fields appear side by side on wide screens and stacked on phones. Correct the draft directly or tap a spelling suggestion to inspect it. The small dictionary only offers close matches for known words. Suggestions never apply automatically. Use **Copy draft** to paste into another app.
4. Tap **Save** to keep a separate Mayek copy. **Cancel** keeps the scan and source OCR. For an earlier scan with Bengali characters, open its page and tap **Convert Manipuri to Meitei Mayek**. The library can search both scripts.
5. To fix OCR errors, edit the original with **Edit text** or **Review**. An existing conversion stays saved. Reopen it, compare with the source and save again before exporting. **Regenerate** replaces the draft with a new conversion after confirmation. **Remove saved copy** keeps the original.
6. For a converted document select **Export** and choose **Meitei Mayek · PDF** or **Meitei Mayek · TXT**. The PDF preserves the visible scan and places searchable Mayek text behind it. TXT contains the converted Unicode characters directly. Pages without saved conversions keep their original text. The ordinary PDF and TXT options always use the original OCR.

For example, the Bengali-script word মণিপুর becomes ꯃꯅꯤꯄꯨꯔ. Consult a fluent reader before using conversions for publication.

## Scan a document

- Place the page on a contrasting surface. Keep all corners visible. Tap the text to focus. A green outline marks a detected page. Amber indicates a suggested correction to lighting, focus or distance. Auto capture waits for stability. Press **Capture page** to override, or turn off **Auto**.
- Adjust the corners with the magnifier, rotate if needed, then select **Preview page**. If any content falls outside the outline, tap **Full page** and drag the corners again. The default **Smart** filter corrects uneven lighting, reduces noise, adjusts contrast and straightens slightly tilted text. **Smooth wrinkles** also reduces fold shadows and straightens consistent bends in print. Choose **Original** to keep the colors, **Enhance** for color correction without automatic straightening, **Gray** for grayscale or **B&W** for strong contrast.
- Open **Printed text** and select **English**, **Bengali · বাংলা** or **Meitei Mayek** for this page. Tap **Save and read text**. The fast offline engine runs first. The app can retry with a larger bundled model if it detects uncertain or missing text. This can take longer on older phones. Add more pages using **Add page** or **Import** in the document.
- Select a thumbnail to move a page. Use the pencil to name the scan or type a folder name. Reuse the same name to group documents. The library search checks names, folders and recognized text.
- Tap **Edit text** or **Review**. The number in parentheses counts flagged lines. Pinch to magnify the image. Compare highlighted lines with the page and correct the text. Select text to copy it.
- For a second opinion, choose the page language and tap **Deep OCR**. Switch between **Original** and **Deep OCR** before tapping **Save** to keep the selected version. **Cancel** leaves the saved scan unchanged. Review all important names and numbers, even if the app shows no warnings.
- **Export** saves or shares a PDF, the current page as JPEG, or the entire document as UTF-8 text. Choose a local destination to stay offline. The PDF keeps the original page appearance and places selectable text behind it. If you change the line count, highlights may no longer align with the image.

## Privacy and limitations

Scans live in private app storage. Android backup is disabled. The app also excludes its files and databases from Android 12 and later device transfers. Exported documents and copies sent to other apps are outside ScanAI's control. A shared file can stay in the app cache until cleanup on a later launch after 24 hours. Uninstalling or clearing app data removes the local library. Export important scans first. Editing OCR text does not redact the image.

This preview is signed using a development key. Builds signed with another key require uninstalling the existing app first. Use a controlled release key for production. No handwriting recognition or automatic script detection is included. Capture or import one image at a time. Correct orientation and crop before saving each page. Test with non-sensitive samples first.

## Android Studio

Use JDK 17, Android SDK 35 and Build Tools 34.0.0. Open this folder as a Gradle project. Set ANDROID_HOME or use Android Studio's SDK location. The first build requires internet access to resolve dependencies through Google Maven, Maven Central and JitPack. The Gradle wrapper pins Gradle 8.10.2.

```sh
./gradlew assemblePreview testDebugUnitTest
./gradlew connectedDebugAndroidTest
# Optional smaller build. Copy the universal APK out first.
./gradlew assemblePreview -Parm64Only
```

The preview APK is generated under app/build/outputs/apk/preview/. The second command requires an attached Android device or running emulator. It tests fold shadows, bent text, preservation of colored margins, small Mayek text and box alignment on a large page, tilted paper, five filters, warm lighting, faint text, stamps, false edges, interrupted page boundaries, padded camera buffers, import resolution, crop rotation, EXIF orientation, database upgrades, search, all three OCR languages, conversion and PDF text extraction including a long document. For a manual offline check, install fresh with airplane mode already on, capture a page in each language, reorder the pages, reopen the app, search for a word from each page, then save a local PDF and verify search in a PDF reader. Check camera permission denial and document deletion as well.

## Verification

See [TESTING.md](TESTING.md) for the model evaluation, training commands and Android test coverage. This preview needs testing with real printed pages before production use.

## Included assets

- The camera estimator was trained on synthetic perspective projections. [Training code](tools/train_perspective.py) exports [the neural network weights](app/src/main/java/org/scanai/CameraWeights.kt) as Kotlin constants. The Android app needs no Python or model downloads.

- English and Bengali traineddata from https://github.com/tesseract-ocr/tessdata_fast and https://github.com/tesseract-ocr/tessdata_best under Apache 2.0. The Deep OCR files in assets/accurate/tessdata are integer conversions of the corresponding best networks. See [the conversion tool](tools/quantize_ocr.py). Both sets ship in each APK. The app checks the private model copy against the bundled SHA-256 manifest on first load in each process and replaces outdated files locally.
- Noto Sans, Noto Sans Meetei Mayek and Noto Sans Bengali from https://github.com/notofonts/noto-fonts under SIL OFL 1.1.
- License texts are included under app/src/main/assets. Android dependencies and versions are listed in app/build.gradle.
- The Bengali-script Manipuri to Meitei Mayek converter is a Kotlin adaptation of [MayekScript](https://github.com/pastemedia/Manipuri-AI/blob/main/training/mayekscript.py) by SB Luwang, Omega Offset Printers. No desktop translation service, Python runtime or remote API is required.
- The [0.7 print trainer](tools/train_print.py) produced the bundled Mayek update. The two mni.traineddata files are custom Meitei Mayek LSTM models trained from scratch using [the base trainer](tools/train_mayek.py), 110 example tokens and synthetic syllables. The [fine-tuning script](tools/refine_mayek.py) adds 7,168 generated training lines. The models use no external OCR weights, online services or user scans.
