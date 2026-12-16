# ScanAI 0.3 • Android preview

**Author** SB Luwang<br>
**Company** Omega Offset Printers<br>
**Website** [omegaoffsetprinters.in](https://omegaoffsetprinters.in)

Scan printed English and Bengali pages into searchable PDFs. Recognition runs on the phone using models included in the APK. No sign-in, Google Play Services or network connection is required. This version also converts Manipuri written in Bengali script into editable Meitei Mayek. Direct OCR of pages printed in Meitei Mayek is still unavailable.

## Install

1. Choose **ScanAI-0.3-arm64.apk** for a modern ARM64 phone with a 64-bit Android installation. Use **ScanAI-0.3-universal.apk** if unsure or for ARMv7 or x86-64. Both have identical OCR features and require Android 8.0 or later. Install only one APK.
2. Open the APK in Files. If Android requests permission, allow this installer to install unknown apps. You can turn that permission off immediately after installing.
3. If you installed the original ScanAI preview, choose **Update**. Both APKs share its app ID and signing certificate. Keep the installed app and its data. If Android refuses the update, try the universal APK or export your documents before considering a reinstall.
4. Start ScanAI in airplane mode. Choose **New scan** and allow camera access, or choose **Import** to select an image already on your phone.

## Convert a Manipuri page to Meitei Mayek

1. Scan or import a page of **Manipuri written in Bengali script**. Review the crop and tap **Preview page**. Choose **Manipuri** for this workflow. Use **বাংলা** for ordinary Bengali-language documents.
2. Tap **Save and review Mayek**. The app saves the original page, reads Bengali characters using the larger offline model first, and prepares a draft using MayekScript rules. This changes the script of the same language. It cannot translate Bengali or English into Manipuri.
3. Check the source and draft together. The two fields appear side by side on wide screens and stacked on phones. Correct the draft directly or tap a spelling suggestion to inspect it. The small dictionary only offers close matches for known words. Suggestions never apply automatically. Use **Copy draft** to paste into another app.
4. Tap **Save** to keep a separate Mayek copy. **Cancel** keeps the scan and source OCR. For an earlier scan with Bengali characters, open its page and tap **Convert Manipuri to Meitei Mayek**. The library can search both scripts.
5. To fix OCR errors, edit the original with **Edit text** or **Review**. An existing conversion stays saved. Reopen it, compare with the source and save again before exporting. **Regenerate** replaces the draft with a new conversion after confirmation. **Remove saved copy** keeps the original.
6. For a converted document select **Export** and choose **Meitei Mayek · PDF** or **Meitei Mayek · TXT**. The PDF preserves the visible scan and places searchable Mayek text behind it. TXT contains the converted Unicode characters directly. Pages without saved conversions keep their original text. The ordinary PDF and TXT options always use the original OCR.

Try searching the sample PDF for ꯃꯅꯤꯄꯨꯔ. The visible word is মণিপুর. The sample uses preset test text to demonstrate the PDF layer. Consult a fluent reader before using conversions for publication.

## Scan a document

- Place the page on a contrasting surface. Keep all corners visible. Tap the text to focus. A green outline marks a detected page. Amber indicates a suggested correction to lighting, focus or distance. Auto capture waits for stability. Press **Capture page** to override, or turn off **Auto**.
- Drag the four corners, rotate if needed, then select **Preview page**. The default **Smart** filter corrects uneven lighting, reduces noise, adjusts contrast and straightens slightly tilted text when it detects a consistent angle. Choose **Original** to keep the colors, **Enhance** for color correction without automatic straightening, **Gray** for grayscale or **B&W** for strong contrast.
- For regular scans, select **English** or **বাংলা** for the printed text on this page. Tap **Save and read text**. The fast offline engine runs first. The app can retry with a larger bundled model if it detects uncertain or missing text. This can take longer on older phones. Add more pages using **Add page** or **Import** in the document.
- Select a thumbnail to move a page. Use the pencil to name the scan or type a folder name. Reuse the same name to group documents. The library search checks names, folders and recognized text.
- Tap **Edit text** or **Review**. The number in parentheses counts flagged lines. Pinch to magnify the image. Compare highlighted lines with the page and correct the text. Select text to copy it.
- For a second opinion, choose the page language and tap **Deep OCR**. Switch between **Original** and **Deep OCR** before tapping **Save** to keep the selected version. **Cancel** leaves the saved scan unchanged. Review all important names and numbers, even if the app shows no warnings.
- **Export** saves or shares a PDF, the current page as JPEG, or the entire document as UTF-8 text. Choose a local destination to stay offline. The PDF keeps the original page appearance and places selectable text behind it. If you change the line count, highlights may no longer align with the image.

## Privacy and limitations

Scans live in private app storage. Android backup is disabled. Exported documents and copies sent to other apps are outside ScanAI's control. A shared file can stay in the app cache until cleanup on a later launch after 24 hours. Uninstalling or clearing app data removes the local library. Export important scans first. Editing OCR text does not redact the image.

This preview is signed using a development key. Builds signed with another key require uninstalling the existing app first. Use a controlled release key for production. No handwriting recognition or automatic script detection is included. Capture or import one image at a time. Correct orientation and crop before saving each page. Test with non-sensitive samples first.

## Android Studio

Use JDK 17, Android SDK 35 and Build Tools 34.0.0. Open this folder as a Gradle project. Set ANDROID_HOME or use Android Studio's SDK location. The first build requires internet access to resolve dependencies through Google Maven, Maven Central and JitPack. The Gradle wrapper pins Gradle 8.10.2.

```sh
./gradlew assemblePreview testDebugUnitTest
./gradlew connectedDebugAndroidTest
# Optional smaller build. Copy the universal APK out first.
./gradlew assemblePreview -Parm64Only
```

The preview APK is generated under app/build/outputs/apk/preview/. The second command requires an attached Android device or running emulator. It tests a synthetic tilted page, five filters, faint and false edges, padded camera buffers, two OCR samples and PDF text extraction. For a manual offline check, install fresh with airplane mode already on, capture a page in each language, reorder the pages, reopen the app, search for a word from each page, then save a local PDF and verify search in a PDF reader. Check camera permission denial and document deletion as well.

## Verification

The APK signature, version and manifest were checked, along with both pairs of offline models. The preview passed 22 host unit tests. The device test package was compiled. No Android device or hardware-accelerated emulator was available here. Live capture, torch and focus controls, upgrades and first launch in airplane mode still require device checks. See TESTING.md in the source bundle for the desktop OCR comparison.

## Included assets

- English and Bengali traineddata from https://github.com/tesseract-ocr/tessdata_fast and https://github.com/tesseract-ocr/tessdata_best under Apache 2.0. The larger files are in assets/accurate/tessdata. Both sets ship in each APK. Model files are copied to private storage as needed, with no download.
- Noto Sans, Noto Sans Meetei Mayek and Noto Sans Bengali from https://github.com/notofonts/noto-fonts under SIL OFL 1.1.
- License texts are included under app/src/main/assets. Android dependencies and versions are listed in app/build.gradle.
- The Bengali-script Manipuri to Meitei Mayek converter is a Kotlin adaptation of [MayekScript](https://github.com/pastemedia/Manipuri-AI/blob/main/training/mayekscript.py) by SB Luwang, Omega Offset Printers. No desktop translation service, Python runtime or remote API is required.
- The Recognizer interface accepts a bitmap and page language and returns Unicode text with line bounds. Add a Meitei Mayek engine only after verifying redistribution rights and accuracy on real printed pages. The Mayek PDF font is already bundled.
