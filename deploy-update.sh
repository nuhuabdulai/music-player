#!/usr/bin/env bash
# Deploys a new app release to the update server (dhope-server@192.168.0.242).
# Usage: ./deploy-update.sh "changelog text" [--install]
#   --install also installs the new build on the connected phone via adb.
set -euo pipefail

SERVER=dhope-server@192.168.0.242
REMOTE_DIR=music-extractor/apks
CHANGELOG="${1:-}"
INSTALL_ON_PHONE=false
[[ "${2:-}" == "--install" ]] && INSTALL_ON_PHONE=true

cd "$(dirname "$0")"

CODE=$(grep -oP 'versionCode = \K[0-9]+' app/build.gradle.kts)
NAME=$(grep -oP 'versionName = "\K[^"]+' app/build.gradle.kts)

# Build first so we can fingerprint THIS apk's signature for the manifest
echo "==> Building v$CODE ($NAME)"
./gradlew assembleDebug -q
APK=app/build/outputs/apk/debug/app-debug.apk
BT_DIR=$(ls -d "$HOME/Android/Sdk/build-tools/"*/ 2>/dev/null | sort | tail -1)
SIG_SHA256=$("$BT_DIR/apksigner" verify --print-certs "$APK" 2>/dev/null \
    | grep -m1 "SHA-256 digest" | sed 's/.*digest: //; s/://g' | tr '[:upper:]' '[:lower:]')


echo "==> Uploading to $SERVER"
ssh "$SERVER" "mkdir -p ~/$REMOTE_DIR"
scp -q "$APK" "$SERVER:$REMOTE_DIR/DhopesMusic-v$CODE.apk"

ssh "$SERVER" "printf '{\n  \"versionCode\": %s,\n  \"versionName\": \"%s\",\n  \"fileName\": \"DhopesMusic-v%s.apk\",\n  \"changelog\": \"%s\",\n  \"force\": false,\n  \"sigSha256\": \"$SIG_SHA256\",\n  \"updatedAt\": \"%s\"\n}\n' '$CODE' '$NAME' '$CODE' \"$CHANGELOG\" \"$(date -u +%Y-%m-%dT%H:%M:%SZ)\" > ~/$REMOTE_DIR/version.json && cat ~/$REMOTE_DIR/version.json"

echo "==> Verifying public endpoint"
sleep 1
curl -s "http://192.168.0.242:3847/appversion" | head -c 300; echo

echo "==> Publishing to Render (always-on cloud fallback)"
RENDER_DIR="$HOME/music-render"
mkdir -p "$RENDER_DIR/updates"
# keep only the current APK so the image doesn't grow across releases
rm -f "$RENDER_DIR/updates"/*.apk
cp "$APK" "$RENDER_DIR/updates/DhopesMusic-v$CODE.apk"
cat > "$RENDER_DIR/updates/version.json" << EOF
{
  "versionCode": $CODE,
  "versionName": "$NAME",
  "fileName": "DhopesMusic-v$CODE.apk",
  "changelog": "$CHANGELOG",
  "force": false,
  "sigSha256": "$SIG_SHA256",
  "updatedAt": "$(date -u +%Y-%m-%dT%H:%M:%SZ)"
}
EOF
cd "$RENDER_DIR"
git add updates/
if git commit -qm "release v$CODE ($NAME)" 2>/dev/null; then
    git push -q origin main && echo "    pushed; Render auto-deploys in a few minutes"
else
    echo "    nothing to commit (already published)"
fi
cd - >/dev/null

if $INSTALL_ON_PHONE; then
    echo "==> Installing on phone"
    adb install -r "$APK"
fi

echo "==> Refreshing public Drive link"
ssh "$SERVER" "cd ~/music-extractor && set -a && source .env && set +a && node upload-apk-drive.js" || echo "   (Drive refresh failed — run manually)"

echo "==> Done: v$CODE ($NAME) is live. Users get it within ~6h or on next cold start."
