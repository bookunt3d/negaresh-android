#!/usr/bin/env bash
set -euo pipefail
source_dir=$(realpath "$1")
build_dir=$(realpath -m "$2")
shift 2
mkdir -p "$build_dir"
cd "$build_dir"
if [[ ! -f ffbuild/config.mak ]]; then
    "$source_dir/configure" \
        --disable-all --enable-avcodec --enable-avformat --enable-swresample \
        --enable-static --disable-shared --enable-pic --disable-autodetect \
        --disable-network --disable-doc --disable-x86asm \
        --enable-protocol=file \
        --enable-demuxer=aac,ac3,aiff,amr,ape,asf,au,caf,dts,dtshd,eac3,flac,flv,latm,matroska,mov,mp3,mpegps,mpegts,ogg,rm,tta,w64,wav,wv,dsf,dsdiff,mlp,truehd,loas,tak,shn,ac4 \
        --enable-decoder='aac*,mp1*,mp2*,mp3*,pcm*,adpcm*,vorbis,opus,flac,alac,wma*,ac3*,eac3,amr*,gsm*,ape,tta,wavpack,speex,atrac*,cook,qdm2,truehd,dca,als,dsd*,mlp,shorten,tak,ac4,nellymoser,ra_144,ra_288,sipr,metasound' \
        --enable-parser=aac,aac_latm,ac3,mpegaudio,opus,flac,dca,vorbis,mlp,tak \
        "$@"
fi
make -j"${JOBS:-3}"
