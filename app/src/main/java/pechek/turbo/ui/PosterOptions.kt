package pechek.turbo.ui

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Slider
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import pechek.turbo.poster.HeadlineSource
import pechek.turbo.poster.PosterFont
import pechek.turbo.poster.PosterLayout
import pechek.turbo.poster.PosterSettings
import pechek.turbo.receipt.FortuneBank
import kotlin.math.roundToInt

@Composable
internal fun PosterOptions(
    settings: PosterSettings, model: BoothViewModel, preview: (PosterSettings) -> Unit, save: () -> Unit,
) {
    fun apply(value: PosterSettings) {
        preview(value)
        save()
    }

    val seed by model.paperSeed.collectAsStateWithLifecycle()
    TextButton(onClick = { model.shufflePoster(settings) }) {
        Text(tr("Другой вариант", "Shuffle") + " · " + settings.headline(seed))
    }
    val layouts = listOf(tr("Классика", "Classic"), tr("Наклон", "Tilt"), tr("Повтор", "Repeat"),
        tr("Во весь кадр", "Cover"), tr("Случайная", "Random"))
    Choice(tr("Композиция", "Layout"), PosterLayout.entries, settings.layout, { layouts[it.ordinal] }) {
        apply(settings.copy(layout = it))
    }
    val subjects = listOf(tr("Силуэт", "Silhouette"), tr("Головы", "Heads"))
    Choice(tr("Портрет", "Portrait"), listOf(false, true), settings.headsOnly, { subjects[if (it) 1 else 0] }) {
        apply(settings.copy(headsOnly = it))
    }
    PosterHeadline(settings, ::apply)
    Choice(tr("Шрифт", "Typeface"), PosterFont.entries, settings.font,
        { if (it == PosterFont.RUBIK) "Rubik Mono One" else "Montserrat Bold" }) {
        apply(settings.copy(font = it))
    }
    val dots = tr("точ.", "dots")
    PosterSlider(tr("Высота заголовка", "Headline height"), settings.titleHeight, 18..75, save) {
        preview(settings.copy(titleHeight = it))
    }
    PosterSlider(tr("Размер портрета", "Portrait size"), settings.subjectSize, 35..100, save) {
        preview(settings.copy(subjectSize = it))
    }
    PosterSlider(tr("Слева направо", "Left to right"), settings.position, 0..100, save) {
        preview(settings.copy(position = it))
    }
    PosterSlider(tr("Шаг растра", "Halftone pitch"), settings.pitch, 2..12, save, dots) {
        preview(settings.copy(pitch = it))
    }
    PosterSlider(tr("Белая обводка", "White outline"), settings.outline, 0..10, save, dots) {
        preview(settings.copy(outline = it))
    }
    PosterSlider(tr("Смещение тени", "Shadow offset"), settings.shadow, 0..20, save) {
        preview(settings.copy(shadow = it))
    }
    PosterSlider(tr("Фоновый мазок", "Brush stroke"), settings.brush, 0..75, save) {
        preview(settings.copy(brush = it))
    }
    PosterSlider(tr("Потёртости", "Ink wear"), settings.wear, 0..75, save) {
        preview(settings.copy(wear = it))
    }
}

@Composable
private fun PosterHeadline(settings: PosterSettings, apply: (PosterSettings) -> Unit) {
    var editing by rememberSaveable { mutableStateOf(false) }
    var failed by remember { mutableStateOf(false) }
    var loading by remember { mutableStateOf(false) }
    val resolver = LocalContext.current.contentResolver
    val scope = rememberCoroutineScope()
    val current by rememberUpdatedState(settings)
    val commit by rememberUpdatedState(apply)
    val document = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) scope.launch {
            loading = true
            failed = false
            try {
                val words = withContext(Dispatchers.IO) {
                    requireNotNull(resolver.openInputStream(uri)).use { input ->
                        PosterSettings.importLines(FortuneBank.import("poster.txt", input).lines)
                    }
                }
                commit(current.copy(source = HeadlineSource.FILE, lines = words))
            } catch (error: CancellationException) {
                throw error
            } catch (_: Exception) {
                failed = true
            } finally {
                loading = false
            }
        }
    }
    fun chooseFile() = document.launch(arrayOf("text/*", "application/octet-stream"))
    val sources = listOf(tr("Встроенные фразы", "Built-in phrases"), tr("Свой текст", "Custom text"),
        tr("Список из TXT", "List from TXT"))
    Choice(tr("Заголовок", "Headline"), HeadlineSource.entries, settings.source, { sources[it.ordinal] }) {
        failed = false
        when {
            it == HeadlineSource.CUSTOM && settings.title.isBlank() -> editing = true
            it == HeadlineSource.FILE && settings.lines.isEmpty() -> chooseFile()
            else -> apply(settings.copy(source = it))
        }
    }
    if (settings.source == HeadlineSource.CUSTOM) {
        OutlinedButton({ editing = true }) { Text(tr("Изменить", "Edit") + " · " + settings.title) }
    }
    if (settings.source == HeadlineSource.FILE || failed || loading) {
        OutlinedButton({ chooseFile() }, enabled = !loading) {
            Text(tr("Загрузить TXT", "Import TXT") + " · " + settings.lines.size)
        }
    }
    if (failed) Text(tr("Нужен TXT в UTF-8. До 256 строк по 24 знака.",
        "Use UTF-8 TXT with up to 256 lines, 24 characters per line."), color = MaterialTheme.colorScheme.error)
    if (editing) {
        var title by rememberSaveable { mutableStateOf(settings.title) }
        AlertDialog(onDismissRequest = { editing = false }, title = { Text(tr("Заголовок", "Headline")) },
            text = {
                OutlinedTextField(title, { title = it.replace('\n', ' ').take(PosterSettings.MAX_TITLE) },
                    singleLine = true, modifier = Modifier.fillMaxWidth(),
                    supportingText = { Text("${title.length} / ${PosterSettings.MAX_TITLE}") })
            }, confirmButton = {
                TextButton(onClick = {
                    apply(settings.copy(source = HeadlineSource.CUSTOM, title = title.trim()))
                    editing = false
                }, enabled = title.isNotBlank() && title.uppercase().length <= PosterSettings.MAX_TITLE) {
                    Text(tr("Применить", "Apply"))
                }
            }, dismissButton = { TextButton({ editing = false }) { Text(tr("Отмена", "Cancel")) } })
    }
}

@Composable
private fun PosterSlider(label: String, value: Int, limits: IntRange, save: () -> Unit,
    unit: String = "%", change: (Int) -> Unit) {
    Column {
        Text("$label · $value $unit", style = MaterialTheme.typography.bodyMedium)
        Slider(value.toFloat(), { change(it.roundToInt()) }, steps = limits.last - limits.first - 1,
            valueRange = limits.first.toFloat()..limits.last.toFloat(), onValueChangeFinished = save,
            modifier = Modifier.semantics { contentDescription = label })
    }
}
