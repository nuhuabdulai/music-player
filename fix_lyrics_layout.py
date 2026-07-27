#!/usr/bin/env python3
# Fix lyrics layout and scroll positioning

# Fix 1: activity_now_playing.xml - better lyrics recycler placement
import re

layout_file = "/home/polymath/music-player/app/src/main/res/layout/activity_now_playing.xml"
with open(layout_file, 'r') as f:
    layout = f.read()

# Replace the lyrics recycler with better padding
old_lyrics = """        <androidx.recyclerview.widget.RecyclerView
            android:id="@+id/npLyricsRecycler"
            android:layout_width="match_parent"
            android:layout_height="match_parent"
            android:visibility="gone"
            android:clipToPadding="false"
            android:paddingTop="100dp"
            android:paddingBottom="100dp"
            android:paddingHorizontal="16dp"
            android:overScrollMode="never"
            android:scrollbars="none" />"""

new_lyrics = """        <androidx.recyclerview.widget.RecyclerView
            android:id="@+id/npLyricsRecycler"
            android:layout_width="match_parent"
            android:layout_height="match_parent"
            android:visibility="gone"
            android:clipToPadding="false"
            android:paddingTop="60dp"
            android:paddingBottom="60dp"
            android:paddingHorizontal="20dp"
            android:overScrollMode="never"
            android:scrollbars="none" />"""

layout = layout.replace(old_lyrics, new_lyrics)

with open(layout_file, 'w') as f:
    f.write(layout)

# Fix 2: NowPlayingActivity.kt - fix smoothScrollToCenter
kt_file = "/home/polymath/music-player/app/src/main/java/com/polymath/musicplayer/NowPlayingActivity.kt"
with open(kt_file, 'r') as f:
    kt = f.read()

old_scroll = """    private fun smoothScrollToCenter(position: Int) {
        val lm = lyricsRecycler.layoutManager as? LinearLayoutManager ?: return
        lyricsRecycler.post {
            val view = lm.findViewByPosition(position) ?: return@post
            val recyclerHeight = lyricsRecycler.height
            val childTop = lm.getDecoratedTop(view)
            val childHeight = lm.getDecoratedMeasuredHeight(view)
            val targetScroll = childTop - (recyclerHeight / 2) + (childHeight / 2)
            lyricsRecycler.smoothScrollBy(0, targetScroll)
        }
    }"""

new_scroll = """    private fun smoothScrollToCenter(position: Int) {
        val lm = lyricsRecycler.layoutManager as? LinearLayoutManager ?: return
        lyricsRecycler.post {
            val view = lm.findViewByPosition(position) ?: return@post
            val recyclerHeight = lyricsRecycler.height
            val paddingTop = lyricsRecycler.paddingTop
            val childTop = lm.getDecoratedTop(view)
            val childHeight = lm.getDecoratedMeasuredHeight(view)
            // Center in the visible area (after padding)
            val visibleHeight = recyclerHeight - paddingTop - lyricsRecycler.paddingBottom
            val targetScroll = childTop - (visibleHeight / 2) + (childHeight / 2)
            lyricsRecycler.smoothScrollBy(0, targetScroll)
        }
    }"""

kt = kt.replace(old_scroll, new_scroll)

with open(kt_file, 'w') as f:
    f.write(kt)

print("Lyrics layout fixed!")
