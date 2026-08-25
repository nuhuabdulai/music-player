package com.polymath.musicplayer

import android.os.Bundle
import android.view.View
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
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
        setupUpdateEasterEgg(toolbar)
        setupServerSectionToggle()

        val customUrl = ServerConfig.getCustomUrl(this)
        val savedTunnel = getSharedPreferences("server_config", MODE_PRIVATE)
            .getString("tunnel_url", null)
        if (customUrl != null) {
            serverUrlInput.setText(customUrl)
        } else if (savedTunnel != null) {
            serverUrlInput.setText(savedTunnel)
        }
        currentServer.text = runCatching { "Current: ${ServerConfig.baseUrl()}" }.getOrDefault("Current: (resolving…)")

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
        setupEqualizerEntry()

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

    private var eggTaps = 0
    private var firstEggTapAt = 0L

    /**
     * Hidden manual update check: tap the "Settings" title 5x within 2.5s.
     * The rest of the header still acts as back.
     */
    private fun setupUpdateEasterEgg(toolbar: androidx.appcompat.widget.Toolbar?) {
        toolbar ?: return
        val title = findToolbarTitle(toolbar) ?: return
        title.setOnClickListener {
            val now = System.currentTimeMillis()
            if (now - firstEggTapAt > 2500L) { eggTaps = 0; firstEggTapAt = now }
            if (++eggTaps >= 5) {
                eggTaps = 0
                Toast.makeText(this, "Checking for updates…", Toast.LENGTH_SHORT).show()
                AppUpdater.forceCheck(this)
            }
        }
    }

    private fun findToolbarTitle(toolbar: android.view.ViewGroup): TextView? {
        for (i in 0 until toolbar.childCount) {
            val child = toolbar.getChildAt(i)
            if (child is TextView && !child.text.isNullOrBlank()) return child
        }
        return null
    }

    private var serverTaps = 0
    private var firstServerTapAt = 0L

    /**
     * The server-connection UI is hidden from regular users (auto-detect just
     * works). Tap the PLAYBACK header 5x to reveal it for manual config.
     */
    private fun setupEqualizerEntry() {
        val entry = findViewById<TextView>(R.id.eqStatus) ?: return
        fun refresh() {
            val s = EqManager.load(this)
            entry.text = if (s.enabled) "ON — tap to adjust" else "Off — tap to enable"
            entry.setTextColor(if (s.enabled) 0xFF10B981.toInt() else 0xFFB3B3B3.toInt())
        }
        refresh()
        entry.setOnClickListener { showEqDialog { refresh() } }
    }

    private fun showEqDialog(onDone: () -> Unit) {
        val ctx = this
        val state = EqManager.load(ctx)
        try {
            val probe = android.media.audiofx.Equalizer(0, 0)
            val bandCount = probe.numberOfBands.toInt()
            val bandRange = probe.bandLevelRange
            val presets = Array(probe.numberOfPresets.toInt()) { probe.getPresetName(it.toShort()) }

            val layout = LinearLayout(ctx).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(48, 32, 48, 8)
            }
            var enabled = state.enabled
            var presetIdx = state.presetIndex
            val levels = if (state.bandLevels.size == bandCount) state.bandLevels.copyOf()
                else ShortArray(bandCount)
            var bassStrength = state.bassStrength

            val toggle = android.widget.Switch(ctx).apply { text = "Enable"; isChecked = enabled }
            layout.addView(toggle)

            val spinner = android.widget.Spinner(ctx).apply {
                adapter = android.widget.ArrayAdapter(
                    ctx, android.R.layout.simple_spinner_dropdown_item,
                    arrayOf("Custom") + presets)
                setSelection(if (presetIdx >= 0) presetIdx + 1 else 0)
            }
            layout.addView(spinner)

            val bassLabel = TextView(ctx).apply {
                text = "Bass boost: ${bassStrength / 10}%"
                setPadding(0, 24, 0, 4)
            }
            val bassSeek = android.widget.SeekBar(ctx).apply {
                max = 1000; progress = bassStrength
                setOnSeekBarChangeListener(object : android.widget.SeekBar.OnSeekBarChangeListener {
                    override fun onProgressChanged(sb: android.widget.SeekBar?, value: Int, fromUser: Boolean) {
                        if (!fromUser) return
                        bassStrength = value
                        bassLabel.text = "Bass boost: ${value / 10}%"
                    }
                    override fun onStartTrackingTouch(sb: android.widget.SeekBar?) {}
                    override fun onStopTrackingTouch(sb: android.widget.SeekBar?) {}
                })
            }
            layout.addView(bassLabel); layout.addView(bassSeek)

            val bandSeeks = mutableListOf<android.widget.SeekBar>()
            for (b in 0 until bandCount) {
                val label = TextView(ctx).apply {
                    text = "Band $b: ${levels.getOrNull(b)?.toInt() ?: 0}"
                    setPadding(0, 12, 0, 2)
                }
                val seek = android.widget.SeekBar(ctx).apply {
                    min = bandRange[0].toInt(); max = bandRange[1].toInt()
                    progress = levels.getOrNull(b)?.toInt() ?: 0
                    setOnSeekBarChangeListener(object : android.widget.SeekBar.OnSeekBarChangeListener {
                        override fun onProgressChanged(sb: android.widget.SeekBar?, value: Int, fromUser: Boolean) {
                            if (!fromUser) return
                            presetIdx = -1
                            spinner.setSelection(0)
                            levels[b] = value.toShort()
                            label.text = "Band $b: $value"
                        }
                        override fun onStartTrackingTouch(sb: android.widget.SeekBar?) {}
                        override fun onStopTrackingTouch(sb: android.widget.SeekBar?) {}
                    })
                }
                bandSeeks.add(seek)
                layout.addView(label); layout.addView(seek)
            }

            spinner.onItemSelectedListener = object : android.widget.AdapterView.OnItemSelectedListener {
                override fun onItemSelected(p0: android.widget.AdapterView<*>?, v: View?, pos: Int, id: Long) {
                    if (pos > 0) presetIdx = pos - 1 else if (presetIdx >= 0) presetIdx = -1
                }
                override fun onNothingSelected(p0: android.widget.AdapterView<*>?) {}
            }

            androidx.appcompat.app.AlertDialog.Builder(ctx, android.R.style.Theme_DeviceDefault_Dialog_Alert)
                .setTitle("Equalizer")
                .setView(layout)
                .setPositiveButton("Apply") { d: android.content.DialogInterface, w: Int ->
                    val st = com.polymath.musicplayer.EqManager.State(
                        enabled = true, presetIndex = presetIdx,
                        bandLevels = levels, bassStrength = bassStrength)
                    com.polymath.musicplayer.EqManager.apply(ctx, st)
                    onDone()
                }
                .setNeutralButton("Turn off") { d: android.content.DialogInterface, w: Int ->
                    com.polymath.musicplayer.EqManager.apply(ctx,
                        com.polymath.musicplayer.EqManager.State(enabled = false))
                    onDone()
                }
                .setNegativeButton("Cancel", null).show()
            probe.release()
        } catch (e: Exception) {
            Toast.makeText(ctx, "Equalizer not available on this device", Toast.LENGTH_SHORT).show()
        }
    }

    private fun setupServerSectionToggle() {
        val header = findViewById<TextView>(R.id.playbackHeader) ?: return
        header.setOnClickListener {
            val now = System.currentTimeMillis()
            if (now - firstServerTapAt > 2500L) { serverTaps = 0; firstServerTapAt = now }
            if (++serverTaps >= 5) {
                serverTaps = 0
                val section = findViewById<View>(R.id.serverSection)
                val info = findViewById<View>(R.id.connectionInfoSection)
                val reveal = section?.visibility != android.view.View.VISIBLE
                section?.visibility = if (reveal) android.view.View.VISIBLE else android.view.View.GONE
                info?.visibility = if (reveal) android.view.View.VISIBLE else android.view.View.GONE
                Toast.makeText(this, if (reveal) "Server settings revealed" else "Server settings hidden",
                    Toast.LENGTH_SHORT).show()
            }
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
