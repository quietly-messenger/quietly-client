#!/usr/bin/env bash
# tool/check_alignment.sh — assert every shipped .so is 16 KB page aligned
# (TASK-004 R1.3日线 style client-side check; M4 release list item).
# Usage: tool/check_alignment.sh [file.so ...] other paths...
set -euo pipefail

fail=0
files="${*:-}"
[ -n "$files" ] || files=$(find android/app/src/main/jniLibs -name '*.so' 2>/dev/null)
[ -n "$files" ] || { echo "check_alignment: no .so files found"; exit 0; }

for f in $files; do
  [ -f "$f" ] || { echo "check_alignment: missing $f"; fail=1; continue; }
  # LOAD segments only — DYNAMIC/RELRO do not carry the page-size property.
  aligns="$(readelf -lW "$f" 2>/dev/null | awk '$1=="LOAD" {print $NF}' | sort -u)"
  bad=0
  for a in $aligns; do
    [ "$a" = "0x4000" ] || bad=1
  done
  if [ -z "$aligns" ]; then
    echo "check_alignment: could not read LOAD alignment of $f"; fail=1
  elif [ "$bad" -ne 0 ]; then
    echo "check_alignment: MISALIGNED (need 0x4000): $f -> $aligns"; fail=1
  else
    echo "check_alignment: ok (16 KB): $f"
  fi
done
exit "$fail"
