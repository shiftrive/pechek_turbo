package pechek.turbo.printer

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import pechek.turbo.receipt.FortuneBank
import pechek.turbo.receipt.ReceiptLayout
import pechek.turbo.receipt.TicketLogo
import pechek.turbo.settings.BoothSettings
import java.io.File
import java.io.IOException
import java.net.InetAddress
import java.net.ServerSocket
import java.util.UUID

@RunWith(AndroidJUnit4::class)
class PrintQueueTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext

    @Test fun sendsThePreparedRasterOverTcpAndErasesItAfterTransfer() = checkTcpReceipt(BoothSettings())

    @Test fun transmitsTheExactBuilderPreviewWithTheSelectedTestPrediction() = checkTcpReceipt(
        BoothSettings(receipt = ReceiptLayout(enabled = true, logo = TicketLogo.PENNY),
            fortunes = FortuneBank("Зима.txt", listOf("До встречи!", "Вас ждёт путешествие!")))
    )

    @Test fun sendsTheSelectedBundledPredictionWithItsStyle() = checkTcpReceipt(
        BoothSettings(useNewYear = true, receipt = ReceiptLayout(enabled = true, showLogo = false,
            fortuneStyle = pechek.turbo.receipt.FortuneStyle(font = pechek.turbo.receipt.FortuneFont.MONTSERRAT,
                bold = true, italic = true, frame = pechek.turbo.receipt.FortuneFrame.BOX)))
    )

    private fun checkTcpReceipt(config: BoothSettings) = runBlocking {
        val root = File(context.cacheDir, "queue-test-${UUID.randomUUID()}").apply { mkdirs() }
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        try {
            val renderer = PrintRenderer(context)
            val queue = PrintJobManager(File(root, "queue"), PrinterManager(ConnectionFactory(context)),
                renderer, Diagnostics(File(root, "test.log")), scope)
            ServerSocket(0, 1, InetAddress.getByName("127.0.0.1")).use { server ->
                server.soTimeout = 10_000
                val capture = async(Dispatchers.IO) {
                    server.accept().use { client ->
                        client.soTimeout = 10_000
                        client.getInputStream().readBytes()
                    }
                }
                val profile = PrinterProfile(name = "Local printer", address = "127.0.0.1", port = server.localPort,
                    feedMm = 0, capabilities = PrinterCapabilities(pauseMs = 0))
                val settings = config.saveProfile(profile)
                val chosen = config.activeFortunes.lines.lastOrNull()
                val id = queue.enqueue(null, settings, chosen)
                val state = withTimeout(15_000) {
                    queue.jobs.first { jobs -> jobs.any { it.id == id && !it.state.active } }.single()
                }
                assertEquals(JobState.TRANSFERRED, state.state)
                val received = capture.await()
                assertEquals(chosen, state.fortune)
                val expected = PackedRaster.from(renderer.render(null, profile, settings.camera.aspect, settings.preset, settings.style, settings.receipt, chosen))
                val payload = mutableListOf<Byte>()
                assertArrayEquals(byteArrayOf(27, 64), received.copyOf(2))
                var offset = 2
                while (offset < received.size) {
                    assertArrayEquals(byteArrayOf(29, 118, 48, 0), received.copyOfRange(offset, offset + 4))
                    val rowBytes = received[offset + 4].toInt() and 0xff
                    val rows = received[offset + 6].toInt() and 0xff
                    assertEquals(expected.rowBytes, rowBytes)
                    payload.addAll(received.copyOfRange(offset + 8, offset + 8 + rowBytes * rows).toList())
                    offset += 8 + rowBytes * rows
                }
                assertArrayEquals(expected.bytes, payload.toByteArray())
                queue.cleanup()
                assertFalse(File(root, "queue/$id/raster.bin").exists())
            }
        } finally {
            scope.cancel()
            root.deleteRecursively()
        }
    }

    @Test fun persistedDrawsSkipTestsAndRetriesAndResumeAfterRestart() = runBlocking {
        val root = File(context.cacheDir, "draw-test-${UUID.randomUUID()}").apply { mkdirs() }
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        try {
            val directory = File(root, "queue")
            val profile = PrinterProfile.preview()
            val bank = FortuneBank("импорт.txt", listOf("Один", "Два", "Один"))
            val settings = BoothSettings(receipt = ReceiptLayout(enabled = true), fortunes = bank).saveProfile(profile)
            val driver = object : PrinterDriver {
                override val id = "escpos"
                override suspend fun probe(profile: PrinterProfile) = Unit
                override suspend fun print(profile: PrinterProfile, raster: PackedRaster, beforeTransfer: suspend () -> Unit): PrintCompletion {
                    throw IOException("unplugged")
                }
            }
            fun manager() = PrintJobManager(directory, PrinterManager(ConnectionFactory(context), listOf(driver)),
                PrintRenderer(context), Diagnostics(File(root, "test.log")), scope)
            val source = File(root, "input.jpg")
            context.resources.openRawResource(pechek.turbo.R.drawable.test_photo).use { source.writeBytes(it.readBytes()) }
            var queue = manager()
            suspend fun finished(id: String) = withTimeout(60_000) {
                queue.jobs.first { jobs -> jobs.any { it.id == id && !it.state.active } }.first { it.id == id }
            }
            val first = finished(queue.enqueue(source, settings))
            assertTrue(first.fortune in bank.lines)
            val progress = File(directory, "custom.draw")
            val saved = progress.readBytes()
            assertEquals("Один", finished(queue.enqueue(null, settings, "Один")).fortune)
            assertTrue(queue.retry(first.id, false))
            assertEquals(first.fortune, finished(first.id).fortune)
            assertArrayEquals(saved, progress.readBytes())
            assertTrue(queue.remove(first.id))
            queue = manager()
            val second = finished(queue.enqueue(source, settings))
            assertTrue(second.fortune in bank.lines)
            assertFalse(second.fortune == first.fortune)
        } finally {
            scope.cancel()
            root.deleteRecursively()
        }
    }

    @Test fun unreadableJournalIsRetainedAndRestoredWithoutSending() = runBlocking {
        val root = File(context.cacheDir, "recovery-" + UUID.randomUUID())
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        try {
            val directory = File(root, "queue")
            val damaged = File(directory, "damaged").apply { mkdirs() }
            val partial = File(directory, "partial").apply { mkdirs() }
            val jpeg = File(damaged, "source.jpg").apply { writeBytes(byteArrayOf(1, 2)) }
            val journal = File(damaged, "job.json").apply { writeText("{") }
            val queue = PrintJobManager(directory, PrinterManager(ConnectionFactory(context)), PrintRenderer(context),
                Diagnostics(File(root, "test.log")), scope)
            queue.resumePending()
            assertEquals(2, queue.unreadableCount.value)
            assertTrue(jpeg.isFile)
            val preset = pechek.turbo.imageprocessing.PrintPreset.POSTER
            val profile = PrinterProfile.sam4sDirect().copy(sideMm = 1, rightMm = 4)
            val entry = PrintJob("damaged", System.currentTimeMillis(), JobState.WAITING, profile, preset,
                pechek.turbo.settings.StyleSettings(preset.defaults), pechek.turbo.settings.PhotoAspect.SQUARE, false)
            journal.writeText(entry.encode())
            queue.cleanup()
            assertEquals(1, queue.unreadableCount.value)
            assertEquals(recoveredJob(entry), queue.jobs.value.single())
            queue.eraseUnreadable()
            assertFalse(partial.exists())
            assertTrue(jpeg.exists())
            assertTrue(queue.remove(entry.id))
            assertFalse(damaged.exists())
            assertEquals(0, queue.unreadableCount.value)
        } finally {
            scope.cancel()
            root.deleteRecursively()
        }
    }

    @Test fun interruptionAfterTransferStartedPersistsAndRequiresExplicitRetry() = runBlocking {
        val root = File(context.cacheDir, "queue-test-${UUID.randomUUID()}").apply { mkdirs() }
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val secondScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        try {
            val renderer = PrintRenderer(context)
            val records = Diagnostics(File(root, "test.log"))
            val factory = ConnectionFactory(context)
            val driver = object : PrinterDriver {
                override val id = "escpos"
                override suspend fun probe(profile: PrinterProfile) = Unit
                override suspend fun print(profile: PrinterProfile, raster: PackedRaster, beforeTransfer: suspend () -> Unit): PrintCompletion {
                    beforeTransfer()
                    throw IOException("Connection lost after first band")
                }
            }
            val directory = File(root, "queue")
            val queue = PrintJobManager(directory, PrinterManager(factory, listOf(driver)), renderer, records, scope)
            val settings = BoothSettings(receipt = ReceiptLayout(enabled = true),
                fortunes = FortuneBank("Зима.txt", listOf("До встречи!", "До свидания!")))
            val id = queue.enqueue(null, settings.saveProfile(PrinterProfile.preview()))
            val job = withTimeout(10_000) { queue.jobs.first { it.any { job -> job.state == JobState.UNKNOWN } }.single() }
            assertEquals(id, job.id)
            assertTrue(File(root, "queue/$id/raster.bin").isFile)
            val restarted = PrintJobManager(directory, PrinterManager(factory), renderer, records, secondScope)
            restarted.resumePending()
            val restored = withTimeout(10_000) { restarted.jobs.first { it.isNotEmpty() }.single() }
            assertEquals(JobState.UNKNOWN, restored.state)
            assertTrue(job.fortune in settings.fortunes.lines)
            assertEquals(job.fortune, restored.fortune)
            assertEquals(settings.receipt, restored.receipt)
            assertFalse(restarted.retry(id, confirmedUnknown = false))
            assertTrue(restarted.remove(id))
            assertFalse(File(root, "queue/$id").exists())
        } finally {
            scope.cancel()
            secondScope.cancel()
            root.deleteRecursively()
        }
    }
}
