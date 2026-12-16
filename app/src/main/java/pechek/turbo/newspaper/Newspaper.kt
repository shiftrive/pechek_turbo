package pechek.turbo.newspaper

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Typeface
import pechek.turbo.imageprocessing.renderStyle
import pechek.turbo.imageprocessing.ImageProcessor
import pechek.turbo.imageprocessing.PrintPreset
import pechek.turbo.imageprocessing.Raster
import pechek.turbo.printer.PrinterException
import pechek.turbo.printer.PrinterIssue
import pechek.turbo.receipt.MAX_TICKET_ROWS
import pechek.turbo.receiptrenderer.PrintSpec
import pechek.turbo.settings.StyleSettings
import pechek.turbo.storage.BitmapCodec
import kotlin.math.*

internal class Newspaper(context: Context) {
    private val portraits = Portraits(context)
    // Only the bundled owner preview can be reused across edits.
    private var sampleHeads: List<Portrait>? = null

    @Synchronized
    fun render(source: Raster, spec: PrintSpec, style: StyleSettings, seed: Int, sample: Boolean, preset: PrintPreset = PrintPreset.NEWSPAPER, check: () -> Unit): Raster {
        check()
        val heads = sampleHeads?.takeIf { sample } ?: run {
            val ratio = spec.aspectWidth.toFloat() / spec.aspectHeight
            val frame = if (sample) source else ImageProcessor.cropResize(source,
                min(source.width, (source.height * ratio).roundToInt()),
                min(source.height, (source.width / ratio).roundToInt()), check)
            val faces = portraits.detect(frame, check)
            if (faces.isEmpty()) throw PrinterException(PrinterIssue.NO_FACE)
            require(pageHeight(spec, faces.size) + spec.marginTop + spec.marginBottom <= MAX_TICKET_ROWS)
            portraits.extract(frame, faces, check).also { if (sample) sampleHeads = it }
        }
        return layout(heads, spec, style, seed, preset, check)
    }
}

private fun pageHeight(spec: PrintSpec, count: Int): Int {
    val rows = max(2, (count + 1) / 2)
    return max(spec.printHeight, (spec.printWidth * (.25f + .54f * rows)).roundToInt())
}

private data class Placement(val x: Float, val y: Float, val size: Float)

private fun placement(i: Int, count: Int, width: Int, height: Int): Placement {
    val h = height.toFloat() / width
    return when (count) {
        1 -> Placement(.5f, h / 2, .78f)
        2 -> if (i == 0) Placement(.32f, h * .285f, .56f) else Placement(.68f, h * .715f, .56f)
        3 -> if (i == 0) Placement(.5f, h * .285f, .53f)
            else Placement(if (i == 1) .27f else .73f, h * .71f, .44f)
        else -> {
            val row = i / 2
            val x = if (i == count - 1 && count % 2 == 1) .5f else if (i % 2 == 0) .26f else .74f
            val y = h * (row + .5f) / ((count + 1) / 2)
            Placement(x, y + if ((row + i) % 2 == 0) -.038f else .038f, .44f)
        }
    }
}

internal fun layout(heads: List<Portrait>, spec: PrintSpec, style: StyleSettings, seed: Int, preset: PrintPreset = PrintPreset.NEWSPAPER, check: () -> Unit): Raster {
    val width = spec.printWidth
    val height = pageHeight(spec, heads.size)
    require(heads.isNotEmpty() && height <= MAX_TICKET_ROWS)
    val occupied = BooleanArray(width * height)
    val ink = IntArray(occupied.size) { Color.WHITE }
    for ((i, head) in heads.withIndex()) {
        check()
        val p = placement(i, heads.size, width, height)
        val n = head.rgb.width
        var x0 = n
        var y0 = n
        var x1 = 0
        var y1 = 0
        for (j in head.mask.indices) if (head.mask[j]) {
            x0 = min(x0, j % n)
            x1 = max(x1, j % n)
            y0 = min(y0, j / n)
            y1 = max(y1, j / n)
        }
        val side = max(x1 - x0, y1 - y0) + 1
        val size = (p.size * width).roundToInt()
        val left = (p.x * width - size / 2f).roundToInt()
        val top = (p.y * width - size / 2f).roundToInt()
        val rgb = IntArray(size * size) { Color.WHITE }
        for (y in 0 until size) for (x in 0 until size) {
            val sx = (x0 + x1 + 1 - side) / 2 + x * side / size
            val sy = (y0 + y1 + 1 - side) / 2 + y * side / size
            if (sx !in 0 until n || sy !in 0 until n || !head.mask[sy * n + sx]) continue
            occupied[(top + y) * width + left + x] = true
            rgb[y * size + x] = head.rgb.pixels[sy * n + sx]
        }
        // Dither each portrait exactly once at the head's final dot pitch.
        val gray = ImageProcessor.grayscale(Raster(size, size, rgb), check)
        val dots = renderStyle(gray, preset, style, check)
        for (y in 0 until size) for (x in 0 until size) {
            val index = (top + y) * width + left + x
            if (occupied[index]) ink[index] = dots.pixels[y * size + x]
        }
    }
    val page = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
    page.setPixels(ink, 0, width, 0, 0, width, height)
    return try {
        flowText(Canvas(page), occupied, style, Stories.text(seed), check)
        BitmapCodec.toRaster(page).also { out ->
            for (i in out.pixels.indices) out.pixels[i] = if (Color.red(out.pixels[i]) < 160) Color.BLACK else Color.WHITE
        }
    } finally { page.recycle() }
}

private fun flowText(canvas: Canvas, occupied: BooleanArray, style: StyleSettings, story: String, check: () -> Unit) {
    val width = canvas.width
    val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        typeface = Typeface.create("serif", Typeface.NORMAL)
        color = Color.BLACK
        textSize = min(style.fontDots.toFloat(), width / 5f)
    }
    val metrics = paint.fontMetricsInt
    val line = metrics.descent - metrics.ascent + 1
    val gap = style.gapDots
    val columns = if (width >= paint.textSize * 10) 2 else 1
    val gutter = if (columns == 2) max(6, style.fontDots / 2) else 0
    val column = (width - gutter) / columns
    var start = 0
    val blocked = BooleanArray(width)
    for (c in 0 until columns) {
        val left = c * (column + gutter)
        val right = left + column
        for (y in 1..canvas.height - line step line) {
            check()
            blocked.fill(false)
            // Exclude the union of the silhouette over the full line, including ascenders and descenders.
            for (row in max(0, y - gap) until min(canvas.height, y + line + gap)) {
                for (x in max(0, left - gap) until min(width, right + gap)) {
                    if (occupied[row * width + x]) blocked[x] = true
                }
            }
            var x = left
            if (left > 0 && (left - gap).coerceAtLeast(0).until(left).any { blocked[it] }) x += gap
            while (x < right) {
                if (blocked[x]) { x++; continue }
                val from = x
                while (x < right && !blocked[x]) x++
                val a = from + (if (from > left) gap else 0) + 1
                val b = x - (if (x < right || (right until min(width, right + gap)).any { blocked[it] }) gap else 0) - 1
                if (b - a < paint.textSize * 1.6f) continue
                if (start >= story.length) start = 0
                var end = start + paint.breakText(story, start, story.length, true, (b - a).toFloat(), null)
                if (end < story.length && story[end] != ' ') {
                    val space = story.lastIndexOf(' ', end)
                    if (space > start + (end - start) / 2) end = space
                }
                canvas.drawText(story, start, end, a.toFloat(), (y - metrics.ascent).toFloat(), paint)
                start = end
                while (start < story.length && story[start] == ' ') start++
            }
        }
    }
}
