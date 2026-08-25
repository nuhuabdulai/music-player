package com.polymath.musicplayer

import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import kotlinx.coroutines.*
import java.net.HttpURLConnection
import java.net.URL

object ServerConfig {
    private var resolvedUrl: String? = null
    private const val PREFS_NAME = "server_config"
    private const val KEY_CUSTOM_URL = "custom_server_url"
    private const val KEY_LAN_IPS = "server_lan_ips"

    // Primary public host: stable cloud deployment on a real domain.
    private val RENDER_URL = "https://dhapes-music-server.onrender.com"

    // Secondary fallback only: self-hosted ngrok tunnel depends on one home
    // machine staying online — too fragile to be the primary production backend.
    private val NGROK_FALLBACK_URL = "https://finisher-coke-oppose.ngrok-free.dev"

    // Fallback LAN hosts probed when no override is configured. Extendable via
    // the server_lan_ips preference (comma-separated) — useful after a router
    // re-assigns the server's address.
    private val defaultLocalCandidates = listOf(
        "127.0.0.1",
        "192.168.0.242",
        "192.168.0.148"
    )

    private fun localCandidates(context: Context): List<String> {
        val configured = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .getString(KEY_LAN_IPS, null)
            ?.split(',')
            ?.mapNotNull { it.trim().takeIf(String::isNotEmpty) }
            .orEmpty()
        if (configured.isEmpty()) return defaultLocalCandidates
        // 127.0.0.1 stays first so `adb reverse tcp:3847 tcp:3847` keeps working over USB
        return (listOf("127.0.0.1") + configured.filter { it != "127.0.0.1" }).distinct()
    }

    private var networkCallback: ConnectivityManager.NetworkCallback? = null

    fun registerNetworkCallback(context: Context) {
        try {
            val cm = context.getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
            val request = NetworkRequest.Builder().build()
            networkCallback = object : ConnectivityManager.NetworkCallback() {
                override fun onAvailable(network: Network) {
                    CrashLogger.log("ServerConfig", extra = "Network available, re-resolving...")
                    resolvedUrl = null
                }
                override fun onLost(network: Network) {
                    CrashLogger.log("ServerConfig", extra = "Network lost")
                }
            }
            cm.registerNetworkCallback(request, networkCallback!!)
        } catch (e: Exception) {
            CrashLogger.log("ServerConfig", extra = "Failed to register network callback: ${e.message}")
        }
    }

    fun getCustomUrl(context: Context): String? {
        val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        val url = prefs.getString(KEY_CUSTOM_URL, null)
        return if (url.isNullOrBlank()) null else url.trimEnd('/')
    }

    fun setCustomUrl(context: Context, url: String?) {
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .edit().putString(KEY_CUSTOM_URL, url).apply()
        resolvedUrl = null
    }

    suspend fun getBaseUrl(context: Context): String {
        resolvedUrl?.let { return it }

        CrashLogger.log("ServerConfig", extra = "Starting server resolution...")

        // 1. Try local candidates first (fastest when on same network as server)
        val candidates = localCandidates(context)
        CrashLogger.log("ServerConfig", extra = "Trying local candidates: $candidates")
        val localDeferred = candidates.map { host ->
            CoroutineScope(Dispatchers.IO).async {
                val url = "http://$host:3847"
                try {
                    if (isServerAlive(url)) {
                        CrashLogger.log("ServerConfig", extra = "Local alive: $host")
                        url
                    } else {
                        CrashLogger.log("ServerConfig", extra = "Local dead: $host")
                        null
                    }
                } catch (e: Exception) {
                    CrashLogger.log("ServerConfig", extra = "Local failed: $host - ${e.message}")
                    null
                }
            }
        }

        for (d in localDeferred) {
            val result = d.await()
            if (result != null) {
                resolvedUrl = result
                CrashLogger.log("ServerConfig", extra = "Using local: $result")
                return result
            }
        }

        // 2. Try custom URL
        getCustomUrl(context)?.let { custom ->
            CrashLogger.log("ServerConfig", extra = "Trying custom URL: $custom")
            if (isServerAlive(custom)) {
                resolvedUrl = custom
                CrashLogger.log("ServerConfig", extra = "Custom URL alive: $custom")
                return custom
            }
            CrashLogger.log("ServerConfig", extra = "Custom URL dead: $custom")
        }

        // 3. Try Render first (stable cloud host; streaming may fail on cloud IPs)
        CrashLogger.log("ServerConfig", extra = "Trying Render: $RENDER_URL")
        if (isServerAlive(RENDER_URL)) {
            resolvedUrl = RENDER_URL
            CrashLogger.log("ServerConfig", extra = "Render alive: $RENDER_URL")
            return RENDER_URL
        }
        CrashLogger.log("ServerConfig", extra = "Render dead")

        // 4. Fall back to the ngrok tunnel (works from anywhere, but only while
        //    the home machine and tunnel are up — not a primary dependency)
        CrashLogger.log("ServerConfig", extra = "Trying ngrok fallback: $NGROK_FALLBACK_URL")
        if (isServerAlive(NGROK_FALLBACK_URL)) {
            resolvedUrl = NGROK_FALLBACK_URL
            CrashLogger.log("ServerConfig", extra = "ngrok fallback alive: $NGROK_FALLBACK_URL")
            return NGROK_FALLBACK_URL
        }
        CrashLogger.log("ServerConfig", extra = "ngrok fallback dead")

        // 5. Last resort: never fall back to localhost on a phone (only reachable via USB ADB reverse).
        // Return the public cloud URL but DO NOT cache it, so the next call re-runs full resolution.
        CrashLogger.log("ServerConfig", extra = "All candidates failed, using uncached public fallback")
        resolvedUrl = null
        return RENDER_URL
    }

    private fun isServerAlive(url: String): Boolean {
        return try {
            val conn = URL(url).openConnection() as HttpURLConnection
            conn.connectTimeout = 3000
            conn.readTimeout = 3000
            conn.requestMethod = "HEAD"
            conn.instanceFollowRedirects = false
            if (url.contains("ngrok")) {
                conn.setRequestProperty("ngrok-skip-browser-warning", "true")
            }
            val code = try { conn.responseCode } catch (_: Exception) { -1 }
            conn.disconnect()
            // 2xx/3xx only — a 404/502 from a captive portal or cold cloud
            // instance must not be mistaken for our server
            code in 200..399
        } catch (_: Exception) { false }
    }

    fun invalidate() { resolvedUrl = null }

    /**
     * Every host that can serve /appversion + /apk/latest, in preference order
     * (LAN fastest, cloud fallbacks last). Used by AppUpdater so a release is
     * downloadable even when this device can't reach the home network.
     */
    fun updateCandidates(context: Context): List<String> =
        localCandidates(context).map { "http://$it:3847" } + listOf(RENDER_URL, NGROK_FALLBACK_URL)

    fun baseUrl(): String = resolvedUrl ?: RENDER_URL

    /**
     * Base URL for the AI endpoints (/ai/music-ask, /ai/recommend). The
     * deployed Render image predates those routes and answers 404, so when
     * general resolution lands on Render, AI traffic diverts to the home
     * tunnel which serves them.
     */
    suspend fun aiBaseUrl(context: Context): String {
        val base = getBaseUrl(context)
        return if (base.contains("onrender.com")) NGROK_FALLBACK_URL else base
    }
}
