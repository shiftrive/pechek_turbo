package pechek.turbo.printer

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Test
import pechek.turbo.imageprocessing.ImageProcessor
import pechek.turbo.imageprocessing.Raster

class EscPosRasterTest {
    @Test fun packKeepsPrintHeadWidthAndMsbOrder() {
        val pixels = IntArray(24) { ImageProcessor.WHITE }
        for (index in listOf(0, 7, 8, 10, 23)) pixels[index] = ImageProcessor.BLACK
        val packed = PackedRaster.from(Raster(12, 2, pixels))
        assertArrayEquals(byteArrayOf(0x81.toByte(), 0xa0.toByte(), 0, 0x10), packed.bytes)
    }

    @Test fun rasterBandsPreserveEveryRowAndStayBelowTheConfiguredLimit() {
        val packed = PackedRaster(384, 97, ByteArray((384 / 8) * 97) { it.toByte() })
        val bands = imageCommands(packed, PrinterCapabilities(blockBytes = 1024)).toList()
        val reconstructed = bands.flatMap { band ->
            assertArrayEquals(byteArrayOf(0x1d, 0x76, 0x30, 0, 48, 0), band.copyOf(6))
            val rows = band[6].toInt() and 0xff
            assertEquals(8 + rows * 48, band.size)
            check(band.size <= 1024)
            band.drop(8)
        }.toByteArray()
        assertArrayEquals(packed.bytes, reconstructed)
    }

    @Test fun graphicsStoreAndPrintUseTheSameBitImage() {
        val packed = PackedRaster(8, 2, byteArrayOf(0x80.toByte(), 1))
        val commands = imageCommands(packed, PrinterCapabilities(RasterMode.GRAPHICS)).toList()
        assertEquals(2, commands.size)
        assertArrayEquals(byteArrayOf(0x1d, 40, 76, 12, 0, 48, 112, 48, 1, 1, 49, 8, 0, 2, 0),
            commands[0].copyOf(15))
        assertArrayEquals(packed.bytes, commands[0].drop(15).toByteArray())
        assertArrayEquals(byteArrayOf(0x1d, 40, 76, 2, 0, 48, 50), commands[1])
    }
}
