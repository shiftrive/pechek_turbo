package pechek.turbo.ui

import android.provider.OpenableColumns
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import pechek.turbo.receipt.*
import pechek.turbo.settings.BoothSettings
import kotlin.math.roundToInt
import kotlin.random.Random

@Composable
internal fun ReceiptBuilder(config: BoothSettings, model: BoothViewModel) {
    var layout by remember(config.receipt) { mutableStateOf(config.receipt) }
    var selected by rememberSaveable { mutableStateOf(ReceiptPart.LOGO) }
    val lines = config.fortunes.lines
    var lineIndex by rememberSaveable(config.fortunes) { mutableIntStateOf(0) }
    val fortune = lines.getOrNull(lineIndex) ?: lines.firstOrNull()
    val scope = rememberCoroutineScope()
    var importing by remember { mutableStateOf(false) }
    var importFailed by rememberSaveable { mutableStateOf(false) }
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) scope.launch {
            importing = true
            importFailed = false
            try {
                val bank = withContext(Dispatchers.IO) {
                    val resolver = model.app.contentResolver
                    val name = resolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use {
                        if (it.moveToFirst()) it.getString(0) else null
                    } ?: "predictions.txt"
                    requireNotNull(resolver.openInputStream(uri)).use { FortuneBank.import(name, it) }
                }
                model.update { it.copy(fortunes = bank) }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                importFailed = true
            } finally { importing = false }
        }
    }

    fun save(value: ReceiptLayout) {
        layout = value
        model.update { it.copy(receipt = value) }
    }
    fun name(part: ReceiptPart, photo: String, prediction: String) = when (part) {
        ReceiptPart.PHOTO -> photo
        ReceiptPart.LOGO -> layout.logo.label
        ReceiptPart.FORTUNE -> prediction
    }
    val photo = tr("Фото", "Photo")
    val prediction = tr("Предсказание", "Prediction")
    Column(Modifier.fillMaxSize().padding(horizontal = 16.dp)) {
        PrintPreview(config, model, layout = layout, fortune = fortune, compact = true)
        Column(Modifier.fillMaxWidth().weight(1f).verticalScroll(rememberScrollState()).padding(vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)) {
            val issue by model.settingsIssue.collectAsStateWithLifecycle()
            issue?.let { Text(it.label(), color = MaterialTheme.colorScheme.error) }
            Toggle(tr("Чек с логотипом", "Receipt with logo"), layout.enabled) { save(layout.copy(enabled = it)) }
            if (layout.enabled) {
                Choice(tr("Логотип", "Logo"), TicketLogo.entries, layout.logo, { it.label }) {
                    save(layout.copy(logo = it))
                }
                Text(tr("Порядок на чеке", "Print order"), style = MaterialTheme.typography.titleMedium)
                val up = tr("Выше", "Move up")
                val down = tr("Ниже", "Move down")
                layout.order.forEachIndexed { index, part ->
                    val label = name(part, photo, prediction)
                    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                        Text(label, Modifier.weight(1f))
                        IconButton({ save(layout.move(part, -1)) }, enabled = index > 0,
                            modifier = Modifier.semantics { contentDescription = "$label · $up" }) { Text("↑") }
                        IconButton({ save(layout.move(part, 1)) }, enabled = index < layout.order.lastIndex,
                            modifier = Modifier.semantics { contentDescription = "$label · $down" }) { Text("↓") }
                    }
                }
                HorizontalDivider()
                Choice(tr("Настроить элемент", "Edit element"), listOf(ReceiptPart.LOGO, ReceiptPart.FORTUNE),
                    selected, { name(it, photo, prediction) }) { selected = it }
                val mm = tr("мм", "mm")
                if (selected == ReceiptPart.LOGO) {
                    val logo = layout.logoSettings
                    val alignments = listOf(tr("Слева", "Left"), tr("По центру", "Center"), tr("Справа", "Right"))
                    Choice(tr("Выравнивание", "Alignment"), LogoAlign.entries, logo.align, { alignments[it.ordinal] }) { align ->
                        save(layout.withLogoSettings(layout.logo) { it.copy(align = align) })
                    }
                    val changeLogo = { change: (LogoLayout) -> LogoLayout ->
                        layout = layout.withLogoSettings(layout.logo, change)
                    }
                    val finish = { save(layout) }
                    TicketSlider(tr("Ширина логотипа", "Logo width"), logo.widthPercent, 10..100, "%", finish) { n ->
                        changeLogo { it.copy(widthPercent = n) }
                    }
                    TicketSlider(tr("Отступ сверху", "Top spacing"), logo.topMm, 0..12, mm, finish) { n -> changeLogo { it.copy(topMm = n) } }
                    TicketSlider(tr("Отступ снизу", "Bottom spacing"), logo.bottomMm, 0..12, mm, finish) { n -> changeLogo { it.copy(bottomMm = n) } }
                    TicketSlider(tr("Отступ слева", "Left margin"), logo.leftMm, 0..12, mm, finish) { n -> changeLogo { it.copy(leftMm = n) } }
                    TicketSlider(tr("Отступ справа", "Right margin"), logo.rightMm, 0..12, mm, finish) { n -> changeLogo { it.copy(rightMm = n) } }
                } else {
                    Toggle(tr("Печатать предсказание", "Print a prediction"), layout.showFortune) {
                        save(layout.copy(showFortune = it))
                    }
                    OutlinedButton(onClick = { picker.launch(arrayOf("text/*", "application/octet-stream")) }, enabled = !importing) {
                        Text(tr("Выбрать файл TXT", "Choose TXT file"))
                    }
                    if (importFailed) Text(tr("Не удалось прочитать файл. Нужен TXT в UTF-8 до 256 КБ, до 320 символов в строке.",
                        "Could not read the file. Use UTF-8 TXT up to 256 KB, up to 320 characters per line."),
                        color = MaterialTheme.colorScheme.error)
                    if (lines.isEmpty()) Text(tr("Каждое предсказание — отдельная строка файла.", "Use one prediction per line."))
                    else {
                        Text(tr("${config.fortunes.name} · строк: ${lines.size}", "${config.fortunes.name} · ${lines.size} lines"))
                        if (lines.size > 1 && layout.showFortune) TextButton(onClick = {
                            lineIndex = (lineIndex + 1 + Random.nextInt(lines.size - 1)) % lines.size
                        }) { Text(tr("Другая строка в примере", "Preview another line")) }
                    }
                    TicketSlider(tr("Перед предсказанием", "Space before prediction"), layout.fortuneGapMm, 0..12, mm,
                        { save(layout) }) { layout = layout.copy(fortuneGapMm = it) }
                    TicketSlider(tr("Размер текста", "Text size"), layout.textMm, 2..6, mm,
                        { save(layout) }) { layout = layout.copy(textMm = it) }
                }
            }
            TestPrint(config.copy(receipt = layout), model, fortune)
        }
    }
}

@Composable
private fun TicketSlider(title: String, value: Int, range: IntRange, unit: String, finish: () -> Unit, change: (Int) -> Unit) {
    Column {
        Text("$title · $value $unit")
        Slider(value.toFloat(), { change(it.roundToInt()) },
            valueRange = range.first.toFloat()..range.last.toFloat(), steps = range.last - range.first - 1,
            onValueChangeFinished = finish, modifier = Modifier.semantics { contentDescription = title })
    }
}
