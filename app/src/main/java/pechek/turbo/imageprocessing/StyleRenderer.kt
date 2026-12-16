package pechek.turbo.imageprocessing

import pechek.turbo.settings.Blend
import pechek.turbo.settings.Effect
import pechek.turbo.settings.Step
import pechek.turbo.settings.StyleSettings
import kotlin.math.abs
import kotlin.math.roundToInt
import kotlin.math.sin

// Stable screen coordinates make a live view, a test print and a retry agree.
private fun noise(x: Int, y: Int): Int {
    var hash = x * 73856093 xor (y * 19349663)
    hash = (hash xor (hash ushr 16)) * 0x45d9f3b
    return (hash xor (hash ushr 16)) and 255
}

private fun applyStep(input: GrayImage, step: Step, check: () -> Unit): GrayImage {
    val w = input.width
    val h = input.height
    val src = input.values
    val dst = FloatArray(src.size)
    val power = step.strength * .01f
    val distance = maxOf(1, (w * .085f * power).roundToInt())
    val spacing = maxOf(3, w / 68)
    val bands = maxOf(2, h / 17)
    val levels = 3 + ((1 - power) * 5).roundToInt()
    fun at(x: Int, y: Int) = src[y.coerceIn(0, h - 1) * w + x.coerceIn(0, w - 1)]
    for (y in 0 until h) {
        check()
        val offset = when (step.effect) {
            Effect.SLICE -> ((noise(y / bands, 18) - 128) * distance / 128)
            Effect.WAVE -> (sin(y * 22.0 / h) * distance).roundToInt()
            else -> 0
        }
        for (x in 0 until w) {
            val i = y * w + x
            val v = src[i]
            val target = when (step.effect) {
                Effect.OUTLINE -> {
                    val dx = at(x + 1, y) - at(x - 1, y)
                    val dy = at(x, y + 1) - at(x, y - 1)
                    255f - (abs(dx) + abs(dy)) * 3.4f
                }
                Effect.HATCH -> {
                    val line = (x + y) % spacing
                    val cross = (x - y + h) % spacing
                    if (line < (255f - v) * spacing / 300f || (v < 112 && cross == 0)) 0f else 255f
                }
                Effect.ECHO -> minOf(v, at(x - distance, y) * .75f + 63.75f,
                    at(x + distance * 2, y) * .48f + 132.6f)
                Effect.SLICE, Effect.WAVE -> at(x + offset, y)
                Effect.GRAIN -> v + noise(x, y) - 128f
                Effect.POSTER -> (v * levels / 255f).roundToInt() * 255f / levels
                Effect.RELIEF -> 132f + (v - at(x - 2, y - 2)) * 2.8f
                Effect.SOLAR -> 255f - abs(2 * v - 255f)
                Effect.MIRROR -> at(minOf(x, w - 1 - x), y)
            }
            val mix = if (step.effect == Effect.SLICE || step.effect == Effect.WAVE) 1f else power
            dst[i] = v + (target.coerceIn(0f, 255f) - v) * mix
        }
    }
    return GrayImage(w, h, dst)
}

internal fun renderStyle(input: GrayImage, preset: PrintPreset, style: StyleSettings, check: () -> Unit): Raster {
    val recipe = style.recipe
    var gray = input
    for (step in recipe.steps) if (step.enabled) gray = applyStep(gray, step, check)
    val first = ImageProcessor.renderPreset(gray, preset, style.filter, check)
    val layer = recipe.second
    if (layer == null && !style.invert) return first
    // Both screens use the same continuous-tone image. Never dither a binary print a second time.
    val second = layer?.let { ImageProcessor.renderPreset(gray, it.preset, it.filter, check) }
    val w = gray.width
    val h = gray.height
    val share = recipe.share * .01f
    val pitch = maxOf(8, w / 9)
    for (y in 0 until h) {
        check()
        val v = (y + .5f) / h
        for (x in 0 until w) {
            val i = y * w + x
            val u = (x + .5f) / w
            val other = second != null && when (recipe.blend) {
                Blend.DIAGONAL -> (u + v) * .5f < share
                Blend.STRIPS -> (x + y / 3) % pitch < pitch * share
                Blend.SHADOWS -> gray.values[i] < share * 255
                Blend.CENTER -> (u - .5f) * (u - .5f) + (v - .5f) * (v - .5f) < share * .32f
                Blend.LEFT -> u < share
                Blend.SCATTER -> noise(x, y) < share * 256
            }
            val pixel = if (other) second!!.pixels[i] else first.pixels[i]
            val invert = if (other) layer!!.invert else style.invert
            first.pixels[i] = if (invert) pixel xor 0x00ffffff else pixel
        }
    }
    return first
}
