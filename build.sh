#!/usr/bin/env bash
set -euo pipefail

ROOT_DIR="$(cd "$(dirname "$0")" && pwd)"
OUT_APK="${1:-$ROOT_DIR/launcher.apk}"

SDK_ROOT="${ANDROID_HOME:-${ANDROID_SDK_ROOT:-/opt/homebrew/share/android-commandlinetools}}"
export ANDROID_HOME="$SDK_ROOT"
export ANDROID_SDK_ROOT="$SDK_ROOT"
BUILD_TOOLS="${ANDROID_BUILD_TOOLS:-$(ls -d "$SDK_ROOT/build-tools/"* | sort -V | tail -n 1)}"

cd "$ROOT_DIR"
./gradlew --no-daemon assembleRelease

BUILT_APK="$ROOT_DIR/app/build/outputs/apk/release/app-release.apk"
if [[ ! -f "$BUILT_APK" ]]; then
  echo "Expected release APK not found at $BUILT_APK" >&2
  exit 1
fi
cp -f "$BUILT_APK" "$OUT_APK"

"$BUILD_TOOLS/apksigner" verify --print-certs "$OUT_APK"
"$BUILD_TOOLS/zipalign" -c -v 4 "$OUT_APK" | tail -n 3
echo "=== Permissions ==="
"$BUILD_TOOLS/aapt2" dump permissions "$OUT_APK"
ls -lh "$OUT_APK"
