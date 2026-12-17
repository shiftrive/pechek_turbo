package pechek.turbo.newspaper

import android.content.Context
import org.tensorflow.lite.Interpreter
import pechek.turbo.imageprocessing.Raster
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.concurrent.CancellationException
import kotlin.math.*

internal data class Face(val x: Float, val y: Float, val size: Float, val score: Float)
internal data class Portrait(val rgb: Raster, val mask: BooleanArray)

private fun buffer(bytes: Int) = ByteBuffer.allocateDirect(bytes).order(ByteOrder.nativeOrder())

private fun Context.model(name: String): Interpreter {
    val data = assets.open("$name.tflite").use { it.readBytes() }
    val native = buffer(data.size).apply { put(data); rewind() }
    return Interpreter(native, Interpreter.Options().setNumThreads(1))
}

// Both MediaPipe models expect RGB with mean and standard deviation 127.5.
private fun Raster.sample(left: Float, top: Float, side: Float, n: Int, rgb: IntArray? = null): ByteBuffer {
    val input = buffer(n * n * 12)
    for (y in 0 until n) {
        val sy = floor(top + (y + .5f) * side / n).toInt()
        for (x in 0 until n) {
            val sx = floor(left + (x + .5f) * side / n).toInt()
            val p = if (sx in 0 until width && sy in 0 until height) pixels[sy * width + sx] else -0x1000000
            if (rgb != null) rgb[y * n + x] = p
            input.putFloat((p shr 16 and 255) / 127.5f - 1f)
            input.putFloat((p shr 8 and 255) / 127.5f - 1f)
            input.putFloat((p and 255) / 127.5f - 1f)
        }
    }
    input.rewind()
    return input
}

internal class Portraits(private val context: Context) {
    fun detect(source: Raster, check: () -> Unit): List<Face> {
        val proposals = mutableListOf<Face>()
        val long = max(source.width, source.height).toFloat()
        context.model("blaze_face_short_range").use { model ->
            val offsets = buffer(896 * 16 * 4)
            val scores = buffer(896 * 4)
            fun scan(left: Float, top: Float, side: Float) {
                check()
                offsets.clear()
                scores.clear()
                model.runForMultipleInputsOutputs(arrayOf(source.sample(left, top, side, 128)),
                    mutableMapOf<Int, Any>(0 to offsets, 1 to scores))
                // Short-range BlazeFace has two anchors per cell at stride 8 and six at stride 16.
                for (i in 0 until 896) {
                    val score = scores.getFloat(i * 4)
                    if (score < .35f) continue // raw logit, probability ~0.59
                    val grid = if (i < 512) 16 else 8
                    val cell = if (i < 512) i / 2 else (i - 512) / 6
                    val x = left + side * ((cell % grid + .5f) / grid + offsets.getFloat(i * 64) / 128)
                    val y = top + side * ((cell / grid + .5f) / grid + offsets.getFloat(i * 64 + 4) / 128)
                    val size = side * offsets.getFloat(i * 64 + 8) / 128
                    if (size >= 16 && x in 0f..source.width.toFloat() && y in 0f..source.height.toFloat())
                        proposals += Face(x, y, size, score)
                }
            }
            scan((source.width - long) / 2, (source.height - long) / 2, long)
            val side = min(long * .62f, min(source.width, source.height).toFloat())
            fun starts(length: Int): List<Float> {
                val steps = ceil((length - side) / (side * .55f)).toInt()
                return (0..steps).map { it * (length - side) / max(steps, 1) }
            }
            for (top in starts(source.height)) for (left in starts(source.width)) scan(left, top, side)
        }
        val faces = mutableListOf<Face>()
        for (face in proposals.sortedByDescending { it.score }) {
            if (faces.none { hypot(it.x - face.x, it.y - face.y) < .52f * max(face.size, it.size) }) faces += face
        }
        return faces.sortedBy { it.x }
    }

    // Run the selfie model once for the group. Preserve the position of each person in the frame.
    fun cutout(frame: Raster, faces: List<Face>, heads: Boolean, check: () -> Unit): BooleanArray {
        require(faces.isNotEmpty())
        val n = 256
        val side = max(frame.width, frame.height).toFloat()
        val left = (frame.width - side) / 2f
        val top = (frame.height - side) / 2f
        val pitch = side / n
        val mask = BooleanArray(n * n)
        val connected = BooleanArray(mask.size)
        check()
        try {
            context.model("selfie").use { model ->
                val logits = buffer(n * n * 6 * 4)
                model.run(frame.sample(left, top, side, n), logits)
                for (i in mask.indices) {
                    var best = 0
                    for (c in 1..5) if (logits.getFloat((6 * i + c) * 4) > logits.getFloat((6 * i + best) * 4)) best = c
                    val x = left + (i % n + .5f) * pitch
                    val y = top + (i / n + .5f) * pitch
                    mask[i] = x >= 0 && x < frame.width && y >= 0 && y < frame.height &&
                        (best == 1 || best == 3 || (!heads && best != 0))
                }
            }
        } catch (e: CancellationException) {
            throw e
        } catch (_: RuntimeException) {
            mask.fill(false)
        } catch (_: java.io.IOException) {
            mask.fill(false)
        }
        // Keep only components touching detected faces. Fill missed faces with an oval crop.
        val queue = IntArray(mask.size)
        for (face in faces) {
            check()
            val cx = (face.x - left) / pitch
            val cy = (face.y - top) / pitch
            val d = face.size / pitch
            val r = max(1, (d * .26f).roundToInt())
            var length = 0
            fun visit(i: Int) {
                if (i in mask.indices && mask[i] && !connected[i]) {
                    connected[i] = true
                    queue[length++] = i
                }
            }
            var covered = false
            for (y in max(0, cy.toInt() - r)..min(n - 1, cy.toInt() + r)) {
                for (x in max(0, cx.toInt() - r)..min(n - 1, cx.toInt() + r)) {
                    val i = y * n + x
                    if (connected[i]) covered = true
                    visit(i)
                }
            }
            var j = 0
            while (j < length) {
                val i = queue[j++]
                if (i % n != 0) visit(i - 1)
                if (i % n != n - 1) visit(i + 1)
                visit(i - n)
                visit(i + n)
            }
            if (!covered && length < d * d * .36f) {
                for (i in connected.indices) {
                    val dx = (i % n - cx) / (.56f * d)
                    val dy = (i / n - cy + .12f * d) / (.74f * d)
                    if (dx * dx + dy * dy < 1f) connected[i] = true
                }
            }
        }
        val result = BooleanArray(frame.pixels.size)
        for (y in 0 until frame.height) {
            check()
            val sy = ((y + .5f - top) / pitch - .5f).coerceIn(0f, n - 1f)
            val row = sy.toInt() * n
            val below = min(row + n, n * (n - 1))
            for (x in 0 until frame.width) {
                val sx = ((x + .5f - left) / pitch - .5f).coerceIn(0f, n - 1f)
                val a = sx.toInt()
                val b = min(a + 1, n - 1)
                fun line(offset: Int) = (if (connected[offset + a]) 1f - (sx - a) else 0f) +
                    (if (connected[offset + b]) sx - a else 0f)
                val f = sy - sy.toInt()
                result[y * frame.width + x] = line(row) * (1f - f) + line(below) * f >= .5f
            }
        }
        return result
    }

    fun extract(source: Raster, faces: List<Face>, check: () -> Unit): List<Portrait> {
        val segmenter = runCatching { context.model("selfie") }.getOrNull()
        return segmenter.use { model ->
            val logits = buffer(256 * 256 * 6 * 4)
            faces.map { face ->
                check()
                val side = face.size * 2.15f
                val left = face.x - side / 2
                val top = face.y - side * .60f
                val rgb = IntArray(256 * 256)
                val input = source.sample(left, top, side, 256, rgb)
                val mask = BooleanArray(rgb.size)
                val ok = if (model == null) false else try {
                    logits.clear()
                    model.run(input, logits)
                    for (i in mask.indices) {
                        var label = 0
                        for (c in 1..5) {
                            if (logits.getFloat((i * 6 + c) * 4) > logits.getFloat((i * 6 + label) * 4)) label = c
                        }
                        if (label != 1 && label != 3) continue
                        val x = left + (i % 256 + .5f) * side / 256
                        val y = top + (i / 256 + .5f) * side / 256
                        if (x < 0 || y < 0 || x >= source.width || y >= source.height) continue
                        val distance = hypot(x - face.x, y - face.y) / face.size
                        mask[i] = faces.none {
                            it != face && hypot(x - it.x, y - it.y) / it.size < distance
                        }
                    }
                    connectedHead(mask)
                } catch (e: CancellationException) {
                    throw e
                } catch (_: RuntimeException) { false }
                if (!ok) {
                    for (i in mask.indices) {
                        val x = i % 256
                        val y = i / 256
                        val dx = (x - 128) / 66f
                        val dy = (y - 136) / 85f
                        mask[i] = dx * dx + dy * dy < 1 &&
                            left + x * side / 256 in 0f..(source.width - 1f) && top + y * side / 256 in 0f..(source.height - 1f)
                    }
                }
                Portrait(Raster(256, 256, rgb), mask)
            }
        }
    }

    // Keep only the connected head around this face. Reject empty or implausibly large masks.
    private fun connectedHead(mask: BooleanArray): Boolean {
        val center = 153 * 256 + 128
        val seed = if (mask[center]) center else mask.indices.filter { mask[it] }.minByOrNull {
            abs(it % 256 - 128) + abs(it / 256 - 153)
        } ?: return false
        if (abs(seed % 256 - 128) + abs(seed / 256 - 153) > 30) return false
        val queue = IntArray(mask.size)
        var size = 0
        fun visit(i: Int) {
            if (i in mask.indices && mask[i]) {
                mask[i] = false
                queue[size++] = i
            }
        }
        visit(seed)
        var start = 0
        while (start < size) {
            val i = queue[start++]
            if (i % 256 > 0) visit(i - 1)
            if (i % 256 < 255) visit(i + 1)
            visit(i - 256)
            visit(i + 256)
        }
        if (size !in 4800..53000) return false
        mask.fill(false)
        for (i in 0 until size) mask[queue[i]] = true
        return true
    }
}
