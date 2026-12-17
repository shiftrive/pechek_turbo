package pechek.turbo.poster

import java.util.concurrent.CancellationException
import org.junit.Assert.*
import org.junit.Test
import pechek.turbo.imageprocessing.GrayImage
import pechek.turbo.imageprocessing.ImageProcessor.BLACK
import pechek.turbo.imageprocessing.ImageProcessor.WHITE
import pechek.turbo.imageprocessing.PrintPreset
import pechek.turbo.imageprocessing.Raster

class PosterTest {
    private val group = Cutout(Raster(20, 10, IntArray(200) { WHITE }),
        BooleanArray(200) { it % 20 < 7 || it % 20 >= 13 })
    private val clean = PosterSettings(outline = 0, shadow = 0, wear = 0, brush = 0)

    @Test fun headlineBehindBothSubjectsAndOutlineSurvivesInversion() {
        fun render(outline: Int, inverted: Boolean) = composePoster(group, 100, 100, BooleanArray(10000) { true },
            clean.copy(outline = outline), PrintPreset.POSTER.defaults, inverted, 1) {}.pixels
        val normal = render(0, false)
        assertEquals(WHITE, normal[5020])
        assertEquals(WHITE, normal[5080])
        assertEquals(BLACK, normal[5050])
        assertEquals(BLACK, normal[0])
        assertTrue(render(0, true).all { it == BLACK })
        val outlined = render(3, true)
        assertEquals(BLACK, outlined[5020])
        assertEquals(BLACK, outlined[5050])
        assertTrue(outlined.any { it == WHITE })
    }

    @Test fun finalDotsAreStableAcrossRetriesAndBothPaperWidths() {
        for (w in listOf(384, 576)) for (h in listOf(w * 9 / 16, w, w * 4 / 3)) {
            fun print(seed: Int) = composePoster(group, w, h, BooleanArray(w * h) { it < w * h / 3 },
                PosterSettings(), PrintPreset.POSTER.defaults, false, seed) {}
            val paper = print(17)
            assertEquals(w, paper.width)
            assertEquals(h, paper.height)
            assertTrue(paper.pixels.all { it == BLACK || it == WHITE })
            assertArrayEquals(paper.pixels, print(17).pixels)
            assertFalse(paper.pixels.contentEquals(print(-19).pixels))
        }
    }

    @Test fun pitchChangesMidtonesAndPreservesSolidBlackAndWhite() {
        val frame = GrayImage(64, 64, FloatArray(4096) { when (it % 3) { 0 -> 0f; 1 -> 127f; else -> 255f } })
        val a = posterScreen(frame, 3) {}.pixels
        val b = posterScreen(frame, 7) {}.pixels
        assertFalse(a.contentEquals(b))
        for (i in a.indices step 3) assertEquals(BLACK, a[i])
        for (i in 2 until b.size step 3) assertEquals(WHITE, b[i])
    }

    @Test fun headlineSourcesHaveBoundsAndReproducibleLayouts() {
        val lines = PosterSettings.importLines(listOf(" Мы здесь ", "мы ЗДЕСЬ", "", "сейчас", "Иркутск"))
        assertEquals(listOf("МЫ ЗДЕСЬ", "СЕЙЧАС", "ИРКУТСК"), lines)
        for (invalid in listOf(emptyList(), listOf("а".repeat(25)), (0..256).map { it.toString() })) {
            assertTrue(runCatching { PosterSettings.importLines(invalid) }.isFailure)
        }
        val file = PosterSettings(HeadlineSource.FILE, lines = lines, layout = PosterLayout.RANDOM)
        for (seed in -80..80) {
            assertNotEquals(file.headline(seed), file.headline(file.nextSeed(seed)))
            assertEquals(file.headlines(seed), file.headlines(seed))
            assertTrue(file.headline(seed) in lines)
        }
        val custom = file.copy(source = HeadlineSource.CUSTOM, title = "главное событие", layout = PosterLayout.CLASSIC)
        assertEquals(listOf("ГЛАВНОЕ", "СОБЫТИЕ"), custom.headlines(-1).map { it.text })
        assertTrue(custom.copy(layout = PosterLayout.REPEAT).headlines(1).size >= 4)
    }

    @Test fun tiltedHeadlinesFitBothWideAndTallPaper() {
        for (height in listOf(216, 384, 512, 683)) for (size in listOf(18, 39, 75)) {
            val tilted = clean.copy(layout = PosterLayout.TILT, titleHeight = size)
            for (line in tilted.headlines(7)) {
                val inset = headlineInset(384, height, line.top, line.bottom, line.angle)
                val half = 192 - inset
                val cy = (line.bottom + line.top) * height / 2
                val radius = (line.bottom - line.top) * height / 2
                val angle = Math.toRadians(-line.angle.toDouble())
                assertTrue(half > 0 && half * Math.cos(angle) + radius * Math.sin(angle) < 192)
                assertTrue(half * Math.sin(angle) + radius * Math.cos(angle) < minOf(cy, height - cy))
            }
        }
    }

    @Test(expected = CancellationException::class)
    fun cancelledPreviewStopsRendering() {
        composePoster(group, 100, 100, BooleanArray(10000), clean,
            PrintPreset.POSTER.defaults, false, 1) { throw CancellationException() }
    }
}
