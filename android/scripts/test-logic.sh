#!/usr/bin/env bash
# Run platform-independent JVM tests for RestWindows, RoundMeta, PlanLock and GuardPolicy.
# Requirements: JDK 17+ and an org.json jar (e.g. json-20240303.jar).
# Usage: JAVA_HOME=/path/to/jdk17 JSON_JAR=/path/to/json-20240303.jar bash scripts/test-logic.sh
set -euo pipefail

ROOT="$(cd "$(dirname "$0")/.." && pwd)"
if [ -n "${JAVA_HOME:-}" ]; then
  JAVAC="$JAVA_HOME/bin/javac"
  JAVA_BIN="$JAVA_HOME/bin/java"
else
  JAVAC="$(command -v javac)"
  JAVA_BIN="$(command -v java)"
fi
if [ -z "${JSON_JAR:-}" ] || [ ! -f "$JSON_JAR" ]; then
  echo "Set JSON_JAR to an org.json jar (for example json-20240303.jar)" >&2
  exit 1
fi
OUT="$ROOT/build/jvm-test/classes"
mkdir -p "$OUT"
"$JAVAC" -encoding UTF-8 -cp "$JSON_JAR" -d "$OUT" \
  "$ROOT/app/src/com/sun/reflection60/RestWindows.java" \
  "$ROOT/app/src/com/sun/reflection60/RoundMeta.java" \
  "$ROOT/app/src/com/sun/reflection60/PlanLock.java" \
  "$ROOT/app/src/com/sun/reflection60/GuardPolicy.java" \
  "$ROOT/tests/com/sun/reflection60/LogicTests.java"
CP_OUT="$OUT"
case "$(uname -s)" in
  MINGW*|MSYS*|CYGWIN*)
    SEP=";"
    if command -v cygpath >/dev/null 2>&1; then CP_OUT="$(cygpath -m "$OUT")"; fi
    ;;
  *) SEP=":" ;;
esac
"$JAVA_BIN" -cp "$CP_OUT$SEP$JSON_JAR" com.sun.reflection60.LogicTests
