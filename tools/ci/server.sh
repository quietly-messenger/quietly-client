#!/usr/bin/env bash
# Runs a command next to a throwaway quietly-server with open registration, for the tests that need one.
# Usage: tools/ci/server.sh ./gradlew :core:jvmTest :app:desktopTest
# Needs git, Go and PostgreSQL. A server of your own works as well: set QUIETLY_TEST_SERVER and leave this script out.
set -euo pipefail

repo="${QUIETLY_SERVER_REPO:-https://github.com/quietly-messenger/quietly-server}"
ref="${QUIETLY_SERVER_REF:-28d5deb153956d9bce548a379843bd799a2d1ec0}"
port="${PORT:-8080}"
db_port="${DB_PORT:-54329}"

dir="$(mktemp -d)"
pid=""
stop() {
  [ -n "$pid" ] && kill "$pid" 2> /dev/null && wait "$pid" 2> /dev/null || true
  rm -rf "$dir"
}
trap stop EXIT
git init -q "$dir/src"
git -C "$dir/src" fetch -q --depth 1 "$repo" "$ref"
git -C "$dir/src" checkout -q FETCH_HEAD

REGISTRATION=open PORT="$port" DB_PORT="$db_port" bash "$dir/src/scripts/dev-server.sh" > "$dir/log" 2>&1 &
pid=$!
for _ in $(seq 1 120); do
  grep -q "listening" "$dir/log" && break
  kill -0 "$pid" 2> /dev/null || { cat "$dir/log" >&2; exit 1; }
  sleep 1
done
grep -q "listening" "$dir/log" || { cat "$dir/log" >&2; echo "the server did not start" >&2; exit 1; }

export QUIETLY_TEST_SERVER="http://localhost:$port"
export QUIETLY_TEST_DATABASE="postgresql://quietly@127.0.0.1:$db_port/postgres?sslmode=disable"
export QUIETLY_PHONE_SERVER="$QUIETLY_TEST_SERVER"
"$@"
