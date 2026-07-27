package com.polymath.musicplayer.fragments

import android.content.Intent
import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.Button
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.TextView
import android.widget.Toast
import androidx.fragment.app.Fragment
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.polymath.musicplayer.NowPlayingActivity
import com.polymath.musicplayer.PlayerState
import com.polymath.musicplayer.GDriveTokenManager
import com.polymath.musicplayer.R
import com.polymath.musicplayer.adapter.GDriveFileAdapter
import com.polymath.musicplayer.api.ApiClient
import com.polymath.musicplayer.model.GDriveFile
import com.polymath.musicplayer.model.OnlineSong
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONObject

class GoogleDriveFragment : Fragment() {

    private lateinit var recyclerView: RecyclerView
    private lateinit var adapter: GDriveFileAdapter
    private lateinit var progressBar: ProgressBar
    private lateinit var errorText: TextView
    private lateinit var statusCard: LinearLayout
    private lateinit var statusText: TextView
    private lateinit var connectBtn: Button
    private lateinit var breadcrumbBar: LinearLayout

    private val folderStack = mutableListOf("root")
    private var isConnected = false

    override fun onCreateView(inflater: LayoutInflater, container: ViewGroup?, savedInstanceState: Bundle?): View? {
        return inflater.inflate(R.layout.fragment_google_drive, container, false)
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)

        recyclerView = view.findViewById(R.id.gdriveRecycler)
        progressBar = view.findViewById(R.id.gdriveProgress)
        errorText = view.findViewById(R.id.gdriveError)
        statusCard = view.findViewById(R.id.gdriveStatusCard)
        statusText = view.findViewById(R.id.gdriveStatusText)
        connectBtn = view.findViewById(R.id.gdriveConnectBtn)
        breadcrumbBar = view.findViewById(R.id.gdriveBreadcrumb)

        adapter = GDriveFileAdapter(mutableListOf(),
            onFileClick = { file -> handleFileClick(file) },
            onFolderClick = { file -> navigateToFolder(file.id, file.name) }
        )
        recyclerView.layoutManager = LinearLayoutManager(context)
        recyclerView.adapter = adapter

        connectBtn.setOnClickListener { openAuthUrl() }

        checkStatus()
    }

    private fun checkStatus() {
        lifecycleScope.launch {
            // Show cached songs immediately (works offline)
            val cachedSongs = GDriveTokenManager.getCachedSongs(requireContext())
            if (cachedSongs.isNotEmpty()) {
                isConnected = true
                statusCard.visibility = View.GONE
                val items = cachedSongs.map { f ->
                    GDriveFile(
                        id = f.optString("id"),
                        name = f.optString("name"),
                        mimeType = f.optString("mimeType"),
                        size = f.optString("size")
                    )
                }
                adapter.updateFiles(items)
            }

            val token = GDriveTokenManager.getAccessToken(requireContext())
            if (token != null) {
                isConnected = true
                statusCard.visibility = View.GONE
                if (cachedSongs.isEmpty()) loadFiles("root")
            } else if (cachedSongs.isEmpty()) {
                try {
                    val status = withContext(Dispatchers.IO) { ApiClient.googleDriveApi.status() }
                    if (status.configured) {
                        statusCard.visibility = View.VISIBLE
                        statusText.text = "Connect your Google Drive to browse and stream your music"
                        connectBtn.visibility = View.VISIBLE
                    } else {
                        statusCard.visibility = View.VISIBLE
                        statusText.text = "Google Drive not connected"
                        connectBtn.visibility = View.GONE
                    }
                } catch (_: Exception) {
                    statusCard.visibility = View.VISIBLE
                    statusText.text = "Connect to server first to authorize Google Drive"
                    connectBtn.visibility = View.GONE
                }
            }
        }
    }

    private fun openAuthUrl() {
        lifecycleScope.launch {
            try {
                val response = withContext(Dispatchers.IO) { ApiClient.googleDriveApi.getAuthUrl() }
                if (response.url != null) {
                    val intent = Intent(Intent.ACTION_VIEW, android.net.Uri.parse(response.url))
                    startActivity(intent)
                    Toast.makeText(context, "Authorize in browser, then return to app", Toast.LENGTH_LONG).show()
                } else {
                    Toast.makeText(context, "Failed to get auth URL", Toast.LENGTH_SHORT).show()
                }
            } catch (e: Exception) {
                Toast.makeText(context, "Error: ${e.message}", Toast.LENGTH_SHORT).show()
            }
        }
    }

    private fun navigateToFolder(folderId: String, name: String) {
        folderStack.add(folderId)
        updateBreadcrumbs()
        loadFiles(folderId)
    }

    private fun navigateBack(): Boolean {
        if (folderStack.size <= 1) return false
        folderStack.removeAt(folderStack.size - 1)
        val parent = folderStack.last()
        updateBreadcrumbs()
        loadFiles(parent)
        return true
    }

    private fun updateBreadcrumbs() {
        breadcrumbBar.removeAllViews()
        for ((index, folderId) in folderStack.withIndex()) {
            val label = if (index == 0) "My Drive" else "..."
            val tv = TextView(requireContext()).apply {
                text = label
                setTextColor(0xFFE94560.toInt())
                setPadding(16, 8, 16, 8)
                setOnClickListener {
                    val stackUntil = index + 1
                    while (folderStack.size > stackUntil) folderStack.removeAt(folderStack.size - 1)
                    updateBreadcrumbs()
                    loadFiles(folderStack.last())
                }
            }
            breadcrumbBar.addView(tv)
            if (index < folderStack.size - 1) {
                val sep = TextView(requireContext()).apply {
                    text = " > "
                    setTextColor(0xFF666666.toInt())
                    setPadding(0, 8, 0, 8)
                }
                breadcrumbBar.addView(sep)
            }
        }
        breadcrumbBar.visibility = if (folderStack.size > 1) View.VISIBLE else View.GONE
    }

    private fun loadFiles(folderId: String) {
        progressBar.visibility = View.VISIBLE
        errorText.visibility = View.GONE

        lifecycleScope.launch {
            try {
                val token = GDriveTokenManager.getAccessToken(requireContext())
                if (token == null) {
                    errorText.text = "Not connected"
                    errorText.visibility = View.VISIBLE
                    progressBar.visibility = View.GONE
                    return@launch
                }

                val allItems = mutableListOf<GDriveFile>()

                // Load folders
                val foldersQuery = "trashed = false and '$folderId' in parents and mimeType = 'application/vnd.google-apps.folder'"
                val foldersUrl = "https://www.googleapis.com/drive/v3/files?q=${java.net.URLEncoder.encode(foldersQuery, "UTF-8")}&fields=files(id,name,mimeType)&orderBy=name&pageSize=100"
                val foldersResult = fetchGdriveApi(token, foldersUrl)
                if (foldersResult != null) {
                    val arr = foldersResult.optJSONArray("files")
                    if (arr != null) {
                        for (i in 0 until arr.length()) {
                            val f = arr.getJSONObject(i)
                            allItems.add(GDriveFile(
                                id = f.optString("id"),
                                name = f.optString("name"),
                                mimeType = "application/vnd.google-apps.folder",
                                size = null
                            ))
                        }
                    }
                }

                // Load music files
                val filesQuery = "trashed = false and '$folderId' in parents and (mimeType contains 'audio/' or name contains '.mp3' or name contains '.m4a' or name contains '.wav' or name contains '.flac')"
                val filesUrl = "https://www.googleapis.com/drive/v3/files?q=${java.net.URLEncoder.encode(filesQuery, "UTF-8")}&fields=files(id,name,mimeType,size,modifiedTime)&orderBy=name&pageSize=100"
                val filesResult = fetchGdriveApi(token, filesUrl)
                if (filesResult != null) {
                    val arr = filesResult.optJSONArray("files")
                    if (arr != null) {
                        for (i in 0 until arr.length()) {
                            val f = arr.getJSONObject(i)
                            allItems.add(GDriveFile(
                                id = f.optString("id"),
                                name = f.optString("name"),
                                mimeType = f.optString("mimeType"),
                                size = f.optString("size")
                            ))
                        }
                    }
                }

                if (allItems.isEmpty()) {
                    errorText.text = "No music files in this folder"
                    errorText.visibility = View.VISIBLE
                } else {
                    adapter.updateFiles(allItems)
                }
            } catch (e: Exception) {
                errorText.text = "Error: ${e.message}"
                errorText.visibility = View.VISIBLE
            }
            progressBar.visibility = View.GONE
        }
    }

    private suspend fun fetchGdriveApi(token: String, urlStr: String): JSONObject? {
        return withContext(Dispatchers.IO) {
            try {
                val conn = java.net.URL(urlStr).openConnection() as java.net.HttpURLConnection
                conn.setRequestProperty("Authorization", "Bearer $token")
                conn.connectTimeout = 8000
                conn.readTimeout = 8000
                if (conn.responseCode == 200) {
                    JSONObject(conn.inputStream.bufferedReader().readText())
                } else null
            } catch (_: Exception) { null }
        }
    }

    private fun handleFileClick(file: GDriveFile) {
        if (file.mimeType == "application/vnd.google-apps.folder") {
            navigateToFolder(file.id, file.name)
            return
        }
        viewLifecycleOwner.lifecycleScope.launch {
            // Fetch Drive access token for direct streaming
            val token = GDriveTokenManager.getAccessToken(requireContext())
            if (token == null) {
                Toast.makeText(requireContext(), "Google Drive not connected", Toast.LENGTH_SHORT).show()
                return@launch
            }
            val streamUrl = GDriveTokenManager.getDirectUrl(file.id)
            val song = OnlineSong(
                id = "gdrive_${file.id}",
                title = file.name.substringBeforeLast("."),
                artist = "Google Drive",
                artworkUrl = null,
                audioUrl = streamUrl,
                durationMs = (file.size?.toLongOrNull() ?: 0) / 16,
                source = "Google Drive"
            )

            val musicFiles = adapter.files.filter { it.mimeType != "application/vnd.google-apps.folder" }
            if (musicFiles.isNotEmpty()) {
                val queueList = musicFiles.map { f ->
                    val fUrl = GDriveTokenManager.getDirectUrl(f.id)
                    f.id to OnlineSong(
                        id = "gdrive_${f.id}", title = f.name.substringBeforeLast("."),
                        artist = "Google Drive", artworkUrl = null, audioUrl = fUrl,
                        durationMs = (f.size?.toLongOrNull() ?: 0) / 16, source = "Google Drive",
                        videoId = f.id
                    )
                }
                val idx = queueList.indexOfFirst { it.second.id == song.id }.coerceAtLeast(0)
                PlayerState.setQueue(queueList, idx)
            }

            PlayerState.play(streamUrl, song)
            startActivity(Intent(requireContext(), NowPlayingActivity::class.java))
        }
    }
}
