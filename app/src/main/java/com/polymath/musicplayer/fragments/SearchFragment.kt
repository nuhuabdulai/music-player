package com.polymath.musicplayer.fragments

import android.content.Context
import android.os.Bundle
import androidx.fragment.app.viewModels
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
import com.polymath.musicplayer.data.MusicRepository
import com.polymath.musicplayer.model.ExtractorSong
import com.polymath.musicplayer.model.OnlineSong
import okhttp3.MediaType.Companion.toMediaTypeOrNull
import okhttp3.RequestBody.Companion.asRequestBody
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

class SearchFragment : Fragment() {

    private val vm: com.polymath.musicplayer.ui.SearchViewModel by viewModels()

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
    private lateinit var singSearchBtn: ImageButton
    private lateinit var findSongBanner: android.widget.TextView
    private var searchByLyrics = false
    private var mediaRecorder: android.media.MediaRecorder? = null
    private val recordHandler = android.os.Handler(android.os.Looper.getMainLooper())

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
        singSearchBtn = view.findViewById(R.id.singSearchBtn)
        singSearchBtn.setOnClickListener {
            if (mediaRecorder != null) { stopRecordingAndMatch(); return@setOnClickListener }
            if (androidx.core.content.ContextCompat.checkSelfPermission(requireContext(), android.Manifest.permission.RECORD_AUDIO) == android.content.pm.PackageManager.PERMISSION_GRANTED) {
                startRecording()
            } else {
                requestPermissions(arrayOf(android.Manifest.permission.RECORD_AUDIO), 771)
            }
        }
        findSongBanner = view.findViewById(R.id.findSongBanner)
        findSongBanner.setOnClickListener {
            if (!searchByLyrics) lyricsSearchBtn.performClick()
            searchInput.requestFocus()
            searchInput.setSelection(searchInput.text.length)
        }
        lyricsSearchBtn.setOnClickListener {
            searchByLyrics = !searchByLyrics
            lyricsSearchBtn.alpha = if (searchByLyrics) 1.0f else 0.5f
            if (searchByLyrics) {
                searchInput.hint = "Lyrics or describe the song..."
                android.widget.Toast.makeText(context, "Type lyrics you remember, or describe the song and AI will find it", android.widget.Toast.LENGTH_LONG).show()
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
                    if (::findSongBanner.isInitialized) findSongBanner.visibility = View.VISIBLE
                }
            }
        })

        loadTrending()

        OfflineDownloadManager.addDownloadListener(downloadListener)
    }

    override fun onDestroyView() {
        super.onDestroyView()
        releaseRecorder()
        OfflineDownloadManager.removeDownloadListener(downloadListener)
    }

    private fun loadTrending() {
        viewLifecycleOwner.lifecycleScope.launch {
            vm.trending.collect { resp ->
                if (!isAdded || context == null) return@collect
                if (resp?.songs?.isNotEmpty() == true) {
                    trendingLabel.visibility = View.VISIBLE
                    trendingRecycler.visibility = View.VISIBLE
                    trendingSongsList = resp.songs
                    if (trendingRecycler.adapter == null) {
                        trendingRecycler.adapter = TrendingAdapter(resp.songs) { song -> playTrendingSong(song) }
                    }
                }
            }
        }
    }

    private fun performSearch(query: String) {
        if (!isAdded || context == null) return
        progressBar.visibility = View.VISIBLE
        browseSection.visibility = View.GONE
        recyclerView.visibility = View.GONE
        searchHint.visibility = View.GONE
        findSongBanner.visibility = View.GONE

        saveToHistory(query)
        recentRecycler.adapter = RecentAdapter(loadHistory()) { q ->
            searchInput.setText(q)
            performSearch(q)
        }

        vm.search(query, searchByLyrics)

        viewLifecycleOwner.lifecycleScope.launch {
            vm.results.collect { state ->
                if (!isAdded || context == null || state.query != query) return@collect
                progressBar.visibility = View.GONE
                when {
                    state.loading -> progressBar.visibility = View.VISIBLE
                    state.error != null -> {
                        searchHint.text = state.error
                        searchHint.visibility = View.VISIBLE
                    }
                    state.songs.isEmpty() -> {
                        searchHint.text = if (searchByLyrics)
                            "Couldn't identify \"$query\".\nTry more lyrics, or describe the melody, mood, era or video."
                        else "No results for \"$query\""
                        searchHint.visibility = View.VISIBLE
                    }
                    else -> {
                        if (state.aiMatch != null) {
                            searchHint.text = state.aiMatch
                            searchHint.visibility = View.VISIBLE
                        }
                        recyclerView.visibility = View.VISIBLE
                        adapter.updateSongs(state.songs)
                    }
                }
            }
        }
    }

    private fun startRecording() {
        try {
            val outFile = java.io.File(requireContext().cacheDir, "sing_match.m4a")
            if (outFile.exists()) outFile.delete()
            mediaRecorder = if (android.os.Build.VERSION.SDK_INT >= 31) {
                android.media.MediaRecorder(requireContext())
            } else {
                @Suppress("DEPRECATION") android.media.MediaRecorder()
            }
            mediaRecorder?.apply {
                setAudioSource(android.media.MediaRecorder.AudioSource.VOICE_RECOGNITION)
                setOutputFormat(android.media.MediaRecorder.OutputFormat.MPEG_4)
                setAudioEncoder(android.media.MediaRecorder.AudioEncoder.AAC)
                setAudioSamplingRate(44100)
                setAudioEncodingBitRate(128000)
                setMaxDuration(10000)
                setOutputFile(outFile.absolutePath)
                setOnInfoListener { _, what, _ -> if (what == android.media.MediaRecorder.MEDIA_RECORDER_INFO_MAX_DURATION_REACHED) stopRecordingAndMatch() }
                prepare()
                start()
            }
            findSongBanner.visibility = View.VISIBLE
            browseSection.visibility = View.GONE
            recyclerView.visibility = View.GONE
            searchHint.text = "🎤 Listening for 10 seconds... play the song near the phone"
            searchHint.visibility = View.VISIBLE
            singSearchBtn.alpha = 0.3f
            recordHandler.postDelayed({ if (mediaRecorder != null) stopRecordingAndMatch() }, 11000)
        } catch (e: Exception) {
            Toast.makeText(context, "Mic error: ${e.message}", Toast.LENGTH_SHORT).show()
            releaseRecorder()
        }
    }

    private fun stopRecordingAndMatch() {
        val recorder = mediaRecorder ?: return
        mediaRecorder = null
        recordHandler.removeCallbacksAndMessages(null)
        try { recorder.stop() } catch (_: Exception) {}
        recorder.release()
        singSearchBtn.alpha = 1.0f
        searchHint.text = "Identifying..."
        progressBar.visibility = View.VISIBLE
        val audioFile = java.io.File(requireContext().cacheDir, "sing_match.m4a")
        if (!audioFile.exists() || audioFile.length() < 2000) {
            progressBar.visibility = View.GONE
            searchHint.text = "Didn't catch that. Try again closer to the speaker."
            return
        }
        AppScope.scope.launch {
            try {
                val body = audioFile.asRequestBody("application/octet-stream".toMediaTypeOrNull())
                val found = withContext(Dispatchers.IO) { ApiClient.extractorApi.findSongByAudio(body) }
                val songs = found.songs.map { it.toOnlineSong() }
                withContext(Dispatchers.Main) {
                    if (!isAdded || context == null) return@withContext
                    progressBar.visibility = View.GONE
                    if (songs.isEmpty()) {
                        searchHint.text = "Couldn't identify that audio.\nPlay the actual song loudly near the mic for best results."
                        searchHint.visibility = View.VISIBLE
                        findSongBanner.visibility = View.VISIBLE
                    } else {
                        searchHint.text = when (found.source) {
                            "audio_guess" -> "Not sure — is it one of these?"
                            "audio_speed" -> found.note ?: "Matched a sped-up/slowed version"
                            "online" -> "Found online: ${found.matchedLocal?.title ?: ""} (${found.confidence ?: 0}%)"
                            else -> "Matched: ${found.matchedLocal?.title ?: found.songs.firstOrNull()?.title ?: ""} (${found.confidence ?: 0}% sure)"
                        }
                        searchHint.visibility = View.VISIBLE
                        recyclerView.visibility = View.VISIBLE
                        adapter.updateSongs(songs)
                    }
                }
            } catch (e: Exception) {
                withContext(Dispatchers.Main) {
                    if (!isAdded || context == null) return@withContext
                    progressBar.visibility = View.GONE
                    searchHint.text = "Identification failed: ${e.message}"
                    searchHint.visibility = View.VISIBLE
                    findSongBanner.visibility = View.VISIBLE
                }
            }
        }
    }

    private fun releaseRecorder() {
        recordHandler.removeCallbacksAndMessages(null)
        mediaRecorder?.let {
            try { it.stop() } catch (_: Exception) {}
            try { it.release() } catch (_: Exception) {}
        }
        mediaRecorder = null
        singSearchBtn.alpha = 1.0f
    }

    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, grantResults: IntArray) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (requestCode == 771 && grantResults.isNotEmpty() && grantResults[0] == android.content.pm.PackageManager.PERMISSION_GRANTED) {
            startRecording()
        } else if (requestCode == 771) {
            Toast.makeText(context, "Microphone permission needed to identify songs", Toast.LENGTH_LONG).show()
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
