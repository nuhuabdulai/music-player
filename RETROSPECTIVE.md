# Dhopes Music & Workspace Projects — Engineering Retrospective
Date: 2026-08-24 · Scope: music app release incident + recurring workspace patterns

## Incident timeline (2026-08-24)

| # | What happened | Impact |
|---|---|---|
| 1 | Backend on port 3847 was down; ngrok tunnel state unknown | App showed "couldn't reach server / AI DJ" for all users |
| 2 | Fix built and published as v49 from **stale tree** (`Desktop/DhapesMusic/Android`) | AI DJ chat UI (bubbles/actions/track cards) vanished from the release |
| 3 | v49 signed with the wrong key (debug keystore) | Any phone taking that update would fail install / demand reinstall |
| 4 | Update manifest (version.json) advertised v49 before it was ever installed on a real device | Broken update was one `force:true` away from reaching friends' phones |
| 5 | Quick LAN port scan with 0.5s timeouts missed the real server at 192.168.0.242 | Wrong conclusion "server not on network", wasted debugging time |
| 6 | Build attempt failed repeatedly: broken XML layouts, half-finished `result/` package committed to repo | ~1h lost fixing pre-existing compile errors |

## Root causes

1. **Multiple divergent copies of the same project** (`music-player`, `Desktop/DhapesMusic`,
   `killer flder/MusicApp`, Trae worktrees) with no canonical marker.
   → Anyone (human or agent) can pick the wrong one. *Direct cause of incident #2.*
2. **No single source of truth in version control** — releases were loose APK files copied
   between machines; code changes lived as uncommitted diffs across trees.
3. **No pre-release quality gate** — nothing verified signature, version bump, or feature
   parity before publishing. Incidents #3/#4 passed through unobstructed.
4. **No runtime monitoring** — the always-on server had no watchdog/cron for its own
   process; outages were only discovered by users (#1).
5. **Unverified negatives** (#5): a single failed probe treated as proof of absence.
6. **Broken code committed without a build check** (#6): no "must compile" rule.

## Improvements implemented today

- **Canonical repos on the always-on server** `dhope-server@192.168.0.242:~/src/`
  - `dhopes-music-app.git` ← `/home/polymath/music-player` (tagged v1.32)
  - `dhopes-music-server.git` ← `/home/polymath/music-extractor` (secrets gitignored)
  - Stale tree marked with `Desktop/DhapesMusic/DEPRECATED_DO_NOT_BUILD.md`
- **`RELEASE_RULES.md`** in the app repo: never remove features, bump versionCode,
  correct keystore only, feature-diff gate, publish checklist.
- **`verify-release.sh`** — executable gate enforcing rules mechanically:
  tree check → clean build → versionCode > server's → signature match →
  layout/feature diff vs previous APK → optional real-device install.
- **Server watchdog**: `~/music-extractor/watchdog.sh` via cron every 2 min;
  restarts node if 3847 stops listening; logs restarts to `/tmp/extractor-watchdog.log`.
- **AGENTS.md updated** so any future session starts from the right places.

## Standing process rules (apply to ALL projects in this workspace)

1. One project = one canonical location, mirrored to `192.168.0.242:~/src/`.
   Archive dead copies under an `_archive/` folder with a DEPRECATED marker instead
   of leaving them alongside live ones.
2. Never publish anything not first installed and smoke-tested on a real device.
3. Verify failures twice (different tool/path) before believing a negative result.
4. Commit must compile: run the build/lint before every commit, no exceptions.
5. Every long-running service gets a watchdog + log file; silence is not health.
6. Secrets (.env, tokens, cookies) are gitignored everywhere; the signing keystore is
   backed up ONLY on the private server, referenced by absolute path.
7. When touching shared infrastructure (tunnels, servers, DNS), first write down who
   runs what where — then act. (This alone would have saved most of today.)
