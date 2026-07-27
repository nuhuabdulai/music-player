package com.polymath.musicplayer

import android.os.Bundle
import android.widget.Button
import android.widget.EditText
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.lifecycleScope
import com.polymath.musicplayer.api.ApiClient
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.net.InetSocketAddress
import java.net.Socket

class SettingsActivity : AppCompatActivity() {

    private lateinit var currentServer: TextView
    private lateinit var serverUrlInput: EditText
    private lateinit var serverStatus: TextView
    private lateinit var connectionInfo: TextView
    private lateinit var crossfadeValue: TextView
    private lateinit var repeatValue: TextView
    private lateinit var shuffleValue: TextView
    private lateinit var autoplayValue: TextView
    private lateinit var volumeBoostValue: TextView

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_settings)

        currentServer = findViewById(R.id.currentServer)
        serverUrlInput = findViewById(R.id.serverUrlInput)
        serverStatus = findViewById(R.id.serverStatus)
        connectionInfo = findViewById(R.id.connectionInfo)
        crossfadeValue = findViewById(R.id.crossfadeValue)
        repeatValue = findViewById(R.id.repeatValue)
        shuffleValue = findViewById(R.id.shuffleValue)
        autoplayValue = findViewById(R.id.autoplayValue)
        volumeBoostValue = findViewById(R.id.volumeBoostValue)

        val toolbar = findViewById<androidx.appcompat.widget.Toolbar>(R.id.toolbar)
        toolbar?.setOnClickListener { finish() }
        toolbar?.setNavigationOnClickListener { finish() }

        val customUrl = ServerConfig.getCustomUrl(this)
        val savedTunnel = getSharedPreferences("server_config", MODE_PRIVATE)
            .getString("tunnel_url", null)
        if (customUrl != null) {
            serverUrlInput.setText(customUrl)
        } else if (savedTunnel != null) {
            serverUrlInput.setText(savedTunnel)
        }
        currentServer.text = "Current: ${ApiClient.getServerUrl()}"

        val useTunnelBtn = findViewById<Button>(R.id.useTunnelBtn)
        if (savedTunnel != null) {
            useTunnelBtn.visibility = android.view.View.VISIBLE
            useTunnelBtn.setOnClickListener {
                testAndSave(savedTunnel)
            }
        }

        val viewLogBtn = findViewById<Button>(R.id.viewLogBtn)
        val clearLogBtn = findViewById<Button>(R.id.clearLogBtn)
        val logScrollView = findViewById<android.widget.ScrollView>(R.id.logScrollView)
        val logText = findViewById<TextView>(R.id.logText)
        val logStatus = findViewById<TextView>(R.id.logStatus)

        viewLogBtn.setOnClickListener {
            val logs = CrashLogger.getLogs()
            logText.text = logs
            logScrollView.visibility = android.view.View.VISIBLE
            logStatus.text = "Log loaded (${logs.length} chars)"
        }

        clearLogBtn.setOnClickListener {
            CrashLogger.clearLogs()
            logText.text = ""
            logScrollView.visibility = android.view.View.GONE
            logStatus.text = "Log cleared"
        }

        connectionInfo.text = """
            |Auto-detect tries in order:
            |1. Custom URL (if set)
            |2. ADB reverse (127.0.0.1:3847) — when USB connected
            |3. Local WiFi (192.168.0.148:3847)
            |4. Cloudflare Tunnel (saved URL)
            |
            |Tunnel URL is auto-discovered and saved
            |when you connect locally. The app will use
            |it automatically when no local connection
            |is available.
        """.trimMargin()

        setupPlaybackControls()

        findViewById<Button>(R.id.saveBtn).setOnClickListener {
            val url = serverUrlInput.text.toString().trim()
            if (url.isEmpty()) {
                Toast.makeText(this, "Enter a URL or tap Use Auto-Detect", Toast.LENGTH_SHORT).show()
                return@setOnClickListener
            }
            val normalized = if (!url.startsWith("http")) "https://$url" else url
            testAndSave(normalized)
        }

        findViewById<Button>(R.id.clearBtn).setOnClickListener {
            ServerConfig.setCustomUrl(this, null)
            ApiClient.resolveServer()
            currentServer.text = "Current: ${ApiClient.getServerUrl()} (auto)"
            serverStatus.text = "Switched to auto-detect"
            serverStatus.setTextColor(0xFF10B981.toInt())
            Toast.makeText(this, "Using auto-detect", Toast.LENGTH_SHORT).show()
        }

    }

    private fun setupPlaybackControls() {
        val crossfadeSlider = findViewById<android.widget.SeekBar>(R.id.crossfadeSlider)

        val cfSeconds = PlayerState.crossfadeMs / 1000
        crossfadeSlider.progress = cfSeconds
        crossfadeValue.text = if (cfSeconds == 0) "Off" else "${cfSeconds}s"

        crossfadeSlider.setOnSeekBarChangeListener(object : android.widget.SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(sb: android.widget.SeekBar, progress: Int, fromUser: Boolean) {
                if (!fromUser) return
                PlayerState.setCrossfade(progress * 1000)
                crossfadeValue.text = if (progress == 0) "Off" else "${progress}s"
            }
            override fun onStartTrackingTouch(sb: android.widget.SeekBar) {}
            override fun onStopTrackingTouch(sb: android.widget.SeekBar) {}
        })

        updateRepeatDisplay()
        updateShuffleDisplay()
        updateAutoplayDisplay()
        updateVolumeBoostDisplay()

        repeatValue.setOnClickListener {
            PlayerState.toggleRepeat()
            updateRepeatDisplay()
        }

        shuffleValue.setOnClickListener {
            PlayerState.toggleShuffle()
            updateShuffleDisplay()
        }

        autoplayValue.setOnClickListener {
            PlayerState.toggleAutoplay()
            updateAutoplayDisplay()
        }

        volumeBoostValue.setOnClickListener {
            PlayerState.toggleVolumeBoost()
            updateVolumeBoostDisplay()
        }
    }

    private fun updateRepeatDisplay() {
        repeatValue.text = when (PlayerState.repeatMode) {
            PlayerState.RepeatMode.OFF -> "Off"
            PlayerState.RepeatMode.ALL -> "All"
            PlayerState.RepeatMode.ONE -> "One"
        }
        repeatValue.setTextColor(0xFF10B981.toInt())
    }

    private fun updateShuffleDisplay() {
        shuffleValue.text = if (PlayerState.isShuffleOn) "On" else "Off"
        shuffleValue.setTextColor(0xFF10B981.toInt())
    }

    private fun updateAutoplayDisplay() {
        autoplayValue.text = if (PlayerState.isAutoplayEnabled) "On" else "Off"
        autoplayValue.setTextColor(0xFF10B981.toInt())
    }

    private fun updateVolumeBoostDisplay() {
        volumeBoostValue.text = if (PlayerState.volumeBoost) "On" else "Off"
        volumeBoostValue.setTextColor(0xFF10B981.toInt())
    }

    private fun testAndSave(url: String) {
        serverStatus.text = "Testing connection..."
        serverStatus.setTextColor(0xFFAAAAAA.toInt())

        lifecycleScope.launch {
            val (host, port, ok) = withContext(Dispatchers.IO) {
                try {
                    val cleanUrl = url.removeSuffix("/")
                    val uri = java.net.URI(cleanUrl)
                    val host = uri.host ?: url.removePrefix("https://").removePrefix("http://").split(":")[0]
                    val port = if (uri.port > 0) uri.port else if (cleanUrl.startsWith("https")) 443 else 80
                    val sock = Socket()
                    sock.connect(InetSocketAddress(host, port), 5000)
                    sock.close()
                    Triple(host, port, true)
                } catch (e: Exception) {
                    Triple("", 0, false)
                }
            }

            if (ok) {
                ServerConfig.setCustomUrl(this@SettingsActivity, url)
                ApiClient.setServer(host, port, url.startsWith("https"))
                currentServer.text = "Current: $url"
                serverStatus.text = "Connected!"
                serverStatus.setTextColor(0xFF10B981.toInt())
                Toast.makeText(this@SettingsActivity, "Server saved: $url", Toast.LENGTH_SHORT).show()
            } else {
                serverStatus.text = "Cannot reach $url"
                serverStatus.setTextColor(0xFFEF4444.toInt())
                Toast.makeText(this@SettingsActivity, "Connection failed", Toast.LENGTH_SHORT).show()
            }
        }
    }
}
