package com.opendarts.ui.common

// UNVERIFIED: iOS native cannot be compiled on Windows, so nothing in iosMain has been built yet.

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.opendarts.platform.IosBridges
import com.opendarts.platform.KeyValueStore
import com.opendarts.platform.SerialWorker
import com.opendarts.platform.toLittleEndianNSData
import com.opendarts.session.SoundEffect
import kotlin.math.PI
import kotlin.math.sin

/** The spoken calls and sounds on iOS, played by the Swift speech bridge; silent while that bridge is not registered. */
class IosAnnouncer(prefs: KeyValueStore) : Announcer {
    private val sound = SoundSetting(prefs)
    private val worker = SerialWorker()
    private val beep: ShortArray = ShortArray(BEEP_SAMPLES) { i ->
        // 1 kHz with a short fade at both ends so it does not click.
        val fade = minOf(1.0, minOf(i, BEEP_SAMPLES - i) / 120.0)
        (sin(2 * PI * 1000 * i / SoundFx.RATE) * fade * 9000).toInt().toShort()
    }

    override var enabled by mutableStateOf(sound.isOn())
        private set

    override fun toggle() {
        enabled = !enabled
        sound.set(enabled)
        if (!enabled) IosBridges.speech?.stop()
    }

    override fun dart() {
        if (enabled) IosBridges.speech?.play(beep.toLittleEndianNSData(), SoundFx.RATE)
    }

    override fun effect(effect: SoundEffect) {
        if (!enabled) return
        worker.execute {
            IosBridges.speech?.play(SoundFx.pcm(effect).toLittleEndianNSData(), SoundFx.RATE)
        }
    }

    override fun say(text: String) = speak(text, queue = false)

    override fun sayNext(text: String) = speak(text, queue = true)

    private fun speak(text: String, queue: Boolean) {
        if (enabled) IosBridges.speech?.speak(text, sound.speed().rate, queue)
    }

    override fun release() {
        IosBridges.speech?.stop()
        worker.shutdown()
    }

    private companion object {
        const val BEEP_SAMPLES = SoundFx.RATE * 90 / 1000
    }
}
