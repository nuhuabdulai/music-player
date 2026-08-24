package com.polymath.musicplayer.ui

import android.app.Application
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.polymath.musicplayer.data.MusicRepository
import com.polymath.musicplayer.model.OnlineSong
import com.polymath.musicplayer.model.TrendingResponse
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch

data class SearchUiState(
    val loading: Boolean = false,
    val query: String = "",
    val songs: List<OnlineSong> = emptyList(),
    val aiMatch: String? = null,
    val error: String? = null
)

class SearchViewModel(app: Application) : AndroidViewModel(app) {
    private val appContext = app.applicationContext

    private val _trending = MutableStateFlow<TrendingResponse?>(null)
    val trending: StateFlow<TrendingResponse?> = _trending

    private val _results = MutableStateFlow(SearchUiState())
    val results: StateFlow<SearchUiState> = _results

    private var searchJob: Job? = null

    init {
        viewModelScope.launch {
            runCatching { com.polymath.musicplayer.ServerConfig.getBaseUrl(appContext) }
            _trending.value = MusicRepository.trending(appContext)
        }
    }

    fun search(query: String, byLyrics: Boolean) {
        searchJob?.cancel()
        _results.value = SearchUiState(loading = true, query = query)
        searchJob = viewModelScope.launch {
            try {
                var aiMatch: String? = null
                val songs = if (byLyrics) {
                    try {
                        val found = MusicRepository.findSong(appContext, query)
                        aiMatch = when (found?.source) {
                            "ai" -> "AI guess"
                            "lyrics" -> "Lyrics match"
                            else -> null
                        }
                        found?.songs?.map { it.toOnlineSong() } ?: emptyList()
                    } catch (_: Exception) {
                        emptyList()
                    }
                } else {
                    MusicRepository.search(appContext, query)?.songs?.map { it.toOnlineSong() }
                        ?: throw Exception("No connection")
                }
                _results.value = SearchUiState(
                    loading = false, query = query, songs = songs, aiMatch = aiMatch
                )
            } catch (e: Exception) {
                _results.value = SearchUiState(
                    loading = false, query = query, error = "Search failed: ${e.message}"
                )
            }
        }
    }
}
