package com.polymath.musicplayer.data

import android.content.Context
import com.google.gson.Gson
import com.google.gson.reflect.TypeToken
import com.polymath.musicplayer.api.ApiClient
import com.polymath.musicplayer.model.ExtractorSearchResponse
import com.polymath.musicplayer.model.FindSongResponse
import com.polymath.musicplayer.model.LastFmArtistResponse
import com.polymath.musicplayer.model.LastFmSimilarResponse
import com.polymath.musicplayer.model.LastFmTagArtistsResponse
import com.polymath.musicplayer.model.TrendingResponse
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

object MusicRepository {
    private val gson = Gson()
    private const val STALE_MAX_AGE = 30L * 24 * 60 * 60 * 1000

    private suspend inline fun <reified T> cached(
        context: Context,
        key: String,
        noinline fetch: suspend () -> T
    ): T? = withContext(Dispatchers.IO) {
        try {
            val result = fetch()
            try {
                AppDatabase.get(context).cacheDao()
                    .put(CacheEntity(key, gson.toJson(result), System.currentTimeMillis()))
            } catch (_: Exception) {}
            result
        } catch (e: Exception) {
            val entry = try {
                AppDatabase.get(context).cacheDao().get(key)
            } catch (_: Exception) { null }
            if (entry != null && System.currentTimeMillis() - entry.timestamp < STALE_MAX_AGE) {
                try {
                    gson.fromJson<T>(entry.json, object : TypeToken<T>() {}.type)
                } catch (_: Exception) { null }
            } else null
        }
    }

    suspend fun search(context: Context, query: String): ExtractorSearchResponse? =
        cached(context, "search:${query.lowercase().trim()}") {
            ApiClient.extractorApi.search(query)
        }

    suspend fun trending(context: Context): TrendingResponse? =
        cached(context, "trending") { ApiClient.extractorApi.getTrending() }

    suspend fun findSong(context: Context, query: String): FindSongResponse? =
        cached(context, "findsong:${query.lowercase().trim()}") {
            ApiClient.extractorApi.findSong(query)
        }

    suspend fun artistInfo(context: Context, artist: String): LastFmArtistResponse? =
        cached(context, "lfm_artist:${artist.lowercase().trim()}") {
            ApiClient.lastFmApi.getArtistInfo(artist)
        }

    suspend fun similarArtists(context: Context, artist: String, limit: Int = 10): LastFmSimilarResponse? =
        cached(context, "lfm_similar:${artist.lowercase().trim()}:$limit") {
            ApiClient.lastFmApi.getSimilarArtists(artist, limit)
        }

    suspend fun topArtistsByTag(context: Context, tag: String, limit: Int = 20): LastFmTagArtistsResponse? =
        cached(context, "lfm_tag:${tag.lowercase().trim()}:$limit") {
            ApiClient.lastFmApi.getTopArtistsByTag(tag, limit)
    }

    suspend fun appConfig(context: Context): AppConfig? =
        cached(context, "appconfig") { ApiClient.appConfigApi.getConfig() }
}
