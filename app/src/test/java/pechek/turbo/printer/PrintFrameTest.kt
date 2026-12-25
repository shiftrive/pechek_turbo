package pechek.turbo.printer

import pechek.core.renderPrintPhoto
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Test
import pechek.core.imageprocessing.ImageProcessor.BLACK
import pechek.core.imageprocessing.ImageProcessor.WHITE
import pechek.core.imageprocessing.PrintPreset
import pechek.core.imageprocessing.Raster
import pechek.core.receiptrenderer.ReceiptRenderer
import pechek.turbo.settings.PhotoAspect
import pechek.core.settings.StyleSettings

class PrintFrameTest {
    @Test fun fullWidthAndFiveAspectRatios() {
        for (width in listOf(384, 512, 576)) {
            val profile = PrinterProfile(dotWidth = width)
            assertEquals(width, profile.imageWidth)
            assertEquals(listOf(width * 4 / 3, width, width * 16 / 9, width * 3 / 4, width * 9 / 16),
                PhotoAspect.entries.map { profile.printSpec(it).printHeight })
        }
    }

    @Test fun livePhotoAndPaperUseTheSameCropAndDotGrid() {
        val profile = PrinterProfile(dotWidth = 160, sideMm = 1, topMm = 2, bottomMm = 3)
        val preset = PrintPreset.GRAPHIC
        for (aspect in PhotoAspect.entries) {
            val spec = profile.printSpec(aspect)
            val width = spec.printWidth
            val height = spec.printHeight
            // Simulate content outside the camera viewport on each side.
            val sensor = Raster(width + 40, height, IntArray((width + 40) * height) { index ->
                val x = index % (width + 40)
                if (x in 20 until 20 + width / 2) BLACK else WHITE
            })
            val frame = renderPrintPhoto(sensor, spec, preset, StyleSettings(preset.defaults, invert = true)) {}
            val expected = IntArray(width) { if (it < width / 2) WHITE else BLACK }
            val receipt = ReceiptRenderer.compose(frame, spec)
            assertEquals(profile.dotWidth, receipt.width)
            assertEquals(height + spec.marginTop + spec.marginBottom, receipt.height)
            for (y in 0 until height) {
                assertArrayEquals(expected, frame.pixels.copyOfRange(y * width, (y + 1) * width))
                val offset = (y + spec.marginTop) * receipt.width + spec.marginLeft
                assertArrayEquals(expected, receipt.pixels.copyOfRange(offset, offset + width))
            }
        }
    }
}
