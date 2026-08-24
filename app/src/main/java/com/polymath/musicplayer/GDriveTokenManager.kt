package com.polymath.musicplayer

import android.content.Context
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL

object GDriveTokenManager {
    private const val PREFS = "gdrive_token_cache"
    private const val KEY_TOKEN = "access_token"
    private const val KEY_EXPIRES = "expires_at"
    private const val KEY_REFRESH_TOKEN = "refresh_token"
    private const val KEY_CLIENT_ID = "client_id"
    private const val KEY_CLIENT_SECRET = "client_secret"
    private const val KEY_SONGS_CACHE = "drive_songs_cache"

    private const val DEFAULT_CLIENT_ID = ""
    private const val DEFAULT_CLIENT_SECRET = ""

    private var cachedToken: String? = null
    private var expiresAt: Long = 0L

    fun init(context: Context) {
        val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        cachedToken = prefs.getString(KEY_TOKEN, null)
        expiresAt = prefs.getLong(KEY_EXPIRES, 0L)

        // Store default credentials if not already stored
        if (prefs.getString(KEY_CLIENT_ID, null) == null) {
            prefs.edit()
                .putString(KEY_CLIENT_ID, DEFAULT_CLIENT_ID)
                .putString(KEY_CLIENT_SECRET, DEFAULT_CLIENT_SECRET)
                .apply()
        }

        // Store refresh_token if not already stored
        if (prefs.getString(KEY_REFRESH_TOKEN, null) == null) {
            prefs.edit()
                .putString(KEY_REFRESH_TOKEN, "").apply()
        }

        CrashLogger.log("GDriveTokenManager", extra = "init: hasToken=${cachedToken != null}, hasRefresh=${getRefreshToken(context) != null}, expiresAt=$expiresAt")
    }

    fun getCachedToken(): String? {
        return cachedToken
    }

    suspend fun getAccessToken(context: Context): String? {
        // Return cached token if not expired (with 5min buffer)
        if (cachedToken != null && System.currentTimeMillis() < expiresAt - 300_000) {
            return cachedToken
        }

        // Try direct refresh from Google first (no server needed)
        val directToken = refreshTokenDirectly(context)
        if (directToken != null) {
            CrashLogger.log("GDriveTokenManager", extra = "Token refreshed directly from Google")
            return directToken
        }

        // Fallback: try servers (resolved LAN server first, then remote tunnels)
        return withContext(Dispatchers.IO) {
            val servers = buildList {
                runCatching { add(ServerConfig.getBaseUrl(context)) }
                add("https://finisher-coke-oppose.ngrok-free.dev")
                add("https://dhapes-music-server.onrender.com")
                add("http://127.0.0.1:3847")
                add("http://192.168.0.242:3847")
            }.distinct()
            for (baseUrl in servers) {
                try {
                    val conn = URL("$baseUrl/gdrive/token").openConnection() as HttpURLConnection
                    conn.connectTimeout = 4000
                    conn.readTimeout = 4000
                    if (baseUrl.contains("ngrok")) {
                        conn.setRequestProperty("ngrok-skip-browser-warning", "true")
                    }
                    if (conn.responseCode == 200) {
                        val body = conn.inputStream.bufferedReader().readText()
                        val json = JSONObject(body)
                        val token = json.getString("access_token")
                        val expiresIn = json.optInt("expires_in", 3600)
                        saveToken(context, token, expiresIn)
                        CrashLogger.log("GDriveTokenManager", extra = "Got token from $baseUrl")
                        return@withContext token
                    }
                } catch (_: Exception) { }
            }
            CrashLogger.log("GDriveTokenManager", extra = "All servers failed, using cached: ${cachedToken != null}")
            cachedToken
        }
    }

    private fun refreshTokenDirectly(context: Context): String? {
        val refreshToken = getRefreshToken(context) ?: return null
        val clientId = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .getString(KEY_CLIENT_ID, DEFAULT_CLIENT_ID) ?: return null
        val clientSecret = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .getString(KEY_CLIENT_SECRET, DEFAULT_CLIENT_SECRET) ?: return null

        return try {
            val conn = URL("https://oauth2.googleapis.com/token").openConnection() as HttpURLConnection
            conn.requestMethod = "POST"
            conn.doOutput = true
            conn.connectTimeout = 8000
            conn.readTimeout = 8000
            conn.setRequestProperty("Content-Type", "application/x-www-form-urlencoded")

            val body = "client_id=$clientId&client_secret=$clientSecret&refresh_token=$refreshToken&grant_type=refresh_token"
            conn.outputStream.write(body.toByteArray())

            if (conn.responseCode == 200) {
                val resp = JSONObject(conn.inputStream.bufferedReader().readText())
                val token = resp.getString("access_token")
                val expiresIn = resp.optInt("expires_in", 3600)
                saveToken(context, token, expiresIn)
                CrashLogger.log("GDriveTokenManager", extra = "Direct refresh success, expires_in=$expiresIn")
                token
            } else {
                val err = conn.errorStream?.bufferedReader()?.readText() ?: "unknown"
                CrashLogger.log("GDriveTokenManager", extra = "Direct refresh failed: ${conn.responseCode} $err")
                null
            }
        } catch (e: Exception) {
            CrashLogger.log("GDriveTokenManager", extra = "Direct refresh error: ${e.message}")
            null
        }
    }

    fun getRefreshToken(context: Context): String? {
        return context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .getString(KEY_REFRESH_TOKEN, null)
    }

    private fun saveToken(context: Context, token: String, expiresIn: Int) {
        cachedToken = token
        expiresAt = System.currentTimeMillis() + expiresIn * 1000L
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
            .putString(KEY_TOKEN, token)
            .putLong(KEY_EXPIRES, expiresAt)
            .apply()
    }

    fun getDirectUrl(fileId: String): String {
        return "https://www.googleapis.com/drive/v3/files/$fileId?alt=media"
    }

    fun cacheSongList(context: Context, songs: List<JSONObject>) {
        val arr = org.json.JSONArray()
        songs.forEach { arr.put(it) }
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
            .putString(KEY_SONGS_CACHE, arr.toString())
            .apply()
    }

    fun getCachedSongs(context: Context): List<JSONObject> {
        val str = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .getString(KEY_SONGS_CACHE, null) ?: return emptyList()
        return try {
            val arr = org.json.JSONArray(str)
            (0 until arr.length()).map { arr.getJSONObject(it) }
        } catch (_: Exception) { emptyList() }
    }

    fun invalidate() {
        cachedToken = null
        expiresAt = 0L
    }
}
