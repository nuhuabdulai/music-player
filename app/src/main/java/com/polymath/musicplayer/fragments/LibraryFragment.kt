package com.polymath.musicplayer.fragments

import android.content.Intent
import android.os.Bundle
import android.os.Environment
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.CheckBox
import android.widget.FrameLayout
import android.widget.ImageButton
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.TextView
import android.widget.Toast
import androidx.fragment.app.Fragment
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.bumptech.glide.Glide
import com.google.android.material.tabs.TabLayout
import com.polymath.musicplayer.NowPlayingActivity
import com.polymath.musicplayer.OfflineDownloadManager
import com.polymath.musicplayer.PlayerState
import com.polymath.musicplayer.FavoritesManager
import com.polymath.musicplayer.PlaylistManager
import com.polymath.musicplayer.R
import com.polymath.musicplayer.model.OnlineSong
import com.polymath.musicplayer.UiUtils
import java.io.File

class LibraryFragment : Fragment(), OfflineDownloadManager.DownloadListener {

    private lateinit var recyclerView: RecyclerView
    private lateinit var songCount: TextView
    private lateinit var noSongsText: TextView
    private lateinit var localContainer: LinearLayout
    private lateinit var driveContainer: FrameLayout
    private lateinit var googleDriveCard: LinearLayout
    private lateinit var tabLayout: TabLayout
    private lateinit var sortBar: LinearLayout

    private var currentTab = 0
    private var openPlaylistId: String? = null
    private var searchText = ""

    private var downloadsHeader: View? = null
    private var downloadsCount: TextView? = null
    private var downloadsSize: TextView? = null
    private var storageUsed: TextView? = null
    private var storageBar: ProgressBar? = null
    private var playAllBtn: TextView? = null
    private var shuffleAllBtn: TextView? = null
    private var selectBar: LinearLayout? = null
    private var selectAllCheck: CheckBox? = null
    private var selectCount: TextView? = null
    private var deleteSelectedBtn: TextView? = null
    private var cancelSelectBtn: TextView? = null
    private var exportSelectedBtn: TextView? = null

    private var selectMode = false
    private val selectedIds = mutableSetOf<String>()
    private var downloadedSongsCache: List<OfflineDownloadManager.DownloadedSongInfo> = emptyList()

    private var currentAdapter: UnifiedDownloadAdapter? = null

    override fun onCreateView(inflater: LayoutInflater, container: ViewGroup?, savedInstanceState: Bundle?): View? {
        return inflater.inflate(R.layout.fragment_library, container, false)
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)
        recyclerView = view.findViewById(R.id.localRecycler)
        songCount = view.findViewById(R.id.songCount)
        noSongsText = view.findViewById(R.id.noSongsText)
        localContainer = view.findViewById(R.id.localContainer)
        driveContainer = view.findViewById(R.id.driveContainer)
        googleDriveCard = view.findViewById(R.id.googleDriveCard)
        tabLayout = view.findViewById(R.id.libraryTabs)
        sortBar = view.findViewById(R.id.sortBar)
        val searchBox = view.findViewById<android.widget.EditText>(R.id.librarySearch)
        searchBox.addTextChangedListener(object : android.text.TextWatcher {
            override fun afterTextChanged(s: android.text.Editable?) { searchText = s?.toString() ?: ""; refreshTab() }
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {}
        })

        recyclerView.layoutManager = LinearLayoutManager(context)

        tabLayout.addTab(tabLayout.newTab().setText("Saved"))
        tabLayout.addTab(tabLayout.newTab().setText("Liked"))
        tabLayout.addTab(tabLayout.newTab().setText("Recent"))
        tabLayout.addTab(tabLayout.newTab().setText("Lists"))

        tabLayout.addOnTabSelectedListener(object : TabLayout.OnTabSelectedListener {
            override fun onTabSelected(tab: TabLayout.Tab) {
                currentTab = tab.position
                when (tab.position) {
                    0 -> showDownloads()
                    1 -> showFavorites()
                    2 -> showHistory()
                    3 -> showPlaylists()
                }
            }
            override fun onTabUnselected(tab: TabLayout.Tab) {}
            override fun onTabReselected(tab: TabLayout.Tab) {}
        })

        googleDriveCard.visibility = View.GONE

        OfflineDownloadManager.addDownloadListener(this)
    }

    override fun onResume() {
        super.onResume()
        when (currentTab) {
            1 -> showFavorites()
            2 -> showHistory()
            3 -> showPlaylists(openPlaylistId)
            else -> showDownloads()
        }
    }

    override fun onDestroyView() {
        super.onDestroyView()
        OfflineDownloadManager.removeDownloadListener(this)
    }

    override fun onDownloadComplete(videoId: String) {
        activity?.runOnUiThread { showDownloads() }
    }

    override fun onDownloadFailed(videoId: String, error: String) {
        activity?.runOnUiThread {
            context?.let { ctx ->
                Toast.makeText(ctx, "Download failed: $error", Toast.LENGTH_SHORT).show()
            }
        }
    }

    override fun onProgressUpdate(videoId: String, progress: Int) {
        activity?.runOnUiThread {
            currentAdapter?.updateProgress(videoId, progress)
        }
    }

    private fun showDownloads() {
        exitSelectMode()
        localContainer.visibility = View.VISIBLE
        driveContainer.visibility = View.GONE
        sortBar.visibility = View.GONE
        googleDriveCard.visibility = View.GONE

        val ctx = context ?: return
        downloadedSongsCache = OfflineDownloadManager.getDownloadedSongs(ctx)
            .sortedBy { it.title.lowercase() }
            .filter { matches(OnlineSong(it.id, it.title, it.artist, null, "", 0, "Offline")) }
        val downloading = OfflineDownloadManager.getDownloadingSongs()

        if (downloadedSongsCache.isEmpty() && downloading.isEmpty() && searchText.isNotBlank()) {
            noSongsText.text = "No matches for \"$searchText\""
            noSongsText.visibility = View.VISIBLE
            recyclerView.visibility = View.GONE
            songCount.text = "0 results"
            currentAdapter = null
            return
        }

        val totalItems = downloadedSongsCache.size + downloading.size

        if (totalItems == 0) {
            noSongsText.text = "No downloaded songs yet.\nSearch for music and tap the download button to save songs offline."
            noSongsText.visibility = View.VISIBLE
            recyclerView.visibility = View.GONE
            songCount.text = "0 downloads"
            currentAdapter = null
            return
        }

        noSongsText.visibility = View.GONE
        recyclerView.visibility = View.VISIBLE
        songCount.text = "${downloadedSongsCache.size} downloads"

        buildDownloadsHeader()
        buildUnifiedList(downloading)
    }

    private fun buildDownloadsHeader() {
        val ctx = context ?: return
        val header = LayoutInflater.from(ctx).inflate(R.layout.downloads_header, recyclerView, false)
        downloadsCount = header.findViewById(R.id.downloadsCount)
        downloadsSize = header.findViewById(R.id.downloadsSize)
        storageUsed = header.findViewById(R.id.storageUsed)
        storageBar = header.findViewById(R.id.storageBar)
        playAllBtn = header.findViewById(R.id.playAllBtn)
        shuffleAllBtn = header.findViewById(R.id.shuffleAllBtn)
        selectBar = header.findViewById(R.id.selectBar)
        selectAllCheck = header.findViewById(R.id.selectAllCheck)
        selectCount = header.findViewById(R.id.selectCount)
        deleteSelectedBtn = header.findViewById(R.id.deleteSelectedBtn)
        exportSelectedBtn = header.findViewById(R.id.exportSelectedBtn)
        cancelSelectBtn = header.findViewById(R.id.cancelSelectBtn)

        val totalSize = calculateTotalSize()
        val totalSizeStr = UiUtils.formatSize(totalSize)
        downloadsCount?.text = "${downloadedSongsCache.size} songs • $totalSizeStr"

        val storageInfo = getStorageInfo()
        downloadsSize?.text = totalSizeStr
        storageUsed?.text = "of ${storageInfo.first} device storage"
        storageBar?.max = 100
        storageBar?.progress = storageInfo.second

        playAllBtn?.setOnClickListener { playAll(false) }
        shuffleAllBtn?.setOnClickListener { playAll(true) }

        selectAllCheck?.setOnCheckedChangeListener { _, isChecked ->
            if (isChecked) {
                selectedIds.addAll(downloadedSongsCache.mapNotNull { it.videoId })
            } else {
                selectedIds.clear()
            }
            recyclerView.adapter?.notifyDataSetChanged()
            updateSelectCount()
        }

        deleteSelectedBtn?.setOnClickListener {
            if (selectedIds.isEmpty()) return@setOnClickListener
            val count = selectedIds.size
            val ctx = context ?: return@setOnClickListener
            android.app.AlertDialog.Builder(ctx)
                .setTitle("Delete $count songs")
                .setMessage("Remove ${selectedIds.size} downloaded songs from device?")
                .setPositiveButton("Delete") { _, _ ->
                    selectedIds.forEach { vid ->
                        OfflineDownloadManager.deleteSong(ctx, vid)
                    }
                    selectedIds.clear()
                    showDownloads()
                }
                .setNegativeButton("Cancel", null)
                .show()
        }

        cancelSelectBtn?.setOnClickListener { exitSelectMode() }
        exportSelectedBtn?.setOnClickListener { exportSelected() }

        downloadsHeader = header
    }

    private fun buildUnifiedList(downloading: List<OfflineDownloadManager.DownloadState>) {
        val header = downloadsHeader ?: return
        val adapter = UnifiedDownloadAdapter(header, downloadedSongsCache, downloading)
        currentAdapter = adapter
        recyclerView.adapter = adapter
    }

    private fun playSong(info: OfflineDownloadManager.DownloadedSongInfo) {
        val ctx = context ?: return
        val localPath = info.videoId?.let { vid ->
            OfflineDownloadManager.getLocalFilePath(ctx, vid)
        }
        if (localPath == null) {
            Toast.makeText(ctx, "File not found on device", Toast.LENGTH_SHORT).show()
            return
        }

        val onlineSong = OnlineSong(
            id = info.id, title = info.title, artist = info.artist,
            artworkUrl = info.artworkUrl, audioUrl = localPath,
            durationMs = info.durationMs, source = "Offline", videoId = info.videoId
        )
        val downloadedAll = OfflineDownloadManager.getDownloadedSongs(ctx)
        val queueList = downloadedAll.mapNotNull { d ->
            val path = d.videoId?.let { v ->
                OfflineDownloadManager.getLocalFilePath(ctx, v)
            } ?: return@mapNotNull null
            val song = OnlineSong(d.id, d.title, d.artist, d.artworkUrl, path, d.durationMs, "Offline", videoId = d.videoId)
            d.videoId?.let { it to song }
        }
        val idx = queueList.indexOfFirst { it.second.id == info.id }.coerceAtLeast(0)
        PlayerState.setQueue(queueList, idx)
        val vid = info.videoId ?: return
        PlayerState.playFromVideoId(vid, queueList[idx].second)
        startActivity(Intent(ctx, NowPlayingActivity::class.java))
    }

    private fun refreshTab() {
        when (currentTab) {
            1 -> showFavorites()
            2 -> showHistory()
            3 -> showPlaylists(openPlaylistId)
            else -> showDownloads()
        }
    }

    private fun matches(s: OnlineSong): Boolean {
        if (searchText.isBlank()) return true
        return s.title.contains(searchText, ignoreCase = true) ||
               s.artist.contains(searchText, ignoreCase = true)
    }

    // ==================== FAVORITES & HISTORY TABS ====================

    private class SimpleSongAdapter(
        val songs: List<OnlineSong>,
        val onClick: (Int) -> Unit,
        val onLongClick: (Int) -> Unit
    ) : RecyclerView.Adapter<SimpleSongAdapter.VH>() {

        class VH(v: View) : RecyclerView.ViewHolder(v) {
            val row: View = v
            val thumb: ImageView = v.findViewById(R.id.trackThumb)
            val icon: TextView = v.findViewById(R.id.trackIcon)
            val title: TextView = v.findViewById(R.id.trackTitle)
            val artist: TextView = v.findViewById(R.id.trackArtist)
            val duration: TextView = v.findViewById(R.id.trackDuration)
        }

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): VH =
            VH(LayoutInflater.from(parent.context).inflate(R.layout.item_library_song, parent, false))

        override fun getItemCount(): Int = songs.size

        override fun onBindViewHolder(holder: VH, position: Int) {
            val s = songs[position]
            if (s.source == "pl") {
                // section/action row (playlist headers): no artwork, glyph instead
                holder.thumb.visibility = View.GONE
                holder.icon.visibility = View.VISIBLE
                holder.icon.text = when {
                    s.title.startsWith("\u2190") -> "\u2039"
                    s.title.startsWith("\uFF0B") -> "\uFF0B"
                    else -> "\u266A"
                }
                holder.duration.text = ""
            } else {
                holder.icon.visibility = View.GONE
                holder.thumb.visibility = View.VISIBLE
                Glide.with(holder.thumb).load(s.artworkUrl)
                    .placeholder(R.drawable.ic_music_note).into(holder.thumb)
                val secs = s.durationMs / 1000
                holder.duration.text = if (secs > 0) "%d:%02d".format(secs / 60, secs % 60) else ""
            }
            holder.title.text = s.title
            holder.artist.text = s.artist
            holder.row.setOnClickListener { onClick(position) }
            holder.row.setOnLongClickListener { onLongClick(position); true }
        }
    }

    private fun parseHistory(ctx: android.content.Context): List<OnlineSong> {
        return try {
            val prefs = ctx.getSharedPreferences("play_history", android.content.Context.MODE_PRIVATE)
            val raw = prefs.getString("history_json", "") ?: ""
            raw.split("|||").filter { it.isNotBlank() }.mapNotNull { entry ->
                val parts = entry.split(":::")
                if (parts.size >= 4) OnlineSong(
                    id = parts[0], title = parts[1], artist = parts[2],
                    artworkUrl = parts[3].ifBlank { null },
                    audioUrl = "", durationMs = 0, source = "history",
                    videoId = parts.getOrNull(4)
                ) else null
            }
        } catch (_: Exception) { emptyList() }
    }

    private fun showFavorites() {
        exitSelectMode()
        localContainer.visibility = View.VISIBLE
        driveContainer.visibility = View.GONE
        sortBar.visibility = View.GONE
        googleDriveCard.visibility = View.GONE

        val ctx = context ?: return
        val allFavs = FavoritesManager.getFavorites(ctx).sortedBy { it.title.lowercase() }
        val favs = allFavs.filter { matches(it) }

        if (favs.isEmpty() && searchText.isNotBlank()) {
            noSongsText.text = "No matches for \"$searchText\""
            noSongsText.visibility = View.VISIBLE
            recyclerView.visibility = View.GONE
            songCount.text = "0 results"
            recyclerView.adapter = null
            return
        }

        if (allFavs.isEmpty()) {
            noSongsText.text = "No favorites yet.\nTap the heart on any playing song to save it here."
            noSongsText.visibility = View.VISIBLE
            recyclerView.visibility = View.GONE
            songCount.text = "0 favorites"
            recyclerView.adapter = null
            return
        }

        noSongsText.visibility = View.GONE
        recyclerView.visibility = View.VISIBLE
        songCount.text = "${favs.size} favorites"

        recyclerView.adapter = SimpleSongAdapter(
            favs,
            onClick = { pos ->
                val queueList = favs.map { (it.videoId ?: it.id) to it }
                PlayerState.setQueue(queueList, pos)
                PlayerState.playFromVideoId(queueList[pos].first, queueList[pos].second)
                startActivity(Intent(ctx, NowPlayingActivity::class.java))
            },
            onLongClick = { pos ->
                androidx.appcompat.app.AlertDialog.Builder(ctx)
                    .setTitle(favs[pos].title)
                    .setItems(arrayOf("Remove favorite", "Add to playlist")) { _, which ->
                        when (which) {
                            0 -> { FavoritesManager.removeFavorite(ctx, favs[pos].id); showFavorites() }
                            else -> promptAddToPlaylist(favs[pos])
                        }
                    }.show()
            }
        )
    }

    private fun showHistory() {
        exitSelectMode()
        localContainer.visibility = View.VISIBLE
        driveContainer.visibility = View.GONE
        sortBar.visibility = View.GONE
        googleDriveCard.visibility = View.GONE

        val ctx = context ?: return
        val allHistory = parseHistory(ctx).sortedBy { it.title.lowercase() }
        val history = allHistory.filter { matches(it) }

        if (history.isEmpty() && searchText.isNotBlank()) {
            noSongsText.text = "No matches for \"$searchText\""
            noSongsText.visibility = View.VISIBLE
            recyclerView.visibility = View.GONE
            songCount.text = "0 results"
            recyclerView.adapter = null
            return
        }

        if (allHistory.isEmpty()) {
            noSongsText.text = "Nothing played yet."
            noSongsText.visibility = View.VISIBLE
            recyclerView.visibility = View.GONE
            songCount.text = "0 played"
            recyclerView.adapter = null
            return
        }

        noSongsText.visibility = View.GONE
        recyclerView.visibility = View.VISIBLE
        songCount.text = "${history.size} recently played"

        recyclerView.adapter = SimpleSongAdapter(
            history,
            onClick = { pos ->
                val song = history[pos]
                val vid = song.videoId ?: song.id
                PlayerState.setQueue(history.map { (it.videoId ?: it.id) to it }, pos)
                PlayerState.playFromVideoId(vid, history[pos])
                startActivity(Intent(ctx, NowPlayingActivity::class.java))
            },
            onLongClick = { pos ->
                androidx.appcompat.app.AlertDialog.Builder(ctx)
                    .setTitle(history[pos].title)
                    .setItems(arrayOf("Remove from history", "Add to playlist")) { _, w2 ->
                        if (w2 == 1) { promptAddToPlaylist(history[pos]); return@setItems }

                        val prefs = ctx.getSharedPreferences("play_history", android.content.Context.MODE_PRIVATE)
                        // operate on the FULL list so a search filter can't erase hidden entries
                        val removedId = history[pos].id
                        val kept = allHistory.filter { it.id != removedId }
                        val serialized = kept.joinToString("|||") { s ->
                            listOf(s.id, s.title, s.artist, s.artworkUrl ?: "", s.videoId ?: "")
                                .joinToString(":::")
                        }
                        prefs.edit().putString("history_json", serialized).apply()
                        showHistory()
                    }
                    .setNegativeButton("Cancel", null).show()
            }
        )
    }

    private fun exportSelected() {
        val ctx = context ?: return
        if (selectedIds.isEmpty()) {
            Toast.makeText(ctx, "Select songs first", Toast.LENGTH_SHORT).show()
            return
        }
        val targets = downloadedSongsCache.filter { selectedIds.contains(it.id) }
        if (targets.isEmpty()) return

        Toast.makeText(ctx, "Exporting ${targets.size} song(s)...", Toast.LENGTH_SHORT).show()
        var ok = 0
        var lastError: String? = null
        Thread {
            for (t in targets) {
                val vid = t.videoId
                val src = vid?.let { v -> OfflineDownloadManager.getLocalFilePath(ctx, v) }
                    ?.let { path -> java.io.File(path) }
                if (src == null) { lastError = "File missing: ${t.title.take(20)}"; continue }
                val err = com.polymath.musicplayer.ExportManager.export(ctx, src, t.artist, t.title)
                if (err == null) ok++ else lastError = err
            }
            requireActivity().runOnUiThread {
                val msg = if (lastError == null || ok > 0)
                    "$ok exported to Music/${'$'}{com.polymath.musicplayer.ExportManager.SUBDIR}" +
                            (lastError?.let { " — $it" } ?: "")
                else lastError ?: "Export failed"
                Toast.makeText(ctx, msg, Toast.LENGTH_LONG).show()
            }
            exitSelectMode()
        }.start()
    }

    // ==================== PLAYLISTS TAB ====================

    private fun showPlaylists(openId: String? = null) {
        exitSelectMode()
        localContainer.visibility = View.VISIBLE
        driveContainer.visibility = View.GONE
        sortBar.visibility = View.GONE
        googleDriveCard.visibility = View.GONE
        val ctx = context ?: return

        if (openId != null) {
            val pl = PlaylistManager.get(ctx, openId)
            if (pl == null) { showPlaylistList(); return }
            songCount.text = pl.name
            noSongsText.visibility = View.GONE
            recyclerView.visibility = View.VISIBLE

            val songs = pl.songs.sortedBy { it.title.lowercase() }.filter { matches(it) }
                .ifEmpty { if (searchText.isBlank()) pl.songs else emptyList() }
            val rows = mutableListOf<OnlineSong>().apply {
                add(OnlineSong("hdr-back", "\u2190  All playlists", "Back to all playlists", null, "", 0, "pl"))
            }
            if (songs.isEmpty()) {
                rows.add(OnlineSong("pl-empty", "No songs yet",
                    "Add from Favorites or History (long-press)", null, "", 0, "pl"))
            }
            recyclerView.adapter = SimpleSongAdapter(
                rows,
                onClick = { pos ->
                    when (rows[pos].id) {
                        "hdr-back" -> { openPlaylistId = null; showPlaylistList() }
                        else -> {
                            val idx = pos - 1
                            if (idx < 0 || idx >= songs.size) return@SimpleSongAdapter
                            val queueList = songs.map { (it.videoId ?: it.id) to it }
                            PlayerState.setQueue(queueList, idx)
                            PlayerState.playFromVideoId(queueList[idx].first, queueList[idx].second)
                            startActivity(Intent(ctx, NowPlayingActivity::class.java))
                        }
                    }
                },
                onLongClick = { pos ->
                    if (pos >= 1 && songs.isNotEmpty() && rows[pos].source != "pl") {
                        val idx = pos - 1
                        androidx.appcompat.app.AlertDialog.Builder(ctx)
                            .setMessage("Remove \"${songs[idx].title}\" from ${pl.name}?")
                            .setPositiveButton("Remove") { _, _ ->
                                PlaylistManager.save(ctx, pl.id, pl.name,
                                    pl.songs.filterIndexed { i, _ -> i != idx })
                                showPlaylists(pl.id)
                            }
                            .setNegativeButton("Cancel", null).show()
                    }
                }
            )
            return
        }
        showPlaylistList()
    }

    private fun showPlaylistList() {
        val ctx = context ?: return
        openPlaylistId = null
        val playlists = PlaylistManager.getAll(ctx)
            .filter { matches(OnlineSong(it.id, it.name, it.name, null, "", 0, "pl")) }
            .sortedBy { it.name.lowercase() }

        if (playlists.isEmpty()) {
            noSongsText.text = "No playlists yet.\nLong-press a favorite or history song to add one,\nor save an AI DJ set."
            noSongsText.visibility = View.VISIBLE
            recyclerView.visibility = View.GONE
            songCount.text = "${playlists.size} playlists"
            recyclerView.adapter = null
            return
        }

        noSongsText.visibility = View.GONE
        recyclerView.visibility = View.VISIBLE
        songCount.text = "${playlists.size} playlists"

        val rows = playlists.map { pl ->
            OnlineSong(pl.id, pl.name, "${pl.songs.size} songs", null, "", 0, "pl")
        }.toMutableList()

        recyclerView.adapter = SimpleSongAdapter(
            rows,
            onClick = { pos -> showPlaylists(rows[pos].id) },
            onLongClick = { pos ->
                val pl = playlists[pos]
                val options = arrayOf("Rename", "Delete")
                androidx.appcompat.app.AlertDialog.Builder(ctx)
                    .setTitle(pl.name)
                    .setItems(options) { _, which ->
                        when (which) {
                            0 -> {
                                val input = android.widget.EditText(ctx).apply {
                                    setText(pl.name)
                                    setSelection(pl.name.length)
                                }
                                androidx.appcompat.app.AlertDialog.Builder(ctx)
                                    .setTitle("Rename playlist")
                                    .setView(input)
                                    .setPositiveButton("Save") { _, _ ->
                                        PlaylistManager.save(ctx, pl.id,
                                            input.text.toString().trim(), pl.songs)
                                        showPlaylistList()
                                    }
                                    .setNegativeButton("Cancel", null).show()
                            }
                            else -> {
                                PlaylistManager.delete(ctx, pl.id)
                                showPlaylistList()
                            }
                        }
                    }.show()
            }
        )
    }

    private fun promptAddToPlaylist(song: OnlineSong) {
        val ctx = context ?: return
        val playlists = PlaylistManager.getAll(ctx)
        val names = playlists.map { it.name }.toTypedArray() +
                arrayOf("\uFF0B  New playlist...")
        androidx.appcompat.app.AlertDialog.Builder(ctx)
            .setTitle("Add to playlist")
            .setItems(names) { _, which ->
                if (which < playlists.size) {
                    val pl = playlists[which]
                    PlaylistManager.save(ctx, pl.id, pl.name, pl.songs + song)
                    Toast.makeText(ctx, "Added to ${pl.name}", Toast.LENGTH_SHORT).show()
                } else {
                    val input = android.widget.EditText(ctx)
                    androidx.appcompat.app.AlertDialog.Builder(ctx)
                        .setTitle("New playlist name")
                        .setView(input)
                        .setPositiveButton("Create") { _, _ ->
                            val pl = PlaylistManager.save(ctx, null,
                                input.text.toString().trim().ifBlank { "My playlist" }, listOf(song))
                            Toast.makeText(ctx, "Created ${pl.name}", Toast.LENGTH_SHORT).show()
                        }
                        .setNegativeButton("Cancel", null).show()
                }
            }.show()
    }

    private fun playAll(shuffle: Boolean) {
        val ctx = context ?: return
        val downloadedAll = OfflineDownloadManager.getDownloadedSongs(ctx)
        if (downloadedAll.isEmpty()) return
        val queueList = downloadedAll.mapNotNull { d ->
            val path = d.videoId?.let { v ->
                OfflineDownloadManager.getLocalFilePath(ctx, v)
            } ?: return@mapNotNull null
            val song = OnlineSong(d.id, d.title, d.artist, d.artworkUrl, path, d.durationMs, "Offline", videoId = d.videoId)
            d.videoId?.let { it to song }
        }
        if (queueList.isEmpty()) return
        val startIdx = if (shuffle) (0 until queueList.size).random() else 0
        PlayerState.setQueue(queueList, startIdx)
        if (shuffle && !PlayerState.isShuffleOn) PlayerState.toggleShuffle()
        else if (!shuffle && PlayerState.isShuffleOn) PlayerState.toggleShuffle()
        PlayerState.playFromVideoId(queueList[startIdx].first, queueList[startIdx].second)
        startActivity(Intent(ctx, NowPlayingActivity::class.java))
    }

    private fun enterSelectMode() {
        selectMode = true
        selectedIds.clear()
        selectBar?.visibility = View.VISIBLE
        selectAllCheck?.isChecked = false
        updateSelectCount()
    }

    private fun exitSelectMode() {
        selectMode = false
        selectedIds.clear()
        selectBar?.visibility = View.GONE
    }

    private fun toggleSelection(info: OfflineDownloadManager.DownloadedSongInfo) {
        val vid = info.videoId ?: return
        if (selectedIds.contains(vid)) selectedIds.remove(vid) else selectedIds.add(vid)
        updateSelectCount()
        recyclerView.adapter?.notifyDataSetChanged()
        if (selectedIds.isEmpty()) exitSelectMode()
    }

    private fun updateSelectCount() {
        selectCount?.text = "${selectedIds.size} selected"
    }

    private fun calculateTotalSize(): Long {
        val ctx = context ?: return 0
        val dir = File(ctx.getExternalFilesDir(null), "PolymathMusic")
        if (!dir.exists()) return 0
        return dir.listFiles()?.filter { it.name.endsWith(".mp3") }?.sumOf { it.length() } ?: 0
    }

    private fun getStorageInfo(): Pair<String, Int> {
        val stat = Environment.getDataDirectory()
        val total = stat.totalSpace
        val free = stat.freeSpace
        val used = total - free
        val usedPercent = ((used.toFloat() / total) * 100).toInt()
        return Pair(UiUtils.formatSize(total), usedPercent)
    }

    private fun showDrive() {
        exitSelectMode()
        localContainer.visibility = View.GONE
        driveContainer.visibility = View.VISIBLE
        sortBar.visibility = View.GONE
        googleDriveCard.visibility = View.GONE
        songCount.text = "Google Drive"

        if (driveContainer.childCount == 0) {
            childFragmentManager.beginTransaction()
                .replace(R.id.driveContainer, GoogleDriveFragment())
                .commit()
        }
    }

    private fun formatDuration(ms: Long) = UiUtils.formatDuration(ms)
    private fun formatSize(bytes: Long) = UiUtils.formatSize(bytes)
    private fun getDownloadDir(): File {
        val ctx = context ?: return File("")
        return File(ctx.getExternalFilesDir(null), "PolymathMusic")
    }

    // ── Single unified adapter: header + downloading items + downloaded items ──

    inner class UnifiedDownloadAdapter(
        private val headerView: View,
        private val downloaded: List<OfflineDownloadManager.DownloadedSongInfo>,
        private val downloading: List<OfflineDownloadManager.DownloadState>
    ) : RecyclerView.Adapter<RecyclerView.ViewHolder>() {

        private val TYPE_HEADER = 0
        private val TYPE_DOWNLOADING = 1
        private val TYPE_DOWNLOADED = 2

        override fun getItemViewType(position: Int): Int {
            if (position == 0) return TYPE_HEADER
            if (position - 1 < downloading.size) return TYPE_DOWNLOADING
            return TYPE_DOWNLOADED
        }

        override fun getItemCount(): Int = 1 + downloading.size + downloaded.size

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): RecyclerView.ViewHolder {
            return when (viewType) {
                TYPE_HEADER -> HeaderVH(headerView)
                TYPE_DOWNLOADING -> {
                    val view = LayoutInflater.from(parent.context)
                        .inflate(R.layout.item_downloading, parent, false)
                    DownloadingVH(view)
                }
                else -> {
                    val view = LayoutInflater.from(parent.context)
                        .inflate(R.layout.item_downloaded_song, parent, false)
                    DownloadedVH(view)
                }
            }
        }

        override fun onBindViewHolder(holder: RecyclerView.ViewHolder, position: Int) {
            when (holder) {
                is HeaderVH -> { /* nothing to bind, views already set */ }
                is DownloadingVH -> bindDownloading(holder, position - 1)
                is DownloadedVH -> bindDownloaded(holder, position - 1 - downloading.size)
            }
        }

        private fun bindDownloading(holder: DownloadingVH, downloadIndex: Int) {
            val state = downloading[downloadIndex]
            holder.title.text = state.song.title
            holder.artist.text = state.song.artist
            holder.percent.text = "${state.progress}%"
            holder.progress.progress = state.progress
            holder.progress.max = 100

            if (!state.song.artworkUrl.isNullOrBlank()) {
                Glide.with(holder.itemView.context).load(state.song.artworkUrl)
                    .placeholder(R.drawable.ic_music_note).centerCrop().into(holder.art)
            } else {
                holder.art.setImageResource(R.drawable.ic_music_note)
            }
        }

        private fun bindDownloaded(holder: DownloadedVH, downloadedIndex: Int) {
            val song = downloaded[downloadedIndex]
            holder.title.text = song.title
            holder.artist.text = song.artist
            holder.duration.text = formatDuration(song.durationMs)

            val fileSize = song.videoId?.let { vid ->
                val file = File(getDownloadDir(), "$vid.mp3")
                if (file.exists()) formatSize(file.length()) else ""
            } ?: ""
            holder.size.text = fileSize

            if (!song.artworkUrl.isNullOrBlank()) {
                Glide.with(holder.itemView.context).load(song.artworkUrl)
                    .placeholder(R.drawable.ic_music_note).centerCrop().into(holder.art)
            } else {
                holder.art.setImageResource(R.drawable.ic_music_note)
            }

            val isCurrentSong = PlayerState.currentSong?.id == song.id
            holder.playing.visibility = if (isCurrentSong && PlayerState.isPlaying) View.VISIBLE else View.GONE

            if (selectMode) {
                holder.checkbox?.visibility = View.VISIBLE
                holder.checkbox?.isChecked = selectedIds.contains(song.videoId)
                holder.deleteBtn.visibility = View.GONE
            } else {
                holder.checkbox?.visibility = View.GONE
                holder.deleteBtn.visibility = View.VISIBLE
            }

            holder.deleteBtn.setOnClickListener {
                if (selectMode) {
                    toggleSelection(song)
                    return@setOnClickListener
                }
                val ctx = context ?: return@setOnClickListener
                song.videoId?.let { vid ->
                    OfflineDownloadManager.deleteSong(ctx, vid)
                }
                showDownloads()
            }

            holder.itemView.setOnClickListener {
                if (selectMode) {
                    toggleSelection(song)
                    return@setOnClickListener
                }
                playSong(song)
            }

            holder.itemView.setOnLongClickListener {
                if (!selectMode) enterSelectMode()
                toggleSelection(song)
                true
            }
        }

        inner class HeaderVH(view: View) : RecyclerView.ViewHolder(view)

        inner class DownloadingVH(view: View) : RecyclerView.ViewHolder(view) {
            val art: ImageView = view.findViewById(R.id.downloadingArtwork)
            val title: TextView = view.findViewById(R.id.downloadingTitle)
            val artist: TextView = view.findViewById(R.id.downloadingArtist)
            val percent: TextView = view.findViewById(R.id.downloadingPercent)
            val progress: ProgressBar = view.findViewById(R.id.downloadProgress)
        }

        inner class DownloadedVH(view: View) : RecyclerView.ViewHolder(view) {
            val art: ImageView = view.findViewById(R.id.downloadedArtwork)
            val title: TextView = view.findViewById(R.id.downloadedTitle)
            val artist: TextView = view.findViewById(R.id.downloadedArtist)
            val duration: TextView = view.findViewById(R.id.downloadedDuration)
            val size: TextView = view.findViewById(R.id.downloadedSize)
            val playing: ImageView = view.findViewById(R.id.downloadedPlaying)
            val deleteBtn: ImageButton = view.findViewById(R.id.deleteButton)
            val checkbox: CheckBox? = view.findViewById(R.id.downloadedCheck)
        }

        fun updateProgress(videoId: String, progress: Int) {
            for (i in downloading.indices) {
                if (downloading[i].song.videoId == videoId) {
                    val pos = i + 1
                    val holder = recyclerView.findViewHolderForAdapterPosition(pos) as? DownloadingVH
                    holder?.let {
                        it.progress.progress = progress
                        it.percent.text = "$progress%"
                    }
                    return
                }
            }
        }
    }
}
