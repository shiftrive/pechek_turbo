package pechek.turbo.printer.ethernet

import android.hardware.usb.UsbDevice
import android.hardware.usb.UsbManager
import android.os.SystemClock
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import pechek.turbo.printer.PrinterConnection
import pechek.turbo.printer.PrinterException
import pechek.turbo.printer.PrinterIssue
import pechek.turbo.printer.PrinterProfile
import java.io.IOException
import java.security.SecureRandom
import java.util.concurrent.atomic.AtomicBoolean

internal const val SAM4S_ADDRESS = "192.168.0.253"
internal const val SAM4S_PORT = 6001

internal object NativeDirectTcp {
    init { System.loadLibrary("pechek_direct_ethernet") }

    external fun start(mac: ByteArray, seed: Int, localIp: Int, peerIp: Int, printerPort: Int): Boolean
    external fun tick()
    external fun receiveFrame(buffer: ByteArray, offset: Int, length: Int): Int
    external fun nextFrame(buffer: ByteArray): Int
    external fun queue(buffer: ByteArray, offset: Int, length: Int): Int
    external fun flush(): Int
    external fun pending(): Int
    external fun state(): Int
    external fun readByte(): Int
    external fun finish()
    external fun stop()
}

internal class DirectEthernetConnection private constructor(
    private val usbLink: CableLink,
    private val peerMac: ByteArray?,
) : PrinterConnection {
    private val frame = ByteArray(1514)
    private var closed = false

    override suspend fun write(bytes: ByteArray) {
        val deadline = SystemClock.elapsedRealtime() + 8_000
        var offset = 0
        checkActive()
        while (offset < bytes.size) {
            currentCoroutineContext().ensureActive()
            checkDeadline(deadline, "Printer did not accept the Ethernet print data")
            checkActive()
            val written = NativeDirectTcp.queue(bytes, offset, bytes.size - offset)
            if (written < 0 || NativeDirectTcp.flush() < 0) disconnected()
            offset += written
            sendFrames()
            if (written == 0) pump()
        }
        // RNDIS is used only for the acknowledged register protocol. A write is followed by
        // a read (or the next ENQ). Do not stall every control byte on delayed TCP ACKs.
        if (usbLink is RndisUsbLink) return
        while (NativeDirectTcp.pending() != 0) {
            currentCoroutineContext().ensureActive()
            checkDeadline(deadline, "Printer did not acknowledge the Ethernet print data")
            checkActive()
            pump()
        }
        if (NativeDirectTcp.state() < 0) disconnected()
    }

    override suspend fun readStatus(): Int {
        val deadline = SystemClock.elapsedRealtime() + 2_500
        while (true) {
            currentCoroutineContext().ensureActive()
            val value = NativeDirectTcp.readByte()
            if (value >= 0) {
                sendFrames()
                return value
            }
            checkActive()
            checkDeadline(deadline, "No printer status over direct Ethernet")
            pump()
        }
    }

    private fun sendFrames() {
        while (true) {
            val size = NativeDirectTcp.nextFrame(frame)
            if (size == 0) return
            if (size < 0) disconnected()
            usbLink.send(frame.copyOf(size))
        }
    }

    suspend fun maintainRegister() {
        check(usbLink is RndisUsbLink)
        checkActive()
        pump(5)
        checkActive()
    }

    private suspend fun pump(timeout: Int = 40) {
        if (usbLink is RndisUsbLink) usbLink.keepAlive()
        try {
            NativeDirectTcp.tick()
            sendFrames()
            usbLink.receive(timeout) { data, offset, length ->
                if (peerMac != null && peerMac.indices.any { peerMac[it] != data[offset + 6 + it] }) return@receive
                if (NativeDirectTcp.receiveFrame(data, offset, length) < 0) disconnected()
            }
            sendFrames()
        } catch (error: IOException) {
            if (error is PrinterException) throw error
            throw PrinterException(PrinterIssue.CONNECTION, error.message ?: "Invalid USB Ethernet transfer", error)
        }
    }

    private fun checkActive() {
        if (closed || NativeDirectTcp.state() != ACTIVE) disconnected()
    }

    override fun close() {
        if (closed) return
        closed = true
        try {
            NativeDirectTcp.finish()
            runCatching { sendFrames() }
        } finally {
            try {
                NativeDirectTcp.stop()
                usbLink.close()
            } finally {
                inUse.set(false)
            }
        }
    }

    companion object {
        private const val ACTIVE = 1
        private val inUse = AtomicBoolean()

        // A USB cable can also terminate at a switch. Check before claiming a temporary address.
        private suspend fun chooseLocal(link: CableLink, peer: Int, occupied: Set<Int>): Int? {
            val prefix = peer and -256
            val candidates = listOf(localAddress(peer), prefix or 241, prefix or 242, prefix or 243)
            for (candidate in candidates.distinct()) {
                if (candidate == peer || candidate in occupied) continue
                var conflict = false
                repeat(2) {
                    link.send(arpProbe(link.mac, candidate))
                    val until = SystemClock.elapsedRealtime() + 180
                    while (!conflict && SystemClock.elapsedRealtime() < until) {
                        currentCoroutineContext().ensureActive()
                        link.receive(35) { frame, start, size ->
                            if (readCablePeer(frame, start, size, link.mac)?.ip == candidate) conflict = true
                        }
                    }
                }
                if (!conflict) return candidate
            }
            return null
        }

        private suspend fun connect(link: CableLink, local: Int, ip: Int, port: Int, mac: String, timeout: Long): DirectEthernetConnection? {
            val expected = mac.takeIf { it.isNotEmpty() }?.split(':')?.map { it.toInt(16).toByte() }?.toByteArray()
            val connection = DirectEthernetConnection(link, expected)
            if (!NativeDirectTcp.start(link.mac, SecureRandom().nextInt(), local, ip, port)) {
                throw PrinterException(PrinterIssue.CONNECTION, "Could not initialize direct Ethernet TCP")
            }
            val deadline = SystemClock.elapsedRealtime() + timeout
            while (NativeDirectTcp.state() == 0 && SystemClock.elapsedRealtime() < deadline) {
                currentCoroutineContext().ensureActive()
                connection.pump()
            }
            return connection.takeIf { NativeDirectTcp.state() == ACTIVE }
        }

        suspend fun discover(manager: UsbManager, device: UsbDevice, saved: List<PrinterProfile>): List<CableEndpoint> {
            check(inUse.compareAndSet(false, true)) { "Ethernet adapter busy" }
            try {
                AsixUsbEthernetLink.open(manager, device).use { link ->
                    val peers = discoverPeers(link, saved.mapNotNull { ipv4(it.address) })
                    val found = mutableListOf<CableEndpoint>()
                    val occupied = peers.map { it.ip }.toSet()
                    for (peer in peers) {
                        val local = chooseLocal(link, peer.ip, occupied) ?: continue
                        val prior = saved.firstOrNull { it.peerMac == peer.mac || it.address == dotted(peer.ip) }
                        val ports = listOfNotNull(prior?.port, 6001, 9100).distinct()
                        for (port in ports) {
                            try {
                                val connected = connect(link, local, peer.ip, port, peer.mac, 1400) ?: continue
                                NativeDirectTcp.finish()
                                connected.sendFrames()
                                found.add(CableEndpoint(peer, port))
                                break
                            } finally { NativeDirectTcp.stop() }
                        }
                    }
                    return found
                }
            } catch (error: LinkageError) {
                throw PrinterException(PrinterIssue.UNREACHABLE, "Native direct Ethernet unavailable", error)
            } finally { inUse.set(false) }
        }

        suspend fun openRegister(
            manager: UsbManager, device: UsbDevice, ip: String, port: Int, expectedMac: String,
            automatic: Boolean, progress: (RndisStage) -> Unit,
        ): Pair<DirectEthernetConnection, CableEndpoint> {
            val target = requireNotNull(ipv4(ip))
            require(port in 1..65535)
            if (!inUse.compareAndSet(false, true)) throw PrinterException(PrinterIssue.CONNECTION, "USB link busy")
            var link: RndisUsbLink? = null
            try {
                progress(RndisStage.LINK)
                link = RndisUsbLink.open(manager, device)
                progress(RndisStage.ADDRESS)
                val peer = findRegister(link, target, automatic)
                if (expectedMac.isNotEmpty() && expectedMac != peer.mac)
                    throw PrinterException(PrinterIssue.USB_MISSING, "Different RNDIS peer")
                val local = chooseLocal(link, peer.ip, emptySet())
                    ?: throw PrinterException(PrinterIssue.NETWORK, "No local RNDIS address")
                progress(RndisStage.TCP)
                val session = connect(link, local, peer.ip, port, peer.mac, 4000)
                    ?: throw PrinterException(PrinterIssue.NETWORK, "No register TCP reply at " + dotted(peer.ip) + ":" + port)
                return session to CableEndpoint(peer, port)
            } catch (error: Throwable) {
                runCatching { NativeDirectTcp.stop() }
                runCatching { link?.close() }
                inUse.set(false)
                if (error is LinkageError) throw PrinterException(PrinterIssue.UNREACHABLE, "USB TCP unavailable", error)
                throw error
            }
        }

        suspend fun open(manager: UsbManager, device: UsbDevice, profile: PrinterProfile): DirectEthernetConnection {
            if (!inUse.compareAndSet(false, true)) throw PrinterException(PrinterIssue.CONNECTION, "Ethernet adapter is busy")
            var link: CableLink? = null
            try {
                link = AsixUsbEthernetLink.open(manager, device)
                val ip = requireNotNull(ipv4(profile.address))
                val local = chooseLocal(link, ip, emptySet())
                    ?: throw PrinterException(PrinterIssue.NETWORK, "No available cable address")
                return connect(link, local, ip, profile.port, profile.peerMac, 12_000)
                    ?: throw PrinterException(PrinterIssue.NETWORK, "No TCP reply from ${profile.address}:${profile.port}")
            } catch (error: Throwable) {
                try {
                    runCatching { NativeDirectTcp.stop() }
                    link?.close()
                } finally { inUse.set(false) }
                if (error is LinkageError) throw PrinterException(PrinterIssue.UNREACHABLE, "Native direct Ethernet unavailable", error)
                throw error
            }
        }

        private fun checkDeadline(deadline: Long, detail: String) {
            if (SystemClock.elapsedRealtime() >= deadline) throw PrinterException(PrinterIssue.CONNECTION, detail)
        }

        private fun disconnected(): Nothing =
            throw PrinterException(PrinterIssue.CONNECTION, "Printer closed the direct Ethernet TCP connection")
    }
}
