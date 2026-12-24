#!/usr/bin/env bash
# Build WALIBRA local APK without Gradle: aapt2 + javac + d8 + apksigner.
# Requires: JDK 17 (javac, keytool) and Android SDK with
#   platforms;android-34  and  build-tools;34.0.0
# Usage: ANDROID_HOME=/path/to/sdk ./build.sh
set -euo pipefail
cd "$(dirname "$0")"

: "${ANDROID_HOME:?Set ANDROID_HOME to your Android SDK directory}"
BT="$ANDROID_HOME/build-tools/34.0.0"
ANDROID_JAR="$ANDROID_HOME/platforms/android-34/android.jar"
OUT=build
# Clean generated outputs so deleted/renamed classes cannot leak into dex.
rm -rf "$OUT/gen" "$OUT/classes" "$OUT/dex" "$OUT/res.zip" "$OUT/base.apk" \
  "$OUT/walibra-unsigned.apk" "$OUT/walibra-aligned.apk"
mkdir -p "$OUT/gen" "$OUT/classes" "$OUT/dex"

echo "== compile resources =="
"$BT/aapt2" compile --dir app/src/main/res -o "$OUT/res.zip"
"$BT/aapt2" link -o "$OUT/base.apk" -I "$ANDROID_JAR" \
  --manifest app/src/main/AndroidManifest.xml -A app/src/main/assets \
  --java "$OUT/gen" --min-sdk-version 26 --target-sdk-version 34 \
  "$OUT/res.zip"

echo "== compile java =="
find app/src/main/java "$OUT/gen" -name '*.java' > "$OUT/sources.txt"
javac -encoding UTF-8 -source 17 -target 17 -cp "$ANDROID_JAR" \
  -d "$OUT/classes" @"$OUT/sources.txt"

echo "== dex =="
mapfile -t CLASS_FILES < <(find "$OUT/classes" -name '*.class')
"$BT/d8" --lib "$ANDROID_JAR" --min-api 26 --output "$OUT/dex" "${CLASS_FILES[@]}"

echo "== package =="
cp "$OUT/base.apk" "$OUT/walibra-unsigned.apk"
(cd "$OUT/dex" && zip -q ../walibra-unsigned.apk classes.dex)
"$BT/zipalign" -f 4 "$OUT/walibra-unsigned.apk" "$OUT/walibra-aligned.apk"

if [ ! -f "$OUT/debug.keystore" ]; then
  keytool -genkeypair -keystore "$OUT/debug.keystore" -storepass android \
    -keypass android -alias walibra-debug -keyalg RSA -keysize 2048 \
    -validity 10000 -dname "CN=WALIBRA Local Debug,O=WALIBRA,C=YE" >/dev/null 2>&1
fi
"$BT/apksigner" sign --ks "$OUT/debug.keystore" --ks-pass pass:android \
  --key-pass pass:android --out "$OUT/WALIBRA-local.apk" "$OUT/walibra-aligned.apk"
"$BT/apksigner" verify "$OUT/WALIBRA-local.apk"
echo "APK: $OUT/WALIBRA-local.apk"
ls -l "$OUT/WALIBRA-local.apk"
sha256sum "$OUT/WALIBRA-local.apk" || shasum -a 256 "$OUT/WALIBRA-local.apk"
