package com.polymath.musicplayer.adapter

import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.ImageView
import android.widget.TextView
import androidx.recyclerview.widget.RecyclerView
import com.bumptech.glide.Glide
import com.polymath.musicplayer.R
import com.polymath.musicplayer.model.GDriveFile

class GDriveFileAdapter(
    files: MutableList<GDriveFile>,
    private val onFileClick: (GDriveFile) -> Unit,
    private val onFolderClick: (GDriveFile) -> Unit
) : RecyclerView.Adapter<GDriveFileAdapter.ViewHolder>() {

    val files: List<GDriveFile> get() = _files
    private val _files: MutableList<GDriveFile> = files

    class ViewHolder(view: View) : RecyclerView.ViewHolder(view) {
        val icon: ImageView = view.findViewById(R.id.gdriveFileIcon)
        val name: TextView = view.findViewById(R.id.gdriveFileName)
        val info: TextView = view.findViewById(R.id.gdriveFileInfo)
    }

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): ViewHolder {
        val view = LayoutInflater.from(parent.context).inflate(R.layout.item_gdrive_file, parent, false)
        return ViewHolder(view)
    }

    override fun onBindViewHolder(holder: ViewHolder, position: Int) {
        val file = files[position]
        val isFolder = file.mimeType == "application/vnd.google-apps.folder"

        holder.name.text = file.name
        holder.icon.setImageResource(if (isFolder) R.drawable.ic_library else R.drawable.ic_music_note)

        holder.info.text = if (isFolder) "Folder" else {
            val size = file.size?.toLongOrNull()
            val sizeStr = when {
                size == null -> ""
                size < 1024 -> "$size B"
                size < 1024 * 1024 -> "${size / 1024} KB"
                size < 1024 * 1024 * 1024 -> "${size / (1024 * 1024)} MB"
                else -> "${size / (1024 * 1024 * 1024)} GB"
            }
            val ext = file.name.substringAfterLast(".").uppercase()
            if (sizeStr.isNotEmpty()) "$ext • $sizeStr" else ext
        }

        holder.itemView.setOnClickListener {
            if (isFolder) onFolderClick(file) else onFileClick(file)
        }
    }

    override fun getItemCount() = _files.size

    fun updateFiles(newFiles: List<GDriveFile>) {
        _files.clear()
        _files.addAll(newFiles)
        notifyDataSetChanged()
    }
}
