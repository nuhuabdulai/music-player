#!/usr/bin/env python3
import re

# ==========================================
# 1. Rewrite item_lyrics_line.xml
# ==========================================
layout_file = "/home/polymath/music-player/app/src/main/res/layout/item_lyrics_line.xml"
with open(layout_file, 'w') as f:
    f.write("""<?xml version="1.0" encoding="utf-8"?>
<TextView xmlns:android="http://schemas.android.com/apk/res/android"
    android:id="@+id/lyricsLine"
    android:layout_width="match_parent"
    android:layout_height="wrap_content"
    android:textColor="#555555"
    android:textSize="20sp"
    android:lineSpacingMultiplier="1.6"
    android:gravity="center"
    android:paddingHorizontal="24dp"
    android:paddingVertical="16dp"
    android:fontFamily="sans-serif-light"
    android:letterSpacing="0.02"
    android:includeFontPadding="false" />
""")

# ==========================================
# 2. Rewrite NowPlayingActivity lyrics code
# ==========================================
kt_file = "/home/polymath/music-player/app/src/main/java/com/polymath/musicplayer/NowPlayingActivity.kt"
with open(kt_file, 'r') as f:
    kt = f.read()

# Replace the entire LyricsAdapter
old_adapter = """    inner class LyricsAdapter(
        private val onLineClick: (Int) -> Unit
    ) : RecyclerView.Adapter<LyricsAdapter.VH>() {
        private var lines: List<Pair<Int, String>> = emptyList()
        private var highlightIdx: Int = -1

        inner class VH(view: View) : RecyclerView.ViewHolder(view) {
            val text: TextView = view.findViewById(R.id.lyricsLine)
            init {
                view.setOnClickListener {
                    if (bindingAdapterPosition != RecyclerView.NO_POSITION) {
                        onLineClick(lines[bindingAdapterPosition].first)
                    }
                }
            }
        }

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): VH {
            return VH(LayoutInflater.from(parent.context).inflate(R.layout.item_lyrics_line, parent, false))
        }

        override fun onBindViewHolder(holder: VH, position: Int) {
            val line = lines[position]
            holder.text.text = line.second

            val isHighlight = position == highlightIdx
            val distance = kotlin.math.abs(position - highlightIdx)

            // Consistent font size — no jitter
            holder.text.textSize = 17f

            if (isHighlight) {
                // Current line: bright white, bold, full alpha
                holder.text.setTextColor(0xFFFFFFFF.toInt())
                holder.text.setTypeface(null, Typeface.BOLD)
                holder.text.alpha = 1.0f
            } else if (distance <= 2) {
                // Nearby lines: fade based on distance
                val alpha = when (distance) { 1 -> 0.6f; 2 -> 0.4f; else -> 0.3f }
                val color = when (distance) { 1 -> 0xFFCCCCCC.toInt(); 2 -> 0xFF888888.toInt(); else -> 0xFF666666.toInt() }
                holder.text.setTextColor(color)
                holder.text.setTypeface(null, Typeface.NORMAL)
                holder.text.alpha = alpha
            } else {
                // Far lines: very dim
                holder.text.setTextColor(0xFF555555.toInt())
                holder.text.setTypeface(null, Typeface.NORMAL)
                holder.text.alpha = 0.25f
            }
        }

        override fun getItemCount() = lines.size

        fun update(newLines: List<Pair<Int, String>>, newHighlight: Int) {
            val old = highlightIdx
            lines = newLines
            highlightIdx = newHighlight
            if (newLines.isEmpty()) {
                notifyDataSetChanged()
                return
            }
            if (old != newHighlight) {
                // Only update the lines that changed appearance
                if (old in 0 until lines.size) notifyItemChanged(old)
                if (newHighlight in 0 until lines.size) notifyItemChanged(newHighlight)
                // Also update neighbors whose distance changed
                if (old - 1 in 0 until lines.size && old - 1 != newHighlight) notifyItemChanged(old - 1)
                if (old + 1 in 0 until lines.size && old + 1 != newHighlight) notifyItemChanged(old + 1)
                if (newHighlight - 1 in 0 until lines.size && newHighlight - 1 != old) notifyItemChanged(newHighlight - 1)
                if (newHighlight + 1 in 0 until lines.size && newHighlight + 1 != old) notifyItemChanged(newHighlight + 1)
            }
        }
    }"""

new_adapter = """    inner class LyricsAdapter(
        private val onLineClick: (Int) -> Unit
    ) : RecyclerView.Adapter<LyricsAdapter.VH>() {
        private var lines: List<Pair<Int, String>> = emptyList()
        private var highlightIdx: Int = -1

        inner class VH(view: View) : RecyclerView.ViewHolder(view) {
            val text: TextView = view.findViewById(R.id.lyricsLine)
            init {
                view.setOnClickListener {
                    val pos = bindingAdapterPosition
                    if (pos != RecyclerView.NO_POSITION && pos < lines.size) {
                        onLineClick(lines[pos].first)
                    }
                }
            }
        }

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): VH {
            return VH(LayoutInflater.from(parent.context).inflate(R.layout.item_lyrics_line, parent, false))
        }

        override fun onBindViewHolder(holder: VH, position: Int) {
            val line = lines[position]
            holder.text.text = line.second

            val dist = kotlin.math.abs(position - highlightIdx)

            // Apple Music style: large font, smooth fade
            when {
                dist == 0 -> {
                    // Current line: big, white, bold
                    holder.text.textSize = 22f
                    holder.text.setTextColor(0xFFFFFFFF.toInt())
                    holder.text.setTypeface(null, Typeface.BOLD)
                    holder.text.alpha = 1.0f
                }
                dist == 1 -> {
                    // Adjacent: medium, light gray
                    holder.text.textSize = 20f
                    holder.text.setTextColor(0xFFBBBBBB.toInt())
                    holder.text.setTypeface(null, Typeface.NORMAL)
                    holder.text.alpha = 0.6f
                }
                dist == 2 -> {
                    // 2 away: slightly smaller, dimmer
                    holder.text.textSize = 19f
                    holder.text.setTextColor(0xFF888888.toInt())
                    holder.text.setTypeface(null, Typeface.NORMAL)
                    holder.text.alpha = 0.35f
                }
                dist <= 4 -> {
                    // Far: very dim
                    holder.text.textSize = 18f
                    holder.text.setTextColor(0xFF555555.toInt())
                    holder.text.setTypeface(null, Typeface.NORMAL)
                    holder.text.alpha = 0.2f
                }
                else -> {
                    // Very far: almost invisible
                    holder.text.textSize = 18f
                    holder.text.setTextColor(0xFF333333.toInt())
                    holder.text.setTypeface(null, Typeface.NORMAL)
                    holder.text.alpha = 0.1f
                }
            }
        }

        override fun getItemCount() = lines.size

        fun update(newLines: List<Pair<Int, String>>, newHighlight: Int) {
            val old = highlightIdx
            lines = newLines
            highlightIdx = newHighlight
            if (newLines.isEmpty()) { notifyDataSetChanged(); return }
            if (old != newHighlight) {
                // Smart update: only touch lines whose appearance changed
                val range = minOf(old, newHighlight)..maxOf(old, newHighlight)
                for (i in maxOf(0, range.first - 3)..minOf(lines.size - 1, range.last + 3)) {
                    if (i in 0 until lines.size) notifyItemChanged(i)
                }
            }
        }
    }"""

if old_adapter in kt:
    kt = kt.replace(old_adapter, new_adapter)
    print("Replaced LyricsAdapter")
else:
    print("WARNING: Could not find old LyricsAdapter - trying partial match")
    # Try a more flexible match
    start = kt.find("    inner class LyricsAdapter(")
    end = kt.find("    }", kt.find("override fun getItemCount() = lines.size", start))
    if start >= 0 and end >= 0:
        end = kt.find("\n", end + 1) + 1
        kt = kt[:start] + new_adapter + kt[end:]
        print("Replaced LyricsAdapter via partial match")

# ==========================================
# 3. Fix smoothScrollToCenter
# ==========================================
old_scroll = """    private fun smoothScrollToCenter(position: Int) {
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

new_scroll = """    private fun smoothScrollToCenter(position: Int) {
        val lm = lyricsRecycler.layoutManager as? LinearLayoutManager ?: return
        lyricsRecycler.post {
            val view = lm.findViewByPosition(position) ?: return@post
            val recyclerHeight = lyricsRecycler.height
            val paddingTop = lyricsRecycler.paddingTop
            val paddingBottom = lyricsRecycler.paddingBottom
            val childTop = lm.getDecoratedTop(view)
            val childHeight = lm.getDecoratedMeasuredHeight(view)
            // Center in the content area (between top and bottom padding)
            val visibleHeight = recyclerHeight - paddingTop - paddingBottom
            val offset = childTop - (visibleHeight / 2) + (childHeight / 2)
            lyricsRecycler.smoothScrollBy(0, offset)
        }
    }"""

if old_scroll in kt:
    kt = kt.replace(old_scroll, new_scroll)
    print("Fixed smoothScrollToCenter")

with open(kt_file, 'w') as f:
    f.write(kt)
    print(f"Wrote {len(kt)} bytes to NowPlayingActivity.kt")
