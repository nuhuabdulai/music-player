package com.polymath.musicplayer

import android.content.Context
import com.google.gson.Gson
import com.google.gson.reflect.TypeToken
import com.polymath.musicplayer.model.OnlineSong

/**
 * Named playlists, stored locally and synced via the cloud (SyncManager).
 */
object PlaylistManager {

    private const val PREFS = "playlists"
    private const val KEY = "playlists_json"
    private val gson = Gson()

    data class Playlist(
        val id: String,
        val name: String,
        val songs: List<OnlineSong>,
        val updatedAt: Long
    )

    fun getAll(context: Context): List<Playlist> {
        val json = prefs(context).getString(KEY, "[]") ?: "[]"
        return try {
            gson.fromJson<List<Playlist>>(json, object : TypeToken<List<Playlist>>() {}.type)
                ?.sortedByDescending { it.updatedAt } ?: emptyList()
        } catch (_: Exception) { emptyList() }
    }

    fun get(context: Context, id: String): Playlist? =
        getAll(context).firstOrNull { it.id == id }

    /** Create or replace-by-id. Returns the saved playlist. */
    @Synchronized fun save(context: Context, id: String?, name: String, songs: List<OnlineSong>): Playlist {
        val all = getAll(context).toMutableList()
        val pl = Playlist(
            id = id ?: "pl-" + java.util.UUID.randomUUID().toString().replace("-", "").take(16),
            name = name.ifBlank { "My playlist" },
            songs = songs.distinctBy { it.id },
            updatedAt = System.currentTimeMillis()
        )
        all.removeAll { it.id == pl.id }
        all.add(pl)
        persist(context, all)
        SyncManager.schedulePush(context)
        return pl
    }

    @Synchronized fun delete(context: Context, id: String) {
        val all = getAll(context).toMutableList()
        all.removeAll { it.id == id }
        persist(context, all)
        SyncManager.schedulePush(context)
    }

    private fun persist(context: Context, playlists: List<Playlist>) {
        prefs(context).edit().putString(KEY, gson.toJson(playlists)).apply()
    }

    /** Cloud merge: union by id; when both sides have a playlist keep the version with more songs. */
    @Synchronized fun mergeRemote(context: Context, remote: List<Playlist>): Boolean {
        if (remote.isEmpty()) return false
        val local = getAll(context)
        val byId = local.associateBy { it.id }.toMutableMap()
        var changed = false
        for (rp in remote) {
            val lp = byId[rp.id]
            if (lp == null) {
                byId[rp.id] = rp; changed = true
            } else if (rp.songs.size > lp.songs.size && rp.updatedAt >= lp.updatedAt - 60_000) {
                byId[rp.id] = rp; changed = true
            }
        }
        if (changed) persist(context, byId.values.toList())
        return changed
    }

    private fun prefs(context: Context) =
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
}
