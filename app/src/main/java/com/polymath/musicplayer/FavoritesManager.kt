package com.polymath.musicplayer

import android.content.Context
import com.google.gson.Gson
import com.google.gson.reflect.TypeToken
import com.polymath.musicplayer.model.OnlineSong

object FavoritesManager {
    private const val PREFS_NAME = "favorites"
    private const val KEY_FAVORITES = "favorite_songs"
    private val gson = Gson()

    interface FavoritesListener {
        fun onFavoriteChanged(songId: String, isFavorite: Boolean)
    }

    private val listeners = java.util.concurrent.CopyOnWriteArrayList<FavoritesListener>()

    fun addListener(l: FavoritesListener) { listeners.add(l) }
    fun removeListener(l: FavoritesListener) { listeners.remove(l) }

    fun isFavorite(context: Context, songId: String): Boolean {
        val songs = getFavorites(context)
        return songs.any { it.id == songId }
    }

    fun toggleFavorite(context: Context, song: OnlineSong): Boolean {
        val songs = getFavorites(context).toMutableList()
        val existing = songs.indexOfFirst { it.id == song.id }
        val isNowFavorite: Boolean
        if (existing >= 0) {
            songs.removeAt(existing)
            isNowFavorite = false
        } else {
            songs.add(0, song)
            isNowFavorite = true
        }
        saveFavorites(context, songs)
        SyncManager.schedulePush(context)
        listeners.forEach { it.onFavoriteChanged(song.id, isNowFavorite) }
        return isNowFavorite
    }

    fun getFavorites(context: Context): List<OnlineSong> {
        val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        val json = prefs.getString(KEY_FAVORITES, "[]")
        val type = object : TypeToken<List<OnlineSong>>() {}.type
        return try {
            gson.fromJson<List<OnlineSong>>(json, type) ?: emptyList()
        } catch (_: Exception) {
            emptyList()
        }
    }

    private fun saveFavorites(context: Context, songs: List<OnlineSong>) {
        val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        prefs.edit().putString(KEY_FAVORITES, gson.toJson(songs)).apply()
    }

    fun removeFavorite(context: Context, songId: String) {
        val songs = getFavorites(context).toMutableList()
        songs.removeAll { it.id == songId }
        saveFavorites(context, songs)
        SyncManager.schedulePush(context)
        listeners.forEach { it.onFavoriteChanged(songId, false) }
    }
}
