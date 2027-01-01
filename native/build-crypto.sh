#!/usr/bin/env bash
# Builds the quietly-crypto C shared library that the client loads through FFI.
#
# The protocol (X3DH, Double Ratchet, sealed sender, padding, request signing,
# proof of work) is implemented exactly once, in quietly-crypto. The client
# never re-implements it (PROTOCOL.md §3, §16.1); it links this library.
#
# Environment:
#   QUIETLY_CRYPTO_DIR   use an existing quietly-crypto checkout instead of cloning
#   QUIETLY_CRYPTO_REPO  git URL to clone (default: the upstream repository)
#   QUIETLY_CRYPTO_REF   commit to build (default: pinned below)
#   GOOS / GOARCH / CC   cross-compile (needs a matching C toolchain for cgo)
#   BUILD_CRYPTO_OUT     output directory (default: native/build)
set -euo pipefail

# Pinned to quietly-crypto main at the merge of PR #1 (2027-01-01 audit fixes),
# which adds the expected-identity parameters to quietly_session_respond (audit H1) and
# quietly_initial_message_identity. Move this to a release tag once one exists.
DEFAULT_REF="4021725d3e3c0a88b700b7d16e869c054509c0b3"

here="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
out_dir="${BUILD_CRYPTO_OUT:-$here/build}"
repo="${QUIETLY_CRYPTO_REPO:-https://github.com/quietly-messenger/quietly-crypto}"
ref="${QUIETLY_CRYPTO_REF:-$DEFAULT_REF}"

goos="${GOOS:-$(go env GOOS)}"
case "$goos" in
  linux|android|freebsd) lib="libquietly_crypto.so" ;;
  darwin|ios)            lib="libquietly_crypto.dylib" ;;
  windows)               lib="quietly_crypto.dll" ;;
  *) echo "unsupported GOOS: $goos" >&2; exit 1 ;;
esac

if [[ -n "${QUIETLY_CRYPTO_DIR:-}" ]]; then
  # An existing checkout may have local changes, so it is always rebuilt, never taken from the stamp.
  src="$(cd "$QUIETLY_CRYPTO_DIR" && pwd)"
  ref="local-$(git -C "$src" rev-parse HEAD)-$(date +%s)"
  if [[ -n "$(git -C "$src" status --porcelain)" ]]; then
    echo "warning: $src has uncommitted changes; building them" >&2
  fi
else
  src="$here/src/quietly-crypto"
  if [[ ! -d "$src/.git" ]]; then
    mkdir -p "$here/src"
    git init -q "$src"
    git -C "$src" remote add origin "$repo"
  fi
  if ! git -C "$src" cat-file -e "$ref^{commit}" 2>/dev/null; then
    git -C "$src" fetch -q --depth 1 origin "$ref"
  fi
  if [[ -n "$(git -C "$src" status --porcelain)" ]]; then
    echo "native/src/quietly-crypto has local changes; delete native/src and build again" >&2
    exit 1
  fi
  git -C "$src" -c advice.detachedHead=false checkout -q "$ref"
  ref="$(git -C "$src" rev-parse HEAD)"
fi

stamp="$out_dir/.built-$goos-${GOARCH:-$(go env GOARCH)}"
if [[ -f "$out_dir/$lib" && -f "$stamp" && "$(cat "$stamp")" == "$ref" ]]; then
  echo "quietly-crypto $ref already built: $out_dir/$lib"
  exit 0
fi

ldflags="-s -w"
# Android 15+ devices may use 16 KiB pages; align the library for them.
[[ "$goos" == "android" ]] && ldflags="$ldflags -extldflags=-Wl,-z,max-page-size=16384"

mkdir -p "$out_dir"
(
  cd "$src"
  CGO_ENABLED=1 GOOS="$goos" go build -buildmode=c-shared -trimpath -buildvcs=false \
    -ldflags "$ldflags" -o "$out_dir/$lib" ./ffi
)
echo "$ref" > "$stamp"
echo "built quietly-crypto $ref: $out_dir/$lib"
