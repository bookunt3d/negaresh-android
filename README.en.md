<div align="center">

# Negaresh

**Offline speech-to-text and timestamped editing for Android**

[Download signed APK](https://github.com/bookunt3d/negaresh-android/releases/latest/download/Negaresh.apk) · [Latest release](https://github.com/bookunt3d/negaresh-android/releases/latest) · [راهنمای فارسی](README.md)

Android 7.0+ · ARM64 and x86_64

</div>

Negaresh uses TinyASR for on-device live, recorded, and imported audio transcription. Persian and English are bundled. Additional official language packs can be downloaded or imported and selected for automatic recognition.

<p align="center">
  <img src="docs/screenshots/negaresh-android.png" alt="Negaresh home screen" width="300">
  <img src="docs/screenshots/negaresh-microphone.png" alt="Negaresh microphone screen" width="300">
</p>

## Workflow

The home screen offers separate actions for live speech, recording, and opening a file. Recent projects appear below the actions. Use the bottom navigation for Home, Projects, and Settings.

- Start live transcription or record speech for a final pass. The microphone view offers full-screen captions and bookmarks.
- Open or share one or more audio or video files. The Android foreground queue shows progress and supports cancellation. Partial text is saved locally so it remains available if a job stops.
- Open a project in the searchable library. Edit, search, play a timestamp, replay a range, or re-transcribe a segment in another language. Speaker labels are editable. Separate stereo channels can be transcribed as separate speakers.
- Export text, DOCX, PDF, SRT, WebVTT, or a portable project archive. The project archive includes retained audio when available.
- Set templates and a glossary, change transcript size, choose dark appearance, or manage model packs in settings. Meeting notes select relevant existing segments and link back to their audio.

Automatic live recognition rechecks language after a long pause. Switches within a continuous utterance can be missed. Audio retention is optional. Microphone access is requested when capture starts, and capture ends when you leave the microphone screen. Internet access is used only for optional model downloads.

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
