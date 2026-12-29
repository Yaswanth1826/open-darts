package com.opendarts.ui.camera

import com.opendarts.vision.GrayFrame
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.zip.ZipInputStream

private fun scene(value: Int = 0, patch: Boolean = false) = GrayFrame(64, 64, ByteArray(4096) {
    if (patch && it % 64 < 16 && it / 64 < 12) 100 else value.toByte()
})

private fun hint(id: Long) = ImpactWindows.Hint(id, null, true, false, false, false, listOf("S5"), false)

class ImpactWindowsTest {
    @Test fun noScoreAndNoCalibrationStillCaptureBeforeAndAfter() {
        val clips = mutableListOf<ImpactWindows.Clip>()
        val windows = ImpactWindows { clips.add(it) }
        for (i in 0L..30) windows.frame(i, i * 100, scene(if (i < 9) 0 else 49, i >= 12), null, false, null)
        windows.close()
        val clip = clips.single()
        assertEquals("motion", clip.trigger)
        assertEquals(1200L, clip.at)
        assertEquals((6L..22L).toList(), clip.frames.map { it.id })
        assertTrue(clip.hints.isEmpty())
        assertEquals(0, clip.frames.first().gray[0, 0])
        assertEquals(49, clip.frames.single { it.id == 11L }.gray[0, 0])
        assertEquals(100, clip.frames.last().gray[0, 0])
    }

    @Test fun gapSeparatesSequencesAndOldInferenceCannotTagANewFrame() {
        val clips = mutableListOf<ImpactWindows.Clip>()
        val windows = ImpactWindows { clips.add(it) }
        windows.frame(1, 100, scene(), null, false, null)
        windows.frame(2, 200, scene(), null, false, 200)
        windows.frame(3, 900, scene(), null, false, null)
        windows.result(hint(2))
        windows.frame(4, 1000, scene(), null, true, null)
        windows.result(hint(4))
        windows.close()
        windows.frame(5, 1100, scene(), null, true, 1100)
        windows.close()
        assertEquals(listOf("board", "tracking"), clips.map { it.trigger })
        assertEquals(listOf("gap", "closed"), clips.map { it.end })
        assertEquals(listOf(3L, 4L), clips.last().frames.map { it.id })
        assertEquals(listOf(hint(4)), clips.last().hints)
    }

    @Test fun motionAtTheEndOfACameraSwingGetsFollowThrough() {
        val clips = mutableListOf<ImpactWindows.Clip>()
        val windows = ImpactWindows { clips.add(it) }
        for (i in 1L..20) windows.frame(i, i * 100, scene(patch = i >= 11), null, i == 2L, null)
        windows.close()
        val clip = clips.single()
        assertEquals("tracking", clip.trigger)
        assertEquals(1700L, clip.frames.last().time)
    }

    @Test fun slowWriterDropsInsteadOfQueuingClips() {
        val release = CountDownLatch(1)
        val writes = CountDownLatch(2)
        val writer = SequenceRecorder("auto6") { _, _ ->
            release.await(10, TimeUnit.SECONDS)
            writes.countDown()
        }
        try {
            for (i in 0L..36) writer.observe(i, 100 * i, scene(), null, false,
                if (i % 12 == 1L) i * 100 else null)
            assertEquals("Clips 0 (-1)", writer.status)
        } finally {
            writer.close()
            release.countDown()
        }
        assertTrue(writes.await(3, TimeUnit.SECONDS))
    }
}

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class SequenceRecorderTest {
    @Test fun independentOptInAndReadableArchiveWithExactGrayPixels() {
        val app = RuntimeEnvironment.getApplication()
        TrainingCollector.setOn(app, true)
        assertNull(SequenceRecorder.create(app, "auto7"))
        SequenceRecorder.setEnabled(app, true)
        assertTrue(SequenceRecorder.enabled(app))
        SequenceRecorder.setEnabled(app, false)
        val bytes = ByteArrayOutputStream()
        val done = CountDownLatch(1)
        val recorder = SequenceRecorder("auto7") { _, encode ->
            encode(bytes)
            done.countDown()
        }
        for (id in 1L..8L) {
            recorder.observe(id, id * 100, scene(id.toInt()), null, false, null)
            if (id == 5L) recorder.result(hint(id))
        }
        recorder.close()
        assertTrue(done.await(6, TimeUnit.SECONDS))
        ZipInputStream(ByteArrayInputStream(bytes.toByteArray())).use { zip ->
            for (id in 1..8) {
                assertEquals("$id.y", zip.nextEntry.name)
                assertArrayEquals(scene(id).pixels, zip.readBytes())
            }
            assertEquals("manifest.json", zip.nextEntry.name)
            val manifest = JSONObject(String(zip.readBytes()))
            assertEquals("score", manifest.getString("trigger"))
            assertEquals(recorder.session, manifest.getString("session"))
            val entry = manifest.getJSONArray("frames").getJSONObject(4).getJSONObject("hint")
            assertEquals("S5", entry.getJSONArray("scores").getString(0))
            assertNull(zip.nextEntry)
        }
        // Synthetic interoperability fixture for training/sequence_v4.py.
        val fixture = File("build/sequence-test/odseq-synthetic.zip")
        fixture.parentFile!!.mkdirs()
        fixture.writeBytes(bytes.toByteArray())
    }
}
