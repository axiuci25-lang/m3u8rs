#!/usr/bin/env bash
# 只用于本机跑 CLI 冒烟测试的链接包装：可执行文件（-pie）需要补 libunwind.a，
# cdylib（带 --version-script 的 .so）不能补，否则符号版本脚本会报错。
set -euo pipefail
RT=/root/android-sdk/ndk/toolchains/llvm/prebuilt/linux-x86_64/lib/clang/18/lib/linux/aarch64
for a in "$@"; do
  case "$a" in
    -Wl,--version-script=*) exec "$(dirname "$0")/cc-aarch64.sh" "$@" ;;
  esac
done
exec "$(dirname "$0")/cc-aarch64.sh" "$@" "$RT/libunwind.a"
