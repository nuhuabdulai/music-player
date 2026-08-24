package com.polymath.musicplayer.fragments

import android.content.Context
import android.os.Bundle
import androidx.fragment.app.viewModels
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.ImageButton
import android.widget.ImageView
import android.widget.ProgressBar
import android.widget.TextView
import android.widget.Toast
import androidx.fragment.app.Fragment
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.polymath.musicplayer.AppScope
import com.polymath.musicplayer.GDriveTokenManager
import com.bumptech.glide.Glide
import com.polymath.musicplayer.NowPlayingActivity
import com.polymath.musicplayer.PlayerState
import com.polymath.musicplayer.R
import com.polymath.musicplayer.OfflineDownloadManager
import com.polymath.musicplayer.api.ApiClient
import com.polymath.musicplayer.data.MusicRepository
import com.polymath.musicplayer.data.DriveFolderConfig
import com.polymath.musicplayer.model.GDriveFile
import com.polymath.musicplayer.model.OnlineSong
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.util.Calendar

class HomeFragment : Fragment() {

    private val vm: com.polymath.musicplayer.ui.HomeViewModel by viewModels()

    private lateinit var greetingText: TextView
    private lateinit var greetingSub: TextView
    private lateinit var recentRecycler: RecyclerView
    private lateinit var noRecentText: TextView
    private lateinit var recentLabel: TextView
    private lateinit var homeProgress: ProgressBar
    private lateinit var genreAfrobeats: RecyclerView
    private lateinit var genrePop: RecyclerView
    private lateinit var genreHipHop: RecyclerView
    private lateinit var genreRnb: RecyclerView
    private lateinit var moodRecycler: RecyclerView
    private lateinit var driveLabel: TextView
    private lateinit var driveProgress: ProgressBar
    private lateinit var driveAfrobeats: RecyclerView
    private lateinit var driveHipHop: RecyclerView
    private lateinit var driveHiplife: RecyclerView
    private lateinit var labelAfrobeats: TextView
    private lateinit var labelHipHop: TextView
    private lateinit var labelHiplife: TextView

    private val prefs by lazy { requireContext().getSharedPreferences("play_history", Context.MODE_PRIVATE) }

    private val genreQueries = listOf(
        "Afrobeats hits",
        "Pop hits",
        "Hip Hop rap hits",
        "R&B slow jams"
    )
    private val genreLabels = listOf("Afrobeats", "Pop", "Hip Hop", "R&B")

    private data class DriveGenreRow(val label: String, val folderId: String, val recycler: RecyclerView?)

    override fun onCreateView(inflater: LayoutInflater, container: ViewGroup?, savedInstanceState: Bundle?): View? {
        return inflater.inflate(R.layout.fragment_home, container, false)
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)

        greetingText = view.findViewById(R.id.greetingText)
        greetingSub = view.findViewById(R.id.greetingSub)
        recentRecycler = view.findViewById(R.id.recentRecycler)
        noRecentText = view.findViewById(R.id.noRecentText)
        recentLabel = view.findViewById(R.id.recentLabel)
        homeProgress = view.findViewById(R.id.homeProgress)
        genreAfrobeats = view.findViewById(R.id.genreAfrobeats)
        genrePop = view.findViewById(R.id.genrePop)
        genreHipHop = view.findViewById(R.id.genreHipHop)
        genreRnb = view.findViewById(R.id.genreRnb)
        driveLabel = view.findViewById(R.id.driveLabel)
        driveProgress = view.findViewById(R.id.driveProgress)
        driveAfrobeats = view.findViewById(R.id.driveAfrobeats)
        driveHipHop = view.findViewById(R.id.driveHipHop)
        driveHiplife = view.findViewById(R.id.driveHiplife)
        labelAfrobeats = view.findViewById(R.id.labelAfrobeats)
        labelHipHop = view.findViewById(R.id.labelHipHop)
        labelHiplife = view.findViewById(R.id.labelHiplife)

        view.findViewById<View>(R.id.homeSettings)?.setOnClickListener {
            val ctx = context ?: return@setOnClickListener
            startActivity(android.content.Intent(ctx, com.polymath.musicplayer.SettingsActivity::class.java))
        }

        val hour = Calendar.getInstance().get(Calendar.HOUR_OF_DAY)
        val greeting = when {
            hour < 12 -> "Good Morning"
            hour < 17 -> "Good Afternoon"
            hour < 21 -> "Good Evening"
            else -> "Good Night"
        }
        greetingText.text = greeting

        view.findViewById<View>(R.id.searchBarContainer)?.setOnClickListener {
            (activity as? HomeActivity)?.switchToTab(R.id.nav_search)
        }

        view.findViewById<View>(R.id.heroCard)?.setOnClickListener {
            (activity as? HomeActivity)?.switchToTab(R.id.nav_library)
        }

        view.findViewById<View>(R.id.actionLocalMusic)?.setOnClickListener {
            (activity as? HomeActivity)?.switchToTab(R.id.nav_library)
        }
        view.findViewById<View>(R.id.actionDiscover)?.setOnClickListener {
            (activity as? HomeActivity)?.switchToTab(R.id.nav_discover)
        }
        view.findViewById<View>(R.id.actionAiMusic)?.setOnClickListener {
            (activity as? HomeActivity)?.switchToTab(R.id.nav_ai_music)
        }

        recentRecycler.layoutManager = LinearLayoutManager(context, LinearLayoutManager.HORIZONTAL, false)
        genreAfrobeats.layoutManager = LinearLayoutManager(context, LinearLayoutManager.HORIZONTAL, false)
        genrePop.layoutManager = LinearLayoutManager(context, LinearLayoutManager.HORIZONTAL, false)
        genreHipHop.layoutManager = LinearLayoutManager(context, LinearLayoutManager.HORIZONTAL, false)
        genreRnb.layoutManager = LinearLayoutManager(context, LinearLayoutManager.HORIZONTAL, false)

        moodRecycler = view.findViewById(R.id.moodRecycler)
        moodRecycler.layoutManager = LinearLayoutManager(context, LinearLayoutManager.HORIZONTAL, false)
        loadMoodPlaylists()

        loadRecent()
        loadGenreRows()
        loadDriveSongs()
    }

    override fun onResume() {
        super.onResume()
        loadRecent()
    }

    override fun onPause() {
        super.onPause()
    }

    private fun loadRecent() {
        val history = prefs.getString("history_json", null)
        if (history.isNullOrBlank()) {
            recentRecycler.visibility = View.GONE
            noRecentText.visibility = View.VISIBLE
            recentLabel.visibility = View.GONE
            return
        }
        val entries = try {
            history.split("|||").filter { it.isNotBlank() }.take(10).mapNotNull { entry ->
                val parts = entry.split(":::")
                if (parts.size >= 4) OnlineSong(
                    id = parts[0], title = parts[1], artist = parts[2],
                    artworkUrl = if (parts[3].isNotBlank()) parts[3] else null,
                    audioUrl = "", durationMs = 0, source = "history",
                    videoId = if (parts.size > 4) parts[4] else null
                ) else null
            }
        } catch (_: Exception) { emptyList() }

        if (entries.isEmpty()) {
            recentRecycler.visibility = View.GONE
            noRecentText.visibility = View.VISIBLE
            recentLabel.visibility = View.GONE
        } else {
            recentRecycler.visibility = View.VISIBLE
            noRecentText.visibility = View.GONE
            recentLabel.visibility = View.VISIBLE
            recentRecycler.adapter = CompactSongAdapter(entries) { song -> playSong(song, entries) }
        }
    }

    private fun loadGenreRows() {
        val recyclers = listOf(genreAfrobeats, genrePop, genreHipHop, genreRnb)
        vm.load(genreQueries.toList())
        viewLifecycleOwner.lifecycleScope.launch {
            vm.genreRows.collect { results ->
                if (!isAdded || context == null || results.isEmpty()) return@collect
                results.forEach { (index, songs) ->
                    if (index < recyclers.size && songs.isNotEmpty()) {
                        val ctx = context ?: return@collect
                        val header = LayoutInflater.from(ctx).inflate(R.layout.item_genre_header, recyclers[index], false)
                        header.findViewById<TextView>(R.id.genreHeaderTitle).text = genreLabels[index]
                        header.setOnClickListener {
                            (activity as? HomeActivity)?.switchToTab(R.id.nav_search)
                        }
                        val adapter = CompactSongAdapter(songs) { song -> playSong(song, songs) }
                        recyclers[index].adapter = HeaderedSongAdapter(header, adapter)
                    }
                }
                homeProgress.visibility = View.GONE
            }
        }
    }

    private fun loadMoodPlaylists() {
        val moods = listOf(
            MoodItem("Chill Vibes", "chill relaxing lo-fi vibes", "🌊"),
            MoodItem("Workout", "workout gym motivation hype", "💪"),
            MoodItem("Party", "party dance club bangers", "🎉"),
            MoodItem("Focus", "focus study deep concentration", "🧠"),
            MoodItem("Romantic", "romantic love slow jams", "❤️"),
            MoodItem("Sleep", "sleep calm ambient peaceful", "🌙"),
            MoodItem("Happy", "happy upbeat feel-good music", "😊"),
            MoodItem("Sad", "sad emotional heartbreak songs", "😢"),
            MoodItem("Road Trip", "road trip driving music vibes", "🚗"),
            MoodItem("Morning", "morning coffee chill good vibes", "☀️")
        )

        val adapter = MoodPlaylistAdapter(moods) { mood ->
            searchMood(mood.query)
        }
        moodRecycler.adapter = adapter
    }

    private fun searchMood(query: String) {
        AppScope.scope.launch {
            try {
                val response = MusicRepository.search(requireContext(), query) ?: return@launch
                val songs = response.songs.map { it.toOnlineSong() }
                withContext(Dispatchers.Main) {
                    if (!isAdded || context == null) return@withContext
                    if (songs.isNotEmpty()) {
                        playSong(songs.first(), songs)
                    }
                }
            } catch (_: Exception) {}
        }
    }

    private fun playSong(song: OnlineSong, rowSongs: List<OnlineSong> = emptyList()) {
        val videoId = song.videoId ?: return
        val ctx = context ?: return
        if (rowSongs.isNotEmpty()) {
            val queueList = rowSongs.mapNotNull { s ->
                s.videoId?.let { it to s }
            }
            if (queueList.isNotEmpty()) {
                val idx = queueList.indexOfFirst { it.second.id == song.id }.coerceAtLeast(0)
                PlayerState.setQueue(queueList, idx)
            }
        }
        PlayerState.playFromVideoId(videoId, song)
        startActivity(android.content.Intent(ctx, NowPlayingActivity::class.java))
    }

    private fun loadDriveSongs() {
        data class GenreFolder(val label: String, val folderId: String, val recycler: RecyclerView, val labelView: TextView)

        val defaultFolders = listOf(
            DriveFolderConfig("Afrobeats", "1DZrWymhBTSTqr3g2Ec47ra0949qHnNcu"),
            DriveFolderConfig("Hip Hop", "1Ov4GGmWc8TtXtzO9pyvBdxJvo09pWs3q"),
            DriveFolderConfig("Hiplife", "1LLwkTpZ98KDtXIOqfEzvWjpzKx1Dd8Wy")
        )
        val slots = listOf(driveAfrobeats to labelAfrobeats, driveHipHop to labelHipHop, driveHiplife to labelHiplife)

        AppScope.scope.launch {
            val defs = vm.driveFolders.value ?: MusicRepository.appConfig(requireContext())?.driveFolders?.take(3) ?: defaultFolders
            val folders = defs.mapIndexed { i, d ->
                GenreFolder(d.label, d.folderId, slots[i].first, slots[i].second)
            }

            val loadedCount = java.util.concurrent.atomic.AtomicInteger(0)
            val totalFolders = folders.size

            folders.forEach { folder ->
                loadFolderSongs(folder.label, folder.folderId, folder.recycler, folder.labelView) {
                    loadedCount.incrementAndGet()
                    if (loadedCount.get() >= totalFolders && isAdded && context != null) {
                        driveProgress.visibility = View.GONE
                        val anyVisible = folders.any { it.recycler.visibility == View.VISIBLE }
                        if (anyVisible) driveLabel.visibility = View.VISIBLE
                    }
                }
            }
        }
    }

    private fun loadFolderSongs(label: String, folderId: String, recycler: RecyclerView, labelView: TextView, onDone: () -> Unit = {}) {
        AppScope.scope.launch {
            try {
                val ctx = context ?: run { onDone(); return@launch }
                val token = GDriveTokenManager.getAccessToken(ctx) ?: run { onDone(); return@launch }
                val q = "trashed = false and '$folderId' in parents and (mimeType contains 'audio/' or name contains '.mp3' or name contains '.m4a')"
                val url = "https://www.googleapis.com/drive/v3/files?q=${java.net.URLEncoder.encode(q, "UTF-8")}&fields=files(id,name,mimeType,size)&orderBy=name&pageSize=50"
                val body = withContext(Dispatchers.IO) {
                    var conn: java.net.HttpURLConnection? = null
                    try {
                        conn = java.net.URL(url).openConnection() as java.net.HttpURLConnection
                        conn.setRequestProperty("Authorization", "Bearer $token")
                        conn.connectTimeout = 10000
                        conn.readTimeout = 10000
                        if (conn.responseCode == 200) conn.inputStream.bufferedReader().readText() else null
                    } catch (_: Exception) { null }
                    finally { conn?.disconnect() }
                }
                if (body != null) {
                    val json = JSONObject(body)
                    val arr = json.optJSONArray("files")
                    if (arr != null && arr.length() > 0) {
                        val songs = mutableListOf<OnlineSong>()
                        for (i in 0 until arr.length()) {
                            val f = arr.getJSONObject(i)
                            if (f.optString("mimeType") == "application/vnd.google-apps.folder") continue
                            val fileId = f.optString("id")
                            val name = f.optString("name").substringBeforeLast(".")
                            songs.add(OnlineSong(
                                id = "gdrive_$fileId", title = name, artist = label,
                                artworkUrl = null, audioUrl = GDriveTokenManager.getDirectUrl(fileId),
                                durationMs = 0, source = "Drive", videoId = fileId
                            ))
                        }
                        if (songs.isNotEmpty()) {
                            withContext(Dispatchers.Main) {
                                if (isAdded && context != null) {
                                    recycler.layoutManager = androidx.recyclerview.widget.LinearLayoutManager(context, androidx.recyclerview.widget.LinearLayoutManager.HORIZONTAL, false)
                                    recycler.adapter = DriveSongAdapter(songs) { song ->
                                        playDriveSong(song, songs)
                                    }
                                    recycler.visibility = View.VISIBLE
                                    labelView.visibility = View.VISIBLE
                                }
                            }
                        }
                    }
                }
            } catch (_: Exception) {}
            withContext(Dispatchers.Main) { onDone() }
        }
    }

    private fun playDriveSong(song: OnlineSong, rowSongs: List<OnlineSong> = emptyList()) {
        val fileId = song.videoId ?: return
        lifecycleScope.launch {
            if (!isAdded) return@launch
            val ctx = context ?: return@launch
            val token = GDriveTokenManager.getAccessToken(ctx)
            if (token == null) {
                Toast.makeText(ctx, "Google Drive not connected", Toast.LENGTH_SHORT).show()
                return@launch
            }
            if (rowSongs.isNotEmpty()) {
                val queueList = rowSongs.mapNotNull { s ->
                    s.videoId?.let { it to s }
                }
                val idx = queueList.indexOfFirst { it.second.id == song.id }.coerceAtLeast(0)
                PlayerState.setQueue(queueList, idx)
            }
            val streamUrl = GDriveTokenManager.getDirectUrl(fileId)
            PlayerState.play(streamUrl, song)
            startActivity(android.content.Intent(ctx, NowPlayingActivity::class.java))
        }
    }

    inner class DriveSongAdapter(
        private val songs: List<OnlineSong>,
        private val onClick: (OnlineSong) -> Unit
    ) : RecyclerView.Adapter<DriveSongAdapter.VH>() {
        inner class VH(view: View) : RecyclerView.ViewHolder(view) {
            val art: ImageView = view.findViewById(R.id.driveArt)
            val title: TextView = view.findViewById(R.id.driveTitle)
            val artist: TextView = view.findViewById(R.id.driveArtist)
        }
        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): VH {
            return VH(LayoutInflater.from(parent.context).inflate(R.layout.item_drive_song, parent, false))
        }
        override fun onBindViewHolder(holder: VH, position: Int) {
            val song = songs[position]
            holder.title.text = song.title
            holder.artist.text = song.artist
            // Try to load artwork from thumbnail or use placeholder
            val url = song.artworkUrl
            if (!url.isNullOrBlank()) {
                Glide.with(holder.itemView.context).load(url)
                    .placeholder(R.drawable.ic_music_note).centerCrop().into(holder.art)
            }
            holder.itemView.setOnClickListener { onClick(song) }
        }
        override fun getItemCount() = songs.size
    }

    inner class CompactSongAdapter(
        private val songs: List<OnlineSong>,
        private val onClick: (OnlineSong) -> Unit
    ) : RecyclerView.Adapter<CompactSongAdapter.VH>() {
        inner class VH(view: View) : RecyclerView.ViewHolder(view) {
            val art: ImageView = view.findViewById(R.id.compactArt)
            val title: TextView = view.findViewById(R.id.compactTitle)
            val artist: TextView = view.findViewById(R.id.compactArtist)
            val downloadBtn: ImageButton? = view.findViewById(R.id.compactDownload)
            val downloadProgress: ProgressBar? = view.findViewById(R.id.compactDownloadProgress)
        }
        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): VH {
            return VH(LayoutInflater.from(parent.context).inflate(R.layout.item_song_compact, parent, false))
        }
        override fun onBindViewHolder(holder: VH, position: Int) {
            val song = songs[position]
            holder.title.text = song.title
            holder.artist.text = song.artist
            if (!song.artworkUrl.isNullOrBlank()) {
                Glide.with(holder.itemView.context).load(song.artworkUrl)
                    .placeholder(R.drawable.ic_music_note).centerCrop().into(holder.art)
            }
            holder.itemView.setOnClickListener { onClick(song) }

            holder.downloadBtn?.let { btn ->
                btn.visibility = View.VISIBLE
                val videoId = song.videoId
                if (videoId != null) {
                    if (OfflineDownloadManager.isDownloaded(holder.itemView.context, videoId)) {
                        btn.setImageResource(R.drawable.ic_check)
                        btn.imageTintList = android.content.res.ColorStateList.valueOf(0xFF10B981.toInt())
                        btn.setOnClickListener {
                            Toast.makeText(holder.itemView.context, "Already downloaded", Toast.LENGTH_SHORT).show()
                        }
                    } else {
                        btn.setImageResource(R.drawable.ic_download)
                        btn.imageTintList = android.content.res.ColorStateList.valueOf(0xFF888888.toInt())
                        btn.setOnClickListener {
                            OfflineDownloadManager.downloadSong(holder.itemView.context, song)
                            Toast.makeText(holder.itemView.context, "Downloading: ${song.title}", Toast.LENGTH_SHORT).show()
                            btn.visibility = View.GONE
                            holder.itemView.findViewById<ProgressBar>(R.id.compactDownloadProgress)?.visibility = View.VISIBLE
                        }
                    }
                } else {
                    btn.visibility = View.GONE
                }
            }
        }
        override fun getItemCount() = songs.size
    }

    inner class HeaderedSongAdapter(
        private val header: View,
        private val adapter: CompactSongAdapter
    ) : RecyclerView.Adapter<RecyclerView.ViewHolder>() {
        private val TYPE_HEADER = 0
        private val TYPE_ITEM = 1
        override fun getItemViewType(position: Int) = if (position == 0) TYPE_HEADER else TYPE_ITEM
        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): RecyclerView.ViewHolder {
            return if (viewType == TYPE_HEADER) object : RecyclerView.ViewHolder(header) {}
            else adapter.onCreateViewHolder(parent, viewType)
        }
        override fun onBindViewHolder(holder: RecyclerView.ViewHolder, position: Int) {
            if (position > 0) adapter.onBindViewHolder(holder as CompactSongAdapter.VH, position - 1)
        }
        override fun getItemCount() = adapter.itemCount + 1
    }

    inner class MoodPlaylistAdapter(
        private val moods: List<MoodItem>,
        private val onClick: (MoodItem) -> Unit
    ) : RecyclerView.Adapter<MoodPlaylistAdapter.VH>() {

        inner class VH(view: View) : RecyclerView.ViewHolder(view) {
            val name: TextView = view.findViewById(R.id.moodItemName)
            val emoji: TextView = view.findViewById(R.id.moodItemEmoji)
        }

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): VH {
            return VH(LayoutInflater.from(parent.context).inflate(R.layout.item_mood_playlist, parent, false))
        }

        override fun onBindViewHolder(holder: VH, position: Int) {
            val mood = moods[position]
            holder.name.text = mood.name
            holder.emoji.text = mood.emoji
            holder.itemView.setOnClickListener { onClick(mood) }
        }

        override fun getItemCount() = moods.size
    }

    data class MoodItem(val name: String, val query: String, val emoji: String)
}
