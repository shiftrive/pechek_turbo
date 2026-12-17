package pechek.turbo.imageprocessing

import java.util.concurrent.CancellationException
import org.junit.Assert.*
import org.junit.Test

class PrintPresetTest {
    @Test fun stableIdsLabelsAndDefaultsMatchPrintStyles() {
        val expected = listOf(
            ExpectedPreset(PrintPreset.RECEIPT, "receipt", "Чек", 0.03f, 1.15f, 1f, DitherAlgorithm.FLOYD_STEINBERG),
            ExpectedPreset(PrintPreset.SOFT, "soft", "Мягкий", 0.04f, 1f, 1.15f, DitherAlgorithm.FLOYD_STEINBERG),
            ExpectedPreset(PrintPreset.RETRO, "retro", "Ретро", 0.02f, 1.1f, 1f, DitherAlgorithm.ATKINSON),
            ExpectedPreset(PrintPreset.RASTER, "raster", "Растр", 0.02f, 1.1f, 1f, DitherAlgorithm.BAYER),
            ExpectedPreset(PrintPreset.COARSE, "coarse", "Крупный", 0.03f, 1.15f, 1f, DitherAlgorithm.FLOYD_STEINBERG, 2),
            ExpectedPreset(PrintPreset.NEWSPAPER, "newspaper", "Газета", 0.02f, 1.12f, 1f, DitherAlgorithm.FLOYD_STEINBERG),
            ExpectedPreset(PrintPreset.POSTER, "poster", "Афиша", 0.01f, 1.22f, 1f, DitherAlgorithm.FLOYD_STEINBERG),
            ExpectedPreset(PrintPreset.ASCII, "ascii", "ASCII", 0f, 1f, 1f, DitherAlgorithm.ASCII),
            ExpectedPreset(PrintPreset.GRAPHIC, "graphic", "Графика", 0f, 1f, 1f, DitherAlgorithm.THRESHOLD),
        )
        assertEquals(expected.map { it.preset }.toSet(), PrintPreset.entries.toSet())
        assertEquals(expected.size, PrintPreset.entries.map { it.id }.distinct().size)
        for (style in expected) {
            val preset = style.preset
            assertEquals(style.id, preset.id)
            assertEquals(style.label, preset.label)
            assertEquals(style.brightness, preset.defaults.brightness, 0f)
            assertEquals(style.contrast, preset.defaults.contrast, 0f)
            assertEquals(style.gamma, preset.defaults.gamma, 0f)
            assertEquals(style.algorithm, preset.defaults.algorithm)
            assertEquals(style.dotScale, preset.dotScale)
            assertEquals(127.5f, preset.defaults.threshold, 0f)
            assertEquals(preset, PrintPreset.fromId(style.id))
        }
        assertEquals(PrintPreset.RECEIPT, PrintPreset.fromId(null))
        assertEquals(PrintPreset.RECEIPT, PrintPreset.fromId(""))
        assertEquals(PrintPreset.RECEIPT, PrintPreset.fromId("unknown-future-preset"))
    }

    @Test fun stylesProduceDistinctBinaryImagesWithoutChangingThePreparedGray() {
        val source = tonalAndTexturedPattern(64, 64)
        val original = source.values.copyOf()
        val results = PrintPreset.entries.associateWith { preset ->
            ImageProcessor.renderPreset(source, preset).also { result ->
                assertEquals(preset.id, source.width, result.width)
                assertEquals(preset.id, source.height, result.height)
                assertTrue(preset.id, result.pixels.all { it == ImageProcessor.BLACK || it == ImageProcessor.WHITE })
                assertTrue("${preset.id}: missing black", result.pixels.any { it == ImageProcessor.BLACK })
                assertTrue("${preset.id}: missing white", result.pixels.any { it == ImageProcessor.WHITE })
                assertArrayEquals("${preset.id}: changed prepared gray", original, source.values, 0f)
            }
        }
        // The fixture spans the tonal range and includes sub-dot detail, rather than just
        // black/white patches on which all correctly implemented styles could agree.
        for ((index, first) in PrintPreset.entries.withIndex()) {
            for (second in PrintPreset.entries.drop(index + 1)) {
                val firstPixels = results.getValue(first).pixels
                val secondPixels = results.getValue(second).pixels
                val differences = firstPixels.indices.count { firstPixels[it] != secondPixels[it] }
                assertTrue("${first.id} and ${second.id} should differ on the tonal/textured fixture", differences > 0)
            }
        }
        for (preset in PrintPreset.entries) {
            assertArrayEquals("${preset.id}: rendering must be repeatable", results.getValue(preset).pixels,
                ImageProcessor.renderPreset(source, preset).pixels)
        }
    }

    @Test fun asciiKeepsOppositeDiagonalStrokesAtTheSameBrightness() {
        for (rows in listOf("112488", "884211")) {
            val values = FloatArray(35) { i ->
                val x = i % 5
                val y = i / 5
                if (y < 6 && x < 4 && rows[y].digitToInt(16) and (8 shr x) != 0) 0f else 255f
            }
            val result = ImageProcessor.renderPreset(GrayImage(5, 7, values), PrintPreset.ASCII)
            assertArrayEquals(values.map { if (it == 0f) ImageProcessor.BLACK else ImageProcessor.WHITE }.toIntArray(), result.pixels)
        }
    }

    @Test fun asciiPreservesSolidTonesThroughPartialEdgeCells() {
        for (value in listOf(0f, 255f)) {
            val image = GrayImage(13, 9, FloatArray(117) { value })
            val result = ImageProcessor.renderPreset(image, PrintPreset.ASCII)
            assertArrayEquals(IntArray(117) { if (value == 0f) ImageProcessor.BLACK else ImageProcessor.WHITE }, result.pixels)
        }
    }

    @Test fun asciiControlsChangeThePrintedRasterAtFixedOutputSize() {
        val source = tonalAndTexturedPattern(127, 93)
        val preset = PrintPreset.ASCII
        fun render(settings: ProcessingSettings) = ImageProcessor.renderPreset(source, preset, settings)
        val original = render(preset.defaults)
        val toneOnly = render(preset.defaults.copy(asciiContours = 0f))
        assertFalse(original.pixels.contentEquals(toneOnly.pixels))
        for (alphabet in AsciiAlphabet.entries.filter { it != AsciiAlphabet.MIXED }) {
            assertFalse(original.pixels.contentEquals(render(preset.defaults.copy(asciiAlphabet = alphabet)).pixels))
        }
        for (scale in 2..3) {
            val result = render(preset.defaults.copy(asciiScale = scale))
            assertEquals(source.width, result.width)
            assertEquals(source.height, result.height)
            assertFalse(original.pixels.contentEquals(result.pixels))
            for (y in 0 until result.height) for (x in 0 until result.width) {
                assertEquals(result.pixels[(y / scale * scale) * result.width + x / scale * scale],
                    result.pixels[y * result.width + x])
            }
        }
    }

    @Test fun graphicUsesTheExactMidpointThreshold() {
        val source = GrayImage(5, 1, floatArrayOf(0f, 127.49f, 127.5f, 127.51f, 255f))
        assertArrayEquals(intArrayOf(ImageProcessor.BLACK, ImageProcessor.BLACK,
            ImageProcessor.WHITE, ImageProcessor.WHITE, ImageProcessor.WHITE),
            ImageProcessor.renderPreset(source, PrintPreset.GRAPHIC).pixels)
    }

    @Test fun coarseAveragesGrayBeforeDitheringAndRestoresTheOriginalSize() {
        // The first 2x2 block averages to 191.25: it must become white even though
        // its top-left pixel is black. The second block is entirely black.
        val source = GrayImage(4, 2, floatArrayOf(0f, 255f, 0f, 0f, 255f, 255f, 0f, 0f))
        val neutral = PrintPreset.COARSE.defaults.copy(brightness = 0f, contrast = 1f, gamma = 1f)
        val result = ImageProcessor.renderPreset(source, PrintPreset.COARSE, neutral)
        assertEquals(4, result.width)
        assertEquals(2, result.height)
        assertArrayEquals(intArrayOf(ImageProcessor.WHITE, ImageProcessor.WHITE, ImageProcessor.BLACK, ImageProcessor.BLACK,
            ImageProcessor.WHITE, ImageProcessor.WHITE, ImageProcessor.BLACK, ImageProcessor.BLACK), result.pixels)
    }

    @Test fun coarseKeepsEveryLogicalDotAsAnIdenticalTwoByTwoBlock() {
        val result = ImageProcessor.renderPreset(tonalAndTexturedPattern(64, 48), PrintPreset.COARSE)
        assertEquals(64, result.width)
        assertEquals(48, result.height)
        for (y in 0 until result.height step 2) for (x in 0 until result.width step 2) {
            val pixel = result.pixels[y * result.width + x]
            assertEquals(pixel, result.pixels[y * result.width + x + 1])
            assertEquals(pixel, result.pixels[(y + 1) * result.width + x])
            assertEquals(pixel, result.pixels[(y + 1) * result.width + x + 1])
        }
    }

    @Test fun eachStylePropagatesCancellationBeforeAndDuringWorkWithoutChangingInput() {
        val source = tonalAndTexturedPattern(128, 128)
        val original = source.values.copyOf()
        for (preset in PrintPreset.entries) for (cancelAt in listOf(1, 5)) {
            val cancellation = CancellationException("${preset.id}: cancellation at checkpoint $cancelAt")
            var checkpoints = 0
            val thrown = assertThrows(CancellationException::class.java) {
                ImageProcessor.renderPreset(source, preset, checkCancelled = {
                    checkpoints++
                    if (checkpoints == cancelAt) throw cancellation
                })
            }
            assertSame(cancellation, thrown)
            assertEquals(cancelAt, checkpoints)
            assertArrayEquals("${preset.id}: cancelled rendering changed prepared gray", original, source.values, 0f)
        }
    }

    private fun tonalAndTexturedPattern(width: Int, height: Int): GrayImage =
        GrayImage(width, height, FloatArray(width * height) { index ->
            val x = index % width
            val y = index / width
            val gradient = x * 255f / (width - 1)
            val texture = ((x * 17 + y * 29) % 47 - 23) * 1.4f
            (gradient + texture).coerceIn(0f, 255f)
        })

    private data class ExpectedPreset(
        val preset: PrintPreset,
        val id: String,
        val label: String,
        val brightness: Float,
        val contrast: Float,
        val gamma: Float,
        val algorithm: DitherAlgorithm,
        val dotScale: Int = 1,
    )
}
