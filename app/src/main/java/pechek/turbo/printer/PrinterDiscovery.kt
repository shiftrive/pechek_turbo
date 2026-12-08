package pechek.turbo.printer

import android.annotation.SuppressLint
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothDevice
import android.bluetooth.le.ScanCallback
import android.bluetooth.le.ScanFilter
import android.bluetooth.le.ScanResult
import android.bluetooth.le.ScanSettings
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.net.nsd.NsdManager
import android.net.nsd.NsdServiceInfo
import android.os.Build
import android.os.ParcelUuid
import androidx.core.content.ContextCompat
import androidx.core.content.IntentCompat
import com.hoho.android.usbserial.driver.UsbSerialProber
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import pechek.turbo.printer.ethernet.SAM4S_ADDRESS
import pechek.turbo.printer.ethernet.SAM4S_PORT
import pechek.turbo.printer.ethernet.isAsix88179A
import kotlin.coroutines.resume

data class PrinterCandidate(
    val name: String,
    val transport: Transport,
    val address: String,
    val port: Int = 9100,
    val paired: Boolean = false,
)

class PrinterDiscovery(private val context: Context) {
    fun usbDevices(): List<PrinterCandidate> {
        val manager = context.usb() ?: return emptyList()
        return manager.deviceList.values.flatMap { device ->
            val address = device.usbAddress(manager)
            val name = device.productName ?: "USB $address"
            buildList {
                if (device.isAsix88179A) add(PrinterCandidate("UGREEN CM475 · AX88179A",
                    Transport.DIRECT_ETHERNET, SAM4S_ADDRESS, SAM4S_PORT))
                if (findPrinterUsbInterface(device) != null) add(PrinterCandidate(name, Transport.USB, address))
                if (UsbSerialProber.getDefaultProber().probeDevice(device) != null) {
                    add(PrinterCandidate(name, Transport.USB_SERIAL, address))
                }
            }
        }
    }

    @SuppressLint("MissingPermission")
    suspend fun classic(onDevice: (PrinterCandidate) -> Unit) = withContext(Dispatchers.Main) {
        val adapter = context.bluetooth()?.takeIf { it.isEnabled } ?: throw PrinterException(PrinterIssue.BLUETOOTH_OFF)
        fun candidate(device: BluetoothDevice) = if (device.type != BluetoothDevice.DEVICE_TYPE_LE) {
            onDevice(PrinterCandidate(device.name ?: device.address, Transport.SPP, device.address,
                paired = device.bondState == BluetoothDevice.BOND_BONDED))
        } else Unit
        adapter.bondedDevices.forEach(::candidate)
        val receiver = object : BroadcastReceiver() {
            override fun onReceive(ctx: Context, intent: Intent) {
                IntentCompat.getParcelableExtra(intent, BluetoothDevice.EXTRA_DEVICE, BluetoothDevice::class.java)?.let(::candidate)
            }
        }
        ContextCompat.registerReceiver(context, receiver, IntentFilter(BluetoothDevice.ACTION_FOUND), ContextCompat.RECEIVER_EXPORTED)
        try {
            if (!adapter.startDiscovery()) throw PrinterException(PrinterIssue.CONNECTION, "Bluetooth Classic discovery not started")
            delay(12_000)
        } finally {
            runCatching { adapter.cancelDiscovery() }
            context.unregisterReceiver(receiver)
        }
    }

    @SuppressLint("MissingPermission")
    suspend fun ble(onDevice: (PrinterCandidate) -> Unit) = withContext(Dispatchers.Main) {
        val adapter = context.bluetooth()?.takeIf { it.isEnabled } ?: throw PrinterException(PrinterIssue.BLUETOOTH_OFF)
        val scanner = adapter.bluetoothLeScanner ?: throw PrinterException(PrinterIssue.UNREACHABLE, "BLE unavailable")
        val scanFailure = Channel<Int>(1)
        val callback = object : ScanCallback() {
            override fun onScanResult(callbackType: Int, result: ScanResult) {
                val device = result.device
                onDevice(PrinterCandidate(result.scanRecord?.deviceName ?: device.name ?: device.address, Transport.BLE, device.address))
            }
            override fun onScanFailed(errorCode: Int) { scanFailure.trySend(errorCode) }
        }
        val filters = BlePrinterProtocol.characteristics.map { (service, _) ->
            ScanFilter.Builder().setServiceUuid(ParcelUuid(service)).build()
        }
        scanner.startScan(filters, ScanSettings.Builder().setScanMode(ScanSettings.SCAN_MODE_LOW_LATENCY).build(), callback)
        try {
            withTimeoutOrNull(8000) { scanFailure.receive() }?.let {
                throw PrinterException(PrinterIssue.CONNECTION, "BLE scan failed ($it)")
            }
        } finally {
            runCatching { scanner.stopScan(callback) }
        }
    }

    suspend fun network(onDevice: (PrinterCandidate) -> Unit) = withContext(Dispatchers.Main) {
        val service = context.getSystemService(NsdManager::class.java)
            ?: throw PrinterException(PrinterIssue.NETWORK, "NSD unavailable")
        val found = Channel<NsdServiceInfo>(32)
        val discover = object : NsdManager.DiscoveryListener {
            override fun onStartDiscoveryFailed(type: String, code: Int) {
                found.close(PrinterException(PrinterIssue.NETWORK, "mDNS discovery failed ($code)"))
            }
            override fun onStopDiscoveryFailed(type: String, code: Int) = Unit
            override fun onDiscoveryStarted(type: String) = Unit
            override fun onDiscoveryStopped(type: String) = Unit
            override fun onServiceFound(info: NsdServiceInfo) { found.trySend(info) }
            override fun onServiceLost(info: NsdServiceInfo) = Unit
        }
        service.discoverServices("_pdl-datastream._tcp.", NsdManager.PROTOCOL_DNS_SD, discover)
        try {
            withTimeoutOrNull(9000) {
                val seen = mutableSetOf<String>()
                while (true) {
                    val info = found.receive()
                    if (!seen.add(info.serviceName)) continue
                    val resolved = withTimeoutOrNull(1800) { resolve(service, info) } ?: continue
                    @Suppress("DEPRECATION")
                    val addresses = if (Build.VERSION.SDK_INT >= 34) resolved.hostAddresses else listOfNotNull(resolved.host)
                    addresses.firstOrNull()?.hostAddress?.let {
                        onDevice(PrinterCandidate(resolved.serviceName, Transport.TCP, it, resolved.port))
                    }
                }
            }
        } finally {
            runCatching { service.stopServiceDiscovery(discover) }
            found.cancel()
        }
    }

    @Suppress("DEPRECATION")
    private suspend fun resolve(manager: NsdManager, info: NsdServiceInfo): NsdServiceInfo? =
        suspendCancellableCoroutine { continuation ->
            manager.resolveService(info, object : NsdManager.ResolveListener {
                override fun onResolveFailed(info: NsdServiceInfo, code: Int) = continuation.resume(null)
                override fun onServiceResolved(info: NsdServiceInfo) = continuation.resume(info)
            })
        }
}
