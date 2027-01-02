#!/usr/bin/env bash
# Lets the connected phone or emulator reach the test server as localhost, which is the only address that debug builds
# of the app talk to without TLS, and runs a command.
set -euo pipefail
port="${QUIETLY_PHONE_SERVER##*:}"
"$ANDROID_HOME/platform-tools/adb" reverse "tcp:$port" "tcp:$port"
"$@"
