package com.polymath.musicplayer

import android.app.*
import android.content.ContentUris
import android.content.Intent
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.media.MediaPlayer
import android.net.Uri
import android.os.Binder
import android.os.Build
import android.os.IBinder
import android.provider.MediaStore
import android.support.v4.media.session.MediaSessionCompat
import android.support.v4.media.session.PlaybackStateCompat
import androidx.core.app.NotificationCompat
import java.util.Random

class MusicService : Service(), MediaPlayer.OnCompletionListener, AudioManager.OnAudioFocusChangeListener {

    private val binder = MusicBinder()
    private var mediaPlayer: MediaPlayer? = null
    private var audioManager: AudioManager? = null
    private var audioFocusRequest: AudioFocusRequest? = null
    private var mediaSession: MediaSessionCompat? = null

    val songs = mutableListOf<Song>()
    var currentIndex = -1
        private set
    var isShuffle = false
        private set
    var repeatMode = 0  // 0=off, 1=all, 2=one
        private set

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
        mediaSession = MediaSessionCompat(this, "MusicPlayer")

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
    }

    fun play(index: Int) {
        if (index < 0 || index >= songs.size) return
        currentIndex = index
        val song = songs[index]

        audioManager?.let { am ->
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                audioFocusRequest = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN)
                    .setAudioAttributes(
                        AudioAttributes.Builder()
                            .setUsage(AudioAttributes.USAGE_MEDIA)
                            .setContentType(AudioAttributes.CONTENT_TYPE_MUSIC)
                            .build()
                    )
                    .setOnAudioFocusChangeListener(this)
                    .build()
                am.requestAudioFocus(audioFocusRequest!!)
            } else {
                @Suppress("DEPRECATION")
                am.requestAudioFocus(this, AudioManager.STREAM_MUSIC, AudioManager.AUDIOFOCUS_GAIN)
            }
        }

        mediaPlayer?.release()
        mediaPlayer = MediaPlayer().apply {
            setAudioAttributes(
                AudioAttributes.Builder()
                    .setUsage(AudioAttributes.USAGE_MEDIA)
                    .setContentType(AudioAttributes.CONTENT_TYPE_MUSIC)
                    .build()
            )
            setDataSource(applicationContext, song.contentUri)
            prepare()
            start()
            setOnCompletionListener(this@MusicService)
        }

        listener?.onSongChanged(song)
        listener?.onPlaybackStateChanged(true)
        startForeground(NOTIFICATION_ID, buildNotification())
        updateMediaSession()
    }

    fun togglePlayPause() {
        mediaPlayer?.let {
            if (it.isPlaying) {
                it.pause()
                listener?.onPlaybackStateChanged(false)
            } else {
                it.start()
                listener?.onPlaybackStateChanged(true)
            }
            updateNotification()
            updateMediaSession()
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
        mediaPlayer?.seekTo(position)
        updateMediaSession()
    }

    fun toggleShuffle() {
        isShuffle = !isShuffle
    }

    fun toggleRepeat() {
        repeatMode = (repeatMode + 1) % 3
    }

    fun currentPosition(): Int = mediaPlayer?.currentPosition ?: 0
    fun duration(): Int = mediaPlayer?.duration ?: 0
    fun isPlaying(): Boolean = mediaPlayer?.isPlaying ?: false

    fun getAlbumArtUri(): Uri? {
        if (currentIndex < 0 || currentIndex >= songs.size) return null
        return songs[currentIndex].albumArtUri
    }

    override fun onCompletion(mp: MediaPlayer?) {
        when (repeatMode) {
            2 -> play(currentIndex) // repeat one
            1 -> next()             // repeat all
            0 -> {
                if (currentIndex < songs.size - 1) next()
                else {
                    listener?.onPlaybackStateChanged(false)
                    updateNotification()
                }
            }
        }
    }

    override fun onAudioFocusChange(focusChange: Int) {
        when (focusChange) {
            AudioManager.AUDIOFOCUS_LOSS -> {
                mediaPlayer?.pause()
                listener?.onPlaybackStateChanged(false)
            }
            AudioManager.AUDIOFOCUS_LOSS_TRANSIENT -> {
                mediaPlayer?.pause()
            }
            AudioManager.AUDIOFOCUS_GAIN -> {
                mediaPlayer?.start()
                listener?.onPlaybackStateChanged(true)
            }
        }
    }

    private fun buildNotification(): Notification {
        val song = if (currentIndex >= 0 && currentIndex < songs.size) songs[currentIndex] else null

        val playPauseAction = NotificationCompat.Action(
            if (isPlaying()) R.drawable.ic_pause else R.drawable.ic_play,
            if (isPlaying()) "Pause" else "Play",
            buildPlaybackPendingIntent(if (isPlaying()) ACTION_PAUSE else ACTION_PLAY)
        )
        val prevAction = NotificationCompat.Action(R.drawable.ic_skip_previous, "Prev", buildPlaybackPendingIntent(ACTION_PREV))
        val nextAction = NotificationCompat.Action(R.drawable.ic_skip_next, "Next", buildPlaybackPendingIntent(ACTION_NEXT))

        val pendingIntent = PendingIntent.getActivity(
            this, 0,
            Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_IMMUTABLE
        )

        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setContentTitle(song?.title ?: "No Song")
            .setContentText(song?.artist ?: "Unknown")
            .setSmallIcon(R.drawable.ic_music_note)
            .setContentIntent(pendingIntent)
            .setOngoing(true)
            .addAction(prevAction)
            .addAction(playPauseAction)
            .addAction(nextAction)
            .setStyle(
                androidx.media.app.NotificationCompat.MediaStyle()
                    .setMediaSession(mediaSession?.sessionToken)
                    .setShowActionsInCompactView(0, 1, 2)
            )
            .build()
    }

    private fun updateNotification() {
        val nm = getSystemService(NotificationManager::class.java)
        nm.notify(NOTIFICATION_ID, buildNotification())
    }

    private fun updateMediaSession() {
        val state = PlaybackStateCompat.Builder()
            .setActions(
                PlaybackStateCompat.ACTION_PLAY or
                        PlaybackStateCompat.ACTION_PAUSE or
                        PlaybackStateCompat.ACTION_SKIP_TO_NEXT or
                        PlaybackStateCompat.ACTION_SKIP_TO_PREVIOUS or
                        PlaybackStateCompat.ACTION_SEEK_TO
            )
            .setState(
                if (isPlaying()) PlaybackStateCompat.STATE_PLAYING else PlaybackStateCompat.STATE_PAUSED,
                currentPosition().toLong(), 1f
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
            ACTION_PLAY -> togglePlayPause()
            ACTION_PAUSE -> togglePlayPause()
            ACTION_NEXT -> next()
            ACTION_PREV -> previous()
        }
        return START_NOT_STICKY
    }

    override fun onDestroy() {
        super.onDestroy()
        mediaPlayer?.release()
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
