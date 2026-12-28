package com.opendarts.ui.common

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioTrack
import android.media.ToneGenerator
import android.speech.tts.TextToSpeech
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import com.opendarts.session.SoundEffect
import java.util.concurrent.Executors
import java.util.Locale

/** How fast the caller talks. */
enum class VoiceSpeed(val label: String, val rate: Float) { SLOW("Slow", 0.8f), NORMAL("Normal", 1.0f), FAST("Fast", 1.3f) }

/** A short beep for every scored dart and a spoken call at the end of a visit. One switch (remembered) turns both off. */
class Announcer(context: Context) {
    private val appContext = context.applicationContext
    private val prefs = context.applicationContext.getSharedPreferences("opendarts_sound", Context.MODE_PRIVATE)
    private var ready = false
    private val speech: TextToSpeech? = runCatching {
        var engine: TextToSpeech? = null
        engine = TextToSpeech(context.applicationContext) { status ->
            ready = status == TextToSpeech.SUCCESS && engine?.setLanguage(Locale.getDefault()).let { it != null && it >= TextToSpeech.LANG_AVAILABLE }
        }
        engine
    }.getOrNull()
    private val tone: ToneGenerator? = runCatching { ToneGenerator(AudioManager.STREAM_MUSIC, 80) }.getOrNull()

    var enabled by mutableStateOf(prefs.getBoolean("on", true))
        private set

    fun toggle() {
        enabled = !enabled
        prefs.edit().putBoolean("on", enabled).apply()
        if (!enabled) stopSpeech()
    }

    fun dart() {
        if (enabled) runCatching { tone?.startTone(ToneGenerator.TONE_PROP_BEEP, 90) }
    }

    private val effects = Executors.newSingleThreadExecutor { Thread(it, "sound-effects").apply { isDaemon = true } }

    /** The bust and game shot sounds, which are heard instead of being spoken. */
    fun effect(effect: SoundEffect) {
        if (!enabled) return
        runCatching {
            effects.execute {
                runCatching {
                    val pcm = SoundFx.pcm(effect)
                    val track = AudioTrack.Builder()
                        .setAudioAttributes(AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_GAME).setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION).build())
                        .setAudioFormat(AudioFormat.Builder().setSampleRate(SoundFx.RATE).setEncoding(AudioFormat.ENCODING_PCM_16BIT).setChannelMask(AudioFormat.CHANNEL_OUT_MONO).build())
                        .setTransferMode(AudioTrack.MODE_STATIC).setBufferSizeInBytes(pcm.size * 2).build()
                    track.write(pcm, 0, pcm.size)
                    track.play()
                    Thread.sleep(pcm.size * 1000L / SoundFx.RATE + 150)
                    track.release()
                }
            }
        }
    }

    fun stopSpeech() { runCatching { speech?.stop() } }

    fun say(text: String) = speak(text, TextToSpeech.QUEUE_FLUSH)

    /** Said after whatever is being spoken, instead of cutting it off. */
    fun sayNext(text: String) = speak(text, TextToSpeech.QUEUE_ADD)

    private fun speak(text: String, mode: Int) {
        if (enabled && ready) runCatching { speech?.setSpeechRate(SoundSetting.speed(appContext).rate); speech?.speak(text, mode, null, "visit") }
    }

    fun release() {
        runCatching { speech?.stop(); speech?.shutdown() }
        runCatching { tone?.release() }
        runCatching { effects.shutdownNow() }
    }
}

val LocalAnnouncer = staticCompositionLocalOf<Announcer?> { null }

/** The sound switch for screens that have no [Announcer] of their own (Settings). */
object SoundSetting {
    private fun prefs(context: Context) = context.applicationContext.getSharedPreferences("opendarts_sound", Context.MODE_PRIVATE)
    fun isOn(context: Context): Boolean = prefs(context).getBoolean("on", true)
    fun set(context: Context, on: Boolean) = prefs(context).edit().putBoolean("on", on).apply()

    fun speed(context: Context): VoiceSpeed = runCatching { VoiceSpeed.valueOf(prefs(context).getString("speed", null).orEmpty()) }.getOrDefault(VoiceSpeed.NORMAL)
    fun setSpeed(context: Context, speed: VoiceSpeed) = prefs(context).edit().putString("speed", speed.name).apply()

    /** Whether the caller also reads out what the player requires (a premium feature, the setting is ignored without it). */
    fun fullCaller(context: Context): Boolean = prefs(context).getBoolean("full", true)
    fun setFullCaller(context: Context, on: Boolean) = prefs(context).edit().putBoolean("full", on).apply()
}
