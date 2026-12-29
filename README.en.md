<div align="center">

# Negaresh

**Offline speech-to-text and floating voice typing for Android**

[Download signed APK](https://github.com/bookunt3d/negaresh-android/releases/latest/download/Negaresh.apk) · [Latest release](https://github.com/bookunt3d/negaresh-android/releases/latest) · [راهنمای فارسی](README.md)

Android 7.0+ · ARM64 and x86_64

</div>

Negaresh uses TinyASR for on-device live, recorded, and imported audio transcription. Persian and English are bundled. Additional official language packs can be downloaded or imported and selected for automatic recognition.

<p align="center">
  <img src="docs/screenshots/negaresh-android.png" alt="Negaresh home screen" width="300">
  <img src="docs/screenshots/negaresh-microphone.png" alt="Negaresh microphone screen" width="300">
</p>

## Workflow

- Tap **Start recording** to see live text, or choose transcription after recording in the capture menu. The menu also offers full-screen captions and bookmarks.
- Open or share audio or video files. The Android foreground queue reports progress, saves partial results, and supports cancellation.
- Open a transcript to edit the continuous text, copy it, or share it. Use the three-dot menu for playback, time-aligned review, speaker labels, meeting notes, and exports. Edit timed segments in that view to update SRT or WebVTT. TXT, DOCX, and PDF use the continuous document. ZIP retains both views and any retained audio.
- Change model packs, templates, the glossary, text size, and appearance in Settings.

## Floating voice typing

The first-run setup walks through microphone access, display over other apps, and the Negaresh voice typing accessibility service. You can try insertion in a sample field or return to setup from Settings. With an editable field focused, tap the microphone bubble to start and tap it again to stop. Provisional words are written and revised at the cursor as you speak. Your current keyboard stays available. Negaresh reports when an editor does not support direct insertion.

The microphone starts after a tap and floating capture stops if the focused editor changes. Password fields are excluded. Floating audio and transcripts are processed on-device without a project history. Android 13 and later may require **Allow restricted settings** under the app's system information page for sideloaded builds. Internet access is used for optional model downloads.

## Offline OCR for photos, PDFs, and the screen

Open **Read photo and PDF** from Home, or share an image or PDF to Negaresh. PDF pages, including scans, are rendered and read in order. Copy, edit, or save the extracted text to your projects.

On Android 12+, enable the Negaresh accessibility service and add **Screen text** to Quick Settings using the shortcut guide in the OCR view. Tap the tile to read the current screen. Drag on the captured preview to choose an area and read it again. Only an explicit tile tap captures the display, and Android can protect individual screens from capture.

Khatkhan K8, PP-OCRv6 Small, the number model, and the OCR runtime are bundled and run locally. Recognition is intended for printed Persian and requires a current Android System WebView. [Khatkhan](https://github.com/RezaRoustaei/khatkhan)

## Video subtitles and model settings

Open **Video subtitles** from the bottom navigation, choose a video, and select the original speech or a translation. For translation, select the spoken and output languages. The default target is Persian. When processing finishes, save the MP4. The captions are rendered over the image with Vazirmatn.

Use the top Settings menu to manage audio, OCR, and translation models separately. Google ML Kit downloads any required translation models once and then translates on the device.

## Translate text

Use **Translate** in projects, photo and PDF OCR results, screen OCR, and the live recorder menu. At recording time it translates the current transcript on demand. In review, translate one caption or save a translated project with the original timestamps for SRT or WebVTT export.

Enable translated floating dictation under **Settings → Translation models** to insert translated phrases directly into supported text fields. Supported Android text selection menus also offer **Translate with Negaresh**, with an explicit replacement action for editable selections. Translation runs on-device after the language models download.

## Build from source

Use the complete source bundle from the release page. Requirements are Linux x86_64, JDK 17+, Rust, Python 3, GNU Make, Gradle 8.11.1, Android platform 35, Build Tools 35.0.0, and NDK 28.2.13676358. Set `JAVA_HOME` and `ANDROID_SDK_ROOT`. Gradle resolves ML Kit and Media3 from Maven on the first build. [Source bundle](https://github.com/bookunt3d/negaresh-android/releases/latest/download/Negaresh-source.tar.gz)

```bash
rustup target add aarch64-linux-android x86_64-linux-android
mkdir -p vendor/ffmpeg
tar -xf vendor/ffmpeg-7.1.4.tar.xz -C vendor/ffmpeg --strip-components=1
export TINYASR_DIR="$PWD/vendor/tinyasr"
export FFMPEG_DIR="$PWD/vendor/ffmpeg"
export MODELS_DIR="$PWD/vendor/models"
export OCR_DIR="$PWD/vendor/ocr"
./build-apk.sh
```

The APK is generated at `build/Negaresh.apk`. Set `APK_KEYSTORE`, `APK_KEY_ALIAS`, and `APK_STOREPASS_FILE` to sign with a retained key. [Project license](LICENSE) · [Third-party notices](NOTICE.md)
