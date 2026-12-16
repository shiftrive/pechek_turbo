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

    @Test fun mixedStylesRoundTripAndOnlyChangePortraits() {
        val ascii = PrintPreset.ASCII
        val recipe = Recipe(listOf(Step(Effect.HATCH, 64, true), Step(Effect.ECHO, enabled = false)),
            InkLayer(ascii, ascii.defaults.copy(asciiScale = 2, asciiContours = 1.5f), true),
            Blend.DIAGONAL, 40, newspaper = true)
        val mix = StyleSettings(PrintPreset.RETRO.defaults, recipe = recipe)
        val config = BoothSettings(preset = PrintPreset.RETRO, styles = mapOf(PrintPreset.RETRO to mix))
            .saveSlot(1).copy(preset = PrintPreset.RECEIPT).saveSlot(15)
            .copy(generator = Generator(RotationMode.SLOTS, setOf(Effect.ECHO), 1, 45, false, setOf(1, 15)))
        val restored = BoothSettings.decode(config.encode())
        assertEquals(config, restored)
        assertEquals(mix, restored.applySlot(1).style)
        val task = PrintJob("1", 12L, JobState.WAITING, profile, PrintPreset.RETRO, mix, PhotoAspect.PORTRAIT, false)
        assertEquals(task, PrintJob.decode(task.encode()))
        val head = Portrait(Raster(64, 64, IntArray(4096) { Color.GRAY }), BooleanArray(4096) { true })
        val a = layout(listOf(head), spec, style, 19) {}
        val b = layout(listOf(head), spec, mix, 19, PrintPreset.RETRO) {}
        assertFalse(a.pixels.contentEquals(b.pixels))
        assertArrayEquals(a.pixels.copyOf(75 * a.width), b.pixels.copyOf(75 * b.width))
        assertArrayEquals(b.pixels, layout(listOf(head), spec, restored.applySlot(1).style, 19, PrintPreset.RETRO) {}.pixels)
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
