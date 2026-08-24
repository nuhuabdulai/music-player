package com.polymath.musicplayer.ui

import android.app.Application
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.polymath.musicplayer.api.ApiClient
import com.polymath.musicplayer.data.MusicRepository
import com.polymath.musicplayer.model.LastFmArtistResponse
import com.polymath.musicplayer.model.LastFmSimilarResponse
import com.polymath.musicplayer.model.LastFmTagArtistsResponse
import com.polymath.musicplayer.model.MusicBrainzSearchResponse
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

data class ArtistBundle(
    val lastFm: LastFmArtistResponse?,
    val musicBrainz: MusicBrainzSearchResponse?
)

class DiscoverViewModel(app: Application) : AndroidViewModel(app) {
    private val appContext = app.applicationContext

    private val _tagArtists = MutableStateFlow<LastFmTagArtistsResponse?>(null)
    val tagArtists: StateFlow<LastFmTagArtistsResponse?> = _tagArtists

    suspend fun fetchArtistBundle(query: String): ArtistBundle? = withContext(Dispatchers.IO) {
        val lfm = runCatching { MusicRepository.artistInfo(appContext, query) }.getOrNull()
        val mb = if (lfm?.artist == null) {
            runCatching { ApiClient.musicBrainzApi.search(query, "artist", 5) }.getOrNull()
        } else null
        if (lfm?.artist != null || mb?.artists?.isNotEmpty() == true) ArtistBundle(lfm, mb) else null
    }

    suspend fun fetchSimilar(query: String): LastFmSimilarResponse? =
        runCatching { MusicRepository.similarArtists(appContext, query, 12) }.getOrNull()

    fun loadTagArtists(tag: String) {
        viewModelScope.launch {
            _tagArtists.value = MusicRepository.topArtistsByTag(appContext, tag, 12)
        }
    }
}
