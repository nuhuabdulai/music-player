import re

filepath = "/home/polymath/music-player/app/src/main/java/com/polymath/musicplayer/NowPlayingActivity.kt"
with open(filepath, 'r') as f:
    content = f.read()

old_bind = """        override fun onBindViewHolder(holder: VH, position: Int) {
            val line = lines[position]
            holder.text.text = line.second

            val distance = kotlin.math.abs(position - highlightIdx)
            when {
                position == highlightIdx -> {
                    holder.text.setTextColor(0xFFFFFFFF.toInt())
                    holder.text.setTypeface(null, Typeface.BOLD)
                    holder.text.alpha = 1.0f
                    holder.text.scaleX = 1.05f
                    holder.text.scaleY = 1.05f
                    holder.text.textSize = 18f
                }
                distance == 1 -> {
                    holder.text.setTextColor(0xFFAAAAAA.toInt())
                    holder.text.setTypeface(null, Typeface.NORMAL)
                    holder.text.alpha = 0.65f
                    holder.text.scaleX = 1.0f
                    holder.text.scaleY = 1.0f
                    holder.text.textSize = 16f
                }
                distance == 2 -> {
                    holder.text.setTextColor(0xFF777777.toInt())
                    holder.text.setTypeface(null, Typeface.NORMAL)
                    holder.text.alpha = 0.45f
                    holder.text.scaleX = 1.0f
                    holder.text.scaleY = 1.0f
                    holder.text.textSize = 15f
                }
                else -> {
                    holder.text.setTextColor(0xFF555555.toInt())
                    holder.text.setTypeface(null, Typeface.NORMAL)
                    holder.text.alpha = 0.35f
                    holder.text.scaleX = 1.0f
                    holder.text.scaleY = 1.0f
                    holder.text.textSize = 14f
                }
            }
        }"""

new_bind = """        override fun onBindViewHolder(holder: VH, position: Int) {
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
        }"""

content = content.replace(old_bind, new_bind)

# Also fix the highlightCurrentLine to not call notifyItemChanged for every frame
# Instead use a smarter update that only notifies relevant items
old_update = """        fun update(newLines: List<Pair<Int, String>>, newHighlight: Int) {
            val old = highlightIdx
            lines = newLines
            highlightIdx = newHighlight
            if (newLines.isEmpty()) {
                notifyDataSetChanged()
                return
            }
            if (old != newHighlight) {
                if (old in 0 until lines.size) notifyItemChanged(old)
                if (newHighlight in 0 until lines.size) notifyItemChanged(newHighlight)
            }
        }"""

new_update = """        fun update(newLines: List<Pair<Int, String>>, newHighlight: Int) {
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
        }"""

content = content.replace(old_update, new_update)

with open(filepath, 'w') as f:
    f.write(content)

print("Lyrics adapter fixed!")
