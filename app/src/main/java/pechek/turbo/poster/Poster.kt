package pechek.turbo.poster

import android.content.Context
import androidx.core.graphics.createBitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import pechek.turbo.R
import pechek.turbo.imageprocessing.ImageProcessor
import pechek.turbo.imageprocessing.Raster
import pechek.turbo.newspaper.Portraits
import pechek.turbo.printer.PrinterException
import pechek.turbo.printer.PrinterIssue
import pechek.turbo.receiptrenderer.PrintSpec
import pechek.turbo.settings.StyleSettings
import kotlin.math.min
import kotlin.math.roundToInt

internal class Poster(private val context: Context) {
    private val portraits = Portraits(context)
    // Only the built-in photo may be cached between slider edits.
    private val examples = mutableMapOf<Boolean, Cutout>()

    @Synchronized
    fun render(source: Raster, spec: PrintSpec, style: StyleSettings, seed: Int, sample: Boolean, check: () -> Unit): Raster {
        check()
        val settings = style.poster
        val cutout = examples[settings.headsOnly]?.takeIf { sample } ?: run {
            val ratio = spec.aspectWidth.toFloat() / spec.aspectHeight
            val frame = if (sample) source else ImageProcessor.cropResize(source,
                min(source.width, (source.height * ratio).roundToInt()).coerceAtLeast(1),
                min(source.height, (source.width / ratio).roundToInt()).coerceAtLeast(1), check)
            val faces = portraits.detect(frame, check)
            if (faces.isEmpty()) throw PrinterException(PrinterIssue.NO_FACE)
            val mask = portraits.cutout(frame, faces, settings.headsOnly, check)
            if (mask.none { it }) throw PrinterException(PrinterIssue.NO_FACE)
            Cutout(frame, mask).also { if (sample) examples[settings.headsOnly] = it }
        }
        check()
        val title = lettering(spec.printWidth, spec.printHeight, settings, seed)
        return composePoster(cutout, spec.printWidth, spec.printHeight, title, settings, style.filter, style.invert, seed, check)
    }

    private fun lettering(w: Int, h: Int, settings: PosterSettings, seed: Int): BooleanArray {
        val bitmap = createBitmap(w, h)
        return try {
            val canvas = Canvas(bitmap)
            val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                typeface = context.resources.getFont(if (settings.font == PosterFont.RUBIK)
                    R.font.rubik_mono_one else R.font.montserrat_bold)
                textSize = 128f
                color = Color.BLACK
            }
            for ((word, top, bottom, angle) in settings.headlines(seed)) {
                val path = Path()
                paint.getTextPath(word, 0, word.length, 0f, 0f, path)
                val bounds = RectF()
                path.computeBounds(bounds, true)
                if (bounds.isEmpty) continue
                val inset = headlineInset(w, h, top, bottom, angle)
                val target = RectF(inset, top * h, w - inset, bottom * h)
                val transform = Matrix()
                transform.setRectToRect(bounds, target, Matrix.ScaleToFit.FILL)
                transform.postRotate(angle, target.centerX(), target.centerY())
                path.transform(transform)
                canvas.drawPath(path, paint)
            }
            val row = IntArray(w)
            val result = BooleanArray(w * h)
            for (y in 0 until h) {
                bitmap.getPixels(row, 0, w, 0, y, w, 1)
                for (x in row.indices) result[y * w + x] = Color.alpha(row[x]) >= 128
            }
            result
        } finally { bitmap.recycle() }
    }
}
