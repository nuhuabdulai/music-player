package com.polymath.musicplayer.ui

import android.app.Application
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.polymath.musicplayer.data.AppConfig
import com.polymath.musicplayer.data.DriveFolderConfig
import com.polymath.musicplayer.data.MusicRepository
import com.polymath.musicplayer.model.OnlineSong
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch

class HomeViewModel(app: Application) : AndroidViewModel(app) {
    private val appContext = app.applicationContext

    private val _genreRows = MutableStateFlow<Map<Int, List<OnlineSong>>>(emptyMap())
    val genreRows: StateFlow<Map<Int, List<OnlineSong>>> = _genreRows

    private val _driveFolders = MutableStateFlow<List<DriveFolderConfig>?>(null)
    val driveFolders: StateFlow<List<DriveFolderConfig>?> = _driveFolders

    private suspend fun ensureServer() {
        runCatching { com.polymath.musicplayer.ServerConfig.getBaseUrl(appContext) }
    }

    fun load(genreQueries: List<String>) {
        viewModelScope.launch {
            ensureServer()
            val driveDeferred = async { MusicRepository.appConfig(appContext)?.driveFolders?.take(3) }
            val rows = genreQueries.mapIndexed { index, query ->
                index to (MusicRepository.search(appContext, query)?.songs?.take(10)
                    ?.map { it.toOnlineSong() } ?: emptyList())
            }.toMap()
            _genreRows.value = rows
            _driveFolders.value = driveDeferred.await()
        }
    }
}
