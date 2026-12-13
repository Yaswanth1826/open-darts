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
import com.opendarts.platform.KeyValueStore
import com.opendarts.session.SoundEffect
import java.util.Locale
import java.util.concurrent.Executors

/** The beeps, effects and spoken calls on Android: ToneGenerator, AudioTrack and the phone's text-to-speech. */
class AndroidAnnouncer(context: Context, private val prefs: KeyValueStore) : Announcer {
    private val sound = SoundSetting(prefs)
    private var ready = false
    private val speech: TextToSpeech? = runCatching {
        var engine: TextToSpeech? = null
        engine = TextToSpeech(context.applicationContext) { status ->
            ready = status == TextToSpeech.SUCCESS && engine?.setLanguage(Locale.getDefault()).let { it != null && it >= TextToSpeech.LANG_AVAILABLE }
        }
        engine
    }.getOrNull()
    private val tone: ToneGenerator? = runCatching { ToneGenerator(AudioManager.STREAM_MUSIC, 80) }.getOrNull()

    override var enabled by mutableStateOf(sound.isOn())
        private set

    override fun toggle() {
        enabled = !enabled
        sound.set(enabled)
        if (!enabled) speech?.stop()
    }

    override fun dart() {
        if (enabled) runCatching { tone?.startTone(ToneGenerator.TONE_PROP_BEEP, 90) }
    }

    private val effects = Executors.newSingleThreadExecutor { Thread(it, "sound-effects").apply { isDaemon = true } }

    override fun effect(effect: SoundEffect) {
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

    override fun say(text: String) = speak(text, TextToSpeech.QUEUE_FLUSH)

    override fun sayNext(text: String) = speak(text, TextToSpeech.QUEUE_ADD)

    private fun speak(text: String, mode: Int) {
        if (enabled && ready) runCatching { speech?.setSpeechRate(sound.speed().rate); speech?.speak(text, mode, null, "visit") }
    }

    override fun release() {
        runCatching { speech?.stop(); speech?.shutdown() }
        runCatching { tone?.release() }
        runCatching { effects.shutdownNow() }
    }
}
