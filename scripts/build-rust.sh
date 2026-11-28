#!/usr/bin/env bash
set -euo pipefail
ROOT="$(cd "$(dirname "$0")/.." && pwd)"
CORE="$ROOT/core"
JNILIBS="$ROOT/app/src/main/jniLibs"
CCDIR="$ROOT/scripts"
export PATH="$HOME/.cargo/bin:$PATH"
chmod +x "$CCDIR"/cc-aarch64.sh "$CCDIR"/cc-x86_64.sh

build_one() {
  triple="$1"; abi="$2"
  echo "==> $triple ($abi)"
  ( cd "$CORE" && cargo build --release --features jni-bridge --target "$triple" )
  mkdir -p "$JNILIBS/$abi"
  cp "$CORE/target/$triple/release/libm3u8rs.so" "$JNILIBS/$abi/libm3u8rs.so"
  strip --strip-unneeded "$JNILIBS/$abi/libm3u8rs.so" 2>/dev/null || true
  ls -l "$JNILIBS/$abi/libm3u8rs.so"
}

export CARGO_TARGET_AARCH64_LINUX_ANDROID_LINKER="$CCDIR/cc-aarch64.sh"
export CC_aarch64_linux_android="$CCDIR/cc-aarch64.sh"
export AR_aarch64_linux_android="ar"
export RANLIB_aarch64_linux_android="ranlib"
export CXX_aarch64_linux_android="$CCDIR/cc-aarch64.sh"
build_one aarch64-linux-android arm64-v8a

echo "rust-done"
