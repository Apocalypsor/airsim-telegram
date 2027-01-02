#!/bin/bash
# Builds the debug APK, then runs every suite in test/. Names given as arguments select suites.
#
# A suite is a directory: its *Tests.java run on the JVM against the app's own classes, and every other
# file in it replaces an Android or app class. test/stubs holds the Android classes most suites share.
set -euo pipefail

ROOT=$(cd "$(dirname "$0")" && pwd)
export ANDROID_HOME=${ANDROID_SDK_ROOT:-${ANDROID_HOME:-/opt/homebrew/share/android-commandlinetools}}
if [ -n "${JAVA_HOME:-}" ]; then export PATH="$JAVA_HOME/bin:$PATH"; fi
JSON="$ROOT/build/dependencies/json.jar"
OUT="$ROOT/build/test"
SELECTED=" $* "

GRADLE=(writeTestClasspath)
# Calls that are missing on the oldest supported Android.
if [ "$SELECTED" = "  " ]; then GRADLE+=(lintDebug); fi
"$ROOT/build.sh" >/dev/null
"$ROOT/gradlew" --project-dir "$ROOT" --quiet "${GRADLE[@]}"
rm -rf "$OUT"
mkdir -p "$OUT" "$(dirname "$JSON")"
[ -f "$JSON" ] || curl -fsSL https://repo1.maven.org/maven2/org/json/json/20240303/json-20240303.jar -o "$JSON"
echo "3cf6cd6892e32e2b4c1c39e0f52f5248a2f5b37646fdfbb79a66b46b618414ed  $JSON" | shasum -a 256 -c - >/dev/null
CLASSPATH_ALL="$JSON:$(cat "$ROOT/build/test-classpath.txt"):$ANDROID_HOME/platforms/android-37.2/android.jar"

# suite <name> [source file or directory...]: later files replace earlier ones, the suite's own win.
suite() {
  local name=$1 out="$OUT/$1" path test package
  if [ "$SELECTED" != "  " ] && [[ "$SELECTED" != *" $name "* ]]; then return; fi
  shift
  mkdir -p "$out/src" "$out/classes"
  for path in "$@"; do
    if [ -d "$ROOT/$path" ]; then path="$path/."; fi
    cp -R "$ROOT/$path" "$out/src"
  done
  find "$out/src" -name '*Tests.java' -delete
  cp -R "$ROOT/test/$name/." "$out/src"
  find "$out/src" -name '*.java' > "$out/sources.txt"
  javac -encoding UTF-8 --release 17 -nowarn -cp "$CLASSPATH_ALL" -d "$out/classes" @"$out/sources.txt" 2> "$out/javac.log" \
    || { cat "$out/javac.log" >&2; exit 1; }
  for test in "$ROOT/test/$name"/*Tests.java; do
    package=$(sed -n 's/^package \(.*\);.*/\1/p' "$test")
    test=$(basename "$test" .java)
    java -ea:moe.dov.telesim... -Xmx256m -cp "$out/classes:$CLASSPATH_ALL" "$package.$test" > "$out/$test.log" 2>&1 \
      || { cat "$out/$test.log" >&2; echo "FAIL $name/$test" >&2; exit 1; }
    echo "ok $name/$test"
  done
}

suite core test/stubs
suite audio test/stubs
suite audio-policy test/stubs
suite relay test/stubs
suite cloud-call test/stubs
suite hangup test/stubs
suite sms-store test/stubs
suite sms-send test/stubs
suite sms-confirmation test/stubs
suite sim-mapping test/privileged test/stubs
suite sim-signals test/stubs/android/content/MemoryPreferences.java
suite mms test/stubs
suite privileged test/stubs/android/os/Build.java test/stubs/android/util/Log.java
suite bridge

if [ "$SELECTED" = "  " ]; then
  python3 "$ROOT/test/check_manifest.py"
  echo "All Android tests passed"
fi
