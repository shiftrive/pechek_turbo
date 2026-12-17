package pechek.turbo.poster

import pechek.turbo.imageprocessing.GrayImage
import pechek.turbo.imageprocessing.ImageProcessor
import pechek.turbo.imageprocessing.ProcessingSettings
import pechek.turbo.imageprocessing.Raster
import kotlin.math.*

internal data class Cutout(val frame: Raster, val mask: BooleanArray)
internal data class Headline(val text: String, val top: Float, val bottom: Float, val angle: Float)

internal fun PosterSettings.headlines(seed: Int): List<Headline> {
    val word = headline(seed)
    val composition = composition(seed)
    val lines = if (word.length <= 10) listOf(word) else {
        val split = word.indices.filter { word[it] == ' ' && it in 3..word.length - 4 }
            .minByOrNull { abs(it - word.length / 2) } ?: word.length / 2
        listOf(word.take(split).trim(), word.drop(split).trim())
    }
    val start = if (composition == PosterLayout.TILT) .105f else .055f
    val height = if (composition == PosterLayout.COVER) min(.88f, titleHeight * .016f) else titleHeight * .01f
    val count = if (composition == PosterLayout.REPEAT) (95 / titleHeight).coerceIn(2, 4) else 1
    val step = if (count > 1) .89f / count else height
    return buildList {
        repeat(count) { row ->
            for ((i, line) in lines.withIndex()) {
                val y = start + step * (row + i.toFloat() / lines.size)
                add(Headline(line, y, y + step / lines.size * .95f, if (composition == PosterLayout.TILT) -7f else 0f))
            }
        }
    }
}

// Limit the rotated rectangle to the printable area, including tall and wide photo formats.
internal fun headlineInset(w: Int, h: Int, top: Float, bottom: Float, angle: Float): Float {
    if (angle == 0f) return .035f * w
    val radians = abs(angle) * PI / 180
    val halfHeight = (bottom - top) * h / 2
    val center = (top + bottom) * h / 2
    val byWidth = (w * .49 - halfHeight * sin(radians)) / cos(radians)
    val byHeight = (min(center, h - center) - 1 - halfHeight * cos(radians)) / sin(radians)
    return w / 2f - minOf(w * .465, byWidth, byHeight).toFloat().coerceAtLeast(1f)
}

private fun hash(x: Int, y: Int, seed: Int): Int {
    var value = (x * 73856093) xor (y * 19349663) xor seed
    value = (value xor (value ushr 16)) * 0x45d9f3b
    return (value xor (value ushr 16)) and 255
}

// A 45-degree clustered screen. Coordinates are always final print dots.
private class Screen(pitch: Int, width: Int, height: Int) {
    private val wave = FloatArray(width + height) { cos(it * 2 * PI / (pitch * sqrt(2.0))).toFloat() }
    fun ink(x: Int, y: Int, gray: Float): Boolean =
        gray <= 0f || gray < 127.5f + 63.75f * (wave[x + y] + wave[abs(x - y)])
}

internal fun posterScreen(gray: GrayImage, pitch: Int, check: () -> Unit): Raster {
    val screen = Screen(pitch, gray.width, gray.height)
    val dots = IntArray(gray.values.size)
    for (y in 0 until gray.height) {
        check()
        for (x in 0 until gray.width) {
            val i = y * gray.width + x
            dots[i] = if (screen.ink(x, y, gray.values[i])) ImageProcessor.BLACK else ImageProcessor.WHITE
        }
    }
    return Raster(gray.width, gray.height, dots)
}

private data class Placed(val gray: GrayImage, val mask: BooleanArray, val left: Int, val top: Int)

// Scale the foreground before screening. A group uses one common scale and one bounding box.
private fun place(cutout: Cutout, width: Int, height: Int, settings: PosterSettings,
    filter: ProcessingSettings, check: () -> Unit): Placed {
    val (source, mask) = cutout
    require(mask.size == source.pixels.size)
    val stride = source.width
    var x0 = stride
    var x1 = -1
    var y0 = source.height
    var y1 = -1
    for (i in mask.indices) if (mask[i]) {
        x0 = min(x0, i % stride)
        x1 = max(x1, i % stride)
        y0 = min(y0, i / stride)
        y1 = max(y1, i / stride)
    }
    require(x1 >= x0 && y1 >= y0)
    val w = x1 - x0 + 1
    val h = y1 - y0 + 1
    val scale = min(width * .96f / w, height * .93f / h) * (settings.subjectSize / 100f)
    val outW = (w * scale).roundToInt().coerceIn(1, width)
    val outH = (h * scale).roundToInt().coerceIn(1, height)
    val kept = BooleanArray(outW * outH)
    val values = FloatArray(kept.size)
    val original = ImageProcessor.grayscale(source, check)
    for (y in 0 until outH) {
        check()
        val sy = (y0 + (y + .5f) * h / outH - .5f).coerceIn(y0.toFloat(), y1.toFloat())
        val row = sy.toInt() * stride
        val below = min(y1 * stride, row + stride)
        val fy = sy - sy.toInt()
        for (x in 0 until outW) {
            val sx = (x0 + (x + .5f) * w / outW - .5f).coerceIn(x0.toFloat(), x1.toFloat())
            val a = sx.toInt()
            val b = min(a + 1, x1)
            val fx = sx - a
            val i = y * outW + x
            fun sample(offset: Int) = original.values[offset + a] * (1f - fx) + original.values[offset + b] * fx
            values[i] = sample(row) * (1f - fy) + sample(below) * fy
            kept[i] = mask[sy.roundToInt() * stride + sx.roundToInt()]
        }
    }
    val left = (width - outW) * settings.position / 100
    val bottom = if (y1 == source.height - 1 && !settings.headsOnly) height else (height * .94f).roundToInt()
    val top = min(bottom - outH, (height * (.37f - (settings.subjectSize - 70) * .004f)).roundToInt())
    return Placed(ImageProcessor.correct(GrayImage(outW, outH, values), filter, check), kept, left, top.coerceAtLeast(0))
}

internal fun composePoster(cutout: Cutout, width: Int, height: Int, title: BooleanArray,
    settings: PosterSettings, filter: ProcessingSettings, invert: Boolean, seed: Int, check: () -> Unit): Raster {
    require(title.size == width * height)
    val person = place(cutout, width, height, settings, filter, check)
    val screen = Screen(settings.pitch, width, height)
    val ink = IntArray(title.size) { ImageProcessor.WHITE }
    val halo = ByteArray(ink.size) { 100 }
    for (y in 0 until person.gray.height) {
        check()
        for (x in 0 until person.gray.width) {
            if (person.mask[y * person.gray.width + x]) halo[(person.top + y) * width + person.left + x] = 0
        }
    }
    // Distance to the cut edge, capped above the largest selectable white keyline.
    if (settings.outline > 0) {
        for (i in halo.indices) {
            if (i % width > 0) halo[i] = min(halo[i].toInt(), halo[i - 1] + 1).toByte()
            if (i >= width) halo[i] = min(halo[i].toInt(), halo[i - width] + 1).toByte()
        }
        for (i in halo.indices.reversed()) {
            if (i % width < width - 1) halo[i] = min(halo[i].toInt(), halo[i + 1] + 1).toByte()
            if (i + width < halo.size) halo[i] = min(halo[i].toInt(), halo[i + width] + 1).toByte()
        }
    }
    val shift = if (settings.shadow == 0) 0 else settings.outline + max(1, width * settings.shadow / 200)
    for (y in 0 until height) {
        check()
        for (x in 0 until width) {
            val i = y * width + x
            val speck = hash(x, y, seed)
            val dark = when {
                halo[i].toInt() == 0 -> {
                    val tone = person.gray.values[(y - person.top) * person.gray.width + x - person.left]
                    screen.ink(x, y, tone) xor invert
                }
                halo[i] <= settings.outline -> false
                title[i] -> {
                    val distress = hash(x / 4, y / 4, seed xor 37)
                    speck >= settings.wear / 3 && !(distress < settings.wear / 3 && speck < 155)
                }
                shift > 0 && x + shift < width && y >= shift &&
                    halo[(y - shift) * width + x + shift].toInt() == 0 -> screen.ink(x, y, 150f)
                else -> {
                    val u = x.toFloat() / width
                    val v = y.toFloat() / height + u * .16f
                    val edge = hash(x / 9, (v * 34).toInt(), seed) / 255f
                    val brush = v in (.125f + edge * .075f)..(.53f + edge * .09f) &&
                        u < .94f + hash((v * height).toInt(), 3, seed) * .00025f
                    (brush && settings.brush > 0 && speck > 18 && screen.ink(x, y, 255f - settings.brush * 2f)) ||
                        (settings.wear > 0 && speck == 0 && hash(x / 3, y / 3, seed) < settings.wear * 2)
                }
            }
            if (dark) ink[i] = ImageProcessor.BLACK
        }
    }
    return Raster(width, height, ink)
}
