#!/usr/bin/env bash
set -euo pipefail
cd "$(dirname "$0")"
: "${ANDROID_SDK_ROOT:?Set ANDROID_SDK_ROOT to the Android SDK}"
: "${TINYASR_DIR:?Set TINYASR_DIR to the TinyASR source}"
: "${FFMPEG_DIR:?Set FFMPEG_DIR to the FFmpeg source}"
ndk="${ANDROID_NDK_HOME:-$ANDROID_SDK_ROOT/ndk/28.2.13676358}"
toolchain="$ndk/toolchains/llvm/prebuilt/linux-x86_64/bin"
abi="$1"
case "$abi" in
    arm64-v8a) target=aarch64-linux-android; arch=aarch64 ;;
    x86_64) target=x86_64-linux-android; arch=x86_64 ;;
    *) echo "Unsupported Android ABI: $abi" >&2; exit 1 ;;
esac
compiler="$toolchain/${target}24-clang"
ffbuild="$PWD/build/ffmpeg-$abi"
CARGO_TARGET_DIR="$PWD/build/rust" cargo build --offline --manifest-path "$TINYASR_DIR/Cargo.toml" --release --features c-api --lib --target "$target" &
rust_build=$!
./configure-ffmpeg.sh "$FFMPEG_DIR" "$ffbuild" \
    --target-os=android --enable-cross-compile --arch="$arch" \
    --cc="$compiler" --ar="$toolchain/llvm-ar" --ranlib="$toolchain/llvm-ranlib" \
    --nm="$toolchain/llvm-nm" --strip="$toolchain/llvm-strip" --extra-cflags=-O2
wait "$rust_build"
mkdir -p "build/package/lib/$abi"
"$compiler" -std=c17 -O2 -fPIC -fvisibility=hidden -Wall -Wextra -Werror -shared \
    -I"$TINYASR_DIR/include" -I"$FFMPEG_DIR" -I"$ffbuild" \
    native/engine.c native/jni.c -Wl,--exclude-libs,ALL -Wl,--no-undefined \
    "$PWD/build/rust/$target/release/libtinyasr.a" \
    -Wl,--start-group "$ffbuild"/libavformat/libavformat.a "$ffbuild"/libavcodec/libavcodec.a \
    "$ffbuild"/libswresample/libswresample.a "$ffbuild"/libavutil/libavutil.a -Wl,--end-group \
    -lm -ldl -llog -o "build/package/lib/$abi/libnegaresh.so"
"$toolchain/llvm-strip" --strip-unneeded "build/package/lib/$abi/libnegaresh.so"
