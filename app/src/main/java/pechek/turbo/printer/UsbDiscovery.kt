package pechek.turbo.printer

import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.hardware.usb.UsbConstants
import android.hardware.usb.UsbDevice
import android.hardware.usb.UsbManager
import androidx.core.content.ContextCompat
import androidx.core.content.IntentCompat
import com.hoho.android.usbserial.driver.UsbSerialProber
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import pechek.turbo.printer.ethernet.isAsix88179A
import java.util.UUID

internal data class UsbInterfaceInfo(val type: Int, val subclass: Int, val protocol: Int, val endpoints: List<String>) {
    val network get() = when {
        type == 224 && subclass == 1 && protocol == 3 -> "RNDIS"
        type == 2 && subclass == 2 && protocol == 255 -> "RNDIS"
        type == 2 && subclass == 6 -> "CDC ECM"
        type == 2 && subclass == 13 -> "CDC NCM"
        else -> null
    }
    override fun toString() = "%02X/%02X/%02X".format(type, subclass, protocol) + " " + endpoints.joinToString(" ")
}

internal data class UsbEntry(
    val id: Int, val name: String, val address: String, val allowed: Boolean,
    val interfaces: List<UsbInterfaceInfo>, val printer: Boolean, val serialPorts: Int, val cable: Boolean,
) {
    val network = interfaces.firstNotNullOfOrNull { it.network }
    val serial = serialPorts == 1 && network == null
    val fiscalHint = listOf("РИТЕЙЛ", "РИТЭЙЛ", "RETAIL-01", "RITEYL", "ШТРИХ", "SHTRIH", "ККТ", "ФИСКАЛ")
        .any { name.contains(it, ignoreCase = true) }
    val descriptors = "VID:PID " + address.substringBefore('/').uppercase() + " · #" + id +
        interfaces.joinToString("") { "\n$it" }
}

internal data class UsbInventory(val host: Boolean, val devices: List<UsbEntry>)

internal fun Context.readUsbInventory(): UsbInventory {
    val manager = usb() ?: return UsbInventory(false, emptyList())
    val devices = manager.deviceList.values.sortedBy { it.deviceId }.map { device ->
        val interfaces = List(device.interfaceCount) { index ->
            val intf = device.getInterface(index)
            val endpoints = List(intf.endpointCount) {
                val ep = intf.getEndpoint(it)
                val kind = when (ep.type) {
                    UsbConstants.USB_ENDPOINT_XFER_BULK -> "bulk"
                    UsbConstants.USB_ENDPOINT_XFER_INT -> "int"
                    UsbConstants.USB_ENDPOINT_XFER_ISOC -> "iso"
                    else -> "ctrl"
                }
                kind + if (ep.direction == UsbConstants.USB_DIR_OUT) "↓OUT" else "↑IN"
            }
            UsbInterfaceInfo(intf.interfaceClass, intf.interfaceSubclass, intf.interfaceProtocol, endpoints)
        }
        val name = listOfNotNull(runCatching { device.manufacturerName }.getOrNull(),
            runCatching { device.productName }.getOrNull()).distinct().joinToString(" ").trim().take(72)
        val allowed = runCatching { manager.hasPermission(device) }.getOrDefault(false)
        val ports = runCatching { UsbSerialProber.getDefaultProber().probeDevice(device)?.ports?.size }.getOrNull()
        UsbEntry(device.deviceId, name.ifBlank { "USB " + device.usbId() },
            if (allowed) device.usbAddress(manager) else device.usbId(), allowed, interfaces,
            findPrinterUsbInterface(device) != null, ports ?: 0, device.isAsix88179A)
    }
    return UsbInventory(devices.isNotEmpty() || packageManager.hasSystemFeature(PackageManager.FEATURE_USB_HOST), devices)
}

// Separate, single-use callbacks for each request. A grant for the Ethernet adapter must never
// complete a printer request. Trust the live USB manager, not extras supplied by a broadcast.
internal suspend fun Context.awaitUsbAccess(device: UsbDevice) = withContext(Dispatchers.IO) {
    val manager = usb() ?: throw PrinterException(PrinterIssue.USB_MISSING)
    if (manager.hasPermission(device)) return@withContext
    val action = packageName + ".USB_GRANT." + UUID.randomUUID()
    val response = CompletableDeferred<Unit>()
    val receiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            if (intent.action == action) response.complete(Unit)
            if (intent.action == UsbManager.ACTION_USB_DEVICE_DETACHED &&
                IntentCompat.getParcelableExtra(intent, UsbManager.EXTRA_DEVICE, UsbDevice::class.java)?.deviceId == device.deviceId
            ) response.completeExceptionally(PrinterException(PrinterIssue.USB_MISSING))
        }
    }
    val pending = PendingIntent.getBroadcast(this@awaitUsbAccess, device.deviceId,
        Intent(action).setPackage(packageName), PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_ONE_SHOT)
    ContextCompat.registerReceiver(this@awaitUsbAccess, receiver, IntentFilter(action).apply {
        addAction(UsbManager.ACTION_USB_DEVICE_DETACHED)
    }, ContextCompat.RECEIVER_NOT_EXPORTED)
    try {
        manager.requestPermission(device, pending)
        val received = withTimeoutOrNull(30_000) { response.await() }
        val current = manager.deviceList[device.deviceName]?.takeIf { it.usbId() == device.usbId() }
            ?: throw PrinterException(PrinterIssue.USB_MISSING)
        if (!manager.hasPermission(current)) throw PrinterException(PrinterIssue.PERMISSION,
            if (received == null) "USB permission timeout" else "USB permission denied")
    } finally {
        unregisterReceiver(receiver)
        pending.cancel()
    }
}

internal suspend fun Context.allowUsbEntry(entry: UsbEntry) {
    val device = usb()?.deviceList?.values?.singleOrNull {
        it.deviceId == entry.id && it.usbId() == entry.address.substringBefore('/')
    } ?: throw PrinterException(PrinterIssue.USB_MISSING)
    awaitUsbAccess(device)
}

internal interface UsbPrinterConnection : PrinterConnection {
    fun identity(): UsbPrinterIdentity?
}

internal data class UsbPrinterIdentity(val name: String, val commands: String) {
    val escPos get() = Regex("""(?i)(^|[^A-Z0-9])ESC[ /_-]*POS($|[^A-Z0-9])""").containsMatchIn(commands)
}

internal fun parsePrinterId(data: ByteArray, size: Int): UsbPrinterIdentity? {
    if (size !in 3..data.size) return null
    val length = (data[0].toInt() and 255) * 256 + (data[1].toInt() and 255)
    if (length !in 3..size) return null
    val fields = String(data, 2, length - 2, Charsets.US_ASCII).split(';')
        .filter { ':' in it }.associate {
            it.substringBefore(':').trim().uppercase() to it.substringAfter(':').filter { c -> c in ' '..'~' }.trim()
        }
    val name = listOfNotNull(fields["MFG"] ?: fields["MANUFACTURER"], fields["MDL"] ?: fields["MODEL"])
        .joinToString(" ").take(72)
    val commands = (fields["CMD"] ?: fields["COMMAND SET"]).orEmpty().take(128)
    return UsbPrinterIdentity(name, commands).takeIf { name.isNotBlank() || commands.isNotBlank() }
}
