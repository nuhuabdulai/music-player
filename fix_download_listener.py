#!/usr/bin/env python3
"""Add download completion listener to NowPlayingActivity"""

filepath = "/home/polymath/music-player/app/src/main/java/com/polymath/musicplayer/NowPlayingActivity.kt"
with open(filepath, 'r') as f:
    kt = f.read()

# Add download listener field after existing downloadBtn field
old_field = "    private lateinit var downloadBtn: ImageButton"
new_field = """    private lateinit var downloadBtn: ImageButton
    private val downloadListener = object : OfflineDownloadManager.DownloadListener {
        override fun onDownloadComplete(videoId: String) {
            runOnUiThread { updateDownloadIcon() }
        }
        override fun onDownloadFailed(videoId: String, error: String) {
            runOnUiThread {
                Toast.makeText(this@NowPlayingActivity, "Download failed: $error", Toast.LENGTH_SHORT).show()
                updateDownloadIcon()
            }
        }
    }"""
kt = kt.replace(old_field, new_field)

# Register listener in onCreate - find the downloadBtn setup
old_oncreate = """        downloadBtn = findViewById(R.id.npDownload)
        downloadBtn.setOnClickListener { downloadCurrentSong() }"""
new_oncreate = """        downloadBtn = findViewById(R.id.npDownload)
        downloadBtn.setOnClickListener { downloadCurrentSong() }
        OfflineDownloadManager.addDownloadListener(downloadListener)"""
kt = kt.replace(old_oncreate, new_oncreate)

# Unregister in onDestroy
old_destroy = """    override fun onDestroy() {"""
new_destroy = """    override fun onDestroy() {
        OfflineDownloadManager.removeDownloadListener(downloadListener)"""
kt = kt.replace(old_destroy, new_destroy)

# Add Toast import if missing
if "import android.widget.Toast" not in kt:
    kt = kt.replace("import android.content.res.ColorStateList", "import android.content.res.ColorStateList\nimport android.widget.Toast")

with open(filepath, 'w') as f:
    f.write(kt)
print("Added download listener to NowPlayingActivity")
