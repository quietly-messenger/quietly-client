#!/usr/bin/env bash
# Fails if a release build contains something that belongs to development builds only.
# Usage: tools/ci/check-release.sh android|desktop      (after :app:assembleRelease or :app:createDistributable)
set -euo pipefail
cd "$(dirname "${BASH_SOURCE[0]}")/../.."

fail() { echo "release check: $1" >&2; exit 1; }

case "${1:-}" in
  android)
    apk="$(ls app/build/outputs/apk/release/*.apk | head -1)"
    aapt2="$(ls -d "${ANDROID_HOME:?}"/build-tools/* | sort -V | tail -1)/aapt2"
    manifest="$("$aapt2" dump xmltree --file AndroidManifest.xml "$apk")"
    grep -q 'usesCleartextTraffic.*=false' <<< "$manifest" || fail "cleartext traffic is not switched off"
    grep -q 'debuggable.*=true' <<< "$manifest" && fail "the APK is debuggable"
    grep -q 'networkSecurityConfig' <<< "$manifest" && fail "the debug network configuration is in the APK"
    grep -q 'allowBackup.*=false' <<< "$manifest" || fail "backups are not switched off"
    grep -q 'package="org.quietly.app"' <<< "$manifest" || fail "unexpected application id"
    echo "release APK is clean: $apk"
    ;;
  desktop)
    dir=app/build/compose/binaries/main/app
    [[ -d "$dir" ]] || fail "run :app:createDistributable first"
    [[ -z "$(find "$dir" -name 'dev-http*')" ]] || fail "the dev-http module is in the package"
    while IFS= read -r jar; do
      unzip -l "$jar" | grep -qE 'org/quietly/devhttp|META-INF/services/org.quietly' && fail "development code in $jar"
    done < <(find "$dir" -name '*.jar')
    echo "desktop package is clean"
    ;;
  *) echo "usage: $0 android|desktop" >&2; exit 2 ;;
esac
