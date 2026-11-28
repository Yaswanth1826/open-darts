package com.opendarts.ui.common

import com.opendarts.session.SoundEffect
import org.junit.Assert.assertTrue
import org.junit.Test

class SoundFxTest {
    @Test fun writesTheEffectsAsWavFilesToListenTo() {
        for (effect in SoundEffect.values()) {
            val pcm = SoundFx.pcm(effect)
            val bytes = java.nio.ByteBuffer.allocate(44 + pcm.size * 2).order(java.nio.ByteOrder.LITTLE_ENDIAN)
            bytes.put("RIFF".toByteArray()).putInt(36 + pcm.size * 2).put("WAVEfmt ".toByteArray()).putInt(16).putShort(1).putShort(1)
                .putInt(SoundFx.RATE).putInt(SoundFx.RATE * 2).putShort(2).putShort(16).put("data".toByteArray()).putInt(pcm.size * 2)
            pcm.forEach { bytes.putShort(it) }
            java.io.File("build/shots").apply { mkdirs() }.resolve("sound-${effect.name.lowercase()}.wav").writeBytes(bytes.array())
        }
    }

    @Test fun bothEffectsAreAudibleAndShort() {
        for (effect in SoundEffect.values()) {
            val pcm = SoundFx.pcm(effect)
            val seconds = pcm.size.toDouble() / SoundFx.RATE
            assertTrue("$effect length $seconds", seconds in 0.3..2.0)
            val peak = pcm.maxOf { kotlin.math.abs(it.toInt()) }
            assertTrue("$effect peak $peak", peak in 20000..32767)
        }
    }
}
