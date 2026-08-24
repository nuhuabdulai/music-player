package com.polymath.musicplayer

import android.content.Context
import android.media.audiofx.BassBoost
import android.media.audiofx.Equalizer

/**
 * Global equalizer + bass boost attached to the audio output mix (session 0),
 * so it shapes all playback in the app (ExoPlayer local + MediaPlayer online).
 * Settings persist; reapplied on every app start.
 */
object EqManager {

    private const val PREFS = "equalizer"

    private var equalizer: Equalizer? = null
    private var bass: BassBoost? = null

    data class State(
        val enabled: Boolean = false,
        val presetIndex: Int = -1,          // -1 = custom bands
        val bandLevels: ShortArray = ShortArray(0),  // milli-Bels per band
        val bassStrength: Int = 0           // 0..1000, 0 = off
    )

    fun load(context: Context): State {
        val p = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        return State(
            enabled = p.getBoolean("enabled", false),
            presetIndex = p.getInt("preset", -1),
            bandLevels = p.getString("bands", null)?.split(",")
                ?.mapNotNull { it.toShortOrNull() }?.toShortArray() ?: ShortArray(0),
            bassStrength = p.getInt("bass", 0)
        )
    }

    private fun save(context: Context, s: State) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
            .putBoolean("enabled", s.enabled)
            .putInt("preset", s.presetIndex)
            .putString("bands", s.bandLevels.joinToString(","))
            .putInt("bass", s.bassStrength)
            .apply()
    }

    /** Creates/updates the global effects from a state and persists it. */
    fun apply(context: Context, s: State): Boolean {
        save(context, s)
        return try {
            if (!s.enabled) {
                disable()
                return true
            }
            if (equalizer == null) {
                // priority 0, audio session 0 = global output mix
                equalizer = Equalizer(0, 0)
            }
            val eq = equalizer ?: return false
            eq.enabled = true

            if (s.presetIndex >= 0 && s.presetIndex < eq.numberOfPresets.toInt()) {
                eq.usePreset(s.presetIndex.toShort())
            } else if (s.bandLevels.size == eq.numberOfBands.toInt()) {
                for (i in s.bandLevels.indices) {
                    eq.setBandLevel(i.toShort(), s.bandLevels[i])
                }
            }

            if (s.bassStrength > 0) {
                if (bass == null) bass = BassBoost(0, 0)
                bass?.enabled = true
                bass?.setStrength(s.bassStrength.toShort())
            } else {
                bass?.enabled = false
            }
            true
        } catch (_: Exception) {
            false
        }
    }

    fun disable() {
        try { equalizer?.enabled = false } catch (_: Exception) {}
        try { bass?.enabled = false } catch (_: Exception) {}
    }

    fun release() {
        try { equalizer?.release() } catch (_: Exception) {}
        try { bass?.release() } catch (_: Exception) {}
        equalizer = null
        bass = null
    }
}
