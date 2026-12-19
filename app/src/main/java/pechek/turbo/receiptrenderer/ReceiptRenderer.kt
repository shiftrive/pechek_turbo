package pechek.turbo.receiptrenderer

import pechek.turbo.imageprocessing.ImageProcessor
import pechek.turbo.imageprocessing.Raster
import kotlin.math.roundToInt

data class PrintSpec(
    val printWidth: Int = 384,
    val aspectWidth: Int = 3,
    val aspectHeight: Int = 4,
    val marginLeft: Int = 24,
    val marginRight: Int = 24,
    val marginTop: Int = 32,
    val marginBottom: Int = 48,
) {
    init {
        require(printWidth in 48..1024 && aspectWidth in 1..16 && aspectHeight in 1..16)
        require(listOf(marginLeft, marginRight, marginTop, marginBottom).all { it in 0..512 })
        require((printWidth + marginLeft + marginRight).toLong() *
            (printHeight + marginTop + marginBottom) <= 4_000_000)
    }
    val aspectKey get() = aspectWidth to aspectHeight

    fun cropPortrait(source: Raster, check: () -> Unit): Raster {
        val ratio = aspectWidth.toFloat() / aspectHeight
        val w = minOf(source.width, (source.height * ratio).roundToInt()).coerceAtLeast(1)
        val h = minOf(source.height, (source.width / ratio).roundToInt()).coerceAtLeast(1)
        return if (w == source.width && h == source.height) source else ImageProcessor.cropResize(source, w, h, check)
    }

    val printHeight: Int get() = printWidth * aspectHeight / aspectWidth
}

object ReceiptRenderer {
    fun compose(photo: Raster, spec: PrintSpec, checkCancelled: () -> Unit = {}): Raster {
        require(photo.width == spec.printWidth && photo.height == spec.printHeight)
        checkCancelled()
        val width = photo.width + spec.marginLeft + spec.marginRight
        val height = photo.height + spec.marginTop + spec.marginBottom
        val pixels = IntArray(width * height)
        for (y in 0 until height) {
            checkCancelled()
            pixels.fill(ImageProcessor.WHITE, y * width, (y + 1) * width)
            val photoY = y - spec.marginTop
            if (photoY in 0 until photo.height) photo.pixels.copyInto(pixels,
                y * width + spec.marginLeft, photoY * photo.width, (photoY + 1) * photo.width)
        }
        checkCancelled()
        return Raster(width, height, pixels)
    }

}
