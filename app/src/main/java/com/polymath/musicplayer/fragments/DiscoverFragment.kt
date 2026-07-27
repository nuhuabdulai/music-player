package com.polymath.musicplayer.fragments

import android.content.Context
import android.media.AudioAttributes
import android.media.MediaPlayer
import android.net.wifi.WifiManager
import android.os.Bundle
import android.os.PowerManager
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.EditText
import android.widget.ImageButton
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.TextView
import android.widget.Toast
import androidx.fragment.app.Fragment
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import androidx.swiperefreshlayout.widget.SwipeRefreshLayout
import com.bumptech.glide.Glide
import com.google.android.material.chip.Chip
import com.google.android.material.chip.ChipGroup
import com.google.android.material.tabs.TabLayout
import com.google.gson.Gson
import com.google.gson.reflect.TypeToken
import com.polymath.musicplayer.AppScope
import com.polymath.musicplayer.CrashLogger
import com.polymath.musicplayer.OfflineDownloadManager
import com.polymath.musicplayer.PlayerState
import com.polymath.musicplayer.R
import com.polymath.musicplayer.adapter.OnlineSongAdapter
import com.polymath.musicplayer.adapter.SimilarArtistAdapter
import com.polymath.musicplayer.api.ApiClient
import com.polymath.musicplayer.model.*
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

class DiscoverFragment : Fragment() {

    private lateinit var recyclerView: RecyclerView
    private lateinit var adapter: OnlineSongAdapter
    private lateinit var progressBar: ProgressBar
    private lateinit var errorText: TextView
    private lateinit var swipeRefresh: SwipeRefreshLayout
    private lateinit var tabLayout: TabLayout

    private val downloadListener = object : OfflineDownloadManager.DownloadListener {
        override fun onDownloadComplete(videoId: String) {
            activity?.runOnUiThread {
                adapter.setDownloaded(videoId, true)
            }
        }
        override fun onDownloadFailed(videoId: String, error: String) {
            activity?.runOnUiThread {
                adapter.setDownloading(videoId, false)
                android.widget.Toast.makeText(context, "Download failed: $error", android.widget.Toast.LENGTH_SHORT).show()
            }
        }
        override fun onProgressUpdate(videoId: String, progress: Int) {
            activity?.runOnUiThread {
                adapter.setProgress(videoId, progress)
            }
        }
    }

    private lateinit var sectionHeader: TextView
    private lateinit var sectionSubtext: TextView
    private lateinit var artistInfoCard: View
    private lateinit var artistName: TextView
    private lateinit var artistListeners: TextView
    private lateinit var artistPlaycount: TextView
    private lateinit var artistBio: TextView
    private lateinit var artistTags: ChipGroup
    private lateinit var similarArtistRecycler: RecyclerView
    private lateinit var similarAdapter: SimilarArtistAdapter

    private var currentTabType = "trending"

    private val genreQueries = mapOf(
        "trending" to "trending music hits",
        "pop" to "pop hits",
        "hiphop" to "hip hop hits",
        "afrobeat" to "afrobeats hits",
        "dance" to "dance music hits",
        "reggae" to "reggae hits",
        "latin" to "latin music hits",
        "rnb" to "r&b hits"
    )

    private val lastFmTags = mapOf(
        "trending" to "pop", "pop" to "pop", "hiphop" to "hip-hop",
        "afrobeat" to "afrobeat", "dance" to "dance",
        "reggae" to "reggae", "latin" to "latin", "rnb" to "r-n-b"
    )

    override fun onCreateView(inflater: LayoutInflater, container: ViewGroup?, savedInstanceState: Bundle?): View? {
        return inflater.inflate(R.layout.fragment_discover, container, false)
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)

        recyclerView = view.findViewById(R.id.discoverRecycler)
        progressBar = view.findViewById(R.id.discoverProgress)
        errorText = view.findViewById(R.id.discoverError)
        swipeRefresh = view.findViewById(R.id.discoverSwipe)
        tabLayout = view.findViewById(R.id.discoverTabs)
        val searchInput = view.findViewById<EditText>(R.id.discoverSearchInput)
        val searchBtn = view.findViewById<ImageButton>(R.id.discoverSearchBtn)

        sectionHeader = view.findViewById(R.id.sectionHeader)
        sectionSubtext = view.findViewById(R.id.sectionSubtext)
        artistInfoCard = view.findViewById(R.id.artistInfoCard)
        artistName = view.findViewById(R.id.artistName)
        artistListeners = view.findViewById(R.id.artistListeners)
        artistPlaycount = view.findViewById(R.id.artistPlaycount)
        artistBio = view.findViewById(R.id.artistBio)
        artistTags = view.findViewById(R.id.artistTags)
        similarArtistRecycler = view.findViewById(R.id.similarArtistRecycler)
        offlineBanner = view.findViewById(R.id.offlineBanner)

        similarAdapter = SimilarArtistAdapter(mutableListOf()) { artist -> searchForArtist(artist) }
        similarArtistRecycler.layoutManager = LinearLayoutManager(context, LinearLayoutManager.HORIZONTAL, false)
        similarArtistRecycler.adapter = similarAdapter

        adapter = OnlineSongAdapter(mutableListOf(),
            onSongClick = { song, pos -> playSong(song, pos) },
            onDownloadClick = { song ->
                context?.let { ctx ->
                    if (song.videoId != null && !OfflineDownloadManager.isDownloaded(ctx, song.videoId)) {
                        adapter.setDownloading(song.videoId, true)
                        OfflineDownloadManager.downloadSong(ctx, song)
                        Toast.makeText(ctx, "Downloading: ${song.title}", Toast.LENGTH_SHORT).show()
                    }
                }
            }
        )
        recyclerView.layoutManager = LinearLayoutManager(context)
        recyclerView.adapter = adapter

        swipeRefresh.setColorSchemeColors(0xFFE94560.toInt())
        swipeRefresh.setOnRefreshListener { loadContent() }

        searchBtn.setOnClickListener {
            val q = searchInput.text.toString().trim()
            if (q.isNotEmpty()) {
                searchForArtist(q)
                searchOnline(q)
            }
        }

        setupTabs()
        loadContent()

        OfflineDownloadManager.addDownloadListener(downloadListener)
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

    private fun searchForArtist(query: String) {
        showLoading()
        AppScope.scope.launch {
            try {
                val lastFmResult = try { withContext(Dispatchers.IO) { ApiClient.lastFmApi.getArtistInfo(query) } } catch (e: Exception) { null }
                val mbResult = try { withContext(Dispatchers.IO) { ApiClient.musicBrainzApi.search(query, "artist", 5) } } catch (e: Exception) { null }

                withContext(Dispatchers.Main) {
                    if (!isAdded || context == null) return@withContext
                    if (lastFmResult?.artist != null) {
                        showArtistInfo(lastFmResult.artist)
                    } else if (mbResult?.artists?.isNotEmpty() == true) {
                        val mb = mbResult.artists[0]
                        artistInfoCard.visibility = View.VISIBLE
                        artistName.text = "${mb.name} (${mb.type ?: "Artist"})"
                        artistListeners.text = if (mb.country != null) "Country: ${mb.country}" else ""
                        artistPlaycount.text = if (mb.lifeSpan?.begin != null) "Active since ${mb.lifeSpan.begin}" else ""
                        artistBio.text = if (mb.disambiguation != null) mb.disambiguation else "No info available"
                        artistTags.removeAllViews()
                        mb.tags?.take(6)?.forEach { tag ->
                            val chipCtx = context ?: return@withContext
                            val chip = Chip(chipCtx).apply {
                                text = tag.name; isCheckable = false
                                setOnClickListener { searchForArtist(tag.name); searchOnline(tag.name) }
                            }
                            artistTags.addView(chip)
                        }
                    } else {
                        artistInfoCard.visibility = View.GONE
                    }
                }

                val tag = lastFmTags[currentTabType] ?: "pop"
                val similarResponse = try { withContext(Dispatchers.IO) { ApiClient.lastFmApi.getSimilarArtists(query, 12) } } catch (e: Exception) { null }
                val similar = similarResponse?.similarArtists?.artist ?: emptyList()
                if (similar.isNotEmpty()) {
                    withContext(Dispatchers.Main) {
                        if (!isAdded || context == null) return@withContext
                        sectionHeader.text = "Similar Artists"
                        sectionSubtext.text = "Artists similar to $query"
                        sectionHeader.visibility = View.VISIBLE
                        sectionSubtext.visibility = View.VISIBLE
                        similarAdapter.updateArtists(similar)
                    }
                }
            } catch (e: Exception) {
                withContext(Dispatchers.Main) { if (isAdded && context != null) artistInfoCard.visibility = View.GONE }
            }
        }
    }

    private fun showArtistInfo(artist: LastFmArtistDetail) {
        artistInfoCard.visibility = View.VISIBLE
        artistName.text = artist.name
        val listeners = artist.stats?.listeners?.toLongOrNull()
        val playcount = artist.stats?.playcount?.toLongOrNull()
        artistListeners.text = if (listeners != null) "${String.format("%,d", listeners)} listeners" else ""
        artistPlaycount.text = if (playcount != null) "${String.format("%,d", playcount)} plays" else ""

        val bioText = artist.bio?.summary
        artistBio.text = if (!bioText.isNullOrBlank()) {
            bioText.replace(Regex("<[^>]*>"), "").trim().take(300)
        } else "No biography available"

        artistTags.removeAllViews()
        artist.tags?.tag?.take(8)?.forEach { tag ->
            val chipCtx = context ?: return
            val chip = Chip(chipCtx).apply {
                text = tag.name; isCheckable = false
                setOnClickListener {
                    searchForArtist(tag.name)
                    searchOnline(tag.name)
                }
            }
            artistTags.addView(chip)
        }

        val similar = artist.similar?.artist?.take(10) ?: emptyList()
        if (similar.isNotEmpty()) {
            similarAdapter.updateArtists(similar)
        }
    }

    private fun searchOnline(query: String) {
        AppScope.scope.launch {
            try {
                val response = ApiClient.extractorApi.search(query)
                val songs = response.songs.map { it.toOnlineSong() }
                withContext(Dispatchers.Main) { showResults(songs) }
                saveCache("search_${query.hashCode()}", songs)
            } catch (e: Exception) {
                val cached = loadCache("search_${query.hashCode()}")
                withContext(Dispatchers.Main) {
                    if (!isAdded || context == null) return@withContext
                    if (cached != null && cached.isNotEmpty()) {
                        showResults(cached)
                        offlineBanner.visibility = View.VISIBLE
                        offlineBanner.text = "Offline — showing cached results for \"$query\""
                    } else {
                        showError("Offline — connect your laptop to search music.")
                    }
                }
            }
        }
    }

    private lateinit var offlineBanner: TextView
    private var isShowingCache = false

    private fun loadContent() {
        showLoading()
        isShowingCache = false
        AppScope.scope.launch {
            try {
                val query = genreQueries[currentTabType] ?: "trending music"
                val tag = lastFmTags[currentTabType] ?: "pop"

                withContext(Dispatchers.Main) {
                    sectionHeader.text = "Top Artists"
                    sectionSubtext.text = "Popular in $tag"
                    sectionHeader.visibility = View.VISIBLE
                    sectionSubtext.visibility = View.VISIBLE
                }

                // Try Last.fm in background, but don't fail the whole screen if it 500s
                try {
                    val lastFmArtists = withContext(Dispatchers.IO) { ApiClient.lastFmApi.getTopArtistsByTag(tag, 12) }
                    val artists = lastFmArtists?.topArtists?.artist ?: emptyList()
                    if (artists.isNotEmpty()) {
                        withContext(Dispatchers.Main) { similarAdapter.updateArtists(artists) }
                    }
                } catch (e: Exception) {
                    CrashLogger.log("Discover", extra = "Last.fm failed: ${e.message}")
                }

                // Load songs from main search - this is the most important part
                val response = ApiClient.extractorApi.search(query)
                val songs = response.songs.map { it.toOnlineSong() }
                withContext(Dispatchers.Main) {
                    if (!isAdded || context == null) return@withContext
                    if (songs.isEmpty()) showError("No songs found") else {
                        showResults(songs)
                        swipeRefresh.isRefreshing = false
                    }
                }
                if (songs.isNotEmpty()) saveCache(currentTabType, songs)
            } catch (e: Exception) {
                val cached = loadCache(currentTabType)
                withContext(Dispatchers.Main) {
                    if (!isAdded || context == null) return@withContext
                    if (cached != null && cached.isNotEmpty()) {
                        showResults(cached)
                        isShowingCache = true
                        offlineBanner.visibility = View.VISIBLE
                        offlineBanner.text = "Offline — showing cached results"
                    } else {
                        showError("Offline — no cached content.\nConnect your laptop to load music.")
                    }
                    swipeRefresh.isRefreshing = false
                }
            }
        }
    }

    private fun saveCache(tabType: String, songs: List<OnlineSong>) {
        try {
            val ctx = context ?: return
            val prefs = ctx.getSharedPreferences("discover_cache", Context.MODE_PRIVATE)
            val json = Gson().toJson(songs.map { CachedSong(it.id, it.title, it.artist, it.artworkUrl, it.videoId, it.durationMs) })
            prefs.edit().putString("cache_$tabType", json).putLong("cache_${tabType}_time", System.currentTimeMillis()).apply()
        } catch (_: Exception) {}
    }

    private fun loadCache(tabType: String): List<OnlineSong>? {
        return try {
            val ctx = context ?: return null
            val prefs = ctx.getSharedPreferences("discover_cache", Context.MODE_PRIVATE)
            val json = prefs.getString("cache_$tabType", null) ?: return null
            val type = object : TypeToken<List<CachedSong>>() {}.type
            val cached: List<CachedSong> = Gson().fromJson(json, type) ?: return null
            cached.map { OnlineSong(it.id, it.title, it.artist, it.artworkUrl, "", it.durationMs, "YouTube", it.videoId) }
        } catch (_: Exception) { null }
    }

    data class CachedSong(val id: String, val title: String, val artist: String, val artworkUrl: String?, val videoId: String?, val durationMs: Long)

    private fun playSong(song: OnlineSong, index: Int = 0) {
        val videoId = song.videoId
        if (videoId == null) {
            Toast.makeText(context, "Cannot play this track", Toast.LENGTH_SHORT).show()
            return
        }
        val ctx = context ?: return
        val songs = adapter.songs
        if (songs.isNotEmpty()) {
            val queueList = songs.mapNotNull { s ->
                s.videoId?.let { it to s }
            }
            val idx = queueList.indexOfFirst { it.second.id == song.id }.coerceAtLeast(0)
            PlayerState.setQueue(queueList, idx)
        }
        PlayerState.playFromVideoId(videoId, song)
        startActivity(android.content.Intent(ctx, com.polymath.musicplayer.NowPlayingActivity::class.java))
    }

    private fun showLoading() { progressBar.visibility = View.VISIBLE; errorText.visibility = View.GONE }
    private fun showResults(songs: List<OnlineSong>) { progressBar.visibility = View.GONE; errorText.visibility = View.GONE; adapter.updateSongs(songs) }
    private fun showError(msg: String) { progressBar.visibility = View.GONE; errorText.visibility = View.VISIBLE; errorText.text = msg }

    override fun onDestroyView() {
        super.onDestroyView()
        OfflineDownloadManager.removeDownloadListener(downloadListener)
    }
}
