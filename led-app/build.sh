#!/usr/bin/env bash
# Builds the Room Screen LED app without Gradle: aapt2 -> javac -> d8 -> zipalign -> apksigner.
# Output: build/room-screen-led.apk
set -euo pipefail

HERE="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
SDK="${ANDROID_SDK:-$HOME/Android/Sdk}"
BT="$SDK/build-tools/${BUILD_TOOLS:-34.0.0}"
ANDROID_JAR="$SDK/platforms/${PLATFORM:-android-34}/android.jar"
JAVAC="${JAVAC:-/usr/lib/jvm/java-8-openjdk/bin/javac}"
KEYSTORE="${KEYSTORE:-$HOME/.android/debug.keystore}"
MIN_SDK=26
TARGET_SDK=26

OUT="$HERE/build"
rm -rf "$OUT"
mkdir -p "$OUT/res" "$OUT/gen" "$OUT/classes" "$OUT/dex"

echo "[build] compile resources"
"$BT/aapt2" compile --dir "$HERE/res" -o "$OUT/res/res.zip"

echo "[build] link resources and manifest"
"$BT/aapt2" link -I "$ANDROID_JAR" \
    --manifest "$HERE/AndroidManifest.xml" \
    --min-sdk-version "$MIN_SDK" --target-sdk-version "$TARGET_SDK" \
    --java "$OUT/gen" \
    -o "$OUT/unsigned.apk" "$OUT/res/res.zip"

echo "[build] compile java"
mapfile -t SOURCES < <(find "$HERE/src" "$OUT/gen" -name '*.java')
"$JAVAC" -nowarn -source 8 -target 8 -encoding UTF-8 \
    -bootclasspath "$ANDROID_JAR" -d "$OUT/classes" "${SOURCES[@]}"

echo "[build] dex"
mapfile -t CLASSES < <(find "$OUT/classes" -name '*.class')
"$BT/d8" --release --min-api "$MIN_SDK" --lib "$ANDROID_JAR" \
    --output "$OUT/dex" "${CLASSES[@]}"

echo "[build] package"
(cd "$OUT/dex" && "$BT/aapt" add "$OUT/unsigned.apk" classes.dex >/dev/null)
"$BT/zipalign" -f -p 4 "$OUT/unsigned.apk" "$OUT/aligned.apk"
"$BT/apksigner" sign --ks "$KEYSTORE" --ks-pass pass:android --key-pass pass:android \
    --out "$OUT/room-screen-led.apk" "$OUT/aligned.apk"
"$BT/apksigner" verify "$OUT/room-screen-led.apk"
echo "[build] done: $OUT/room-screen-led.apk ($(stat -c %s "$OUT/room-screen-led.apk") bytes)"
