package com.opendarts.ui.common

import androidx.compose.runtime.staticCompositionLocalOf
import com.opendarts.platform.KeyValueStore
import com.opendarts.session.SoundEffect

/** How fast the caller talks. */
enum class VoiceSpeed(val label: String, val rate: Float) { SLOW("Slow", 0.8f), NORMAL("Normal", 1.0f), FAST("Fast", 1.3f) }

/** A short beep for every scored dart and a spoken call at the end of a visit. One switch (remembered) turns both off. */
interface Announcer {
    /** Observable by the screens. */
    val enabled: Boolean

    fun toggle()

    fun dart()

    /** The bust and game shot sounds, which are heard instead of being spoken. */
    fun effect(effect: SoundEffect)

    fun say(text: String)

    /** Said after whatever is being spoken, instead of cutting it off. */
    fun sayNext(text: String)

    fun release()
}

val LocalAnnouncer = staticCompositionLocalOf<Announcer?> { null }

/** The sound switches, kept in the "opendarts_sound" settings; also read by screens that have no [Announcer] of their own (Settings). */
class SoundSetting(private val prefs: KeyValueStore) {
    fun isOn(): Boolean = prefs.getBoolean("on", true)
    fun set(on: Boolean) = prefs.putBoolean("on", on)

    fun speed(): VoiceSpeed = runCatching { VoiceSpeed.valueOf(prefs.getString("speed").orEmpty()) }.getOrDefault(VoiceSpeed.NORMAL)
    fun setSpeed(speed: VoiceSpeed) = prefs.putString("speed", speed.name)

    /** Whether the caller also reads out what the player requires (a premium feature, the setting is ignored without it). */
    fun fullCaller(): Boolean = prefs.getBoolean("full", true)
    fun setFullCaller(on: Boolean) = prefs.putBoolean("full", on)

    companion object {
        const val FILE = "opendarts_sound"
    }
}
