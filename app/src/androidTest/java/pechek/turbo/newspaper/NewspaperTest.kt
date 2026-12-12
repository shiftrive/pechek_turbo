package pechek.turbo.newspaper

import android.graphics.BitmapFactory
import android.graphics.Color
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import pechek.turbo.R
import pechek.turbo.imageprocessing.PrintPreset
import pechek.turbo.imageprocessing.Raster
import pechek.turbo.printer.*
import pechek.turbo.settings.*

@RunWith(AndroidJUnit4::class)
class NewspaperTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val profile = PrinterProfile.preview()
    private val spec = profile.printSpec(PhotoAspect.PORTRAIT)
    private val preset = PrintPreset.NEWSPAPER
    private val style = StyleSettings(preset.defaults)

    @Test fun slotsAreIndependentAndMigrateLegacySettings() {
        var config = BoothSettings.decode("""{"preset":"ascii","styles":{"ascii":{"asciiScale":3,"invert":true}}}""")
        val original = config.style
        assertEquals(3, original.filter.asciiScale)
        assertTrue(original.invert)
        assertTrue(config.slots.isEmpty())
        config = config.saveSlot(1)
        for (index in 2..15) {
            config = config.copy(preset = preset, styles = config.styles + (preset to style.copy(gapDots = index))).saveSlot(index)
        }
        val restored = BoothSettings.decode(config.encode())
        assertEquals(config, restored)
        assertEquals(15, restored.activeSlot)
        assertEquals(original, restored.applySlot(1).style)
        for (index in 2..15) assertEquals(index, restored.applySlot(index).style.gapDots)
        assertEquals(2, restored.applySlot(15).applySlot(2).saveSlot(15).style.gapDots)
        assertEquals(15, restored.applySlot(15).style.gapDots)
        val job = PrintJob("x", 0, JobState.WAITING, profile, preset, style, PhotoAspect.PORTRAIT, true, paperSeed = 423)
        assertEquals(job, PrintJob.decode(job.encode()))
        val seed = Stories.nextSeed()
        assertNotEquals(Stories.text(seed).take(35), Stories.text(Stories.nextSeed(seed)).take(35))
    }

    @Test fun textWrapsAroundWhiteHeadsAndPageGrows() {
        val mask = BooleanArray(64 * 64) { true }
        val white = Portrait(Raster(64, 64, IntArray(mask.size) { Color.WHITE }), mask)
        val paper = layout(listOf(white), spec, style, 1) {}
        assertEquals(384, paper.width)
        assertTrue(paper.pixels.any { it == Color.BLACK })
        for (y in paper.height / 2 - 152..paper.height / 2 + 152) {
            assertTrue((40..343).all { x -> paper.pixels[y * paper.width + x] == Color.WHITE })
        }
        assertArrayEquals(paper.pixels, layout(listOf(white), spec, style, 1) {}.pixels)
        val heights = (1..6).map { layout(List(it) { white }, spec, style, 1) {}.height }
        assertTrue(heights[4] > heights[3])
    }

    @Test fun noFacesStopsBeforePrint() {
        val blank = Raster(240, 320, IntArray(240 * 320) { Color.WHITE })
        try {
            Newspaper(context).render(blank, spec, style, 0, false) {}
            fail("Blank receipt")
        } catch (e: PrinterException) { assertEquals(PrinterIssue.NO_FACE, e.issue) }
    }

    @Test fun detectsCloseGroupsOffline() {
        val bitmap = BitmapFactory.decodeResource(context.resources, R.drawable.test_photo)
        val tile = IntArray(146 * 179)
        bitmap.getPixels(tile, 0, 146, 151, 37, 146, 179)
        bitmap.recycle()
        val portraits = Portraits(context)
        for (count in 1..6) {
            val cols = if (count > 4) 3 else minOf(2, count)
            val width = cols * 146
            val height = if (count > 2) 358 else 179
            val frame = Raster(width, height, IntArray(width * height) { i ->
                val x = i % width
                val y = i / width
                if (y / 179 * cols + x / 146 >= count) Color.WHITE else tile[(y % 179) * 146 + x % 146]
            })
            val faces = portraits.detect(frame) {}
            assertEquals(count, faces.size)
            val heads = portraits.extract(frame, faces) {}
            assertTrue(heads.all { it.mask.count { pixel -> pixel } in 4800..53000 })
            assertEquals(profile.dotWidth, layout(heads, spec, style, 42) {}.width)
        }
    }
}
