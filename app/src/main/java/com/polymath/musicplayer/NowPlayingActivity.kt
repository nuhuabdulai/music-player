package com.polymath.musicplayer

import android.graphics.Typeface
import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.view.animation.DecelerateInterpolator
import android.view.animation.AccelerateInterpolator
import android.widget.ImageButton
import android.widget.ImageView
import android.widget.ProgressBar
import android.widget.SeekBar
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.LinearSmoothScroller
import androidx.recyclerview.widget.RecyclerView
import com.bumptech.glide.Glide
import com.google.android.material.bottomsheet.BottomSheetDialog
import com.polymath.musicplayer.api.ApiClient
import com.polymath.musicplayer.model.OnlineSong
import com.polymath.musicplayer.OfflineDownloadManager
import kotlinx.coroutines.launch

class NowPlayingActivity : AppCompatActivity(), PlayerState.Listener {

    private lateinit var artwork: ImageView
    private lateinit var title: TextView
    private lateinit var artist: TextView
    private lateinit var seekbar: SeekBar
    private lateinit var currentTime: TextView
    private lateinit var totalTime: TextView
    private lateinit var playPause: ImageButton
    private lateinit var prev: ImageButton
    private lateinit var next: ImageButton
    private lateinit var shuffle: ImageButton
    private lateinit var repeat: ImageButton
    private lateinit var lyricsToggle: ImageButton
    private lateinit var settingsBtn: ImageButton
    private lateinit var queueBtn: ImageButton
    private lateinit var crossfadeLabel: TextView
    private lateinit var downloadBtn: ImageButton
    private val downloadListener = object : OfflineDownloadManager.DownloadListener {
        override fun onDownloadComplete(videoId: String) {
            runOnUiThread { updateDownloadIcon() }
        }
        override fun onDownloadFailed(videoId: String, error: String) {
            runOnUiThread {
                Toast.makeText(this@NowPlayingActivity, "Download failed: $error", Toast.LENGTH_SHORT).show()
                updateDownloadIcon()
            }
        }
        override fun onProgressUpdate(videoId: String, progress: Int) {
            runOnUiThread {
                if (progress in 1..99) {
                    downloadBtn.imageTintList = android.content.res.ColorStateList.valueOf(0xFF10B981.toInt())
                    downloadBtn.alpha = progress / 100f
                } else {
                    downloadBtn.alpha = 1.0f
                    updateDownloadIcon()
                }
            }
        }
    }
    private lateinit var lyricsRecycler: RecyclerView
    private lateinit var noLyricsText: TextView
    private lateinit var playerView: View

    private var isSeeking = false
    private var showingLyrics = false
    private var syncedLines: List<Pair<Int, String>> = emptyList()
    private var currentHighlight = -1
    private var lyricsAdapter: LyricsAdapter? = null
    private lateinit var sleepTimerBtn: ImageButton
    private var userInteracting = false
    private var lastUserInteraction = 0L

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_now_playing)

        artwork = findViewById(R.id.npArtwork)
        title = findViewById(R.id.npTitle)
        artist = findViewById(R.id.npArtist)

        // Swipe gestures on artwork
        var downY = 0f
        var downX = 0f
        artwork.setOnTouchListener { v, event ->
            when (event.action) {
                android.view.MotionEvent.ACTION_DOWN -> {
                    downY = event.y
                    downX = event.x
                    true
                }
                android.view.MotionEvent.ACTION_UP -> {
                    val dy = event.y - downY
                    val dx = event.x - downX
                    val threshold = 100
                    if (kotlin.math.abs(dy) > threshold && kotlin.math.abs(dy) > kotlin.math.abs(dx)) {
                        if (dy < 0) {
                            // Swipe up = next
                            if (PlayerState.hasNext) {
                                PlayerState.playNext()
                            }
                        } else {
                            // Swipe down = previous
                            if (PlayerState.hasPrevious) {
                                PlayerState.playPrevious()
                            }
                        }
                        true
                    } else false
                }
                else -> false
            }
        }

        seekbar = findViewById(R.id.npSeekbar)
        currentTime = findViewById(R.id.npCurrentTime)
        totalTime = findViewById(R.id.npTotalTime)
        playPause = findViewById(R.id.npPlayPause)
        prev = findViewById(R.id.npPrev)
        next = findViewById(R.id.npNext)
        lyricsToggle = findViewById(R.id.npLyricsToggle)
        lyricsRecycler = findViewById(R.id.npLyricsRecycler)
        noLyricsText = findViewById(R.id.npNoLyricsText)
        playerView = findViewById(R.id.npPlayerView)
        shuffle = findViewById(R.id.npShuffle)
        repeat = findViewById(R.id.npRepeat)
        settingsBtn = findViewById(R.id.npSettings)
        sleepTimerBtn = findViewById(R.id.npSleepTimer)
        queueBtn = findViewById(R.id.npQueue)
        queueBtn.setOnClickListener { showQueueSheet() }
        crossfadeLabel = findViewById(R.id.npCrossfadeLabel)
        updateCrossfadeLabel()
        crossfadeLabel.setOnClickListener { showCrossfadeDialog() }

        downloadBtn = findViewById(R.id.npDownload)
        downloadBtn.setOnClickListener { downloadCurrentSong() }

        val shareBtn = findViewById<ImageButton>(R.id.npShare)
        shareBtn.setOnClickListener {
            val s = PlayerState.currentSong ?: return@setOnClickListener
            val text = "\uD83C\uDFA7 ${s.title} — ${s.artist}\n\nListen on Dhopes Music"
            try {
                startActivity(
                    android.content.Intent.createChooser(
                        android.content.Intent(android.content.Intent.ACTION_SEND).apply {
                            type = "text/plain"
                            putExtra(android.content.Intent.EXTRA_TEXT, text)
                            setPackage("com.whatsapp")
                        }, "Share"))
            } catch (_: Exception) {
                startActivity(android.content.Intent.createChooser(
                    android.content.Intent(android.content.Intent.ACTION_SEND).apply {
                        type = "text/plain"
                        putExtra(android.content.Intent.EXTRA_TEXT, text)
                    }, "Share"))
            }
        }

        val favBtn = findViewById<ImageButton>(R.id.npFavorite)
        favBtn.setOnClickListener {
            PlayerState.currentSong?.let { song ->
                val nowFav = FavoritesManager.toggleFavorite(this, song)
                favBtn.setImageResource(
                    if (nowFav) R.drawable.ic_favorite_filled else R.drawable.ic_favorite_border)
                favBtn.setColorFilter(
                    if (nowFav) 0xFFE91E63.toInt() else 0xFFB3B3B3.toInt())
                Toast.makeText(this, if (nowFav) "Added to favorites" else "Removed from favorites",
                    Toast.LENGTH_SHORT).show()
            }
        }
        OfflineDownloadManager.addDownloadListener(downloadListener)

        findViewById<View>(R.id.npBack).setOnClickListener { finish() }
        playPause.setOnClickListener { PlayerState.togglePlayPause() }

        prev.setOnClickListener {
            if (PlayerState.hasPrevious) PlayerState.playPrevious()
            else Toast.makeText(this, "No previous track", Toast.LENGTH_SHORT).show()
        }

        next.setOnClickListener {
            if (PlayerState.hasNext) PlayerState.playNext()
            else Toast.makeText(this, "No next track", Toast.LENGTH_SHORT).show()
        }

        shuffle.setOnClickListener {
            PlayerState.toggleShuffle()
            updateShuffleIcon()
        }

        repeat.setOnClickListener {
            PlayerState.toggleRepeat()
            updateRepeatIcon()
        }

        lyricsToggle.setOnClickListener { toggleLyrics() }

        settingsBtn.setOnClickListener {
            startActivity(android.content.Intent(this, SettingsActivity::class.java))
        }

        sleepTimerBtn.setOnClickListener { showSleepTimerDialog() }

        seekbar.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(sb: SeekBar, progress: Int, fromUser: Boolean) {
                if (fromUser) currentTime.text = formatTime(progress)
            }
            override fun onStartTrackingTouch(sb: SeekBar) { isSeeking = true }
            override fun onStopTrackingTouch(sb: SeekBar) {
                isSeeking = false
                PlayerState.seekTo(sb.progress)
                if (syncedLines.isNotEmpty()) {
                    highlightCurrentLine(sb.progress)
                }
            }
        })

        val llm = LinearLayoutManager(this)
        lyricsRecycler.layoutManager = llm
        lyricsRecycler.addOnScrollListener(object : RecyclerView.OnScrollListener() {
            override fun onScrollStateChanged(rv: RecyclerView, newState: Int) {
                when (newState) {
                    RecyclerView.SCROLL_STATE_DRAGGING, RecyclerView.SCROLL_STATE_SETTLING -> {
                        userInteracting = true
                        lastUserInteraction = System.currentTimeMillis()
                    }
                    RecyclerView.SCROLL_STATE_IDLE -> {
                        if (userInteracting) {
                            userInteracting = false
                        }
                    }
                }
            }
        })

        updateUI(PlayerState.currentSong)

        if (intent.getBooleanExtra("open_lyrics", false) && !showingLyrics) {
            toggleLyrics()
        }
    }

    override fun onResume() {
        super.onResume()
        PlayerState.addListener(this)
        updateUI(PlayerState.currentSong)
        onPlaybackStateChanged(PlayerState.isPlaying)
        updateShuffleIcon()
        updateRepeatIcon()
        updateSleepTimerIcon()
        updateCrossfadeLabel()
    }

    override fun onPause() {
        super.onPause()
        PlayerState.removeListener(this)
    }

    override fun onSongChanged(song: OnlineSong?) {
        runOnUiThread {
            updateUI(song)
            updateDownloadIcon()
            updateFavoriteIcon(song)
            syncedLines = emptyList()
            currentHighlight = -1
            lyricsAdapter = null
            lyricsRecycler.adapter = null
            noLyricsText.visibility = View.GONE
            if (song?.videoId != null) fetchLyrics(song)
        }
    }

    private fun updateFavoriteIcon(song: OnlineSong?) {
        val shareBtn = findViewById<ImageButton>(R.id.npShare)
        shareBtn.setOnClickListener {
            val s = PlayerState.currentSong ?: return@setOnClickListener
            val text = "\uD83C\uDFA7 ${s.title} — ${s.artist}\n\nListen on Dhopes Music"
            try {
                startActivity(
                    android.content.Intent.createChooser(
                        android.content.Intent(android.content.Intent.ACTION_SEND).apply {
                            type = "text/plain"
                            putExtra(android.content.Intent.EXTRA_TEXT, text)
                            setPackage("com.whatsapp")
                        }, "Share"))
            } catch (_: Exception) {
                startActivity(android.content.Intent.createChooser(
                    android.content.Intent(android.content.Intent.ACTION_SEND).apply {
                        type = "text/plain"
                        putExtra(android.content.Intent.EXTRA_TEXT, text)
                    }, "Share"))
            }
        }

        val favBtn = findViewById<ImageButton>(R.id.npFavorite) ?: return
        val isFav = song != null && FavoritesManager.isFavorite(this, song.id)
        favBtn.setImageResource(if (isFav) R.drawable.ic_favorite_filled else R.drawable.ic_favorite_border)
        favBtn.setColorFilter(if (isFav) 0xFFE91E63.toInt() else 0xFFB3B3B3.toInt())
    }

    override fun onPlaybackStateChanged(isPlaying: Boolean) {
        runOnUiThread {
            playPause.setImageResource(if (isPlaying) R.drawable.ic_pause else R.drawable.ic_play)
            updateShuffleIcon()
            updateRepeatIcon()
            updateSleepTimerIcon()
        }
    }

    override fun onProgressUpdate(position: Int, duration: Int) {
        if (!isSeeking) {
            runOnUiThread {
                seekbar.max = duration
                seekbar.progress = position
                currentTime.text = formatTime(position)
                totalTime.text = formatTime(duration)
                if (showingLyrics && syncedLines.isNotEmpty()) {
                    highlightCurrentLine(position)
                }
            }
        }
    }

    override fun onSleepTimerExpired() {
        runOnUiThread {
            Toast.makeText(this, "Sleep timer ended", Toast.LENGTH_SHORT).show()
            updateSleepTimerIcon()
        }
    }

    private fun updateShuffleIcon() {
        shuffle.imageTintList = android.content.res.ColorStateList.valueOf(
            if (PlayerState.isShuffleOn) 0xFF10B981.toInt() else 0xFF888888.toInt()
        )
    }

    private fun updateRepeatIcon() {
        val (icon, tint) = when (PlayerState.repeatMode) {
            PlayerState.RepeatMode.OFF -> R.drawable.ic_repeat to 0xFF888888.toInt()
            PlayerState.RepeatMode.ALL -> R.drawable.ic_repeat to 0xFF10B981.toInt()
            PlayerState.RepeatMode.ONE -> R.drawable.ic_repeat_one to 0xFF10B981.toInt()
        }
        repeat.setImageResource(icon)
        repeat.imageTintList = android.content.res.ColorStateList.valueOf(tint)
    }

    private fun showCrossfadeDialog() {
        val currentSeconds = PlayerState.crossfadeMs / 1000
        val options = arrayOf("Off", "2 seconds", "4 seconds", "6 seconds", "8 seconds", "10 seconds", "12 seconds")
        val values = intArrayOf(0, 2000, 4000, 6000, 8000, 10000, 12000)
        val checkedItem = values.indexOfFirst { it == PlayerState.crossfadeMs }.coerceAtLeast(0)

        android.app.AlertDialog.Builder(this)
            .setTitle("Song Transitions")
            .setMessage("Blend the end of one song into the beginning of the next.")
            .setSingleChoiceItems(options, checkedItem) { dialog, which ->
                PlayerState.setCrossfade(values[which])
                updateCrossfadeLabel()
                dialog.dismiss()
            }
            .setNegativeButton("Cancel", null)
            .show()
    }

    private fun updateCrossfadeLabel() {
        val sec = PlayerState.crossfadeMs / 1000
        crossfadeLabel.text = if (sec == 0) "Crossfade: Off" else "Crossfade: ${sec}s"
        crossfadeLabel.setTextColor(
            if (sec > 0) 0xFF10B981.toInt() else 0xFF888888.toInt()
        )
    }

    private fun showSleepTimerDialog() {
        if (PlayerState.sleepTimerMinutes > 0) {
            val remaining = PlayerState.getSleepTimerRemainingMs() / 60_000
            android.app.AlertDialog.Builder(this)
                .setTitle("Sleep Timer Active")
                .setMessage("Timer ends in ~${remaining} minutes")
                .setPositiveButton("Cancel Timer") { _, _ ->
                    PlayerState.cancelSleepTimer()
                    updateSleepTimerIcon()
                    Toast.makeText(this, "Sleep timer cancelled", Toast.LENGTH_SHORT).show()
                }
                .setNegativeButton("Close", null)
                .show()
        } else {
            val options = arrayOf("15 minutes", "30 minutes", "45 minutes", "60 minutes", "90 minutes")
            val values = intArrayOf(15, 30, 45, 60, 90)
            android.app.AlertDialog.Builder(this)
                .setTitle("Sleep Timer")
                .setItems(options) { _, which ->
                    PlayerState.startSleepTimer(values[which])
                    updateSleepTimerIcon()
                    Toast.makeText(this, "Sleep timer: ${options[which]}", Toast.LENGTH_SHORT).show()
                }
                .setNegativeButton("Cancel", null)
                .show()
        }
    }

    private fun updateSleepTimerIcon() {
        val active = PlayerState.sleepTimerMinutes > 0
        sleepTimerBtn.imageTintList = android.content.res.ColorStateList.valueOf(
            if (active) 0xFF10B981.toInt() else 0xFF888888.toInt()
        )
    }

    private fun toggleLyrics() {
        showingLyrics = !showingLyrics
        if (showingLyrics) {
            lyricsRecycler.visibility = View.VISIBLE
            noLyricsText.visibility = View.GONE
            playerView.visibility = View.GONE
            lyricsToggle.imageTintList = android.content.res.ColorStateList.valueOf(0xFF10B981.toInt())
            lyricsRecycler.alpha = 0f
            lyricsRecycler.animate().alpha(1f).setDuration(300).start()
            if (syncedLines.isEmpty()) {
                PlayerState.currentSong?.let { fetchLyrics(it) }
            } else {
                highlightCurrentLine(PlayerState.currentPosition)
            }
        } else {
            lyricsRecycler.visibility = View.GONE
            noLyricsText.visibility = View.GONE
            playerView.visibility = View.VISIBLE
            lyricsToggle.imageTintList = android.content.res.ColorStateList.valueOf(0xFF888888.toInt())
        }
    }

    private fun highlightCurrentLine(positionMs: Int) {
        if (syncedLines.isEmpty()) return
        var idx = -1
        for (i in syncedLines.indices) {
            if (positionMs >= syncedLines[i].first) idx = i
            else break
        }
        if (idx != currentHighlight && idx >= 0) {
            val oldHighlight = currentHighlight
            currentHighlight = idx
            lyricsAdapter?.update(syncedLines, idx)
            if (!userInteracting) {
                smoothScrollToCenter(idx)
            }
        }
    }

    private fun smoothScrollToCenter(position: Int) {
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
    }

    private fun seekToTimestamp(timestampMs: Int) {
        PlayerState.seekTo(timestampMs)
        highlightCurrentLine(timestampMs)
    }


    private fun parseLrc(lrc: String): List<Pair<Int, String>> {
        val regex = Regex("""\[(\d{2}):(\d{2})\.(\d{2,3})](.*)""")
        val result = mutableListOf<Pair<Int, String>>()
        for (line in lrc.lines()) {
            regex.find(line.trim())?.let { m ->
                val min = m.groupValues[1].toIntOrNull() ?: return@let
                val sec = m.groupValues[2].toIntOrNull() ?: return@let
                val msStr = m.groupValues[3]
                val ms = if (msStr.length == 2) msStr.toInt() * 10 else msStr.toInt()
                val text = m.groupValues[4].trim()
                if (text.isNotEmpty()) {
                    result.add((min * 60 + sec) * 1000 + ms to text)
                }
            }
        }
        return result.sortedBy { it.first }
    }

    private fun fetchLyrics(song: OnlineSong) {
        if (song.videoId == null) return
        lifecycleScope.launch {
            try {
                val cleanTitle = song.title
                    .replace(Regex("\\([^)]*\\)"), "")
                    .replace(Regex("\\[[^\\]]*\\]"), "")
                    .replace(Regex("【[^】]*】"), "")
                    .replace(Regex(" feat\\.? .*", RegexOption.IGNORE_CASE), "")
                    .replace(Regex(" ft\\.? .*", RegexOption.IGNORE_CASE), "")
                    .trim()
                val resp = ApiClient.extractorApi.getLyrics(cleanTitle, song.artist)

                val lrc = resp.syncedLyrics
                val plain = resp.plainLyrics

                if (lrc != null) {
                    syncedLines = parseLrc(lrc)
                    if (syncedLines.isNotEmpty()) {
                        lyricsAdapter = LyricsAdapter { timestamp -> seekToTimestamp(timestamp) }
                        lyricsRecycler.adapter = lyricsAdapter
                        lyricsRecycler.visibility = View.VISIBLE
                        noLyricsText.visibility = View.GONE
                        highlightCurrentLine(PlayerState.currentPosition)
                        return@launch
                    }
                }

                if (plain != null) {
                    val plainLines = plain.lines().filter { it.isNotBlank() }
                    syncedLines = plainLines.mapIndexed { i, line -> (i * 3000) to line }
                    lyricsAdapter = LyricsAdapter { timestamp -> seekToTimestamp(timestamp) }
                    lyricsRecycler.adapter = lyricsAdapter
                    lyricsRecycler.visibility = View.VISIBLE
                    noLyricsText.visibility = View.GONE
                    return@launch
                }

                lyricsRecycler.visibility = View.GONE
                noLyricsText.visibility = View.VISIBLE
            } catch (e: Exception) {
                lyricsRecycler.visibility = View.GONE
                noLyricsText.visibility = View.VISIBLE
            }
        }
    }

    private fun updateUI(song: OnlineSong?) {
        if (song == null) return
        title.text = song.title
        title.isSelected = true
        artist.text = song.artist
        if (!song.artworkUrl.isNullOrBlank()) {
            Glide.with(this).load(song.artworkUrl).placeholder(R.drawable.ic_music_note).into(artwork)
        } else {
            artwork.setImageResource(R.drawable.ic_music_note)
        }
        playPause.setImageResource(if (PlayerState.isPlaying) R.drawable.ic_pause else R.drawable.ic_play)
        seekbar.max = PlayerState.duration
        seekbar.progress = PlayerState.currentPosition
        currentTime.text = formatTime(PlayerState.currentPosition)
        totalTime.text = formatTime(PlayerState.duration)
        if (song.videoId != null && syncedLines.isEmpty()) fetchLyrics(song)
    }

    private fun downloadCurrentSong() {
        val song = PlayerState.currentSong ?: run {
            Toast.makeText(this, "No song playing", Toast.LENGTH_SHORT).show()
            return
        }
        val ctx = this
        val videoId = song.videoId ?: run {
            Toast.makeText(this, "Cannot download this song", Toast.LENGTH_SHORT).show()
            return
        }
        if (OfflineDownloadManager.isDownloaded(ctx, videoId)) {
            Toast.makeText(this, "Already downloaded", Toast.LENGTH_SHORT).show()
            updateDownloadIcon()
            return
        }
        OfflineDownloadManager.downloadSong(ctx, song)
        downloadBtn.setImageResource(R.drawable.ic_download)
        downloadBtn.imageTintList = android.content.res.ColorStateList.valueOf(0xFF10B981.toInt())
        downloadBtn.alpha = 0.3f
        Toast.makeText(this, "Downloading: ${song.title}", Toast.LENGTH_SHORT).show()
    }

    private fun updateDownloadIcon() {
        val song = PlayerState.currentSong
        val videoId = song?.videoId
        if (videoId != null && OfflineDownloadManager.isDownloaded(this, videoId)) {
            downloadBtn.setImageResource(R.drawable.ic_check)
            downloadBtn.imageTintList = android.content.res.ColorStateList.valueOf(0xFF10B981.toInt())
        } else {
            downloadBtn.setImageResource(R.drawable.ic_download)
            downloadBtn.imageTintList = android.content.res.ColorStateList.valueOf(0xFF888888.toInt())
        }
    }

    private fun formatTime(ms: Int) = UiUtils.formatTime(ms)

    private fun showQueueSheet() {
        val dialog = BottomSheetDialog(this)
        val view = layoutInflater.inflate(R.layout.bottom_sheet_queue, null)
        dialog.setContentView(view)

        val recycler = view.findViewById<RecyclerView>(R.id.queueRecycler)
        val countText = view.findViewById<TextView>(R.id.queueCount)

        val queue = PlayerState.getCurrentQueue()
        val currentIdx = PlayerState.getCurrentQueueIndex()
        countText.text = "${queue.size} songs in queue"

        recycler.layoutManager = LinearLayoutManager(this)
        recycler.adapter = QueueAdapter(queue, currentIdx,
            onPlay = { position -> PlayerState.playFromQueue(position); dialog.dismiss() },
            onRemove = { position ->
                PlayerState.removeFromQueue(position)
                dialog.dismiss()
                showQueueSheet()
            }
        )

        dialog.show()
    }

    inner class QueueAdapter(
        private val queue: List<Pair<String, OnlineSong>>,
        private val currentIndex: Int,
        private val onPlay: (Int) -> Unit,
        private val onRemove: (Int) -> Unit
    ) : RecyclerView.Adapter<QueueAdapter.QVH>() {

        inner class QVH(view: View) : RecyclerView.ViewHolder(view) {
            val art: ImageView = view.findViewById(R.id.queueArt)
            val title: TextView = view.findViewById(R.id.queueTitle)
            val artist: TextView = view.findViewById(R.id.queueArtist)
            val removeBtn: ImageButton = view.findViewById(R.id.queueRemoveBtn)
        }

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): QVH {
            return QVH(LayoutInflater.from(parent.context).inflate(R.layout.item_queue_song, parent, false))
        }

        override fun onBindViewHolder(holder: QVH, position: Int) {
            val (_, song) = queue[position]
            holder.title.text = song.title
            holder.artist.text = song.artist
            if (position == currentIndex) {
                holder.title.setTextColor(0xFF10B981.toInt())
            } else {
                holder.title.setTextColor(0xFFFFFFFF.toInt())
            }
            if (!song.artworkUrl.isNullOrBlank()) {
                Glide.with(holder.itemView.context).load(song.artworkUrl)
                    .placeholder(R.drawable.ic_music_note).centerCrop().into(holder.art)
            }
            holder.itemView.setOnClickListener { onPlay(position) }
            holder.removeBtn.setOnClickListener { onRemove(position) }
        }

        override fun getItemCount() = queue.size
    }

    override fun onDestroy() {
        super.onDestroy()
        OfflineDownloadManager.removeDownloadListener(downloadListener)
    }

        inner class LyricsAdapter(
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
                val lo = maxOf(0, minOf(old, newHighlight) - 3)
                val hi = minOf(lines.size - 1, maxOf(old, newHighlight) + 3)
                for (i in lo..hi) notifyItemChanged(i)
            }
        }
    }
}