package com.polymath.musicplayer

import android.content.Context
import com.google.gson.Gson
import com.google.gson.reflect.TypeToken
import com.polymath.musicplayer.model.OnlineSong
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.util.UUID
import java.util.concurrent.TimeUnit

/**
 * Cloud sync for user state (favorites + play history).
 *
 * Every install gets an anonymous device id. On startup we pull the cloud
 * copy, merge it into local (local order wins, unseen remote items are
 * appended), then push the merged result back — so favorites and recents
 * survive reinstalls/updates and follow a user across devices.
 *
 * Server endpoints: GET/POST /sync/:deviceId (see music-extractor/server.js).
 */
object SyncManager {

    private const val PREFS = "cloud_sync"
    private const val KEY_DEVICE_ID = "device_id"
    private const val KEY_HISTORY = "history_json"
    private const val HISTORY_PREFS = "play_history"
    private const val MAX_HISTORY = 50
    private const val PUSH_DEBOUNCE_MS = 3000L

    private val gson = Gson()
    private val jsonType = "application/json; charset=utf-8".toMediaType()

    private val client = OkHttpClient.Builder()
        .connectTimeout(10, TimeUnit.SECONDS)
        .readTimeout(30, TimeUnit.SECONDS)
        .build()

    @Volatile private var pushScheduled = false

    fun deviceId(context: Context): String {
        val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        prefs.getString(KEY_DEVICE_ID, null)?.let { return it }
        val id = "dev-" + UUID.randomUUID().toString().replace("-", "").take(24)
        prefs.edit().putString(KEY_DEVICE_ID, id).apply()
        return id
    }

    /**
     * Full cycle at app start: pull cloud → merge into local → push merged.
     * Safe to call repeatedly; all failures are silent (offline must never
     * break playback UX) but logged.
     */
    fun syncNow(context: Context) {
        AppScope.scope.launch(Dispatchers.IO) {
            try {
                val base = ServerConfig.getBaseUrl(context).removeSuffix("/")

                val remote = pull(base, deviceId(context)) ?: return@launch

                var changed = false
                changed = mergeFavorites(context, remote.favorites) || changed
                changed = mergeHistory(context, remote.history) || changed
                changed = PlaylistManager.mergeRemote(context, remote.playlists) || changed

                // Push merged state so other devices converge on it too
                push(base, context)
                if (changed) CrashLogger.log("Sync", extra = "Merged cloud state into local")
            } catch (e: Exception) {
                CrashLogger.log("Sync", extra = "syncNow failed: ${e.message}")
            }
        }
    }

    /** Call after any local change; debounced so rapid toggles don't spam the server. */
    fun schedulePush(context: Context) {
        if (pushScheduled) return
        pushScheduled = true
        val appCtx = context.applicationContext
        AppScope.scope.launch {
            try {
                delay(PUSH_DEBOUNCE_MS)
                val base = withContext(Dispatchers.IO) { ServerConfig.getBaseUrl(appCtx).removeSuffix("/") }
                push(base, appCtx)
            } catch (e: Exception) {
                CrashLogger.log("Sync", extra = "schedulePush failed: ${e.message}")
            } finally {
                pushScheduled = false
            }
        }
    }

    private data class SyncDoc(val deviceId: String? = null, val updatedAt: Long? = null,
                               val favorites: List<OnlineSong> = emptyList(), val history: String = "",
                               val playlists: List<PlaylistManager.Playlist> = emptyList())

    private data class PushBody(
        val favorites: List<OnlineSong>,
        val history: String,
        val playlists: List<PlaylistManager.Playlist>
    )

    private fun pull(base: String, id: String): SyncDoc? = try {
        val req = Request.Builder()
            .url("$base/sync/$id")
            .header("ngrok-skip-browser-warning", "true")
            .get().build()
        client.newCall(req).execute().use { resp ->
            if (!resp.isSuccessful) null
            else gson.fromJson(resp.body?.string() ?: "null", SyncDoc::class.java)
        }
    } catch (e: Exception) {
        CrashLogger.log("Sync", extra = "pull failed: ${e.message}")
        null
    }

    private fun push(base: String, context: Context): Boolean = try {
        val body = gson.toJson(
            PushBody(
                FavoritesManager.getFavorites(context),
                readHistory(context),
                PlaylistManager.getAll(context)
            )
        ).toRequestBody(jsonType)
        val req = Request.Builder()
            .url("$base/sync/${deviceId(context)}")
            .header("ngrok-skip-browser-warning", "true")
            .post(body).build()
        client.newCall(req).execute().use { it.isSuccessful }
    } catch (e: Exception) {
        CrashLogger.log("Sync", extra = "push failed: ${e.message}")
        false
    }

    /** Union by song id — local order preserved, unseen remote songs appended. */
    private fun mergeFavorites(context: Context, remote: List<OnlineSong>): Boolean {
        if (remote.isEmpty()) return false
        val local = FavoritesManager.getFavorites(context)
        val localIds = local.map { it.id }.toHashSet()
        val additions = remote.filter { it.id !in localIds }
        if (additions.isEmpty()) return false
        val merged = local + additions
        val prefs = context.getSharedPreferences("favorites", Context.MODE_PRIVATE)
        prefs.edit().putString("favorite_songs", gson.toJson(merged)).apply()
        return true
    }

    /**
     * History is stored as "id:::title:::artist:::art:::videoId|||..." (newest
     * first). Local order wins; remote entries the device hasn't seen are
     * appended so switching devices still shows what you played elsewhere.
     */
    private fun mergeHistory(context: Context, remoteHistory: String): Boolean {
        if (remoteHistory.isBlank()) return false
        val localEntries = readHistory(context).split("|||").filter { it.isNotBlank() }.toMutableList()
        val seenIds = localEntries.map { it.substringBefore(":::") }.toHashSet()
        var added = 0
        for (entry in remoteHistory.split("|||").filter { it.isNotBlank() }) {
            if (localEntries.size >= MAX_HISTORY) break
            val eid = entry.substringBefore(":::")
            if (eid in seenIds) continue
            seenIds.add(eid)
            localEntries.add(entry)
            added++
        }
        if (added == 0) return false
        writeHistory(context, localEntries.take(MAX_HISTORY).joinToString("|||"))
        return true
    }

    private fun readHistory(context: Context): String =
        context.getSharedPreferences(HISTORY_PREFS, Context.MODE_PRIVATE)
            .getString(KEY_HISTORY, "") ?: ""

    private fun writeHistory(context: Context, value: String) {
        context.getSharedPreferences(HISTORY_PREFS, Context.MODE_PRIVATE)
            .edit().putString(KEY_HISTORY, value).apply()
    }
}
