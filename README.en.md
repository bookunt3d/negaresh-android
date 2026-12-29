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

## Build from source

Use the complete source bundle from the release page. Requirements are Linux x86_64, JDK 17+, Rust, GNU Make, Zip, Android platform 35, Build Tools 35.0.0, and NDK 28.2.13676358. Set `JAVA_HOME` and `ANDROID_SDK_ROOT`. [Source bundle](https://github.com/bookunt3d/negaresh-android/releases/latest/download/Negaresh-source.tar.gz)

```bash
rustup target add aarch64-linux-android x86_64-linux-android
mkdir -p vendor/ffmpeg
tar -xf vendor/ffmpeg-7.1.4.tar.xz -C vendor/ffmpeg --strip-components=1
export TINYASR_DIR="$PWD/vendor/tinyasr"
export FFMPEG_DIR="$PWD/vendor/ffmpeg"
export MODELS_DIR="$PWD/vendor/models"
./build-apk.sh
```

The APK is generated at `build/Negaresh.apk`. Set `APK_KEYSTORE`, `APK_KEY_ALIAS`, and `APK_STOREPASS_FILE` to sign with a retained key. [Project license](LICENSE) · [Third-party notices](NOTICE.md)
