package com.polymath.musicplayer.model

import com.google.gson.annotations.SerializedName

// ==================== iTunes ====================

data class ItunesSearchResponse(
    @SerializedName("resultCount") val resultCount: Int,
    @SerializedName("results") val results: List<ItunesTrack>
)

data class ItunesTrack(
    @SerializedName("trackId") val trackId: Long,
    @SerializedName("trackName") val trackName: String,
    @SerializedName("artistName") val artistName: String,
    @SerializedName("collectionName") val collectionName: String?,
    @SerializedName("artworkUrl100") val artworkUrl100: String?,
    @SerializedName("previewUrl") val previewUrl: String?,
    @SerializedName("trackTimeMillis") val trackTimeMillis: Long?,
    @SerializedName("primaryGenreName") val primaryGenreName: String?,
    @SerializedName("releaseDate") val releaseDate: String?,
    @SerializedName("country") val country: String?
)

// ==================== Jamendo ====================

data class JamendoTrackResponse(
    @SerializedName("headers") val headers: JamendoHeaders?,
    @SerializedName("results") val results: List<JamendoTrack>
)

data class JamendoHeaders(
    @SerializedName("status") val status: String?,
    @SerializedName("code") val code: Int?,
    @SerializedName("error_message") val errorMessage: String?
)

data class JamendoTrack(
    @SerializedName("id") val id: String,
    @SerializedName("name") val name: String,
    @SerializedName("duration") val duration: Int,
    @SerializedName("artist_name") val artistName: String,
    @SerializedName("album_name") val albumName: String?,
    @SerializedName("audiourl") val audioUrl: String?,
    @SerializedName("audiodownload") val audioDownload: String?,
    @SerializedName("image") val image: String?
)

// ==================== Extractor ====================

data class ExtractorSearchResponse(
    @SerializedName("songs") val songs: List<ExtractorSong>
)

data class FindSongResponse(
    @SerializedName("source") val source: String? = null,
    @SerializedName("songs") val songs: List<ExtractorSong> = emptyList(),
    @SerializedName("confidence") val confidence: Int? = null,
    @SerializedName("note") val note: String? = null,
    @SerializedName("matched_local") val matchedLocal: LocalAudioMatch? = null
)

data class LocalAudioMatch(
    @SerializedName("title") val title: String? = null,
    @SerializedName("artist") val artist: String? = null,
    @SerializedName("file") val file: String? = null
)

data class ExtractorSong(
    @SerializedName("id") val id: String,
    @SerializedName("title") val title: String,
    @SerializedName("artist") val artist: String? = null,
    @SerializedName("duration") val duration: Int = 0,
    @SerializedName("thumbnail") val thumbnail: String? = null
) {
    fun toOnlineSong(): com.polymath.musicplayer.model.OnlineSong {
        return OnlineSong(
            id = "yt_$id", title = title, artist = artist ?: "Unknown",
            artworkUrl = thumbnail, audioUrl = "",
            durationMs = duration.toLong() * 1000,
            source = "YouTube", videoId = id
        )
    }
}

data class ExtractorStreamResponse(
    @SerializedName("id") val id: String,
    @SerializedName("title") val title: String,
    @SerializedName("artist") val artist: String,
    @SerializedName("audioUrl") val audioUrl: String,
    @SerializedName("duration") val duration: Int,
    @SerializedName("thumbnail") val thumbnail: String?
)

data class DiscoveryResponse(
    @SerializedName("youtube") val youtube: List<ExtractorSong>,
    @SerializedName("lastfm") val lastfm: List<LastFmArtist>,
    @SerializedName("mb") val mb: List<MusicBrainzArtist>
)

// ==================== Last.fm ====================

data class LastFmArtistResponse(
    @SerializedName("artist") val artist: LastFmArtistDetail?
)

data class LastFmArtistDetail(
    @SerializedName("name") val name: String,
    @SerializedName("url") val url: String?,
    @SerializedName("image") val image: List<LastFmImage>?,
    @SerializedName("stats") val stats: LastFmStats?,
    @SerializedName("tags") val tags: LastFmTags?,
    @SerializedName("bio") val bio: LastFmBio?,
    @SerializedName("similar") val similar: LastFmSimilarArtistList?
)

data class LastFmImage(
    @SerializedName("#text") val url: String,
    @SerializedName("size") val size: String
)

data class LastFmStats(
    @SerializedName("listeners") val listeners: String?,
    @SerializedName("playcount") val playcount: String?
)

data class LastFmTags(
    @SerializedName("tag") val tag: List<LastFmTag>?
)

data class LastFmTag(
    @SerializedName("name") val name: String,
    @SerializedName("url") val url: String?
)

data class LastFmBio(
    @SerializedName("summary") val summary: String?,
    @SerializedName("content") val content: String?
)

data class LastFmSimilarArtistList(
    @SerializedName("artist") val artist: List<LastFmArtist>?
)

data class LastFmArtist(
    @SerializedName("name") val name: String,
    @SerializedName("listeners") val listeners: String?,
    @SerializedName("url") val url: String?,
    @SerializedName("image") val image: List<LastFmImage>?,
    @SerializedName("match") val match: String?
)

data class LastFmSimilarResponse(
    @SerializedName("similarartists") val similarArtists: LastFmSimilarArtistList?
)

data class LastFmTopTracksResponse(
    @SerializedName("toptracks") val topTracks: LastFmTopTracks?
)

data class LastFmTopTracks(
    @SerializedName("track") val tracks: List<LastFmTrack>?
)

data class LastFmTrack(
    @SerializedName("name") val name: String,
    @SerializedName("artist") val artist: LastFmTrackArtist?,
    @SerializedName("listeners") val listeners: String?,
    @SerializedName("url") val url: String?,
    @SerializedName("image") val image: List<LastFmImage>?
)

data class LastFmTrackArtist(
    @SerializedName("name") val name: String,
    @SerializedName("url") val url: String?
)

data class LastFmTagArtistsResponse(
    @SerializedName("topartists") val topArtists: LastFmTopArtists?
)

data class LastFmTopArtists(
    @SerializedName("artist") val artist: List<LastFmArtist>?
)

// ==================== MusicBrainz ====================

data class MusicBrainzSearchResponse(
    @SerializedName("artists") val artists: List<MusicBrainzArtist>?
)

data class MusicBrainzArtist(
    @SerializedName("id") val id: String,
    @SerializedName("name") val name: String,
    @SerializedName("disambiguation") val disambiguation: String?,
    @SerializedName("type") val type: String?,
    @SerializedName("country") val country: String?,
    @SerializedName("life-span") val lifeSpan: MusicBrainzLifeSpan?,
    @SerializedName("tags") val tags: List<MusicBrainzTag>?,
    @SerializedName("score") val score: Int?
)

data class MusicBrainzLifeSpan(
    @SerializedName("begin") val begin: String?,
    @SerializedName("ended") val ended: Boolean?
)

data class MusicBrainzTag(
    @SerializedName("name") val name: String,
    @SerializedName("count") val count: Int?
)

// ==================== Mubert ====================

data class MubertGenerateRequest(
    @SerializedName("prompt") val prompt: String,
    @SerializedName("duration") val duration: Int = 60,
    @SerializedName("bitrate") val bitrate: Int = 128,
    @SerializedName("format") val format: String = "mp3",
    @SerializedName("intensity") val intensity: String = "medium"
)

data class MubertGenerateResponse(
    @SerializedName("data") val data: MubertTrackData?
)

data class MubertTrackData(
    @SerializedName("id") val id: String?,
    @SerializedName("prompt") val prompt: String?,
    @SerializedName("duration") val duration: Int?,
    @SerializedName("generations") val generations: List<MubertGeneration>?
)

data class MubertGeneration(
    @SerializedName("status") val status: String?,
    @SerializedName("url") val url: String?,
    @SerializedName("format") val format: String?
)

data class MubertTrackResponse(
    @SerializedName("data") val data: MubertTrackData?
)

// ==================== Common ====================

data class OnlineSong(
    val id: String,
    val title: String,
    val artist: String,
    val artworkUrl: String?,
    var audioUrl: String,
    val durationMs: Long,
    val source: String,
    val genre: String? = null,
    val albumName: String? = null,
    val country: String? = null,
    val videoId: String? = null
)

data class CountryInfo(
    val code: String,
    val name: String,
    val emoji: String
)

// ==================== Google Drive ====================

data class GDriveStatus(
    @SerializedName("connected") val connected: Boolean,
    @SerializedName("configured") val configured: Boolean
)

data class GDriveAuthUrl(
    @SerializedName("url") val url: String?,
    @SerializedName("message") val message: String?
)

data class GDriveListResponse(
    @SerializedName("files") val files: List<GDriveFile>,
    @SerializedName("nextPageToken") val nextPageToken: String?
)

data class GDriveFoldersResponse(
    @SerializedName("folders") val folders: List<GDriveFile>,
    @SerializedName("current") val current: GDriveFile?,
    @SerializedName("parentId") val parentId: String?
)

data class GDriveSearchResponse(
    @SerializedName("files") val files: List<GDriveFile>
)

data class GDriveFile(
    @SerializedName("id") val id: String,
    @SerializedName("name") val name: String,
    @SerializedName("mimeType") val mimeType: String? = null,
    @SerializedName("size") val size: String? = null,
    @SerializedName("modifiedTime") val modifiedTime: String? = null,
    @SerializedName("thumbnailLink") val thumbnailLink: String? = null,
    @SerializedName("parents") val parents: List<String>? = null
)

// ==================== Download ====================

data class DownloadRequest(
    @SerializedName("videoId") val videoId: String,
    @SerializedName("title") val title: String,
    @SerializedName("artist") val artist: String
)

data class DownloadResponse(
    @SerializedName("success") val success: Boolean,
    @SerializedName("videoId") val videoId: String?,
    @SerializedName("filename") val filename: String?,
    @SerializedName("error") val error: String?
)

data class DownloadStatusResponse(
    @SerializedName("status") val status: String,
    @SerializedName("progress") val progress: Int,
    @SerializedName("filename") val filename: String?,
    @SerializedName("error") val error: String?
)

data class DownloadedListResponse(
    @SerializedName("songs") val songs: List<DownloadedSong>
)

data class DownloadedSong(
    @SerializedName("id") val id: String,
    @SerializedName("title") val title: String,
    @SerializedName("artist") val artist: String,
    @SerializedName("filename") val filename: String,
    @SerializedName("size") val size: Long,
    @SerializedName("duration") val duration: Long?
)

// ==================== Lyrics ====================

data class LyricsResponse(
    @SerializedName("syncedLyrics") val syncedLyrics: String?,
    @SerializedName("plainLyrics") val plainLyrics: String?,
    @SerializedName("error") val error: String? = null
)

// ==================== Trending / Browse ====================

data class TrendingResponse(
    @SerializedName("songs") val songs: List<ExtractorSong>,
    @SerializedName("categories") val categories: List<String>
)

data class BrowseResponse(
    @SerializedName("songs") val songs: List<ExtractorSong>
)

