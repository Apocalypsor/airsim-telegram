#!/bin/bash
# Builds build/apk/telesim-debug.apk, or the signed release APK. See README.md for the variables.
set -euo pipefail

ROOT=$(cd "$(dirname "$0")" && pwd)
SDK=${ANDROID_SDK_ROOT:-${ANDROID_HOME:-/opt/homebrew/share/android-commandlinetools}}
TOOLS="$SDK/build-tools/35.0.0"
ANDROID_JAR="$SDK/platforms/android-35/android.jar"
if [ -n "${JAVA_HOME:-}" ]; then export PATH="$JAVA_HOME/bin:$PATH"; fi
VARIANT=${TELESIM_ANDROID_BUILD_VARIANT:-debug}
DEPS="$ROOT/build/dependencies"
OUT="$ROOT/build/apk"

case "$VARIANT" in
  debug) ;;
  release)
    : "${TELESIM_ANDROID_KEYSTORE:?set TELESIM_ANDROID_KEYSTORE for a release build}"
    : "${TELESIM_ANDROID_KEY_ALIAS:?set TELESIM_ANDROID_KEY_ALIAS for a release build}"
    : "${TELESIM_ANDROID_KEYSTORE_PASSWORD:?set TELESIM_ANDROID_KEYSTORE_PASSWORD for a release build}"
    : "${TELESIM_ANDROID_KEY_PASSWORD:?set TELESIM_ANDROID_KEY_PASSWORD for a release build}"
    ;;
  *) echo "TELESIM_ANDROID_BUILD_VARIANT must be debug or release" >&2; exit 1 ;;
esac

rm -rf "$OUT"
mkdir -p "$OUT/classes" "$OUT/dex" "$DEPS"

download() { # url file sha256
  [ -f "$2" ] || curl -fsSL "$1" -o "$2"
  echo "$3  $2" | shasum -a 256 -c - >/dev/null || { echo "checksum mismatch: $2" >&2; exit 1; }
}

download https://dl.google.com/dl/android/maven2/androidx/annotation/annotation/1.3.0/annotation-1.3.0.jar \
  "$DEPS/androidx-annotation.jar" 97dc45afefe3a1e421da42b8b6e9f90491477c45fc6178203e3a5e8a05ee8553
JARS=("$DEPS/androidx-annotation.jar")
while read -r name sha256; do
  download "https://repo1.maven.org/maven2/dev/rikka/shizuku/$name/13.1.5/$name-13.1.5.aar" \
    "$DEPS/shizuku-$name.aar" "$sha256"
  unzip -p "$DEPS/shizuku-$name.aar" classes.jar > "$DEPS/shizuku-$name.jar"
  JARS+=("$DEPS/shizuku-$name.jar")
done <<'SHIZUKU'
api 4def9bde498ef8626614c2fc5db9af4749c86f16f6c33e3f5658d35e70bab59b
aidl 33fe7191cdd69fcb66d649264f3b0c47acb2f3d6343afc05b98dbbff6f221963
shared 4659642c9339be0a26e9c65bb8648f7ad6d8f4a465f557993ccbc78802381635
provider b0f18cd9812464ec171c53cac93a819fe411718a3965c311f01eb4de265381b3
SHIZUKU

find "$ROOT/src" -name '*.java' > "$OUT/sources.txt"
javac -encoding UTF-8 --release 17 \
  -classpath "$ANDROID_JAR:$(IFS=:; echo "${JARS[*]}")" -d "$OUT/classes" @"$OUT/sources.txt"
(cd "$OUT/classes" && zip -qr "$OUT/classes.jar" .)
"$TOOLS/d8" --lib "$ANDROID_JAR" --min-api 29 --output "$OUT/dex" "$OUT/classes.jar" "${JARS[@]}"

MANIFEST="$OUT/AndroidManifest.xml"
cp "$ROOT/AndroidManifest.xml" "$MANIFEST"
if [ "$VARIANT" = release ]; then
  sed 's/android:debuggable="true"/android:debuggable="false"/' "$ROOT/AndroidManifest.xml" > "$MANIFEST"
fi
LINK=(-o "$OUT/unsigned.apk" -I "$ANDROID_JAR" --manifest "$MANIFEST" --replace-version)
if [ -n "${TELESIM_VERSION_NAME:-}" ]; then LINK+=(--version-name "$TELESIM_VERSION_NAME"); fi
if [ -n "${TELESIM_VERSION_CODE:-}" ]; then LINK+=(--version-code "$TELESIM_VERSION_CODE"); fi
"$TOOLS/aapt2" compile --dir "$ROOT/res" -o "$OUT/resources.zip"
"$TOOLS/aapt2" link "${LINK[@]}" "$OUT/resources.zip"
(cd "$OUT/dex" && zip -q "$OUT/unsigned.apk" classes*.dex)
"$TOOLS/zipalign" -f 4 "$OUT/unsigned.apk" "$OUT/aligned.apk"

APK="$OUT/telesim-$VARIANT.apk"
if [ "$VARIANT" = debug ]; then
  KEYSTORE="$ROOT/build/debug.keystore"
  if [ ! -f "$KEYSTORE" ]; then
    keytool -genkeypair -keystore "$KEYSTORE" -storepass android -keypass android -alias androiddebugkey \
      -dname "CN=TeleSIM Debug" -keyalg RSA -keysize 2048 -validity 3650 >/dev/null 2>&1
  fi
  SIGN=(--ks "$KEYSTORE" --ks-pass pass:android)
else
  SIGN=(--ks "$TELESIM_ANDROID_KEYSTORE" --ks-key-alias "$TELESIM_ANDROID_KEY_ALIAS"
    --ks-pass env:TELESIM_ANDROID_KEYSTORE_PASSWORD --key-pass env:TELESIM_ANDROID_KEY_PASSWORD)
fi
"$TOOLS/apksigner" sign "${SIGN[@]}" --out "$APK" "$OUT/aligned.apk"
"$TOOLS/apksigner" verify --print-certs "$APK"
echo "$APK"
