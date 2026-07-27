#!/usr/bin/env python3
filepath = "/home/polymath/music-player/app/src/main/java/com/polymath/musicplayer/PlayerState.kt"
with open(filepath, 'r') as f:
    content = f.read()

# Replace the entire crossfade section
crossfade_start = content.find("    private var _fadePlayer: MediaPlayer? = null")
handle_completion_start = content.find("    private fun handleCompletion()")

if crossfade_start < 0 or handle_completion_start < 0:
    print(f"ERROR: Could not find markers. crossfade_start={crossfade_start}, handle_completion_start={handle_completion_start}")
    exit(1)

old_section = content[crossfade_start:handle_completion_start]

new_section = """    private var _fadePlayer: MediaPlayer? = null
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

        CrashLogger.logPlayer("crossfadeFadeStart", extra = "fadeMs=$fadeMs, totalSteps=$totalSteps, title=${nextSong.title}")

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
        CrashLogger.logPlayer("crossfadeComplete", extra = "title=${nextSong.title}, idx=$targetIdx")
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

"""
content = content[:crossfade_start] + new_section + content[handle_completion_start:]

# Fix resume() - reschedule crossfade after resume
old_resume = """    fun resume() {
        if (mediaPlayer != null && !_isPreparing) {
            CrashLogger.logPlayer("resume")
            mediaPlayer?.start()
            _isPlaying = true
            listeners.forEach { it.onPlaybackStateChanged(true) }
            startProgressUpdates()
            scheduleCrossfade()
        }
    }"""
# Already correct, just verify
if "scheduleCrossfade()" not in content.split("fun resume()")[1].split("}")[0] if "fun resume()" in content else "NOPE":
    content = content.replace(old_resume, """    fun resume() {
        if (mediaPlayer != null && !_isPreparing) {
            CrashLogger.logPlayer("resume")
            mediaPlayer?.start()
            _isPlaying = true
            listeners.forEach { it.onPlaybackStateChanged(true) }
            startProgressUpdates()
            scheduleCrossfade()
        }
    }""")

with open(filepath, 'w') as f:
    f.write(content)

print("Crossfade v2 rewrite complete!")
