package com.polymath.musicplayer.api

import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.Interceptor
import okhttp3.OkHttpClient
import okhttp3.logging.HttpLoggingInterceptor
import retrofit2.Retrofit
import retrofit2.converter.gson.GsonConverterFactory
import java.net.InetSocketAddress
import java.net.Socket
import java.util.concurrent.TimeUnit

object ApiClient {

    private var serverHost = "dhapes-music-server.onrender.com"
    private var serverPort = 443
    private var serverScheme = "https"
    private const val RENDER_HOST = "dhapes-music-server.onrender.com"

    private val rewriteInterceptor = Interceptor { chain ->
        val original = chain.request()
        val url = original.url

        // Google Drive direct stream — add Authorization header
        if (url.host == "www.googleapis.com" && url.encodedPath.contains("/drive/")) {
            val token = com.polymath.musicplayer.GDriveTokenManager.getCachedToken()
            var newReq = if (token != null) {
                original.newBuilder().header("Authorization", "Bearer $token").build()
            } else original
            try {
                val response = chain.proceed(newReq)
                if (!response.isSuccessful) {
                    com.polymath.musicplayer.CrashLogger.logNetwork(
                        "okhttp-gdrive", url.toString(), response.code
                    )
                }
                response
            } catch (e: Exception) {
                com.polymath.musicplayer.CrashLogger.logNetwork(
                    "okhttp-gdrive", url.toString(), error = "${e.javaClass.simpleName}: ${e.message}"
                )
                throw e
            }
        } else {
            // Normal server rewrite
            val newUrl = url.newBuilder()
                .scheme(serverScheme)
                .host(serverHost)
                .apply {
                    if (serverScheme == "http") port(serverPort)
                    else port(443)
                }
                .build()
            var newReq = original.newBuilder().url(newUrl).build()
            if (serverHost.contains("ngrok")) {
                newReq = newReq.newBuilder()
                    .header("ngrok-skip-browser-warning", "true")
                    .build()
            }
            try {
                val response = chain.proceed(newReq)
                if (!response.isSuccessful) {
                    com.polymath.musicplayer.CrashLogger.logNetwork(
                        "okhttp", newUrl.toString(), response.code
                    )
                }
                response
            } catch (e: Exception) {
                com.polymath.musicplayer.CrashLogger.logNetwork(
                    "okhttp", newUrl.toString(), error = "${e.javaClass.simpleName}: ${e.message}"
                )
                throw e
            }
        }
    }

    private val fallbackInterceptor = Interceptor { chain ->
        val request = chain.request()
        val url = request.url
        val path = url.encodedPath

        val response = try {
            chain.proceed(request)
        } catch (e: Exception) {
            null
        }

        if (response != null && response.isSuccessful) {
            response
        } else {
            response?.close()
            val isSearchOrMeta = path.contains("/search") || path.contains("/trending") ||
                    path.contains("/lastfm") || path.contains("/musicbrainz") ||
                    path.contains("/lyrics") || path.contains("/health")
            if (isSearchOrMeta && serverHost != RENDER_HOST && serverScheme == "https") {
                try {
                    val fallbackUrl = url.newBuilder()
                        .scheme("https")
                        .host(RENDER_HOST)
                        .port(443)
                        .build()
                    val newReq = request.newBuilder().url(fallbackUrl).build()
                    com.polymath.musicplayer.CrashLogger.logNetwork("okhttp-fallback", fallbackUrl.toString())
                    chain.proceed(newReq)
                } catch (_: Exception) {
                    response ?: throw java.io.IOException("All servers failed")
                }
            } else {
                response ?: throw java.io.IOException("Request failed")
            }
        }
    }

    private val okHttpClient = OkHttpClient.Builder()
        .connectTimeout(15, TimeUnit.SECONDS)
        .readTimeout(60, TimeUnit.SECONDS)
        .addInterceptor(rewriteInterceptor)
        .addInterceptor(fallbackInterceptor)
        .addInterceptor(
            HttpLoggingInterceptor().apply { level = HttpLoggingInterceptor.Level.BASIC }
        )
        .build()

    fun resolveServer(): String {
        val candidates = listOf(
            Triple("https", RENDER_HOST, 443),
            // ngrok tunnel is a fallback only — depends on one home machine
            Triple("https", "finisher-coke-oppose.ngrok-free.dev", 443),
            Triple("http", "127.0.0.1", 3847),
            Triple("http", "192.168.0.242", 3847),
            Triple("http", "192.168.0.148", 3847)
        )
        for ((scheme, host, port) in candidates) {
            try {
                val sock = Socket()
                sock.connect(InetSocketAddress(host, port), 2000)
                sock.close()
                serverScheme = scheme
                serverHost = host
                serverPort = port
                return "$scheme://$host:$port"
            } catch (_: Exception) {}
        }
        // Never strand the client on localhost — default to public cloud
        setServer(RENDER_HOST, 443, https = true)
        return getServerUrl()
    }

    fun setServer(host: String, port: Int = 3847, https: Boolean = false) {
        serverHost = host
        serverPort = if (https) 443 else port
        serverScheme = if (https) "https" else "http"
    }

    fun getServerUrl(): String {
        if (serverScheme == "https") return "https://$serverHost"
        return "$serverScheme://$serverHost:$serverPort"
    }

    private val dummyUrl = "http://localhost:3847"

    private val retrofit by lazy {
        Retrofit.Builder().baseUrl(dummyUrl)
            .client(okHttpClient).addConverterFactory(GsonConverterFactory.create())
            .build()
    }

    val itunesApi: ItunesApi by lazy {
        Retrofit.Builder().baseUrl("https://itunes.apple.com/")
            .client(OkHttpClient.Builder()
                .connectTimeout(15, TimeUnit.SECONDS)
                .readTimeout(30, TimeUnit.SECONDS)
                .build())
            .addConverterFactory(GsonConverterFactory.create())
            .build().create(ItunesApi::class.java)
    }

    val jamendoApi: JamendoApi by lazy {
        Retrofit.Builder().baseUrl(JamendoApi.BASE_URL)
            .client(OkHttpClient.Builder()
                .connectTimeout(15, TimeUnit.SECONDS)
                .readTimeout(30, TimeUnit.SECONDS)
                .build())
            .addConverterFactory(GsonConverterFactory.create())
            .build().create(JamendoApi::class.java)
    }

    val extractorApi: ExtractorApi by lazy { retrofit.create(ExtractorApi::class.java) }
    val lastFmApi: LastFmApi by lazy { retrofit.create(LastFmApi::class.java) }
    val musicBrainzApi: MusicBrainzApi by lazy { retrofit.create(MusicBrainzApi::class.java) }
    val mubertApi: MubertApi by lazy { retrofit.create(MubertApi::class.java) }
    val googleDriveApi: GoogleDriveApi by lazy { retrofit.create(GoogleDriveApi::class.java) }
    val downloadApi: DownloadApi by lazy { retrofit.create(DownloadApi::class.java) }
    val appConfigApi: AppConfigApi by lazy { retrofit.create(AppConfigApi::class.java) }
}
