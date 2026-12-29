#!/usr/bin/env bash
# Capture the currently visible Android screen at its native physical pixel size.
set -euo pipefail

LABEL="${1:-native}"
OUT_DIR="${2:-test/visual-parity/results}"
ADB_BIN="${ADB:-adb}"
SAFE_LABEL="$(printf '%s' "$LABEL" | tr -cd 'A-Za-z0-9._-')"
[[ -n "$SAFE_LABEL" ]] || { echo "Invalid screenshot label" >&2; exit 2; }

command -v "$ADB_BIN" >/dev/null 2>&1 || {
  echo "adb not found; install Android platform-tools" >&2
  exit 2
}
mkdir -p "$OUT_DIR"
"$ADB_BIN" get-state >/dev/null

TMP="/sdcard/html2mp4-visual-${SAFE_LABEL}.png"
"$ADB_BIN" shell screencap -p "$TMP"
"$ADB_BIN" pull "$TMP" "$OUT_DIR/${SAFE_LABEL}.png" >/dev/null
"$ADB_BIN" shell rm -f "$TMP" >/dev/null

{
  echo "label=$SAFE_LABEL"
  echo "captured_at_utc=$(date -u +%Y-%m-%dT%H:%M:%SZ)"
  echo "model=$("$ADB_BIN" shell getprop ro.product.model | tr -d '\r')"
  echo "manufacturer=$("$ADB_BIN" shell getprop ro.product.manufacturer | tr -d '\r')"
  echo "android_release=$("$ADB_BIN" shell getprop ro.build.version.release | tr -d '\r')"
  echo "webview_package=$("$ADB_BIN" shell dumpsys webviewupdate 2>/dev/null | tr '\n' ' ' | sed 's/[[:space:]]\+/ /g')"
  echo "wm_size=$("$ADB_BIN" shell wm size | tr -d '\r')"
  echo "wm_density=$("$ADB_BIN" shell wm density | tr -d '\r')"
} > "$OUT_DIR/${SAFE_LABEL}.txt"

echo "Screenshot: $OUT_DIR/${SAFE_LABEL}.png"
echo "Metadata:   $OUT_DIR/${SAFE_LABEL}.txt"
