#!/bin/bash
# verify-release.sh — quality gate before publishing any Dhopes Music APK.
# Usage: ./verify-release.sh [--install] [old-apk-to-compare]
#   --install : also adb install -r on the connected phone (real-device test)
#   old-apk   : previously published APK for feature-surface diff
#               (default: fetched from the update server)
set -euo pipefail

PROJECT="/home/polymath/music-player"
BUILD_TOOLS=$(ls "$HOME/Android/Sdk/build-tools/" | sort -V | tail -1)
AAPT="$HOME/Android/Sdk/build-tools/$BUILD_TOOLS/aapt2"
APKSIGNER="$HOME/Android/Sdk/build-tools/$BUILD_TOOLS/apksigner"
EXPECTED_SIG="3c6987006c15a722a1281384527ce2f65b5a4f24be745ba939f22d96d1b05bd2"
TUNNEL="https://finisher-coke-oppose.ngrok-free.dev"

INSTALL=no; OLD_APK=""
for a in "$@"; do
  case "$a" in --install) INSTALL=yes ;; *) OLD_APK="$a" ;; esac
done

fail() { echo "FAIL: $*"; exit 1; }

echo "== 1. Correct project tree =="
[ "$(pwd)" = "$PROJECT" ] || { cd "$PROJECT"; }
grep -q "dhopes-music.jks" app/build.gradle.kts || fail "wrong tree or signing config missing"

echo "== 2. Clean build =="
./gradlew assembleDebug -q || fail "build failed"
APK=app/build/outputs/apk/debug/app-debug.apk

echo "== 3. Version bumped above last published =="
LAST_CODE=$(curl -s -m 15 -H "ngrok-skip-browser-warning: true" "$TUNNEL/appversion" | grep -oE '"versionCode":[0-9]+' | grep -oE '[0-9]+')
NEW_CODE=$($AAPT dump badging $APK | grep -oE "versionCode='[0-9]+'" | grep -oE '[0-9]+')
[ -n "$LAST_CODE" ] && [ "$NEW_CODE" -gt "$LAST_CODE" ] || fail "versionCode $NEW_CODE must be > server's $LAST_CODE"
echo "   versionCode $NEW_CODE > $LAST_CODE OK"

echo "== 4. Signature =="
SIG=$($APKSIGNER verify --print-certs $APK | grep -oE "SHA-256 digest: [a-f0-9]+" | grep -oE "[a-f0-9]{64}")
[ "$SIG" = "$EXPECTED_SIG" ] || fail "signed with wrong key ($SIG)"
echo "   release key OK"

echo "== 5. Feature surface diff vs previous release =="
if [ -z "$OLD_APK" ]; then
  OLD_APK=/tmp/opencode/_prev_release.apk
  curl -s -m 60 -H "ngrok-skip-browser-warning: true" -o "$OLD_APK" "$TUNNEL/apk/latest" || fail "cannot fetch previous APK"
fi
TMP=$(mktemp -d)
$AAPT dump resources $APK | grep -oE 'layout/[a-z_0-9]+' | LC_ALL=C sort -u > $TMP/new.txt
$AAPT dump resources "$OLD_APK" | grep -oE 'layout/[a-z_0-9]+' | LC_ALL=C sort -u > $TMP/old.txt
REMOVED=$(comm -23 $TMP/old.txt $TMP/new.txt)
if [ -n "$REMOVED" ]; then
  echo "$REMOVED"
  fail "features/screens present in the old release are MISSING (rule 1)"
fi
echo "   no features removed OK"

echo "== 6. Real device install =="
if [ "$INSTALL" = yes ]; then
  adb install -r $APK || fail "install failed on phone"
  adb shell monkey -p com.polymath.musicplayer -c android.intent.category.LAUNCHER 1 >/dev/null 2>&1
  echo "   installed + launched OK — now manually test AI DJ, search, streaming, downloads, favorites"
else
  echo "   SKIPPED (--install not given) — required before publishing (rule 8)"
fi

echo
echo "ALL CHECKS PASSED. Publish steps (rule 7): copy APK+version.json to"
echo "dhope-server@192.168.0.242:~/music-extractor/apks/, then mirror to /home/polymath/music-render/updates/ and push."
