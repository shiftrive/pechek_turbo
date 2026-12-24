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
                    assertEquals(bytes.size - 3, bytes[1].toInt() and 255)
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
    @Test fun singleLineHasNoGraphicsAndStopsIfPaperIsOut() = runBlocking {
        val info = RegisterGraphics(64, 0)
        val fake = Register(status(), byteArrayOf(0x12, 0, 1), status())
        fake.registerTextTest(info, 2)
        assertEquals(listOf(16, 18, 16), fake.commands.map { it[0].toInt() })
        assertArrayEquals(byteArrayOf(18, 2, 0, 0, 0, 2) + "TEST 0123456789     ".toByteArray(), fake.commands[1])
        val empty = Register(status(sub = 2))
        assertTrue(runCatching { empty.registerTextTest(info, 2) }.isFailure)
        assertEquals(1, empty.commands.size)
    }

    @Test fun stepsAreThreeShortCommandsRegardlessOfProfileFeedAndCopies() = runBlocking {
        val ok = byteArrayOf(-59, 0, 1)
        val fake = Register(status(), ok, ok, ok, status())
        fake.registerSteps(RegisterGraphics(64, 0), 7, register.copy(feedMm = 30, copies = 3))
        assertEquals(listOf(16, 197, 197, 197, 16), fake.commands.map { it[0].toInt() and 255 })
        for (step in 1..3) {
            val cmd = fake.commands[step]
            assertArrayEquals(byteArrayOf(8, 0), cmd.copyOfRange(5, 7))
            assertEquals(4 * step, cmd.drop(7).count { it.toInt() == -1 })
        }
    }

    private val bands = RegisterGraphics(64, 1L shl 42, 64, 600)
    private val shortRaster = PackedRaster(512, 4, ByteArray(256) { it.toByte() })
    private fun progress() = RegisterTransfer(RegisterLength.forJob(register, 4))

    @Test fun graphics512UsesExactRangeThenBlanksOnlyThatRange() = runBlocking {
        val info = ByteArray(33).apply {
            this[0] = -9; this[7] = 4; this[29] = 64; this[30] = 64; this[31] = 88; this[32] = 2
        }
        val load = byteArrayOf(0x4e, 0, 1)
        val fake = Register(info, load, load, status(), byteArrayOf(0x4d, 0, 1), status(), load, load)
        val caps = fake.readGraphicsInfo()
        assertEquals(bands, caps)
        val transfer = progress()
        fake.sendRegisterBands(caps, 9, register.copy(useGraphics512 = true), shortRaster, transfer)
        val sent = fake.commands
        assertEquals(listOf(247, 78, 78, 16, 77, 16, 78, 78), sent.map { it[0].toInt() and 255 })
        assertArrayEquals(byteArrayOf(78, 9, 0, 0, 0, 64, -103, 1, 3, 0, 1), sent[1].copyOf(11))
        assertArrayEquals(byteArrayOf(77, 9, 0, 0, 0, -103, 1, -100, 1, 1, 1, 2), sent[4])
        assertArrayEquals(shortRaster.bytes, sent[1].drop(11).toByteArray() + sent[2].drop(11).toByteArray())
        for (i in 1..2) {
            assertArrayEquals(sent[i].copyOf(11), sent[i+5].copyOf(11))
            assertTrue(sent[i+5].drop(11).all { it.toInt() == 0 })
        }
        assertEquals(4, transfer.rows.value)
    }

    @Test fun noWritesWithoutSupportConsentOrAfterStop() = runBlocking {
        val fake = Register()
        val selected = register.copy(useGraphics512 = true)
        for (info in listOf(bands.copy(flags = 0), bands.copy(bufferStride = 40), bands.copy(bufferLines = 599))) {
            assertTrue(runCatching { fake.sendRegisterBands(info, 9, selected, shortRaster, progress()) }.isFailure)
        }
        assertTrue(runCatching { fake.sendRegisterBands(bands, 9, register, shortRaster, progress()) }.isFailure)
        val stopped = progress().also { it.stop() }
        assertTrue(runCatching { fake.sendRegisterBands(bands, 9, selected, shortRaster, stopped) }.isFailure)
        assertTrue(runCatching { fake.sendRegisterRaster(bands, 9, register, shortRaster, stopped) }.isFailure)
        assertTrue(fake.commands.isEmpty())
    }

    @Test fun repeatedC5RowsAreBoundedWithStatusPollAndFeedIsCounted() = runBlocking {
        val accepted = byteArrayOf(-59, 0, 1)
        val fake = Register(accepted, accepted, accepted, accepted, status(), accepted, accepted)
        val profile = register.copy(feedMm = 1, copies = 2)
        val length = RegisterLength.forJob(profile, 65)
        assertEquals(146, length.totalRows)
        assertEquals(9.13, length.mmPerCopy, 0.02)
        fake.sendRegisterRaster(bands, 9, profile, PackedRaster(512, 65, ByteArray(65 * 64)))
        assertEquals(listOf(16,16,16,16,0,1,8), fake.commands.map { if (it[0].toInt() == 16) 0 else it[5].toInt() })
    }

    private val cutter = bands.copy(flags = bands.flags or (1L shl 13))
    private fun ack(code: Int) = byteArrayOf(code.toByte(), 0, 1)
    private fun Register.codes() = commands.map { it[0].toInt() and 255 }

    @Test fun oldRegisterProfilesDefaultToFullCutAndSettingsPersist() {
        val legacy = register.toJson().apply { remove("registerCut"); remove("registerCutFeedLines") }
        val profile = PrinterProfile.fromJson(legacy)
        assertEquals(RegisterCut.FULL, profile.registerCut)
        assertEquals(5, profile.registerCutFeedLines)
        val partial = profile.copy(registerCut = RegisterCut.PARTIAL, registerCutFeedLines = 2)
        val settings = BoothSettings().selectRegister(partial)
        assertEquals(partial, BoothSettings.decode(settings.encode()).printer)
        assertEquals(RegisterCut.OFF, PrinterProfile().registerCut)
        assertTrue(runCatching { profile.copy(registerCutFeedLines = 9).validate() }.isFailure)
    }

    @Test fun textAndStepsEachFeedAndCutOnceAndStatusNeverDoes() = runBlocking {
        val statusOnly = Register(status())
        statusOnly.runRegisterTest(cutter, 42, register, RegisterTest.STATUS)
        assertEquals(listOf(16), statusOnly.codes())
        for (test in listOf(RegisterTest.TEXT, RegisterTest.STEPS)) {
            val actions = if (test == RegisterTest.TEXT) listOf(18) else listOf(197,197,197)
            val fake = Register(status(), *actions.map { ack(it) }.toTypedArray(), status(),
                ack(41), status(), ack(37), status(), status())
            fake.runRegisterTest(cutter, 42, register.copy(copies = 3), test)
            assertEquals(listOf(16) + actions + listOf(16,41,16,37,16,16), fake.codes())
            assertArrayEquals(byteArrayOf(41,42,0,0,0,2,5), fake.commands[fake.codes().indexOf(41)])
            assertArrayEquals(byteArrayOf(37,42,0,0,0,0), fake.commands[fake.codes().indexOf(37)])
        }
    }

    @Test fun graphics512CutFollowsLastBlockAndCleanupForEachCopy() = runBlocking {
        val copy = arrayOf(status(), ack(78), ack(78), status(), ack(77), status(), ack(78), ack(78),
            status(), ack(37), status())
        val fake = Register(*copy, *copy)
        val profile = register.copy(useGraphics512 = true, copies = 2, registerCut = RegisterCut.PARTIAL, registerCutFeedLines = 0)
        var started = 0
        fake.printRegisterCopies(cutter, 2, profile, shortRaster, progress()) { started++ }
        assertEquals(1, started)
        val expected = listOf(16,78,78,16,77,16,78,78,16,37,16)
        assertEquals(expected + expected, fake.codes())
        assertArrayEquals(byteArrayOf(37,2,0,0,0,1), fake.commands[9])
    }

    @Test fun noCutIfMissingDisabledStoppedOrFeedFails() = runBlocking {
        val noWrites = Register()
        noWrites.finishRegisterTicket(bands, 1, register)
        noWrites.finishRegisterTicket(cutter, 1, register.copy(registerCut = RegisterCut.OFF))
        val stopped = progress().also { it.stop() }
        assertTrue(runCatching { noWrites.finishRegisterTicket(cutter, 1, register, stopped) }.isFailure)
        assertTrue(noWrites.commands.isEmpty())
        val outOfPaper = Register(ack(41), status(sub = 2))
        assertTrue(runCatching { outOfPaper.finishRegisterTicket(cutter, 1, register) }.isFailure)
        assertEquals(listOf(41,16), outOfPaper.codes())
        val failedPrint = Register(status(), byteArrayOf(18,107))
        assertTrue(runCatching { failedPrint.runRegisterTest(cutter, 1, register, RegisterTest.TEXT) }.isFailure)
        assertEquals(listOf(16,18), failedPrint.codes())
    }

    @Test fun cutterFaultNeverRetriesOrPrintsNextCopy() = runBlocking {
        val fake = Register(status(), ack(197), status(), ack(41), status(), byteArrayOf(37,113))
        val image = PackedRaster(512, 1, ByteArray(64))
        val err = runCatching {
            fake.printRegisterCopies(cutter, 1, register.copy(copies = 3), image, progress()) {}
        }.exceptionOrNull() as PrinterException
        assertEquals(PrinterIssue.REGISTER_CUTTER, err.issue)
        assertEquals(listOf(16,197,16,41,16,37), fake.codes())
    }
}
