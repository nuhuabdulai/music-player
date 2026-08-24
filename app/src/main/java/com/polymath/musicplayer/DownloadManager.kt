package com.polymath.musicplayer

import android.content.Context
import android.util.Log
import com.google.gson.Gson
import com.google.gson.reflect.TypeToken
import com.polymath.musicplayer.api.ApiClient
import com.polymath.musicplayer.model.OnlineSong
import kotlinx.coroutines.*
import okhttp3.*
import org.json.JSONObject
import java.io.File
import java.io.FileOutputStream
import java.util.concurrent.TimeUnit

object OfflineDownloadManager {
    private const val TAG = "DownloadManager"
    private const val PREFS_NAME = "offline_downloads"
    private const val KEY_DOWNLOADED_SONGS = "downloaded_songs"

    private val gson = Gson()
    private val scope = CoroutineScope(Dispatchers.IO + SupervisorJob())

    interface DownloadListener {
        fun onDownloadComplete(videoId: String) {}
        fun onDownloadFailed(videoId: String, error: String) {}
        fun onProgressUpdate(videoId: String, progress: Int) {}
    }

    private val listeners = java.util.concurrent.CopyOnWriteArrayList<DownloadListener>()

    fun addDownloadListener(l: DownloadListener) { listeners.add(l) }
    fun removeDownloadListener(l: DownloadListener) { listeners.remove(l) }

    private val httpClient: OkHttpClient by lazy {
        val dispatcher = Dispatcher().apply {
            maxRequests = 64
            maxRequestsPerHost = 16   // parallel download segments
        }
        OkHttpClient.Builder()
            .dispatcher(dispatcher)
            .connectTimeout(30, TimeUnit.SECONDS)
            .readTimeout(10, TimeUnit.MINUTES)
            .writeTimeout(30, TimeUnit.SECONDS)
            .followRedirects(true)
            .followSslRedirects(true)
            .build()
    }

    private val _downloadingSongs = mutableMapOf<String, DownloadState>()

    data class DownloadState(
        val song: OnlineSong,
        var status: String = "pending",
        var progress: Int = 0,
        var error: String? = null
    )

    fun getDownloadingSongs(): List<DownloadState> {
        synchronized(_downloadingSongs) {
            return _downloadingSongs.values.toList()
        }
    }

    fun getDownloadDir(context: Context): File {
        val dir = File(context.getExternalFilesDir(null), "PolymathMusic")
        if (!dir.exists()) dir.mkdirs()
        return dir
    }

    fun isDownloaded(context: Context, videoId: String): Boolean {
        val file = File(getDownloadDir(context), "$videoId.mp3")
        return file.exists() && file.length() > 10000
    }

    fun getLocalFilePath(context: Context, videoId: String): String? {
        val file = File(getDownloadDir(context), "$videoId.mp3")
        return if (file.exists() && file.length() > 10000) file.absolutePath else null
    }

    fun downloadSong(context: Context, song: OnlineSong) {
        val videoId = song.videoId ?: return
        if (isDownloaded(context, videoId)) return

        synchronized(_downloadingSongs) {
            val existing = _downloadingSongs[videoId]
            if (existing != null && (existing.status == "downloading" || existing.status == "pending")) return
            _downloadingSongs[videoId] = DownloadState(song)
        }

        scope.launch {
            val state = _downloadingSongs[videoId]
            try {
                state?.status = "downloading"
                state?.progress = 5
                notifyProgress(videoId, 5)
                CrashLogger.log("DownloadManager", extra = "Starting download: ${song.title} (id=$videoId)")

                // Step 1: Resolve audio URL
                val audioUrl = resolveAudioUrl(context, videoId, song)
                CrashLogger.log("DownloadManager", extra = "URL resolved: ${audioUrl.take(80)}...")
                state?.progress = 15
                notifyProgress(videoId, 15)

                // Step 2: Download the file with retry + resume
                downloadFileWithRetry(context, videoId, song, audioUrl, state)

                // Step 3: Save metadata for display purposes
                saveSongMetadata(context, song)

                // Step 4: Verify file actually exists
                val savedFile = File(getDownloadDir(context), "$videoId.mp3")
                if (!savedFile.exists() || savedFile.length() < 10000) {
                    throw Exception("File missing after download: ${savedFile.absolutePath}")
                }

                state?.status = "complete"
                state?.progress = 100
                notifyProgress(videoId, 100)
                CrashLogger.log("DownloadManager", extra = "COMPLETE: ${song.title} (${savedFile.length()} bytes)")
                notifyComplete(videoId)

            } catch (e: Exception) {
                state?.status = "error"
                state?.error = e.message
                // Clean up partial files
                File(getDownloadDir(context), "$videoId.mp3").let { f -> if (f.exists() && f.length() < 10000) f.delete() }
                File(getDownloadDir(context), "$videoId.download").let { f -> if (f.exists() && f.length() < 10000) f.delete() }
                CrashLogger.log("DownloadManager", extra = "FAILED: ${song.title} - ${e.message}")
                Log.e(TAG, "Download failed: ${song.title}: ${e.message}")
                notifyFailed(videoId, e.message ?: "Unknown error")
            } finally {
                if (_downloadingSongs.containsKey(videoId)) {
                    _downloadingSongs.remove(videoId)
                }
            }
        }
    }

    private suspend fun resolveAudioUrl(context: Context, videoId: String, song: OnlineSong): String {
        val maxRetries = 3
        var lastException: Exception? = null

        for (attempt in 1..maxRetries) {
            try {
                val streamResponse = ApiClient.extractorApi.getStream(videoId)
                val audioUrl = streamResponse.audioUrl
                if (!audioUrl.isNullOrBlank()) {
                    return audioUrl
                }
            } catch (e: Exception) {
                lastException = e
                Log.w(TAG, "Attempt $attempt/$maxRetries failed for stream URL: ${e.message}")
                if (attempt < maxRetries) {
                    delay(1000L * attempt) // exponential backoff
                }
            }
        }

        // Fallback: try Google Drive directly
        if (song.audioUrl?.contains("googleapis.com") == true) {
            return song.audioUrl
        }

        throw Exception(lastException?.message ?: "Could not resolve download URL after $maxRetries attempts")
    }

    private suspend fun downloadFileWithRetry(context: Context, videoId: String, song: OnlineSong, initialUrl: String, state: DownloadState?) {
        val maxRetries = 3
        var lastException: Exception? = null

        // Strategy 1: PARALLEL segmented download straight from source (fastest)
        try {
            val directUrl = resolveAudioUrl(context, videoId, song)
            val outputFile = File(getDownloadDir(context), "$videoId.mp3")
            val tmpFile = File(getDownloadDir(context), "$videoId.download")
            CrashLogger.log("DownloadManager", extra = "Trying segmented download")
            state?.progress = 10
            notifyProgress(videoId, 10)

            val success = downloadFileSegmented(context, videoId, directUrl, state, outputFile, tmpFile)
            if (success) return
        } catch (e: Exception) {
            CrashLogger.log("DownloadManager", extra = "Segmented download failed: ${e.message}, trying proxy")
            lastException = e
        }

        // Strategy 2: server proxy (single stream, bypasses YouTube throttling)
        try {
            val proxyUrl = "https://dhapes-music-server.onrender.com/download-proxy?id=$videoId"
            CrashLogger.log("DownloadManager", extra = "Trying proxy download: $proxyUrl")
            state?.progress = 15
            notifyProgress(videoId, 15)

            val success = downloadFile(context, videoId, proxyUrl, state, resumeFrom = 0L)
            if (success) return
        } catch (e: Exception) {
            CrashLogger.log("DownloadManager", extra = "Proxy download failed: ${e.message}, falling back to direct")
            lastException = e
        }

        // Strategy 2: Direct download with URL refresh and resume
        var currentUrl = initialUrl
        for (attempt in 1..maxRetries) {
            try {
                val tmpFile = File(getDownloadDir(context), "$videoId.download")
                val existingBytes = if (tmpFile.exists()) tmpFile.length() else 0L

                val success = downloadFile(context, videoId, currentUrl, state, resumeFrom = existingBytes)
                if (success) return

                throw Exception("Incomplete download: file too small")
            } catch (e: Exception) {
                lastException = e
                CrashLogger.log("DownloadManager", extra = "Direct attempt $attempt/$maxRetries failed: ${e.message}")

                if (attempt < maxRetries) {
                    state?.progress = 15
                    notifyProgress(videoId, 15)
                    try {
                        currentUrl = resolveAudioUrl(context, videoId, song)
                        CrashLogger.log("DownloadManager", extra = "URL refreshed: ${currentUrl.take(80)}...")
                    } catch (re: Exception) {
                        CrashLogger.log("DownloadManager", extra = "URL refresh failed: ${re.message}")
                        throw re
                    }
                    delay(1000L * attempt)
                }
            }
        }
        throw lastException ?: Exception("Download failed")
    }

    /**
     * Multi-connection download: splits the file into up to 8 ranges fetched
     * in parallel, then assembles them. Falls back to single-stream when the
     * server doesn't support ranges. Typical speedup: 4-8x.
     */
    private suspend fun downloadFileSegmented(
        context: Context, videoId: String, audioUrl: String,
        state: DownloadState?, outputFile: File, tmpFile: File
    ): Boolean {
        return withContext(Dispatchers.IO) {
            try {
                val authHeader: Pair<String, String>? = if (audioUrl.contains("googleapis.com")) {
                    GDriveTokenManager.getAccessToken(context)?.let { "Authorization" to "Bearer $it" }
                } else null

                // Probe: does the source support ranges, and how big is it?
                val probeReq = Request.Builder().url(audioUrl)
                    .header("Range", "bytes=0-1")
                    .header("User-Agent", "Mozilla/5.0 (Linux; Android 13) AppleWebKit/537.36")
                    .apply { authHeader?.let { header(it.first, it.second) } }
                    .build()
                val total: Long = httpClient.newCall(probeReq).execute().use { resp ->
                    if (resp.code != 206) return@use -1L
                    resp.header("Content-Range")?.substringAfter('/')?.toLongOrNull() ?: -1L
                }
                if (total < 200_000L) return@withContext false

                val segmentCount = minOf(8, maxOf(2, (total / (512L * 1024L)).toInt()))
                val segSize = total / segmentCount
                val bounds = (0 until segmentCount).map { i ->
                    val start = i * segSize
                    val end = if (i == segmentCount - 1) total - 1 else start + segSize - 1
                    Triple(i, start, end)
                }
                val partFiles = bounds.map { (i, _, _) ->
                    File(getDownloadDir(context), "$videoId.part$i")
                }
                val read = java.util.concurrent.atomic.AtomicLong(0L)
                val lastNotify = java.util.concurrent.atomic.AtomicLong(0L)

                kotlinx.coroutines.coroutineScope {
                    bounds.forEach { (i, start, end) ->
                        launch {
                            val req = Request.Builder().url(audioUrl)
                                .header("Range", "bytes=$start-$end")
                                .header("User-Agent", "Mozilla/5.0 (Linux; Android 13) AppleWebKit/537.36")
                                .apply { authHeader?.let { header(it.first, it.second) } }
                                .build()
                            httpClient.newCall(req).execute().use { r ->
                                if (r.code != 206) throw Exception("Segment $i: HTTP ${r.code}")
                                val expected = end - start + 1
                                val body = r.body ?: throw Exception("Segment $i: empty body")
                                body.byteStream().use { input ->
                                    java.io.FileOutputStream(partFiles[i]).use { out ->
                                        val buf = ByteArray(128 * 1024)
                                        var segRead = 0L
                                        var n: Int
                                        while (input.read(buf).also { n = it } != -1) {
                                            out.write(buf, 0, n)
                                            segRead += n
                                            val done = read.addAndGet(n.toLong())
                                            val now = System.currentTimeMillis()
                                            if (now - lastNotify.get() > 400) {
                                                lastNotify.set(now)
                                                val p = 15 + ((done * 80) / total).toInt().coerceIn(0, 95)
                                                if (p > (state?.progress ?: 0)) {
                                                    state?.progress = p
                                                    notifyProgress(videoId, p)
                                                }
                                            }
                                        }
                                        if (segRead != expected) {
                                            throw Exception("Segment $i incomplete: $segRead/$expected")
                                        }
                                    }
                                }
                            }
                        }
                    }
                }

                // assemble parts in order
                tmpFile.outputStream().use { out ->
                    partFiles.forEach { pf -> pf.inputStream().use { it.copyTo(out, 128 * 1024) } }
                }
                partFiles.forEach { it.delete() }

                val size = tmpFile.length()
                if (size < total * 99 / 100 || size < 10_000L) {
                    tmpFile.delete()
                    CrashLogger.log("DownloadManager", extra = "Segmented size mismatch: $size / $total")
                    return@withContext false
                }
                tmpFile.renameTo(outputFile)
                CrashLogger.log("DownloadManager", extra = "Segmented download OK: $size bytes in $segmentCount parts")
                true
            } catch (e: Exception) {
                CrashLogger.log("DownloadManager", extra = "Segmented failed: ${e.message}")
                val parts = getDownloadDir(context).listFiles()
                if (parts != null) {
                    for (pf in parts) {
                        if (pf.name.startsWith(videoId + ".part")) pf.delete()
                    }
                }
                false
            }
        }
    }

    private suspend fun downloadFile(context: Context, videoId: String, audioUrl: String, state: DownloadState?, resumeFrom: Long = 0L): Boolean {
        return withContext(Dispatchers.IO) {
            val outputFile = File(getDownloadDir(context), "$videoId.mp3")
            val tmpFile = File(getDownloadDir(context), "$videoId.download")

            val requestBuilder = Request.Builder().url(audioUrl)
                .header("User-Agent", "Mozilla/5.0 (Linux; Android 13) AppleWebKit/537.36")

            // Resume from partial download
            if (resumeFrom > 0 && tmpFile.exists() && tmpFile.length() == resumeFrom) {
                requestBuilder.header("Range", "bytes=$resumeFrom-")
                CrashLogger.log("DownloadManager", extra = "Resuming download from $resumeFrom bytes")
            } else {
                tmpFile.delete()
                outputFile.delete()
            }

            // Get valid access token for Google Drive URLs
            if (audioUrl.contains("googleapis.com")) {
                val token = GDriveTokenManager.getAccessToken(context)
                if (token != null) {
                    requestBuilder.header("Authorization", "Bearer $token")
                }
            }

            val response = httpClient.newCall(requestBuilder.build()).execute()
            response.use { resp ->
                if (resp.code == 416) {
                    // Range not satisfiable = file already fully downloaded
                    if (tmpFile.exists() && tmpFile.length() > 10000) {
                        tmpFile.renameTo(outputFile)
                        return@withContext true
                    }
                    throw Exception("Range not satisfiable but file is incomplete")
                }

                if (!resp.isSuccessful) {
                    throw Exception("HTTP ${resp.code}: ${resp.message}")
                }

                val isResuming = resp.code == 206
                val contentLength = resp.body?.contentLength() ?: 0L
                val totalExpected = if (isResuming) resumeFrom + contentLength else contentLength

                CrashLogger.log("DownloadManager", extra = "HTTP ${resp.code}, contentLength=$contentLength, resuming=$isResuming, totalExpected=$totalExpected")

                resp.body?.byteStream()?.use { input ->
                    FileOutputStream(tmpFile, isResuming).use { output ->
                        val buffer = ByteArray(65536)
                        var bytesRead: Int
                        var totalRead = if (isResuming) resumeFrom else 0L

                        while (input.read(buffer).also { bytesRead = it } != -1) {
                            output.write(buffer, 0, bytesRead)
                            totalRead += bytesRead

                            if (totalExpected > 0) {
                                val p = 15 + ((totalRead * 80) / totalExpected).toInt().coerceIn(0, 95)
                                if (p > (state?.progress ?: 0)) {
                                    state?.progress = p
                                    notifyProgress(videoId, p)
                                }
                            } else {
                                val p = 50 + (totalRead / 1048576).toInt().coerceAtMost(40)
                                if (p > (state?.progress ?: 0)) {
                                    state?.progress = p
                                    notifyProgress(videoId, p)
                                }
                            }
                        }
                    }
                }

                val downloadedBytes = tmpFile.length()

                // Verify: if we know the total expected, check it matches
                if (totalExpected > 0 && downloadedBytes < totalExpected) {
                    CrashLogger.log("DownloadManager", extra = "Truncated: got $downloadedBytes of $totalExpected bytes")
                    throw Exception("Incomplete download: got $downloadedBytes of $totalExpected bytes")
                }

                // Minimum sanity check
                if (downloadedBytes < 10000) {
                    tmpFile.delete()
                    throw Exception("Downloaded file too small (${downloadedBytes} bytes)")
                }

                // Rename to final .mp3
                outputFile.delete()
                val renamed = tmpFile.renameTo(outputFile)
                if (!renamed) {
                    tmpFile.copyTo(outputFile, overwrite = true)
                    tmpFile.delete()
                }

                CrashLogger.log("DownloadManager", extra = "File saved: ${outputFile.absolutePath} (${outputFile.length()} bytes)")
                true
            }
        }
    }


    private fun notifyProgress(videoId: String, progress: Int) {
        listeners.forEach { it.onProgressUpdate(videoId, progress) }
    }

    private fun notifyComplete(videoId: String) {
        listeners.forEach { it.onDownloadComplete(videoId) }
    }

    private fun notifyFailed(videoId: String, error: String) {
        listeners.forEach { it.onDownloadFailed(videoId, error) }
    }

    fun deleteSong(context: Context, videoId: String) {
        scope.launch {
            val file = File(getDownloadDir(context), "$videoId.mp3")
            if (file.exists()) file.delete()
            File(getDownloadDir(context), "$videoId.download").delete()
            removeSongMetadata(context, videoId)
        }
    }

    private fun saveSongMetadata(context: Context, song: OnlineSong) {
        try {
            val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            val json = prefs.getString(KEY_DOWNLOADED_SONGS, "[]")
            val type = object : TypeToken<MutableList<DownloadedSongInfo>>() {}.type
            val list: MutableList<DownloadedSongInfo> = try {
                gson.fromJson(json, type) ?: mutableListOf()
            } catch (_: Exception) { mutableListOf() }

            if (list.none { it.videoId == song.videoId }) {
                list.add(DownloadedSongInfo(
                    id = song.id, title = song.title, artist = song.artist,
                    artworkUrl = song.artworkUrl, videoId = song.videoId,
                    filename = "${song.videoId}.mp3", durationMs = song.durationMs,
                    timestamp = System.currentTimeMillis()
                ))
            }
            val success = prefs.edit().putString(KEY_DOWNLOADED_SONGS, gson.toJson(list)).commit()
            CrashLogger.log("DownloadManager", extra = "saveSongMetadata: commit=$success, videoId=${song.videoId}, listSize=${list.size}")
        } catch (e: Exception) {
            CrashLogger.log("DownloadManager", extra = "saveSongMetadata FAILED: ${e.message}")
        }
    }

    private fun removeSongMetadata(context: Context, videoId: String) {
        try {
            val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            val json = prefs.getString(KEY_DOWNLOADED_SONGS, "[]")
            val type = object : TypeToken<MutableList<DownloadedSongInfo>>() {}.type
            val list: MutableList<DownloadedSongInfo> = try {
                gson.fromJson(json, type) ?: mutableListOf()
            } catch (_: Exception) { mutableListOf() }
            list.removeAll { it.videoId == videoId }
            prefs.edit().putString(KEY_DOWNLOADED_SONGS, gson.toJson(list)).commit()
        } catch (_: Exception) {}
    }

    fun getDownloadedSongs(context: Context): List<DownloadedSongInfo> {
        val dir = getDownloadDir(context)

        // Load metadata from prefs
        val metaList = try {
            val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            val json = prefs.getString(KEY_DOWNLOADED_SONGS, "[]")
            val type = object : TypeToken<List<DownloadedSongInfo>>() {}.type
            gson.fromJson<List<DownloadedSongInfo>>(json, type) ?: emptyList()
        } catch (_: Exception) { emptyList() }

        val metaByVid = metaList.associateBy { it.videoId }

        // Scan filesystem for all .mp3 files
        val files = dir.listFiles()?.filter {
            it.name.endsWith(".mp3") && it.length() > 10000
        } ?: emptyList()

        val result = mutableListOf<DownloadedSongInfo>()

        for (file in files) {
            val videoId = file.nameWithoutExtension

            val meta = metaByVid[videoId]
            if (meta != null) {
                result.add(meta)
            } else {
                // File exists but no metadata - create a placeholder
                result.add(DownloadedSongInfo(
                    id = "yt_$videoId",
                    title = videoId,
                    artist = "Unknown Artist",
                    artworkUrl = null,
                    videoId = videoId,
                    filename = file.name,
                    durationMs = 0L,
                    timestamp = file.lastModified()
                ))
            }
        }

        // Also add metadata entries that have valid files
        for (meta in metaList) {
            if (meta.videoId != null && result.none { it.videoId == meta.videoId }) {
                val file = File(dir, "${meta.videoId}.mp3")
                if (file.exists() && file.length() > 10000) {
                    result.add(meta)
                }
            }
        }

        return result
    }


    data class DownloadedSongInfo(
        val id: String,
        val title: String,
        val artist: String,
        val artworkUrl: String?,
        val videoId: String?,
        val filename: String,
        val durationMs: Long,
        val timestamp: Long
    )
}
