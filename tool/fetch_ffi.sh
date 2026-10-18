#!/usr/bin/env bash
# tool/fetch_ffi.sh — consume the quietly-crypto Android FFI artifacts
# (TASK-005 decision 3; TASK-004 R1). Never edits crypto sources; the client
# repo keeps no mirror copies of the crypto code (CLIENT_DESIGN.md §15).
#
# Sources, in priority order:
#   1. FFI_ARTIFACTS=<dir>  — an unpacked TASK-004 artifact containing
#                             dist/android/<abi>/libquietly_crypto.so,
#                             libquietly_crypto.h and COMMIT.
#   2. CRYPTO_DIR=<dir>     — a local quietly-crypto checkout; runs
#                             `make build-android` there first (needs NDK).
#   3. default              — CRYPTO_DIR=../quietly-crypto, repo-local build.
#
# Writes:
#   android/app/src/main/jniLibs/<abi>/libquietly_crypto.so   (three ABIs)
#   tool/ffi.lock                                             (commit + version + sha256)
set -euo pipefail

ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
ARTIFACT_SRC="${FFI_ARTIFACTS:-}"
CRYPTO_DIR="${CRYPTO_DIR:-}"
# Honor an explicit empty FFI_ARTIFACTS (=) by treating it as unset.
[ -n "$ARTIFACT_SRC" ] || ARTIFACT_SRC=""

ABIS="arm64-v8a armeabi-v7a x86_64"

err() { printf 'fetch_ffi: %s\n' "$*" >&2; exit 1; }

# --- locate the artifact dir -------------------------------------------------
if [ -n "$ARTIFACT_SRC" ]; then
  SRC_ROOT="$ARTIFACT_SRC"
  # Tolerate artifacts packed as <zip-root>/dist/android or direct dist/.
  if [ -d "$SRC_ROOT/dist/android" ]; then
    DIST="$SRC_ROOT/dist/android"
  elif [ -d "$SRC_ROOT/android" ]; then
    DIST="$SRC_ROOT/android"
  else
    DIST="$SRC_ROOT"
  fi
else
  [ -d "$CRYPTO_DIR" ] || err "no artifact source: set FFI_ARTIFACTS=<dir> or CRYPTO_DIR=<quietly-crypto checkout>"
  # Build if not already built.
  if [ ! -f "$CRYPTO_DIR/dist/android/arm64-v8a/libquietly_crypto.so" ]; then
    echo "fetch_ffi: building quietly-crypto for Android in $CRYPTO_DIR (needs NDK)..."
    ( cd "$CRYPTO_DIR" && make build-android )
  fi
  DIST="$CRYPTO_DIR/dist/android"
fi

# --- collect + verify --------------------------------------------------------
[ -f "$DIST/libquietly_crypto.h" ] || err "missing generated header: $DIST/libquietly_crypto.h"
[ -f "$DIST/COMMIT" ] || err "missing COMMIT marker: $DIST/COMMIT"
for abi in $ABIS; do
  [ -f "$DIST/$abi/libquietly_crypto.so" ] || err "missing artifact: $DIST/$abi/libquietly_crypto.so"
done

COMMIT="$(tr -d '[:space:]' < "$DIST/COMMIT")"
case "$COMMIT" in
  [0-9a-f]*) : ;;
  *) err "COMMIT does not look like a git sha: '$COMMIT'" ;;
esac

# --- install -----------------------------------------------------------------
JNILIBS="$ROOT/android/app/src/main/jniLibs"
mkdir -p "$JNILIBS"
for abi in $ABIS; do
  mkdir -p "$JNILIBS/$abi"
  cp -f "$DIST/$abi/libquietly_crypto.so" "$JNILIBS/$abi/libquietly_crypto.so"
done

# --- record provenance in tool/ffi.lock --------------------------------------
# Best-effort probe for the embedded quiet_version string ("0.1.0" style).
# `quietly_version` is authoritative at runtime (checked at startup, §4.8/§15);
# this only annotates ffi.lock.
for probe in 'grep -aoE "[^0-9A-Za-z](0\.[0-9]+\.[0-9]+)[^0-9A-Za-z]"' ; do
  VERSION="$(eval "$probe" "$DIST/arm64-v8a/libquietly_crypto.so" 2>/dev/null \
    | grep -oE "0\.[0-9]+\.[0-9]+" | tail -1 | tr -d '\n' )"
  [ -n "$VERSION" ] && break
done
VERSION="${VERSION:-unknown}"
HASH="$(sha256sum "$DIST/arm64-v8a/libquietly_crypto.so" | awk '{print $1}')"

cat > "$ROOT/tool/ffi.lock" <<EOF
# Quietly FFI consumption (TASK-005 decision 3)
#
# tool/fetch_ffi.sh copies the prebuilt crypto library for every Android ABI
# from either a local \`quietly-crypto\` build or an unpacked TASK-004 artifact
# into android/app/src/main/jniLibs/<abi>/libquietly_crypto.so, and records the
# crypto commit the artifacts were built from (plus the consumed version) here.
#
# Maintained by: \`tool/fetch_ffi.sh\` (hand edits lost on the next run).
# The values are hashed as a sanity check: changing the artifact without
# updating this file makes the build noisy instead of silently stale.

# \`git rev-parse HEAD\` of quietly-crypto at build time (dist/android/COMMIT).
crypto_commit: $COMMIT

# \`quietly_version\` reported by the consumed library.
library_version: $VERSION

# SHA-256 of the consumed arm64-v8a artifact, as an integrity cross-check.
sha256_arm64: $HASH
EOF

echo "fetch_ffi: installed $ABIS into jniLibs (quietly-crypto $COMMIT, version $VERSION)"
