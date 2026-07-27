package com.polymath.musicplayer

import android.content.Context
import java.io.File
import java.io.PrintWriter
import java.io.StringWriter
import java.text.SimpleDateFormat
import java.util.*

object CrashLogger {
    private var logFile: File? = null
    private val dateFormat = SimpleDateFormat("yyyy-MM-dd HH:mm:ss.SSS", Locale.US)

    fun init(context: Context) {
        logFile = File(context.filesDir, "app_error_log.txt")
        Thread.setDefaultUncaughtExceptionHandler { thread, throwable ->
            try {
                log("CRASH [${thread.name}]", throwable)
            } catch (_: Exception) {}
            System.exit(1)
        }
        log("APP_START", null, "Package: ${context.packageName}, PID: ${android.os.Process.myPid()}")
    }

    fun log(tag: String, throwable: Throwable? = null, extra: String? = null) {
        try {
            val sb = StringBuilder()
            sb.appendLine("========== [${dateFormat.format(Date())}] $tag ==========")
            if (extra != null) sb.appendLine("EXTRA: $extra")
            if (throwable != null) {
                val sw = StringWriter()
                throwable.printStackTrace(PrintWriter(sw))
                sb.appendLine("EXCEPTION: ${throwable.javaClass.simpleName}: ${throwable.message}")
                sb.appendLine("STACKTRACE: $sw")
            }
            sb.appendLine("")

            logFile?.appendText(sb.toString())
        } catch (_: Exception) {}
    }

    fun logNetwork(label: String, url: String, code: Int = -1, error: String? = null) {
        val extra = buildString {
            append("URL: $url")
            if (code >= 0) append(" | CODE: $code")
            if (error != null) append(" | ERROR: $error")
        }
        log("NET[$label]", extra = extra)
    }

    fun logPlayer(label: String, url: String? = null, error: String? = null) {
        val extra = buildString {
            if (url != null) append("URL: $url")
            if (error != null) append(" | ERROR: $error")
        }
        log("PLAYER[$label]", extra = extra)
    }

    fun getLogFile(): File? = logFile

    fun getLogs(maxBytes: Int = 50000): String {
        try {
            val file = logFile ?: return "No log file"
            if (!file.exists()) return "Log file empty"
            val text = file.readText()
            return if (text.length > maxBytes) text.takeLast(maxBytes) else text
        } catch (_: Exception) { return "Error reading log" }
    }

    fun clearLogs() {
        try { logFile?.delete() } catch (_: Exception) {}
    }
}
