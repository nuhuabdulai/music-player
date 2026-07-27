package com.polymath.musicplayer.api

import com.polymath.musicplayer.model.*
import okhttp3.RequestBody
import okhttp3.ResponseBody
import retrofit2.Response
import retrofit2.http.*

interface GoogleDriveApi {
    @GET("gdrive/status")
    suspend fun status(): GDriveStatus

    @GET("gdrive/auth")
    suspend fun getAuthUrl(): GDriveAuthUrl

    @GET("gdrive/files")
    suspend fun listFiles(
        @Query("folder") folder: String = "root",
        @Query("pageToken") pageToken: String? = null
    ): GDriveListResponse

    @GET("gdrive/folders")
    suspend fun listFolders(
        @Query("folder") folder: String = "root"
    ): GDriveFoldersResponse

    @GET("gdrive/search")
    suspend fun search(@Query("q") query: String): GDriveSearchResponse

    @GET("gdrive/stream/{id}")
    suspend fun stream(@Path("id") fileId: String): Response<ResponseBody>

    @Streaming
    @GET("gdrive/stream/{id}")
    suspend fun streamFile(@Path("id") fileId: String): Response<ResponseBody>

    companion object {
        const val BASE_URL = "http://127.0.0.1:3847/"
    }
}
