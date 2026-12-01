package pechek.turbo.imageprocessing

import java.util.concurrent.CancellationException
import kotlin.math.pow
import org.junit.Assert.*
import org.junit.Test

class ImageProcessorTest {
    @Test fun grayscaleUsesPerceivedLuminanceAndWhiteTransparency() {
        val input = Raster(5, 1, intArrayOf(0xffff0000.toInt(), 0xff00ff00.toInt(),
            0xff0000ff.toInt(), 0xff000000.toInt(), 0x00000000))
        val gray = ImageProcessor.grayscale(input).values
        assertEquals(54.213f, gray[0], 0.01f)
        assertEquals(182.376f, gray[1], 0.01f)
        assertEquals(18.411f, gray[2], 0.01f)
        assertEquals(0f, gray[3], 0f)
        assertEquals(255f, gray[4], 0f)
    }

    @Test fun correctionHasPredictableBrightnessContrastAndGamma() {
        val image = GrayImage(3, 1, floatArrayOf(0f, 127.5f, 255f))
        val neutral = ProcessingSettings(brightness = 0f, contrast = 1f)
        assertArrayEquals(image.values, ImageProcessor.correct(image, neutral).values, 0.001f)
        assertArrayEquals(floatArrayOf(25.5f, 153f, 255f),
            ImageProcessor.correct(image, neutral.copy(brightness = 0.1f)).values, 0.001f)
        val quartiles = GrayImage(3, 1, floatArrayOf(63.75f, 127.5f, 191.25f))
        assertArrayEquals(floatArrayOf(0f, 127.5f, 255f),
            ImageProcessor.correct(quartiles, neutral.copy(contrast = 2f)).values, 0.001f)
        assertEquals(127.5f, ImageProcessor.correct(GrayImage(1, 1, floatArrayOf(63.75f)),
            neutral.copy(gamma = 2f)).values[0], 0.001f)
    }

    @Test fun floydSteinbergDiffusesErrorAndKeepsSourceIntact() {
        val source = GrayImage(4, 1, floatArrayOf(100f, 100f, 100f, 100f))
        val before = source.values.copyOf()
        assertArrayEquals(intArrayOf(ImageProcessor.BLACK, ImageProcessor.WHITE,
            ImageProcessor.BLACK, ImageProcessor.BLACK), ImageProcessor.floydSteinberg(source).pixels)
        assertArrayEquals(before, source.values, 0f)
    }

    @Test fun floydSteinbergPreservesExtremesAndHalfToneDensity() {
        for (value in listOf(0f, 255f)) {
            val result = ImageProcessor.floydSteinberg(GrayImage(7, 5, FloatArray(35) { value }))
            assertTrue(result.pixels.all { it == if (value == 0f) ImageProcessor.BLACK else ImageProcessor.WHITE })
        }
        val result = ImageProcessor.floydSteinberg(GrayImage(64, 64, FloatArray(4096) { 127.5f }))
        assertEquals(2048, result.pixels.count { it == ImageProcessor.WHITE })
        assertTrue(result.pixels.all { it == ImageProcessor.BLACK || it == ImageProcessor.WHITE })
    }

    @Test fun bayerHasKnownPatternAtMidGray() {
        val result = ImageProcessor.bayer(GrayImage(4, 4, FloatArray(16) { 127.5f }))
        val w = ImageProcessor.WHITE
        val b = ImageProcessor.BLACK
        assertArrayEquals(intArrayOf(w,b,w,b, b,w,b,w, w,b,w,b, b,w,b,w), result.pixels)
        assertTrue(ImageProcessor.bayer(GrayImage(1, 1, floatArrayOf(0f))).pixels.all { it == b })
        assertTrue(ImageProcessor.bayer(GrayImage(1, 1, floatArrayOf(255f))).pixels.all { it == w })
    }

    @Test fun thresholdProducesOnlyBlackAndWhite() {
        assertArrayEquals(intArrayOf(ImageProcessor.BLACK, ImageProcessor.WHITE, ImageProcessor.WHITE),
            ImageProcessor.threshold(GrayImage(3, 1, floatArrayOf(0f, 127.5f, 255f))).pixels)
    }

    @Test fun atkinsonUsesAllSixOneEighthContributionsWithClassicScanOrder() {
        // A black source dot of value 64 sends error 8 to each of its six neighbours.
        // Later neighbours also receive already-diffused error from preceding black dots.
        val probes = listOf(
            Triple(2, 0, 8f), Triple(3, 0, 9f), Triple(0, 1, 8f),
            Triple(1, 1, 10f), Triple(2, 1, 12.375f), Triple(1, 2, 12.078125f),
        )
        for ((x, y, contribution) in probes) for (below in listOf(0f, 0.25f)) {
            val values = FloatArray(4 * 3)
            values[1] = 64f
            values[y * 4 + x] = 127.5f - contribution - below
            val source = GrayImage(4, 3, values)
            val original = values.copyOf()
            val result = ImageProcessor.atkinson(source)
            assertEquals("probe ($x,$y), below=$below",
                if (below == 0f) ImageProcessor.WHITE else ImageProcessor.BLACK, result.pixels[y * 4 + x])
            assertArrayEquals(original, source.values, 0f)
        }
    }

    @Test fun atkinsonDropsMissingEdgeNeighboursWithoutWrappingRows() {
        val b = ImageProcessor.BLACK
        val w = ImageProcessor.WHITE
        assertArrayEquals(intArrayOf(b, b, b, w),
            ImageProcessor.atkinson(GrayImage(4, 1, floatArrayOf(100f, 100f, 100f, 100f))).pixels)
        assertArrayEquals(intArrayOf(b, b, b, w),
            ImageProcessor.atkinson(GrayImage(1, 4, floatArrayOf(100f, 100f, 100f, 100f))).pixels)
        assertArrayEquals(intArrayOf(b, b, b, b),
            ImageProcessor.atkinson(GrayImage(2, 2, floatArrayOf(0f, 100f, 103f, 0f))).pixels)
        assertArrayEquals(intArrayOf(w), ImageProcessor.atkinson(GrayImage(1, 1, floatArrayOf(255f))).pixels)
    }

    @Test fun processHonoursThresholdAndKeepsPreparedInputForEveryAlgorithm() {
        val source = GrayImage(3, 2, floatArrayOf(0f, 100f, 127.5f, 150f, 200f, 255f))
        val original = source.values.copyOf()
        for (algorithm in DitherAlgorithm.entries) {
            val settings = ProcessingSettings(brightness = 0f, contrast = 1f, algorithm = algorithm, threshold = 200f)
            val result = ImageProcessor.process(source, settings)
            assertArrayEquals(algorithm.name, original, source.values, 0f)
            assertTrue(result.pixels.all { it == ImageProcessor.BLACK || it == ImageProcessor.WHITE })
            if (algorithm == DitherAlgorithm.THRESHOLD) {
                assertArrayEquals(intArrayOf(ImageProcessor.BLACK, ImageProcessor.BLACK, ImageProcessor.BLACK,
                    ImageProcessor.BLACK, ImageProcessor.WHITE, ImageProcessor.WHITE), result.pixels)
            }
        }
    }

    @Test fun neutralGammaFastPathMatchesThePreviousPowerFormulaExactly() {
        val source = GrayImage(257, 1, FloatArray(257) { it * 255f / 256f })
        for ((brightness, contrast) in listOf(-0.35f to 0.5f, 0.03f to 1.15f, 0.35f to 2f)) {
            val settings = ProcessingSettings(brightness = brightness, contrast = contrast, gamma = 1f)
            val expected = FloatArray(source.values.size) { i ->
                val normalized = ((source.values[i] / 255f - 0.5f) * contrast + 0.5f + brightness).coerceIn(0f, 1f)
                normalized.pow(1f) * 255f
            }
            assertArrayEquals(expected, ImageProcessor.correct(source, settings).values, 0f)
        }
    }

    @Test fun everyPixelLoopCanBeCancelledAfterWorkHasStarted() {
        val gray = GrayImage(8, 16, FloatArray(8 * 16) { 100f })
        val raster = Raster(8, 16, IntArray(8 * 16) { ImageProcessor.BLACK })
        val original = gray.values.copyOf()
        val operations: List<(() -> Unit) -> Unit> = listOf(
            { check -> ImageProcessor.grayscale(raster, check) },
            { check -> ImageProcessor.correct(gray, ProcessingSettings(), check) },
            { check -> ImageProcessor.floydSteinberg(gray, check) },
            { check -> ImageProcessor.atkinson(gray, check) },
            { check -> ImageProcessor.bayer(gray, check) },
            { check -> ImageProcessor.threshold(gray, checkCancelled = check) },
            { check -> ImageProcessor.process(gray, ProcessingSettings(), check) },
            { check -> ImageProcessor.cropResize(raster, 8, 16, check) },
        )
        for (operation in operations) {
            var checkpoints = 0
            val cancellation = CancellationException("cancel during a pixel loop")
            val thrown = assertThrows(CancellationException::class.java) {
                operation { if (++checkpoints == 5) throw cancellation }
            }
            assertSame(cancellation, thrown)
            assertEquals(5, checkpoints)
            assertArrayEquals(original, gray.values, 0f)
        }
    }

    @Test fun fitSizePreservesPortraitAndLandscapeProportions() {
        assertEquals(300 to 400, ImageProcessor.fitSize(3000, 4000, 400, 400))
        assertEquals(400 to 300, ImageProcessor.fitSize(4000, 3000, 400, 400))
        assertEquals(1 to 400, ImageProcessor.fitSize(1, 9000, 400, 400))
    }

    @Test fun cropIsCenteredAndDoesNotStretch() {
        val red = 0xffff0000.toInt()
        val blue = 0xff0000ff.toInt()
        val green = 0xff00ff00.toInt()
        val source = Raster(4, 2, intArrayOf(red,green,green,blue,red,green,green,blue))
        assertArrayEquals(IntArray(4) { green }, ImageProcessor.cropResize(source, 2, 2).pixels)
    }

    @Test(expected = IllegalArgumentException::class)
    fun invalidSettingsAreRejected() { ProcessingSettings(gamma = 0f) }

    @Test fun invalidThresholdSettingsAreRejected() {
        for (level in listOf(Float.NaN, Float.POSITIVE_INFINITY, -1f, 256f)) {
            assertThrows(IllegalArgumentException::class.java) { ProcessingSettings(threshold = level) }
        }
    }
}
