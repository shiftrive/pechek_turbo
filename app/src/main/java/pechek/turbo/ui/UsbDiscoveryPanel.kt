package pechek.turbo.ui

import android.content.BroadcastReceiver
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.hardware.usb.UsbManager
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.size
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import pechek.turbo.printer.*

internal class UsbScan {
    var refresh by mutableIntStateOf(0)
    var running by mutableStateOf(false)
    var inventory by mutableStateOf<UsbInventory?>(null)
    var failed by mutableStateOf(false)
    var disconnected by mutableStateOf(false)

    fun start(manual: Boolean = false, detached: Boolean = false) {
        running = manual
        disconnected = detached
        failed = false
        refresh++
    }
}

@Composable
internal fun rememberUsbScan(model: BoothViewModel): UsbScan {
    val context = LocalContext.current
    val scan = remember { UsbScan() }
    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) { if (!scan.running) scan.start() }
    DisposableEffect(context) {
        val receiver = object : BroadcastReceiver() {
            override fun onReceive(context: Context, intent: Intent) {
                scan.start(detached = intent.action == UsbManager.ACTION_USB_DEVICE_DETACHED)
            }
        }
        ContextCompat.registerReceiver(context, receiver, IntentFilter().apply {
            addAction(UsbManager.ACTION_USB_DEVICE_ATTACHED)
            addAction(UsbManager.ACTION_USB_DEVICE_DETACHED)
        }, ContextCompat.RECEIVER_NOT_EXPORTED)
        onDispose { context.unregisterReceiver(receiver) }
    }
    LaunchedEffect(scan.refresh) {
        try {
            // Android exposes a snapshot. Re-read it while hubs and newly powered peripherals enumerate.
            repeat(if (scan.running) 6 else 1) {
                if (it != 0) delay(400)
                scan.inventory = model.app.discovery.usbDevices()
            }
        } catch (error: CancellationException) {
            throw error
        } catch (error: Exception) {
            scan.inventory = null
            scan.failed = true
            model.report("USB discovery", error)
        }
        scan.running = false
    }
    return scan
}

@Composable
internal fun UsbButton(scan: UsbScan) {
    OutlinedButton(onClick = { scan.start(manual = !scan.running) }) {
        if (scan.running) CircularProgressIndicator(Modifier.size(16.dp), strokeWidth = 2.dp)
        Text(if (scan.running) tr(" Стоп", " Stop") else "USB")
    }
}

@Composable
internal fun UsbResults(scan: UsbScan, model: BoothViewModel, onEdit: (PrinterCandidate) -> Unit) {
    val inventory = scan.inventory
    val devices = inventory?.devices.orEmpty()
    val summary = when {
        scan.failed -> tr("Не удалось прочитать список USB. Повторите поиск.", "Could not list USB devices. Try again.")
        scan.running -> tr("Идёт поиск USB… Найдено ${devices.size}", "Searching USB… Found ${devices.size}")
        inventory == null -> tr("Проверка USB…", "Checking USB…")
        !inventory.host -> tr("Android не сообщает о поддержке USB Host.", "Android does not report USB Host support.")
        devices.isEmpty() -> tr("Android не видит USB-устройств. Проверьте питание, OTG и кабель с передачей данных.",
            "Android sees no USB devices. Check power, OTG and the data cable.")
        else -> tr("USB-устройств найдено — ${devices.size}", "USB devices found — ${devices.size}")
    }
    if (scan.disconnected) Text(tr("USB-устройство отключено", "USB device disconnected"))
    Text(summary, style = MaterialTheme.typography.bodyMedium)
    for (device in devices) key(device.id, device.address.substringBefore('/')) {
        val ambiguous = devices.count { it.address.substringBefore('/') == device.address.substringBefore('/') } > 1 &&
            ('/' !in device.address || devices.count { it.address == device.address } > 1)
        UsbDeviceRow(device, model, ambiguous, { scan.start() }, onEdit)
    }
}

@Composable
private fun UsbDeviceRow(
    device: UsbEntry, model: BoothViewModel, ambiguous: Boolean, refresh: () -> Unit, onEdit: (PrinterCandidate) -> Unit,
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val ru = LocalRussian.current
    var busy by remember { mutableStateOf(false) }
    var result by remember { mutableStateOf("") }
    var printerId by remember { mutableStateOf<UsbPrinterIdentity?>(null) }
    var identity by remember { mutableStateOf<String?>(null) }
    var confirm by remember { mutableStateOf(false) }
    var copied by remember(device) { mutableStateOf(false) }
    val description = when {
        device.cable -> tr("UGREEN CM475 · см. поиск по кабелю ниже", "UGREEN CM475 · see wired discovery below")
        device.network == "RNDIS" -> tr("USB RNDIS · поиск ККТ Штрих-М по USB-кабелю. Только для подключённой кассы.",
            "USB RNDIS · find Shtrih-M over USB. Use only with a directly connected register.")
        device.network != null -> tr("Сетевой интерфейс USB · ${device.network}. Для кассы в этом режиме нужен сетевой драйвер ККТ.",
            "USB network interface · ${device.network}. Cash registers in this mode require a network driver.")
        device.serialPorts > 1 -> tr("Несколько COM-портов. Автовыбор недоступен.", "Multiple COM ports. Automatic selection unavailable.")
        device.printer || device.serial -> listOfNotNull(if (device.printer) "USB Printer Class" else null,
            if (device.serial) "USB Serial" else null).joinToString(" · ")
        else -> tr("Устройство видно, подходящий USB-драйвер не найден.", "Device visible, no matching USB driver.")
    }
    val access = if (device.allowed) tr("Доступ разрешён", "Access granted") else tr("Нет разрешения USB", "No USB permission")
    val identification = printerId?.name?.ifBlank { null } ?: device.name
    val suggested = Template.suggest(identification)
    Text(device.name, style = MaterialTheme.typography.titleMedium)
    Text(description)
    if (identification != device.name) Text(identification)
    printerId?.commands?.takeIf { it.isNotBlank() }?.let {
        Text(tr("Принтер сообщает о поддержке · $it", "Printer reports · $it"))
    }
    if (suggested != Template.CUSTOM && identity == null && !device.fiscalHint) {
        Text(tr("Подходящий шаблон · ", "Suggested preset · ") + suggested.title + " · " + suggested.dots)
    }
    Text(device.descriptors + "\n" + access, style = MaterialTheme.typography.bodySmall)
    fun check(type: Transport?, fiscal: Boolean = false) {
        if (busy) return
        busy = true
        result = ""
        copied = false
        scope.launch {
            try {
                if (type == null) {
                    context.allowUsbEntry(device)
                    refresh()
                } else {
                    val profile = PrinterProfile(name = device.name, transport = type, address = device.address,
                        baudRate = if (fiscal) 115200 else 9600)
                    if (fiscal) {
                        identity = model.app.printer.identifyCashRegister(profile)
                    } else {
                        printerId = model.app.printer.inspectUsb(profile)
                        result = if (printerId?.escPos == true) {
                            if (ru) "Принтер заявил ESC/POS. Проверьте печать шкалой." else "Reports ESC/POS. Try the ruler test."
                        } else if (ru) "Порт открыт. Поддержка ESC/POS не проверена." else "Port opened. ESC/POS unverified."
                    }
                }
            } catch (error: CancellationException) {
                throw error
            } catch (error: Exception) {
                model.report("USB check", error)
                result = when ((error as? PrinterException)?.issue) {
                    PrinterIssue.PERMISSION -> if (ru) "Нет разрешения. Повторите запрос." else "Access not granted. Try again."
                    PrinterIssue.USB_MISSING -> if (ru) "Устройство недоступно. Повторите поиск." else "Device unavailable. Scan again."
                    PrinterIssue.OFFLINE -> if (ru) "У кассы есть незавершённый обмен." else "Register has a pending response."
                    PrinterIssue.UNREACHABLE -> if (fiscal) {
                        if (ru) "Нет корректного ответа Штрих-М по USB Serial." else "No valid Shtrih-M reply over USB serial."
                    } else if (ru) "Интерфейс не поддерживается." else "Unsupported interface."
                    else -> if (ru) "Не удалось открыть порт или выполнить обмен. Проверьте, свободен ли порт."
                        else "USB communication failed. Check whether the port is busy."
                }
                refresh()
            } finally {
                busy = false
            }
        }
    }
    if (busy) Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
        CircularProgressIndicator(Modifier.size(16.dp), strokeWidth = 2.dp)
        Text(if (device.allowed) tr("Проверка связи…", "Checking connection…")
            else tr("Ожидание разрешения Android…", "Waiting for Android permission…"))
    }
    if (result.isNotEmpty() && device.network != "RNDIS") Text(result)
    identity?.let { Text(tr("ККТ ответила · $it", "Register responded · $it")) }
    if (device.network == "RNDIS" && !device.cable) {
        if (ambiguous && device.allowed) Text(tr("Подключите одну ККТ.", "Connect a single register."))
        else RegisterSearch(device, model, refresh) { result = it; copied = false }
    } else if (device.fiscalHint || identity != null) Text(tr("Для печати фото на ККТ требуется отдельный драйвер. Доступна только диагностика.",
        "Photo printing on a fiscal register requires a separate driver. Diagnostics only."))
    if (!device.cable && device.network != "RNDIS" && (device.printer || device.serial)) {
        when {
            !device.allowed -> OutlinedButton(onClick = { check(null) }, enabled = !busy) {
                Text(tr("Разрешить доступ USB", "Grant USB access"))
            }
            ambiguous -> Text(tr("Отключите второе устройство с таким же VID:PID.", "Disconnect the second device with this VID:PID."))
            else -> {
                if (device.serial) OutlinedButton(onClick = { confirm = true }, enabled = !busy) {
                    Text(tr("Проверить ККТ · Штрих-М", "Check register · Shtrih-M"))
                }
                if (identity == null && !device.fiscalHint) {
                    Text(tr("Добавляйте только принтеры с поддержкой ESC/POS.", "Only add printers that support ESC/POS."),
                        style = MaterialTheme.typography.bodySmall)
                    for (type in listOfNotNull(if (device.printer) Transport.USB else null,
                        if (device.serial) Transport.USB_SERIAL else null)) {
                        val label = if (type == Transport.USB) "USB" else "Serial"
                        TextButton(onClick = { check(type) }, enabled = !busy) {
                            Text(if (type == Transport.USB) tr("Запросить модель и команды", "Read model and commands")
                                else tr("Проверить порт · $label", "Test port · $label"))
                        }
                        OutlinedButton(enabled = !busy, onClick = {
                            onEdit(PrinterCandidate(identification, type, device.address))
                        }) { Text(tr("Добавить ESC/POS · $label", "Add ESC/POS · $label")) }
                    }
                }
            }
        }
    }
    if (confirm) ConfirmDialog(tr("Проверить ККТ?", "Check register?"),
        tr("Только для касс Штрих-М, включая РИТЕЙЛ-01ФМ. Запросить модель по USB Serial без печати?",
            "For Shtrih-M registers including RETAIL-01FM only. Request the model over USB serial without printing?"),
        tr("Проверить", "Check"), { confirm = false }) { confirm = false; check(Transport.USB_SERIAL, true) }
    TextButton(onClick = {
        val text = listOfNotNull(device.descriptors, description, access, printerId?.name, printerId?.commands, result, identity).joinToString("\n")
        context.getSystemService(ClipboardManager::class.java)?.setPrimaryClip(ClipData.newPlainText("USB", text))
        copied = true
    }) { Text(if (copied) tr("Скопировано", "Copied") else tr("Скопировать диагностику USB", "Copy USB diagnostics")) }
}
