#!/usr/bin/env bash
# 构建一个最小 ffmpeg（只要 mpegts→mp4 的流复制能力），产物直接进 jniLibs，
# AGP 会把它解包到 nativeLibraryDir 供 Rust 侧 exec。
#
# 注意：这台机器的 NDK 预编译 clang 是 x86_64 的宿主二进制，跑不起来；
# 所以用系统 aarch64 clang + NDK sysroot（scripts/cc-aarch64.sh）。
# 链接成动态 PIE（interpreter=/system/bin/linker64）：静态链接出来的 bionic 可执行文件
# TLS 段对齐只有 8，真机 linker 直接拒（"TLS segment is underaligned ... needs 64"）。
set -euo pipefail
ROOT="$(cd "$(dirname "$0")/.." && pwd)"
WORK=/root/workspace/build/ffmpeg
SRC="$WORK/ffmpeg-7.1"
OUT="$ROOT/app/src/main/jniLibs/arm64-v8a/libffmpeg.so"
CC="$ROOT/scripts/cc-aarch64.sh"
TARBALL=ffmpeg-7.1.tar.xz
URL=https://ffmpeg.org/releases/ffmpeg-7.1.tar.xz

mkdir -p "$WORK"
cd "$WORK"
if [ ! -f "$SRC/configure" ]; then
  [ -f "$TARBALL" ] || curl -fL --retry 5 -C - -o "$TARBALL" "$URL"
  tar xf "$TARBALL"
fi

cd "$SRC"
./configure \
  --cc="$CC" --cxx="$CC" --ld="$CC" --ar=ar --ranlib=ranlib --nm=nm --strip=strip \
  --target-os=android --arch=aarch64 --cpu=armv8-a --enable-cross-compile \
  --disable-everything --disable-doc --disable-network --disable-autodetect \
  --disable-programs --disable-shared --enable-static --enable-small \
  --enable-ffmpeg --enable-avformat --enable-avcodec --enable-avutil \
  --enable-demuxer=mpegts --enable-demuxer=aac --enable-demuxer=mov --enable-muxer=mp4 --enable-protocol=file \
  --enable-parser=h264 --enable-parser=h265 --enable-parser=aac \
  --enable-decoder=aac --enable-bsf=aac_adtstoasc,extract_extradata \
  --extra-cflags="-fPIE -O2" \
  --extra-ldflags="-pie -Wl,-z,max-page-size=16384"

make -j2 ffmpeg
cp ffmpeg "$OUT"
chmod 644 "$OUT"
ls -l "$OUT"
echo ffmpeg-done
