package com.polymath.musicplayer.adapter

import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.ImageButton
import android.widget.ImageView
import android.widget.ProgressBar
import android.widget.TextView
import androidx.recyclerview.widget.RecyclerView
import com.bumptech.glide.Glide
import com.polymath.musicplayer.R
import com.polymath.musicplayer.model.OnlineSong

class OnlineSongAdapter(
    songs: MutableList<OnlineSong>,
    private val onSongClick: (OnlineSong, Int) -> Unit,
    private val onDownloadClick: ((OnlineSong) -> Unit)? = null,
    private val onFavoriteClick: ((OnlineSong) -> Unit)? = null
) : RecyclerView.Adapter<OnlineSongAdapter.ViewHolder>() {

    val songs: List<OnlineSong> get() = _songs

    private var _songs: MutableList<OnlineSong>

    init { _songs = songs }

    private var selectedPosition = -1
    private val downloadedIds = mutableSetOf<String>()
    private val downloadingIds = mutableSetOf<String>()
    private val favoritedIds = mutableSetOf<String>()
    private val progressMap = mutableMapOf<String, Int>()

    fun setFavorited(videoId: String, favorited: Boolean) {
        if (favorited) {
            favoritedIds.add(videoId)
        } else {
            favoritedIds.remove(videoId)
        }
        val idx = _songs.indexOfFirst { it.id == videoId || it.videoId == videoId }
        if (idx >= 0) notifyItemChanged(idx)
    }

    fun setProgress(videoId: String, progress: Int) {
        progressMap[videoId] = progress
        if (progress >= 100) {
            progressMap.remove(videoId)
            downloadedIds.add(videoId)
            downloadingIds.remove(videoId)
        }
        val idx = _songs.indexOfFirst { it.videoId == videoId }
        if (idx >= 0) notifyItemChanged(idx)
    }

    class ViewHolder(view: View) : RecyclerView.ViewHolder(view) {
        val artwork: ImageView = view.findViewById(R.id.trackArtwork)
        val title: TextView = view.findViewById(R.id.trackTitle)
        val artist: TextView = view.findViewById(R.id.trackArtist)
        val duration: TextView = view.findViewById(R.id.trackDuration)
        val source: TextView = view.findViewById(R.id.trackSource)
        val indicator: ImageView = view.findViewById(R.id.playingIndicator)
        val downloadBtn: ImageButton? = view.findViewById(R.id.downloadButton)
        val downloadProgress: ProgressBar? = view.findViewById(R.id.downloadProgress)
        val favoriteBtn: ImageButton? = view.findViewById(R.id.favoriteButton)
    }

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): ViewHolder {
        val view = LayoutInflater.from(parent.context)
            .inflate(R.layout.item_online_song, parent, false)
        return ViewHolder(view)
    }

    override fun onBindViewHolder(holder: ViewHolder, position: Int) {
        val song = songs[position]
        holder.title.text = song.title
        holder.artist.text = song.artist
        holder.duration.text = formatDuration(song.durationMs)
        holder.source.text = song.source

        val url = song.artworkUrl
        if (!url.isNullOrBlank()) {
            Glide.with(holder.itemView.context)
                .load(url)
                .placeholder(R.drawable.ic_music_note)
                .error(R.drawable.ic_music_note)
                .centerCrop()
                .into(holder.artwork)
        } else {
            holder.artwork.setImageResource(R.drawable.ic_music_note)
        }

        if (position == selectedPosition) {
            holder.indicator.visibility = View.VISIBLE
            holder.indicator.setImageResource(R.drawable.ic_pause)
        } else {
            holder.indicator.visibility = View.GONE
        }

        holder.downloadBtn?.let { btn ->
            val videoId = song.videoId
            if (videoId != null && onDownloadClick != null) {
                btn.visibility = View.VISIBLE
                when {
                    downloadedIds.contains(videoId) -> {
                        btn.setImageResource(R.drawable.ic_check)
                        btn.isEnabled = false
                        holder.downloadProgress?.visibility = View.GONE
                    }
                    downloadingIds.contains(videoId) -> {
                        btn.visibility = View.GONE
                        holder.downloadProgress?.visibility = View.VISIBLE
                        holder.downloadProgress?.isIndeterminate = false
                        holder.downloadProgress?.max = 100
                        holder.downloadProgress?.progress = progressMap[videoId] ?: 0
                    }
                    else -> {
                        btn.setImageResource(R.drawable.ic_download)
                        btn.isEnabled = true
                        holder.downloadProgress?.visibility = View.GONE
                        btn.setOnClickListener { onDownloadClick.invoke(song) }
                    }
                }
            } else {
                btn.visibility = View.GONE
                holder.downloadProgress?.visibility = View.GONE
            }
        }

        holder.favoriteBtn?.let { btn ->
            if (onFavoriteClick != null) {
                val isFav = favoritedIds.contains(song.id)
                btn.setImageResource(if (isFav) R.drawable.ic_heart else R.drawable.ic_heart_outline)
                btn.imageTintList = android.content.res.ColorStateList.valueOf(
                    if (isFav) 0xFFEF4444.toInt() else 0xFF888888.toInt()
                )
                btn.setOnClickListener { onFavoriteClick.invoke(song) }
            } else {
                btn.visibility = View.GONE
            }
        }

        holder.itemView.setOnClickListener {
            val oldPos = selectedPosition
            selectedPosition = holder.adapterPosition
            if (oldPos >= 0) notifyItemChanged(oldPos)
            notifyItemChanged(selectedPosition)
            onSongClick(song, holder.adapterPosition)
        }
    }

    override fun getItemCount() = songs.size

    fun updateSongs(newSongs: List<OnlineSong>) {
        _songs.clear()
        _songs.addAll(newSongs)
        selectedPosition = -1
        notifyDataSetChanged()
    }

    fun setSelected(position: Int) {
        val old = selectedPosition
        selectedPosition = position
        if (old >= 0) notifyItemChanged(old)
        if (position >= 0) notifyItemChanged(position)
    }

    fun findPositionById(id: String): Int = _songs.indexOfFirst { it.id == id }

    fun setDownloaded(videoId: String, downloaded: Boolean) {
        if (downloaded) {
            downloadedIds.add(videoId)
            downloadingIds.remove(videoId)
        } else {
            downloadedIds.remove(videoId)
        }
        val idx = _songs.indexOfFirst { it.videoId == videoId }
        if (idx >= 0) notifyItemChanged(idx)
    }

    fun setDownloading(videoId: String, downloading: Boolean) {
        if (downloading) {
            downloadingIds.add(videoId)
        } else {
            downloadingIds.remove(videoId)
        }
        val idx = _songs.indexOfFirst { it.videoId == videoId }
        if (idx >= 0) notifyItemChanged(idx)
    }

    fun isDownloading(videoId: String): Boolean = downloadingIds.contains(videoId)

    fun updateDownloadStates(downloaded: Set<String>, downloading: Set<String>) {
        downloadedIds.clear()
        downloadedIds.addAll(downloaded)
        downloadingIds.clear()
        downloadingIds.addAll(downloading)
        notifyDataSetChanged()
    }

    private fun formatDuration(ms: Long): String {
        val totalSec = ms / 1000
        val min = totalSec / 60
        val sec = totalSec % 60
        return "%d:%02d".format(min, sec)
    }
}
