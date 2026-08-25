package com.polymath.musicplayer

import android.app.Activity
import android.app.AlertDialog
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.Settings
import android.widget.Toast
import androidx.core.content.FileProvider
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.File
import java.net.HttpURLConnection
import java.net.URL

/**
 * Silent in-app updater for sideloaded distribution.
 *
 * Flow: on app launch, quietly asks the server (/appversion) whether a newer
 * build exists. If so, downloads the APK to app-external storage in the
 * background, then shows a one-tap "Install update" dialog. No settings UI,
 * no notifications — completely hidden from day-to-day use.
 */
object AppUpdater {

    private const val PREFS = "app_updater"
    private const val KEY_LAST_CHECK = "last_check_ms"
    private const val KEY_PENDING_PATH = "pending_apk_path"
    private const val KEY_PENDING_CODE = "pending_apk_code"
    private const val CHECK_INTERVAL_MS = 5 * 60 * 1000L // 5 minutes — every app restart re-checks

    private fun currentVersionCode(context: Context): Int = try {
        val info = context.packageManager.getPackageInfo(context.packageName, 0)
        if (android.os.Build.VERSION.SDK_INT >= 28) info.longVersionCode.toInt() else info.versionCode
    } catch (_: Exception) { 0 }

    /** SHA-256 of this install's signing certificate (hex, no colons). */
    fun ownSignatureSha256(context: Context): String? = try {
        val infos = if (android.os.Build.VERSION.SDK_INT >= 28)
            context.packageManager.getPackageInfo(context.packageName,
                android.content.pm.PackageManager.GET_SIGNING_CERTIFICATES)
        else @Suppress("DEPRECATION")
            context.packageManager.getPackageInfo(context.packageName,
                android.content.pm.PackageManager.GET_SIGNATURES)
        val sigs = if (android.os.Build.VERSION.SDK_INT >= 28)
            infos.signingInfo?.apkContentsSigners else infos.signatures
        val cert = sigs?.firstOrNull()
        if (cert == null) null else {
            val md = java.security.MessageDigest.getInstance("SHA-256")
            md.digest(cert.toByteArray()).joinToString("") { "%02x".format(it) }
        }
    } catch (_: Exception) { null }

    /** Call once from the launcher activity's onCreate(). */
    fun maybeCheckForUpdate(activity: Activity) {
        val prefs = activity.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

        // A previously downloaded APK is waiting — offer install right away.
        val pending = pendingApk(activity)
        if (pending != null) {
            promptInstall(activity, pending.first, pending.second)
            return
        }

        val now = System.currentTimeMillis()
        if (now - prefs.getLong(KEY_LAST_CHECK, 0L) < CHECK_INTERVAL_MS) return

        checkNow(activity)
    }

    /**
     * Hidden manual trigger (e.g. Settings header tapped 5x): ignores the
     * throttle entirely and checks right now, with visible feedback.
     */
    fun forceCheck(activity: Activity) {
        val pending = pendingApk(activity)
        if (pending != null) {
            promptInstall(activity, pending.first, pending.second)
            return
        }
        checkNow(activity, manual = true)
    }

    private data class VersionInfo(
        val code: Int,
        val name: String,
        val changelog: String,
        val force: Boolean,
        val sigSha256: String? = null
    )

    /**
     * Ask one host for its update manifest. Returns null unless it responds
     * HTTP 200 with parseable JSON — never trust a bare TCP/HTTP response.
     */
    private fun fetchVersionInfo(base: String): VersionInfo? = try {
        val cloud = base.contains("onrender.com")
        val conn = URL("$base/appversion").openConnection() as HttpURLConnection
        // Render free tier cold-starts in tens of seconds — give it room
        conn.connectTimeout = if (cloud) 15000 else 5000
        conn.readTimeout = if (cloud) 60000 else 8000
        conn.setRequestProperty("ngrok-skip-browser-warning", "true")
        val code = conn.responseCode
        if (code != 200) {
            conn.disconnect(); null
        } else {
            val info = JSONObject(conn.inputStream.bufferedReader().readText())
            conn.disconnect()
            VersionInfo(
                info.optInt("versionCode", 0),
                info.optString("versionName", ""),
                info.optString("changelog", ""),
                info.optBoolean("force", false),
                info.optString("sigSha256", "").ifBlank { null }
            )
        }
    } catch (_: Exception) { null }

    /**
     * Walk every possible update source (user-set URL first, then LAN hosts,
     * then ngrok tunnel, then the always-on Render fallback) until one serves
     * a valid manifest. The app works for anyone it's been shared with — no
     * dependency on being near the original phone or network.
     */
    private suspend fun resolveUpdateSource(context: Context): Pair<String, VersionInfo>? {
        val sources = mutableListOf<String>()
        ServerConfig.getCustomUrl(context)?.let { sources.add(it) }
        sources.addAll(ServerConfig.updateCandidates(context))
        for (base in sources.distinct()) {
            val info = withContext(Dispatchers.IO) { fetchVersionInfo(base.removeSuffix("/")) } ?: continue
            return base.removeSuffix("/") to info
        }
        return null
    }

    private fun checkNow(activity: Activity, manual: Boolean = false) {
        val prefs = activity.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val now = System.currentTimeMillis()
        AppScope.scope.launch {
            try {
                val found = resolveUpdateSource(activity)
                if (found == null) {
                    CrashLogger.log("AppUpdater", extra = "No update server reachable")
                    // drop any stale cached resolution so the next attempt starts fresh
                    ServerConfig.invalidate()
                    if (manual) toast(activity, "Couldn't reach any update server")
                    return@launch
                }
                val (base, info) = found

                if (info.code <= currentVersionCode(activity)) {
                    prefs.edit().putLong(KEY_LAST_CHECK, now).apply()
                    if (manual) toast(activity, "You're on the latest version${if (info.name.isNotBlank()) " (v${info.name})" else ""}")
                    return@launch
                }

                // Signature gate: if this copy was signed by an old/foreign key,
                // an in-place update would fail with "App not installed". Guide
                // the user through a clean reinstall instead.
                val expected = info.sigSha256?.lowercase()
                val own = ownSignatureSha256(activity)?.lowercase()
                if (!expected.isNullOrBlank() && !own.isNullOrBlank() && own != expected) {
                    CrashLogger.log("AppUpdater", extra = "Signature mismatch — reinstall required")
                    activity.runOnUiThread {
                        AlertDialog.Builder(activity, android.R.style.Theme_DeviceDefault_Dialog_Alert)
                            .setTitle("Reinstall required")
                            .setMessage(
                                "This copy of Dhopes Music is from an old release and can't be " +
                                "updated directly.\n\n1. Uninstall Dhopes Music.\n" +
                                "2. Reinstall using the official download link you were given.\n\n" +
                                "Your favorites and playlists come back after signing in once more.")
                            .setPositiveButton("Copy official link") { _, _ ->
                                val cm = activity.getSystemService(Context.CLIPBOARD_SERVICE)
                                        as android.content.ClipboardManager
                                cm.setPrimaryClip(android.content.ClipData.newPlainText("link",
                                    ServerConfig.baseUrl() + "/download-apk"))
                                Toast.makeText(activity, "Official link copied — open it in your browser",
                                    Toast.LENGTH_LONG).show()
                            }
                            .setNegativeButton("Later", null)
                            .show()
                    }
                    return@launch
                }

                CrashLogger.log("AppUpdater", extra = "Update available via $base: v${info.code} (${info.name}), current v${currentVersionCode(activity)}")

                val apkFile = downloadApk(activity, base, info.code)
                if (apkFile == null) {
                    if (manual) toast(activity, "Download failed — will retry automatically")
                    return@launch
                }

                prefs.edit()
                    .putLong(KEY_LAST_CHECK, now)
                    .putString(KEY_PENDING_PATH, apkFile.absolutePath)
                    .putInt(KEY_PENDING_CODE, info.code)
                    .apply()

                activity.runOnUiThread { promptInstall(activity, apkFile, info.name.ifEmpty { "v${info.code}" }, info.changelog, info.force) }
            } catch (e: Exception) {
                CrashLogger.log("AppUpdater", extra = "Check failed: ${e.message}")
                if (manual) toast(activity, "Update check failed")
            }
        }
    }

    private fun toast(activity: Activity, msg: String) {
        activity.runOnUiThread { Toast.makeText(activity, msg, Toast.LENGTH_SHORT).show() }
    }

    private suspend fun downloadApk(context: Context, base: String, versionCode: Int): File? =
        withContext(Dispatchers.IO) {
            try {
                val dir = context.getExternalFilesDir("apks") ?: return@withContext null

                // Remove stale downloads before fetching the new one
                dir.listFiles()?.forEach { it.delete() }

                val outFile = File(dir, "update-$versionCode.apk")
                val conn = URL("$base/apk/latest").openConnection() as HttpURLConnection
                conn.connectTimeout = 8000
                // full APK over LAN/tunnel/cloud — generous read window
                conn.readTimeout = if (base.contains("onrender.com")) 180000 else 60000
                conn.setRequestProperty("ngrok-skip-browser-warning", "true")
                if (conn.responseCode != 200) { conn.disconnect(); return@withContext null }

                conn.inputStream.use { input ->
                    outFile.outputStream().use { output ->
                        input.copyTo(output, bufferSize = 64 * 1024)
                    }
                }
                conn.disconnect()

                if (outFile.length() < 1024 * 1024) { // sanity: real APK is multi-MB
                    outFile.delete()
                    return@withContext null
                }
                CrashLogger.log("AppUpdater", extra = "Downloaded ${(outFile.length() / 1024 / 1024)}MB to ${outFile.name}")
                outFile
            } catch (e: Exception) {
                CrashLogger.log("AppUpdater", extra = "Download failed: ${e.message}")
                null
            }
        }

    private fun pendingApk(activity: Activity): Pair<File, String>? {
        val prefs = activity.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val path = prefs.getString(KEY_PENDING_PATH, null) ?: return null
        val code = prefs.getInt(KEY_PENDING_CODE, 0)
        if (code <= currentVersionCode(activity) || code == 0) return null
        val f = File(path)
        if (!f.exists()) return null
        return f to "v$code"
    }

    private fun promptInstall(
        activity: Activity,
        apk: File,
        versionLabel: String,
        changelog: String = "",
        force: Boolean = false
    ) {
        // Android requires the user to allow installs from this app once.
        if (!activity.packageManager.canRequestPackageInstalls()) {
            AlertDialog.Builder(activity, android.R.style.Theme_DeviceDefault_Dialog_Alert)
                .setTitle("Enable updates")
                .setMessage("Allow Dhopes Music to install apps once, so it can update itself.")
                .setPositiveButton("Settings") { _, _ ->
                    activity.startActivity(
                        Intent(
                            Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
                            Uri.parse("package:${activity.packageName}")
                        )
                    )
                }
                .setNegativeButton("Later", null)
                .show()
            return
        }

        val dialog = AlertDialog.Builder(activity, android.R.style.Theme_DeviceDefault_Dialog_Alert)
            .setTitle("Update available")
            .setMessage(
                buildString {
                    append("Dhopes Music $versionLabel is ready to install.")
                    if (changelog.isNotBlank()) append("\n\n").append(changelog)
                }
            )
            .setPositiveButton("Install") { _, _ -> launchInstaller(activity, apk) }
            .setCancelable(!force)

        if (force) dialog.setNegativeButton("Exit") { _, _ -> activity.finish() } else dialog.setNegativeButton("Later", null)
        dialog.show()
    }

    private fun launchInstaller(activity: Activity, apk: File) {
        try {
            val uri: Uri = FileProvider.getUriForFile(activity, "${activity.packageName}.fileprovider", apk)
            val intent = Intent(Intent.ACTION_INSTALL_PACKAGE).apply {
                setDataAndType(uri, "application/vnd.android.package-archive")
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }
            activity.startActivity(intent)
            activity.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                .edit().remove(KEY_PENDING_PATH).remove(KEY_PENDING_CODE).apply()
        } catch (e: Exception) {
            CrashLogger.log("AppUpdater", extra = "Install failed: ${e.message}")
        }
    }
}
