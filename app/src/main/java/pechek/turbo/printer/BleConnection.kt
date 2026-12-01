package pechek.turbo.printer

import android.annotation.SuppressLint
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothGatt
import android.bluetooth.BluetoothGattCallback
import android.bluetooth.BluetoothGattCharacteristic
import android.bluetooth.BluetoothProfile
import android.bluetooth.BluetoothStatusCodes
import android.content.Context
import android.os.Build
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.withTimeoutOrNull
import java.util.UUID

internal object BlePrinterProtocol {
    // PT-210 firmware variants expose either the FF00 or the Microchip ISSC UART.
    val characteristics = listOf(
        UUID.fromString("0000ff00-0000-1000-8000-00805f9b34fb") to UUID.fromString("0000ff02-0000-1000-8000-00805f9b34fb"),
        UUID.fromString("49535343-fe7d-4ae5-8fa9-9fafd205e455") to UUID.fromString("49535343-8841-43f4-a8d4-ecbe34729bb3"),
    )
}

@SuppressLint("MissingPermission")
internal class BleConnection private constructor(
    private val gatt: BluetoothGatt,
    private val output: BluetoothGattCharacteristic,
    private val responses: Channel<Unit>,
) : PrinterConnection {
    private val withResponse = (output.properties and BluetoothGattCharacteristic.PROPERTY_WRITE) != 0
    private val writeType = if (withResponse) BluetoothGattCharacteristic.WRITE_TYPE_DEFAULT else BluetoothGattCharacteristic.WRITE_TYPE_NO_RESPONSE

    override suspend fun write(bytes: ByteArray) {
        var offset = 0
        while (offset < bytes.size) {
            val count = minOf(20, bytes.size - offset)
            val packet = bytes.copyOfRange(offset, offset + count)
            val accepted = if (Build.VERSION.SDK_INT >= 33) {
                gatt.writeCharacteristic(output, packet, writeType) == BluetoothStatusCodes.SUCCESS
            } else {
                @Suppress("DEPRECATION")
                output.run {
                    this.writeType = this@BleConnection.writeType
                    value = packet
                    gatt.writeCharacteristic(this)
                }
            }
            if (!accepted) throw PrinterException(PrinterIssue.CONNECTION, "BLE rejected write")
            withTimeoutOrNull(2500) { responses.receive() }
                ?: throw PrinterException(PrinterIssue.CONNECTION, "BLE write timeout")
            offset += count
            if (!withResponse) delay(15)
        }
    }

    override suspend fun readStatus(): Int = throw PrinterException(PrinterIssue.UNREACHABLE, "BLE status is not enabled")

    override fun close() {
        try { gatt.disconnect() } finally { gatt.close() }
    }

    companion object {
        suspend fun open(context: Context, device: BluetoothDevice): BleConnection {
            val connected = Channel<Unit>(1)
            val services = Channel<Unit>(1)
            val writes = Channel<Unit>(1)
            val callbacks = object : BluetoothGattCallback() {
                override fun onConnectionStateChange(gatt: BluetoothGatt, status: Int, newState: Int) {
                    if (newState == BluetoothProfile.STATE_CONNECTED && status == BluetoothGatt.GATT_SUCCESS) {
                        connected.trySend(Unit)
                    } else if (status != BluetoothGatt.GATT_SUCCESS || newState == BluetoothProfile.STATE_DISCONNECTED) {
                        val error = PrinterException(PrinterIssue.CONNECTION, "BLE disconnected ($status/$newState)")
                        connected.close(error)
                        services.close(error)
                        writes.close(error)
                    }
                }

                override fun onServicesDiscovered(gatt: BluetoothGatt, status: Int) {
                    if (status == BluetoothGatt.GATT_SUCCESS) services.trySend(Unit)
                    else services.close(PrinterException(PrinterIssue.CONNECTION, "BLE discovery failed ($status)"))
                }

                override fun onCharacteristicWrite(gatt: BluetoothGatt, characteristic: BluetoothGattCharacteristic, status: Int) {
                    if (status == BluetoothGatt.GATT_SUCCESS) writes.trySend(Unit)
                    else writes.close(PrinterException(PrinterIssue.CONNECTION, "BLE write failed ($status)"))
                }
            }
            val gatt = device.connectGatt(context, false, callbacks, BluetoothDevice.TRANSPORT_LE)
                ?: throw PrinterException(PrinterIssue.CONNECTION, "BLE connectGatt failed")
            try {
                withTimeoutOrNull(10_000) { connected.receive() }
                    ?: throw PrinterException(PrinterIssue.CONNECTION, "BLE connect timeout")
                if (!gatt.discoverServices()) throw PrinterException(PrinterIssue.CONNECTION, "BLE service discovery rejected")
                withTimeoutOrNull(6000) { services.receive() }
                    ?: throw PrinterException(PrinterIssue.CONNECTION, "BLE service discovery timeout")
                val output = BlePrinterProtocol.characteristics.firstNotNullOfOrNull { (service, characteristic) ->
                    gatt.getService(service)?.getCharacteristic(characteristic)?.takeIf {
                        it.properties and (BluetoothGattCharacteristic.PROPERTY_WRITE or BluetoothGattCharacteristic.PROPERTY_WRITE_NO_RESPONSE) != 0
                    }
                } ?: throw PrinterException(PrinterIssue.UNREACHABLE, "Supported BLE print characteristic not found")
                return BleConnection(gatt, output, writes)
            } catch (error: Exception) {
                gatt.close()
                throw error
            }
        }
    }
}
