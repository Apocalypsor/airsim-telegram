#!/bin/bash
# Builds build/apk/telesim-debug.apk, or the signed release APK. See README.md for the variables.
set -euo pipefail

ROOT=$(cd "$(dirname "$0")" && pwd)
export ANDROID_HOME=${ANDROID_SDK_ROOT:-${ANDROID_HOME:-/opt/homebrew/share/android-commandlinetools}}
VARIANT=${TELESIM_ANDROID_BUILD_VARIANT:-debug}
OUT="$ROOT/build/apk"

case "$VARIANT" in
  debug) TASK=assembleDebug ;;
  release)
    TASK=assembleRelease
    : "${TELESIM_ANDROID_KEYSTORE:?set TELESIM_ANDROID_KEYSTORE for a release build}"
    : "${TELESIM_ANDROID_KEY_ALIAS:?set TELESIM_ANDROID_KEY_ALIAS for a release build}"
    : "${TELESIM_ANDROID_KEYSTORE_PASSWORD:?set TELESIM_ANDROID_KEYSTORE_PASSWORD for a release build}"
    : "${TELESIM_ANDROID_KEY_PASSWORD:?set TELESIM_ANDROID_KEY_PASSWORD for a release build}"
    ;;
  *) echo "TELESIM_ANDROID_BUILD_VARIANT must be debug or release" >&2; exit 1 ;;
esac

"$ROOT/gradlew" --project-dir "$ROOT" --quiet "$TASK"
rm -rf "$OUT"
mkdir -p "$OUT"
cp "$ROOT/build/outputs/apk/$VARIANT/telesim-$VARIANT.apk" "$OUT"
"$ANDROID_HOME/build-tools/37.0.0/apksigner" verify --print-certs "$OUT/telesim-$VARIANT.apk"
echo "$OUT/telesim-$VARIANT.apk"
