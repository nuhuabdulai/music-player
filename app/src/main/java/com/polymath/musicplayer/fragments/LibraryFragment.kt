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

        recyclerView.layoutManager = LinearLayoutManager(context)

        tabLayout.addTab(tabLayout.newTab().setText("Downloads"))

        tabLayout.addOnTabSelectedListener(object : TabLayout.OnTabSelectedListener {
            override fun onTabSelected(tab: TabLayout.Tab) {
                currentTab = tab.position
                when (tab.position) {
                    0 -> showDownloads()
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
        showDownloads()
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
        val downloading = OfflineDownloadManager.getDownloadingSongs()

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
