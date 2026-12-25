package pechek.turbo.poster

import pechek.core.settings.StyleSettings
import pechek.core.poster.*
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import pechek.core.imageprocessing.PrintPreset
import pechek.turbo.printer.*
import pechek.turbo.settings.*

@RunWith(AndroidJUnit4::class)
class PosterIntegrationTest {
    private val settings = PosterSettings(source = HeadlineSource.FILE, lines = listOf("МОМЕНТ", "ВМЕСТЕ"),
        font = PosterFont.MONTSERRAT, layout = PosterLayout.RANDOM, headsOnly = true, brush = 60, pitch = 4)
    private val preset = PrintPreset.POSTER
    private val style = StyleSettings(preset.defaults, poster = settings)
    private val profile = PrinterProfile.preview()

    @Test fun independentSlotsAndJournalKeepPosterParameters() {
        val legacy = BoothSettings.decode("""{"preset":"newspaper","styles":{"newspaper":{"gap":9}}}""").saveSlot(1)
        val first = legacy.copy(preset = preset, styles = legacy.styles + (preset to style)).saveSlot(2)
        val secondStyle = style.copy(poster = settings.copy(lines = listOf("ДРУГОЙ"), pitch = 6))
        val second = first.copy(styles = first.styles + (preset to secondStyle)).saveSlot(3)
        val decoded = BoothSettings.decode(second.encode())
        assertEquals(9, decoded.applySlot(1).style.gapDots)
        assertEquals(style, decoded.applySlot(2).style)
        assertEquals(secondStyle, decoded.style)
        val job = PrintJob("x", 0, JobState.WAITING, profile, preset, style, PhotoAspect.PORTRAIT, true, paperSeed = -85)
        assertEquals(job, PrintJob.decode(job.encode()))
    }

    @Test fun localSampleAndFrozenHeadlineRenderIdenticalDots() = kotlinx.coroutines.runBlocking {
        val renderer = PrintRenderer(InstrumentationRegistry.getInstrumentation().targetContext)
        for (font in PosterFont.entries) {
            val spec = profile.printSpec(PhotoAspect.PORTRAIT)
            val live = settings.copy(font = font, headsOnly = font == PosterFont.RUBIK)
            val frozen = live.copy(source = HeadlineSource.CUSTOM, title = live.headline(-1), lines = emptyList())
            fun withPoster(poster: PosterSettings) = style.copy(poster = poster)
            val a = renderer.preparePhoto(null, spec, preset, withPoster(live), -1)
            val b = renderer.preparePhoto(null, spec, preset, withPoster(frozen), -1)
            assertArrayEquals(a.pixels, b.pixels)
        }
    }
}
