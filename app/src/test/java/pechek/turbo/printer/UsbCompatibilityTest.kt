package pechek.turbo.printer

import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test
import pechek.turbo.settings.BoothSettings

class UsbCompatibilityTest {
    private val base = PrinterProfile(name = "Printer", transport = Transport.USB, address = "1234:5678/device")

    @Test fun catalogPreservesTheDetectedPortAndUsesValidGeometry() {
        for (entry in Template.entries) {
            val profile = applyTemplate(base, entry)
            profile.validate()
            if (entry == Template.SUNMI) continue
            assertEquals(base.address, profile.address)
            assertEquals(Transport.USB, profile.transport)
            assertFalse(profile.autoCut)
            if (entry.brand.isNotBlank()) assertEquals(entry, Template.suggest(entry.title))
        }
    }

    @Test fun neverGuessFromVendorOrPartialName() {
        assertEquals(Template.T88VII, Template.suggest("EPSON TM-T88VII USB"))
        assertEquals(Template.T20III, Template.suggest("tm_t20iii"))
        assertEquals(Template.AURA_8800E, Template.suggest("Aura PP8800E"))
        for (name in listOf("EPSON", "BIXOLON", "TM-T88VIII", "PP-8800X", "РИТЕЙЛ-01ФМ", "USB Serial", "TM-T20II PT-210")) {
            assertEquals(Template.CUSTOM, Template.suggest(name))
        }
    }

    @Test fun confirmationIsBoundToTheTestedProfileAndSurvivesRestart() {
        val actual = base.copy(confirmedSample = "test")
        val stored = BoothSettings().saveProfile(actual)
        assertEquals(actual, BoothSettings.decode(stored.encode()).printer)
        assertTrue(actual.samePrintSetup(base.copy(copies = 2)))
        for (change in listOf(actual.copy(dotWidth = 360), actual.copy(address = "1234:4321"),
            actual.copy(capabilities = PrinterCapabilities(raster = RasterMode.COLUMN)))) {
            assertEquals("", stored.saveProfile(change).printer?.confirmedSample)
        }
    }

    @Test fun networkIsNotAssumedToBeASerialPrinter() {
        val entry = UsbEntry(7, "РИТЕЙЛ-01ФМ", base.address, false,
            listOf(UsbInterfaceInfo(224, 1, 3, emptyList())), false, 1, false)
        assertEquals("RNDIS", entry.network)
        assertTrue(entry.fiscalHint)
        assertFalse(entry.serial)
        assertFalse(entry.descriptors.contains("/device"))
        assertTrue(entry.copy(interfaces = emptyList()).serial)
        assertFalse(entry.copy(interfaces = emptyList(), serialPorts = 2).serial)
        assertEquals("CDC NCM", UsbInterfaceInfo(2, 13, 0, emptyList()).network)
    }

    @Test fun standardPrinterIdRespectsLengthAndReportedLanguage() {
        val text = "MFG:EPSON;MDL:TM-T20III;CMD:ESC/POS,other;SN:private;".toByteArray()
        val data = byteArrayOf(0, (text.size + 2).toByte()) + text
        val found = parsePrinterId(data, data.size)!!
        assertTrue(found.escPos)
        assertEquals("EPSON TM-T20III", found.name)
        assertFalse(found.toString().contains("private"))
        assertNull(parsePrinterId(data, data.size - 1))
        assertNull(parsePrinterId(data, -1))
        assertFalse(found.copy(commands = "PCL,PDF").escPos)
    }

    private class Link(vararg replies: ByteArray) : PrinterConnection {
        private val chunks = replies.iterator()
        val writes = mutableListOf<List<Int>>()
        private val input = SerialInput { buffer ->
            if (!chunks.hasNext()) 0 else chunks.next().let { it.copyInto(buffer); it.size }
        }
        override suspend fun write(bytes: ByteArray) { writes.add(bytes.map { it.toInt() and 255 }) }
        override suspend fun readStatus() = input.next()
        override fun close() = Unit
    }

    @Test fun shtrihDetectsModelWithoutOperatorOrPrintCommands() = runBlocking {
        val name = "РИТЕЙЛ-01ФМ"
        val payload = byteArrayOf(-4, 0, 1, 0, 1, 18, 7, 0) + name.toByteArray(charset("windows-1251"))
        val lrc = payload.fold(payload.size) { n, b -> n xor b.toInt() }.toByte()
        val link = Link(byteArrayOf(21), byteArrayOf(6, 2, payload.size.toByte()) + payload.take(5).toByteArray(),
            payload.drop(5).toByteArray() + lrc)
        assertEquals("$name · v1.18", link.identifyShtrih())
        assertEquals(listOf(listOf(5), listOf(2, 1, 252, 253), listOf(6)), link.writes)
    }

    @Test fun noRetryOrAcknowledgementOfUnknownResponses() = runBlocking {
        for (bytes in listOf(byteArrayOf(6), byteArrayOf(21, 6, 2, 2, -4, 0, 0), byteArrayOf())) {
            val link = Link(bytes)
            assertTrue(runCatching { link.identifyShtrih() }.exceptionOrNull() is PrinterException)
            assertTrue(link.writes.size <= 2)
            assertFalse(link.writes.contains(listOf(6)))
        }
    }
}
