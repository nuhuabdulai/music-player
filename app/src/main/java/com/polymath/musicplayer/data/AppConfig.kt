package com.polymath.musicplayer.data

data class DriveFolderConfig(val label: String, val folderId: String)
data class AppConfig(val driveFolders: List<DriveFolderConfig> = emptyList())
