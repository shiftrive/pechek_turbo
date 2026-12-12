package pechek.turbo.receipt

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import pechek.turbo.imageprocessing.ImageProcessor.BLACK
import pechek.turbo.imageprocessing.ImageProcessor.WHITE
import pechek.turbo.imageprocessing.Raster
import pechek.turbo.printer.PrinterProfile
import pechek.turbo.printer.printSpec
import pechek.turbo.settings.BoothSettings
import pechek.turbo.settings.PhotoAspect

@RunWith(AndroidJUnit4::class)
class ReceiptLayoutTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val profile = PrinterProfile.preview().copy(dotWidth = 384, sideMm = 0, topMm = 0, bottomMm = 0)
    private val spec = profile.printSpec(PhotoAspect.SQUARE)
    private val photo = Raster(384, 384, IntArray(384 * 384) { BLACK })
    private fun render(layout: ReceiptLayout, text: String? = null) =
        composeTicket(context, photo, spec, profile, layout, text) {}

    @Test fun allVectorsPrintAsVisibleInkWithPreciseMarginsAndPhotoPixels() {
        for (brand in TicketLogo.entries) {
            val layout = ReceiptLayout(enabled = true, logo = brand).withLogoSettings(brand) {
                it.copy(widthPercent = 50, topMm = 1, bottomMm = 3, leftMm = 2, rightMm = 4, align = LogoAlign.RIGHT)
            }
            val image = render(layout)
            val photoStart = image.height - photo.height
            val top = profile.dots(1)
            val end = photoStart - profile.dots(3)
            val right = 384 - profile.dots(4)
            val width = (right - profile.dots(2)) / 2
            val ink = (0 until photoStart * 384).filter { image.pixels[it] == BLACK }
            assertTrue(ink.size > 200)
            assertTrue(ink.all { it / 384 in top until end && it % 384 in (right - width) until right })
            assertTrue(image.pixels.all { it == WHITE || it == BLACK })
            assertArrayEquals(photo.pixels, image.pixels.copyOfRange(photoStart * 384, image.pixels.size))
            val reversed = render(layout.move(ReceiptPart.LOGO, 1))
            assertEquals(image.height, reversed.height)
            assertArrayEquals(photo.pixels, reversed.pixels.copyOf(photo.pixels.size))
        }
    }

    @Test fun wrapsLongCyrillicPredictionAndAddsGapOnlyForVisibleText() {
        val layout = ReceiptLayout(enabled = true)
        val noText = render(layout)
        val short = render(layout, "Удачи!")
        val long = render(layout, "В новом году вас ждут интересные встречи и добрые новости. ".repeat(4))
        assertTrue(long.height > short.height)
        assertTrue(short.height > noText.height)
        val start = noText.pixels.size
        val end = start + profile.dots(layout.fortuneGapMm) * short.width
        assertTrue(short.pixels.sliceArray(start until end).all { it == WHITE })
        assertTrue(short.pixels.sliceArray(end until short.pixels.size).any { it == BLACK })
        assertArrayEquals(noText.pixels, render(layout.copy(showFortune = false), "Удачи!").pixels)
        assertArrayEquals(photo.pixels, render(layout.copy(enabled = false), "Удачи!").pixels)
    }

    @Test fun persistedLayoutAndImportedLinesRoundTripAndLegacySettingsStayPhotoOnly() {
        val settings = BoothSettings(receipt = ReceiptLayout(enabled = true, logo = TicketLogo.ROKKOLI)
            .withLogoSettings(TicketLogo.ROKKOLI) { it.copy(widthPercent = 90, align = LogoAlign.RIGHT) }
            .move(ReceiptPart.LOGO, 1), fortunes = FortuneBank("зима.txt", listOf("Снег", "Тепло")))
        assertEquals(settings, BoothSettings.decode(settings.encode()))
        assertFalse(BoothSettings.decode("{}").receipt.enabled)
    }
}
