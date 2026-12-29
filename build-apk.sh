#!/usr/bin/env bash
set -euo pipefail
cd "$(dirname "$0")"

: "${ANDROID_SDK_ROOT:?Set ANDROID_SDK_ROOT to the Android SDK}"
: "${JAVA_HOME:?Set JAVA_HOME to a JDK 17 or newer}"
: "${TINYASR_DIR:?Set TINYASR_DIR to the TinyASR source}"
: "${FFMPEG_DIR:?Set FFMPEG_DIR to the FFmpeg source}"
: "${OCR_DIR:?Set OCR_DIR to the bundled OCR dependency archives under vendor/ocr}"
: "${MODELS_DIR:?Set MODELS_DIR to the official compressed en-fa, Silero VAD and TinyLID assets}"

export PATH="$JAVA_HOME/bin:$PATH"
tools="$ANDROID_SDK_ROOT/build-tools/35.0.0"

mkdir -p build/package/assets
for file in en-fa.tzf.gz silero_vad.onnx.gz tinylid.bin.gz; do
    gzip -t "$MODELS_DIR/$file"
    # A .gz asset is expanded and renamed by AGP before it reaches the APK.
    rm -f "build/package/assets/$file"
    cp "$MODELS_DIR/$file" "build/package/assets/${file%.gz}.gzip"
done
cp "$TINYASR_DIR/LICENSE" build/package/assets/TinyASR-LICENSE.txt
cp "$TINYASR_DIR/LICENSE-EXCEPTION.md" build/package/assets/TinyASR-LICENSE-EXCEPTION.md
cp "$FFMPEG_DIR/COPYING.LGPLv2.1" build/package/assets/FFmpeg-COPYING.LGPLv2.1.txt
cp "$FFMPEG_DIR/COPYING.LGPLv3" build/package/assets/FFmpeg-COPYING.LGPLv3.txt
cp licenses/Silero-VAD-MIT.txt build/package/assets/Silero-VAD-MIT.txt
cp NOTICE.md build/package/assets/NOTICE.md
cp -R assets/. build/package/assets/
python3 prepare-ocr.py "$OCR_DIR" build/package/assets/ocr

for abi in arm64-v8a x86_64; do
    ./build-native.sh "$abi"
done

android_build_dir="${ANDROID_BUILD_DIR:-build/android}"
"${GRADLE:-gradle}" --no-daemon "-PandroidBuildDir=$android_build_dir" assembleRelease
unsigned=$(find "$android_build_dir/outputs/apk/release" -maxdepth 1 -name '*-unsigned.apk' -print -quit)
test -n "$unsigned"
# Validate paths in the actual APK, after Gradle's asset transforms.
python3 - "$unsigned" <<'PY_CHECK_APK'
import sys
from zipfile import ZipFile

with ZipFile(sys.argv[1]) as apk:
    for name in ("en-fa.tzf", "silero_vad.onnx", "tinylid.bin"):
        with apk.open(f"assets/{name}.gzip") as stream:
            if stream.read(2) != b"\x1f\x8b":
                raise SystemExit(f"Bundled speech model is not gzip: {name}")
    for name in ("lexicon.txt", "words.tsv"):
        with apk.open(f"assets/ocr/models/{name}") as stream:
            signature = stream.read(2)
            if not signature or signature == b"\x1f\x8b":
                raise SystemExit(f"OCR dictionary is not plain text: {name}")
PY_CHECK_APK
aligned="$android_build_dir/negaresh-aligned.apk"
"$tools/zipalign" -P 16 -f 4 "$unsigned" "$aligned"

if [[ -z "${APK_KEYSTORE:-}" ]]; then
    APK_KEYSTORE="$PWD/build/local-signing.p12"
    APK_KEY_ALIAS=install
    export APK_STOREPASS_FILE="$PWD/build/local-signing.pw"
    if [[ ! -f "$APK_KEYSTORE" ]]; then
        (umask 077; od -An -N24 -tx1 /dev/urandom | tr -d ' \n' > "$APK_STOREPASS_FILE")
        keytool -genkeypair -noprompt -keystore "$APK_KEYSTORE" -storetype PKCS12 \
            -storepass:file "$APK_STOREPASS_FILE" -alias "$APK_KEY_ALIAS" -keyalg RSA \
            -keysize 3072 -validity 10000 -dname "CN=Negaresh"
    fi
fi

"$tools/apksigner" sign --ks "$APK_KEYSTORE" --ks-key-alias "${APK_KEY_ALIAS:?Set APK_KEY_ALIAS}" \
    --ks-pass "file:${APK_STOREPASS_FILE:?Set APK_STOREPASS_FILE}" --v4-signing-enabled false \
    --out build/Negaresh.apk "$aligned"
"$tools/apksigner" verify --verbose build/Negaresh.apk
"$tools/zipalign" -c -P 16 4 build/Negaresh.apk
