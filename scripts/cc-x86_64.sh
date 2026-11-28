#!/usr/bin/env bash
set -euo pipefail
NDK=/root/android-sdk/ndk
SYSROOT=$NDK/toolchains/llvm/prebuilt/linux-x86_64/sysroot
CLANG_RT=$(ls -d "$NDK"/toolchains/llvm/prebuilt/linux-x86_64/lib/clang/*/lib/linux 2>/dev/null | head -1)
exec clang --target=x86_64-linux-android26 --sysroot="$SYSROOT" -fuse-ld=lld -L"$SYSROOT/usr/lib/x86_64-linux-android/26" ${CLANG_RT:+-L"$CLANG_RT"} "$@"
