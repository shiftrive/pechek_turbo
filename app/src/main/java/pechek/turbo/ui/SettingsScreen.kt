package pechek.turbo.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.material3.FilterChip
import pechek.turbo.settings.SLOT_COUNT
import pechek.turbo.settings.StyleSlot
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.displayCutout
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExposedDropdownMenuBox
import androidx.compose.material3.ExposedDropdownMenuAnchorType
import androidx.compose.material3.ExposedDropdownMenuDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.PrimaryScrollableTabRow
import androidx.compose.material3.Slider
import androidx.compose.material3.Switch
import androidx.compose.material3.Tab
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import pechek.turbo.receipt.composeTicket
import pechek.turbo.receipt.ReceiptLayout
import pechek.turbo.printer.printSpec
import pechek.turbo.imageprocessing.Raster
import pechek.turbo.imageprocessing.AsciiAlphabet
import pechek.turbo.imageprocessing.DitherAlgorithm
import pechek.turbo.imageprocessing.PrintPreset
import pechek.turbo.printer.PrintJob
import pechek.turbo.printer.PrinterIssue
import pechek.turbo.printer.PrinterProfile
import pechek.turbo.settings.AppLanguage
import pechek.turbo.settings.AppTheme
import pechek.turbo.settings.BoothSettings
import pechek.turbo.settings.CaptureResolution
import pechek.turbo.settings.PhotoAspect
import pechek.turbo.settings.StyleSettings
import pechek.turbo.storage.BitmapCodec
import java.text.DateFormat
import java.util.Date
import java.util.Locale

private enum class SettingsTab { PROCESSING, RECEIPT, PRINTER, PRINT, CAMERA, SYSTEM }

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun SettingsScreen(config: BoothSettings, model: BoothViewModel) {
    var tab by rememberSaveable { mutableStateOf(SettingsTab.PROCESSING) }
    val labels = listOf(tr("Обработка", "Processing"), tr("Конструктор чека", "Receipt builder"), tr("Принтер", "Printer"), tr("Параметры печати", "Print settings"),
        tr("Камера", "Camera"), tr("Система", "System"))
    Column(Modifier.fillMaxSize().windowInsetsPadding(WindowInsets.displayCutout).imePadding()) {
        Row(Modifier.fillMaxWidth().padding(horizontal = 10.dp).height(62.dp), verticalAlignment = Alignment.CenterVertically) {
            val back = tr("К камере", "Back to camera")
            IconButton(onClick = model::camera, modifier = Modifier.semantics { contentDescription = back }) {
                PechekSymbol(Symbol.BACK, color = MaterialTheme.colorScheme.onSurface)
            }
            val title = tr("Настройки", "Settings")
            Row(Modifier.weight(1f).horizontalScroll(rememberScrollState()).semantics { contentDescription = title },
                horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
                for (index in 1..SLOT_COUNT) {
                    val slot = config.slots[index]
                    val label = if (slot == null) tr("Сохранить в $index", "Save to $index")
                        else "$index · " + slot.preset.localizedLabel()
                    FilterChip(selected = index == config.activeSlot, onClick = {
                        model.update { if (index in it.slots) it.applySlot(index) else it.saveSlot(index) }
                    }, label = { Text(if (slot == null) "+$index" else "$index") },
                        modifier = Modifier.semantics { contentDescription = label })
                }
            }
            config.activeSlot?.let { index ->
                if (config.slots[index] != StyleSlot(config.preset, config.style)) {
                    TextButton({ model.update { it.saveSlot(index) } }) { Text(tr("Сохранить $index", "Save $index")) }
                }
            }
        }
        PrimaryScrollableTabRow(tab.ordinal, edgePadding = 8.dp) {
            SettingsTab.entries.forEach { item ->
                Tab(tab == item, { tab = item }, text = { Text(labels[item.ordinal], maxLines = 1) })
            }
        }
        key(tab) {
            if (tab == SettingsTab.RECEIPT) {
                ReceiptBuilder(config, model)
            } else if (tab == SettingsTab.PROCESSING && config.preset == PrintPreset.POSTER) {
                PosterPanel(config, model)
            } else Column(
                Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(20.dp),
                verticalArrangement = Arrangement.spacedBy(16.dp),
            ) {
                val issue by model.settingsIssue.collectAsStateWithLifecycle()
                issue?.let { Text(it.label(), color = MaterialTheme.colorScheme.error) }
                when (tab) {
                    SettingsTab.PROCESSING -> ProcessingSettings(config, model)
                    SettingsTab.RECEIPT -> Unit
                    SettingsTab.PRINTER -> PrinterSettings(config, model)
                    SettingsTab.PRINT -> PrintParameters(config, model)
                    SettingsTab.CAMERA -> CameraOptions(config, model)
                    SettingsTab.SYSTEM -> SystemOptions(config, model)
                }
            }
        }
    }
}

@Composable
private fun ProcessingSettings(config: BoothSettings, model: BoothViewModel) {
    val preset = config.preset
    val style = remember(preset, config.style) { mutableStateOf(config.style) }
    ProcessingControls(config, model, style)
}

@Composable
private fun PosterPanel(config: BoothSettings, model: BoothViewModel) {
    val draft = remember(config.style, config.activeSlot) { mutableStateOf(config.style) }
    val controls: @Composable (Boolean) -> Unit = { inlinePreview ->
        Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp)) {
            if (inlinePreview) PrintPreview(config, model, draft.value, compact = true)
            val issue by model.settingsIssue.collectAsStateWithLifecycle()
            issue?.let { Text(it.label(), color = MaterialTheme.colorScheme.error) }
            ProcessingControls(config, model, draft)
        }
    }
    BoxWithConstraints(Modifier.fillMaxSize()) {
        if (maxWidth > 530.dp && maxHeight < maxWidth) {
            Row {
                Column(Modifier.weight(.4f).verticalScroll(rememberScrollState())) {
                    PrintPreview(config, model, draft.value, compact = true)
                }
                Box(Modifier.weight(.6f)) { controls(false) }
            }
        } else if (maxHeight > 350.dp) Column {
            PrintPreview(config, model, draft.value, compact = true)
            Box(Modifier.weight(1f)) { controls(false) }
        } else controls(true)
    }
}

@Composable
private fun ProcessingControls(config: BoothSettings, model: BoothViewModel, draft: androidx.compose.runtime.MutableState<StyleSettings>) {
    var style by draft
    val preset = config.preset
    val styleLabels = PrintPreset.entries.map { it.localizedLabel() }
    Choice(tr("Стиль", "Style"), PrintPreset.entries, preset, { styleLabels[it.ordinal] }) { selected ->
        model.update { it.copy(preset = selected) }
    }
    if (preset != PrintPreset.POSTER) PrintPreview(config, model, style)

    fun saveStyle() {
        val updated = style
        model.update { settings -> settings.copy(styles = settings.styles + (preset to updated)) }
    }
    if (preset == PrintPreset.POSTER) key(config.activeSlot) {
        PosterOptions(style.poster, model, { style = style.copy(poster = it) }, ::saveStyle)
    }
    if (preset == PrintPreset.NEWSPAPER) {
        TextButton({ model.shufflePaper() }) { Text(tr("Другой фрагмент", "Shuffle stories")) }
        SettingSlider(tr("Размер шрифта, точки", "Font size, dots"), style.fontDots.toFloat(), 10f..36f, 25, ::saveStyle) {
            style = style.copy(fontDots = it.toInt())
        }
        SettingSlider(tr("Отступ от силуэта, точки", "Silhouette gap, dots"), style.gapDots.toFloat(), 0f..24f, 23, ::saveStyle) {
            style = style.copy(gapDots = it.toInt())
        }
        TextButton({ model.update { it.copy(styles = it.styles - preset) } }) {
            Text(tr("Сбросить параметры стиля", "Reset style"))
        }
        TestPrint(config, model)
        return
    }
    if (preset == PrintPreset.ASCII) {
        val dots = tr("точек", "dots")
        Choice(tr("Размер символов", "Character size"), listOf(1, 2, 3), style.filter.asciiScale,
            { "${5 * it} × ${7 * it} $dots" }) { value ->
            style = style.copy(filter = style.filter.copy(asciiScale = value))
            saveStyle()
        }
        val names = listOf(tr("Буквы, цифры и знаки", "Letters, digits and punctuation"),
            tr("Буквы и цифры", "Letters and digits"), tr("Знаки", "Punctuation"))
        Choice(tr("Набор символов", "Character set"), AsciiAlphabet.entries, style.filter.asciiAlphabet,
            { names[it.ordinal] }) { value ->
            style = style.copy(filter = style.filter.copy(asciiAlphabet = value))
            saveStyle()
        }
        SettingSlider(tr("Выраженность контуров", "Contour strength"), style.filter.asciiContours,
            0f..2f, 19, ::saveStyle) { value ->
            style = style.copy(filter = style.filter.copy(asciiContours = value))
        }
    }
    SettingSlider(tr("Яркость", "Brightness"), style.filter.brightness, -.5f.. .5f, 99, ::saveStyle) { value ->
        style = style.copy(filter = style.filter.copy(brightness = value))
    }
    SettingSlider(tr("Контрастность", "Contrast"), style.filter.contrast, .5f..2f, 149, ::saveStyle) { value ->
        style = style.copy(filter = style.filter.copy(contrast = value))
    }
    SettingSlider(tr("Гамма", "Gamma"), style.filter.gamma, .5f..2f, 149, ::saveStyle) { value ->
        style = style.copy(filter = style.filter.copy(gamma = value))
    }
    if (style.filter.algorithm == DitherAlgorithm.THRESHOLD) {
        SettingSlider(tr("Порог", "Threshold"), style.filter.threshold, 0f..255f, 254, ::saveStyle) { value ->
            style = style.copy(filter = style.filter.copy(threshold = value))
        }
    }
    Toggle(if (preset == PrintPreset.POSTER) tr("Инверсия портрета", "Invert portrait")
        else tr("Инверсия", "Invert image"), style.invert) { invert ->
        style = style.copy(invert = invert)
        saveStyle()
    }
    TextButton(onClick = { model.update { it.copy(styles = it.styles - preset) } }) {
        Text(tr("Сбросить параметры стиля", "Reset style"))
    }
    TestPrint(config, model)
}

@Composable
internal fun PrintPreview(
    config: BoothSettings, model: BoothViewModel, style: StyleSettings = config.style,
    layout: ReceiptLayout = config.receipt,
    fortune: String? = config.activeFortunes.lines.firstOrNull(),
    compact: Boolean = false,
) {
    val preset = config.preset
    val fallback = remember { PrinterProfile.preview() }
    val profile = config.printer ?: fallback
    val aspect = config.camera.aspect
    val spec = remember(profile, aspect) { profile.printSpec(aspect) }
    val seed by model.paperSeed.collectAsStateWithLifecycle()
    var previewPhoto by remember(spec, preset, style, seed) { mutableStateOf<Raster?>(null) }
    var previewFailed by remember(preset, style, profile, aspect, layout, fortune, seed) { mutableStateOf(false) }
    val preview by produceState<ImageBitmap?>(null, preset, style, profile, aspect, layout, fortune, seed) {
        delay(80)
        value = try {
            val photo = previewPhoto ?: model.app.renderer.preparePhoto(null, spec, preset, style, seed).also { previewPhoto = it }
            withContext(Dispatchers.Default) {
                val raster = composeTicket(model.app, photo, spec, profile, layout, fortune) { ensureActive() }
                BitmapCodec.toBitmap(raster).asImageBitmap()
            }
        } catch (error: CancellationException) {
            throw error
        } catch (error: Exception) {
            model.report("print preview", error)
            previewFailed = true
            null
        } catch (error: OutOfMemoryError) {
            model.report("print preview", error)
            previewFailed = true
            null
        }
    }
    var enlarged by remember { mutableStateOf(false) }
    val height = if (compact) (androidx.compose.ui.platform.LocalConfiguration.current.screenHeightDp / 4).coerceIn(80, 190).dp else 255.dp
    Box(Modifier.fillMaxWidth().height(height).background(MaterialTheme.colorScheme.surfaceVariant).padding(14.dp),
        contentAlignment = Alignment.Center) {
        val result = preview
        if (previewFailed) Text(tr("Предпросмотр недоступен", "Preview unavailable"))
        else if (result == null) CircularProgressIndicator(Modifier.padding(22.dp))
        else {
            val label = tr("Предпросмотр печати", "Print preview")
            androidx.compose.foundation.Canvas(Modifier.fillMaxSize().semantics { contentDescription = label }) {
                drawPreview(result)
            }
        }
    }
    if (compact && preview != null && !previewFailed) TextButton(onClick = { enlarged = true }) {
        Text(tr("Увеличить чек", "Enlarge preview"))
    }
    if (enlarged) androidx.compose.ui.window.Dialog(onDismissRequest = { enlarged = false }) {
        Column(Modifier.fillMaxSize().background(MaterialTheme.colorScheme.surface).padding(12.dp)) {
            preview?.let { result ->
                androidx.compose.foundation.Canvas(Modifier.fillMaxWidth().weight(1f)) { drawPreview(result) }
            }
            TextButton(onClick = { enlarged = false }) { Text(tr("Закрыть", "Close")) }
        }
    }
    if (!compact) Text(tr("${profile.dotWidth} точек · ${profile.dpi} DPI", "${profile.dotWidth} dots · ${profile.dpi} DPI"),
        style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)

}

private fun DrawScope.drawPreview(image: ImageBitmap) {
    val scale = minOf(size.width / image.width, size.height / image.height)
    val width = (image.width * scale).toInt().coerceAtLeast(1)
    val height = (image.height * scale).toInt().coerceAtLeast(1)
    drawImage(
        image, dstOffset = androidx.compose.ui.unit.IntOffset((size.width.toInt() - width) / 2, (size.height.toInt() - height) / 2),
        dstSize = androidx.compose.ui.unit.IntSize(width, height), filterQuality = FilterQuality.None,
    )
}

@Composable
internal fun TestPrint(config: BoothSettings, model: BoothViewModel, fortune: String? = config.activeFortunes.lines.firstOrNull()) {
    val jobs by model.jobs.collectAsStateWithLifecycle()
    val last = jobs.lastOrNull { it.sample && config.printer?.samePrintSetup(it.profile) == true }
    Button(onClick = { model.testPrint(config, fortune) }, enabled = config.printer != null && jobs.none { it.sample && it.state.active }) {
        Text(tr("Тестовая печать", "Test print"))
    }
    last?.let { task ->
        Text(task.state.label() + (task.issue?.let { " · " + it.label() } ?: ""),
            style = MaterialTheme.typography.bodySmall)
    }
}

@Composable
private fun CameraOptions(config: BoothSettings, model: BoothViewModel) {
    val camera = config.camera
    Toggle(tr("Предпросмотр печати в камере", "Show print preview in camera"), camera.printPreview) { value ->
        model.update { it.copy(camera = it.camera.copy(printPreview = value)) }
    }
    if (!camera.printPreview) Toggle(tr("Зеркальный предпросмотр", "Mirror preview"), camera.mirrorPreview) { value ->
        model.update { it.copy(camera = it.camera.copy(mirrorPreview = value)) }
    }
    Toggle(tr("Зеркальный снимок", "Mirror captured photo"), camera.mirrorPhoto) { value ->
        model.update { it.copy(camera = it.camera.copy(mirrorPhoto = value)) }
    }
    Choice(tr("Формат фото", "Photo format"), PhotoAspect.entries, camera.aspect, { it.label }) { value ->
        model.update { it.copy(camera = it.camera.copy(aspect = value)) }
    }
    Choice(tr("Размер снимка", "Capture resolution"), CaptureResolution.entries, camera.resolution, { it.label }) { value ->
        model.update { it.copy(camera = it.camera.copy(resolution = value)) }
    }
    val off = tr("Выключен", "Off")
    val seconds = tr("с", "s")
    Choice(tr("Таймер", "Timer"), listOf(0, 3, 5, 10), camera.timer, { if (it == 0) off else "$it $seconds" }) { value ->
        model.update { it.copy(camera = it.camera.copy(timer = value)) }
    }
}

@Composable
private fun SystemOptions(config: BoothSettings, model: BoothViewModel) {
    val jobs by model.jobs.collectAsStateWithLifecycle()
    val logs by model.logs.collectAsStateWithLifecycle()
    val languageNames = listOf(tr("Системный", "System"), "Русский", "English")
    val themes = listOf(tr("Оригинальная тёмная", "Original dark"), tr("Системная", "System"), tr("Светлая", "Light"))
    var reset by remember { mutableStateOf(false) }
    var pendingRetry by remember { mutableStateOf<PrintJob?>(null) }
    var pendingDelete by remember { mutableStateOf<PrintJob?>(null) }
    var expandedLogs by remember { mutableStateOf(false) }
    Choice(tr("Язык", "Language"), AppLanguage.entries, config.language, { languageNames[it.ordinal] }) { value ->
        model.update { it.copy(language = value) }
    }
    Choice(tr("Тема", "Theme"), AppTheme.entries, config.theme, { themes[it.ordinal] }) { value ->
        model.update { it.copy(theme = value) }
    }
    HorizontalDivider()
    Text(tr("Очередь печати", "Print queue"), style = MaterialTheme.typography.titleMedium)
    Text(tr("Неудачные задания хранятся 24 часа.", "Failed jobs are kept for 24 hours."),
        style = MaterialTheme.typography.bodySmall)
    val unreadable by model.unreadableCount.collectAsStateWithLifecycle()
    var confirmErase by remember { mutableStateOf(false) }
    if (unreadable > 0) {
        Text(tr("Не удалось прочитать заданий — $unreadable. Печать приостановлена для этих заданий.",
            "Unreadable jobs — $unreadable. These jobs are on hold."))
        TextButton(onClick = model::cleanup) { Text(tr("Прочитать снова", "Read again")) }
        TextButton(onClick = { confirmErase = true }) { Text(tr("Удалить нечитаемые", "Delete unreadable jobs")) }
        if (confirmErase) ConfirmDialog(tr("Удалить нечитаемые задания?", "Delete unreadable jobs?"),
            tr("Их снимки будут удалены.", "Their photos will be deleted."), tr("Удалить", "Delete"),
            { confirmErase = false }) {
            confirmErase = false
            model.eraseUnreadable()
        }
    }
    val retained = jobs.filter { !it.state.delivered }
    if (retained.isEmpty() && unreadable == 0) Text(tr("Нет незавершённых заданий", "No unfinished jobs"))
    for (task in retained.asReversed()) {
        Column(verticalArrangement = Arrangement.spacedBy(3.dp)) {
            Text(DateFormat.getDateTimeInstance(DateFormat.SHORT, DateFormat.SHORT).format(Date(task.createdAt)) +
                " · ${task.profile.name}", style = MaterialTheme.typography.titleSmall)
            if (task.calibration) Text(tr("Калибровочный чек", "Calibration ticket"))
            Text(task.state.label() + (task.issue?.let { " · " + it.label() } ?: ""))
            if (task.state.retryable) {
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    TextButton(onClick = {
                        if (task.state == pechek.turbo.printer.JobState.UNKNOWN) pendingRetry = task else model.retry(task, false)
                    }) { Text(tr("Повторить", "Retry")) }
                    TextButton(onClick = { pendingDelete = task }) { Text(tr("Удалить", "Delete")) }
                }
            }
            HorizontalDivider()
        }
    }
    OutlinedButton(onClick = model::cleanup) { Text(tr("Удалить просроченные файлы", "Remove expired files")) }
    TextButton(onClick = { expandedLogs = !expandedLogs }) {
        Text(if (expandedLogs) tr("Свернуть журнал", "Hide diagnostics") else tr("Журнал ошибок", "Error log"))
    }
    if (expandedLogs) {
        if (logs.isEmpty()) Text(tr("Ошибок нет", "No logged errors"))
        logs.asReversed().forEach { entry ->
            val timestamp = entry.substringBefore('\t').toLongOrNull()
            if (timestamp != null) Text(
                DateFormat.getDateTimeInstance(DateFormat.SHORT, DateFormat.SHORT).format(Date(timestamp)) +
                    " · " + entry.substringAfter('\t').replace("\t", " · "),
                style = MaterialTheme.typography.bodySmall,
            )
        }
    }
    val version = remember(model) {
        val app = model.app
        @Suppress("DEPRECATION")
        app.packageManager.getPackageInfo(app.packageName, 0).versionName.orEmpty()
    }
    Text(tr("пе́чек турбо · версия $version", "пе́чек турбо · version $version"),
        style = MaterialTheme.typography.bodySmall)
    TextButton(onClick = { reset = true }) { Text(tr("Сбросить настройки", "Reset settings")) }
    if (reset) ConfirmDialog(tr("Сбросить настройки?", "Reset settings?"),
        tr("Профили принтеров и параметры обработки вернутся к исходным настройкам.",
            "Printer profiles and processing settings will return to their defaults."),
        tr("Сбросить", "Reset"), { reset = false }) {
        model.update { BoothSettings() }
        reset = false
    }
    pendingRetry?.let { task -> RetryUnknownDialog({ pendingRetry = null }) {
        pendingRetry = null
        model.retry(task, true)
    } }
    pendingDelete?.let { task ->
        ConfirmDialog(tr("Удалить задание?", "Delete print job?"), tr("Снимок будет удалён.", "The photo will be deleted."),
            tr("Удалить", "Delete"), { pendingDelete = null }) {
            pendingDelete = null
            model.remove(task)
        }
    }
}

@Composable
internal fun ConfirmDialog(title: String, message: String, action: String, dismiss: () -> Unit, accept: () -> Unit) {
    AlertDialog(onDismissRequest = dismiss, title = { Text(title) }, text = { Text(message) },
        confirmButton = { TextButton(onClick = accept) { Text(action) } },
        dismissButton = { TextButton(onClick = dismiss) { Text(tr("Отмена", "Cancel")) } })
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun <T> Choice(title: String, choices: List<T>, selected: T, label: (T) -> String, onSelect: (T) -> Unit) {
    var open by remember { mutableStateOf(false) }
    ExposedDropdownMenuBox(open, { open = it }) {
        OutlinedTextField(value = label(selected), onValueChange = {}, readOnly = true,
            label = { Text(title) }, trailingIcon = { ExposedDropdownMenuDefaults.TrailingIcon(open) },
            modifier = Modifier.menuAnchor(ExposedDropdownMenuAnchorType.PrimaryNotEditable).fillMaxWidth())
        ExposedDropdownMenu(open, { open = false }) {
            for (choice in choices) DropdownMenuItem({ Text(label(choice)) }, onClick = {
                open = false
                onSelect(choice)
            })
        }
    }
}

@Composable
internal fun Toggle(title: String, enabled: Boolean, onToggle: (Boolean) -> Unit) {
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Text(title, Modifier.weight(1f).padding(end = 12.dp))
        Switch(enabled, onToggle, modifier = Modifier.semantics { contentDescription = title })
    }
}

@Composable
private fun SettingSlider(
    title: String, value: Float, range: ClosedFloatingPointRange<Float>, steps: Int, onFinish: () -> Unit, onChange: (Float) -> Unit,
) {
    Column {
        Text("$title · " + String.format(Locale.ROOT, "%.2f", value), style = MaterialTheme.typography.bodyMedium)
        Slider(value, onChange, valueRange = range, steps = steps,
            onValueChangeFinished = onFinish, modifier = Modifier.semantics { contentDescription = title })
    }
}
