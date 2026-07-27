#!/usr/bin/env python3
"""Fix download: write directly to .mp3, clean stale .tmp files, fix rename issue"""

filepath = "/home/polymath/music-player/app/src/main/java/com/polymath/musicplayer/DownloadManager.kt"
with open(filepath, 'r') as f:
    kt = f.read()

# Fix 1: Write directly to .mp3 instead of .tmp -> .mp3 rename
# Replace the downloadFile method's file handling
old_file = """            val tmpFile = File(getDownloadDir(context), "$videoId.tmp")
            val outputFile = File(getDownloadDir(context), "$videoId.mp3")

            response.body?.byteStream()?.use { input ->
                FileOutputStream(tmpFile).use { output ->
                    val buffer = ByteArray(16384)
                    var bytesRead: Int
                    var totalRead = 0L

                    while (input.read(buffer).also { bytesRead = it } != -1) {
                        output.write(buffer, 0, bytesRead)
                        totalRead += bytesRead
                        if (contentLength > 0) {
                            state?.progress = 15 + ((totalRead * 80) / contentLength).toInt().coerceIn(0, 80)
                        } else {
                            // Indeterminate progress
                            state?.progress = (50 + (totalRead / 1048576).toInt().coerceAtMost(40))
                        }
                    }
                }
            }

            // Rename temp to final
            if (tmpFile.exists() && tmpFile.length() > 10000) {
                outputFile.delete()
                tmpFile.renameTo(outputFile)
                CrashLogger.log("DownloadManager", extra = "File saved: ${outputFile.absolutePath} (${outputFile.length()} bytes)")
            } else {
                tmpFile.delete()
                throw Exception("Downloaded file too small or missing")
            }"""

new_file = """            val outputFile = File(getDownloadDir(context), "$videoId.mp3")
            // Delete any stale files
            File(getDownloadDir(context), "$videoId.tmp").delete()
            outputFile.delete()

            response.body?.byteStream()?.use { input ->
                FileOutputStream(outputFile).use { output ->
                    val buffer = ByteArray(16384)
                    var bytesRead: Int
                    var totalRead = 0L

                    while (input.read(buffer).also { bytesRead = it } != -1) {
                        output.write(buffer, 0, bytesRead)
                        totalRead += bytesRead
                        if (contentLength > 0) {
                            state?.progress = 15 + ((totalRead * 80) / contentLength).toInt().coerceIn(0, 80)
                        } else {
                            state?.progress = (50 + (totalRead / 1048576).toInt().coerceAtMost(40))
                        }
                    }
                }
            }

            if (outputFile.exists() && outputFile.length() > 10000) {
                CrashLogger.log("DownloadManager", extra = "File saved: ${outputFile.absolutePath} (${outputFile.length()} bytes)")
            } else {
                outputFile.delete()
                throw Exception("Downloaded file too small or missing")
            }"""

kt = kt.replace(old_file, new_file)

with open(filepath, 'w') as f:
    f.write(kt)
print("Fixed download to write directly to .mp3")
