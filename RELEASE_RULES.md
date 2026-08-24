# Dhopes Music — Release Rules (READ BEFORE ANY BUILD)

**Source of truth: `/home/polymath/music-player/`**
This is the ONLY project that ships to phones. `Desktop/DhapesMusic/Android` and any
other copy are stale experiments — NEVER build a release from them.
The always-on server (`dhope-server@192.168.0.242`, serves ngrok + updater) runs
`~/music-extractor/server.js` on port 3847.

## Rules

1. **NEVER delete or skip existing features.** Every release must be a superset of
   the previous one unless the owner explicitly approves removal in writing.
   Friends' phones run these builds — regressions are visible to everyone.
2. **Verify you are in `/home/polymath/music-player`** before touching gradle files.
   Check with `grep versionCode app/build.gradle.kts` — if it doesn't show the
   current release number, STOP, wrong tree.
3. **Always bump `versionCode` by +1** (updater ignores anything <= installed).
   Keep the versionName scheme `1.xx` in step with it.
4. **Sign every build with the release keystore (`dhopes-music.jks`).** The keystore
   binary and its passwords are NO LONGER in git (removed for security). Create
   `keystore.properties` from `keystore.properties.example` on the build machine
   (or set `DHOPES_*` env vars) — same `.jks` file as before, so signatures and the
   pinned `sigSha256` stay valid. Never commit the keystore or passwords again;
   never ship an APK signed with any other key — phones will reject it or demand a
   reinstall that wipes data.
5. **Before publishing, diff feature surface against the installed base APK:**
   ```
   aapt2 dump resources <new>.apk | grep -oE 'layout/[a-z_0-9]+' | sort -u > new.txt
   # (same for old apk) then: comm -23 old.txt new.txt
   ```
   Anything listed = a removed screen/feature → stop and investigate.
6. **Server resolution order (since security-fixes-v50): custom URL → Render →
   ngrok → LAN → (USB reverse last).** The self-hosted ngrok tunnel is a fallback
   only — it depends on one home machine staying online and must not be the primary
   production backend. CAVEAT: YouTube streaming can fail via cloud IPs, so if
   friends report broken playback after this change, flip Render/ngrok back or add
   per-endpoint routing (streaming → ngrok/LAN, metadata → Render). Never reduce
   resolution to localhost-only fallbacks.
7. **Publish checklist (do ALL, in order):**
   - [ ] `adb install -r` succeeds on a real phone (signature + versionCode check)
   - [ ] App launches; test AI DJ chat, search, streaming, downloads, favorites
   - [ ] Copy APK to `dhope-server@192.168.0.242:~/music-extractor/apks/DhopesMusic-vNN.apk`
   - [ ] Update `version.json` there (versionCode, fileName, changelog,
         sigSha256 = `3c6987006c15a722a1281384527ce2f65b5a4f24be745ba939f22d96d1b05bd2`)
   - [ ] Verify: `curl -H "ngrok-skip-browser-warning: true" \
         https://finisher-coke-oppose.ngrok-free.dev/appversion`
   - [ ] Mirror APK + version.json into `/home/polymath/music-render/updates/`,
         commit as `release vNN (x.yy)`, push (Render redeploys)
8. **Never edit `version.json` on the server to advertise an APK that isn't in the
   same folder**, and never advertise a build you haven't installed on a real phone first.
