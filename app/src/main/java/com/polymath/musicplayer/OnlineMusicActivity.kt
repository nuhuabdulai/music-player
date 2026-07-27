package com.polymath.musicplayer

import android.content.Intent
import android.os.Bundle
import android.view.View
import android.view.inputmethod.EditorInfo
import android.widget.EditText
import android.widget.ImageButton
import android.widget.ProgressBar
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import androidx.appcompat.widget.Toolbar
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.google.android.material.tabs.TabLayout
import com.polymath.musicplayer.OfflineDownloadManager
import com.polymath.musicplayer.adapter.OnlineSongAdapter
import com.polymath.musicplayer.api.ApiClient
import com.polymath.musicplayer.model.OnlineSong
import kotlinx.coroutines.launch

class OnlineMusicActivity : AppCompatActivity(), OfflineDownloadManager.DownloadListener {

    private lateinit var recyclerView: RecyclerView
    private lateinit var adapter: OnlineSongAdapter
    private lateinit var progressBar: ProgressBar
    private lateinit var errorText: TextView
    private lateinit var tabLayout: TabLayout

    private var currentTabType = "trending"

    private val genreQueries = mapOf(
        "trending" to "top hits 2026",
        "pop" to "pop hits 2026",
        "hiphop" to "hip hop hits 2026",
        "afrobeat" to "afrobeats hits 2026",
        "dance" to "dance music hits",
        "reggae" to "reggae hits",
        "latin" to "latin music hits",
        "rnb" to "r&b hits 2026"
    )

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_online)

        val toolbar = findViewById<Toolbar>(R.id.onlineToolbar)
        setSupportActionBar(toolbar)
        supportActionBar?.setDisplayHomeAsUpEnabled(true)
        toolbar.setNavigationOnClickListener { finish() }

        recyclerView = findViewById(R.id.onlineRecycler)
        progressBar = findViewById(R.id.progressBar)
        errorText = findViewById(R.id.errorText)
        tabLayout = findViewById(R.id.tabLayout)
        val searchInput = findViewById<EditText>(R.id.searchInput)
        val searchBtn = findViewById<ImageButton>(R.id.searchBtn)

        adapter = OnlineSongAdapter(mutableListOf(),
            onSongClick = { song, pos -> playSong(song, pos) },
            onDownloadClick = { song ->
                if (song.videoId != null && !OfflineDownloadManager.isDownloaded(this, song.videoId)) {
                    adapter.setDownloading(song.videoId, true)
                    OfflineDownloadManager.downloadSong(this, song)
                    Toast.makeText(this, "Downloading: ${song.title}", Toast.LENGTH_SHORT).show()
                }
            }
        )
        recyclerView.layoutManager = LinearLayoutManager(this)
        recyclerView.adapter = adapter

        // Show active download states
        for (state in OfflineDownloadManager.getDownloadingSongs()) {
            state.song.videoId?.let { vid ->
                adapter.setDownloading(vid, true)
                adapter.setProgress(vid, state.progress)
            }
        }
        OfflineDownloadManager.addDownloadListener(this)

        setupTabs()
        searchBtn.setOnClickListener {
            val q = searchInput.text.toString().trim()
            if (q.isNotEmpty()) searchOnline(q)
        }
        searchInput.setOnEditorActionListener { _, actionId, _ ->
            if (actionId == EditorInfo.IME_ACTION_SEARCH) {
                val q = searchInput.text.toString().trim()
                if (q.isNotEmpty()) searchOnline(q)
                true
            } else false
        }

        loadContent()
    }

    private fun setupTabs() {
        val tabs = listOf("Trending" to "trending", "Pop" to "pop", "Hip Hop" to "hiphop",
            "Afrobeats" to "afrobeat", "Dance" to "dance", "Reggae" to "reggae",
            "Latin" to "latin", "R&B" to "rnb")
        for ((label, tag) in tabs) {
            tabLayout.addTab(tabLayout.newTab().setText(label).setTag(tag))
        }
        tabLayout.addOnTabSelectedListener(object : TabLayout.OnTabSelectedListener {
            override fun onTabSelected(tab: TabLayout.Tab) {
                currentTabType = tab.tag as? String ?: "trending"
                loadContent()
            }
            override fun onTabUnselected(tab: TabLayout.Tab) {}
            override fun onTabReselected(tab: TabLayout.Tab) {}
        })
    }

    private fun searchOnline(query: String) {
        showLoading()
        lifecycleScope.launch {
            try {
                val response = ApiClient.extractorApi.search(query)
                val songs = response.songs.map { it.toOnlineSong() }
                showResults(songs)
            } catch (e: Exception) {
                showError("Error: ${e.message}")
            }
        }
    }

    private fun loadContent() {
        showLoading()
        lifecycleScope.launch {
            try {
                val query = genreQueries[currentTabType] ?: "top hits 2026"
                val response = ApiClient.extractorApi.search(query)
                val songs = response.songs.map { it.toOnlineSong() }
                if (songs.isEmpty()) showError("No songs found") else showResults(songs)
            } catch (e: Exception) {
                showError("Error: ${e.message}")
            }
        }
    }

    private fun playSong(song: OnlineSong, index: Int = 0) {
        val videoId = song.videoId
        if (videoId == null) {
            Toast.makeText(this, "Cannot play this track", Toast.LENGTH_SHORT).show()
            return
        }
        val songs = adapter.songs
        if (songs.isNotEmpty()) {
            val queueList = songs.mapNotNull { s ->
                s.videoId?.let { it to s }
            }
            val idx = queueList.indexOfFirst { it.second.id == song.id }.coerceAtLeast(0)
            PlayerState.setQueue(queueList, idx)
        }
        PlayerState.playFromVideoId(videoId, song)
        startActivity(Intent(this, NowPlayingActivity::class.java))

        val idx = adapter.findPositionById(song.id)
        if (idx >= 0) adapter.setSelected(idx)
    }

    // ── Download progress callbacks ──

    override fun onProgressUpdate(videoId: String, progress: Int) {
        runOnUiThread {
            adapter.setProgress(videoId, progress)
            if (!adapter.isDownloading(videoId)) adapter.setDownloading(videoId, true)
        }
    }

    override fun onDownloadComplete(videoId: String) {
        runOnUiThread {
            adapter.setDownloaded(videoId, true)
        }
    }

    override fun onDownloadFailed(videoId: String, error: String) {
        runOnUiThread {
            adapter.setDownloading(videoId, false)
            Toast.makeText(this, "Download failed: $error", Toast.LENGTH_SHORT).show()
        }
    }

    override fun onDestroy() {
        super.onDestroy()
        OfflineDownloadManager.removeDownloadListener(this)
    }

    private fun showLoading() { progressBar.visibility = View.VISIBLE; errorText.visibility = View.GONE }
    private fun showResults(songs: List<OnlineSong>) { progressBar.visibility = View.GONE; errorText.visibility = View.GONE; adapter.updateSongs(songs) }
    private fun showError(msg: String) { progressBar.visibility = View.GONE; errorText.visibility = View.VISIBLE; errorText.text = msg }
}
