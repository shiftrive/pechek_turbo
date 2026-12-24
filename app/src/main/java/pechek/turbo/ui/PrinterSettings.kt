package pechek.turbo.ui

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.Button
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import pechek.turbo.printer.Cutter
import pechek.turbo.printer.RegisterCut
import pechek.turbo.printer.PrinterCandidate
import pechek.turbo.printer.PrinterException
import pechek.turbo.printer.PrinterIssue
import pechek.turbo.printer.PrinterProfile
import pechek.turbo.printer.RasterMode
import pechek.turbo.printer.StatusProtocol
import pechek.turbo.printer.Template
import pechek.turbo.printer.applyTemplate
import pechek.turbo.printer.Transport
import pechek.turbo.settings.BoothSettings

private enum class Scan { CLASSIC, BLE, NETWORK }
@Composable
internal fun PrinterSettings(config: BoothSettings, model: BoothViewModel) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val wired by model.cable.collectAsStateWithLifecycle()
    val probe by model.probe.collectAsStateWithLifecycle()
    val usb = rememberUsbScan(model)
    var candidates by remember { mutableStateOf(emptyList<PrinterCandidate>()) }
    var search by remember { mutableStateOf<Scan?>(null) }
    var scanTask by remember { mutableStateOf<Job?>(null) }
    var issue by remember { mutableStateOf<PrinterIssue?>(null) }
    var onGranted by remember { mutableStateOf<(() -> Unit)?>(null) }
    var usbIssue by remember(usb.inventory) { mutableStateOf<PrinterIssue?>(null) }
    var registerBusy by remember(config.activeId) { mutableStateOf(false) }
    var registerChecks by remember { mutableStateOf(0) }
    var awaitingUsb by remember { mutableStateOf<PrinterProfile?>(null) }
    var editor by remember { mutableStateOf<PrinterProfile?>(null) }
    var deleting by remember { mutableStateOf<PrinterProfile?>(null) }
    val transportNames = transportLabels()
    val bluetoothClassic = tr("Bluetooth Classic", "Bluetooth Classic")

    val permissions = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { result ->
        val action = onGranted
        onGranted = null
        if (result.values.all { it }) action?.invoke() else issue = PrinterIssue.PERMISSION
    }
    fun requestBluetooth(scan: Boolean, action: () -> Unit) {
        val required = when {
            Build.VERSION.SDK_INT >= 31 && scan -> listOf(Manifest.permission.BLUETOOTH_CONNECT, Manifest.permission.BLUETOOTH_SCAN)
            Build.VERSION.SDK_INT >= 31 -> listOf(Manifest.permission.BLUETOOTH_CONNECT)
            scan -> listOf(Manifest.permission.ACCESS_FINE_LOCATION)
            else -> emptyList()
        }
        val missing = required.filter { ContextCompat.checkSelfPermission(context, it) != PackageManager.PERMISSION_GRANTED }
        if (missing.isEmpty()) action() else {
            onGranted = action
            permissions.launch(missing.toTypedArray())
        }
    }

    fun startScan(type: Scan) {
        if (search != null) return
        issue = null
        search = type
        val transport = when (type) { Scan.CLASSIC -> Transport.SPP; Scan.BLE -> Transport.BLE; Scan.NETWORK -> Transport.TCP }
        candidates = candidates.filter { it.transport != transport }
        fun add(candidate: PrinterCandidate) {
            candidates = candidates.filterNot { it.transport == candidate.transport && it.address == candidate.address } + candidate
        }
        scanTask = scope.launch {
            try {
                when (type) {
                    Scan.CLASSIC -> model.app.discovery.classic(::add)
                    Scan.BLE -> model.app.discovery.ble(::add)
                    Scan.NETWORK -> model.app.discovery.network(::add)
                }
            } catch (error: CancellationException) {
                throw error
            } catch (error: Exception) {
                model.report("discover/$type", error)
                issue = (error as? PrinterException)?.issue ?: PrinterIssue.CONNECTION
            } finally {
                search = null
            }
        }
    }

    fun connect(profile: PrinterProfile) {
        if (awaitingUsb != null || registerBusy) return
        if (profile.transport == Transport.USB_RNDIS) registerChecks++
        issue = null
        usbIssue = null
        when (profile.transport) {
            Transport.USB, Transport.USB_SERIAL, Transport.DIRECT_ETHERNET, Transport.USB_RNDIS -> {
                awaitingUsb = profile
                scope.launch {
                    try {
                        model.app.connections.ensureUsbAccess(profile)
                        model.probe(profile)
                    } catch (error: CancellationException) {
                        throw error
                    } catch (error: Exception) {
                        model.report("USB permission", error)
                        usbIssue = (error as? PrinterException)?.issue ?: PrinterIssue.PERMISSION
                    } finally {
                        awaitingUsb = null
                        usb.start()
                    }
                }
            }
            Transport.SPP, Transport.BLE -> requestBluetooth(false) { model.probe(profile) }
            Transport.TCP, Transport.SUNMI -> model.probe(profile)
        }
    }

    fun editCandidate(item: PrinterCandidate) {
        val profile = PrinterProfile(name = item.name, transport = item.transport, address = item.address, port = item.port)
        val template = Template.suggest(item.name)
        editor = applyTemplate(profile, template)
    }

    val editing = editor
    if (editing != null) {
        key(editing.id) {
            ConnectionEditor(editing, config.profiles.any { it.id == editing.id }, onCancel = { editor = null },
                onSaved = { model.update { config -> config.saveProfile(it) }; editor = null },
                onChange = { model.update { config -> config.saveProfile(it) } })
        }
        return
    }

    for (profile in config.profiles) {
        val isActive = profile.id == config.activeId
        Row(
            Modifier.fillMaxWidth().selectable(isActive, role = Role.RadioButton,
                onClick = { model.update { it.copy(activeId = profile.id) }; connect(profile) }),
            horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.CenterVertically,
        ) {
            RadioButton(selected = isActive, onClick = null)
            Column(Modifier.weight(1f)) {
                Text(profile.name, style = MaterialTheme.typography.titleMedium)
                Text(transportNames[profile.transport.ordinal] + " · ${profile.address}",
                    style = MaterialTheme.typography.bodySmall)
            }
            TextButton(onClick = { editor = profile }) { Text(tr("Изменить", "Edit")) }
        }
    }
    config.printer?.let { active ->
        val result = probe?.takeIf { it.profile.samePrintSetup(active) }
        val register = active.transport == Transport.USB_RNDIS
        val localUsb = register || active.transport == Transport.USB || active.transport == Transport.USB_SERIAL
        val usbMatches = usb.inventory?.devices?.filter {
            if ('/' in active.address && it.allowed) it.address == active.address
            else it.address.substringBefore('/').equals(active.address.substringBefore('/'), ignoreCase = true)
        }
        val language = if (register && active.useGraphics512) tr("Штрих-М · Графика-512", "Shtrih-M · Graphics-512")
            else if (register) "Штрих-М · C5" else if (active.transport == Transport.SUNMI) "SUNMI SDK" else "ESC/POS · " + active.capabilities.raster.label
        Text("$language · ${active.paperMm} " + tr("мм", "mm") + " · ${active.dotWidth} " + tr("точек", "dots") + " · ${active.dpi} dpi")
        val status = if (active.capabilities.status == StatusProtocol.NONE) tr("без опроса", "disabled") else active.capabilities.status.name
        val cut = if (active.autoCut) tr("включена", "enabled") else tr("выключена", "disabled")
        if (register) key(active.id, registerChecks) {
            Text(active.registerIp + ":" + active.port)
            RegisterAccess(active, model, enabled = awaitingUsb == null && probe?.running != true,
                onBusy = { busy ->
                    registerBusy = busy
                    if (busy) {
                        usbIssue = null
                        model.clearRegisterProbe()
                    }
                }) { usb.start() }
        }
        if (!register && active.transport != Transport.SUNMI) Text(tr("Запрос статуса — $status · Обрезка — $cut",
            "Status polling — $status · Cutting — $cut"), style = MaterialTheme.typography.bodySmall)
        if (awaitingUsb != null) Text(tr("Ожидание разрешения USB…", "Waiting for USB permission…"))
        else if (active.transport.usesUsb && usbIssue != null) Text(usbIssue!!.label(), color = MaterialTheme.colorScheme.error)
        else if (localUsb && usb.failed) Text(tr("Не удалось проверить USB.", "Could not check USB."))
        else if (localUsb && usbMatches != null && usbMatches.size > 1 && '/' !in active.address) {
            Text(tr("Несколько устройств с этим VID:PID. Уточните серийный номер.", "Multiple devices with this VID:PID. Specify a serial number."))
        }
        else if (localUsb && usbMatches != null && usbMatches.isEmpty()) Text(tr("USB-устройство сейчас не видно", "USB device not visible"))
        else if (localUsb && usbMatches?.singleOrNull()?.allowed == false) Text(tr("Нужен доступ USB. Нажмите «Подключиться».", "USB permission required. Tap Connect."))
        else if (result != null) Text(
            when {
                result.running -> tr("Проверка соединения…", "Checking connection…")
                result.issue != null -> result.issue.label()
                result.sentTestLine -> tr("Тестовая строка передана", "Test line sent")
                register -> tr("Касса ответила по USB", "Register responded over USB")
                active.transport == Transport.DIRECT_ETHERNET -> tr("Устройство ответило по TCP", "Device accepted the TCP connection")
                active.transport == Transport.SUNMI || active.capabilities.status != StatusProtocol.NONE -> tr("Принтер ответил", "Printer responded")
                active.transport == Transport.BLE -> tr("Характеристика печати найдена", "Print characteristic found")
                active.transport.usesUsb -> tr("Порт открыт. Поддержка ESC/POS не проверена.", "Port opened. ESC/POS unverified.")
                else -> tr("Соединение проверено", "Connection checked")
            }, style = MaterialTheme.typography.bodySmall,
        )
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedButton(onClick = { connect(active) }, enabled = !registerBusy && result?.running != true && search == null && awaitingUsb == null) {
                Text(tr("Подключиться", "Connect"))
            }
            TextButton(onClick = { deleting = active }) { Text(tr("Удалить профиль", "Delete profile")) }
        }
        if (active.transport == Transport.DIRECT_ETHERNET && result != null &&
            !result.running && result.issue == null && awaitingUsb == null
        ) {
            OutlinedButton(onClick = { model.probe(active, testLine = true) }) { Text(tr("Проверить строкой", "Send test line")) }
        }
        PrintCompatibility(config, model)
        TestPrint(config, model)
        HorizontalDivider()
    }
    Button(onClick = { editor = PrinterProfile() }) { Text(tr("Добавить вручную", "Add manually")) }
    Text(tr("Поиск устройств", "Discover devices"), style = MaterialTheme.typography.titleMedium)
    if (search != null) {
        TextButton(onClick = { scanTask?.cancel() }) { Text(tr("Остановить поиск", "Stop discovery")) }
    } else {
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedButton(onClick = { requestBluetooth(true) { startScan(Scan.CLASSIC) } }) { Text(bluetoothClassic) }
            OutlinedButton(onClick = { requestBluetooth(true) { startScan(Scan.BLE) } }) { Text("BLE") }
        }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedButton(onClick = { startScan(Scan.NETWORK) }) { Text(tr("Локальная сеть", "Local network")) }
            UsbButton(usb)
        }
    }
    UsbResults(usb, model, ::editCandidate)
    issue?.let { Text(it.label(), color = MaterialTheme.colorScheme.error) }
    if (issue == PrinterIssue.BLUETOOTH_OFF || candidates.any { it.transport == Transport.SPP && !it.paired }) {
        TextButton(onClick = { context.startActivity(Intent(Settings.ACTION_BLUETOOTH_SETTINGS)) }) {
            Text(tr("Настройки Bluetooth Android", "Android Bluetooth settings"))
        }
    }
    if (wired.running || wired.completed || wired.issue != null || usb.inventory?.devices?.any { it.cable } == true) {
        Text("UGREEN CM475 · AX88179A", style = MaterialTheme.typography.bodySmall)
        TextButton(onClick = { model.pollCable(force = true) }, enabled = !wired.running) {
            Text(if (wired.running) tr("Идёт поиск по кабелю…", "Searching the cable…")
                else tr("Найти по кабелю", "Find wired printers"))
        }
        wired.issue?.let { Text(it.label()) }
        if (wired.completed && wired.endpoints.isEmpty()) Text(tr("Порты печати не обнаружены", "No print ports found"))
        if (wired.endpoints.isNotEmpty()) {
            Text(tr("Выберите устройство для печати. Проверьте адрес и поддержку ESC/POS.",
                "Select a printer after checking its address and ESC/POS support."))
        }
        for (endpoint in wired.endpoints) {
            TextButton(onClick = { model.selectCable(endpoint) }) {
                Text("${endpoint.address}:${endpoint.port} · ${endpoint.peer.mac}")
            }
        }
    }
    if (candidates.isNotEmpty()) {
        if (candidates.any { it.transport != Transport.DIRECT_ETHERNET }) {
            Text(tr("Выберите устройство, если его интерфейс поддерживает команды ESC/POS.",
                "Select a device if its interface supports ESC/POS."), style = MaterialTheme.typography.bodySmall)
        }
        for (item in candidates) {
            if (item.transport == Transport.DIRECT_ETHERNET) continue
            val kind = when {
                item.transport == Transport.SPP && item.paired -> tr("Сопряжённое устройство", "Paired device")
                item.transport == Transport.SPP -> tr("Требуется сопряжение", "Pairing required")
                item.transport == Transport.BLE -> tr("Совместимость BLE требует проверки", "Verify BLE compatibility")
                else -> transportNames[item.transport.ordinal]
            }
            TextButton(onClick = {
                editCandidate(item)
            }) {
                Column {
                    Text(item.name)
                    Text("$kind · ${item.address}", style = MaterialTheme.typography.bodySmall)
                }
            }
        }
    }
    deleting?.let { profile ->
        ConfirmDialog(tr("Удалить профиль?", "Delete printer profile?"), profile.name,
            tr("Удалить", "Delete"), { deleting = null }) {
            model.update {
                val remaining = it.profiles.filterNot { item -> item.id == profile.id }
                it.copy(profiles = remaining, activeId = if (it.activeId == profile.id) remaining.firstOrNull()?.id else it.activeId)
            }
            deleting = null
        }
    }
}

@Composable
private fun ConnectionEditor(
    initial: PrinterProfile,
    existing: Boolean,
    onCancel: () -> Unit,
    onSaved: (PrinterProfile) -> Unit,
    onChange: (PrinterProfile) -> Unit,
) {
    var profile by remember { mutableStateOf(initial) }
    var template by remember { mutableStateOf(Template.suggest(initial.model)) }
    val transportNames = transportLabels()
    val valid = runCatching { profile.validate() }.isSuccess
    fun edit(change: (PrinterProfile) -> PrinterProfile) {
        val updated = change(profile)
        profile = updated
        if (existing && runCatching { updated.validate() }.isSuccess) onChange(updated)
    }
    TextButton(onClick = onCancel) { Text(tr("К списку принтеров", "Back to printers")) }
    Text(if (existing) tr("Профиль принтера", "Printer profile") else tr("Новый принтер", "New printer"),
        style = MaterialTheme.typography.titleLarge)
    if (initial.transport == Transport.USB_RNDIS) {
        Text(initial.name + " · " + initial.registerIp + ":" + initial.port)
        Text(tr("Чтобы изменить адрес или порт, заново найдите кассу в списке USB.", "To change IP or port, rediscover the register via USB."))
        Toggle(tr("Обратить порядок битов графики", "Reverse graphics bit order"), profile.reverseBits) { flip ->
            edit { it.copy(reverseBits = flip) }
        }
        Text(tr("Если тонкие линии на шкале разбиты на фрагменты по 8 точек, переключите порядок битов и повторите пробу.",
            "If ruler lines break into 8-dot segments, toggle bit order and repeat the test."))
        return
    }
    val custom = tr("Пользовательский", "Custom")
    val unit = tr("мм", "mm")
    val only = tr("только режим ESC/POS", "ESC/POS mode only")
    val options = Template.entries.filter { it != Template.SUNMI || profile.transport == Transport.SUNMI || profile.address.isBlank() }
    Choice(tr("Шаблон печати", "Print preset"), options, template,
        { if (it == Template.CUSTOM) custom else it.title + " · ${it.paper} $unit / ${it.dots}" +
            (if (it.checkEmulation) " · $only" else "") }) { selected ->
        template = selected
        edit { current -> if (selected == Template.CUSTOM) current else applyTemplate(current, selected) }
    }
    if (template.checkEmulation) Text(tr("Проверьте режим ESC/POS в самотесте принтера. Для фирменного режима нужен другой драйвер.",
        "Verify ESC/POS emulation on the printer self-test. Native modes require a different driver."))
    if (profile.transport != Transport.SUNMI) Text(tr("Шаблон задаёт начальные параметры. Проверьте растр на короткой шкале.",
        "Presets provide initial settings. Check graphics with the short ruler test."), style = MaterialTheme.typography.bodySmall)

    OutlinedTextField(profile.name, { value -> edit { it.copy(name = value.take(72)) } },
        label = { Text(tr("Название", "Name")) }, singleLine = true, modifier = Modifier.fillMaxWidth())
    OutlinedTextField(profile.manufacturer, { value -> edit { it.copy(manufacturer = value.take(72)) } },
        label = { Text(tr("Производитель", "Manufacturer")) }, singleLine = true, modifier = Modifier.fillMaxWidth())
    OutlinedTextField(profile.model, { value -> edit { it.copy(model = value.take(72)) } },
        label = { Text(tr("Модель", "Model")) }, singleLine = true, modifier = Modifier.fillMaxWidth())
    Choice(tr("Подключение", "Transport"), Transport.entries.filterNot { it == Transport.USB_RNDIS }, profile.transport, { transportNames[it.ordinal] }) { type ->
        template = if (type == Transport.SUNMI) Template.SUNMI else Template.CUSTOM
        edit { old ->
            when {
                old.transport == type -> old
                type == Transport.SUNMI -> applyTemplate(old, Template.SUNMI)
                type == Transport.DIRECT_ETHERNET -> old.asDirectEthernet()
                old.transport == Transport.SUNMI -> old.copy(transport = type, address = "", driver = "escpos")
                old.transport == Transport.DIRECT_ETHERNET -> old.copy(transport = type, address = "", port = 9100, peerMac = "",
                    capabilities = if (type == Transport.BLE) old.capabilities.copy(status = StatusProtocol.NONE) else old.capabilities)
                else -> old.copy(transport = type, address = "",
                    capabilities = old.capabilities.copy(status = if (type == Transport.BLE) StatusProtocol.NONE else old.capabilities.status))
            }
        }
    }
    if (profile.transport != Transport.SUNMI) OutlinedTextField(profile.address, { value -> edit { it.copy(address = value.trim().take(253)) } },
        label = { Text(when (profile.transport) {
            Transport.TCP -> tr("IP-адрес или имя в локальной сети", "IP address or local host name")
            Transport.USB, Transport.USB_SERIAL -> tr("USB VID:PID[/серийный номер]", "USB VID:PID[/serial]")
            Transport.SPP, Transport.BLE -> tr("MAC-адрес", "MAC address")
            Transport.DIRECT_ETHERNET -> tr("IPv4 принтера", "Printer IPv4")
            Transport.SUNMI, Transport.USB_RNDIS -> ""
        }) }, singleLine = true, modifier = Modifier.fillMaxWidth())
    if (profile.transport == Transport.TCP || profile.transport == Transport.DIRECT_ETHERNET) {
        NumberInput(tr("Порт RAW", "RAW port"), profile.port, 1..65535) { value -> edit { it.copy(port = value) } }
    }
    if (profile.transport == Transport.USB_SERIAL) {
        Choice(tr("Скорость USB Serial", "USB serial baud rate"), listOf(9600, 19200, 38400, 57600, 115200),
            profile.baudRate, Int::toString) { baudRate -> edit { it.copy(baudRate = baudRate) } }
    }
    if (profile.transport == Transport.BLE) Text(
        tr("BLE ESC/POS поддерживает каналы записи PT-210 FF00 и ISSC. Другие протоколы BLE требуют отдельного драйвера.",
            "ESC/POS BLE uses PT-210 FF00 and ISSC write channels. Other BLE protocols require a separate driver."),
        style = MaterialTheme.typography.bodySmall,
    )
    Text(if (profile.transport == Transport.SUNMI) tr("Драйвер SUNMI SDK", "SUNMI SDK driver")
        else tr("Драйвер ESC/POS", "ESC/POS driver"), style = MaterialTheme.typography.titleMedium)
    val statusNames = listOf(tr("Без статуса", "No status"), "DLE EOT", "DLE EOT · POSIFLEX Aura")
    if (profile.transport != Transport.BLE && profile.transport != Transport.SUNMI) Choice(tr("Статус принтера", "Printer status"),
        StatusProtocol.entries, profile.capabilities.status, { statusNames[it.ordinal] }) { status ->
        edit { it.copy(capabilities = it.capabilities.copy(status = status)) }
    }
    if (!valid) Text(tr("Проверьте адрес и обязательные поля.", "Check the address and required fields."),
        color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall)
    if (!existing) Button(onClick = { onSaved(profile) }, enabled = valid) { Text(tr("Добавить", "Add printer")) }
}

@Composable
private fun transportLabels() = listOf(tr("TCP/IP · Wi-Fi или Ethernet", "TCP/IP · Wi-Fi or Ethernet"),
    "Bluetooth Classic (SPP)", "Bluetooth Low Energy", "USB OTG", "USB Serial",
    tr("Встроенный SUNMI", "Built-in SUNMI"), tr("Прямой Ethernet", "Direct Ethernet"), "USB RNDIS · Штрих-М")

@Composable
internal fun PrintParameters(config: BoothSettings, model: BoothViewModel) {
    val profile = config.printer
    if (profile == null) {
        Text(tr("Добавьте принтер, чтобы настроить печать.", "Add a printer to configure printing."))
        return
    }
    fun edit(change: (PrinterProfile) -> PrinterProfile) = model.update { latest ->
        val current = latest.profiles.find { it.id == profile.id } ?: return@update latest
        latest.saveProfile(change(current))
    }
    key(profile.id) {
        Text(profile.name, style = MaterialTheme.typography.titleMedium)
        if (profile.transport == Transport.DIRECT_ETHERNET || profile.manufacturer.equals("SAM4S", true)) {
            OutlinedButton(onClick = { edit { it.copy(paperMm = 80, dotWidth = 512) } }) {
                Text(tr("SAM4S · 80 мм, 512 точек", "SAM4S · 80 mm, 512 dots"))
            }
        }
        if (profile.transport == Transport.USB_RNDIS) {
            Text(tr("Ширина по данным ККТ · ", "Width reported by register · ") + profile.dotWidth)
        } else {
            NumberInput(tr("Ширина бумаги, мм", "Paper width, mm"), profile.paperMm, 20..120) { value ->
                edit { it.copy(paperMm = value) }
            }
            NumberInput(tr("Печатаемая ширина, точки (кратно 8)", "Printable width, dots (multiple of 8)"),
                profile.dotWidth, 128..1024, { it % 8 == 0 }) { value -> edit { it.copy(dotWidth = value) } }
        }
        NumberInput(tr("Разрешение, DPI", "Resolution, DPI"), profile.dpi, 100..600) { value -> edit { it.copy(dpi = value) } }
        OutlinedButton({ edit { it.copy(sideMm = 0, rightMm = null) } }, enabled = profile.sideMm != 0 || profile.rightMargin != 0) {
            Text(tr("Фото на всю ширину", "Full-width photo"))
        }
        Toggle(tr("Одинаковые боковые поля", "Equal side margins"), profile.rightMm == null) { equal ->
            edit { it.copy(rightMm = if (equal) null else it.sideMm) }
        }
        val leftLabel = if (profile.rightMm == null) tr("Боковое поле, мм", "Side margins, mm")
            else tr("Поле слева, мм", "Left margin, mm")
        NumberInput(leftLabel, profile.sideMm, 0..12) { value -> edit { it.copy(sideMm = value) } }
        if (profile.rightMm != null) NumberInput(tr("Поле справа, мм", "Right margin, mm"), profile.rightMargin, 0..12) { value ->
            edit { it.copy(rightMm = value) }
        }
        NumberInput(tr("Верхнее поле, мм", "Top margin, mm"), profile.topMm, 0..20) { value -> edit { it.copy(topMm = value) } }
        NumberInput(tr("Нижнее поле, мм", "Bottom margin, mm"), profile.bottomMm, 0..20) { value -> edit { it.copy(bottomMm = value) } }
        NumberInput(tr("Протяжка, мм", "Extra feed, mm"), profile.feedMm, 0..30) { value -> edit { it.copy(feedMm = value) } }
        Choice(tr("Копий", "Copies"), listOf(1, 2, 3), profile.copies, Int::toString) { count -> edit { it.copy(copies = count) } }
        if (profile.transport == Transport.USB_RNDIS) {
            val labels = mapOf(
                RegisterCut.OFF to tr("Выключена", "Off"),
                RegisterCut.FULL to tr("Полная", "Full"),
                RegisterCut.PARTIAL to tr("Частичная", "Partial"),
            )
            Choice(tr("Автоотрезка ККТ", "Register auto-cut"), RegisterCut.entries,
                profile.registerCut, { labels.getValue(it) }) { value -> edit { it.copy(registerCut = value) } }
            if (profile.registerCut != RegisterCut.OFF) {
                NumberInput(tr("Перед отрезкой, строк", "Lines before cut"), profile.registerCutFeedLines, 0..8) { n ->
                    edit { it.copy(registerCutFeedLines = n) }
                }
                Text(tr("После каждой копии и пробы, если касса подтвердила резак. Строки добавляются к обычной протяжке. Если касса сама подаёт бумагу к ножу, можно выбрать 0.",
                    "After each copy and test when the register reports a cutter. Lines are added to normal feed. Select 0 if the register feeds to the blade automatically."),
                    style = MaterialTheme.typography.bodySmall)
            }
        } else {
            if (profile.transport != Transport.SUNMI) Choice(tr("Растровая команда", "Raster command"), RasterMode.entries, profile.capabilities.raster, { it.label }) { mode ->
                edit { it.copy(capabilities = it.capabilities.copy(raster = mode)) }
            }
            val none = tr("Нет или не подтверждён", "None or unverified")
            val cutCommand = if (profile.transport == Transport.SUNMI) "GS V 65" else Cutter.PARTIAL.label
            Choice(tr("Поддерживаемая команда резака", "Supported cutter command"), Cutter.entries, profile.capabilities.cutter,
                { if (it == Cutter.NONE) none else cutCommand }) { cutter ->
                edit { it.copy(autoCut = it.autoCut && cutter != Cutter.NONE, capabilities = it.capabilities.copy(cutter = cutter)) }
            }
            if (profile.capabilities.cutter != Cutter.NONE) {
                Toggle(tr("Автоматическая обрезка", "Automatic cutting"), profile.autoCut) { value -> edit { it.copy(autoCut = value) } }
            }
            if (profile.transport != Transport.SUNMI) {
                NumberInput(tr("Размер растрового блока, байты", "Raster block limit, bytes"), profile.capabilities.blockBytes, 1024..16384) { value ->
                    edit { it.copy(capabilities = it.capabilities.copy(blockBytes = value)) }
                }
                NumberInput(tr("Пауза между блоками, мс", "Pause between blocks, ms"), profile.capabilities.pauseMs, 0..1000) { value ->
                    edit { it.copy(capabilities = it.capabilities.copy(pauseMs = value)) }
                }
                Toggle(tr("Принтер поддерживает плотность GS ( K 49", "Printer supports density GS ( K 49"), profile.capabilities.densityControl) { value ->
                    edit { it.copy(capabilities = it.capabilities.copy(densityControl = value)) }
                }
                if (profile.capabilities.densityControl) {
                    val labels = listOf(tr("Светлее", "Lighter"), tr("Как на принтере", "Printer default"), tr("Темнее", "Darker"))
                    Choice(tr("Плотность", "Density"), listOf(-1, 0, 1), profile.densityStep, { labels[it + 1] }) { level ->
                        edit { it.copy(densityStep = level) }
                    }
                }
                Toggle(tr("Принтер поддерживает скорость GS ( K 50", "Printer supports speed GS ( K 50"), profile.capabilities.speedControl) { value ->
                    edit { it.copy(capabilities = it.capabilities.copy(speedControl = value)) }
                }
                if (profile.capabilities.speedControl) {
                    val default = tr("Как на принтере", "Printer default")
                    Choice(tr("Скорость печати", "Print speed"), (0..5).toList(), profile.speedLevel, { if (it == 0) default else it.toString() }) { level ->
                        edit { it.copy(speedLevel = level) }
                    }
                }
            }
        }
        val jobs by model.jobs.collectAsStateWithLifecycle()
        OutlinedButton(onClick = { model.testPrint(config, null, calibration = true) },
            enabled = jobs.none { it.sample && it.state.active }) {
            Text(tr("Напечатать шкалу, мм", "Print ruler, mm"))
        }
        Text(tr("Верхняя шкала показывает ширину печати при выбранном DPI. Нижняя линия показывает границы фото.",
            "The ruler shows printable width at the selected DPI. The lower line shows the photo edges."),
            style = MaterialTheme.typography.bodySmall)
        TestPrint(config, model)
    }
}

@Composable
private fun NumberInput(
    title: String, value: Int, range: IntRange, extraCheck: (Int) -> Boolean = { true }, save: (Int) -> Unit,
) {
    val focus = LocalFocusManager.current
    var editing by remember { mutableStateOf(false) }
    var text by remember(value) { mutableStateOf(value.toString()) }
    fun commit() {
        val entered = text.toIntOrNull()
        if (entered != null && entered in range && extraCheck(entered)) {
            if (entered != value) save(entered)
        } else text = value.toString()
    }
    val number = text.toIntOrNull()
    OutlinedTextField(text, { input -> text = input.filter(Char::isDigit).take(5) }, label = { Text(title) },
        modifier = Modifier.fillMaxWidth().onFocusChanged {
            if (editing && !it.isFocused) commit()
            editing = it.isFocused
        }, singleLine = true, isError = editing && (number == null || number !in range || !extraCheck(number)),
        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number, imeAction = ImeAction.Done),
        keyboardActions = KeyboardActions(onDone = { focus.clearFocus() }))
}

@Composable
private fun PrintCompatibility(config: BoothSettings, model: BoothViewModel) {
    val profile = config.printer ?: return
    val jobs by model.jobs.collectAsStateWithLifecycle()
    val sample = jobs.lastOrNull { it.sample && profile.samePrintSetup(it.profile) }
    val confirmed = profile.confirmedSample.isNotEmpty()
    val message = when {
        sample?.state?.active == true -> tr("Проверяем печать…", "Testing print…")
        sample != null && !sample.state.delivered -> tr("Последняя проба не подтверждена. Проверьте чек и очередь.",
            "Last test unconfirmed. Check the paper and queue.")
        confirmed -> tr("Печать с этими настройками подтверждена владельцем.", "Owner confirmed printing with these settings.")
        sample != null -> tr("Данные переданы. Шкала или фото вышли целиком?", "Data sent. Did the whole ruler or photo print?")
        else -> tr("Печать не проверена. Для проверки хватит короткой шкалы.", "Printing unverified. Try a short ruler test.")
    }
    Text(message, style = MaterialTheme.typography.bodyMedium)
    fun confirm(id: String) = model.update { current ->
        val active = current.printer
        if (active != null && active.samePrintSetup(profile)) current.saveProfile(active.copy(confirmedSample = id))
        else current
    }
    if (confirmed) {
        TextButton(onClick = { confirm("") }) { Text(tr("Снять подтверждение", "Clear confirmation")) }
    } else if (sample != null && sample.state.delivered) {
        TextButton(onClick = { confirm(sample.id) }) { Text(tr("Да, напечатано верно", "Yes, print looks right")) }
        if (profile.transport != Transport.USB_RNDIS) Text(tr("Если пусто или печатаются символы, проверьте режим ESC/POS и растровую команду. Если обрезан край, уменьшите ширину в точках.",
            "For blank output or stray characters, check ESC/POS mode and raster command. For clipping, reduce the dot width."),
            style = MaterialTheme.typography.bodySmall)
    }
    OutlinedButton(onClick = { model.testPrint(config, null, calibration = true) },
        enabled = jobs.none { it.sample && it.state.active }) {
        Text(tr("Проверить короткой шкалой", "Print short test ruler"))
    }
}
