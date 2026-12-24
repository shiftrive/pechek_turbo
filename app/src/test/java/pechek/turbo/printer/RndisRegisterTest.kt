package pechek.turbo.printer

import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.io.IOException
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test
import pechek.turbo.printer.ethernet.*
import pechek.turbo.settings.BoothSettings
import pechek.turbo.ui.selectRegister

class RndisRegisterTest {
    private val register = PrinterProfile(
        name = "ККТ", model = "РИТЕЙЛ-01ФМ", driver = "shtrih", transport = Transport.USB_RNDIS,
        address = "18d1:4ee4", registerIp = RETAIL_IP, port = RETAIL_PORT, peerMac = "02:03:04:05:06:07",
        paperMm = 80, dotWidth = 512, feedMm = 0
    )

    @Test fun usbIdentificationIsNotAnEscPosDestination() {
        val entry = UsbEntry(1002, "ККТ", "18d1:4ee4", false, listOf(
            UsbInterfaceInfo(224, 1, 3, listOf("int IN")), UsbInterfaceInfo(10, 0, 0, listOf("bulk OUT", "bulk IN"))
        ), false, 1, false)
        assertEquals("RNDIS", entry.network)
        assertFalse(entry.serial)
        register.validate()
        assertTrue(runCatching { register.copy(driver = "escpos").validate() }.isFailure)
        val settings = BoothSettings().selectRegister(register)
        val loaded = BoothSettings.decode(settings.encode())
        assertEquals(register, loaded.printer)
        val changed = loaded.selectRegister(register.copy(id = "fresh", port = 7779))
        assertEquals(1, changed.profiles.size)
        assertEquals(register.id, changed.activeId)
        assertFalse(register.sameRegister(changed.printer!!))
        assertFalse(settings.encode().contains("password", true))
    }

    @Test fun rndisMessagesUseRelativeOffsetsAndMatchTransactionIds() {
        val query = ByteBuffer.wrap(Rndis.query(3, Rndis.CURRENT_ADDRESS)).order(ByteOrder.LITTLE_ENDIAN)
        assertEquals(20, query.getInt(20))
        assertEquals(9, ByteBuffer.wrap(Rndis.enable(4)).order(ByteOrder.LITTLE_ENDIAN).getInt(28))
        val response = ByteBuffer.allocate(30).order(ByteOrder.LITTLE_ENDIAN)
            .putInt(4 or Int.MIN_VALUE).putInt(30).putInt(3).putInt(0).putInt(6).putInt(16)
            .put(byteArrayOf(2, 3, 4, 5, 6, 7)).array()
        assertNull(Rndis.response(response, response.size, 4, 2))
        val view = Rndis.response(response, response.size, 4, 3)!!
        assertArrayEquals(byteArrayOf(2, 3, 4, 5, 6, 7), Rndis.mac(view))
        view.putInt(20, -8)
        assertThrows(IOException::class.java) { Rndis.mac(view) }
    }

    @Test fun usbPacketsRoundTripAndRejectMalformedOffsets() {
        val frame = ByteArray(84) { it.toByte() }
        val transfer = Rndis.encode(frame, 64, 1600)
        assertEquals(129, transfer.size)
        var count = 0
        val pair = transfer.copyOf(128) + transfer
        Rndis.decode(pair, pair.size) { bytes, start, size ->
            assertArrayEquals(frame, bytes.copyOfRange(start, start + size))
            count++
        }
        assertEquals(2, count)
        transfer[8] = 0
        assertThrows(IOException::class.java) { Rndis.decode(transfer, transfer.size) { _, _, _ -> fail() } }
    }

    @Test fun customRegisterAddressIsDetectedOnlyOnUsb() = runBlocking {
        val deviceIp = ipv4("192.168.137.130")!!
        val link = object : CableLink {
            override val mac = byteArrayOf(2, 0, 0, 0, 0, 1)
            var seen = false
            override fun send(frame: ByteArray) {
                if (ByteBuffer.wrap(frame).getInt(38) == deviceIp) seen = true
            }
            override fun receive(timeout: Int, onFrame: (ByteArray, Int, Int) -> Unit) {
                if (!seen) return
                val reply = arpProbe(byteArrayOf(2, 3, 4, 5, 6, 7), 0)
                ByteBuffer.wrap(reply).putInt(28, deviceIp).putShort(20, 2)
                onFrame(reply, 0, reply.size)
            }
        }
        assertEquals(CablePeer(deviceIp, register.peerMac), findRegister(link, ipv4(RETAIL_IP)!!, true))
    }

    private class Register(vararg replies: ByteArray) : PrinterConnection {
        val commands = mutableListOf<ByteArray>()
        private val pending = replies.iterator()
        private val bytes = ArrayDeque<Int>()
        override suspend fun write(bytes: ByteArray) {
            fun push(value: Int) { this.bytes.addLast(value and 255) }
            when (bytes[0].toInt()) {
                5 -> push(21)
                6 -> Unit
                2 -> {
                    assertTrue(bytes.drop(1).fold(0) { n, b -> n xor b.toInt() } == 0)
                    assertEquals(bytes.size - 3, bytes[1].toInt())
                    commands.add(bytes.copyOfRange(2, bytes.lastIndex))
                    val data = pending.next()
                    assertEquals(bytes[2], data[0])
                    push(6); push(2); push(data.size)
                    data.forEach { push(it.toInt()) }
                    push(data.fold(data.size) { n, b -> n xor b.toInt() })
                }
                else -> fail()
            }
        }
        override suspend fun readStatus() = bytes.removeFirst()
        override fun close() = Unit
    }

    private fun status(mode: Int = 4, sub: Int = 0) =
        ByteArray(16).apply { this[0] = 16; this[5] = mode.toByte(); this[6] = sub.toByte() }

    @Test fun graphicsAreSentAsAcknowledgedNonFiscalLines() = runBlocking {
        val info = ByteArray(33).apply { this[0] = -9; this[6] = 32; this[29] = 64 }
        val accepted = byteArrayOf(-59, 0, 1)
        val fake = Register(info, status(), accepted, accepted, status())
        val graphics = fake.readGraphicsInfo()
        assertEquals(512, graphics.width)
        fake.checkRegister(graphics, 1234)
        val pixels = ByteArray(3 * 64).apply { this[128] = 1 }
        fake.sendRegisterRaster(graphics, 1234, register, PackedRaster(512, 3, pixels))
        fake.checkRegister(graphics, 1234, after = true)
        assertEquals(listOf(247, 16, 197, 197, 16), fake.commands.map { it[0].toInt() and 255 })
        assertArrayEquals(byteArrayOf(-59, -46, 4, 0, 0, 2, 0, 2), fake.commands[2].copyOf(8))
        assertEquals(1, fake.commands[3][8].toInt())
    }

    @Test fun statusRejectIsDistinctFromUsbAccessAndDoesNotRetry() = runBlocking {
        val fake = Register(byteArrayOf(16, 0x4f))
        val failure = runCatching { fake.checkRegister(RegisterGraphics(64, 0), 731564) }
            .exceptionOrNull() as PrinterException
        assertEquals(PrinterIssue.REGISTER_PASSWORD, failure.issue)
        assertEquals("Shtrih 10 returned 4F", failure.message)
        assertEquals(1, fake.commands.size)
        assertArrayEquals(byteArrayOf(16, 0xac.toByte(), 0x29, 0x0b, 0), fake.commands.single())
    }

    @Test fun noGraphicsWhenRegisterNotReady() = runBlocking {
        for (reply in listOf(status(mode = 8), status(sub = 2), byteArrayOf(16, 79), status(sub = 5))) {
            val fake = Register(reply)
            val error = runCatching { fake.checkRegister(RegisterGraphics(64, 0), 42) }.exceptionOrNull()
            assertTrue(error is PrinterException)
            assertEquals(1, fake.commands.size)
        }
        assertTrue(runCatching { Register(byteArrayOf(-9, 0)).readGraphicsInfo() }.isFailure)
    }

    @Test fun noRetryAfterGraphicsError() = runBlocking {
        val fake = Register(byteArrayOf(-59, 107))
        val error = runCatching {
            fake.sendRegisterRaster(RegisterGraphics(64, 0), 33, register, PackedRaster(512, 1, ByteArray(64)))
        }.exceptionOrNull() as PrinterException
        assertEquals(PrinterIssue.PAPER, error.issue)
        assertEquals(1, fake.commands.size)
        assertEquals(71, fake.commands.single().size)
    }
}
