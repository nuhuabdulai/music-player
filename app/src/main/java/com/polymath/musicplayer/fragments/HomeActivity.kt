package com.polymath.musicplayer.fragments

import android.content.ComponentName
import android.content.Intent
import android.content.ServiceConnection
import android.graphics.BitmapFactory
import android.os.Bundle
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.view.MotionEvent
import android.view.View
import android.view.animation.DecelerateInterpolator
import android.widget.ImageButton
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity
import androidx.fragment.app.Fragment
import com.bumptech.glide.Glide
import com.google.android.material.bottomnavigation.BottomNavigationView
import com.polymath.musicplayer.MusicService
import com.polymath.musicplayer.NowPlayingActivity
import com.polymath.musicplayer.PlayerState
import com.polymath.musicplayer.OfflineDownloadManager
import com.polymath.musicplayer.R
import com.polymath.musicplayer.Song
import com.polymath.musicplayer.model.OnlineSong
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch

class HomeActivity : AppCompatActivity(), PlayerState.Listener, MusicService.OnSongChangedListener {

    private lateinit var bottomNav: BottomNavigationView
    private lateinit var miniPlayerBar: LinearLayout
    private lateinit var miniBarArtist: TextView
    private lateinit var miniBarArt: ImageView
    private lateinit var miniBarPlayPause: ImageButton
    private lateinit var miniBarNext: ImageButton
    private lateinit var miniBarProgress: ProgressBar
    private lateinit var miniBarDownloadProgress: ProgressBar

    private lateinit var downloadProgressCard: LinearLayout
    private lateinit var downloadStatusText: TextView
    private lateinit var downloadProgressBar: ProgressBar
    private lateinit var downloadPercentText: TextView

    private val handler = Handler(Looper.getMainLooper())
    private var lastSongId: String? = null

    private var musicService: MusicService? = null
    private var bound = false

    private val connection = object : ServiceConnection {
        override fun onServiceConnected(name: ComponentName?, service: IBinder?) {
            val binder = service as? MusicService.MusicBinder ?: return
            musicService = binder.getService()
            musicService?.setListener(this@HomeActivity)
            bound = true
        }
        override fun onServiceDisconnected(name: ComponentName?) {
            musicService = null
            bound = false
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        com.polymath.musicplayer.CrashLogger.init(this)
        com.polymath.musicplayer.AppUpdater.maybeCheckForUpdate(this)
        com.polymath.musicplayer.SyncManager.syncNow(this)
        Thread { com.polymath.musicplayer.EqManager.apply(this, com.polymath.musicplayer.EqManager.load(this)) }.start()
        setContentView(R.layout.activity_home)

        bottomNav = findViewById(R.id.bottomNav)
        miniPlayerBar = findViewById(R.id.miniPlayerBar)
        miniBarArtist = findViewById(R.id.miniBarArtist)
        miniBarArt = findViewById(R.id.miniBarArt)
        miniBarPlayPause = findViewById(R.id.miniBarPlayPause)
        miniBarNext = findViewById(R.id.miniBarNext)
        miniBarProgress = findViewById(R.id.miniBarProgress)
        miniBarDownloadProgress = findViewById(R.id.miniBarDownloadProgress)

        downloadProgressCard = findViewById(R.id.downloadProgressCard)
        downloadStatusText = findViewById(R.id.downloadStatusText)
        downloadProgressBar = findViewById(R.id.downloadProgressBar)
        downloadPercentText = findViewById(R.id.downloadPercentText)

        OfflineDownloadManager.addDownloadListener(downloadListener)

        miniBarPlayPause.setOnClickListener {
            if (PlayerState.currentSong != null) {
                PlayerState.togglePlayPause()
            } else {
                musicService?.togglePlayPause()
            }
            bounce(it)
        }

        miniBarNext.setOnClickListener {
            if (PlayerState.currentSong != null) {
                PlayerState.playNext()
            } else {
                musicService?.next()
            }
            bounce(it)
        }

        fun openNowPlaying() {
            if (PlayerState.currentSong != null || musicService?.currentSong() != null) {
                miniPlayerBar.animate()
                    .translationY(200f).alpha(0f).setDuration(200)
                    .withEndAction {
                        startActivity(Intent(this@HomeActivity, NowPlayingActivity::class.java))
                        handler.postDelayed({
                            miniPlayerBar.translationY = 0f
                            miniPlayerBar.alpha = 1f
                        }, 400)
                    }.start()
            }
        }

        // Swipe up (or tap) the mini bar to expand the full player
        val swipeUpDetector = android.view.GestureDetector(this,
            object : android.view.GestureDetector.SimpleOnGestureListener() {
                override fun onFling(
                    e1: MotionEvent?, e2: MotionEvent,
                    velocityX: Float, velocityY: Float
                ): Boolean {
                    return if (velocityY < -1200f && kotlin.math.abs(velocityX) < kotlin.math.abs(velocityY) / 2) {
                        openNowPlaying()
                        true
                    } else false
                }
            }
        )
        miniPlayerBar.setOnTouchListener { _, event ->
            swipeUpDetector.onTouchEvent(event)
            false // let clicks pass through
        }

        miniPlayerBar.setOnClickListener { openNowPlaying() }

        PlayerState.init(this)
        com.polymath.musicplayer.ServerConfig.registerNetworkCallback(this)

        lifecycleScope.launch(Dispatchers.IO) {
            try {
                val url = com.polymath.musicplayer.ServerConfig.getBaseUrl(this@HomeActivity)
                val parsed = java.net.URL(url)
                val isHttps = parsed.protocol == "https"
                val port = if (parsed.port > 0) parsed.port else if (isHttps) 443 else 80
                com.polymath.musicplayer.api.ApiClient.setServer(parsed.host, port, isHttps)
            } catch (_: Exception) {
                try { com.polymath.musicplayer.api.ApiClient.setServer("dhapes-music-server.onrender.com", 443, true) } catch (_: Exception) {}
            }
        }
        com.polymath.musicplayer.GDriveTokenManager.init(this)
        com.polymath.musicplayer.LocalProxy.appContext = applicationContext
        com.polymath.musicplayer.LocalProxy.start()

        bottomNav.setOnItemSelectedListener { item ->
            when (item.itemId) {
                R.id.nav_home -> { loadFragment(HomeFragment()); true }
                R.id.nav_discover -> { loadFragment(DiscoverFragment()); true }
                R.id.nav_ai_music -> { loadFragment(AiMusicFragment()); true }
                R.id.nav_library -> { loadFragment(LibraryFragment()); true }
                R.id.nav_search -> { loadFragment(SearchFragment()); true }
                else -> false
            }
        }
        bottomNav.selectedItemId = R.id.nav_home

        Intent(this, MusicService::class.java).also {
            startService(it)
            bindService(it, connection, BIND_AUTO_CREATE)
        }
    }

    override fun onResume() {
        super.onResume()
        PlayerState.addListener(this)
        refreshMiniPlayer()
    }

    override fun onPause() {
        super.onPause()
        PlayerState.removeListener(this)
    }

    private fun loadFragment(fragment: Fragment) {
        supportFragmentManager.beginTransaction()
            .replace(R.id.fragmentContainer, fragment).commit()
    }

    fun switchToTab(itemId: Int) { bottomNav.selectedItemId = itemId }

    // ── Player callbacks ──

    override fun onSongChanged(song: OnlineSong?) {
        runOnUiThread { showSong(song, song?.id != lastSongId) }
    }

    override fun onPlaybackStateChanged(isPlaying: Boolean) {
        runOnUiThread {
            miniBarPlayPause.setImageResource(if (isPlaying) R.drawable.ic_pause else R.drawable.ic_play)
        }
    }

    override fun onSongChanged(song: Song?) {
        runOnUiThread { showLocalSong(song) }
    }

    override fun onProgressUpdate(position: Int, duration: Int) {
        runOnUiThread {
            if (duration > 0) {
                miniBarProgress.max = duration
                miniBarProgress.progress = position
                miniBarProgress.visibility = View.VISIBLE
            } else {
                miniBarProgress.visibility = View.GONE
            }
        }
    }

    // ── Mini player logic ──

    private fun refreshMiniPlayer() {
        val onlineSong = PlayerState.currentSong
        if (onlineSong != null) {
            lastSongId = onlineSong.id
            showSong(onlineSong, animate = false)
            return
        }

        val localSong = musicService?.let { svc ->
            if (svc.currentIndex in svc.songs.indices) svc.songs[svc.currentIndex] else null
        }
        showLocalSong(localSong)
    }

    private fun showSong(song: OnlineSong?, animate: Boolean) {
        lastSongId = song?.id

        if (song != null) {
            // Show
            if (miniPlayerBar.visibility != View.VISIBLE) {
                miniPlayerBar.visibility = View.VISIBLE
                miniPlayerBar.translationY = 80f
                miniPlayerBar.alpha = 0f
                miniPlayerBar.animate().translationY(0f).alpha(1f).setDuration(250).start()
            }

            miniBarArtist.text = song.artist
            miniBarPlayPause.setImageResource(if (PlayerState.isPlaying) R.drawable.ic_pause else R.drawable.ic_play)

            if (animate) {
                miniBarArt.alpha = 0.3f
                loadArt(song)
                miniBarArt.animate().alpha(1f).setDuration(250).start()
            } else {
                loadArt(song)
            }
        } else {
            // Hide
            miniPlayerBar.animate().translationY(80f).alpha(0f).setDuration(200).withEndAction {
                miniPlayerBar.visibility = View.GONE
                miniPlayerBar.translationY = 0f
                miniPlayerBar.alpha = 1f
            }.start()
        }
    }

    private fun showLocalSong(song: Song?) {
        if (song != null) {
            if (miniPlayerBar.visibility != View.VISIBLE) {
                miniPlayerBar.visibility = View.VISIBLE
                miniPlayerBar.translationY = 80f
                miniPlayerBar.alpha = 0f
                miniPlayerBar.animate().translationY(0f).alpha(1f).setDuration(250).start()
            }

            miniBarArtist.text = song.artist
            miniBarPlayPause.setImageResource(
                if (musicService?.isPlaying() == true) R.drawable.ic_pause else R.drawable.ic_play
            )

            try {
                contentResolver.openInputStream(song.albumArtUri)?.use { input ->
                    miniBarArt.setImageBitmap(BitmapFactory.decodeStream(input))
                } ?: miniBarArt.setImageResource(R.drawable.ic_music_note)
            } catch (_: Exception) {
                miniBarArt.setImageResource(R.drawable.ic_music_note)
            }
        } else {
            miniPlayerBar.visibility = View.GONE
        }
    }

    private fun loadArt(song: OnlineSong) {
        if (!song.artworkUrl.isNullOrBlank()) {
            Glide.with(this).load(song.artworkUrl).placeholder(R.drawable.ic_music_note).centerCrop().into(miniBarArt)
        } else {
            miniBarArt.setImageResource(R.drawable.ic_music_note)
        }
    }

    private fun bounce(v: View) {
        v.animate().scaleX(0.8f).scaleY(0.8f).setDuration(60).withEndAction {
            v.animate().scaleX(1f).scaleY(1f).setDuration(100).start()
        }.start()
    }

    // ── Download progress ──

    private val downloadListener = object : OfflineDownloadManager.DownloadListener {
        override fun onProgressUpdate(videoId: String, progress: Int) {
            runOnUiThread {
                downloadProgressCard.visibility = View.VISIBLE
                downloadProgressBar.progress = progress
                downloadPercentText.text = "$progress%"
                downloadStatusText.text = "Downloading... $progress%"
                miniBarDownloadProgress.visibility = View.VISIBLE
                miniBarDownloadProgress.progress = progress
            }
        }

        override fun onDownloadComplete(videoId: String) {
            runOnUiThread {
                downloadStatusText.text = "Download complete"
                downloadProgressBar.progress = 100
                downloadPercentText.text = "100%"
                miniBarDownloadProgress.progress = 100
                handler.postDelayed({
                    downloadProgressCard.animate().alpha(0f).setDuration(300).withEndAction {
                        downloadProgressCard.visibility = View.GONE
                        downloadProgressCard.alpha = 1f
                    }.start()
                    miniBarDownloadProgress.animate().alpha(0f).setDuration(300).withEndAction {
                        miniBarDownloadProgress.visibility = View.GONE
                        miniBarDownloadProgress.alpha = 1f
                    }.start()
                }, 1500)
            }
        }

        override fun onDownloadFailed(videoId: String, error: String) {
            runOnUiThread {
                downloadStatusText.text = "Download failed"
                downloadProgressCard.visibility = View.GONE
                miniBarDownloadProgress.visibility = View.GONE
            }
        }
    }

    override fun onDestroy() {
        super.onDestroy()
        OfflineDownloadManager.removeDownloadListener(downloadListener)
        if (bound) { unbindService(connection); bound = false }
    }
}
