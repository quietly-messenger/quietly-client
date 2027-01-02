#!/usr/bin/env bash
# Lets a phone on a USB cable reach a server on this computer as http://localhost:<port>.
# Nothing travels over the network. Works with debug builds only.
# Usage: tools/phone-server.sh [port]      (default 8080)
#        tools/phone-server.sh --stop
set -euo pipefail

adb="${ADB:-$(command -v adb || echo "${ANDROID_HOME:-}/platform-tools/adb")}"
[[ -x "$adb" ]] || { echo "adb not found: install Android platform-tools or set ADB" >&2; exit 1; }

if [[ "${1:-}" == "--stop" ]]; then
  "$adb" reverse --remove-all
  echo "the phone no longer reaches this computer"
  exit 0
fi
port="${1:-8080}"
[[ "$port" =~ ^[0-9]+$ ]] || { echo "usage: $0 [port] | --stop" >&2; exit 2; }
"$adb" reverse "tcp:$port" "tcp:$port" > /dev/null
echo "in the debug app on the phone, use the server http://localhost:$port"
