#!/usr/bin/env python3
import re

filepath = "/home/polymath/music-player/app/src/main/java/com/polymath/musicplayer/NowPlayingActivity.kt"
with open(filepath, 'r') as f:
    kt = f.read()

# Fix 1: Old constructor calls
kt = kt.replace("LyricsAdapter(syncedLines, -1)", "LyricsAdapter { timestamp -> seekToTimestamp(timestamp) }")

# Fix 2: Remove residual old code after new adapter
pattern = r"\}\s*\n\s*if \(old != newHighlight\) \{.*?notifyItemChanged\(newHighlight \+ 1\)\s*\}\s*\}\s*\}\s*\}"
match = re.search(pattern, kt, re.DOTALL)
if match:
    kt = kt[:match.start()] + "    }" + kt[match.end():]
    print("Removed residual code")

# Fix 3: Add seekToTimestamp if missing
if "fun seekToTimestamp" not in kt:
    marker = "    private fun smoothScrollToCenter("
    idx = kt.rfind(marker)
    if idx >= 0:
        end = kt.find("\n    private fun ", idx + 10)
        if end < 0:
            end = kt.find("\n    inner class ", idx + 10)
        if end >= 0:
            func = """\n    private fun seekToTimestamp(timestampMs: Int) {
        PlayerState.seekTo(timestampMs)
        highlightCurrentLine(timestampMs)
    }\n\n"""
            kt = kt[:end] + func + kt[end:]
            print("Added seekToTimestamp")

with open(filepath, 'w') as f:
    f.write(kt)
    print(f"Done: {len(kt)} bytes")
