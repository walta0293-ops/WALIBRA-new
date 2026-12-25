#!/usr/bin/env bash
# Build WALIBRA local APK without Gradle: aapt2 + javac + d8 + apksigner.
# Requires: JDK 17 (javac, keytool), python3 (asset verification,
# stdlib only) and Android SDK with platforms;android-34 and
# build-tools;34.0.0.
# Usage: ANDROID_HOME=/path/to/sdk ./build.sh
#
# Assets: the FULL offline pack (39 licensed fonts, 40 backgrounds,
# 12 effects, 45 sounds, 20 examples, 112 bundled-manifest assets) is
# verified by tools/verify_assets.py before packaging and inside the
# finished APK. Missing assets fail the build loudly; there is no
# silently incomplete WALIBRA-local.apk. The explicit escape hatch
# WALIBRA_ALLOW_INCOMPLETE_ASSETS=1 builds build/WALIBRA-incomplete.apk
# instead (generated assets only, loud banner) for code checks.
#
# Signing (fixed identity, no secrets in the repo):
# - Release/fixed key: set WALIBRA_KEYSTORE=/path/to/keystore,
#   WALIBRA_KEY_ALIAS=..., WALIBRA_KEYSTORE_PASSWORD=... and optionally
#   WALIBRA_KEY_PASSWORD=... (defaults to the store password). Passwords
#   are passed to apksigner via env: references, never on the command
#   line and never printed. In CI these come from repository secrets
#   (see .github/workflows/build-apk.yml); never commit a release
#   keystore or its passwords.
# - WALIBRA_REQUIRE_FIXED_SIGNING=1 (set in CI): fail if no
#   WALIBRA_KEYSTORE is provided, instead of minting a fresh debug key
#   whose signature would change every run and break upgrades.
# - Local default: build/debug.keystore is created once and REUSED on
#   every later build, so the debug signature is stable on this
#   machine. Back that file up: losing it means the next build has a
#   different signature and Android will refuse to upgrade the
#   installed app (uninstall/reinstall instead). Debug signing is for
#   direct installation on the owner's phones only, NOT a store
#   release. The certificate SHA-256 is printed after every build.
set -euo pipefail
cd "$(dirname "$0")"

: "${ANDROID_HOME:?Set ANDROID_HOME to your Android SDK directory}"
BT="$ANDROID_HOME/build-tools/34.0.0"
ANDROID_JAR="$ANDROID_HOME/platforms/android-34/android.jar"
OUT=build
mkdir -p "$OUT"

# Remove previous outputs first: a failed build must not leave a stale
# APK behind that could be mistaken for this build's result.
rm -f "$OUT/WALIBRA-local.apk" "$OUT/WALIBRA-local.apk.idsig" \
  "$OUT/WALIBRA-incomplete.apk" "$OUT/WALIBRA-incomplete.apk.idsig" \
  "$OUT/base.apk" "$OUT/walibra-unsigned.apk" "$OUT/walibra-aligned.apk"

echo "== verify assets =="
command -v python3 >/dev/null 2>&1 || {
  echo "ERROR: python3 is required for tools/verify_assets.py" >&2; exit 1; }
APK_OUT="$OUT/WALIBRA-local.apk"
if [ "${WALIBRA_ALLOW_INCOMPLETE_ASSETS:-0}" = "1" ]; then
  echo "================================================================"
  echo "WARNING INCOMPLETE BUILD: WALIBRA_ALLOW_INCOMPLETE_ASSETS=1;"
  echo "the 39-font pack is NOT verified and the output is named"
  echo "WALIBRA-incomplete.apk. Do not ship it as the full app."
  echo "================================================================"
  python3 tools/verify_assets.py --generated-only
  APK_OUT="$OUT/WALIBRA-incomplete.apk"
else
  python3 tools/verify_assets.py
fi

# Fail fast on signing misconfiguration, before compiling anything.
if [ -n "${WALIBRA_KEYSTORE:-}" ]; then
  [ -f "$WALIBRA_KEYSTORE" ] || {
    echo "ERROR: WALIBRA_KEYSTORE file not found: $WALIBRA_KEYSTORE" >&2; exit 1; }
  : "${WALIBRA_KEY_ALIAS:?Set WALIBRA_KEY_ALIAS for WALIBRA_KEYSTORE}"
  : "${WALIBRA_KEYSTORE_PASSWORD:?Set WALIBRA_KEYSTORE_PASSWORD (env/secret, never commit it)}"
elif [ "${WALIBRA_REQUIRE_FIXED_SIGNING:-0}" = "1" ]; then
  echo "ERROR: WALIBRA_REQUIRE_FIXED_SIGNING=1 but WALIBRA_KEYSTORE is not set." >&2
  echo "Refusing to mint a fresh debug key (signature would change every" >&2
  echo "run and break upgrades). Provide the fixed keystore via" >&2
  echo "WALIBRA_KEYSTORE/WALIBRA_KEY_ALIAS/WALIBRA_KEYSTORE_PASSWORD" >&2
  echo "(CI: repository secrets WALIBRA_KEYSTORE_BASE64 etc.)." >&2
  exit 1
fi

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
find app/src/main/java "$OUT/gen" -name '*.java' | LC_ALL=C sort > "$OUT/sources.txt"
javac -encoding UTF-8 -source 17 -target 17 -cp "$ANDROID_JAR" \
  -d "$OUT/classes" @"$OUT/sources.txt"

echo "== dex =="
mapfile -t CLASS_FILES < <(find "$OUT/classes" -name '*.class' | LC_ALL=C sort)
"$BT/d8" --lib "$ANDROID_JAR" --min-api 26 --output "$OUT/dex" "${CLASS_FILES[@]}"

echo "== package =="
cp "$OUT/base.apk" "$OUT/walibra-unsigned.apk"
# Fixed timestamp + no extra zip fields for the dex entry, so this step
# does not inject build-time variance (full byte-for-byte APK
# reproducibility also depends on aapt2/d8 versions and is not claimed).
touch -d "@${SOURCE_DATE_EPOCH:-1704067200}" "$OUT/dex/classes.dex" 2>/dev/null || true
(cd "$OUT/dex" && zip -q -X -D ../walibra-unsigned.apk classes.dex)
"$BT/zipalign" -f 4 "$OUT/walibra-unsigned.apk" "$OUT/walibra-aligned.apk"

echo "== sign =="
if [ -n "${WALIBRA_KEYSTORE:-}" ]; then
  [ -f "$WALIBRA_KEYSTORE" ] || {
    echo "ERROR: WALIBRA_KEYSTORE file not found: $WALIBRA_KEYSTORE" >&2; exit 1; }
  : "${WALIBRA_KEY_ALIAS:?Set WALIBRA_KEY_ALIAS for WALIBRA_KEYSTORE}"
  : "${WALIBRA_KEYSTORE_PASSWORD:?Set WALIBRA_KEYSTORE_PASSWORD (env/secret, never commit it)}"
  export WALIBRA_KEY_PASSWORD="${WALIBRA_KEY_PASSWORD:-$WALIBRA_KEYSTORE_PASSWORD}"
  echo "signing with fixed keystore from WALIBRA_KEYSTORE (alias: $WALIBRA_KEY_ALIAS)"
  "$BT/apksigner" sign --ks "$WALIBRA_KEYSTORE" \
    --ks-key-alias "$WALIBRA_KEY_ALIAS" \
    --ks-pass env:WALIBRA_KEYSTORE_PASSWORD \
    --key-pass env:WALIBRA_KEY_PASSWORD \
    --out "$APK_OUT" "$OUT/walibra-aligned.apk"
elif [ "${WALIBRA_REQUIRE_FIXED_SIGNING:-0}" = "1" ]; then
  echo "ERROR: WALIBRA_REQUIRE_FIXED_SIGNING=1 but WALIBRA_KEYSTORE is not set." >&2
  echo "Refusing to mint a fresh debug key (signature would change every" >&2
  echo "run and break upgrades). Provide the fixed keystore via" >&2
  echo "WALIBRA_KEYSTORE/WALIBRA_KEY_ALIAS/WALIBRA_KEYSTORE_PASSWORD" >&2
  echo "(CI: repository secrets WALIBRA_KEYSTORE_BASE64 etc.)." >&2
  exit 1
else
  if [ ! -f "$OUT/debug.keystore" ]; then
    echo "WARNING: creating a NEW local debug keystore at $OUT/debug.keystore."
    echo "Its signature is this machine's debug identity from now on;"
    echo "back the file up -- losing it breaks upgrades of installed builds."
    keytool -genkeypair -keystore "$OUT/debug.keystore" -storepass android \
      -keypass android -alias walibra-debug -keyalg RSA -keysize 2048 \
      -validity 10000 -dname "CN=WALIBRA Local Debug,O=WALIBRA,C=YE" >/dev/null 2>&1
  fi
  echo "signing with local DEBUG keystore $OUT/debug.keystore (not a store release)"
  "$BT/apksigner" sign --ks "$OUT/debug.keystore" --ks-pass pass:android \
    --key-pass pass:android --out "$APK_OUT" "$OUT/walibra-aligned.apk"
fi
"$BT/apksigner" verify --print-certs "$APK_OUT" | grep -E "Signer #1 certificate (DN|SHA-256)" || \
  "$BT/apksigner" verify "$APK_OUT"

if [ "${WALIBRA_ALLOW_INCOMPLETE_ASSETS:-0}" != "1" ]; then
  echo "== verify packaged assets =="
  python3 tools/verify_assets.py --apk "$APK_OUT"
fi
echo "APK: $APK_OUT"
ls -l "$APK_OUT"
sha256sum "$APK_OUT" || shasum -a 256 "$APK_OUT"
