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
    val lines = config.activeFortunes.sequence.choices
    var lineIndex by rememberSaveable(config.activeFortunes) { mutableIntStateOf(0) }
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
                model.update { it.copy(fortunes = bank, useNewYear = false) }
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
            Toggle(tr("Оформить чек", "Customize receipt"), layout.enabled) { save(layout.copy(enabled = it)) }
            if (layout.enabled) {
                Toggle(tr("Печатать логотип", "Print logo"), layout.showLogo) { visible ->
                    if (!visible) selected = ReceiptPart.FORTUNE
                    save(layout.copy(showLogo = visible))
                }
                if (layout.showLogo) Choice(tr("Логотип", "Logo"), TicketLogo.entries, layout.logo, { it.label }) {
                    save(layout.copy(logo = it))
                }
                Text(tr("Порядок на чеке", "Print order"), style = MaterialTheme.typography.titleMedium)
                val up = tr("Выше", "Move up")
                val down = tr("Ниже", "Move down")
                layout.order.forEachIndexed { index, part ->
                    if (part == ReceiptPart.LOGO && !layout.showLogo) return@forEachIndexed
                    val label = name(part, photo, prediction)
                    val previous = (index - 1 downTo 0).firstOrNull { layout.showLogo || layout.order[it] != ReceiptPart.LOGO }
                    val next = (index + 1 until layout.order.size).firstOrNull { layout.showLogo || layout.order[it] != ReceiptPart.LOGO }
                    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                        Text(label, Modifier.weight(1f))
                        IconButton({ save(layout.move(part, (previous ?: index) - index)) }, enabled = previous != null,
                            modifier = Modifier.semantics { contentDescription = "$label · $up" }) { Text("↑") }
                        IconButton({ save(layout.move(part, (next ?: index) - index)) }, enabled = next != null,
                            modifier = Modifier.semantics { contentDescription = "$label · $down" }) { Text("↓") }
                    }
                }
                HorizontalDivider()
                if (layout.showLogo) Choice(tr("Настроить элемент", "Edit element"), listOf(ReceiptPart.LOGO, ReceiptPart.FORTUNE),
                    selected, { name(it, photo, prediction) }) { selected = it }
                val mm = tr("мм", "mm")
                if (layout.showLogo && selected == ReceiptPart.LOGO) {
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
                    Toggle(tr("Новый год 2027 · 500 предсказаний", "New Year 2027 · 500 predictions"), config.useNewYear) { value ->
                        model.update { it.copy(useNewYear = value) }
                    }
                    OutlinedButton(onClick = { picker.launch(arrayOf("text/*", "application/octet-stream")) }, enabled = !importing) {
                        Text(tr("Выбрать файл TXT", "Choose TXT file"))
                    }
                    if (importFailed) Text(tr("Не удалось прочитать файл. Нужен TXT в UTF-8 до 256 КБ, до 320 символов в строке.",
                        "Could not read the file. Use UTF-8 TXT up to 256 KB, up to 320 characters per line."),
                        color = MaterialTheme.colorScheme.error)
                    if (lines.isEmpty()) Text(tr("Каждое предсказание — отдельная строка файла.", "Use one prediction per line."))
                    else {
                        Text(tr("${config.activeFortunes.name} · строк: ${lines.size}", "${config.activeFortunes.name} · ${lines.size} lines"))
                        if (lines.size > 1 && layout.showFortune) TextButton(onClick = {
                            lineIndex = (lineIndex + 1 + Random.nextInt(lines.size - 1)) % lines.size
                        }) { Text(tr("Другая строка в примере", "Preview another line")) }
                    }
                    if (layout.showFortune) FortuneOptions(layout, { layout = it }, { save(layout) }, ::save)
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

@Composable
private fun FortuneOptions(
    layout: ReceiptLayout, preview: (ReceiptLayout) -> Unit, finish: () -> Unit, save: (ReceiptLayout) -> Unit,
) {
    val style = layout.fortuneStyle
    val mm = tr("мм", "mm")
    val fonts = listOf(tr("Без засечек", "Sans serif"), tr("С засечками", "Serif"),
        tr("Моноширинный", "Monospace"), tr("Узкий", "Condensed"), "Montserrat")
    val alignments = listOf(tr("Слева", "Left"), tr("По центру", "Center"), tr("Справа", "Right"))
    val frames = listOf(tr("Без оформления", "Plain"), tr("Линии", "Lines"),
        tr("Пунктир", "Dashes"), tr("Рамка", "Box"))
    fun apply(value: FortuneStyle) = save(layout.copy(fortuneStyle = value))
    Choice(tr("Шрифт", "Font"), FortuneFont.entries, style.font, { fonts[it.ordinal] }) { apply(style.copy(font = it)) }
    TicketSlider(tr("Размер текста", "Text size"), layout.textMm, 2..6, mm, finish) { preview(layout.copy(textMm = it)) }
    Toggle(tr("Жирный", "Bold"), style.bold) { apply(style.copy(bold = it)) }
    Toggle(tr("Курсив", "Italic"), style.italic) { apply(style.copy(italic = it)) }
    Toggle(tr("Заглавные буквы", "Uppercase"), style.uppercase) { apply(style.copy(uppercase = it)) }
    Choice(tr("Выравнивание", "Alignment"), LogoAlign.entries, style.align, { alignments[it.ordinal] }) {
        apply(style.copy(align = it))
    }
    Choice(tr("Оформление", "Decoration"), FortuneFrame.entries, style.frame, { frames[it.ordinal] }) {
        apply(style.copy(frame = it))
    }
    TicketSlider(tr("Между строками", "Extra line spacing"), style.lineGapMm, 0..4, mm, finish) {
        preview(layout.copy(fortuneStyle = style.copy(lineGapMm = it)))
    }
    TicketSlider(tr("Отступ сверху", "Top spacing"), layout.fortuneGapMm, 0..12, mm, finish) {
        preview(layout.copy(fortuneGapMm = it))
    }
    TicketSlider(tr("Отступ снизу", "Bottom spacing"), style.bottomMm, 0..12, mm, finish) {
        preview(layout.copy(fortuneStyle = style.copy(bottomMm = it)))
    }
    TicketSlider(tr("Отступ слева", "Left margin"), style.leftMm, 0..12, mm, finish) {
        preview(layout.copy(fortuneStyle = style.copy(leftMm = it)))
    }
    TicketSlider(tr("Отступ справа", "Right margin"), style.rightMm, 0..12, mm, finish) {
        preview(layout.copy(fortuneStyle = style.copy(rightMm = it)))
    }
    TextButton(onClick = { save(layout.copy(textMm = 4, fortuneGapMm = 3, fortuneStyle = FortuneStyle())) }) {
        Text(tr("Сбросить оформление предсказания", "Reset prediction style"))
    }
}
