package pechek.turbo.printer

import pechek.turbo.imageprocessing.ImageProcessor
import pechek.turbo.imageprocessing.Raster

// The top ruler spans the entire configured print head. The lower bar shows the photo area.
// Draw straight into the dot grid so the test is independent of every style and receipt setting.
internal fun calibrationTicket(profile: PrinterProfile): Raster {
    val width = profile.dotWidth
    val height = profile.dots(18)
    val pixels = IntArray(width * height) { ImageProcessor.WHITE }
    val stroke = maxOf(1, profile.dots(1) / 5)
    fun bar(x: Int, y: Int, w: Int, h: Int) {
        for (row in y until y + h) {
            pixels.fill(ImageProcessor.BLACK, row * width + x, row * width + x + w)
        }
    }
    val unit = maxOf(1, profile.dots(1) / 2)
    val digits = listOf("75557", "26227", "71747", "71717", "55711", "74717", "74757", "71111", "75757", "75717")
    fun label(value: Int, x: Int) {
        val text = value.toString()
        val size = (text.length * 4 - 1) * unit
        if (x + size / 2 >= width) return
        val start = maxOf(0, x - size / 2)
        text.forEachIndexed { index, c ->
            digits[c.digitToInt()].forEachIndexed { y, bits ->
                for (col in 0..2) if (bits.digitToInt() and (4 shr col) != 0) {
                    bar(start + (index * 4 + col) * unit, profile.dots(7) + y * unit, unit, unit)
                }
            }
        }
    }
    val top = profile.dots(2)
    bar(0, top, width, stroke)
    for (mm in 0..profile.paperMm) {
        val x = profile.dots(mm)
        if (x >= width - stroke) break
        val tick = when {
            mm % 10 == 0 -> 4
            mm % 5 == 0 -> 3
            else -> 1
        }
        bar(x, top, stroke, profile.dots(tick))
        if (mm % 10 == 0) label(mm, x)
    }
    bar(width - stroke, top, stroke, profile.dots(4))
    val left = profile.dots(profile.sideMm)
    val bottom = profile.dots(12)
    bar(left, bottom, profile.imageWidth, stroke)
    bar(left, bottom, stroke, profile.dots(3))
    bar(left + profile.imageWidth - stroke, bottom, stroke, profile.dots(3))
    return Raster(width, height, pixels)
}
