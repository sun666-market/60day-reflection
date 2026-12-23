#!/usr/bin/env bash
# Build the standalone APK without Gradle: aapt2 + javac + d8 + zipalign + apksigner.
# Requirements: JDK 17+, Android SDK platform 34 and build-tools 34.0.0.
# Env overrides: ANDROID_SDK_ROOT, JAVA_HOME, REFLECTION_KEYSTORE, KEYSTORE_PASS, KEY_ALIAS, KEY_PASS
set -euo pipefail

ROOT="$(cd "$(dirname "$0")/.." && pwd)"
SDK="${ANDROID_SDK_ROOT:-${ANDROID_HOME:-$HOME/Android/Sdk}}"
BT="$SDK/build-tools/34.0.0"
PLATFORM="$SDK/platforms/android-34/android.jar"
if [ -n "${JAVA_HOME:-}" ]; then
  JDK="$JAVA_HOME"
  if command -v cygpath >/dev/null 2>&1; then
    export JAVA_HOME="$(cygpath -w "$JDK")"
  fi
  export PATH="$JDK/bin:$PATH"
fi
if [ -z "${JDK:-}" ]; then
  JAVAC_PATH="$(command -v javac || true)"
  if [ -z "$JAVAC_PATH" ]; then echo "JDK 17+ not found; set JAVA_HOME" >&2; exit 1; fi
  JDK="$(cd "$(dirname "$JAVAC_PATH")/.." && pwd)"
fi
OUT="$ROOT/build"
DIST="$ROOT/dist"

if [ ! -f "$PLATFORM" ]; then echo "Missing android.jar: $PLATFORM" >&2; exit 1; fi

EXE=""
case "$(uname -s)" in
  MINGW*|MSYS*|CYGWIN*) EXE=".exe" ;;
esac
JAVAC="$JDK/bin/javac$EXE"
JAVA_BIN="$JDK/bin/java$EXE"
JAR="$JDK/bin/jar$EXE"
KEYTOOL="$JDK/bin/keytool$EXE"
pick_tool() {
  local base="$1"
  for cand in "$BT/$base.bat" "$BT/$base$EXE" "$BT/$base"; do
    if [ -f "$cand" ]; then echo "$cand"; return 0; fi
  done
  echo "$BT/$base"
}
AAPT2="$(pick_tool aapt2)"
D8="$(pick_tool d8)"
ZIPALIGN="$(pick_tool zipalign)"
APKSIGNER="$(pick_tool apksigner)"

rm -rf "$OUT"
mkdir -p "$OUT/res" "$OUT/gen" "$OUT/classes" "$OUT/dex" "$DIST"

echo "==> aapt2 compile"
"$AAPT2" compile --dir "$ROOT/app/res" -o "$OUT/res.zip"

echo "==> aapt2 link"
"$AAPT2" link \
  -o "$OUT/base.apk" \
  -I "$PLATFORM" \
  --manifest "$ROOT/app/AndroidManifest.xml" \
  -R "$OUT/res.zip" \
  --java "$OUT/gen" \
  --min-sdk-version 26 \
  --target-sdk-version 34 \
  --version-code 1 \
  --version-name "1.0" \
  --auto-add-overlay

echo "==> javac"
SOURCES=()
while IFS= read -r f; do SOURCES+=("$f"); done < <(find "$ROOT/app/src" "$OUT/gen" -name '*.java' | sort)
"$JAVAC" -encoding UTF-8 -source 8 -target 8 -Xlint:-options \
  -classpath "$PLATFORM" -d "$OUT/classes" "${SOURCES[@]}"

echo "==> d8"
CLASSES=()
while IFS= read -r f; do CLASSES+=("$f"); done < <(find "$OUT/classes" -name '*.class' | sort)
"$D8" --release --lib "$PLATFORM" --min-api 26 --output "$OUT/dex" "${CLASSES[@]}"

echo "==> package"
mkdir -p "$OUT/assets/assets/web"
cp "$ROOT/app/assets/web/index.html" "$OUT/assets/assets/web/index.html"
cp "$OUT/base.apk" "$OUT/unaligned.apk"
# Add dex + asset via jar so zip entry names always use forward slashes on Windows.
"$JAR" uf "$OUT/unaligned.apk" -C "$OUT/dex" classes.dex -C "$OUT/assets" assets/web/index.html
"$ZIPALIGN" -f -p 4 "$OUT/unaligned.apk" "$OUT/aligned.apk"

KS="${REFLECTION_KEYSTORE:-$HOME/.android/debug.keystore}"
if [ ! -f "$KS" ]; then
  echo "==> generate local signing key: $KS"
  mkdir -p "$(dirname "$KS")"
  "$KEYTOOL" -genkeypair -keystore "$KS" -storepass android -alias androiddebugkey \
    -keypass android -dname "CN=Android Debug,O=Android,C=US" -keyalg RSA -keysize 2048 -validity 36500 >/dev/null
fi
KPASS="${KEYSTORE_PASS:-android}"
ALIAS="${KEY_ALIAS:-androiddebugkey}"
KPASS2="${KEY_PASS:-android}"

OUT_APK="$DIST/reflection60-v1.0.apk"
echo "==> apksigner"
"$APKSIGNER" sign --ks "$KS" --ks-pass "pass:$KPASS" --ks-key-alias "$ALIAS" --key-pass "pass:$KPASS2" \
  --out "$OUT_APK" "$OUT/aligned.apk"
"$APKSIGNER" verify --verbose "$OUT_APK"

echo "==> built: $OUT_APK"
ls -lh "$OUT_APK"
sha256sum "$OUT_APK" || true
