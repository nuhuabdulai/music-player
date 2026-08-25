package com.polymath.musicplayer

import android.media.AudioAttributes
import android.media.MediaPlayer
import android.os.Handler
import android.os.Looper
import com.polymath.musicplayer.api.ApiClient
import com.polymath.musicplayer.model.OnlineSong
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaTypeOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONObject
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch
import java.io.File
import java.util.concurrent.Executors
import java.util.concurrent.ScheduledFuture
import java.util.concurrent.TimeUnit
import kotlin.random.Random
import kotlin.math.max

object PlayerState {
    private var mediaPlayer: MediaPlayer? = null
    private val mainHandler = Handler(Looper.getMainLooper())
    private val progressHandler = Handler(Looper.getMainLooper())
    private val cfHandler = Handler(Looper.getMainLooper())
    private val listeners = java.util.concurrent.CopyOnWriteArrayList<Listener>()
    private var _currentSong: OnlineSong? = null
    private var _isPlaying = false
    private var _isPreparing = false

    // Known tempos (videoId -> BPM) for pitch-matched DJ blending
    private val bpmMap = java.util.concurrent.ConcurrentHashMap<String, Float>()

    /** Register a track's tempo so crossfades can pitch-match. */
    @Synchronized fun registerBpm(videoId: String?, bpm: Float) {
        if (videoId.isNullOrBlank() || bpm <= 0) return
        bpmMap[videoId] = bpm
    }

    fun knownBpm(videoId: String?): Float? =
        videoId?.let { bpmMap[it] }?.takeIf { it > 0 }

    private var queue = mutableListOf<Pair<String, OnlineSong>>()
    private var queueIndex = -1
    private var originalQueue = mutableListOf<Pair<String, OnlineSong>>()

    enum class RepeatMode { OFF, ONE, ALL }
    var repeatMode = RepeatMode.OFF
        private set
    var isShuffleOn = false
        private set
    var crossfadeMs = 4000
        private set
    var isAutoplayEnabled = true
        private set
    var volumeBoost = false
        private set
    var sleepTimerMinutes = 0
        private set
    var sleepTimerEndTime = 0L
        private set
    private val scheduler = Executors.newSingleThreadScheduledExecutor()
    private var sleepTimerFuture: ScheduledFuture<*>? = null

    private var cfTriggerRunnable: Runnable? = null
    private var cfFadeRunnable: Runnable? = null
    @Volatile private var crossfadeCancelled = true
    @Volatile private var _isCrossfading = false

    private const val CROSSFADE_FADE_STEP_MS = 50L
    private const val FADE_PLAYER_READY_POLL_MS = 100L
    private const val FADE_PLAYER_READY_MAX_ATTEMPTS = 50
    private const val PROGRESS_UPDATE_INTERVAL_MS = 500L
    private val LOCAL_AUDIO_EXTENSIONS = listOf("mp3", "m4a", "ogg", "wav", "flac")

    private val httpClient = OkHttpClient.Builder()
        .connectTimeout(30, TimeUnit.SECONDS)
        .readTimeout(120, TimeUnit.SECONDS)
        .addInterceptor { chain ->
            var req = chain.request()
            if (req.url.host.contains("ngrok")) {
                req = req.newBuilder().header("ngrok-skip-browser-warning", "true").build()
            }
            if (req.url.host == "www.googleapis.com") {
                val token = GDriveTokenManager.getCachedToken()
                if (token != null) {
                    req = req.newBuilder().header("Authorization", "Bearer $token").build()
                }
            }
            chain.proceed(req)
        }
        .build()

    private var appContext: android.content.Context? = null

    fun init(context: android.content.Context) {
        appContext = context.applicationContext
        loadSettings()
        CoroutineScope(Dispatchers.IO).launch {
            try {
                val url = ServerConfig.getBaseUrl(context)
                val clean = url.removeSuffix("/")
                val host = clean.removePrefix("https://").removePrefix("http://").split(":")[0]
                val isHttps = clean.startsWith("https")
                val port = if (isHttps) 443 else {
                    val parts = clean.split(":")
                    if (parts.size >= 3) parts[2].split("/")[0].toInt() else 3847
                }
                ApiClient.setServer(host, port, isHttps)
                CrashLogger.log("PlayerState", extra = "Server resolved: ${ApiClient.getServerUrl()}")
            } catch (e: Exception) {
                CrashLogger.log("PlayerState", extra = "Server resolution failed: ${e.message}")
                ServerConfig.invalidate()
            }
        }
    }

    private fun saveToHistory(song: OnlineSong) {
        val ctx = appContext ?: return
        try {
            val prefs = ctx.getSharedPreferences("play_history", android.content.Context.MODE_PRIVATE)
            val existing = prefs.getString("history_json", "") ?: ""
            val artUrl = song.artworkUrl?.take(200) ?: ""
            val videoId = song.videoId ?: ""
            val entry = "${song.id}:::${song.title}:::${song.artist}:::${artUrl}:::${videoId}"
            val newHistory = if (existing.isBlank()) entry
            else "$entry|||${existing.split("|||").filter { it.isNotBlank() && !it.startsWith(song.id + ":::") }.take(49).joinToString("|||")}"
            prefs.edit().putString("history_json", newHistory).apply()
            SyncManager.schedulePush(ctx)
        } catch (_: Exception) {}
    }

    fun isSongDownloaded(videoId: String?): Boolean {
        if (videoId == null) return false
        return getLocalFilePath(videoId) != null
    }

    fun getLocalFilePath(videoId: String): String? {
        val ctx = appContext ?: return null
        val dir = File(ctx.getExternalFilesDir(null), "PolymathMusic")
        for (ext in LOCAL_AUDIO_EXTENSIONS) {
            val file = File(dir, "$videoId.$ext")
            if (file.exists() && file.length() > 10000) return file.absolutePath
        }
        return null
    }

    val currentSong: OnlineSong? get() = _currentSong
    val isPlaying: Boolean get() = _isPlaying
    val currentPosition: Int get() = try { mediaPlayer?.currentPosition ?: 0 } catch (_: Exception) { 0 }
    val duration: Int get() = try { if (_isPreparing) 0 else mediaPlayer?.duration ?: 0 } catch (_: Exception) { 0 }
    val hasNext: Boolean get() = queueIndex in 0 until queue.size - 1
    val hasPrevious: Boolean get() = queueIndex > 0

    interface Listener {
        fun onSongChanged(song: OnlineSong?) {}
        fun onPlaybackStateChanged(isPlaying: Boolean) {}
        fun onProgressUpdate(position: Int, duration: Int) {}
        fun onSleepTimerExpired() {}
    }

    fun addListener(l: Listener) { listeners.add(l) }
    fun removeListener(l: Listener) { listeners.remove(l) }

    @Synchronized fun setQueue(songs: List<Pair<String, OnlineSong>>, startIndex: Int) {
        queue.clear()
        queue.addAll(songs)
        queueIndex = startIndex
        if (isShuffleOn) {
            originalQueue.clear()
            originalQueue.addAll(songs)
        }
    }

    fun toggleRepeat() {
        repeatMode = when (repeatMode) {
            RepeatMode.OFF -> RepeatMode.ALL
            RepeatMode.ALL -> RepeatMode.ONE
            RepeatMode.ONE -> RepeatMode.OFF
        }
        saveSettings()
        listeners.forEach { it.onPlaybackStateChanged(_isPlaying) }
        CrashLogger.log("PlayerState", extra = "Repeat mode: $repeatMode")
    }

    @Synchronized fun toggleShuffle() {
        isShuffleOn = !isShuffleOn
        if (isShuffleOn) {
            originalQueue.clear()
            originalQueue.addAll(queue)
            val current = if (queueIndex in queue.indices) queue[queueIndex] else null
            val shuffled = queue.toMutableList()
            if (current != null) {
                shuffled.remove(current)
                shuffled.shuffle(Random)
                shuffled.add(0, current)
            } else {
                shuffled.shuffle(Random)
            }
            queue.clear()
            queue.addAll(shuffled)
            queueIndex = 0
        } else {
            val current = if (queueIndex in queue.indices) queue[queueIndex] else null
            queue.clear()
            queue.addAll(originalQueue)
            queueIndex = if (current != null) queue.indexOfFirst { it.first == current.first }.coerceAtLeast(0) else 0
        }
        saveSettings()
        listeners.forEach { it.onPlaybackStateChanged(_isPlaying) }
        CrashLogger.log("PlayerState", extra = "Shuffle: $isShuffleOn")
    }

    fun setCrossfade(ms: Int) {
        crossfadeMs = ms
        saveSettings()
        CrashLogger.log("PlayerState", extra = "Crossfade: ${ms}ms")
    }

    fun toggleAutoplay() {
        isAutoplayEnabled = !isAutoplayEnabled
        saveSettings()
    }

    fun toggleVolumeBoost() {
        volumeBoost = !volumeBoost
        applyVolumeBoost()
        saveSettings()
    }

    private fun applyVolumeBoost() {
        val vol = if (volumeBoost) 1.4f else 1.0f
        try {
            mediaPlayer?.setVolume(vol.coerceAtMost(2.0f), vol.coerceAtMost(2.0f))
        } catch (_: Exception) {}
    }

    fun startSleepTimer(minutes: Int) {
        cancelSleepTimer()
        sleepTimerMinutes = minutes
        sleepTimerEndTime = System.currentTimeMillis() + minutes * 60_000L
        sleepTimerFuture = scheduler.schedule({
            mainHandler.post {
                _isPreparing = false
                if (mediaPlayer?.isPlaying == true) {
                    mediaPlayer?.pause()
                    _isPlaying = false
                    listeners.forEach { it.onPlaybackStateChanged(false) }
                    stopProgressUpdates()
                    cancelCrossfade()
                }
                sleepTimerMinutes = 0
                listeners.forEach { it.onSleepTimerExpired() }
            }
        }, minutes.toLong(), TimeUnit.MINUTES)
        saveSettings()
        CrashLogger.log("PlayerState", extra = "Sleep timer started: ${minutes}min")
    }

    fun cancelSleepTimer() {
        sleepTimerFuture?.cancel(false)
        sleepTimerFuture = null
        sleepTimerMinutes = 0
        sleepTimerEndTime = 0L
        saveSettings()
        CrashLogger.log("PlayerState", extra = "Sleep timer cancelled")
    }

    fun getSleepTimerRemainingMs(): Long {
        if (sleepTimerMinutes <= 0) return 0
        return (sleepTimerEndTime - System.currentTimeMillis()).coerceAtLeast(0)
    }

    private fun saveSettings() {
        val ctx = appContext ?: return
        ctx.getSharedPreferences("playback_settings", android.content.Context.MODE_PRIVATE).edit()
            .putInt("crossfade_ms", crossfadeMs)
            .putString("repeat_mode", repeatMode.name)
            .putBoolean("shuffle_on", isShuffleOn)
            .putInt("sleep_timer_minutes", sleepTimerMinutes)
            .putLong("sleep_timer_end", sleepTimerEndTime)
            .putBoolean("autoplay_enabled", isAutoplayEnabled)
            .putBoolean("volume_boost", volumeBoost)
            .apply()
    }

    private fun loadSettings() {
        val ctx = appContext ?: return
        val prefs = ctx.getSharedPreferences("playback_settings", android.content.Context.MODE_PRIVATE)
        crossfadeMs = prefs.getInt("crossfade_ms", 4000)
        try { repeatMode = RepeatMode.valueOf(prefs.getString("repeat_mode", "OFF") ?: "OFF") } catch (_: Exception) {}
        isShuffleOn = prefs.getBoolean("shuffle_on", false)
        sleepTimerMinutes = prefs.getInt("sleep_timer_minutes", 0)
        sleepTimerEndTime = prefs.getLong("sleep_timer_end", 0L)
        isAutoplayEnabled = prefs.getBoolean("autoplay_enabled", true)
        volumeBoost = prefs.getBoolean("volume_boost", false)
        if (sleepTimerMinutes > 0 && sleepTimerEndTime > System.currentTimeMillis()) {
            val remainingMs = sleepTimerEndTime - System.currentTimeMillis()
            sleepTimerFuture = scheduler.schedule({
                mainHandler.post {
                    if (mediaPlayer?.isPlaying == true) {
                        mediaPlayer?.pause()
                        _isPlaying = false
                        listeners.forEach { it.onPlaybackStateChanged(false) }
                        stopProgressUpdates()
                        cancelCrossfade()
                    }
                    sleepTimerMinutes = 0
                    listeners.forEach { it.onSleepTimerExpired() }
                }
            }, remainingMs, TimeUnit.MILLISECONDS)
        } else {
            sleepTimerMinutes = 0
            sleepTimerEndTime = 0L
        }
    }

    private fun resolveUrl(videoId: String, callback: (String) -> Unit) {
        if (videoId.startsWith("content://") || videoId.startsWith("http://") || videoId.startsWith("https://")) {
            callback(videoId)
            return
        }
        val localPath = getLocalFilePath(videoId)
        if (localPath != null) {
            CrashLogger.log("PlayerState", extra = "resolveUrl: using local file for $videoId")
            callback(localPath)
            return
        }
        // Google Drive file IDs are ~30 char alphanumeric with dashes/underscores
        // Check if we can get a direct Drive URL via token
        val isGdriveId = videoId.length in 20..50 && videoId.matches(Regex("^[A-Za-z0-9_-]+$"))
        if (isGdriveId && GDriveTokenManager.getCachedToken() != null) {
            val directUrl = GDriveTokenManager.getDirectUrl(videoId)
            mainHandler.post { callback(directUrl) }
            return
        }
        Thread {
            var lastError: Exception? = null
            val maxRetries = 2
            for (attempt in 1..maxRetries) {
                try {
                    val baseUrl = ServerConfig.baseUrl()
                    val streamUrl = "$baseUrl/stream?id=$videoId"
                    val request = Request.Builder().url(streamUrl).build()
                    val response = httpClient.newCall(request).execute()
                    response.use { resp ->
                        val body = resp.body?.string() ?: throw Exception("Empty response")
                        val json = JSONObject(body)
                        val audioUrl = json.optString("audioUrl", "")
                        if (audioUrl.isEmpty()) {
                            val gdriveUrl = "$baseUrl/gdrive/stream/$videoId"
                            val gReq = Request.Builder().url(gdriveUrl).build()
                            val gResp = httpClient.newCall(gReq).execute()
                            gResp.use { gp ->
                                if (gp.isSuccessful) {
                                    mainHandler.post { callback(gdriveUrl) }
                                    return@Thread
                                }
                            }
                            throw Exception("No audioUrl in response")
                        }
                        mainHandler.post { callback(audioUrl) }
                    }
                    return@Thread
                } catch (e: Exception) {
                    lastError = e
                    if (attempt < maxRetries) {
                        CrashLogger.log("PlayerState", extra = "resolveUrl attempt $attempt failed: ${e.message}, retrying...")
                        Thread.sleep(1000L * attempt)
                    }
                }
            }
            CrashLogger.logPlayer("resolveFailed", error = "${lastError?.javaClass?.simpleName}: ${lastError?.message}")
            val fallback = "${ServerConfig.baseUrl()}/proxy?id=$videoId"
            mainHandler.post { callback(fallback) }
        }.start()
    }

    fun playFromVideoId(videoId: String, song: OnlineSong) {
        _currentSong = song
        _isPreparing = true
        listeners.forEach { it.onSongChanged(song) }
        CrashLogger.log("PLAYER", extra = "playFromVideoId: videoId=$videoId, title=${song.title}")
        resolveUrl(videoId) { url ->
            play(url, song)
        }
    }

    fun play(url: String, song: OnlineSong) {
        cancelCrossfade()
        stopProgressUpdates()
        releaseCurrentPlayer()

        _currentSong = song
        _isPreparing = true
        _isPlaying = false
        listeners.forEach { it.onSongChanged(song) }
        saveToHistory(song)

        // Google Drive URLs need auth header — MediaPlayer can't set headers,
        // so proxy through LocalProxy which adds the Authorization header
        val finalUrl = if (url.contains("googleapis.com") && url.contains("/drive/")) {
            LocalProxy.getProxyUrl(url)
        } else url

        CrashLogger.log("PLAYER", extra = "play: url=${finalUrl.take(80)}, title=${song.title}")
        val newPlayer = createPlayer(finalUrl, song)
        mediaPlayer = newPlayer
    }

    private fun releaseCurrentPlayer() {
        val old = mediaPlayer
        mediaPlayer = null
        try { old?.release() } catch (_: Exception) {}
    }

    /**
     * Full shutdown for "Exit": pause, release the engine, clear state and
     * notify listeners so the service can tear down its notification.
     */
    @Synchronized fun stopAll() {
        try { cancelCrossfade() } catch (_: Exception) {}
        val mp = mediaPlayer
        mediaPlayer = null
        try {
            mainHandler.post {
                try { if (mp?.isPlaying == true) mp.stop() } catch (_: Exception) {}
                try { mp?.release() } catch (_: Exception) {}
            }
        } catch (_: Exception) {}
        _isPlaying = false
        _isPreparing = false
        _currentSong = null
        queueIndex = -1
        stopProgressUpdates()
        listeners.forEach {
            it.onPlaybackStateChanged(false)
            it.onSongChanged(null)
        }
    }

    private fun createPlayer(url: String, song: OnlineSong): MediaPlayer {
        val player = MediaPlayer()
        player.apply {
            setAudioAttributes(AudioAttributes.Builder()
                .setUsage(AudioAttributes.USAGE_MEDIA)
                .setContentType(AudioAttributes.CONTENT_TYPE_MUSIC).build())
            setWakeMode(appContext, android.os.PowerManager.PARTIAL_WAKE_LOCK)
            setOnPreparedListener { mp ->
                if (mp !== mediaPlayer && mp !== _fadePlayer) return@setOnPreparedListener
                _isPreparing = false
                mp.start()
                val vol = if (volumeBoost) 1.4f else 1.0f
                mp.setVolume(vol.coerceAtMost(2.0f), vol.coerceAtMost(2.0f))
                _isPlaying = true
                listeners.forEach { it.onPlaybackStateChanged(true) }
                startProgressUpdates()
                scheduleCrossfade()
            }
            setOnCompletionListener { mp ->
                CrashLogger.log("PlayerState", extra = "onCompletion fired: mp===mediaPlayer=${mp === mediaPlayer}, crossfading=$_isCrossfading")
                if (mp !== mediaPlayer && mp !== _fadePlayer) return@setOnCompletionListener
                if (mp === _fadePlayer) return@setOnCompletionListener
                if (_isCrossfading) {
                    CrashLogger.log("PlayerState", extra = "onCompletion ignored - crossfade in progress")
                    return@setOnCompletionListener
                }
                _isPlaying = false
                listeners.forEach { l -> l.onPlaybackStateChanged(false) }
                stopProgressUpdates()
                cancelCrossfade()
                handleCompletion()
            }
            setOnErrorListener { mp, what, extra ->
                CrashLogger.logPlayer("mediaPlayerError", error = "what=$what extra=$extra url=${url.take(80)}")
                if (mp === mediaPlayer || mp === _fadePlayer) {
                    _isPreparing = false
                    _isPlaying = false
                }
                true
            }
            setDataSource(url)
            prepareAsync()
        }
        return player
    }

    private var _fadePlayer: MediaPlayer? = null
    private var _fadeNextSong: OnlineSong? = null
    private var _fadeTargetIdx: Int = -1

    private fun scheduleCrossfade() {
        cancelCrossfade()
        if (crossfadeMs <= 0) return
        if (!hasNext && repeatMode != RepeatMode.ALL && repeatMode != RepeatMode.ONE) return

        val dur = duration
        if (dur <= 0) {
            mainHandler.postDelayed({ scheduleCrossfade() }, 300)
            return
        }
        if (dur <= crossfadeMs) return

        // Start pre-buffering IMMEDIATELY when song starts playing
        // Don't wait for the crossfade trigger - buffer now so it's ready later
        crossfadeCancelled = false
        startPreBufferNext()

        // Schedule the actual fade to start when the current song has crossfadeMs remaining
        val remaining = max(0L, (dur - currentPosition).toLong())
        val triggerDelay = max(0L, remaining - crossfadeMs)

        cfTriggerRunnable = Runnable {
            if (crossfadeCancelled) return@Runnable
            val fp = _fadePlayer
            if (fp != null && _fadeNextSong != null) {
                // Player is pre-buffered and ready! Start fade immediately
                CrashLogger.log("PlayerState", extra = "Crossfade TRIGGERED - player READY, starting fade")
                fp.setVolume(0f, 0f)
                fp.start()
                _isCrossfading = true
                runAggressiveFade(fp, _fadeNextSong!!, _fadeTargetIdx)
            } else {
                // Not ready yet - try to start fade ASAP with a quick retry
                CrashLogger.log("PlayerState", extra = "Crossfade TRIGGERED - player NOT ready, waiting...")
                waitForFadePlayerReady(0)
            }
        }
        cfHandler.postDelayed(cfTriggerRunnable!!, triggerDelay)
        CrashLogger.log("PlayerState", extra = "Crossfade scheduled: trigger in ${triggerDelay}ms, remaining=${remaining}ms, pre-buffering NOW")
    }

    private fun waitForFadePlayerReady(attempt: Int) {
        if (crossfadeCancelled || attempt > 50) return // 5 second max wait
        val fp = _fadePlayer
        if (fp != null && _fadeNextSong != null) {
            fp.setVolume(0f, 0f)
            fp.start()
            _isCrossfading = true
            CrashLogger.log("PlayerState", extra = "Fade player finally ready after ${attempt * 100}ms")
            runAggressiveFade(fp, _fadeNextSong!!, _fadeTargetIdx)
        } else {
            cfHandler.postDelayed({ waitForFadePlayerReady(attempt + 1) }, 100)
        }
    }

    private fun cancelCrossfade() {
        crossfadeCancelled = true
        _isCrossfading = false
        cfTriggerRunnable?.let { cfHandler.removeCallbacks(it) }
        cfTriggerRunnable = null
        cfFadeRunnable?.let { cfHandler.removeCallbacks(it) }
        cfFadeRunnable = null
        val fp = _fadePlayer
        _fadePlayer = null
        _fadeNextSong = null
        _fadeTargetIdx = -1
        fp?.let { f ->
            try { f.release() } catch (_: Exception) {}
        }
    }

    private fun resolveQueueIndex(): Int {
        val nextIdx = queueIndex + 1
        return when {
            repeatMode == RepeatMode.ONE -> queueIndex
            nextIdx >= queue.size && repeatMode == RepeatMode.ALL -> 0
            nextIdx >= queue.size -> -1
            else -> nextIdx
        }
    }

    private fun startPreBufferNext() {
        if (crossfadeCancelled) return
        val targetIdx = resolveQueueIndex()
        if (targetIdx < 0 || targetIdx >= queue.size) return

        val (videoId, nextSong) = queue[targetIdx]
        CrashLogger.log("PlayerState", extra = "Pre-buffering next: idx=$targetIdx, title=${nextSong.title}")

        _fadeTargetIdx = targetIdx
        _fadeNextSong = nextSong

        resolveUrl(videoId) { nextUrl ->
            if (crossfadeCancelled) return@resolveUrl
            val finalUrl = if (nextUrl.contains("googleapis.com") && nextUrl.contains("/drive/")) {
                LocalProxy.getProxyUrl(nextUrl)
            } else nextUrl
            prepareFadePlayer(finalUrl, nextSong, targetIdx)
        }
    }

    private fun prepareFadePlayer(url: String, nextSong: OnlineSong, targetIdx: Int) {
        if (crossfadeCancelled) return

        // Release any old fade player
        _fadePlayer?.let { try { it.release() } catch (_: Exception) {} }

        val fadePlayer = MediaPlayer()
        _fadePlayer = fadePlayer
        fadePlayer.apply {
            setAudioAttributes(AudioAttributes.Builder()
                .setUsage(AudioAttributes.USAGE_MEDIA)
                .setContentType(AudioAttributes.CONTENT_TYPE_MUSIC).build())
            setWakeMode(appContext, android.os.PowerManager.PARTIAL_WAKE_LOCK)
            setOnPreparedListener { fp ->
                if (crossfadeCancelled) { try { fp.release() } catch (_: Exception) {}; return@setOnPreparedListener }
                // Just prepare it at volume 0 - don't start yet
                // The crossfade trigger will start it
                fp.setVolume(0f, 0f)
                // DJ pitch-match: nudge incoming track's tempo toward the
                // outgoing one (max ±6%, vinyl-style pitch fader)
                try {
                    val curBpm = _currentSong?.videoId?.let { bpmMap[it] }
                    val nxtBpm = nextSong.videoId?.let { bpmMap[it] }
                    if (curBpm != null && nxtBpm != null && curBpm > 0 && nxtBpm > 0) {
                        val ratio = (curBpm / nxtBpm).toFloat().coerceIn(0.94f, 1.06f)
                        if (kotlin.math.abs(ratio - 1f) > 0.005f) {
                            fp.playbackParams = fp.playbackParams.setSpeed(ratio)
                            CrashLogger.log("CROSSFADE", extra = "pitch-match: ${curBpm}->${nxtBpm} BPM, speed=$ratio")
                        }
                    }
                } catch (_: Exception) {}
                CrashLogger.log("PlayerState", extra = "Fade player PREPPED and ready for: ${nextSong.title}")
            }
            setOnErrorListener { fp, what, extra ->
                CrashLogger.logPlayer("crossfadePlayerError", error = "what=$what extra=$extra")
                _isCrossfading = false
                if (!crossfadeCancelled) { try { fp.release() } catch (_: Exception) {} }
                _fadePlayer = null
                _fadeNextSong = null
                false
            }
            setOnCompletionListener { }
            setDataSource(url)
            prepareAsync()
        }
    }

    private fun runAggressiveFade(fp: MediaPlayer, nextSong: OnlineSong, targetIdx: Int) {
        val fadeMs = crossfadeMs.toLong()
        val stepMs = 50L
        val totalSteps = (fadeMs / stepMs).toInt()
        var step = 0

        CrashLogger.log("CROSSFADE", extra = "fadeStart: fadeMs=$fadeMs, steps=$totalSteps, title=${nextSong.title}")

        val fadeRun = object : Runnable {
            override fun run() {
                if (crossfadeCancelled || !_isCrossfading) return
                step++
                val progress = step.toFloat() / totalSteps

                // Aggressive linear crossfade
                val outVol = (1f - progress)
                val inVol = progress

                try {
                    mediaPlayer?.setVolume(outVol, outVol)
                    fp.setVolume(inVol, inVol)
                } catch (_: Exception) {}

                if (step < totalSteps) {
                    cfFadeRunnable = this
                    cfHandler.postDelayed(this, stepMs)
                } else {
                    // Hard swap - new song at full volume
                    try { fp.setVolume(1f, 1f) } catch (_: Exception) {}
                    try { mediaPlayer?.setVolume(0f, 0f) } catch (_: Exception) {}
                    finishCrossfade(fp, nextSong, targetIdx)
                }
            }
        }
        cfFadeRunnable = fadeRun
        cfHandler.postDelayed(fadeRun, stepMs)
    }

    private fun finishCrossfade(fp: MediaPlayer, nextSong: OnlineSong, targetIdx: Int) {
        if (crossfadeCancelled) return
        CrashLogger.log("CROSSFADE", extra = "complete: title=${nextSong.title}, idx=$targetIdx")
        _isCrossfading = false
        val oldPlayer = mediaPlayer
        mediaPlayer = fp
        _fadePlayer = null
        _fadeNextSong = null
        _fadeTargetIdx = -1
        _currentSong = nextSong
        queueIndex = targetIdx
        _isPlaying = true
        _isPreparing = false
        listeners.forEach { it.onSongChanged(nextSong) }
        listeners.forEach { it.onPlaybackStateChanged(true) }
        saveToHistory(nextSong)
        startProgressUpdates()
        // Schedule next crossfade
        mainHandler.postDelayed({ scheduleCrossfade() }, 500)
        // Release old player later
        mainHandler.postDelayed({ try { oldPlayer?.release() } catch (_: Exception) {} }, 1000)
    }

    private fun handleCompletion() {
        CrashLogger.log("PlayerState", extra = "handleCompletion: repeat=$repeatMode, hasNext=$hasNext, queueIndex=$queueIndex, queueSize=${queue.size}")
        if (_isPreparing) {
            CrashLogger.log("PlayerState", extra = "handleCompletion ignored - still preparing")
            return
        }
        when (repeatMode) {
            RepeatMode.ONE -> {
                val song = _currentSong ?: return
                val videoId = song.videoId
                if (videoId != null) {
                    val localPath = getLocalFilePath(videoId)
                    if (localPath != null) {
                        play(localPath, song)
                    } else {
                        playFromVideoId(videoId, song)
                    }
                } else {
                    playFromVideoId(song.id, song)
                }
            }
            RepeatMode.ALL -> {
                if (hasNext) {
                    playNext()
                } else {
                    queueIndex = -1
                    playNext()
                }
            }
            RepeatMode.OFF -> {
                if (hasNext) {
                    playNext()
                } else if (isAutoplayEnabled) {
                    autoplaySimilarSongs()
                }
            }
        }
    }

    private fun autoplaySimilarSongs() {
        val current = _currentSong ?: return
        CrashLogger.log("PlayerState", extra = "Autoplay: building personalized extension")

        val ctx = appContext ?: run { fallbackSearchSimilar(current); return }
        AppScope.scope.launch {
            // Smart path first: taste-based recommendations from the cloud profile.
            try {
                // Render's deployed image lacks /ai/* — divert AI traffic to the tunnel
                val base = ServerConfig.aiBaseUrl(ctx)
                val body = JSONObject().apply {
                    put("deviceId", SyncManager.deviceId(ctx))
                    put("limit", 8)
                    // never suggest songs this phone already has saved offline
                    put("downloaded", org.json.JSONArray(
                        OfflineDownloadManager.getDownloadedSongs(ctx).mapNotNull { it.videoId }))
                }.toString().toRequestBody("application/json; charset=utf-8".toMediaTypeOrNull()!!)
                val req = Request.Builder()
                    .url("$base/ai/recommend")
                    .header("ngrok-skip-browser-warning", "true")
                    .post(body).build()
                val resp = httpClient.newCall(req).execute()
                resp.use { r ->
                    val json = if (r.isSuccessful) JSONObject(r.body?.string() ?: "{}") else JSONObject()
                    val tracks = json.optJSONArray("tracks")
                    val appended = mutableListOf<Pair<String, OnlineSong>>()
                    if (tracks != null) {
                        for (i in 0 until minOf(tracks.length(), 8)) {
                            val t = tracks.getJSONObject(i)
                            val vid = t.optString("videoId")
                            val title = t.optString("title")
                            if (vid.isBlank() || title.isBlank()) continue
                            appended.add(vid to OnlineSong(
                                id = "yt_$vid", title = title,
                                artist = t.optString("artist", "Unknown"),
                                artworkUrl = t.optString("thumbnail"),
                                audioUrl = "",
                                durationMs = t.optLong("duration_s") * 1000,
                                source = "Autoplay", videoId = vid
                            ))
                        }
                    }
                    if (appended.isNotEmpty()) {
                        CrashLogger.log("PlayerState", extra = "Smart autoplay: added ${appended.size} personalized songs")
                        withContext(Dispatchers.Main) {
                            synchronized(this@PlayerState) {
                                queue.addAll(appended)
                                queueIndex = queue.size - appended.size - 1
                            }
                            listeners.forEach { it.onPlaybackStateChanged(true) }
                            playNext()
                        }
                        return@launch
                    }
                }
            } catch (e: Exception) {
                CrashLogger.log("PlayerState", extra = "Smart autoplay failed (${e.message}); trying offline shuffle")
                withContext(Dispatchers.Main) {
                    if (!offlineShuffle()) {
                        fallbackSearchSimilar(current)
                    }
                }
            }
        }
    }

    /**
     * Fully offline radio: shuffle downloaded songs that weren't played
     * recently. Returns false if there's nothing usable on the device.
     */
    @Synchronized private fun offlineShuffle(): Boolean {
        val ctx = appContext ?: return false
        try {
            val recentIds = ctx.getSharedPreferences("play_history", android.content.Context.MODE_PRIVATE)
                .getString("history_json", "")?.split("|||")
                ?.take(8)?.mapNotNull { it.split(":::").getOrNull(0) }?.toSet() ?: emptySet()

            val pool = OfflineDownloadManager.getDownloadedSongs(ctx)
                .filter { it.videoId == null || it.videoId !in recentIds }
                .ifEmpty { OfflineDownloadManager.getDownloadedSongs(ctx) }
            if (pool.isEmpty()) return false

            val newSongs = pool.shuffled().mapNotNull { d ->
                val vid = d.videoId ?: return@mapNotNull null
                val path = OfflineDownloadManager.getLocalFilePath(ctx, vid) ?: return@mapNotNull null
                vid to OnlineSong(d.id, d.title, d.artist, d.artworkUrl, path,
                    d.durationMs, "Offline", videoId = vid)
            }.ifEmpty { return false }

            queue.addAll(newSongs)
            queueIndex = queue.size - newSongs.size - 1
            CrashLogger.log("PlayerState", extra = "Offline autoplay: added ${newSongs.size} local songs")
            listeners.forEach { it.onPlaybackStateChanged(true) }
            playNext()
            return true
        } catch (e: Exception) {
            CrashLogger.log("PlayerState", extra = "offlineShuffle failed: ${e.message}")
            return false
        }
    }

    private fun fallbackSearchSimilar(current: OnlineSong) {
        val query = "${current.artist} ${current.title}"
        CrashLogger.log("PlayerState", extra = "Autoplay fallback: searching '${query}'")
        
        AppScope.scope.launch {
            try {
                val appCtx = appContext ?: return@launch
                val baseUrl = ServerConfig.getBaseUrl(appCtx)
                val searchUrl = "$baseUrl/search?q=${java.net.URLEncoder.encode(query, "UTF-8")}"
                val request = Request.Builder().url(searchUrl)
                    .header("ngrok-skip-browser-warning", "true")
                    .build()
                val response = httpClient.newCall(request).execute()
                val body = response.body?.string() ?: return@launch
                val json = JSONObject(body)
                val songsArray = json.optJSONArray("songs") ?: return@launch
                
                val newSongs = mutableListOf<Pair<String, OnlineSong>>()
                for (i in 0 until minOf(songsArray.length(), 10)) {
                    val obj = songsArray.getJSONObject(i)
                    val id = obj.optString("id", "")
                    val title = obj.optString("title", "")
                    val artist = obj.optString("artist", "Unknown")
                    val thumb = obj.optString("thumbnail", null)
                    if (id.isNotEmpty()) {
                        val song = OnlineSong(
                            id = "yt_$id", title = title, artist = artist,
                            artworkUrl = thumb, audioUrl = "",
                            durationMs = obj.optLong("duration", 0) * 1000,
                            source = "Autoplay", videoId = id
                        )
                        newSongs.add(id to song)
                    }
                }
                
                if (newSongs.isNotEmpty()) {
                    withContext(Dispatchers.Main) {
                        synchronized(this@PlayerState) {
                            queue.addAll(newSongs)
                            queueIndex = queue.size - newSongs.size - 1
                        }
                        CrashLogger.log("PlayerState", extra = "Autoplay: added ${newSongs.size} songs")
                        playNext()
                    }
                } else {
                    CrashLogger.log("PlayerState", extra = "Autoplay: no songs found for '$query'")
                    withContext(Dispatchers.Main) {
                        listeners.forEach { it.onPlaybackStateChanged(false) }
                    }
                }
            } catch (e: Exception) {
                CrashLogger.log("PlayerState", extra = "Autoplay failed: ${e.message}")
                withContext(Dispatchers.Main) {
                    listeners.forEach { it.onPlaybackStateChanged(false) }
                }
            }
        }
    }

    @Synchronized fun playNext() {
        if (!hasNext) return
        queueIndex++
        val (videoId, song) = queue[queueIndex]
        playFromVideoId(videoId, song)
    }

    @Synchronized fun playPrevious() {
        if (!hasPrevious) return
        queueIndex--
        val (videoId, song) = queue[queueIndex]
        playFromVideoId(videoId, song)
    }

    @Synchronized fun getCurrentQueue(): List<Pair<String, OnlineSong>> {
        return queue.toList()
    }

    fun getCurrentQueueIndex(): Int = queueIndex

    @Synchronized fun removeFromQueue(position: Int) {
        if (position < 0 || position >= queue.size) return
        queue.removeAt(position)
        if (position < queueIndex) {
            queueIndex--
        } else if (position == queueIndex) {
            if (queueIndex >= queue.size) {
                queueIndex = queue.size - 1
            }
        }
    }

    @Synchronized fun playFromQueue(position: Int) {
        if (position < 0 || position >= queue.size) return
        queueIndex = position
        val (videoId, song) = queue[queueIndex]
        playFromVideoId(videoId, song)
    }

    fun togglePlayPause() {
        mediaPlayer?.let {
            if (_isPreparing) return
            if (it.isPlaying) {
                it.pause()
                _isPlaying = false
                stopProgressUpdates()
                cancelCrossfade()
            } else {
                it.start()
                _isPlaying = true
                startProgressUpdates()
                scheduleCrossfade()
            }
            listeners.forEach { l -> l.onPlaybackStateChanged(_isPlaying) }
        }
    }

    fun seekTo(position: Int) {
        try {
            mediaPlayer?.seekTo(position)
            cancelCrossfade()
            if (_isPlaying) scheduleCrossfade()
        } catch (_: Exception) {}
    }

    fun release() {
        cancelCrossfade()
        cancelSleepTimer()
        stopProgressUpdates()
        releaseCurrentPlayer()
        _fadePlayer?.release()
        _fadePlayer = null
        _isPlaying = false
        _isPreparing = false
    }

    private fun startProgressUpdates() {
        progressHandler.removeCallbacksAndMessages(null)
        progressHandler.post(object : Runnable {
            override fun run() {
                if (_isPlaying) {
                    val pos = currentPosition
                    val dur = duration
                    listeners.forEach { it.onProgressUpdate(pos, dur) }
                    progressHandler.postDelayed(this, 500)
                }
            }
        })
    }

    private fun stopProgressUpdates() {
        progressHandler.removeCallbacksAndMessages(null)
    }
}
