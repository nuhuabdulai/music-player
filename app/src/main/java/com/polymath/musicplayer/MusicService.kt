package com.polymath.musicplayer

import android.app.*
import android.content.ContentUris
import android.content.Intent
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.net.Uri
import android.os.Binder
import com.polymath.musicplayer.model.OnlineSong
import android.os.Build
import android.os.IBinder
import android.provider.MediaStore
import android.support.v4.media.MediaMetadataCompat
import android.support.v4.media.session.MediaSessionCompat
import android.support.v4.media.session.PlaybackStateCompat
import androidx.core.app.NotificationCompat
import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import androidx.media3.exoplayer.ExoPlayer
import java.util.Random

class MusicService : Service(), AudioManager.OnAudioFocusChangeListener, PlayerState.Listener {

    private val binder = MusicBinder()
    private var player: ExoPlayer? = null
    private var audioManager: AudioManager? = null
    private var audioFocusRequest: AudioFocusRequest? = null
    private var mediaSession: MediaSessionCompat? = null

    val songs = mutableListOf<Song>()
    var currentIndex = -1
        private set

    val isShuffle: Boolean
        get() = player?.shuffleModeEnabled ?: false
    val repeatMode: Int
        get() = when (player?.repeatMode) {
            Player.REPEAT_MODE_ONE -> 2
            Player.REPEAT_MODE_ALL -> 1
            else -> 0
        }

    private val random = Random()
    @Volatile private var listener: OnSongChangedListener? = null

    interface OnSongChangedListener {
        fun onSongChanged(song: Song?)
        fun onPlaybackStateChanged(isPlaying: Boolean)
    }

    inner class MusicBinder : Binder() {
        fun getService(): MusicService = this@MusicService
    }

    override fun onBind(intent: Intent?): IBinder = binder

    override fun onCreate() {
        super.onCreate()
        audioManager = getSystemService(AUDIO_SERVICE) as AudioManager
        mediaSession = MediaSessionCompat(this, "MusicPlayer").apply {
            // Without this, Bluetooth/lockscreen/headset media keys are dropped
            setCallback(object : MediaSessionCompat.Callback() {
                override fun onPlay() { handlePlayPause() }
                override fun onPause() { handlePlayPause() }
                override fun onSkipToNext() { route({ PlayerState.playNext() }) { next() } }
                override fun onSkipToPrevious() { route({ PlayerState.playPrevious() }) { previous() } }
                override fun onSeekTo(pos: Long) {
                    if (PlayerState.currentSong != null) PlayerState.seekTo(pos.toInt())
                    else seekTo(pos.toInt())
                }
                override fun onStop() { shutdownCompletely() }
            })
            isActive = true
        }
        PlayerState.addListener(this)

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val channel = NotificationChannel(
                CHANNEL_ID, "Music Playback",
                NotificationManager.IMPORTANCE_LOW
            )
            val nm = getSystemService(NotificationManager::class.java)
            nm.createNotificationChannel(channel)
        }
    }

    fun setListener(l: OnSongChangedListener) { listener = l }

    @androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
    private fun ensurePlayer(): ExoPlayer {
        player?.let { return it }
        val p = ExoPlayer.Builder(this)
            .setSeekBackIncrementMs(5000)
            .setSeekForwardIncrementMs(5000)
            .build()
        p.addListener(object : Player.Listener {
            override fun onIsPlayingChanged(isPlaying: Boolean) {
                listener?.onPlaybackStateChanged(isPlaying)
                updateNotification()
                updateMediaSession()
            }

            override fun onMediaItemTransition(mediaItem: MediaItem?, reason: Int) {
                if (reason == Player.MEDIA_ITEM_TRANSITION_REASON_AUTO) {
                    currentIndex = player?.currentMediaItemIndex ?: -1
                    listener?.onSongChanged(currentSong())
                    startForeground(NOTIFICATION_ID, buildNotification())
                    updateMediaSession()
                }
            }

            override fun onPlaybackStateChanged(playbackState: Int) {
                if (playbackState == Player.STATE_ENDED &&
                    player?.repeatMode == Player.REPEAT_MODE_OFF
                ) {
                    listener?.onPlaybackStateChanged(false)
                    updateNotification()
                }
                updateMediaSession()
            }
        })
        player = p
        return p
    }

    fun loadSongs() {
        songs.clear()
        val projection = arrayOf(
            MediaStore.Audio.Media._ID,
            MediaStore.Audio.Media.TITLE,
            MediaStore.Audio.Media.ARTIST,
            MediaStore.Audio.Media.ALBUM_ID,
            MediaStore.Audio.Media.DURATION
        )
        val selection = "${MediaStore.Audio.Media.IS_MUSIC} != 0"
        val sortOrder = "${MediaStore.Audio.Media.TITLE} ASC"

        contentResolver.query(
            MediaStore.Audio.Media.EXTERNAL_CONTENT_URI,
            projection, selection, null, sortOrder
        )?.use { cursor ->
            val idCol = cursor.getColumnIndexOrThrow(MediaStore.Audio.Media._ID)
            val titleCol = cursor.getColumnIndexOrThrow(MediaStore.Audio.Media.TITLE)
            val artistCol = cursor.getColumnIndexOrThrow(MediaStore.Audio.Media.ARTIST)
            val albumCol = cursor.getColumnIndexOrThrow(MediaStore.Audio.Media.ALBUM_ID)
            val durCol = cursor.getColumnIndexOrThrow(MediaStore.Audio.Media.DURATION)

            while (cursor.moveToNext()) {
                val id = cursor.getLong(idCol)
                val title = cursor.getString(titleCol) ?: "Unknown"
                val artist = cursor.getString(artistCol) ?: "Unknown"
                val albumId = cursor.getLong(albumCol)
                val duration = cursor.getLong(durCol)

                val artUri = ContentUris.withAppendedId(
                    Uri.parse("content://media/external/audio/albumart"), albumId
                )
                val contentUri = ContentUris.withAppendedId(
                    MediaStore.Audio.Media.EXTERNAL_CONTENT_URI, id
                )

                songs.add(Song(id, title, artist, artUri, contentUri, duration))
            }
        }

        val items = songs.map { MediaItem.fromUri(it.contentUri) }
        val p = ensurePlayer()
        p.setMediaItems(items)
        p.prepare()
    }

    fun play(index: Int) {
        if (index < 0 || index >= songs.size) return
        val p = ensurePlayer()
        requestAudioFocus()

        currentIndex = index
        if (p.currentMediaItemIndex != index) p.seekTo(index, 0)
        p.play()

        listener?.onSongChanged(currentSong())
        listener?.onPlaybackStateChanged(true)
        startForeground(NOTIFICATION_ID, buildNotification())
        updateMediaSession()
    }

    fun currentSong(): Song? =
        if (currentIndex in songs.indices) songs[currentIndex] else null

    private fun requestAudioFocus() {
        audioManager?.let { am ->
            if (audioFocusRequest == null) {
                audioFocusRequest = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN)
                    .setAudioAttributes(
                        android.media.AudioAttributes.Builder()
                            .setUsage(android.media.AudioAttributes.USAGE_MEDIA)
                            .setContentType(android.media.AudioAttributes.CONTENT_TYPE_MUSIC)
                            .build()
                    )
                    .setOnAudioFocusChangeListener(this)
                    .build()
            }
            am.requestAudioFocus(audioFocusRequest!!)
        }
    }

    fun togglePlayPause() {
        player?.let {
            if (it.isPlaying) it.pause() else it.play()
        }
    }

    fun next() {
        if (songs.isEmpty()) return
        val nextIndex = if (isShuffle) {
            random.nextInt(songs.size)
        } else {
            (currentIndex + 1) % songs.size
        }
        play(nextIndex)
    }

    fun previous() {
        if (songs.isEmpty()) return
        val prevIndex = if (isShuffle) {
            random.nextInt(songs.size)
        } else {
            if (currentIndex - 1 < 0) songs.size - 1 else currentIndex - 1
        }
        play(prevIndex)
    }

    fun seekTo(position: Int) {
        player?.seekTo(position.toLong())
        updateMediaSession()
    }

    fun toggleShuffle() {
        player?.let { it.shuffleModeEnabled = !it.shuffleModeEnabled }
    }

    fun toggleRepeat() {
        player?.let {
            it.repeatMode = when (it.repeatMode) {
                Player.REPEAT_MODE_OFF -> Player.REPEAT_MODE_ALL
                Player.REPEAT_MODE_ALL -> Player.REPEAT_MODE_ONE
                else -> Player.REPEAT_MODE_OFF
            }
        }
    }

    fun currentPosition(): Int = (player?.currentPosition ?: 0L).toInt()
    fun duration(): Int = (player?.duration?.takeIf { it > 0 } ?: 0L).toInt()
    fun isPlaying(): Boolean = player?.isPlaying ?: false

    fun getAlbumArtUri(): Uri? = currentSong()?.albumArtUri

    override fun onAudioFocusChange(focusChange: Int) {
        when (focusChange) {
            AudioManager.AUDIOFOCUS_LOSS -> player?.pause()
            AudioManager.AUDIOFOCUS_LOSS_TRANSIENT -> player?.pause()
            AudioManager.AUDIOFOCUS_GAIN -> {
                if (player?.playbackState != Player.STATE_IDLE) player?.play()
                listener?.onPlaybackStateChanged(player?.isPlaying ?: false)
            }
        }
    }

    private fun buildNotification(): Notification {
        val localSong = currentSong()
        val online = PlayerState.currentSong
        val playing = if (online != null) PlayerState.isPlaying else isPlaying()
        val title = online?.title ?: localSong?.title ?: "No Song"
        val artist = online?.artist ?: localSong?.artist ?: "Unknown"

        val playPauseAction = NotificationCompat.Action(
            if (playing) R.drawable.ic_pause else R.drawable.ic_play,
            if (playing) "Pause" else "Play",
            buildPlaybackPendingIntent(if (playing) ACTION_PAUSE else ACTION_PLAY)
        )
        val prevAction = NotificationCompat.Action(R.drawable.ic_skip_previous, "Prev", buildPlaybackPendingIntent(ACTION_PREV))
        val nextAction = NotificationCompat.Action(R.drawable.ic_skip_next, "Next", buildPlaybackPendingIntent(ACTION_NEXT))
        val closeAction = NotificationCompat.Action(R.drawable.ic_close, "Close", buildPlaybackPendingIntent(ACTION_CLOSE))

        val pendingIntent = PendingIntent.getActivity(
            this, 0,
            Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_IMMUTABLE
        )

        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setContentTitle(title)
            .setContentText(artist)
            .setSmallIcon(R.drawable.ic_music_note)
            .setContentIntent(pendingIntent)
            .setOngoing(true)
            .addAction(prevAction)
            .addAction(playPauseAction)
            .addAction(nextAction)
            .addAction(closeAction)
            .setOnlyAlertOnce(true)
            .setStyle(
                androidx.media.app.NotificationCompat.MediaStyle()
                    .setMediaSession(mediaSession?.sessionToken)
                    // compact row shows the exit button too; Prev lives in expanded view
                    .setShowActionsInCompactView(1, 2, 3)
            )
            .build()
    }

    private fun updateNotification() {
        val nm = getSystemService(NotificationManager::class.java)
        nm.notify(NOTIFICATION_ID, buildNotification())
    }

    private fun updateMediaSession() {
        val online = PlayerState.currentSong
        val localSong = currentSong()
        val activeOnline = online != null

        // Metadata — drives lockscreen art/title and external displays
        val metadata = MediaMetadataCompat.Builder()
            .putString(
                MediaMetadataCompat.METADATA_KEY_TITLE,
                online?.title ?: localSong?.title ?: "No Song"
            )
            .putString(
                MediaMetadataCompat.METADATA_KEY_ARTIST,
                online?.artist ?: localSong?.artist ?: "Unknown"
            )
            .apply {
                if (online?.artworkUrl != null) {
                    putString(MediaMetadataCompat.METADATA_KEY_ART_URI, online.artworkUrl)
                }
                if (localSong != null && !activeOnline) {
                    putString(MediaMetadataCompat.METADATA_KEY_ART_URI, localSong.albumArtUri.toString())
                }
            }
            .putLong(
                MediaMetadataCompat.METADATA_KEY_DURATION,
                if (activeOnline) (online?.durationMs ?: 0L) else duration().toLong()
            )
            .build()
        mediaSession?.setMetadata(metadata)

        val playing = if (activeOnline) PlayerState.isPlaying else isPlaying()
        val state = PlaybackStateCompat.Builder()
            .setActions(
                PlaybackStateCompat.ACTION_PLAY or
                        PlaybackStateCompat.ACTION_PAUSE or
                        PlaybackStateCompat.ACTION_SKIP_TO_NEXT or
                        PlaybackStateCompat.ACTION_SKIP_TO_PREVIOUS or
                        PlaybackStateCompat.ACTION_SEEK_TO
            )
            .setState(
                if (playing) PlaybackStateCompat.STATE_PLAYING else PlaybackStateCompat.STATE_PAUSED,
                (if (activeOnline) PlayerState.currentPosition else currentPosition()).toLong(),
                if (playing) 1f else 0f
            )
            .build()
        mediaSession?.setPlaybackState(state)
    }

    private fun buildPlaybackPendingIntent(action: String): PendingIntent {
        val intent = Intent(this, MusicService::class.java).apply { this.action = action }
        return PendingIntent.getService(
            this, action.hashCode(), intent, PendingIntent.FLAG_IMMUTABLE
        )
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_PLAY, ACTION_PAUSE -> handlePlayPause()
            ACTION_NEXT -> route({ PlayerState.playNext() }) { next() }
            ACTION_PREV -> route({ PlayerState.playPrevious() }) { previous() }
            ACTION_CLOSE -> shutdownCompletely()
        }
        return START_NOT_STICKY
    }

    /** Notification ✕ / media-session stop: kill playback and the service entirely. */
    private fun shutdownCompletely() {
        try {
            if (PlayerState.currentSong != null || PlayerState.isPlaying) PlayerState.stopAll()
        } catch (_: Exception) {}
        try { player?.stop() } catch (_: Exception) {}
        player?.release()
        player = null
        stopForeground(STOP_FOREGROUND_REMOVE)
        stopSelf()
    }

    /** Online songs are driven by PlayerState, local files by the ExoPlayer here. */
    private fun handlePlayPause() = route({ PlayerState.togglePlayPause() }) { togglePlayPause() }

    private inline fun route(onlineAction: () -> Unit, localAction: () -> Unit) {
        if (PlayerState.currentSong != null) onlineAction() else localAction()
    }

    // ---- PlayerState.Listener: keep notification/session in sync during ONLINE playback ----

    override fun onSongChanged(song: OnlineSong?) {
        if (song != null && PlayerState.currentSong != null) {
            startForeground(NOTIFICATION_ID, buildNotification())
            updateMediaSession()
        }
    }

    override fun onPlaybackStateChanged(isPlaying: Boolean) {
        if (PlayerState.currentSong != null) {
            // Online playback (from PlayerState) — refresh media controls
            updateNotification()
            updateMediaSession()
        } else {
            // Local playback — forward to the bound activity listener
            listener?.onPlaybackStateChanged(isPlaying)
        }
    }

    override fun onProgressUpdate(position: Int, duration: Int) {
        if (PlayerState.isPlaying) updateMediaSession()
    }

    override fun onTaskRemoved(rootIntent: Intent?) {
        super.onTaskRemoved(rootIntent)
        // User cleared the app from recents — they want OUT. Stop music and
        // tear everything down (this app's users expect exit = exit).
        shutdownCompletely()
    }

    override fun onDestroy() {
        super.onDestroy()
        PlayerState.removeListener(this)
        player?.release()
        player = null
        mediaSession?.release()
        audioFocusRequest?.let { audioManager?.abandonAudioFocusRequest(it) }
    }

    companion object {
        const val CHANNEL_ID = "music_playback"
        const val NOTIFICATION_ID = 1
        const val ACTION_PLAY = "com.polymath.musicplayer.PLAY"
        const val ACTION_PAUSE = "com.polymath.musicplayer.PAUSE"
        const val ACTION_NEXT = "com.polymath.musicplayer.NEXT"
        const val ACTION_PREV = "com.polymath.musicplayer.PREV"
        const val ACTION_CLOSE = "com.polymath.musicplayer.CLOSE"
    }
}

data class Song(
    val id: Long,
    val title: String,
    val artist: String,
    val albumArtUri: Uri,
    val contentUri: Uri,
    val duration: Long
)
