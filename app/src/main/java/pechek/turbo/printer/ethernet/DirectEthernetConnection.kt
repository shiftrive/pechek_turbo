package pechek.turbo.printer.ethernet

import android.hardware.usb.UsbDevice
import android.hardware.usb.UsbManager
import android.os.SystemClock
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import pechek.turbo.printer.PrinterConnection
import pechek.turbo.printer.PrinterException
import pechek.turbo.printer.PrinterIssue
import java.io.IOException
import java.security.SecureRandom
import java.util.concurrent.atomic.AtomicBoolean

internal const val SAM4S_ADDRESS = "192.168.0.253"
internal const val SAM4S_PORT = 6001

internal object NativeDirectTcp {
    init { System.loadLibrary("pechek_direct_ethernet") }

    external fun start(mac: ByteArray, seed: Int, printerPort: Int): Boolean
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
    private val usbLink: AsixUsbEthernetLink,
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

    private fun pump() {
        try {
            NativeDirectTcp.tick()
            sendFrames()
            usbLink.receive(40) { data, offset, length ->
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

        suspend fun open(manager: UsbManager, device: UsbDevice, port: Int): DirectEthernetConnection {
            if (!inUse.compareAndSet(false, true)) throw PrinterException(PrinterIssue.CONNECTION, "Ethernet adapter is busy")
            var link: AsixUsbEthernetLink? = null
            try {
                link = AsixUsbEthernetLink.open(manager, device)
                val connection = DirectEthernetConnection(link)
                try {
                    if (!NativeDirectTcp.start(link.mac, SecureRandom().nextInt(), port)) {
                        throw PrinterException(PrinterIssue.CONNECTION, "Could not initialize direct Ethernet TCP")
                    }
                } catch (error: LinkageError) {
                    throw PrinterException(PrinterIssue.UNREACHABLE, "Native direct Ethernet unavailable", error)
                }
                val deadline = SystemClock.elapsedRealtime() + 12_000
                while (NativeDirectTcp.state() == 0) {
                    currentCoroutineContext().ensureActive()
                    if (SystemClock.elapsedRealtime() >= deadline) {
                        throw PrinterException(PrinterIssue.NETWORK, "No TCP reply from $SAM4S_ADDRESS:$port over direct Ethernet")
                    }
                    connection.pump()
                }
                connection.checkActive()
                return connection
            } catch (error: Throwable) {
                try {
                    if (link != null) {
                        runCatching { NativeDirectTcp.stop() }
                        link.close()
                    }
                } finally {
                    inUse.set(false)
                }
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
