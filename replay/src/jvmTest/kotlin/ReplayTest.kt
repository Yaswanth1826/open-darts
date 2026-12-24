package com.opendarts.vision.ml

import com.opendarts.geometry.Point
import com.opendarts.vision.TrackerEvent
import java.io.File
import javax.imageio.ImageIO
import kotlin.test.Test

/**
 * Chronological replay of recorded gameplay photos through the real [MlDartTracker]. Not a pass/fail test: it only runs when
 * -Dreplay.dir is set (a folder of .rp files made by training/step2_replay_txt.py) and writes one result file per mode and session
 * into -Dreplay.out. training/step2_replay_score.py scores those files against the reviewed labels.
 *
 * The detector's per-photo output comes from the shipped network (training/step2_replay_dump.py); the real [FrameChange] decides here, as in
 * [TwoPassDetector.detect], whether a look reuses the previous detections, so cached looks are marked not fresh exactly as in the app.
 */
class ReplayTest {
    private class Look(val path: String, val millis: Long, val corners: List<Point>, val darts: List<Point>, val strengths: List<Float>)

    private val legacy = MlTrackerConfig.LEGACY
    private val modes: Map<String, MlTrackerConfig> = linkedMapOf(
        "baseline" to legacy,
        "c1" to legacy.copy(independentLooks = true),
        "c1c2r24" to legacy.copy(independentLooks = true, tipChangeRadiusPx = 24.0),
        "c1c2r16" to legacy.copy(independentLooks = true, tipChangeRadiusPx = 16.0),
        "c1c3n2" to legacy.copy(independentLooks = true, commitSightings = 2),
        "c1c3n3" to legacy.copy(independentLooks = true, commitSightings = 3),
        "c1c2r24c3n2" to legacy.copy(independentLooks = true, tipChangeRadiusPx = 24.0, commitSightings = 2),
        "c1c2r24c3n3" to legacy.copy(independentLooks = true, tipChangeRadiusPx = 24.0, commitSightings = 3),
        "c1c3n2s60" to legacy.copy(independentLooks = true, commitSightings = 2, commitScore = 0.6f),
        "c1c3n2s70" to legacy.copy(independentLooks = true, commitSightings = 2, commitScore = 0.7f),
        "c1c3n2s80" to legacy.copy(independentLooks = true, commitSightings = 2, commitScore = 0.8f),
        "c3n2s60" to legacy.copy(commitSightings = 2, commitScore = 0.6f),
        "c3n2s80" to legacy.copy(commitSightings = 2, commitScore = 0.8f),
        "c3n2s70" to legacy.copy(commitSightings = 2, commitScore = 0.7f),
        "c3n2s75" to legacy.copy(commitSightings = 2, commitScore = 0.75f),
        "c1fresh" to legacy.copy(independentLooks = true, freshWhilePending = true),
        "c1c3n2s80fresh" to legacy.copy(independentLooks = true, commitSightings = 2, commitScore = 0.8f, freshWhilePending = true),
        "experimental" to MlTrackerConfig.EXPERIMENTAL,
        "default" to MlTrackerConfig(),
    )

    private fun parse(file: File): List<Look> = file.readLines().filter { it.isNotBlank() }.map { line ->
        val t = line.split(' ')
        val n = t[12].toInt()
        val corners = (0 until 4).map { Point(t[4 + it * 2].toDouble(), t[5 + it * 2].toDouble()) }
        val darts = (0 until n).map { Point(t[13 + it * 3].toDouble(), t[14 + it * 3].toDouble()) }
        val strengths = (0 until n).map { t[15 + it * 3].toFloat() }
        Look(t[0].replace("%20", " "), t[1].toLong(), corners, darts, strengths)
    }

    private fun frame(path: String): ColorFrame {
        val img = ImageIO.read(File(path))
        val w = img.width
        val h = img.height
        val argb = img.getRGB(0, 0, w, h, null, 0, w)
        val rgb = ByteArray(w * h * 3)
        for (i in argb.indices) {
            rgb[i * 3] = (argb[i] shr 16).toByte()
            rgb[i * 3 + 1] = (argb[i] shr 8).toByte()
            rgb[i * 3 + 2] = argb[i].toByte()
        }
        return ColorFrame(w, h, rgb)
    }

    @Test
    fun replay() {
        val dir = System.getProperty("replay.dir").orEmpty()
        val out = System.getProperty("replay.out").orEmpty()
        if (dir.isEmpty() || out.isEmpty()) return
        val wanted = System.getProperty("replay.mode").orEmpty().split(',').filter { it.isNotBlank() }.toSet()
        val sessions = File(dir).listFiles { f -> f.extension == "rp" }!!.sortedBy { it.name }
        val looksBySession = sessions.associateWith { parse(it) }
        // Decoding the photos dominates the run time, so each is decoded once and shared by every mode.
        val cache = HashMap<String, ColorFrame>()
        for ((name, config) in modes) {
            if (wanted.isNotEmpty() && name !in wanted) continue
            File(out, name).mkdirs()
            for ((session, looks) in looksBySession) {
                val lines = ArrayList<String>()
                var current: Look? = null
                val change = FrameChange()
                var cached: Look? = null
                var cachedLooks = 0
                var repeats = 0
                var trackerRef: MlDartTracker? = null
                val tracker = MlDartTracker({ frame, _ ->
                    val look = current!!
                    val changed = change.changed(frame)
                    val before = cached
                    val force = trackerRef?.wantsFreshLook == true
                    if (!force && !changed && before != null && cachedLooks < TwoPassDetector.MAX_REUSED_LOOKS) {
                        cachedLooks++
                        repeats++
                        FrameDetections(look.corners, before.darts, before.strengths, fresh = false)
                    } else {
                        cachedLooks = 0
                        cached = look
                        FrameDetections(look.corners, look.darts, look.strengths)
                    }
                }, config)
                trackerRef = tracker
                val started = System.nanoTime()
                for ((i, look) in looks.withIndex()) {
                    current = look
                    val frame = cache.getOrPut(look.path) { frame(look.path) }
                    val events = tracker.process(frame, look.millis).joinToString(";") { e ->
                        when (e) {
                            is TrackerEvent.DartLanded -> "L,${e.pixel.x},${e.pixel.y}"
                            is TrackerEvent.DartMoved -> "M,${e.fromPixel.x},${e.fromPixel.y},${e.pixel.x},${e.pixel.y}"
                            is TrackerEvent.DartsRemoved -> "R,${e.remaining}"
                            else -> e.toString()
                        }
                    }
                    val known = tracker.remembered().joinToString(";") { "${it.board.x},${it.board.y},${if (it.ignored) 1 else 0}" }
                    lines += "$i|${look.path}|${look.millis}|$events|$known|${if (tracker.handInWay) 1 else 0}"
                    if (cache.size > 400) cache.clear()
                }
                val ms = (System.nanoTime() - started) / 1_000_000
                lines += "#repeats=$repeats looks=${looks.size} ms=$ms"
                File(File(out, name), session.nameWithoutExtension + ".txt").writeText(lines.joinToString("\n"))
            }
            println("replay mode $name done")
        }
    }
}
