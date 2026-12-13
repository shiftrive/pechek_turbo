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


    @Test fun bundledPredictionsAndCustomFileSurviveSwitchingAndRestore() {
        val style = FortuneStyle(FortuneFont.MONTSERRAT, true, true, true, LogoAlign.LEFT,
            FortuneFrame.DASHES, 2, 4, 6, 1)
        val custom = FortuneBank("свой.txt", listOf("Одна строка"))
        val settings = BoothSettings(receipt = ReceiptLayout(enabled = true, showLogo = false, fortuneStyle = style),
            fortunes = custom, useNewYear = true)
        val restored = BoothSettings.decode(settings.encode())
        assertEquals(settings, restored)
        val lines = restored.activeFortunes.lines
        assertEquals(500, lines.size)
        assertEquals(500, lines.distinct().size)
        assertTrue(lines.all { it.length in 10..120 })
        assertEquals(custom, restored.copy(useNewYear = false).activeFortunes)
        assertEquals(FortuneStyle(), ReceiptLayout.read(org.json.JSONObject("""{"enabled":true}""")).fortuneStyle)
    }

    @Test fun fontVariantsAlignmentAndCaseChangeThePrintedTextOnly() {
        fun prediction(style: FortuneStyle, text: String = "Ёжик") =
            render(ReceiptLayout(enabled = true, showLogo = false, fortuneStyle = style), text)
                .pixels.drop(photo.pixels.size)
        val regular = FortuneStyle(font = FortuneFont.MONTSERRAT)
        val samples = listOf(regular, regular.copy(bold = true), regular.copy(italic = true),
            regular.copy(bold = true, italic = true)).map { prediction(it) }
        assertEquals(4, samples.distinct().size)
        assertEquals(FortuneFont.entries.size, FortuneFont.entries.map { prediction(regular.copy(font = it)) }.distinct().size)
        assertEquals(prediction(regular, "ЁЖИК"), prediction(regular.copy(uppercase = true)))
        for (align in LogoAlign.entries) {
            val text = prediction(regular.copy(align = align))
            val center = text.indices.filter { text[it] == BLACK }.map { it % 384 }.average()
            assertTrue(center in when (align) {
                LogoAlign.LEFT -> 0.0..100.0
                LogoAlign.RIGHT -> 284.0..384.0
                LogoAlign.CENTER -> 172.0..212.0
            })
        }
    }

    @Test fun boxedFortuneAbovePhotoRespectsAllFourMargins() {
        val style = FortuneStyle(frame = FortuneFrame.BOX, leftMm = 1, rightMm = 3, bottomMm = 4)
        val layout = ReceiptLayout(enabled = true, showLogo = false, fortuneGapMm = 2,
            fortuneStyle = style).move(ReceiptPart.FORTUNE, -2)
        val text = "Скоро на твоей кухне появится новый любимый рецепт."
        val ticket = render(layout, text)
        val end = ticket.pixels.size - photo.pixels.size
        assertArrayEquals(photo.pixels, ticket.pixels.copyOfRange(end, ticket.pixels.size))
        val ink = (0 until end).filter { ticket.pixels[it] == BLACK }
        assertEquals(profile.dots(1), ink.minOf { it % 384 })
        assertEquals(383 - profile.dots(3), ink.maxOf { it % 384 })
        assertEquals(profile.dots(2), ink.first() / 384)
        assertEquals(end / 384 - profile.dots(4) - 1, ink.last() / 384)
        assertTrue(render(layout.copy(fortuneStyle = style.copy(lineGapMm = 2)), text).height > ticket.height)
        assertArrayEquals(photo.pixels, render(layout, null).pixels)
        for (frame in FortuneFrame.entries) {
            val narrow = profile.copy(dotWidth = 128, dpi = 600)
            val sample = Raster(128, 128, IntArray(128 * 128) { WHITE })
            val result = composeTicket(context, sample, narrow.printSpec(PhotoAspect.SQUARE), narrow,
                layout.copy(textMm = 6, fortuneStyle = style.copy(frame = frame, leftMm = 12, rightMm = 12,
                    lineGapMm = 4, italic = true)), "Щ".repeat(320)) {}
            assertTrue(result.height <= MAX_TICKET_ROWS)
            assertTrue(result.pixels.any { it == BLACK })
        }
    }
}
