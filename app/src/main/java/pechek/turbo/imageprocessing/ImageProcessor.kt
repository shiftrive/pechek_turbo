package pechek.turbo.imageprocessing

import kotlin.math.floor
import kotlin.math.pow
import kotlin.math.roundToInt

/** An opaque ARGB raster. Processing has no dependency on Android. */
data class Raster(val width: Int, val height: Int, val pixels: IntArray) {
    init {
        require(width > 0 && height > 0)
        require(width.toLong() * height == pixels.size.toLong())
    }
}

data class GrayImage(val width: Int, val height: Int, val values: FloatArray) {
    init { require(width > 0 && height > 0 && width.toLong() * height == values.size.toLong()) }
}

enum class DitherAlgorithm { FLOYD_STEINBERG, BAYER, ATKINSON, THRESHOLD, ASCII }

enum class AsciiAlphabet { MIXED, ALPHANUMERIC, PUNCTUATION }

data class ProcessingSettings(
    val brightness: Float = 0.03f,
    val contrast: Float = 1.15f,
    val gamma: Float = 1.0f,
    val algorithm: DitherAlgorithm = DitherAlgorithm.FLOYD_STEINBERG,
    val threshold: Float = 127.5f,
    val asciiScale: Int = 1,
    val asciiContours: Float = 1f,
    val asciiAlphabet: AsciiAlphabet = AsciiAlphabet.MIXED,
) {
    init {
        require(brightness.isFinite() && brightness in -1f..1f)
        require(contrast.isFinite() && contrast in 0f..3f)
        require(gamma.isFinite() && gamma in 0.1f..5f)
        require(asciiScale in 1..3 && asciiContours in 0f..2f)
        require(threshold.isFinite() && threshold in 0f..255f)
    }
}

object ImageProcessor {
    const val BLACK: Int = -0x1000000
    const val WHITE: Int = -1

    fun grayscale(image: Raster, checkCancelled: () -> Unit = {}): GrayImage {
        checkCancelled()
        val values = FloatArray(image.pixels.size)
        for (y in 0 until image.height) {
            checkCancelled()
            for (x in 0 until image.width) {
                val index = y * image.width + x
                val p = image.pixels[index]
                // Composite transparency onto white before converting perceived luminance.
                val a = (p ushr 24) / 255f
                val luminance = 0.2126f * ((p ushr 16) and 255) +
                    0.7152f * ((p ushr 8) and 255) + 0.0722f * (p and 255)
                values[index] = luminance * a + 255f * (1f - a)
            }
        }
        checkCancelled()
        return GrayImage(image.width, image.height, values)
    }

    fun correct(image: GrayImage, settings: ProcessingSettings, checkCancelled: () -> Unit = {}): GrayImage {
        checkCancelled()
        val values = FloatArray(image.values.size)
        val inverseGamma = 1f / settings.gamma
        val neutralGamma = settings.gamma == 1f
        for (y in 0 until image.height) {
            checkCancelled()
            for (x in 0 until image.width) {
                val i = y * image.width + x
                val normalized = ((image.values[i] / 255f - 0.5f) * settings.contrast +
                    0.5f + settings.brightness).coerceIn(0f, 1f)
                values[i] = (if (neutralGamma) normalized else normalized.pow(inverseGamma)) * 255f
            }
        }
        checkCancelled()
        return GrayImage(image.width, image.height, values)
    }

    fun threshold(image: GrayImage, level: Float = 127.5f, checkCancelled: () -> Unit = {}): Raster {
        require(level.isFinite() && level in 0f..255f)
        checkCancelled()
        val output = IntArray(image.values.size)
        for (y in 0 until image.height) {
            checkCancelled()
            for (x in 0 until image.width) {
                val i = y * image.width + x
                output[i] = if (image.values[i] >= level) WHITE else BLACK
            }
        }
        checkCancelled()
        return Raster(image.width, image.height, output)
    }

    /** Serpentine Floyd–Steinberg; input stays intact for repeated edits. */
    fun floydSteinberg(image: GrayImage, checkCancelled: () -> Unit = {}): Raster {
        checkCancelled()
        return floydSteinbergInPlace(image.width, image.height, image.values.copyOf(), checkCancelled)
    }

    private fun floydSteinbergInPlace(w: Int, h: Int, values: FloatArray, checkCancelled: () -> Unit): Raster {
        val output = IntArray(values.size)
        for (y in 0 until h) {
            checkCancelled()
            val direction = if (y % 2 == 0) 1 else -1
            val xs = if (direction == 1) 0 until w else w - 1 downTo 0
            for (x in xs) {
                val index = y * w + x
                val old = values[index]
                val white = old >= 127.5f
                output[index] = if (white) WHITE else BLACK
                val error = old - if (white) 255f else 0f
                fun distribute(dx: Int, dy: Int, weight: Float) {
                    val nx = x + dx
                    val ny = y + dy
                    if (nx in 0 until w && ny < h) values[ny * w + nx] += error * weight
                }
                distribute(direction, 0, 7f / 16f)
                distribute(-direction, 1, 3f / 16f)
                distribute(0, 1, 5f / 16f)
                distribute(direction, 1, 1f / 16f)
            }
        }
        checkCancelled()
        return Raster(w, h, output)
    }

    /** Classic left-to-right Atkinson: six neighbours receive 1/8 of the error each. */
    fun atkinson(image: GrayImage, checkCancelled: () -> Unit = {}): Raster {
        checkCancelled()
        return atkinsonInPlace(image.width, image.height, image.values.copyOf(), checkCancelled)
    }

    private fun atkinsonInPlace(w: Int, h: Int, values: FloatArray, checkCancelled: () -> Unit): Raster {
        val output = IntArray(values.size)
        for (y in 0 until h) {
            checkCancelled()
            for (x in 0 until w) {
                val index = y * w + x
                val old = values[index]
                val white = old >= 127.5f
                output[index] = if (white) WHITE else BLACK
                val error = (old - if (white) 255f else 0f) / 8f
                if (x + 1 < w) values[index + 1] += error
                if (x + 2 < w) values[index + 2] += error
                if (y + 1 < h) {
                    if (x > 0) values[index + w - 1] += error
                    values[index + w] += error
                    if (x + 1 < w) values[index + w + 1] += error
                }
                if (y + 2 < h) values[index + 2 * w] += error
            }
        }
        checkCancelled()
        return Raster(w, h, output)
    }

    private val bayer4 = intArrayOf(0, 8, 2, 10, 12, 4, 14, 6, 3, 11, 1, 9, 15, 7, 13, 5)

    fun bayer(image: GrayImage, checkCancelled: () -> Unit = {}): Raster {
        checkCancelled()
        val output = IntArray(image.values.size)
        for (y in 0 until image.height) {
            checkCancelled()
            for (x in 0 until image.width) {
                val i = y * image.width + x
                val threshold = (bayer4[(y % 4) * 4 + x % 4] + 0.5f) * 255f / 16f
                output[i] = if (image.values[i] >= threshold) WHITE else BLACK
            }
        }
        checkCancelled()
        return Raster(image.width, image.height, output)
    }

    fun process(prepared: GrayImage, settings: ProcessingSettings, checkCancelled: () -> Unit = {}): Raster {
        val corrected = correct(prepared, settings, checkCancelled)
        checkCancelled()
        // Only this newly allocated correction buffer is mutated; prepared stays reusable.
        return when (settings.algorithm) {
            DitherAlgorithm.FLOYD_STEINBERG -> floydSteinbergInPlace(corrected.width, corrected.height, corrected.values, checkCancelled)
            DitherAlgorithm.BAYER -> bayer(corrected, checkCancelled)
            DitherAlgorithm.ATKINSON -> atkinsonInPlace(corrected.width, corrected.height, corrected.values, checkCancelled)
            DitherAlgorithm.ASCII -> AsciiRenderer.render(corrected, settings, checkCancelled)
            DitherAlgorithm.THRESHOLD -> threshold(corrected, settings.threshold, checkCancelled)
        }
    }

    /** Dither on the preset's logical dot grid, returning a photo at prepared's original size. */
    fun renderPreset(
        prepared: GrayImage,
        preset: PrintPreset,
        settings: ProcessingSettings = preset.defaults,
        checkCancelled: () -> Unit = {},
    ): Raster {
        checkCancelled()
        val scale = if (preset == PrintPreset.ASCII) settings.asciiScale else preset.dotScale
        if (scale == 1) return process(prepared, settings, checkCancelled)
        val width = (prepared.width + scale - 1) / scale
        val height = (prepared.height + scale - 1) / scale
        val values = FloatArray(width * height)
        for (y in 0 until height) {
            checkCancelled()
            for (x in 0 until width) {
                var sum = 0f
                var count = 0
                for (sy in y * scale until minOf((y + 1) * scale, prepared.height)) {
                    for (sx in x * scale until minOf((x + 1) * scale, prepared.width)) {
                        sum += prepared.values[sy * prepared.width + sx]
                        count++
                    }
                }
                values[y * width + x] = sum / count
            }
        }
        val dots = process(GrayImage(width, height, values), settings, checkCancelled)
        checkCancelled()
        val output = IntArray(prepared.values.size)
        for (y in 0 until prepared.height) {
            checkCancelled()
            val sourceRow = (y / scale) * width
            val targetRow = y * prepared.width
            for (x in 0 until width) {
                output.fill(dots.pixels[sourceRow + x], targetRow + x * scale,
                    targetRow + minOf((x + 1) * scale, prepared.width))
            }
        }
        checkCancelled()
        return Raster(prepared.width, prepared.height, output)
    }

    fun fitSize(width: Int, height: Int, maxWidth: Int, maxHeight: Int, checkCancelled: () -> Unit = {}): Pair<Int, Int> {
        require(width > 0 && height > 0 && maxWidth > 0 && maxHeight > 0)
        checkCancelled()
        val ratio = minOf(maxWidth.toDouble() / width, maxHeight.toDouble() / height)
        return maxOf(1, (width * ratio).roundToInt()) to maxOf(1, (height * ratio).roundToInt())
    }

    /** Center crop + bilinear resampling happens before binary dithering. */
    fun cropResize(image: Raster, width: Int, height: Int, checkCancelled: () -> Unit = {}): Raster {
        require(width in 1..4096 && height in 1..8192)
        checkCancelled()
        val scale = minOf(image.width.toDouble() / width, image.height.toDouble() / height)
        val left = (image.width - width * scale) / 2
        val top = (image.height - height * scale) / 2
        val output = IntArray(width * height)
        for (y in 0 until height) {
            checkCancelled()
            for (x in 0 until width) {
                val sx = (left + (x + 0.5) * scale - 0.5).coerceIn(0.0, image.width - 1.0)
                val sy = (top + (y + 0.5) * scale - 0.5).coerceIn(0.0, image.height - 1.0)
                val x0 = floor(sx).toInt()
                val y0 = floor(sy).toInt()
                val x1 = minOf(x0 + 1, image.width - 1)
                val y1 = minOf(y0 + 1, image.height - 1)
                val fx = sx - x0
                val fy = sy - y0
                var pixel = 0
                for (shift in 24 downTo 0 step 8) {
                    fun channel(px: Int, py: Int) = (image.pixels[py * image.width + px] ushr shift) and 255
                    val upper = channel(x0, y0) * (1 - fx) + channel(x1, y0) * fx
                    val lower = channel(x0, y1) * (1 - fx) + channel(x1, y1) * fx
                    pixel = pixel or (((upper * (1 - fy) + lower * fy).roundToInt()) shl shift)
                }
                output[y * width + x] = pixel
            }
        }
        checkCancelled()
        return Raster(width, height, output)
    }
}
