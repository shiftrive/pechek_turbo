package pechek.turbo.printer

import android.Manifest
import android.annotation.SuppressLint
import android.app.PendingIntent
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.hardware.usb.UsbConstants
import android.hardware.usb.UsbDevice
import android.hardware.usb.UsbEndpoint
import android.hardware.usb.UsbManager
import androidx.core.content.ContextCompat
import com.hoho.android.usbserial.driver.UsbSerialPort
import com.hoho.android.usbserial.driver.UsbSerialProber
import kotlinx.coroutines.delay
import pechek.turbo.printer.ethernet.RndisStage
import pechek.turbo.printer.ethernet.CableEndpoint
import pechek.turbo.printer.ethernet.DirectEthernetConnection
import pechek.turbo.printer.ethernet.isAsix88179A
import java.io.Closeable
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.net.Inet6Address
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.Socket
import java.util.Locale
import java.util.UUID
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

enum class PrinterIssue {
    NO_PRINTER, BLUETOOTH_OFF, PERMISSION, USB_MISSING, NETWORK, CONNECTION, PAPER, COVER,
    OVERHEAT, OFFLINE, UNREACHABLE, NO_FACE, IMAGE, STORAGE, OUT_OF_MEMORY, INVALID_SETTINGS, INTERRUPTED, UNKNOWN, REGISTER_PASSWORD, REGISTER_LOGIN, REGISTER_CUTTER
}

class PrinterException(val issue: PrinterIssue, detail: String = issue.name, cause: Throwable? = null) :
    IOException(detail, cause)

interface PrinterConnection : Closeable {
    suspend fun write(bytes: ByteArray)
    suspend fun readStatus(): Int
}

internal fun Context.bluetooth() = getSystemService(BluetoothManager::class.java)?.adapter
internal fun Context.usb() = getSystemService(UsbManager::class.java)

internal fun UsbDevice.usbId() = String.format(Locale.ROOT, "%04x:%04x", vendorId, productId)
internal fun UsbDevice.usbAddress(manager: UsbManager): String {
    val serial = if (manager.hasPermission(this)) runCatching { serialNumber }.getOrNull() else null
    return if (serial.isNullOrBlank() || '/' in serial) usbId() else "${usbId()}/$serial"
}

internal fun findPrinterUsbInterface(device: UsbDevice): Pair<android.hardware.usb.UsbInterface, UsbEndpoint>? =
    (0 until device.interfaceCount).asSequence().map { device.getInterface(it) }
        .filter { it.interfaceClass == UsbConstants.USB_CLASS_PRINTER }
        .firstNotNullOfOrNull { intf ->
            (0 until intf.endpointCount).map { intf.getEndpoint(it) }.firstOrNull {
                it.direction == UsbConstants.USB_DIR_OUT && it.type == UsbConstants.USB_ENDPOINT_XFER_BULK
            }?.let { intf to it }
        }

class ConnectionFactory(private val context: Context) {
    internal val registerSession = RegisterSession()

    internal fun registerAttached(id: Int): Boolean {
        val manager = context.usb() ?: return false
        return manager.deviceList.values.any { it.deviceId == id && manager.hasPermission(it) }
    }

    internal suspend fun openRegister(profile: PrinterProfile, progress: (RndisStage) -> Unit): Pair<Int, PrinterConnection> {
        profile.validate()
        require(profile.transport == Transport.USB_RNDIS)
        progress(RndisStage.USB)
        val (manager, device) = usbDevice(profile)
        if (!manager.hasPermission(device)) throw PrinterException(PrinterIssue.PERMISSION)
        val connection = DirectEthernetConnection.openRegister(manager, device, profile.registerIp, profile.port,
            profile.peerMac, false, progress).first
        return device.deviceId to connection
    }

    fun cableAdapterId(): Int? = context.usb()?.deviceList?.values?.singleOrNull { it.isAsix88179A }?.deviceId

    internal suspend fun discoverCable(saved: List<PrinterProfile>): List<CableEndpoint> {
        val (manager, device) = usbDevice(PrinterProfile.sam4sDirect())
        if (!manager.hasPermission(device)) throw PrinterException(PrinterIssue.PERMISSION)
        return DirectEthernetConnection.discover(manager, device, saved)
    }

    suspend fun ensureUsbAccess(profile: PrinterProfile) {
        val (_, device) = usbDevice(profile, forPermission = true)
        context.awaitUsbAccess(device)
    }

    fun requestUsbPermission(profile: PrinterProfile) {
        val (manager, device) = usbDevice(profile, forPermission = true)
        if (manager.hasPermission(device)) return
        val intent = Intent("${context.packageName}.USB_PERMISSION").setPackage(context.packageName)
        val pending = PendingIntent.getBroadcast(
            context, device.deviceId, intent, PendingIntent.FLAG_MUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        manager.requestPermission(device, pending)
    }

    fun hasUsbPermission(profile: PrinterProfile): Boolean {
        val (manager, device) = usbDevice(profile, forPermission = true)
        return manager.hasPermission(device)
    }

    @SuppressLint("MissingPermission")
    suspend fun open(profile: PrinterProfile): PrinterConnection = when (profile.transport) {
        Transport.TCP -> openTcp(profile)
        Transport.SPP, Transport.BLE -> {
            if (android.os.Build.VERSION.SDK_INT >= 31 &&
                ContextCompat.checkSelfPermission(context, Manifest.permission.BLUETOOTH_CONNECT) != PackageManager.PERMISSION_GRANTED
            ) throw PrinterException(PrinterIssue.PERMISSION, "BLUETOOTH_CONNECT")
            val adapter = context.bluetooth()
            if (adapter?.isEnabled != true) throw PrinterException(PrinterIssue.BLUETOOTH_OFF)
            val device = adapter.getRemoteDevice(profile.address.uppercase(Locale.ROOT))
            if (profile.transport == Transport.SPP) openSpp(device) else BleConnection.open(context, device)
        }
        Transport.USB, Transport.USB_SERIAL -> openUsb(profile)
        Transport.USB_RNDIS -> openRegister(profile) {}.second
        Transport.DIRECT_ETHERNET -> {
            profile.validate()
            val (manager, device) = usbDevice(profile)
            if (!manager.hasPermission(device)) throw PrinterException(PrinterIssue.PERMISSION, "USB Host permission for ASIX AX88179A")
            DirectEthernetConnection.open(manager, device, profile)
        }
        Transport.SUNMI -> throw PrinterException(PrinterIssue.UNREACHABLE, "Select the SUNMI vendor driver")
    }

    private fun openTcp(profile: PrinterProfile): PrinterConnection {
        val socket = Socket()
        try {
            val addresses = InetAddress.getAllByName(profile.address).filter(::isLocalPrinterAddress)
            val address = addresses.firstOrNull { it.address.size == 4 } ?: addresses.firstOrNull()
                ?: throw PrinterException(PrinterIssue.NETWORK, "RAW destination must resolve to a local address")
            socket.connect(InetSocketAddress(address, profile.port), 4000)
            socket.soTimeout = 2000
            socket.tcpNoDelay = true
            return StreamConnection(socket, socket.getInputStream(), socket.getOutputStream())
        } catch (error: IOException) {
            socket.close()
            if (error is PrinterException) throw error
            throw PrinterException(PrinterIssue.NETWORK, "TCP connect failed (${error.javaClass.simpleName})", error)
        }
    }

    @SuppressLint("MissingPermission")
    private fun openSpp(device: BluetoothDevice): PrinterConnection {
        if (device.bondState != BluetoothDevice.BOND_BONDED) {
            throw PrinterException(PrinterIssue.PERMISSION, "Bluetooth Classic device is not paired")
        }
        val socket = device.createRfcommSocketToServiceRecord(UUID.fromString("00001101-0000-1000-8000-00805f9b34fb"))
        try {
            withIoTimeout(socket, 10) { socket.connect() }
            return StreamConnection(socket, socket.inputStream, socket.outputStream)
        } catch (error: Exception) {
            socket.close()
            throw error
        }
    }

    internal suspend fun findRegister(
        entry: UsbEntry, ip: String, port: Int, automatic: Boolean, progress: (RndisStage) -> Unit,
    ): PrinterProfile {
        val manager = context.usb() ?: throw PrinterException(PrinterIssue.USB_MISSING)
        val device = manager.deviceList.values.singleOrNull {
            it.deviceId == entry.id && it.usbId() == entry.address.substringBefore('/')
        } ?: throw PrinterException(PrinterIssue.USB_MISSING)
        if (!manager.hasPermission(device)) throw PrinterException(PrinterIssue.PERMISSION)
        val address = device.usbAddress(manager)
        registerSession.drop()
        val (link, endpoint) = DirectEthernetConnection.openRegister(manager, device, ip, port, "", automatic, progress)
        return try {
            progress(RndisStage.IDENTIFY)
            val name = link.identifyShtrih()
            progress(RndisStage.GRAPHICS)
            val info = link.readGraphicsInfo()
            PrinterProfile(name = name, model = name, manufacturer = "Штрих-М", driver = "shtrih",
                transport = Transport.USB_RNDIS, address = address, registerIp = endpoint.address, port = port,
                peerMac = endpoint.peer.mac, dotWidth = info.width, paperMm = if (info.width <= 384) 58 else 80)
                .also { profile ->
                    profile.validate()
                    registerSession.adopt(profile, device.deviceId, link)
                }
        } catch (error: Throwable) {
            link.close()
            throw error
        }
    }

    private fun usbDevice(profile: PrinterProfile, forPermission: Boolean = false): Pair<UsbManager, UsbDevice> {
        val manager = context.usb() ?: throw PrinterException(PrinterIssue.USB_MISSING)
        if (profile.transport == Transport.DIRECT_ETHERNET) {
            val adapter = manager.deviceList.values.singleOrNull { it.isAsix88179A }
                ?: throw PrinterException(PrinterIssue.USB_MISSING, "ASIX AX88179A adapter missing or ambiguous")
            return manager to adapter
        }
        val candidates = manager.deviceList.values.filter { it.usbId().equals(profile.address.substringBefore('/'), ignoreCase = true) }
        if (forPermission && candidates.size == 1 && !manager.hasPermission(candidates.single())) {
            return manager to candidates.single()
        }
        val device = if ('/' in profile.address) {
            candidates.firstOrNull { it.usbAddress(manager).equals(profile.address, ignoreCase = false) }
        } else candidates.singleOrNull()
        return manager to (device ?: throw PrinterException(PrinterIssue.USB_MISSING, "USB match absent or ambiguous"))
    }

    internal fun openUsb(profile: PrinterProfile, shtrih: Boolean = false): PrinterConnection {
        val (manager, device) = usbDevice(profile)
        if (!manager.hasPermission(device)) throw PrinterException(PrinterIssue.PERMISSION, "USB Host permission")
        return if (profile.transport == Transport.USB) {
            val (intf, output) = findPrinterUsbInterface(device)
                ?: throw PrinterException(PrinterIssue.UNREACHABLE, "USB Printer Class bulk OUT required")
            val input = (0 until intf.endpointCount).map { intf.getEndpoint(it) }.firstOrNull {
                it.direction == UsbConstants.USB_DIR_IN && it.type == UsbConstants.USB_ENDPOINT_XFER_BULK
            }
            val connection = manager.openDevice(device) ?: throw PrinterException(PrinterIssue.USB_MISSING)
            if (!connection.claimInterface(intf, true)) {
                connection.close()
                throw PrinterException(PrinterIssue.CONNECTION, "USB interface is busy")
            }
            object : UsbPrinterConnection {
                override fun identity(): UsbPrinterIdentity? {
                    // USB Printer Class GET_DEVICE_ID returns an IEEE 1284 string. No print data.
                    val data = ByteArray(1024)
                    val index = (intf.id shl 8) or intf.alternateSetting
                    val count = connection.controlTransfer(0xa1, 0, 0, index, data, data.size, 1200)
                    return parsePrinterId(data, count)
                }

                override suspend fun write(bytes: ByteArray) {
                    var offset = 0
                    while (offset < bytes.size) {
                        val count = connection.bulkTransfer(output, bytes, offset, bytes.size - offset, 3000)
                        if (count <= 0) throw PrinterException(PrinterIssue.USB_MISSING, "USB bulk OUT returned $count")
                        offset += count
                    }
                }

                override suspend fun readStatus(): Int {
                    val endpoint = input ?: throw PrinterException(PrinterIssue.UNREACHABLE, "USB has no bulk IN")
                    val buffer = ByteArray(endpoint.maxPacketSize)
                    val count = connection.bulkTransfer(endpoint, buffer, buffer.size, 2000)
                    if (count != 1) throw PrinterException(PrinterIssue.UNREACHABLE, "USB status returned $count bytes")
                    return buffer[0].toInt() and 0xff
                }

                override fun close() {
                    try { connection.releaseInterface(intf) } finally { connection.close() }
                }
            }
        } else {
            val driver = UsbSerialProber.getDefaultProber().probeDevice(device)
                ?: throw PrinterException(PrinterIssue.UNREACHABLE, "USB serial chipset not supported")
            val port = driver.ports.singleOrNull()
                ?: throw PrinterException(PrinterIssue.UNREACHABLE, "USB serial requires a single port")
            val connection = manager.openDevice(device) ?: throw PrinterException(PrinterIssue.USB_MISSING)
            try {
                port.open(connection)
                port.setParameters(profile.baudRate, 8, UsbSerialPort.STOPBITS_1, UsbSerialPort.PARITY_NONE)
                if (shtrih && driver is com.hoho.android.usbserial.driver.CdcAcmSerialDriver) {
                    port.dtr = true
                    port.rts = true
                }
            } catch (error: Exception) {
                runCatching { port.close() }
                connection.close()
                throw error
            }
            object : PrinterConnection {
                override suspend fun write(bytes: ByteArray) = port.write(bytes, 3000)
                private val input = SerialInput { port.read(it, 2000) }
                override suspend fun readStatus() = input.next()
                override fun close() = port.close()
            }
        }
    }
}

internal fun isLocalPrinterAddress(address: InetAddress): Boolean =
    address.isLoopbackAddress || address.isLinkLocalAddress || address.isSiteLocalAddress ||
        (address is Inet6Address && address.address[0].toInt() and 0xfe == 0xfc)

private val watchdog = Executors.newSingleThreadScheduledExecutor { Thread(it, "printer-io-watchdog").apply { isDaemon = true } }

private fun <T> withIoTimeout(device: Closeable, seconds: Long, operation: () -> T): T {
    val timeout = watchdog.schedule({ runCatching { device.close() } }, seconds, TimeUnit.SECONDS)
    return try { operation() } finally { timeout.cancel(false) }
}

private class StreamConnection(
    private val device: Closeable,
    private val input: InputStream,
    private val output: OutputStream,
) : PrinterConnection {
    override suspend fun write(bytes: ByteArray) = withIoTimeout(device, 5) {
        output.write(bytes)
        output.flush()
    }

    override suspend fun readStatus(): Int {
        repeat(40) {
            if (input.available() > 0) return withIoTimeout(device, 2) { input.read() }
            delay(50)
        }
        throw PrinterException(PrinterIssue.UNREACHABLE, "Printer status timeout")
    }

    override fun close() = device.close()
}
