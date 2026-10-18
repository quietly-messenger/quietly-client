#!/usr/bin/env bash
# Runs the host-side FFI integration tests against a locally built
# quietly-crypto library (TASK-005 M1: X3DH, padding, sealing, PoW through the
# real isolate plumbing).
#
#   tool/test_ffi.sh                     # all tests
#   tool/test_ffi.sh test/ffi_crypto_roundtrip_test.dart
#
# Uses/creates ../quietly-crypto/dist/libquietly_crypto.so (CRYPTO_DIR to
# override the checkout location). CI runs the same script after building the
# pinned commit.
set -euo pipefail

cd "$(dirname "$0")/.."

CRYPTO_DIR=${CRYPTO_DIR:-../quietly-crypto}
LIB="$CRYPTO_DIR/dist/libquietly_crypto.so"

if [ ! -f "$LIB" ]; then
  echo "==> building host crypto library ($CRYPTO_DIR)"
  ( cd "$CRYPTO_DIR" && make build-linux )
fi

if [ ! -f "$LIB" ]; then
  echo "error: $LIB not found after build" >&2
  exit 1
fi

FFI_LIBRARY="$PWD/$LIB" flutter test "$@"
