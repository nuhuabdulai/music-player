package com.polymath.musicplayer

import android.Manifest
import android.content.ComponentName
import android.content.Intent
import android.content.ServiceConnection
import android.content.pm.PackageManager
import android.graphics.BitmapFactory
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.view.Menu
import android.view.MenuItem
import android.widget.ImageButton
import android.widget.ImageView
import android.widget.SeekBar
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import androidx.appcompat.widget.Toolbar
import androidx.core.app.ActivityCompat
import androidx.palette.graphics.Palette

class MainActivity : AppCompatActivity(), MusicService.OnSongChangedListener {

    private var musicService: MusicService? = null
    private var bound = false
    private val handler = Handler(Looper.getMainLooper())

    private lateinit var albumArt: ImageView
    private lateinit var songTitle: TextView
    private lateinit var songArtist: TextView
    private lateinit var seekBar: SeekBar
    private lateinit var currentTime: TextView
    private lateinit var totalTime: TextView
    private lateinit var playBtn: ImageButton
    private lateinit var nextBtn: ImageButton
    private lateinit var prevBtn: ImageButton
    private lateinit var shuffleBtn: ImageButton
    private lateinit var repeatBtn: ImageButton

    private val connection = object : ServiceConnection {
        override fun onServiceConnected(name: ComponentName?, service: IBinder?) {
            val binder = service as MusicService.MusicBinder
            musicService = binder.getService()
            musicService?.setListener(this@MainActivity)
            bound = true
            checkPermissionAndLoad()
        }

        override fun onServiceDisconnected(name: ComponentName?) {
            bound = false
        }
    }

    private val updateRunnable = object : Runnable {
        override fun run() {
            musicService?.let { svc ->
                val pos = svc.currentPosition()
                val dur = svc.duration()
                seekBar.max = dur
                seekBar.progress = pos
                currentTime.text = formatTime(pos)
                totalTime.text = formatTime(dur)
            }
            handler.postDelayed(this, 500)
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)

        val toolbar = findViewById<Toolbar>(R.id.toolbar)
        setSupportActionBar(toolbar)

        albumArt = findViewById(R.id.albumArt)
        songTitle = findViewById(R.id.songTitle)
        songArtist = findViewById(R.id.songArtist)
        seekBar = findViewById(R.id.seekBar)
        currentTime = findViewById(R.id.currentTime)
        totalTime = findViewById(R.id.totalTime)
        playBtn = findViewById(R.id.playBtn)
        nextBtn = findViewById(R.id.nextBtn)
        prevBtn = findViewById(R.id.prevBtn)
        shuffleBtn = findViewById(R.id.shuffleBtn)
        repeatBtn = findViewById(R.id.repeatBtn)

        playBtn.setOnClickListener { musicService?.togglePlayPause() }
        nextBtn.setOnClickListener { musicService?.next() }
        prevBtn.setOnClickListener { musicService?.previous() }
        shuffleBtn.setOnClickListener {
            musicService?.toggleShuffle()
            updateShuffleButton()
        }
        repeatBtn.setOnClickListener {
            musicService?.toggleRepeat()
            updateRepeatButton()
        }

        seekBar.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(sb: SeekBar?, progress: Int, fromUser: Boolean) {
                if (fromUser) musicService?.seekTo(progress)
            }
            override fun onStartTrackingTouch(sb: SeekBar?) {}
            override fun onStopTrackingTouch(sb: SeekBar?) {}
        })

        Intent(this, MusicService::class.java).also { intent ->
            startService(intent)
            bindService(intent, connection, BIND_AUTO_CREATE)
        }
    }

    private fun checkPermissionAndLoad() {
        val perm = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            Manifest.permission.READ_MEDIA_AUDIO
        } else {
            Manifest.permission.READ_EXTERNAL_STORAGE
        }

        if (ActivityCompat.checkSelfPermission(this, perm) == PackageManager.PERMISSION_GRANTED) {
            loadMusic()
        } else {
            ActivityCompat.requestPermissions(this, arrayOf(perm), 100)
        }
    }

    override fun onRequestPermissionsResult(code: Int, perms: Array<out String>, results: IntArray) {
        super.onRequestPermissionsResult(code, perms, results)
        if (code == 100) {
            if (results.isNotEmpty() && results[0] == PackageManager.PERMISSION_GRANTED) {
                loadMusic()
            } else {
                Toast.makeText(this, "Permission required to read music files", Toast.LENGTH_LONG).show()
            }
        }
    }

    private fun loadMusic() {
        musicService?.loadSongs()
        val songs = musicService?.songs
        if (songs != null && songs.isNotEmpty()) {
            musicService?.play(0)
        } else {
            Toast.makeText(this, "No music files found on device", Toast.LENGTH_LONG).show()
        }
    }

    override fun onSongChanged(song: Song?) {
        song?.let {
            songTitle.text = it.title
            songArtist.text = it.artist
            songTitle.isSelected = true

            try {
                val inputStream = contentResolver.openInputStream(it.albumArtUri)
                if (inputStream != null) {
                    val bitmap = BitmapFactory.decodeStream(inputStream)
                    inputStream.close()
                    albumArt.setImageBitmap(bitmap)
                    Palette.from(bitmap).generate { palette ->
                        palette?.darkVibrantSwatch?.rgb?.let { color ->
                            window.decorView.setBackgroundColor(color)
                        }
                    }
                } else {
                    albumArt.setImageResource(R.drawable.ic_music_note)
                }
            } catch (e: Exception) {
                albumArt.setImageResource(R.drawable.ic_music_note)
            }

            playBtn.setImageResource(R.drawable.ic_pause)
            updateShuffleButton()
            updateRepeatButton()
        }
    }

    override fun onPlaybackStateChanged(isPlaying: Boolean) {
        playBtn.setImageResource(if (isPlaying) R.drawable.ic_pause else R.drawable.ic_play)
    }

    private fun updateShuffleButton() {
        val isShuffle = musicService?.isShuffle ?: false
        shuffleBtn.alpha = if (isShuffle) 1.0f else 0.4f
    }

    private fun updateRepeatButton() {
        val mode = musicService?.repeatMode ?: 0
        repeatBtn.alpha = if (mode > 0) 1.0f else 0.4f
        repeatBtn.setImageResource(
            if (mode == 2) R.drawable.ic_repeat_one else R.drawable.ic_repeat
        )
    }

    private fun formatTime(ms: Int) = UiUtils.formatTime(ms)

    override fun onResume() {
        super.onResume()
        handler.post(updateRunnable)
    }

    override fun onPause() {
        super.onPause()
        handler.removeCallbacks(updateRunnable)
    }

    override fun onDestroy() {
        super.onDestroy()
        if (bound) {
            unbindService(connection)
            bound = false
        }
    }

    override fun onCreateOptionsMenu(menu: Menu): Boolean {
        menuInflater.inflate(R.menu.main_menu, menu)
        return true
    }

    override fun onOptionsItemSelected(item: MenuItem): Boolean {
        return when (item.itemId) {
            R.id.action_discover -> {
                startActivity(Intent(this, OnlineMusicActivity::class.java))
                true
            }
            else -> super.onOptionsItemSelected(item)
        }
    }
}
