package com.polymath.musicplayer.fragments

import android.content.Context
import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.EditText
import android.widget.ImageButton
import android.widget.ProgressBar
import android.widget.TextView
import android.widget.Toast
import androidx.fragment.app.Fragment
import androidx.lifecycle.lifecycleScope
import com.polymath.musicplayer.AppScope
import androidx.recyclerview.widget.GridLayoutManager
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.bumptech.glide.Glide
import com.polymath.musicplayer.NowPlayingActivity
import com.polymath.musicplayer.OfflineDownloadManager
import com.polymath.musicplayer.PlayerState
import com.polymath.musicplayer.R
import com.polymath.musicplayer.adapter.OnlineSongAdapter
import com.polymath.musicplayer.api.ApiClient
import com.polymath.musicplayer.model.ExtractorSong
import com.polymath.musicplayer.model.OnlineSong
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

class SearchFragment : Fragment() {

    private lateinit var recyclerView: RecyclerView
    private lateinit var genreRecycler: RecyclerView
    private lateinit var trendingRecycler: RecyclerView
    private lateinit var recentRecycler: RecyclerView
    private lateinit var adapter: OnlineSongAdapter
    private lateinit var progressBar: ProgressBar
    private lateinit var searchHint: TextView
    private lateinit var browseSection: androidx.core.widget.NestedScrollView
    private lateinit var trendingLabel: TextView
    private lateinit var recentLabel: TextView
    private lateinit var searchInput: EditText
    private lateinit var lyricsSearchBtn: ImageButton
    private var searchByLyrics = false

    private val prefs by lazy { requireContext().getSharedPreferences("search_history", Context.MODE_PRIVATE) }

    private var trendingSongsList = listOf<ExtractorSong>()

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
            activity?.runOnUiThread { adapter.setProgress(videoId, progress) }
        }
    }

    private val genres = listOf(
        "Pop", "Rock", "Hip Hop", "R&B", "Afrobeats", "Dance",
        "Reggae", "Latin", "Jazz", "Classical", "Indie", "Electronic",
        "Country", "Metal", "Punk", "Folk", "Soul", "Blues",
        "Amapiano", "Highlife", "Hiplife", "Gospel", "Dancehall"
    )

    private val moods = mapOf(
        R.id.moodHappy to "Happy upbeat feel-good music",
        R.id.moodSad to "Sad emotional heartbreak songs",
        R.id.moodChill to "Chill relaxed lo-fi vibes",
        R.id.moodWorkout to "Workout gym motivation hype music",
        R.id.moodParty to "Party dance club bangers",
        R.id.moodFocus to "Focus study deep concentration",
        R.id.moodRomantic to "Romantic love slow jams",
        R.id.moodSleep to "Sleep calm ambient peaceful"
    )

    private val eras = mapOf(
        R.id.era2020s to "Best hits 2020 2021 2022 2023 2024 2025 2026",
        R.id.era2010s to "Best hits 2010 2011 2012 2013 2014 2015 2016 2017 2018 2019",
        R.id.era2000s to "Best hits 2000 2001 2002 2003 2004 2005 2006 2007 2008 2009",
        R.id.era90s to "Best hits 1990 1991 1992 1993 1994 1995 1996 1997 1998 1999",
        R.id.era80s to "Best hits 1980 1981 1982 1983 1984 1985 1986 1987 1988 1989",
        R.id.era70s to "Best hits 1970 1971 1972 1973 1974 1975 1976 1977 1978 1979"
    )

    override fun onCreateView(inflater: LayoutInflater, container: ViewGroup?, savedInstanceState: Bundle?): View? {
        return inflater.inflate(R.layout.fragment_search, container, false)
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)

        recyclerView = view.findViewById(R.id.searchResultsRecycler)
        genreRecycler = view.findViewById(R.id.genreRecycler)
        trendingRecycler = view.findViewById(R.id.trendingRecycler)
        recentRecycler = view.findViewById(R.id.recentRecycler)
        progressBar = view.findViewById(R.id.searchProgress)
        searchHint = view.findViewById(R.id.searchHint)
        trendingLabel = view.findViewById(R.id.trendingLabel)
        recentLabel = view.findViewById(R.id.recentLabel)
        searchInput = view.findViewById(R.id.searchInput)
        browseSection = view.findViewById(R.id.browseSection)
        val searchBtn = view.findViewById<ImageButton>(R.id.searchBtn)

        adapter = OnlineSongAdapter(mutableListOf(),
            onSongClick = { song, pos -> playSong(song, pos) },
            onDownloadClick = { song ->
                context?.let { ctx ->
                    if (song.videoId != null && !OfflineDownloadManager.isDownloaded(ctx, song.videoId)) {
                        adapter.setDownloading(song.videoId, true)
                        OfflineDownloadManager.downloadSong(ctx, song)
                        Toast.makeText(ctx, "Downloading: ${song.title}", Toast.LENGTH_SHORT).show()
                    } else if (song.videoId == null) {
                        Toast.makeText(ctx, "Cannot download this track", Toast.LENGTH_SHORT).show()
                    } else {
                        Toast.makeText(ctx, "Already downloaded", Toast.LENGTH_SHORT).show()
                    }
                }
            }
        )
        recyclerView.layoutManager = LinearLayoutManager(context)
        recyclerView.adapter = adapter

        genreRecycler.layoutManager = GridLayoutManager(context, 3)
        genreRecycler.adapter = GenreAdapter(genres) { genre ->
            searchInput.setText(genre)
            performSearch("$genre hits")
        }

        trendingRecycler.layoutManager = LinearLayoutManager(context)
        trendingRecycler.adapter = TrendingAdapter { song -> playTrendingSong(song) }

        recentRecycler.layoutManager = LinearLayoutManager(context, LinearLayoutManager.HORIZONTAL, false)
        recentRecycler.adapter = RecentAdapter(loadHistory()) { query ->
            searchInput.setText(query)
            performSearch(query)
        }

        moods.forEach { (id, query) ->
            view.findViewById<TextView>(id)?.setOnClickListener {
                searchInput.setText(query)
                performSearch(query)
            }
        }

        eras.forEach { (id, query) ->
            view.findViewById<TextView>(id)?.setOnClickListener {
                searchInput.setText(query)
                performSearch(query)
            }
        }

        searchBtn.setOnClickListener {
            val q = searchInput.text.toString().trim()
            if (q.isNotEmpty()) performSearch(q)
        }

        searchInput.setOnEditorActionListener { _, actionId, _ ->
            if (actionId == android.view.inputmethod.EditorInfo.IME_ACTION_SEARCH) {
                val q = searchInput.text.toString().trim()
                if (q.isNotEmpty()) performSearch(q)
                true
            } else false
        }

        lyricsSearchBtn = view.findViewById(R.id.lyricsSearchBtn)
        lyricsSearchBtn.setOnClickListener {
            searchByLyrics = !searchByLyrics
            lyricsSearchBtn.alpha = if (searchByLyrics) 1.0f else 0.5f
            if (searchByLyrics) {
                searchInput.hint = "Search by lyrics..."
            } else {
                searchInput.hint = "Search songs, artists..."
            }
        }

        searchInput.addTextChangedListener(object : android.text.TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {}
            override fun afterTextChanged(s: android.text.Editable?) {
                if (s.isNullOrBlank()) {
                    browseSection.visibility = View.VISIBLE
                    recyclerView.visibility = View.GONE
                    searchHint.visibility = View.GONE
                    progressBar.visibility = View.GONE
                }
            }
        })

        loadTrending()

        OfflineDownloadManager.addDownloadListener(downloadListener)
    }

    override fun onDestroyView() {
        super.onDestroyView()
        OfflineDownloadManager.removeDownloadListener(downloadListener)
    }

    private fun loadTrending() {
        AppScope.scope.launch {
            try {
                val resp = ApiClient.extractorApi.getTrending()
                withContext(Dispatchers.Main) {
                    if (!isAdded || context == null) return@withContext
                    if (resp.songs.isNotEmpty()) {
                        trendingLabel.visibility = View.VISIBLE
                        trendingRecycler.visibility = View.VISIBLE
                        trendingSongsList = resp.songs
                        trendingRecycler.adapter = TrendingAdapter(resp.songs) { song -> playTrendingSong(song) }
                    }
                }
            } catch (_: Exception) {}
        }
    }

    private fun performSearch(query: String) {
        if (!isAdded || context == null) return
        progressBar.visibility = View.VISIBLE
        browseSection.visibility = View.GONE
        recyclerView.visibility = View.GONE
        searchHint.visibility = View.GONE

        saveToHistory(query)
        recentRecycler.adapter = RecentAdapter(loadHistory()) { q ->
            searchInput.setText(q)
            performSearch(q)
        }

        AppScope.scope.launch {
            try {
                val searchCall = if (searchByLyrics) {
                    ApiClient.extractorApi.searchByLyrics(query)
                } else {
                    ApiClient.extractorApi.search(query)
                }
                val response = searchCall
                val songs = response.songs.map { it.toOnlineSong() }

                withContext(Dispatchers.Main) {
                    if (!isAdded || context == null) return@withContext
                    progressBar.visibility = View.GONE
                    if (songs.isEmpty()) {
                        searchHint.text = "No results for \"$query\""
                        searchHint.visibility = View.VISIBLE
                    } else {
                        recyclerView.visibility = View.VISIBLE
                        adapter.updateSongs(songs)
                    }
                }
            } catch (e: Exception) {
                withContext(Dispatchers.Main) {
                    if (!isAdded || context == null) return@withContext
                    progressBar.visibility = View.GONE
                    searchHint.text = "Search failed: ${e.message}"
                    searchHint.visibility = View.VISIBLE
                }
            }
        }
    }

    private fun playSong(song: OnlineSong, index: Int = 0) {
        val videoId = song.videoId
        if (videoId == null) {
            Toast.makeText(context, "Cannot play this track", Toast.LENGTH_SHORT).show()
            return
        }
        val ctx = context ?: return
        val songs = adapter.songs
        if (songs.isNotEmpty()) {
            val queueList = songs.mapNotNull { s -> s.videoId?.let { it to s } }
            val idx = queueList.indexOfFirst { it.second.id == song.id }.coerceAtLeast(0)
            PlayerState.setQueue(queueList, idx)
        }
        PlayerState.playFromVideoId(videoId, song)
        startActivity(android.content.Intent(ctx, NowPlayingActivity::class.java))
    }

    private fun playTrendingSong(song: ExtractorSong) {
        val onlineSong = song.toOnlineSong()
        val ctx = context ?: return
        if (trendingSongsList.isNotEmpty()) {
            val queueList = trendingSongsList.mapNotNull { s ->
                s.toOnlineSong().let { vid -> s.id to vid }
            }.map { (vid, sOnline) -> vid to sOnline }
            val idx = queueList.indexOfFirst { it.second.id == onlineSong.id }.coerceAtLeast(0)
            PlayerState.setQueue(queueList, idx)
        }
        PlayerState.playFromVideoId(song.id, onlineSong)
        startActivity(android.content.Intent(ctx, NowPlayingActivity::class.java))
    }

    private fun saveToHistory(query: String) {
        val history = prefs.getStringSet("history", emptySet())?.toMutableSet() ?: mutableSetOf()
        history.remove(query)
        history.add(query)
        if (history.size > 20) {
            val list = history.toList()
            history.clear()
            history.addAll(list.takeLast(20))
        }
        prefs.edit().putStringSet("history", history).apply()
    }

    private fun loadHistory(): List<String> {
        return prefs.getStringSet("history", emptySet())?.toList()?.reversed() ?: emptyList()
    }

    inner class GenreAdapter(
        private val genres: List<String>,
        private val onClick: (String) -> Unit
    ) : RecyclerView.Adapter<GenreAdapter.VH>() {
        inner class VH(view: View) : RecyclerView.ViewHolder(view) {
            val name: TextView = view.findViewById(R.id.genreName)
        }
        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): VH {
            return VH(LayoutInflater.from(parent.context).inflate(R.layout.item_genre_chip, parent, false))
        }
        override fun onBindViewHolder(holder: VH, position: Int) {
            holder.name.text = genres[position]
            holder.itemView.setOnClickListener { onClick(genres[position]) }
        }
        override fun getItemCount() = genres.size
    }

    inner class TrendingAdapter(
        private var songs: List<ExtractorSong> = emptyList(),
        private val onPlay: (ExtractorSong) -> Unit
    ) : RecyclerView.Adapter<TrendingAdapter.VH>() {
        inner class VH(view: View) : RecyclerView.ViewHolder(view) {
            val thumb: android.widget.ImageView = view.findViewById(R.id.trendingThumb)
            val title: TextView = view.findViewById(R.id.trendingTitle)
            val artist: TextView = view.findViewById(R.id.trendingArtist)
            val playBtn: ImageButton = view.findViewById(R.id.trendingPlay)
        }
        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): VH {
            return VH(LayoutInflater.from(parent.context).inflate(R.layout.item_trending_song, parent, false))
        }
        override fun onBindViewHolder(holder: VH, position: Int) {
            val song = songs[position]
            holder.title.text = song.title
            holder.artist.text = song.artist
            if (!song.thumbnail.isNullOrBlank()) {
                Glide.with(holder.itemView.context).load(song.thumbnail).into(holder.thumb)
            }
            holder.playBtn.setOnClickListener { onPlay(song) }
            holder.itemView.setOnClickListener { onPlay(song) }
        }
        override fun getItemCount() = songs.size
    }

    inner class RecentAdapter(
        private val queries: List<String>,
        private val onClick: (String) -> Unit
    ) : RecyclerView.Adapter<RecentAdapter.VH>() {
        inner class VH(view: View) : RecyclerView.ViewHolder(view) {
            val text: TextView = view.findViewById(R.id.recentText)
        }
        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): VH {
            return VH(LayoutInflater.from(parent.context).inflate(R.layout.item_recent_search, parent, false))
        }
        override fun onBindViewHolder(holder: VH, position: Int) {
            holder.text.text = queries[position]
            holder.itemView.setOnClickListener { onClick(queries[position]) }
        }
        override fun getItemCount() = queries.size
    }
}
