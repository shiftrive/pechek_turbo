package pechek.turbo.printer.ethernet

import android.hardware.usb.*
import android.os.SystemClock
import java.io.IOException
import java.nio.ByteBuffer
import kotlinx.coroutines.delay
import pechek.turbo.printer.*

internal class RndisUsbLink private constructor(
    private val usb: UsbDeviceConnection, private val control: UsbInterface, private val data: UsbInterface,
    private val input: UsbEndpoint, private val output: UsbEndpoint,
) : CableLink {
    override lateinit var mac: ByteArray
        private set
    private var requestId = 0
    private var limit = 0
    private val buffer = ByteArray(Rndis.RX_SIZE)
    private var initialized = false
    private var keepAliveAt = Long.MAX_VALUE

    private fun sendControl(message: ByteArray) {
        if (usb.controlTransfer(0x21, 0, 0, control.id, message, message.size, 800) != message.size)
            throw IOException("RNDIS SEND_ENCAPSULATED_COMMAND")
    }

    private suspend fun command(build: (Int) -> ByteArray): ByteBuffer {
        val request = build(++requestId)
        sendControl(request)
        val reply = ByteArray(1024)
        // Poll GET_ENCAPSULATED_RESPONSE. Some Android USB hosts do not deliver interrupt notifications.
        repeat(25) {
            delay(if (it == 0) 5 else 15)
            val count = usb.controlTransfer(0xa1, 1, 0, control.id, reply, reply.size, 120)
            Rndis.response(reply, count, request[0].toInt(), requestId)?.let { return it }
        }
        throw IOException("RNDIS response timeout, command " + request[0])
    }

    private suspend fun initialize() {
        val init = command(Rndis::init)
        initialized = true
        if (init.limit() < 52 || init.getInt(28) != 0) throw IOException("RNDIS medium is not 802.3")
        limit = init.getInt(36)
        if (limit < 104) throw IOException("Invalid RNDIS MaxTransferSize")
        mac = try {
            Rndis.mac(command { Rndis.query(it, Rndis.CURRENT_ADDRESS) })
        } catch (_: IOException) {
            Rndis.mac(command { Rndis.query(it, Rndis.PERMANENT_ADDRESS) })
        }
        command(Rndis::enable)
        keepAliveAt = SystemClock.elapsedRealtime() + 4000
    }

    suspend fun keepAlive() {
        if (SystemClock.elapsedRealtime() >= keepAliveAt) {
            command(Rndis::keepAlive)
            keepAliveAt = SystemClock.elapsedRealtime() + 4000
        }
    }

    override fun send(frame: ByteArray) {
        val packet = Rndis.encode(frame, output.maxPacketSize, limit)
        if (usb.bulkTransfer(output, packet, packet.size, 1000) != packet.size) throw IOException("RNDIS bulk OUT")
    }

    override fun receive(timeout: Int, onFrame: (ByteArray, Int, Int) -> Unit) {
        val size = usb.bulkTransfer(input, buffer, buffer.size, timeout)
        if (size > 0) Rndis.decode(buffer, size, onFrame)
    }

    override fun close() {
        if (initialized) runCatching { sendControl(Rndis.halt(++requestId)) }
        runCatching { usb.releaseInterface(data) }
        runCatching { usb.releaseInterface(control) }
        usb.close()
    }

    companion object {
        suspend fun open(manager: UsbManager, device: UsbDevice): RndisUsbLink {
            fun invalid(): Nothing = throw PrinterException(PrinterIssue.UNREACHABLE, "RNDIS control/data pair missing or ambiguous")
            val interfaces = List(device.interfaceCount) { device.getInterface(it) }
            val control = interfaces.singleOrNull {
                UsbInterfaceInfo(it.interfaceClass, it.interfaceSubclass, it.interfaceProtocol, emptyList()).network == "RNDIS"
            } ?: invalid()
            val data = interfaces.singleOrNull { it.interfaceClass == 10 && it.id == control.id + 1 && it.endpointCount >= 2 }
                ?: invalid()
            fun endpoint(direction: Int) = List(data.endpointCount) { data.getEndpoint(it) }.singleOrNull {
                it.type == UsbConstants.USB_ENDPOINT_XFER_BULK && it.direction == direction
            } ?: invalid()
            val input = endpoint(UsbConstants.USB_DIR_IN)
            val output = endpoint(UsbConstants.USB_DIR_OUT)
            val usb = manager.openDevice(device) ?: throw PrinterException(PrinterIssue.USB_MISSING)
            val link = RndisUsbLink(usb, control, data, input, output)
            try {
                if (!usb.claimInterface(control, true) || !usb.claimInterface(data, true)) throw IOException("RNDIS USB busy")
                if (data.alternateSetting != 0 && !usb.setInterface(data)) throw IOException("RNDIS alternate interface")
                link.initialize()
                return link
            } catch (e: Throwable) {
                link.close()
                throw e
            }
        }
    }
}
