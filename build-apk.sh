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
android="$ANDROID_SDK_ROOT/platforms/android-35/android.jar"
tools="$ANDROID_SDK_ROOT/build-tools/35.0.0"

# Java outputs must be rebuilt after classes or anonymous callbacks are removed.
rm -rf -- build/classes build/dex build/generated
mkdir -p build/{classes,dex,generated,package/assets}
for file in en-fa.tzf.gz silero_vad.onnx.gz tinylid.bin.gz; do
    gzip -t "$MODELS_DIR/$file"
    cp "$MODELS_DIR/$file" "build/package/assets/$file"
done
cp "$TINYASR_DIR/LICENSE" build/package/assets/TinyASR-LICENSE.txt
cp "$TINYASR_DIR/LICENSE-EXCEPTION.md" build/package/assets/TinyASR-LICENSE-EXCEPTION.md
cp "$FFMPEG_DIR/COPYING.LGPLv2.1" build/package/assets/FFmpeg-COPYING.LGPLv2.1.txt
cp "$FFMPEG_DIR/COPYING.LGPLv3" build/package/assets/FFmpeg-COPYING.LGPLv3.txt
cp licenses/Silero-VAD-MIT.txt build/package/assets/Silero-VAD-MIT.txt
cp NOTICE.md build/package/assets/NOTICE.md
cp -R assets/. build/package/assets/
python3 prepare-ocr.py "$OCR_DIR" build/package/assets/ocr

"$tools/aapt2" compile --dir res -o build/resources.zip
"$tools/aapt2" link -I "$android" --manifest AndroidManifest.xml \
    --java build/generated -A build/package/assets -0 gz -o build/base.apk build/resources.zip
mapfile -t sources < <(find java build/generated -name '*.java' | sort)
javac -encoding UTF-8 --release 8 -classpath "$android" -d build/classes "${sources[@]}"
jar cf build/classes.jar -C build/classes .
"$tools/d8" --release --min-api 24 --lib "$android" --output build/dex build/classes.jar
cp build/dex/classes.dex build/package/
for abi in arm64-v8a x86_64; do
    ./build-native.sh "$abi"
done

cp build/base.apk build/unsigned.apk
(
    cd build/package
    zip -q -0 ../unsigned.apk classes.dex lib/arm64-v8a/libnegaresh.so lib/x86_64/libnegaresh.so
)
"$tools/zipalign" -P 16 -f 4 build/unsigned.apk build/aligned.apk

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
    --out build/Negaresh.apk build/aligned.apk
"$tools/apksigner" verify --verbose build/Negaresh.apk
"$tools/zipalign" -c -P 16 4 build/Negaresh.apk
