package pechek.turbo.printer.ethernet

import android.hardware.usb.UsbConfiguration
import android.hardware.usb.UsbConstants
import android.hardware.usb.UsbDevice
import android.hardware.usb.UsbDeviceConnection
import android.hardware.usb.UsbEndpoint
import android.hardware.usb.UsbInterface
import android.hardware.usb.UsbManager
import pechek.turbo.printer.PrinterException
import pechek.turbo.printer.PrinterIssue
import java.io.Closeable
import java.io.IOException

internal val UsbDevice.isAsix88179A: Boolean
    get() = vendorId == 0x0b95 && productId == 0x1790 &&
        (version.substringBefore('.').toIntOrNull() ?: 0) >= 2

internal interface CableLink : Closeable {
    override fun close() = Unit
    val mac: ByteArray
    fun send(frame: ByteArray)
    fun receive(timeout: Int, onFrame: (ByteArray, Int, Int) -> Unit)
}

internal class AsixUsbEthernetLink private constructor(
    private val usb: UsbDeviceConnection,
    private val control: UsbInterface,
    private val idleData: UsbInterface,
    private val selectedData: UsbInterface,
    private val previousConfiguration: UsbConfiguration?,
    private val input: UsbEndpoint,
    private val output: UsbEndpoint,
    private val parameters: NcmParameters?,
    override val mac: ByteArray,
) : CableLink {
    private val receiveBuffer = ByteArray(parameters?.inputSize ?: 1514)
    private var sequence = 0

    override fun send(frame: ByteArray) {
        val transfer = parameters?.let { encodeNcmFrame(frame, sequence++, it, output.maxPacketSize) } ?: frame
        val count = usb.bulkTransfer(output, transfer, transfer.size, TRANSFER_TIMEOUT)
        if (count != transfer.size) throw PrinterException(PrinterIssue.CONNECTION, "USB Ethernet write returned $count/${transfer.size}")
        if (parameters == null && transfer.size % output.maxPacketSize == 0 &&
            usb.bulkTransfer(output, ByteArray(0), 0, TRANSFER_TIMEOUT) != 0
        ) throw PrinterException(PrinterIssue.CONNECTION, "USB Ethernet packet delimiter failed")
    }

    override fun receive(timeout: Int, onFrame: (ByteArray, Int, Int) -> Unit) {
        val count = usb.bulkTransfer(input, receiveBuffer, receiveBuffer.size, timeout)
        if (count <= 0) return
        if (parameters != null) decodeNcmFrames(receiveBuffer, count, onFrame)
        else if (count >= 14) onFrame(receiveBuffer, 0, count)
    }

    override fun close() {
        try {
            runCatching { usb.setInterface(idleData) }
            runCatching { usb.releaseInterface(selectedData) }
            runCatching { usb.releaseInterface(control) }
            previousConfiguration?.let { runCatching { usb.setConfiguration(it) } }
        } finally {
            usb.close()
        }
    }

    companion object {
        private const val TRANSFER_TIMEOUT = 1000

        fun open(manager: UsbManager, device: UsbDevice): AsixUsbEthernetLink {
            require(device.isAsix88179A)
            val usb = manager.openDevice(device)
                ?: throw PrinterException(PrinterIssue.USB_MISSING, "ASIX AX88179A unavailable")
            var control: UsbInterface? = null
            var data: UsbInterface? = null
            var idle: UsbInterface? = null
            var previous: UsbConfiguration? = null
            try {
                val configurations = (0 until device.configurationCount).map(device::getConfiguration)
                val current = usb.readControl(0x80, 8, 0, 0, 1).firstOrNull()?.toInt()?.and(0xff)
                if (current == null) throw IOException("Could not read the ASIX USB configuration")
                val descriptors = usb.rawDescriptors ?: throw IOException("ASIX USB descriptors unavailable")
                val candidate = configurations.sortedBy { it.id != current }.firstNotNullOfOrNull { config ->
                    discoverEthernet(config, descriptors)
                } ?: throw PrinterException(PrinterIssue.UNREACHABLE, "This ASIX firmware exposes no CDC-NCM or CDC-ECM USB configuration")

                if (candidate.configuration.id != current) {
                    if (!usb.setConfiguration(candidate.configuration)) throw IOException("Could not select CDC Ethernet USB configuration")
                    previous = configurations.find { it.id == current }
                }
                if (!usb.claimInterface(candidate.control, true)) throw IOException("CDC Ethernet control interface is busy")
                control = candidate.control
                if (!usb.claimInterface(candidate.activeData, true)) throw IOException("CDC Ethernet data interface is busy")
                data = candidate.activeData
                idle = candidate.idleData
                if (!usb.setInterface(candidate.idleData)) throw IOException("Could not pause CDC Ethernet data interface")

                val mac = readMac(usb, candidate.descriptors.macString)
                val number = candidate.control.id
                val capabilities = candidate.descriptors.capabilities
                val parameters = if (capabilities == null) null else {
                    val parameters = NcmParameters.read(usb.readControl(0xa1, 0x80, 0, number, 28))
                    if (parameters.supportsNtb32) usb.writeControl(0x84, 0, number)
                    val inputSize = ByteArray(4).apply { littleEndian().putInt(parameters.inputSize) }
                    usb.writeControl(0x86, 0, number, inputSize)
                    if (capabilities and 0x10 != 0) usb.writeControl(0x8a, 0, number)
                    parameters
                }
                if (!usb.setInterface(candidate.activeData)) throw IOException("Could not start CDC Ethernet data interface")
                if (capabilities == null || capabilities and 0x01 != 0) usb.writeControl(0x43, 0x0c, number)

                return AsixUsbEthernetLink(usb, control, candidate.idleData, data, previous,
                    candidate.input, candidate.output, parameters, mac)
            } catch (error: Throwable) {
                idle?.let { runCatching { usb.setInterface(it) } }
                data?.let { runCatching { usb.releaseInterface(it) } }
                control?.let { runCatching { usb.releaseInterface(it) } }
                previous?.let { runCatching { usb.setConfiguration(it) } }
                usb.close()
                if (error is IOException && error !is PrinterException) {
                    throw PrinterException(PrinterIssue.CONNECTION, error.message ?: "ASIX USB Ethernet connection failed", error)
                }
                throw error
            }
        }

        private fun readMac(usb: UsbDeviceConnection, index: Int): ByteArray {
            val languages = usb.readControl(0x80, 6, 0x0300, 0, 255)
            if (languages.size < 4 || languages[1].toInt() != 3) throw IOException("ASIX USB string languages unavailable")
            val language = languages.littleEndian().u16(2)
            val descriptor = usb.readControl(0x80, 6, 0x0300 or index, language, 255)
            if (descriptor.size < 2 || descriptor[1].toInt() != 3) throw IOException("ASIX Ethernet MAC descriptor unavailable")
            val size = descriptor[0].toInt() and 0xff
            if (size !in 2..descriptor.size) throw IOException("Invalid ASIX Ethernet MAC descriptor length")
            val address = descriptor.copyOfRange(2, size).toString(Charsets.UTF_16LE)
            if (!address.matches(Regex("[0-9A-Fa-f]{12}"))) throw IOException("Invalid ASIX Ethernet MAC")
            return ByteArray(6) { address.substring(it * 2, it * 2 + 2).toInt(16).toByte() }
        }

        private fun UsbDeviceConnection.readControl(requestType: Int, request: Int, value: Int, index: Int, size: Int): ByteArray {
            val bytes = ByteArray(size)
            val count = controlTransfer(requestType, request, value, index, bytes, size, TRANSFER_TIMEOUT)
            if (count < 0) throw IOException("CDC Ethernet control read 0x${request.toString(16)} failed")
            return bytes.copyOf(count)
        }

        private fun UsbDeviceConnection.writeControl(request: Int, value: Int, index: Int, data: ByteArray? = null) {
            val size = data?.size ?: 0
            val count = controlTransfer(0x21, request, value, index, data, size, TRANSFER_TIMEOUT)
            if (count != size) throw IOException("CDC Ethernet control write 0x${request.toString(16)} failed")
        }
    }
}

private data class CdcEthernetInterface(
    val configuration: UsbConfiguration,
    val control: UsbInterface,
    val idleData: UsbInterface,
    val activeData: UsbInterface,
    val input: UsbEndpoint,
    val output: UsbEndpoint,
    val descriptors: CdcEthernetDescriptors,
)

private fun discoverEthernet(config: UsbConfiguration, bytes: ByteArray): CdcEthernetInterface? {
    val interfaces = (0 until config.interfaceCount).map(config::getInterface)
    val control = interfaces.firstOrNull {
        it.interfaceClass == UsbConstants.USB_CLASS_COMM && it.interfaceSubclass in listOf(0x06, 0x0d) &&
            it.alternateSetting == 0
    } ?: return null
    val descriptors = findCdcEthernetDescriptors(bytes, config.id, control.id, ncm = control.interfaceSubclass == 0x0d)
        ?: return null
    val data = interfaces.filter { it.interfaceClass == UsbConstants.USB_CLASS_CDC_DATA && it.id == descriptors.dataInterface }
    val idle = data.firstOrNull { it.alternateSetting == 0 } ?: return null
    for (active in data.filter { it.alternateSetting != 0 }) {
        val endpoints = (0 until active.endpointCount).map(active::getEndpoint)
            .filter { it.type == UsbConstants.USB_ENDPOINT_XFER_BULK }
        val input = endpoints.firstOrNull { it.direction == UsbConstants.USB_DIR_IN }
        val output = endpoints.firstOrNull { it.direction == UsbConstants.USB_DIR_OUT }
        if (input != null && output != null) return CdcEthernetInterface(config, control, idle, active, input, output, descriptors)
    }
    return null
}

internal data class CdcEthernetDescriptors(val dataInterface: Int, val macString: Int, val capabilities: Int?)

internal fun findCdcEthernetDescriptors(
    bytes: ByteArray,
    configuration: Int,
    control: Int,
    ncm: Boolean,
): CdcEthernetDescriptors? {
    var position = 0
    var configMatches = false
    var interfaceMatches = false
    var dataInterface: Int? = null
    var macString: Int? = null
    var capabilities: Int? = null
    fun byte(offset: Int) = bytes[position + offset].toInt() and 0xff

    while (position + 2 <= bytes.size) {
        val length = byte(0)
        if (length < 2 || length > bytes.size - position) return null
        when (byte(1)) {
            2 -> if (length >= 6) {
                configMatches = byte(5) == configuration
                interfaceMatches = false
            }
            4 -> if (length >= 4) {
                interfaceMatches = configMatches && byte(2) == control && byte(3) == 0
            }
            0x24 -> if (interfaceMatches && length >= 4) {
                when (byte(2)) {
                    0x06 -> if (length >= 5 && byte(3) == control) dataInterface = byte(4)
                    0x0f -> if (byte(3) != 0) macString = byte(3)
                    0x1a -> if (length >= 6) capabilities = byte(5)
                }
            }
        }
        if (dataInterface != null && macString != null && (!ncm || capabilities != null)) {
            return CdcEthernetDescriptors(dataInterface, macString, if (ncm) capabilities else null)
        }
        position += length
    }
    return null
}
