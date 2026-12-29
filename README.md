# Negaresh · نگارش

Android 7.0+ audio-to-text for ARM64 and x86_64. Choose a file, select automatic, Persian or English recognition, and tap «تبدیل به متن». Copy the transcription or save it as a UTF-8 text file.

TinyASR's official `en-fa` model, TinyLID and Silero VAD are bundled. In automatic mode, the app uses TinyLID on successive sections of audio, favoring breaks at pauses. It keeps the TinyASR file session when the language stays the same. Language changes inside a short continuous phrase can be missed. The explicit modes use one language for the file.

FFmpeg decodes common local formats including MP3, WAV, AAC/M4A, FLAC, Ogg Vorbis/Opus, WebM and WMA. The first/default audio stream is used for media with multiple tracks. The app uses the system document picker, copies the selected file into its private cache for decoding, and deletes the copy after processing. It declares no network, storage or microphone permissions.

## Build from the source bundle

Requirements are Linux x86_64, a JDK 17 or newer, Rust with the two Android targets, Android platform 35 and build-tools 35.0.0, Android NDK 28.2.13676358, GNU Make and Zip. Set `JAVA_HOME` and `ANDROID_SDK_ROOT` to the installed toolchains.

```bash
rustup target add aarch64-linux-android x86_64-linux-android
mkdir -p vendor/ffmpeg
tar -xf vendor/ffmpeg-7.1.4.tar.xz -C vendor/ffmpeg --strip-components=1
export TINYASR_DIR="$PWD/vendor/tinyasr"
export FFMPEG_DIR="$PWD/vendor/ffmpeg"
export MODELS_DIR="$PWD/vendor/models"
./build-apk.sh
```

The APK is built at `build/Negaresh.apk`. By default the script creates a private local signing key. To use an existing key, set `APK_KEYSTORE`, `APK_KEY_ALIAS` and `APK_STOREPASS_FILE` to the keystore path, key alias and a local password file. Use the same key for subsequent updates. Third-party licenses and upstream revisions are listed in [NOTICE.md](NOTICE.md).
