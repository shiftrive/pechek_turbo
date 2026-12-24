package pechek.turbo.printer

import pechek.turbo.printer.ethernet.RndisStage
import com.dantsu.escposprinter.EscPosPrinterCommands
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

internal enum class PrintCompletion { TRANSFERRED, PRINTED }

internal interface PrinterDriver {
    val id: String
    suspend fun probe(profile: PrinterProfile)
    suspend fun print(profile: PrinterProfile, raster: PackedRaster, beforeTransfer: suspend () -> Unit): PrintCompletion
}

internal class EscPosDriver(private val connections: ConnectionFactory) : PrinterDriver {
    override val id = "escpos"

    override suspend fun probe(profile: PrinterProfile) {
        connections.open(profile).use { it.checkStatus(profile.capabilities.status) }
    }

    override suspend fun print(
        profile: PrinterProfile, raster: PackedRaster, beforeTransfer: suspend () -> Unit,
    ): PrintCompletion {
        val capabilities = profile.capabilities
        require(raster.width == profile.dotWidth)
        connections.open(profile).use { connection ->
            connection.checkStatus(capabilities.status)
            beforeTransfer()
            connection.write(EscPosPrinterCommands.RESET_PRINTER)
            if (capabilities.densityControl && profile.densityStep != 0) {
                connection.write(byteArrayOf(0x1d, 0x28, 0x4b, 2, 0, 49, profile.densityStep.toByte()))
            }
            if (capabilities.speedControl && profile.speedLevel > 0) {
                connection.write(byteArrayOf(0x1d, 0x28, 0x4b, 2, 0, 50, profile.speedLevel.toByte()))
            }
            repeat(profile.copies) {
                if (it > 0) connection.checkStatus(capabilities.status)
                for (command in imageCommands(raster, capabilities)) {
                    currentCoroutineContext().ensureActive()
                    connection.write(command)
                    delay(capabilities.pauseMs.toLong())
                }
                var feed = profile.dots(profile.feedMm)
                while (feed > 0) {
                    val dots = minOf(255, feed)
                    connection.write(byteArrayOf(0x1b, 0x4a, dots.toByte()))
                    feed -= dots
                }
                if (profile.autoCut && capabilities.cutter == Cutter.PARTIAL) {
                    connection.write(byteArrayOf(0x1d, 0x56, 66, 0))
                }
            }
            connection.checkStatus(capabilities.status)
        }
        return PrintCompletion.TRANSFERRED
    }

    private suspend fun PrinterConnection.checkStatus(protocol: StatusProtocol) {
        if (protocol == StatusProtocol.NONE) return
        suspend fun request(kind: Int): Int {
            write(byteArrayOf(0x10, 0x04, kind.toByte()))
            val result = readStatus()
            if (result !in 0..255 || result and 0x93 != 0x12) {
                throw PrinterException(PrinterIssue.UNREACHABLE, "Malformed DLE EOT status ($kind/$result)")
            }
            return result
        }
        val offline = request(2)
        if (offline and 0x04 != 0) throw PrinterException(PrinterIssue.COVER)
        if (offline and 0x20 != 0 || request(4) and 0x60 == 0x60) throw PrinterException(PrinterIssue.PAPER)
        if (offline and 0x40 != 0) {
            val error = request(3)
            if (protocol == StatusProtocol.AURA && error and 0x40 != 0 && request(2) and 0x04 == 0) {
                throw PrinterException(PrinterIssue.OVERHEAT)
            }
            throw PrinterException(PrinterIssue.OFFLINE, "Printer error flags: $error")
        }
        if (request(1) and 0x08 != 0) throw PrinterException(PrinterIssue.OFFLINE)
    }
}

internal fun imageCommands(raster: PackedRaster, capabilities: PrinterCapabilities): Sequence<ByteArray> = sequence {
    val stride = raster.rowBytes
    if (capabilities.raster == RasterMode.COLUMN) {
        // The library transposes 24-row bands without changing any monochrome pixel.
        yield(EscPosPrinterCommands.LINE_SPACING_24)
        for (row in 0 until raster.height step 24) {
            val lines = minOf(24, raster.height - row)
            val command = EscPosPrinterCommands.initGSv0Command(stride, lines)
            raster.bytes.copyInto(command, 8, row * stride, (row + lines) * stride)
            // ESC * requires the complete 24-dot column format. Split writes, not the command.
            val band = EscPosPrinterCommands.convertGSv0ToEscAsterisk(command)[1]
            for (start in band.indices step capabilities.blockBytes) {
                yield(band.copyOfRange(start, minOf(band.size, start + capabilities.blockBytes)))
            }
        }
        yield(byteArrayOf(0x1b, 0x32))
    } else {
        val rows = ((capabilities.blockBytes - 15) / stride).coerceIn(1, 128)
        for (row in 0 until raster.height step rows) {
            val lines = minOf(rows, raster.height - row)
            if (capabilities.raster == RasterMode.RASTER) {
                val command = EscPosPrinterCommands.initGSv0Command(stride, lines)
                raster.bytes.copyInto(command, 8, row * stride, (row + lines) * stride)
                yield(command)
            } else {
                val size = lines * stride + 10
                val command = ByteArray(size + 5)
                byteArrayOf(0x1d, 0x28, 0x4c, size.toByte(), (size shr 8).toByte(),
                    48, 112, 48, 1, 1, 49, raster.width.toByte(), (raster.width shr 8).toByte(),
                    lines.toByte(), (lines shr 8).toByte()).copyInto(command)
                raster.bytes.copyInto(command, 15, row * stride, (row + lines) * stride)
                yield(command)
                yield(byteArrayOf(0x1d, 0x28, 0x4c, 2, 0, 48, 50))
            }
        }
    }
}

internal class PrinterManager(
    private val factory: ConnectionFactory,
    vendorDrivers: List<PrinterDriver> = emptyList(),
) {
    private val register = ShtrihDriver(factory)
    val authorizedRegister = register.authorized
    private val drivers = (listOf(EscPosDriver(factory), register) + vendorDrivers).associateBy { it.id }
    private val channel = Mutex()

    private fun driver(profile: PrinterProfile) = drivers[profile.driver]
        ?: throw PrinterException(PrinterIssue.UNREACHABLE, "Driver '${profile.driver}' unavailable")

    suspend fun probe(profile: PrinterProfile) = withContext(Dispatchers.IO) {
        channel.withLock { driver(profile).probe(profile) }
    }

    suspend fun findRegister(
        entry: UsbEntry, ip: String, port: Int, automatic: Boolean, progress: (RndisStage) -> Unit,
    ) = withContext(Dispatchers.IO) {
        channel.withLock { factory.findRegister(entry, ip, port, automatic, progress) }
    }

    suspend fun authorizeRegister(profile: PrinterProfile, password: Int) = withContext(Dispatchers.IO) {
        channel.withLock { register.authorize(profile, password) }
    }

    suspend fun forgetRegister() = channel.withLock { register.forget() }

    suspend fun inspectUsb(profile: PrinterProfile) = withContext(Dispatchers.IO) {
        require(profile.transport == Transport.USB || profile.transport == Transport.USB_SERIAL)
        channel.withLock { factory.openUsb(profile).use { (it as? UsbPrinterConnection)?.identity() } }
    }

    suspend fun identifyCashRegister(profile: PrinterProfile) = withContext(Dispatchers.IO) {
        require(profile.transport == Transport.USB_SERIAL)
        channel.withLock { factory.openUsb(profile, shtrih = true).use { it.identifyShtrih() } }
    }

    suspend fun discoverCable(saved: List<PrinterProfile>) = withContext(Dispatchers.IO) {
        channel.withLock { factory.discoverCable(saved.filter { it.transport == Transport.DIRECT_ETHERNET }) }
    }

    suspend fun testDirectEthernet(profile: PrinterProfile) = withContext(Dispatchers.IO) {
        require(profile.transport == Transport.DIRECT_ETHERNET)
        channel.withLock {
            factory.open(profile).use { it.write("Ethernet print test\n".toByteArray(Charsets.US_ASCII)) }
        }
    }

    suspend fun print(profile: PrinterProfile, raster: PackedRaster, beforeTransfer: suspend () -> Unit): PrintCompletion =
        withContext(Dispatchers.IO) {
            channel.withLock { driver(profile).print(profile, raster, beforeTransfer) }
        }
}
