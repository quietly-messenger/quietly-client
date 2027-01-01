#!/usr/bin/env bash
# Boots a headless Android emulator, runs the given command and shuts the emulator down.
# Usage: API=34 tools/ci/emulator.sh ./gradlew :phone-check:connectedDebugAndroidTest
# Needs ANDROID_HOME and a usable /dev/kvm (GitHub's ubuntu runners have both).
set -euo pipefail

api="${API:-34}"
image="system-images;android-$api;default;x86_64"
# The tools disagree about the default folder when XDG_CONFIG_HOME is set.
export ANDROID_AVD_HOME="${RUNNER_TEMP:-${TMPDIR:-/tmp}}/quietly-avd"
mkdir -p "$ANDROID_AVD_HOME"
bin="$ANDROID_HOME/cmdline-tools/latest/bin"

log() { "$@" > setup.log 2>&1 || { tail -40 setup.log >&2; echo "failed: $*" >&2; exit 1; }; }
log "$bin/sdkmanager" --install "$image" emulator platform-tools < <(yes 2> /dev/null)
log "$bin/avdmanager" create avd --force --name ci --package "$image" --device pixel_6 <<< no
"$ANDROID_HOME/emulator/emulator" -avd ci -no-window -no-audio -no-boot-anim -no-snapshot -gpu swiftshader_indirect -camera-back none \
  > emulator.log 2>&1 &
pid=$!
adb="$ANDROID_HOME/platform-tools/adb"
trap '"$adb" emu kill > /dev/null 2>&1 || true; wait "$pid" 2> /dev/null || true' EXIT

for _ in $(seq 1 120); do
  [[ "$("$adb" shell getprop sys.boot_completed 2> /dev/null | tr -d '\r')" == 1 ]] && break
  kill -0 "$pid" 2> /dev/null || { tail -50 emulator.log >&2; exit 1; }
  sleep 2
done
[[ "$("$adb" shell getprop sys.boot_completed | tr -d '\r')" == 1 ]] || { echo "the emulator did not boot" >&2; exit 1; }
"$adb" shell 'settings put global window_animation_scale 0; settings put global transition_animation_scale 0; settings put global animator_duration_scale 0'

"$@"
