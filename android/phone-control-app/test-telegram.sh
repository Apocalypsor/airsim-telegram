#!/bin/sh
# Bind form, pairing link, link status and contact lookup, with the real org.json.
set -eu
ROOT=$(CDPATH= cd -- "$(dirname -- "$0")" && pwd)
OUT="$ROOT/build/telegram-tests"
TASK_JAVA_HOME=${JAVA_HOME:-/opt/homebrew/opt/openjdk/libexec/openjdk.jdk/Contents/Home}
SDK=${ANDROID_SDK_ROOT:-${ANDROID_HOME:-/opt/homebrew/share/android-commandlinetools}}
ANDROID_JAR="$SDK/platforms/android-35/android.jar"
JSON_JAR="$ROOT/build/dependencies/json-20240303.jar"
rm -rf "$OUT"
mkdir -p "$OUT" "$ROOT/build/dependencies"
if [ ! -f "$JSON_JAR" ]; then
  curl -fsSL https://repo.maven.apache.org/maven2/org/json/json/20240303/json-20240303.jar -o "$JSON_JAR"
fi
test "$(shasum -a 256 "$JSON_JAR" | awk '{print $1}')" = 3cf6cd6892e32e2b4c1c39e0f52f5248a2f5b37646fdfbb79a66b46b618414ed
SRC="$ROOT/src/com/airsim/phonecontrol"
"$TASK_JAVA_HOME/bin/javac" --release 17 -encoding UTF-8 -cp "$JSON_JAR:$ANDROID_JAR" -d "$OUT" \
  "$SRC/TelegramPairing.java" "$SRC/TelegramLinkStatus.java" "$SRC/RelayHTTPException.java" "$SRC/ContactNames.java" \
  "$ROOT/test/com/airsim/phonecontrol/BridgeLog.java" \
  "$ROOT/test/telegram/com/airsim/phonecontrol/LocalContacts.java"
"$TASK_JAVA_HOME/bin/javac" --release 17 -encoding UTF-8 -cp "$OUT:$JSON_JAR" -d "$OUT" \
  "$ROOT"/test/android/content/*.java "$ROOT"/test/android/content/pm/*.java \
  "$ROOT"/test/telegram/com/airsim/phonecontrol/*Tests.java
"$TASK_JAVA_HOME/bin/java" -cp "$OUT:$JSON_JAR" com.airsim.phonecontrol.TelegramPairingTests
"$TASK_JAVA_HOME/bin/java" -cp "$OUT:$JSON_JAR" com.airsim.phonecontrol.ContactNamesTests
