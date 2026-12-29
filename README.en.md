<div align="center">

# Negaresh

**Offline Persian and English speech-to-text for Android**

[Download signed APK](https://github.com/bookunt3d/negaresh-android/releases/latest/download/Negaresh.apk) · [Latest release](https://github.com/bookunt3d/negaresh-android/releases/latest) · [راهنمای فارسی](README.md)

Android 7.0+ · ARM64 and x86_64 · About 45 MB

</div>

## Overview

Negaresh transcribes microphone speech and audio files on your device using TinyASR’s official Persian–English `en-fa` model. The APK includes the models and works offline from the first launch. Copy the transcript or save it as a UTF-8 text file.

## Screenshot

<p align="center">
  <img src="docs/screenshots/negaresh-android.png" alt="Negaresh’s Persian-language interface on Android" width="360">
</p>

Captured from the released APK running in the Android 7.0 emulator.

## Quick start

1. [Download and install the APK.](https://github.com/bookunt3d/negaresh-android/releases/latest/download/Negaresh.apk)
2. Select **خودکار** (Automatic), **فارسی** (Persian), or **English**.
3. Pick an audio source.

   | Source | Usage |
   | --- | --- |
   | **حالت زنده** (Live) | Start the microphone to see provisional text while you speak. Stop to finalize it. |
   | **ضبط صدا** (Record) | Record speech and transcribe it after you stop. |
   | **فایل صوتی** (Audio file) | Choose an existing audio file and tap Transcribe. |

4. Copy the result with **کپی متن** or export it with **ذخیرهٔ TXT**.

## Languages and formats

| Option | Behavior |
| --- | --- |
| **Automatic** | TinyLID detects the language in successive sections, favoring breaks at pauses. TinyASR keeps its transcription session when the language stays the same. |
| **Persian** or **English** | Sets one language for the entire file. |
| **Audio formats** | MP3, WAV, AAC/M4A, FLAC, Ogg Vorbis/Opus, WebM, and WMA. |

Live auto mode picks one language from the first speech and keeps it for the session. File and recorded auto mode can switch between sections, with lower reliability for switches within a short continuous phrase. For media with multiple tracks, the app automatically chooses an audio stream.

## Processing and privacy

Negaresh asks for microphone permission when you start a live session or recording. Capture stops when you leave the app. Live audio is processed directly. File and recorded audio use a private temporary copy that is removed after processing. The app declares no internet or broad storage permissions.

## Build from source

[Download the complete source bundle.](https://github.com/bookunt3d/negaresh-android/releases/latest/download/Negaresh-source.tar.gz) It includes the app code, models, and dependency sources.

Requirements are Linux x86_64, JDK 17 or later, Rust, GNU Make, Zip, Android SDK Platform 35, Build Tools 35.0.0, and NDK 28.2.13676358. Set `JAVA_HOME` and `ANDROID_SDK_ROOT` to the installed toolchains.

```bash
rustup target add aarch64-linux-android x86_64-linux-android
mkdir -p vendor/ffmpeg
tar -xf vendor/ffmpeg-7.1.4.tar.xz -C vendor/ffmpeg --strip-components=1

export TINYASR_DIR="$PWD/vendor/tinyasr"
export FFMPEG_DIR="$PWD/vendor/ffmpeg"
export MODELS_DIR="$PWD/vendor/models"

./build-apk.sh
```

The script builds `build/Negaresh.apk` and creates a private local signing key by default. For an existing key, set `APK_KEYSTORE`, `APK_KEY_ALIAS`, and `APK_STOREPASS_FILE`. Use the same signing key for subsequent updates.

## License and dependencies

Negaresh is licensed under GPL-3.0-or-later. See the third-party notices for the licenses and revisions of TinyASR, TinyLID, Silero VAD, and FFmpeg. [Project license](LICENSE) · [Third-party notices](NOTICE.md) · [TinyASR repository](https://github.com/dkaraush/tinyasr)
