package com.polymath.musicplayer.api

import com.polymath.musicplayer.BuildConfig
import com.polymath.musicplayer.model.*
import retrofit2.Response
import retrofit2.http.*
import okhttp3.MultipartBody
import okhttp3.ResponseBody

interface ItunesApi {
    @GET("search")
    suspend fun search(
        @Query("term") term: String,
        @Query("media") media: String = "music",
        @Query("entity") entity: String = "song",
        @Query("limit") limit: Int = 50
    ): ItunesSearchResponse

    @GET("{country}/rss/topsongs/limit=50/json")
    suspend fun topSongsByCountry(@Path("country") country: String = "us"): ItunesSearchResponse
}

interface JamendoApi {
    @GET("tracks/")
    suspend fun getTracks(
        @Query("client_id") clientId: String = CLIENT_ID,
        @Query("format") format: String = "json",
        @Query("limit") limit: Int = 30,
        @Query("order") order: String = "popularity_total",
        @Query("boost") boost: String = "popularity_total"
    ): JamendoTrackResponse

    @GET("tracks/")
    suspend fun searchTracks(
        @Query("client_id") clientId: String = CLIENT_ID,
        @Query("format") format: String = "json",
        @Query("limit") limit: Int = 30,
        @Query("namesearch") query: String,
        @Query("order") order: String = "popularity_total"
    ): JamendoTrackResponse

    @GET("tracks/")
    suspend fun getTracksByTag(
        @Query("client_id") clientId: String = CLIENT_ID,
        @Query("format") format: String = "json",
        @Query("limit") limit: Int = 30,
        @Query("tags") tag: String,
        @Query("order") order: String = "popularity_total"
    ): JamendoTrackResponse

    companion object {
        const val BASE_URL = "https://api.jamendo.com/v3/"

        // Injected via buildConfigField from local.properties (jamendoClientId).
        // Never hardcode API keys in source control.
        val CLIENT_ID: String = BuildConfig.JAMENDO_CLIENT_ID
    }
}

interface ExtractorApi {
    @GET("search")
    suspend fun search(@Query("q") query: String): ExtractorSearchResponse

    @GET("stream")
    suspend fun getStream(@Query("id") videoId: String): ExtractorStreamResponse

    @GET("download-proxy")
    suspend fun downloadProxy(@Query("id") videoId: String): Response<ResponseBody>

    @GET("proxy")
    suspend fun getProxyUrl(@Query("id") videoId: String): Response<ResponseBody>

    @GET("discovery")
    suspend fun discovery(@Query("q") query: String, @Query("tag") tag: String): DiscoveryResponse

    @GET("lyrics")
    suspend fun getLyrics(@Query("track") track: String, @Query("artist") artist: String? = null): LyricsResponse

    @GET("lyrics/search")
    suspend fun searchByLyrics(@Query("q") query: String): ExtractorSearchResponse

    @GET("findsong")
    suspend fun findSong(@Query("q") query: String): FindSongResponse

    @POST("findsong/audio")
    suspend fun findSongByAudio(@Body audio: okhttp3.RequestBody): FindSongResponse

    @GET("trending")
    suspend fun getTrending(): TrendingResponse

    @GET("browse")
    suspend fun browse(@Query("tag") tag: String): BrowseResponse

    companion object {
        const val BASE_URL = "http://127.0.0.1:3847/"
    }
}

interface LastFmApi {
    @GET("lastfm/artist")
    suspend fun getArtistInfo(@Query("artist") artist: String): LastFmArtistResponse

    @GET("lastfm/similar")
    suspend fun getSimilarArtists(@Query("artist") artist: String, @Query("limit") limit: Int = 10): LastFmSimilarResponse

    @GET("lastfm/toptracks")
    suspend fun getTopTracks(@Query("artist") artist: String, @Query("limit") limit: Int = 10): LastFmTopTracksResponse

    @GET("lastfm/tagartists")
    suspend fun getTopArtistsByTag(@Query("tag") tag: String, @Query("limit") limit: Int = 20): LastFmTagArtistsResponse

    @GET("lastfm/chart")
    suspend fun getTopArtists(@Query("limit") limit: Int = 50): LastFmTagArtistsResponse

    companion object {
        const val BASE_URL = "http://127.0.0.1:3847/"
    }
}

interface MusicBrainzApi {
    @GET("mb/search")
    suspend fun search(
        @Query("q") query: String,
        @Query("type") type: String = "artist",
        @Query("limit") limit: Int = 25
    ): MusicBrainzSearchResponse

    @GET("mb/artist/{id}")
    suspend fun getArtist(@Path("id") id: String, @Query("inc") inc: String = "tags+ratings+aliases+genres"): MusicBrainzArtist

    @GET("mb/recording/{id}")
    suspend fun getRecording(@Path("id") id: String, @Query("inc") inc: String = "releases+artist-credits+isrcs"): Any

    companion object {
        const val BASE_URL = "http://127.0.0.1:3847/"
    }
}

interface MubertApi {
    @POST("mubert/generate")
    suspend fun generate(@Body request: MubertGenerateRequest): MubertGenerateResponse

    @GET("mubert/track/{id}")
    suspend fun getTrack(@Path("id") id: String): MubertTrackResponse

    companion object {
        const val BASE_URL = "http://127.0.0.1:3847/"
    }
}

interface DownloadApi {
    @POST("download")
    suspend fun triggerDownload(@Body request: DownloadRequest): DownloadResponse

    @GET("download/status/{videoId}")
    suspend fun getDownloadStatus(@Path("videoId") videoId: String): DownloadStatusResponse

    @GET("downloaded")
    suspend fun getDownloaded(): DownloadedListResponse

    @GET("downloaded/stream/{filename}")
    suspend fun streamDownloaded(@Path("filename") filename: String): Response<ResponseBody>

    @DELETE("downloaded/{filename}")
    suspend fun deleteDownloaded(@Path("filename") filename: String): Response<ResponseBody>
}

interface AppConfigApi {
    @GET("appconfig")
    suspend fun getConfig(): com.polymath.musicplayer.data.AppConfig
}
