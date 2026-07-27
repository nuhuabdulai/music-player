package com.polymath.musicplayer.fragments

import android.media.AudioAttributes
import android.media.MediaPlayer
import android.net.wifi.WifiManager
import android.os.Bundle
import android.os.PowerManager
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.*
import androidx.fragment.app.Fragment
import androidx.lifecycle.lifecycleScope
import com.bumptech.glide.Glide
import com.google.android.material.chip.Chip
import com.google.android.material.chip.ChipGroup
import com.google.android.material.slider.Slider
import com.polymath.musicplayer.R
import com.polymath.musicplayer.PlayerState
import com.polymath.musicplayer.api.ApiClient
import com.polymath.musicplayer.model.MubertGenerateRequest
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

class AiMusicFragment : Fragment() {

    private lateinit var promptInput: EditText
    private lateinit var generateBtn: Button
    private lateinit var progressBar: ProgressBar
    private lateinit var statusText: TextView
    private lateinit var playerControls: View
    private lateinit var playPauseBtn: ImageButton
    private lateinit var trackTitle: TextView
    private lateinit var trackArtist: TextView
    private lateinit var intensityGroup: ChipGroup
    private lateinit var durationSlider: Slider
    private lateinit var durationLabel: TextView
    private lateinit var presetGroup: ChipGroup

    private var mediaPlayer: MediaPlayer? = null
    private var wifiLock: WifiManager.WifiLock? = null
    private var wakeLock: PowerManager.WakeLock? = null
    private var currentUrl: String? = null
    private var isPlaying = false

    private val presets = listOf(
        "Chill lo-fi beats" to "chill lo-fi hip hop beats for studying",
        "Epic cinematic" to "epic cinematic orchestral music dramatic",
        "Deep house" to "deep house electronic dance music groovy",
        "Acoustic vibes" to "acoustic guitar folk relaxing peaceful",
        "Jazz lounge" to "smooth jazz piano saxophone lounge",
        "Ambient space" to "ambient atmospheric space ethereal",
        "Rock energy" to "rock electric guitar energetic powerful",
        "Classical piano" to "classical piano mozart elegant beautiful",
        "Hip hop beats" to "hip hop trap beats bass heavy",
        "Tropical house" to "tropical house summer beach vibes",
        "Dark techno" to "dark techno industrial underground",
        "Lullaby" to "gentle lullaby sleep baby soft music"
    )

    override fun onCreateView(inflater: LayoutInflater, container: ViewGroup?, savedInstanceState: Bundle?): View? {
        return inflater.inflate(R.layout.fragment_ai_music, container, false)
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)

        promptInput = view.findViewById(R.id.aiPromptInput)
        generateBtn = view.findViewById(R.id.aiGenerateBtn)
        progressBar = view.findViewById(R.id.aiProgress)
        statusText = view.findViewById(R.id.aiStatusText)
        playerControls = view.findViewById(R.id.aiPlayerControls)
        playPauseBtn = view.findViewById(R.id.aiPlayPauseBtn)
        trackTitle = view.findViewById(R.id.aiTrackTitle)
        trackArtist = view.findViewById(R.id.aiTrackArtist)
        intensityGroup = view.findViewById(R.id.aiIntensityGroup)
        durationSlider = view.findViewById(R.id.aiDurationSlider)
        durationLabel = view.findViewById(R.id.aiDurationLabel)
        presetGroup = view.findViewById(R.id.aiPresetGroup)

        setupPresets()
        setupIntensity()
        setupDurationSlider()

        generateBtn.setOnClickListener { generateMusic() }
        playPauseBtn.setOnClickListener { togglePlayPause() }
    }

    private fun setupPresets() {
        for ((label, _) in presets) {
            val chip = Chip(requireContext()).apply {
                text = label
                isCheckable = true
                setOnClickListener {
                    promptInput.setText(presets.find { it.first == label }?.second ?: label)
                }
            }
            presetGroup.addView(chip)
        }
    }

    private fun setupIntensity() {
        val defaultChip = intensityGroup.findViewById<Chip>(R.id.aiIntensityMedium)
        defaultChip?.isChecked = true
    }

    private fun setupDurationSlider() {
        durationSlider.addOnChangeListener { _, value, _ ->
            val seconds = value.toInt()
            durationLabel.text = if (seconds >= 60) "${seconds / 60}m ${seconds % 60}s" else "${seconds}s"
        }
    }

    private fun generateMusic() {
        val prompt = promptInput.text.toString().trim()
        if (prompt.isEmpty()) {
            promptInput.error = "Enter a description"
            return
        }

        val intensity = when (intensityGroup.checkedChipId) {
            R.id.aiIntensityLow -> "low"
            R.id.aiIntensityHigh -> "high"
            else -> "medium"
        }
        val duration = durationSlider.value.toInt()

        generateBtn.isEnabled = false
        progressBar.visibility = View.VISIBLE
        statusText.visibility = View.VISIBLE
        statusText.text = "Generating AI music..."

        lifecycleScope.launch {
            try {
                val response = withContext(Dispatchers.IO) {
                    ApiClient.mubertApi.generate(MubertGenerateRequest(
                        prompt = prompt, duration = duration, intensity = intensity
                    ))
                }

                if (response.data == null) {
                    val error = response.toString()
                    if (error.contains("not configured")) {
                        statusText.text = "Mubert API not configured yet.\nSet MUBERT_CUSTOMER_ID and MUBERT_ACCESS_TOKEN on the server.\n\nGet API access at mubert.com/developer ($49/mo)"
                    } else {
                        statusText.text = "Generation failed: $error"
                    }
                    progressBar.visibility = View.GONE
                    generateBtn.isEnabled = true
                    return@launch
                }

                val trackId = response.data.id
                if (trackId == null) {
                    statusText.text = "No track ID returned"
                    progressBar.visibility = View.GONE
                    generateBtn.isEnabled = true
                    return@launch
                }

                statusText.text = "Processing audio..."
                val track = pollTrack(trackId)

                if (track?.url != null) {
                    statusText.text = "Playing: ${response.data.prompt ?: "AI Music"}"
                    playerControls.visibility = View.VISIBLE
                    trackTitle.text = response.data.prompt ?: "AI Generated"
                    trackArtist.text = "Mubert AI • ${duration}s • ${intensity}"
                    startPlayback(track.url)
                } else {
                    statusText.text = "Track processing failed or timed out"
                }
            } catch (e: Exception) {
                statusText.text = "Error: ${e.message}"
            }
            progressBar.visibility = View.GONE
            generateBtn.isEnabled = true
        }
    }

    private suspend fun pollTrack(trackId: String, maxAttempts: Int = 30): com.polymath.musicplayer.model.MubertGeneration? {
        repeat(maxAttempts) {
            delay(2000)
            try {
                val response = withContext(Dispatchers.IO) {
                    ApiClient.mubertApi.getTrack(trackId)
                }
                val gen = response.data?.generations?.firstOrNull()
                if (gen?.status == "done" && gen.url != null) return gen
                statusText.text = "Processing... (${it + 1}/${maxAttempts})"
            } catch (_: Exception) {}
        }
        return null
    }

    private fun startPlayback(url: String) {
        releasePlayer()
        PlayerState.release()
        try {
            val pm = requireContext().getSystemService(android.content.Context.POWER_SERVICE) as PowerManager
            wakeLock = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "music:ai")
            wakeLock?.acquire(60 * 60 * 1000L)

            val wm = requireContext().applicationContext.getSystemService(WifiManager::class.java)
            wifiLock = wm.createWifiLock(WifiManager.WIFI_MODE_FULL_HIGH_PERF, "music:ai_rf")
            wifiLock?.acquire()

            mediaPlayer = MediaPlayer().apply {
                setWakeMode(requireContext().applicationContext, PowerManager.PARTIAL_WAKE_LOCK)
                setAudioAttributes(AudioAttributes.Builder()
                    .setUsage(AudioAttributes.USAGE_MEDIA)
                    .setContentType(AudioAttributes.CONTENT_TYPE_MUSIC).build())
                setOnPreparedListener { mp -> mp.start(); this@AiMusicFragment.isPlaying = true; playPauseBtn.setImageResource(R.drawable.ic_pause) }
                setOnCompletionListener { this@AiMusicFragment.isPlaying = false; playPauseBtn.setImageResource(R.drawable.ic_play) }
                setOnErrorListener { _, w, _ -> Toast.makeText(context, "Error: $w", Toast.LENGTH_SHORT).show(); true }
                setDataSource(url)
                prepareAsync()
            }
            currentUrl = url
        } catch (e: Exception) {
            Toast.makeText(context, "Failed: ${e.message}", Toast.LENGTH_SHORT).show()
            releasePlayer()
        }
    }

    private fun togglePlayPause() {
        mediaPlayer?.let {
            if (it.isPlaying) { it.pause(); isPlaying = false; playPauseBtn.setImageResource(R.drawable.ic_play) }
            else { it.start(); isPlaying = true; playPauseBtn.setImageResource(R.drawable.ic_pause) }
        }
    }

    private fun releasePlayer() {
        try { mediaPlayer?.release() } catch (_: Exception) {}
        mediaPlayer = null
        try { wakeLock?.release() } catch (_: Exception) {}
        wakeLock = null
        try { wifiLock?.release() } catch (_: Exception) {}
        wifiLock = null
    }

    override fun onDestroyView() { super.onDestroyView(); releasePlayer() }
}
