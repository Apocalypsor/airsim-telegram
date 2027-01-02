#!/bin/bash
# Formats the Java and Kotlin code. --check only lists the files that need it; file names limit it to those.
set -euo pipefail

ROOT=$(cd "$(dirname "$0")" && pwd)
TOOLS="$ROOT/build/dependencies"
JAVA_JAR="$TOOLS/google-java-format-2.0.0.jar"
KOTLIN_JAR="$TOOLS/ktfmt-0.64.jar"
if [ -n "${JAVA_HOME:-}" ]; then export PATH="$JAVA_HOME/bin:$PATH"; fi

download() { # url file sha256
  [ -f "$2" ] || curl -fsSL "$1" -o "$2"
  echo "$3  $2" | shasum -a 256 -c - >/dev/null || { echo "checksum mismatch: $2" >&2; exit 1; }
}

mkdir -p "$TOOLS"
download https://github.com/google/google-java-format/releases/download/v2.0.0/google-java-format-2.0.0-all-deps.jar \
  "$JAVA_JAR" c78feb48c549fa7114b7ea11db3b456808f7b371ffe84e6643a44dd2f9588639
download https://repo1.maven.org/maven2/com/facebook/ktfmt/0.64/ktfmt-0.64-with-dependencies.jar \
  "$KOTLIN_JAR" 5b3d5286fd2defcc7dc8e28c21ddf156cc6b2d8682bdcd929ce4333e7a6201f2

CHECK=false
if [ "${1:-}" = --check ]; then CHECK=true; shift; fi
if [ $# -eq 0 ]; then
  cd "$ROOT"
  while IFS= read -r file; do set -- "$@" "$file"; done \
    < <(find src ui test ./*.gradle.kts \( -name '*.java' -o -name '*.kt' -o -name '*.kts' \) | sort)
fi
JAVA=() KOTLIN=()
for file in "$@"; do
  case "$file" in *.java) JAVA+=("$file") ;; *) KOTLIN+=("$file") ;; esac
done

if "$CHECK"; then
  if [ ${#JAVA[@]} -gt 0 ]; then java -jar "$JAVA_JAR" --aosp --dry-run --set-exit-if-changed "${JAVA[@]}"; fi
  if [ ${#KOTLIN[@]} -gt 0 ]; then java -jar "$KOTLIN_JAR" --kotlinlang-style --quiet --dry-run --set-exit-if-changed "${KOTLIN[@]}"; fi
else
  # Long strings that get split settle on the second pass.
  if [ ${#JAVA[@]} -gt 0 ]; then for _ in 1 2; do java -jar "$JAVA_JAR" --aosp --replace "${JAVA[@]}"; done; fi
  if [ ${#KOTLIN[@]} -gt 0 ]; then java -jar "$KOTLIN_JAR" --kotlinlang-style --quiet "${KOTLIN[@]}"; fi
fi
