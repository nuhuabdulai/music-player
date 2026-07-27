#!/usr/bin/env python3
import re

filepath = "/home/polymath/music-player/app/src/main/java/com/polymath/musicplayer/PlayerState.kt"
with open(filepath, 'r') as f:
    content = f.read()

# 1. Add _isCrossfading flag
old_cf_fields = "    private var cfTriggerRunnable: Runnable? = null\n    private var cfFadeRunnable: Runnable? = null\n    @Volatile private var crossfadeCancelled = true"
new_cf_fields = "    private var cfTriggerRunnable: Runnable? = null\n    private var cfFadeRunnable: Runnable? = null\n    @Volatile private var crossfadeCancelled = true\n    @Volatile private var _isCrossfading = false"
content = content.replace(old_cf_fields, new_cf_fields)

# 2. Fix onCompletion - don't kill crossfade
old_completion = """            setOnCompletionListener { mp ->
                CrashLogger.log("PlayerState", extra = "onCompletion fired: mp===mediaPlayer=${mp === mediaPlayer}, queueIndex=$queueIndex, queueSize=${queue.size}, hasNext=$hasNext")
                if (mp !== mediaPlayer && mp !== _fadePlayer) return@setOnCompletionListener
                if (mp === _fadePlayer) return@setOnCompletionListener
                _isPlaying = false
                listeners.forEach { l -> l.onPlaybackStateChanged(false) }
                stopProgressUpdates()
                cancelCrossfade()
                handleCompletion()
            }"""

new_completion = """            setOnCompletionListener { mp ->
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
            }"""
content = content.replace(old_completion, new_completion)

# 3. Replace entire crossfade implementation
# Find everything from "private var _fadePlayer" to the line before "private fun handleCompletion"
crossfade_start = content.find("    private var _fadePlayer: MediaPlayer? = null")
handle_completion_start = content.find("    private fun handleCompletion()")

if crossfade_start >= 0 and handle_completion_start >= 0:
    old_section = content[crossfade_start:handle_completion_start]

    new_section = """    private var _fadePlayer: MediaPlayer? = null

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

        val remaining = max(0L, (dur - currentPosition).toLong())
        val triggerDelay = max(0L, remaining - crossfadeMs)

        crossfadeCancelled = false
        cfTriggerRunnable = Runnable {
            if (crossfadeCancelled) return@Runnable
            CrashLogger.log("PlayerState", extra = "Crossfade TRIGGERED, pre-buffering next")
            preBufferNextForCrossfade()
        }
        cfHandler.postDelayed(cfTriggerRunnable!!, triggerDelay)
        CrashLogger.log("PlayerState", extra = "Crossfade scheduled: trigger in ${triggerDelay}ms, remaining=${remaining}ms")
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

    private fun preBufferNextForCrossfade() {
        if (crossfadeCancelled) return
        val targetIdx = resolveQueueIndex()
        if (targetIdx < 0 || targetIdx >= queue.size) { cancelCrossfade(); return }

        val (videoId, nextSong) = queue[targetIdx]
        CrashLogger.log("PlayerState", extra = "Crossfade pre-buffer: target=$targetIdx, title=${nextSong.title}")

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

        val fadePlayer = MediaPlayer()
        _fadePlayer = fadePlayer
        fadePlayer.apply {
            setAudioAttributes(AudioAttributes.Builder()
                .setUsage(AudioAttributes.USAGE_MEDIA)
                .setContentType(AudioAttributes.CONTENT_TYPE_MUSIC).build())
            setWakeMode(appContext, android.os.PowerManager.PARTIAL_WAKE_LOCK)
            setOnPreparedListener { fp ->
                if (crossfadeCancelled) { try { fp.release() } catch (_: Exception) {}; return@setOnPreparedListener }
                fp.setVolume(0f, 0f)
                fp.start()
                _isCrossfading = true
                CrashLogger.log("PlayerState", extra = "Crossfade PREPARED, starting fade")
                runAggressiveFade(fp, nextSong, targetIdx)
            }
            setOnErrorListener { fp, what, extra ->
                CrashLogger.logPlayer("crossfadePlayerError", error = "what=$what extra=$extra")
                _isCrossfading = false
                if (!crossfadeCancelled) { try { fp.release() } catch (_: Exception) {} }
                cancelCrossfade()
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

        val fadeRun = object : Runnable {
            override fun run() {
                if (crossfadeCancelled || !_isCrossfading) return
                step++
                val progress = step.toFloat() / totalSteps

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
        CrashLogger.log("PlayerState", extra = "Crossfade FINISHING: ${nextSong.title}")
        _isCrossfading = false
        val oldPlayer = mediaPlayer
        mediaPlayer = fp
        _fadePlayer = null
        _currentSong = nextSong
        queueIndex = targetIdx
        _isPlaying = true
        _isPreparing = false
        listeners.forEach { it.onSongChanged(nextSong) }
        listeners.forEach { it.onPlaybackStateChanged(true) }
        saveToHistory(nextSong)
        startProgressUpdates()
        mainHandler.postDelayed({ scheduleCrossfade() }, 500)
        mainHandler.postDelayed({ try { oldPlayer?.release() } catch (_: Exception) {} }, 1000)
        CrashLogger.log("PlayerState", extra = "Crossfade COMPLETE: ${nextSong.title}")
    }

"""
    content = content[:crossfade_start] + new_section + content[handle_completion_start:]

# 4. Fix resume() to schedule crossfade
old_resume = """    fun resume() {
        if (mediaPlayer != null && !_isPreparing) {
            CrashLogger.logPlayer("resume")
            mediaPlayer?.start()
            _isPlaying = true
            cancelCrossfade()
            listeners.forEach { it.onPlaybackStateChanged(true) }
            startProgressUpdates()
        }
    }"""

new_resume = """    fun resume() {
        if (mediaPlayer != null && !_isPreparing) {
            CrashLogger.logPlayer("resume")
            mediaPlayer?.start()
            _isPlaying = true
            listeners.forEach { it.onPlaybackStateChanged(true) }
            startProgressUpdates()
            scheduleCrossfade()
        }
    }"""
content = content.replace(old_resume, new_resume)

# 5. Fix seekTo to reschedule crossfade
old_seek = """    fun seekTo(position: Int) {
        cancelCrossfade()
        mediaPlayer?.seekTo(position)
    }"""

new_seek = """    fun seekTo(position: Int) {
        cancelCrossfade()
        mediaPlayer?.seekTo(position)
        if (_isPlaying) scheduleCrossfade()
    }"""
content = content.replace(old_seek, new_seek)

with open(filepath, 'w') as f:
    f.write(content)

print("Crossfade rewrite complete!")
