#!/usr/bin/env bash
set -euo pipefail
NDK=/root/android-sdk/ndk
SYSROOT=$NDK/toolchains/llvm/prebuilt/linux-x86_64/sysroot
CLANG_RT=$(ls -d "$NDK"/toolchains/llvm/prebuilt/linux-x86_64/lib/clang/*/lib/linux 2>/dev/null | head -1)
exec clang --target=aarch64-linux-android26 --sysroot="$SYSROOT" -fuse-ld=lld -Wl,-z,max-page-size=16384 -L"$SYSROOT/usr/lib/aarch64-linux-android/26" -L/root/android-sdk/stub ${CLANG_RT:+-L"$CLANG_RT"} "$@"
