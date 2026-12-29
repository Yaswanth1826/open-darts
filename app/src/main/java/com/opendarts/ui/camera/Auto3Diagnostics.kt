package com.opendarts.ui.camera

import android.content.Context
import android.util.Base64
import android.util.Log
import com.opendarts.geometry.BoardGeometry
import com.opendarts.geometry.Point
import com.opendarts.vision.ml.MlDartTracker
import com.opendarts.vision.ml.TwoPassDetector
import org.json.JSONArray
import org.json.JSONObject
import org.tensorflow.lite.Interpreter
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.concurrent.ExecutorService
import java.util.concurrent.RejectedExecutionException
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.math.hypot
import kotlin.math.roundToInt

/** One outstanding sample at most. Only the collector thread loads or calls the auxiliary net. */
internal class Auto3Diagnostics(
    private val context: Context,
    private val io: ExecutorService,
    private val write: (String, ByteArray) -> Unit,
) {
    private val busy = AtomicBoolean()
    private var reference: ByteArray? = null
    private var borrowed: ByteArray? = null
    private var referenceTime = 0L
    private var reflected = false
    private var previous: Point? = null
    private var sampled = 0L
    private var remaining = 40
    private var model: Interpreter? = null

    fun reset() {
        reference = null
        borrowed = null
        previous = null
    }

    fun observe(
        detector: TwoPassDetector, target: MlDartTracker.Inspection?, pending: Boolean,
        now: Long, timing: String?, net: TfliteDartNet?,
        video: Boolean = false, probe: VideoArrival.Probe? = null, fusion: Boolean = false, motionSearch: Boolean = false, targeted: Boolean = false,
    ) {
        if (remaining <= 0) return
        val flat = detector.flatObservation ?: return
        if (flat.image.width != 640 || flat.image.height != 640) return
        if (reflected != flat.mirrored || now - referenceTime > 8000) reset()
        reflected = flat.mirrored
        val old = reference
        val last = previous
        val repeat = last != null && target != null && now - sampled < 750 &&
            hypot(last.x - target.board.x, last.y - target.board.y) < 5
        if (target != null && !repeat && busy.compareAndSet(false, true)) {
            val rgb = flat.image.rgb.copyOf()
            // Never attribute the last zoom or far output to the full board.
            val raw = if (detector.spent.runs == 1) net?.outputSnapshot() else null
            val beforeTime = referenceTime
            // The worker borrows old. Copy only if the analyzer later refreshes it while busy.
            if (old != null) borrowed = old
            previous = target.board
            sampled = now
            remaining--
            try {
                io.execute {
                    try {
                        val metadata = JSONObject().put("time", now).put("timing", timing)
                            .put("fresh", true).put("mirrored", flat.mirrored)
                            .put("flatToFrame", JSONArray(flat.matrix.toList()))
                            .put("marks", JSONArray(flat.marks.map { JSONArray(listOf(it.cls, it.score, it.x, it.y)) }))
                            .put("reason", target.reason).put("decision", target.decision)
                            .put("xy", JSONArray(listOf(target.board.x, target.board.y)))
                        if (probe != null) {
                            probe.origin?.let { metadata.put("origin", JSONArray(listOf(it.first, it.second))) }
                            probe.personal?.let { metadata.put("personal", BoardGeometry.hitInPicture(it).toString())
                                .put("score", probe.confidence?.toDouble()) }
                            val hit = probe.estimate
                            metadata.put("shaftXY", JSONArray(listOf(hit.board.x, hit.board.y)))
                                .put("tipSupport", hit.tip).put("shaftSupport", hit.shaft)
                                .put("shaftHit", BoardGeometry.hitInPicture(hit.board).toString())
                                .put("eligible", probe.eligible)
                        } else {
                            metadata.put("score", target.score.toDouble())
                                .put("personal", BoardGeometry.hitInPicture(target.board).toString())
                        }
                        if (old != null && probe == null && !fusion) {
                            val crop = ShaftContact.crop(old, rgb, target.board, flat.mirrored)
                            val prior = ByteArray(160 * 160) { (crop.pair[2 * it] * 255).roundToInt().toByte() }
                            metadata.put("priorTime", beforeTime).put("origin", JSONArray(listOf(crop.x, crop.y)))
                                .put("priorGrey", Base64.encodeToString(prior, Base64.NO_WRAP))
                            runCatching { estimate(crop) }.onSuccess { contact ->
                                if (contact != null) {
                                    metadata.put("shaftXY", JSONArray(listOf(contact.board.x, contact.board.y)))
                                        .put("tipSupport", contact.tip).put("shaftSupport", contact.shaft)
                                        .put("shaftHit", BoardGeometry.hitInPicture(contact.board).toString())
                                }
                            }.onFailure { metadata.put("shaftError", it.javaClass.simpleName) }
                        }
                        val prefix = if (targeted) "auto7" else if (motionSearch) "auto6" else if (fusion) "auto5" else if (video) "auto4" else "auto3"
                        write("$prefix-$now.png", ProbePng.encode(rgb, metadata.toString(), raw, probe?.before))
                    } catch (e: Exception) {
                        Log.w("Auto3", "Could not save replay", e)
                    } finally {
                        busy.set(false)
                    }
                }
            } catch (_: RejectedExecutionException) {
                busy.set(false) // camera closed
            }
        }
        // Do not advance the before-frame across a tentative arrival.
        if (!pending && (target == null || target.decision == "landed")) {
            val buffer = reference?.takeUnless { it === borrowed && busy.get() }
                ?: ByteArray(flat.image.rgb.size).also { reference = it }
            borrowed = null
            flat.image.rgb.copyInto(buffer)
            referenceTime = now
        }
    }

    private fun estimate(crop: ShaftContact.Crop): ShaftContact.Estimate? {
        val net = model ?: run {
            val bytes = context.assets.open("shaft_auto3.tflite").use { it.readBytes() }
            val weights = ByteBuffer.allocateDirect(bytes.size).order(ByteOrder.nativeOrder())
            weights.put(bytes)
            weights.rewind()
            Interpreter(weights, Interpreter.Options().setNumThreads(1)).also { model = it }
        }
        val input = ByteBuffer.allocateDirect(crop.pair.size * 4).order(ByteOrder.nativeOrder())
        input.asFloatBuffer().put(crop.pair)
        val out = FloatArray(40 * 40 * 6)
        val output = ByteBuffer.allocateDirect(out.size * 4).order(ByteOrder.nativeOrder())
        net.run(input, output)
        output.rewind()
        output.asFloatBuffer().get(out)
        return ShaftContact.decode(crop, out)
    }

    fun close() {
        io.execute { model?.close() }
    }
}
