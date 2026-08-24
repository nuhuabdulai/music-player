package com.polymath.musicplayer

import android.content.ContentValues
import android.content.Context
import android.media.MediaScannerConnection
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import java.io.File

/**
 * Copies offline-downloaded songs out of the app's private folder into the
 * phone's public Music library (Music/DhopesMusic) so any player or file
 * manager can see them.
 *
 * Android 10+: MediaStore, no permission needed.
 * Android 8-9: direct write, requires WRITE_EXTERNAL_STORAGE granted.
 */
object ExportManager {

    const val SUBDIR = "DhopesMusic"

    fun sanitizeName(artist: String, title: String): String {
        val clean = { s: String -> s.replace(Regex("[\\\\/:*?\"<>|]"), "_").trim() }
        val base = "${clean(artist)} - ${clean(title)}"
        return if (base == " - ") "song.mp3" else "$base.mp3"
    }

    /** Returns null on success, else a human-readable error. */
    fun export(context: Context, src: File, artist: String, title: String): String? {
        if (!src.exists() || src.length() < 1000) return "File missing on device"
        val displayName = sanitizeName(artist, title)

        return try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                exportViaMediaStore(context, src, displayName)
            } else {
                exportLegacy(context, src, displayName)
            }
        } catch (e: SecurityException) {
            "Storage permission denied"
        } catch (e: Exception) {
            "Export failed: ${e.message}"
        }
    }

    private fun exportViaMediaStore(context: Context, src: File, displayName: String): String? {
        val resolver = context.contentResolver
        val values = ContentValues().apply {
            put(MediaStore.Audio.Media.DISPLAY_NAME, displayName)
            put(MediaStore.Audio.Media.MIME_TYPE, "audio/mpeg")
            put(MediaStore.Audio.Media.RELATIVE_PATH,
                Environment.DIRECTORY_MUSIC + "/" + SUBDIR)
            put(MediaStore.Audio.Media.IS_PENDING, 1)
        }
        // skip if the exact name is already in the library
        val dup = resolver.query(
            MediaStore.Audio.Media.EXTERNAL_CONTENT_URI,
            arrayOf(MediaStore.Audio.Media._ID),
            "${MediaStore.Audio.Media.DISPLAY_NAME}=?",
            arrayOf(displayName), null)?.use { it.count > 0 }
        if (dup == true) return "Already in $SUBDIR folder"

        val uri = resolver.insert(MediaStore.Audio.Media.EXTERNAL_CONTENT_URI, values)
            ?: return "Could not create entry"
        try {
            resolver.openOutputStream(uri)?.use { out ->
                src.inputStream().use { it.copyTo(out, bufferSize = 128 * 1024) }
            } ?: return "Could not open output"
            values.clear()
            values.put(MediaStore.Audio.Media.IS_PENDING, 0)
            resolver.update(uri, values, null, null)
        } catch (e: Exception) {
            resolver.delete(uri, null, null)
            throw e
        }
        return null
    }

    private fun exportLegacy(context: Context, src: File, displayName: String): String? {
        val dir = File(Environment.getExternalStoragePublicDirectory(
            Environment.DIRECTORY_MUSIC), SUBDIR)
        if (!dir.exists()) dir.mkdirs()
        val outFile = File(dir, displayName)
        if (outFile.exists()) return "Already in $SUBDIR folder"
        src.copyTo(outFile, overwrite = false)
        MediaScannerConnection.scanFile(
            context, arrayOf(outFile.absolutePath), arrayOf("audio/mpeg"), null)
        return null
    }
}
