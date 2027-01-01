#!/bin/bash
# Formats the Java code. --check only lists the files that need it; file names limit it to those.
set -euo pipefail

ROOT=$(cd "$(dirname "$0")" && pwd)
JAR="$ROOT/build/dependencies/google-java-format-2.0.0.jar"
if [ -n "${JAVA_HOME:-}" ]; then export PATH="$JAVA_HOME/bin:$PATH"; fi

mkdir -p "$(dirname "$JAR")"
[ -f "$JAR" ] || curl -fsSL \
  https://github.com/google/google-java-format/releases/download/v2.0.0/google-java-format-2.0.0-all-deps.jar -o "$JAR"
echo "c78feb48c549fa7114b7ea11db3b456808f7b371ffe84e6643a44dd2f9588639  $JAR" | shasum -a 256 -c - >/dev/null

CHECK=false
if [ "${1:-}" = --check ]; then CHECK=true; shift; fi
if [ $# -eq 0 ]; then
  cd "$ROOT"
  while IFS= read -r file; do set -- "$@" "$file"; done < <(find src test -name '*.java' | sort)
fi

if "$CHECK"; then
  java -jar "$JAR" --aosp --dry-run --set-exit-if-changed "$@"
else
  # Long strings that get split settle on the second pass.
  java -jar "$JAR" --aosp --replace "$@"
  java -jar "$JAR" --aosp --replace "$@"
fi
