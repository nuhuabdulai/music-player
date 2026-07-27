package com.polymath.musicplayer

import android.util.Log
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.InputStream
import java.io.OutputStream
import java.net.ServerSocket
import java.net.URL

object LocalProxy {
    private var serverSocket: ServerSocket? = null
    private var proxyThread: Thread? = null
    private val client = OkHttpClient.Builder()
        .connectTimeout(15, java.util.concurrent.TimeUnit.SECONDS)
        .readTimeout(300, java.util.concurrent.TimeUnit.SECONDS)
        .build()
    var appContext: android.content.Context? = null

    @Volatile
    var port: Int = 0
        private set

    fun start() {
        if (serverSocket != null) return
        proxyThread = Thread {
            try {
                serverSocket = ServerSocket(0)
                port = serverSocket!!.localPort
                Log.d("LocalProxy", "Started on port $port")
                while (!Thread.currentThread().isInterrupted) {
                    val socket = serverSocket?.accept() ?: break
                    Thread { handleRequest(socket) }.start()
                }
            } catch (e: Exception) {
                Log.e("LocalProxy", "Error: ${e.message}")
            }
        }.also { it.isDaemon = true; it.start() }
    }

    fun stop() {
        try { serverSocket?.close() } catch (_: Exception) {}
        serverSocket = null
        proxyThread?.interrupt()
        proxyThread = null
        port = 0
    }

    fun getProxyUrl(gdriveUrl: String): String {
        if (port == 0) start()
        val encoded = java.net.URLEncoder.encode(gdriveUrl, "UTF-8")
        return "http://127.0.0.1:$port/proxy?url=$encoded"
    }

    private fun handleRequest(socket: java.net.Socket) {
        try {
            val input = socket.getInputStream()
            val output = socket.getOutputStream()
            val requestLine = readLine(input)
            if (requestLine == null) { socket.close(); return }

            val path = requestLine.split(" ").getOrNull(1) ?: ""
            if (!path.startsWith("/proxy")) {
                sendError(output, 404, "Not found")
                socket.close()
                return
            }

            // Read all headers to find Range
            val headers = mutableMapOf<String, String>()
            var rangeHeader: String? = null
            while (true) {
                val line = readLine(input) ?: break
                if (line.isEmpty()) break
                val colonIdx = line.indexOf(':')
                if (colonIdx > 0) {
                    val key = line.substring(0, colonIdx).trim().lowercase()
                    val value = line.substring(colonIdx + 1).trim()
                    headers[key] = value
                    if (key == "range") rangeHeader = value
                }
            }

            val query = URL("http://localhost$path").query
            val targetUrl = try {
                val urlObj = URL("http://localhost$path")
                val qs = urlObj.query ?: ""
                if (qs.startsWith("url=")) java.net.URLDecoder.decode(qs.substring(4), "UTF-8") else ""
            } catch (_: Exception) { "" }
            if (targetUrl.isBlank()) {
                sendError(output, 400, "Missing url")
                socket.close()
                return
            }

            val decodedUrl = java.net.URLDecoder.decode(targetUrl, "UTF-8")
            val token = GDriveTokenManager.getCachedToken()
                ?: run { sendError(output, 401, "No Drive token"); socket.close(); return }

            val reqBuilder = Request.Builder().url(decodedUrl)
                .header("User-Agent", "DhapesMusic/1.0")
            if (decodedUrl.contains("googleapis.com")) {
                reqBuilder.header("Authorization", "Bearer $token")
            }
            if (rangeHeader != null) {
                reqBuilder.header("Range", rangeHeader)
            }

            val response = client.newCall(reqBuilder.build()).execute()
            if (response.code == 401 || response.code == 403) {
                response.close()
                val ctx = appContext
                if (ctx == null) {
                    sendError(output, 500, "No app context")
                    socket.close()
                    return
                }
                val newToken = kotlinx.coroutines.runBlocking { GDriveTokenManager.getAccessToken(ctx) }
                if (newToken != null) {
                    val retryReq = Request.Builder().url(decodedUrl)
                        .header("User-Agent", "DhapesMusic/1.0")
                        .header("Authorization", "Bearer $newToken")
                        .apply { if (rangeHeader != null) header("Range", rangeHeader) }
                        .build()
                    val retryResp = client.newCall(retryReq).execute()
                    streamResponse(retryResp, output, socket)
                    return
                }
                sendError(output, 401, "Token refresh failed")
                socket.close()
                return
            }
            streamResponse(response, output, socket)
        } catch (e: Exception) {
            Log.e("LocalProxy", "Handle error: ${e.message}")
            try { socket.close() } catch (_: Exception) {}
        }
    }

    private fun streamResponse(response: okhttp3.Response, output: java.io.OutputStream, socket: java.net.Socket) {
        if (!response.isSuccessful && response.code != 206) {
            sendError(output, response.code, "Upstream error ${response.code}")
            response.close()
            socket.close()
            return
        }
        val body = response.body ?: run {
            sendError(output, 502, "Empty body")
            response.close()
            socket.close()
            return
        }
        val contentType = response.header("Content-Type") ?: "audio/mpeg"
        val contentLength = response.header("Content-Length") ?: ""
        val contentRange = response.header("Content-Range") ?: ""
        val respCode = if (response.code == 206) 206 else 200

        val header = buildString {
            append("HTTP/1.1 $respCode OK\r\n")
            append("Content-Type: $contentType\r\n")
            if (contentLength.isNotEmpty()) append("Content-Length: $contentLength\r\n")
            if (contentRange.isNotEmpty()) append("Content-Range: $contentRange\r\n")
            append("Accept-Ranges: bytes\r\n")
            append("Connection: close\r\n")
            append("Access-Control-Allow-Origin: *\r\n")
            append("\r\n")
        }
        output.write(header.toByteArray())
        output.flush()

        body.byteStream().copyTo(output, bufferSize = 65536)
        output.flush()
        response.close()
        socket.close()
    }

    private fun readLine(input: InputStream): String? {
        val sb = StringBuilder()
        var prev = 0
        while (true) {
            val b = input.read()
            if (b == -1) return if (sb.isNotEmpty()) sb.toString() else null
            if (b == 10 && prev == 13) return sb.toString()
            if (b != 13) sb.append(b.toChar())
            prev = b
        }
    }

    private fun sendError(output: OutputStream, code: Int, message: String) {
        val escaped = message.replace("\\", "\\\\").replace("\"", "\\\"")
        val body = "{\"error\":\"$escaped\"}"
        val resp = "HTTP/1.1 $code $message\r\nContent-Type: application/json\r\nContent-Length: ${body.length}\r\n\r\n$body"
        try { output.write(resp.toByteArray()); output.flush() } catch (_: Exception) {}
    }
}
