package pechek.turbo.ui

import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import pechek.turbo.printer.*
import kotlin.math.roundToInt

@Composable
internal fun RegisterDiagnosticsPanel(
    profile: PrinterProfile, model: BoothViewModel, ready: Boolean, enabled: Boolean, onBusy: (Boolean) -> Unit,
) {
    val jobs by model.jobs.collectAsStateWithLifecycle()
    val last = jobs.lastOrNull { it.profile.sameRegister(profile) }
    val estimate by produceState<RegisterLength?>(null, last) {
        value = last?.let { model.app.queue.expectedLength(it) }
    }
    estimate?.let {
        val mm = it.mmPerCopy.roundToInt()
        Text(tr("До подачи к ножу ≈ $mm мм × ${it.copies}. Фактическая протяжка может отличаться.",
            "Last job before cutter feed ≈ $mm mm × ${it.copies}. Actual feed may differ."))
    }
    if (!ready) return
    val graphics by model.app.printer.registerGraphics.collectAsStateWithLifecycle()
    val cutSummary = when {
        graphics?.supportsCutter != true -> tr("ККТ не подтвердила наличие резака. Команда отрезки отключена.",
            "Cutter not reported by the register. Cutting disabled.")
        profile.registerCut == RegisterCut.OFF -> tr("Автоотрезка выключена.", "Automatic cutting off.")
        else -> {
            val feed = profile.registerCutFeedLines
            if (profile.registerCut == RegisterCut.FULL)
                tr("Полная отрезка · подача перед ножом в строках — $feed", "Full cut · $feed lines before cutting")
            else tr("Частичная отрезка · подача перед ножом в строках — $feed", "Partial cut · $feed lines before cutting")
        }
    }
    Text(cutSummary, style = MaterialTheme.typography.bodyMedium)
    val scope = rememberCoroutineScope()
    var busy by remember { mutableStateOf(false) }
    var confirm by remember { mutableStateOf<RegisterTest?>(null) }
    var confirmBands by remember { mutableStateOf(false) }
    var status by remember { mutableStateOf<RegisterStatus?>(null) }
    var failure by remember { mutableStateOf<PrinterIssue?>(null) }
    var detail by remember { mutableStateOf("") }
    var lastTest by remember { mutableStateOf(RegisterTest.STATUS) }
    fun runTest(test: RegisterTest) {
        if (busy || !enabled) return
        busy = true
        onBusy(true)
        lastTest = test
        status = null
        failure = null
        detail = ""
        scope.launch {
            try {
                status = model.app.printer.diagnoseRegister(profile, test)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                model.report("Register diagnostic", e)
                failure = (e as? PrinterException)?.issue ?: PrinterIssue.CONNECTION
                detail = (e as? PrinterException)?.message.orEmpty().take(100)
            } finally {
                busy = false
                onBusy(false)
            }
        }
    }
    OutlinedButton(enabled = enabled && !busy, onClick = { runTest(RegisterTest.STATUS) }) {
        Text(tr("Диагностика без печати", "Diagnostics without printing"))
    }
    if (busy) LinearProgressIndicator()
    failure?.let {
        Text(it.label() + " " + detail, color = MaterialTheme.colorScheme.error)
        if (lastTest != RegisterTest.STATUS) Text(tr("Проверьте ленту перед повтором.", "Check the paper before retrying."))
    }
    status?.let { s ->
        val summary = listOfNotNull(
            tr("Режим ${s.mode} / ${s.submode}", "Mode ${s.mode} / ${s.submode}"),
            s.paper?.let { if (it) tr("бумага есть", "paper loaded") else tr("нет бумаги", "no paper") },
            s.coverOpen?.let { if (it) tr("крышка открыта", "cover open") else tr("крышка закрыта", "cover closed") },
            s.printResult?.let { tr("код печати $it", "print code $it") },
        )
        Text(summary.joinToString(" · "))
        if (lastTest == RegisterTest.STEPS) Text(tr("Три ступеньки должны соприкасаться. Белые зазоры означают дополнительную протяжку между командами C5.",
            "The three steps should touch. White gaps indicate extra feed between C5 commands."))
        if (lastTest == RegisterTest.TEXT) Text(tr("Касса приняла строку. Проверьте на бумаге TEST 0123456789.",
            "Line accepted. Look for TEST 0123456789 on paper."))
    }
    OutlinedButton(enabled = enabled && !busy, onClick = { confirm = RegisterTest.TEXT }) {
        Text(tr("Проба одной строкой", "Single line test"))
    }
    if (confirm == RegisterTest.TEXT) ConfirmDialog(tr("Проверить текст?", "Test text printing?"),
        tr("Одна строка TEST 0123456789. ", "One line of TEST 0123456789. ") + cutSummary,
        tr("Напечатать", "Print"), { confirm = null }) { confirm = null; runTest(RegisterTest.TEXT) }
    if (!profile.useGraphics512) {
        OutlinedButton(enabled = enabled && !busy, onClick = { confirm = RegisterTest.STEPS }) {
            Text(tr("Три ступеньки C5", "Three C5 steps"))
        }
        if (confirm == RegisterTest.STEPS) ConfirmDialog(tr("Проверить интервалы C5?", "Check C5 spacing?"),
            tr("Только если текст вышел нормально. Три соприкасающиеся полосы общей высотой 24 точки, около 3 мм при 203 dpi. ",
                "Only if the text printed correctly. Three touching bars, 24 dots total, about 3 mm at 203 dpi. ") + cutSummary,
            tr("Напечатать", "Print"), { confirm = null }) { confirm = null; runTest(RegisterTest.STEPS) }
    }

    fun setBands(use: Boolean) = model.update { settings ->
        val current = settings.printer
        if (current != null && current.sameRegister(profile))
            settings.saveProfile(current.copy(useGraphics512 = use))
        else settings
    }
    val supported = graphics?.supportsBands == true
    if (!supported) Text(tr("Поддержка «Графики-512» не подтверждена.", "Graphics-512 support unconfirmed."))
    if (profile.useGraphics512) {
        Text(tr("После смены режима сначала проверьте короткую шкалу.", "Check the short scale first after switching modes."))
        OutlinedButton(enabled = enabled && !busy, onClick = { setBands(false) }) {
            Text(tr("Вернуться к C5", "Switch back to C5"))
        }
    } else {
        Text(tr("Если C5 тянет пустую ленту, не повторяйте печать фото.", "If C5 feeds blank paper, do not retry the photo."))
        if (supported) OutlinedButton(enabled = enabled && !busy, onClick = { confirmBands = true }) {
            Text(tr("Включить «Графика-512»", "Enable Graphics-512"))
        }
    }
    if (confirmBands) ConfirmDialog(tr("Разрешить запись в память ККТ?", "Allow writes to register memory?"),
        tr("Только для выделенной кассы. Печать перезаписывает строки 409–600 графической памяти, включая логотипы. После успешной передачи занятые строки очищаются. При прерывании там может остаться часть фото.",
            "Dedicated registers only. Printing overwrites graphics memory rows 409–600, including logos. Used rows are cleared on success. An interruption may leave part of the photo there."),
        tr("Включить", "Enable"), { confirmBands = false }) { confirmBands = false; if (supported) setBands(true) }
}

@Composable
internal fun RegisterStop(model: BoothViewModel) {
    val current by model.app.printer.registerTransfer.collectAsStateWithLifecycle()
    val transfer = current ?: return
    val rows by transfer.rows.collectAsStateWithLifecycle()
    var stopping by remember(transfer) { mutableStateOf(false) }
    AlertDialog(onDismissRequest = {},
        title = { Text(tr("Передача на ККТ", "Sending to register")) },
        text = {
            Text(tr("Принято строк растра $rows из ${transfer.length.totalRows}. Остановка не отменит уже принятые команды.",
                "$rows of ${transfer.length.totalRows} raster rows accepted. Stopping cannot recall accepted commands."))
        },
        confirmButton = {
            Button(enabled = !stopping, onClick = { transfer.stop(); stopping = true },
                colors = ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.error)) {
                Text(if (stopping) tr("Остановка…", "Stopping…") else tr("Остановить передачу", "Stop transfer"))
            }
        })
}
