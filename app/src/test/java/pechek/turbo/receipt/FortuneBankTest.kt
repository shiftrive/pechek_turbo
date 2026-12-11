package pechek.turbo.receipt

import org.junit.Assert.*
import org.junit.Test
import kotlin.random.Random

class FortuneBankTest {
    @Test fun importsUtf8WithBomAndMixedLineEndings() {
        val bank = FortuneBank.import("зима.txt", "\uFEFFСнег\r\n\r\n  Новый год  \rУдача\n".byteInputStream())
        assertEquals(listOf("Снег", "Новый год", "Удача"), bank.lines)
        val random = Random(2027)
        assertEquals(bank.lines.toSet(), List(50) { bank.pick(random) }.toSet())
    }

    @Test fun rejectsEmptyOversizedAndInvalidText() {
        for (text in listOf(" \n\t", "я".repeat(321), "\u0000", "x\n".repeat(131073))) {
            assertThrows(IllegalArgumentException::class.java) { FortuneBank.import("x", text.byteInputStream()) }
        }
        assertThrows(java.nio.charset.CharacterCodingException::class.java) {
            FortuneBank.import("x", byteArrayOf(0xc3.toByte(), 0x28).inputStream())
        }
    }

    @Test fun switchingLogosPreservesTheirGeometryAndReorderingKeepsEachPartOnce() {
        val first = ReceiptLayout().withLogoSettings(TicketLogo.SPACE) { it.copy(widthPercent = 80, bottomMm = 8) }
        val switched = first.copy(logo = TicketLogo.PENNY).withLogoSettings(TicketLogo.PENNY) { it.copy(align = LogoAlign.RIGHT) }
        assertEquals(first.space, switched.copy(logo = TicketLogo.SPACE).logoSettings)
        assertEquals(LogoAlign.RIGHT, switched.logoSettings.align)
        val below = switched.move(ReceiptPart.LOGO, 1)
        assertEquals(listOf(ReceiptPart.PHOTO, ReceiptPart.LOGO, ReceiptPart.FORTUNE), below.order)
        assertEquals(below, below.move(ReceiptPart.FORTUNE, 1))
    }
}
