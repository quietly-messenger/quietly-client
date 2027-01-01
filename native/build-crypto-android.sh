#!/usr/bin/env bash
# Cross-compiles libquietly_crypto for Android ABIs with the NDK, into
# native/build/android/<abi>/libquietly_crypto.so (picked up as jniLibs).
#
# Environment: ANDROID_NDK_HOME (or ANDROID_HOME/ndk/<version>), plus the
# QUIETLY_CRYPTO_* variables of build-crypto.sh. ABIS overrides the ABI list.
set -euo pipefail

here="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
api=26
abis="${ABIS:-arm64-v8a x86_64}"

ndk="${ANDROID_NDK_HOME:-}"
if [[ -z "$ndk" && -n "${ANDROID_HOME:-}" && -d "$ANDROID_HOME/ndk" ]]; then
  ndk="$(ls -d "$ANDROID_HOME"/ndk/* | sort -V | tail -1)"
fi
[[ -n "$ndk" && -d "$ndk" ]] || { echo "set ANDROID_NDK_HOME (or ANDROID_HOME with an NDK installed)" >&2; exit 1; }
host_tag="$(uname -s | tr '[:upper:]' '[:lower:]')-x86_64"
toolchain="$ndk/toolchains/llvm/prebuilt/$host_tag/bin"

for abi in $abis; do
  case "$abi" in
    arm64-v8a) goarch=arm64; cc="$toolchain/aarch64-linux-android$api-clang" ;;
    x86_64)    goarch=amd64; cc="$toolchain/x86_64-linux-android$api-clang" ;;
    armeabi-v7a) goarch=arm; cc="$toolchain/armv7a-linux-androideabi$api-clang" ;;
    *) echo "unsupported ABI $abi" >&2; exit 1 ;;
  esac
  out="$here/build/android/$abi"
  mkdir -p "$out"
  GOOS=android GOARCH="$goarch" CC="$cc" \
    BUILD_CRYPTO_OUT="$out" "$here/build-crypto.sh"
done
