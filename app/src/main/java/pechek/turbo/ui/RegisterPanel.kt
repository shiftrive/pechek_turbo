package pechek.turbo.ui

import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import pechek.turbo.printer.*
import pechek.turbo.printer.ethernet.*
import pechek.turbo.settings.BoothSettings

@Composable
private fun RndisStage.label() = when (this) {
    RndisStage.USB -> tr("Разрешение Android", "Android permission")
    RndisStage.LINK -> tr("Запуск USB RNDIS", "Starting USB RNDIS")
    RndisStage.ADDRESS -> tr("Поиск адреса кассы", "Finding register address")
    RndisStage.TCP -> tr("Подключение к порту кассы", "Connecting to register port")
    RndisStage.IDENTIFY -> tr("Запрос модели Штрих-М", "Reading Shtrih-M model")
    RndisStage.GRAPHICS -> tr("Проверка ширины графики", "Checking graphics width")
    RndisStage.STATUS -> tr("Запрос состояния ККТ", "Checking register status")
    RndisStage.READY -> tr("Касса ответила", "Register responded")
}

@Composable
internal fun RegisterSearch(
    device: UsbEntry, model: BoothViewModel, refresh: () -> Unit, onDiagnosis: (String) -> Unit,
) {
    val scope = rememberCoroutineScope()
    val stageFlow = remember { MutableStateFlow(RndisStage.USB) }
    val stage by stageFlow.collectAsStateWithLifecycle()
    var manual by remember { mutableStateOf(false) }
    var ip by remember { mutableStateOf(RETAIL_IP) }
    var port by remember { mutableStateOf(RETAIL_PORT.toString()) }
    var task by remember { mutableStateOf<Job?>(null) }
    var error by remember { mutableStateOf<PrinterIssue?>(null) }
    var found by remember { mutableStateOf<PrinterProfile?>(null) }
    var saved by remember { mutableStateOf(false) }
    val config by model.settings.collectAsStateWithLifecycle()
    val valid = !manual || (ipv4(ip) != null && port.toIntOrNull() in 1..65535)
    fun search() {
        if (task != null) return
        error = null
        found = null
        saved = false
        stageFlow.value = RndisStage.USB
        val target = if (manual) ip else RETAIL_IP
        val number = if (manual) port.toInt() else RETAIL_PORT
        task = scope.launch {
            try {
                model.app.allowUsbEntry(device)
                refresh()
                val profile = model.app.printer.findRegister(device, target, number, !manual) { stageFlow.value = it }
                stageFlow.value = RndisStage.READY
                found = profile
                onDiagnosis("RNDIS · " + profile.registerIp + ":" + number + " · " + profile.model + " · " + profile.dotWidth)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                model.report("RNDIS " + stageFlow.value.name, e)
                error = (e as? PrinterException)?.issue ?: PrinterIssue.CONNECTION
                onDiagnosis("RNDIS · " + stageFlow.value.name + " · " + error?.name + " · " +
                    (e as? PrinterException)?.message.orEmpty())
            } finally {
                refresh()
                task = null
            }
        }
    }
    if (task == null) {
        Toggle(tr("Указать адрес кассы вручную", "Set register address manually"), manual) {
            manual = it
            error = null
            found = null
        }
        if (manual) {
            OutlinedTextField(ip, { ip = it.trim().take(15); found = null }, label = { Text("IPv4") }, singleLine = true)
            OutlinedTextField(port, { port = it.filter(Char::isDigit).take(5); found = null },
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                label = { Text(tr("Порт ККТ", "Register port")) }, singleLine = true)
        }
        OutlinedButton(onClick = ::search, enabled = valid) {
            Text(if (device.allowed) tr("Найти ККТ Штрих-М", "Find Shtrih-M register")
                else tr("Разрешить USB и найти ККТ", "Allow USB and find register"))
        }
    } else {
        LinearProgressIndicator(Modifier.fillMaxWidth())
        Text(stage.label() + "…")
        TextButton(onClick = { task?.cancel() }) { Text(tr("Остановить", "Stop")) }
    }
    error?.let {
        val hint = when (stage) {
            RndisStage.USB -> it.label()
            RndisStage.LINK -> tr("Не удалось открыть USB-интерфейсы. Проверьте кабель и доступ к устройству.",
                "Could not open USB interfaces. Check the cable and USB access.")
            RndisStage.ADDRESS -> tr("Нет однозначного ответа. Укажите IP из самотеста ККТ.", "Specify the IP from the register self-test.")
            RndisStage.TCP -> tr("Проверьте порт TCP-сервера ККТ.", "Check the register TCP server port.")
            RndisStage.IDENTIFY -> if (it == PrinterIssue.OFFLINE) tr("Ожидает предыдущий ответ кассы.", "Previous reply pending.")
                else tr("Нет корректного ответа Штрих-М.", "No valid Shtrih-M response.")
            else -> tr("ККТ не подтвердила параметры графики C5. Печать недоступна.",
                "The register did not confirm C5 parameters. Printing unavailable.")
        }
        Text(stage.label() + " · " + hint, color = MaterialTheme.colorScheme.error)
    }
    found?.let { profile ->
        Text(profile.name + "\n" + profile.registerIp + ":" + profile.port + " · " + profile.dotWidth + tr(" точек", " dots"))
        if (!saved) Button(onClick = {
            saved = true
            model.clearRegisterProbe()
            model.update { it.selectRegister(profile) }
        }) { Text(tr("Сохранить и выбрать ККТ", "Save and select register")) }
        else if (config?.printer?.let { it.peerMac == profile.peerMac && it.transport == Transport.USB_RNDIS } == true) {
            Text(tr("ККТ выбрана. Введите пароль оператора вверху раздела «Принтер».",
                "Register selected. Enter the operator password at the top of Printers."))
        }
    }
}

internal fun BoothSettings.selectRegister(found: PrinterProfile): BoothSettings {
    require(found.transport == Transport.USB_RNDIS)
    val old = profiles.singleOrNull { it.transport == Transport.USB_RNDIS && it.address == found.address &&
        it.peerMac == found.peerMac && it.model == found.model }
    val selected = old?.copy(registerIp = found.registerIp, port = found.port, dotWidth = found.dotWidth,
        paperMm = found.paperMm, useGraphics512 = old.useGraphics512 && found.dotWidth == 512) ?: found
    return saveProfile(selected).copy(activeId = selected.id)
}

@Composable
internal fun RegisterAccess(
    profile: PrinterProfile, model: BoothViewModel, enabled: Boolean, onBusy: (Boolean) -> Unit, refresh: () -> Unit,
) {
    val stageFlow = remember { MutableStateFlow(RndisStage.USB) }
    val stage by stageFlow.collectAsStateWithLifecycle()
    var detail by remember { mutableStateOf("") }
    val scope = rememberCoroutineScope()
    val authorized by model.app.printer.authorizedRegister.collectAsStateWithLifecycle()
    var input by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    var failure by remember(profile.id) { mutableStateOf<PrinterIssue?>(null) }
    val ready = authorized?.sameRegister(profile) == true
    Text(tr("USB · Штрих-М · только нефискальная печать", "USB · Shtrih-M · non-fiscal printing only"))
    if (ready) {
        Text(tr("Оператор проверен. Перед каждой печатью проверяется состояние ККТ.",
            "Operator verified. Register status is checked before each print."))
        TextButton(onClick = { scope.launch { model.app.printer.forgetRegister() } }) {
            Text(tr("Забыть пароль", "Forget password"))
        }
    } else {
        OutlinedTextField(input, { input = it.filter { c -> c in '0'..'9' }.take(8) },
            Modifier.fillMaxWidth(), enabled = !busy, singleLine = true,
            label = { Text(tr("Пароль оператора ККТ", "Register operator password")) },
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.NumberPassword),
            visualTransformation = PasswordVisualTransformation())
        Text(tr("Для статуса и печати. Пароль хранится только до завершения процесса приложения.",
            "For status and printing. Password stays in memory until the app process ends."), style = MaterialTheme.typography.bodySmall)
        OutlinedButton(enabled = enabled && !busy && input.isNotBlank(), onClick = {
            val number = input.toIntOrNull() ?: return@OutlinedButton
            input = ""
            busy = true
            onBusy(true)
            stageFlow.value = RndisStage.USB
            detail = ""
            failure = null
            scope.launch {
                try {
                    model.app.connections.ensureUsbAccess(profile)
                    model.app.printer.authorizeRegister(profile, number) { stageFlow.value = it }
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    model.report("Register status " + stageFlow.value.name, e)
                    // Only display protocol and transport diagnostics, never raw requests.
                    detail = if (e is java.io.IOException) e.message.orEmpty().take(100) else e.javaClass.simpleName
                    failure = when (e) {
                        is PrinterException -> e.issue
                        is SecurityException -> PrinterIssue.PERMISSION
                        else -> PrinterIssue.CONNECTION
                    }
                } finally {
                    refresh()
                    busy = false
                    onBusy(false)
                }
            }
        }) { Text(if (busy) stage.label() + "…" else tr("Проверить состояние ККТ", "Check register status")) }
        failure?.let {
            Text(stage.label() + " · " + detail, style = MaterialTheme.typography.bodySmall)
            Text(when (it) {
                PrinterIssue.REGISTER_PASSWORD -> tr(
                    "ККТ ответила 4F (79) и отклонила пароль оператора. Уточните пароль кассира у того, кто настраивал кассу.",
                    "The register rejected the operator password, code 4F (79). Ask the register administrator for your cashier password.")
                PrinterIssue.PERMISSION -> tr(
                    "Нет доступа к USB. Нажмите «Подключиться» и разрешите доступ в Android. Пароль ещё не проверен.",
                    "No USB access. Tap Connect and grant access in Android. Password has not been checked.")
                PrinterIssue.USB_MISSING -> tr("Соединение с выбранной ККТ потеряно. Повторите поиск USB и выберите кассу.",
                    "The selected register is unavailable. Run USB discovery and select it again.")
                PrinterIssue.NETWORK, PrinterIssue.CONNECTION -> if (stage == RndisStage.STATUS)
                    tr("Связь прервалась при проверке. ККТ не подтвердила результат.", "Connection lost during status check. Result unknown.")
                else tr("Соединение прервалось до проверки пароля. Повторите поиск USB.",
                    "Connection lost before checking the password. Run USB discovery again.")
                PrinterIssue.OFFLINE -> tr("Касса занята или открыт чек. Печать остановлена.", "Register busy or receipt open. Printing stopped.")
                else -> it.label()
            }, color = MaterialTheme.colorScheme.error)
        }
    }
    RegisterDiagnosticsPanel(profile, model, ready, enabled && !busy, onBusy)
}
