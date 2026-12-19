package pechek.turbo.printer

import android.content.Context
import android.graphics.BitmapFactory
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import pechek.turbo.R
import pechek.turbo.imageprocessing.ImageProcessor
import pechek.turbo.imageprocessing.PrintPreset
import pechek.turbo.imageprocessing.Raster
import pechek.turbo.receiptrenderer.PrintSpec
import pechek.turbo.receipt.ReceiptLayout
import pechek.turbo.receipt.composeTicket
import pechek.turbo.receipt.MAX_TICKET_ROWS
import pechek.turbo.settings.PhotoAspect
import pechek.turbo.settings.StyleSettings
import pechek.turbo.storage.BitmapCodec
import java.io.File

internal fun PrinterProfile.printSpec(aspect: PhotoAspect) = PrintSpec(
    printWidth = imageWidth,
    aspectWidth = aspect.width,
    aspectHeight = aspect.height,
    marginLeft = dots(sideMm),
    marginRight = dots(rightMargin),
    marginTop = dots(topMm),
    marginBottom = dots(bottomMm),
)

internal fun renderPrintPhoto(
    source: Raster, spec: PrintSpec, preset: PrintPreset, style: StyleSettings, check: () -> Unit,
): Raster {
    val scaled = ImageProcessor.cropResize(source, spec.printWidth, spec.printHeight, check)
    val gray = ImageProcessor.grayscale(scaled, check)
    val photo = if (preset == PrintPreset.POSTER) {
        pechek.turbo.poster.posterScreen(ImageProcessor.correct(gray, style.filter, check), style.poster.pitch, check)
    } else ImageProcessor.renderPreset(gray, preset, style.filter, check)
    if (style.invert) {
        for (index in photo.pixels.indices) {
            photo.pixels[index] = if (photo.pixels[index] == ImageProcessor.BLACK) ImageProcessor.WHITE else ImageProcessor.BLACK
        }
    }
    return photo
}

class PrintRenderer(private val context: Context) {
    suspend fun render(
        file: File?,
        profile: PrinterProfile,
        aspect: PhotoAspect,
        preset: PrintPreset,
        style: StyleSettings,
        receipt: ReceiptLayout = ReceiptLayout(),
        fortune: String? = null,
        paperSeed: Int = 0,
    ): Raster {
        val spec = profile.printSpec(aspect)
        val photo = preparePhoto(file, spec, preset, style, paperSeed)
        return withContext(Dispatchers.Default) {
            composeTicket(context, photo, spec, profile, receipt, fortune) { ensureActive() }
        }
    }

    internal suspend fun preparePhoto(file: File?, spec: PrintSpec, preset: PrintPreset, style: StyleSettings, seed: Int = 0): Raster {
        val source = withContext(Dispatchers.IO) {
            if (file == null) samplePhoto() else BitmapCodec.decode(file, applyExif = true)
        }
        return withContext(Dispatchers.Default) {
            if (preset == PrintPreset.POSTER) {
                poster.render(source, spec, style, seed, file == null) { ensureActive() }
            } else if (preset == PrintPreset.NEWSPAPER) {
                newspaper.render(source, spec, style, seed, file == null) { ensureActive() }
            } else renderPrintPhoto(source, spec, preset, style) { ensureActive() }
        }
    }

    private val poster = pechek.turbo.poster.Poster(context)
    private val newspaper = pechek.turbo.newspaper.Newspaper(context)

    private fun samplePhoto(): Raster {
        val bitmap = BitmapFactory.decodeResource(context.resources, R.drawable.test_photo)
        return try {
            val pixels = IntArray(bitmap.width * bitmap.height)
            bitmap.getPixels(pixels, 0, bitmap.width, 0, 0, bitmap.width, bitmap.height)
            Raster(bitmap.width, bitmap.height, pixels)
        } finally {
            bitmap.recycle()
        }
    }
}

internal data class PackedRaster(val width: Int, val height: Int, val bytes: ByteArray) {
    val rowBytes = (width + 7) / 8

    init {
        require(width in 1..1024 && height in 1..MAX_TICKET_ROWS && rowBytes * height == bytes.size)
    }

    companion object {
        fun from(raster: Raster): PackedRaster {
            val stride = (raster.width + 7) / 8
            val data = ByteArray(stride * raster.height)
            for (y in 0 until raster.height) {
                for (x in 0 until raster.width) {
                    if (raster.pixels[y * raster.width + x] == ImageProcessor.BLACK) {
                        val index = y * stride + x / 8
                        data[index] = (data[index].toInt() or (0x80 ushr (x % 8))).toByte()
                    }
                }
            }
            return PackedRaster(raster.width, raster.height, data)
        }
    }
}
