package pechek.turbo.ui

import android.graphics.Bitmap
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.displayCutout
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.scale
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import pechek.turbo.printer.JobState
import pechek.turbo.printer.PrinterIssue
import kotlinx.coroutines.ensureActive
import pechek.turbo.printer.PrinterProfile
import pechek.turbo.printer.printSpec
import pechek.turbo.printer.renderPrintPhoto
import pechek.turbo.settings.BoothSettings
import pechek.turbo.storage.BitmapCodec

@Composable
internal fun VisitorButton(symbol: Symbol, label: String, primary: Boolean, enabled: Boolean = true, onClick: () -> Unit) {
    val interactions = remember { MutableInteractionSource() }
    val pressed by interactions.collectIsPressedAsState()
    val scale by animateFloatAsState(if (pressed) .92f else 1f, label = "Button press")
    Box(
        Modifier.size(if (symbol == Symbol.CAMERA) 84.dp else 68.dp).scale(scale)
            .clip(CircleShape).border(2.dp, if (enabled) Paper else Muted, CircleShape)
            .clickable(interactionSource = interactions, indication = null, enabled = enabled, role = Role.Button, onClick = onClick)
            .semantics { contentDescription = label }
            .padding(7.dp).background(if (primary && enabled) Paper else Ink.copy(alpha = .88f), CircleShape),
        contentAlignment = Alignment.Center,
    ) {
        PechekSymbol(symbol, color = if (primary && enabled) Ink else Paper)
    }
}

@Composable
internal fun ReviewScreen(page: BoothScreen.Review, settings: BoothSettings, model: BoothViewModel) {
    val landscape = androidx.compose.ui.platform.LocalConfiguration.current.orientation == android.content.res.Configuration.ORIENTATION_LANDSCAPE
    val camera = settings.camera
    val spec = remember(settings.printer, camera.aspect) {
        (settings.printer ?: PrinterProfile.preview()).printSpec(camera.aspect)
    }
    val jobs by model.jobs.collectAsStateWithLifecycle()
    val unknown = jobs.firstOrNull { it.id == page.jobId }?.state == JobState.UNKNOWN
    var prompt by remember { mutableStateOf(false) }
    var failed by remember(page.file) { mutableStateOf<PrinterIssue?>(null) }
    val photo by produceState<Bitmap?>(null, page.file, settings) {
        value = try {
            if (camera.printPreview) {
                val source = withContext(Dispatchers.IO) { BitmapCodec.decode(page.file) }
                withContext(Dispatchers.Default) {
                    BitmapCodec.toBitmap(renderPrintPhoto(source, spec, settings.preset, settings.style) { ensureActive() })
                }
            } else withContext(Dispatchers.IO) { BitmapCodec.decodeBitmap(page.file, camera.resolution.edge, applyExif = true) }
        } catch (error: CancellationException) {
            throw error
        } catch (error: Exception) {
            model.report("review", error)
            failed = PrinterIssue.IMAGE
            null
        } catch (error: OutOfMemoryError) {
            model.report("review", error)
            failed = PrinterIssue.OUT_OF_MEMORY
            null
        }
    }
    Box(Modifier.fillMaxSize()) {
        PhotoFrame(spec, camera.printPreview) {
            photo?.let {
                Image(it.asImageBitmap(), tr("Сделанный снимок", "Captured photo"),
                    Modifier.fillMaxSize(), contentScale = ContentScale.Crop)
            }
        }
        if (photo == null && failed == null) CircularProgressIndicator(Modifier.align(Alignment.Center), color = Muted)
        Column(
            Modifier.align(if (landscape) Alignment.CenterEnd else Alignment.BottomCenter).windowInsetsPadding(WindowInsets.displayCutout).padding(16.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            val message = failed ?: page.issue
            if (unknown || message != null) {
                val text = if (unknown && message == null) JobState.UNKNOWN.label() else message?.label().orEmpty()
                Text(text, color = Paper, textAlign = TextAlign.Center,
                    modifier = Modifier.background(Ink, RoundedCornerShape(3.dp)).padding(horizontal = 14.dp, vertical = 8.dp))
            }
            val actions: @Composable () -> Unit = {
                VisitorButton(Symbol.RETAKE, tr("Переснять", "Retake"), primary = false, onClick = model::camera)
                if (message != PrinterIssue.NO_FACE) VisitorButton(
                    if (page.issue == null) Symbol.PRINT else Symbol.RETRY,
                    if (page.issue == null) tr("Подтвердить и печатать", "Confirm and print") else tr("Повторить отправку", "Retry sending"),
                    primary = true, enabled = photo != null,
                ) { if (unknown) prompt = true else model.confirm() }
            }
            if (landscape) Column(verticalArrangement = Arrangement.spacedBy(16.dp), content = { actions() })
            else Row(horizontalArrangement = Arrangement.spacedBy(24.dp)) { actions() }
        }
    }
    if (prompt) RetryUnknownDialog({ prompt = false }) {
        prompt = false
        model.confirm(confirmedUnknown = true)
    }
}

@Composable
internal fun RetryUnknownDialog(onDismiss: () -> Unit, onConfirm: () -> Unit) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(JobState.UNKNOWN.label()) },
        text = { Text(tr("Проверьте лоток принтера. Повтор может напечатать ещё одну копию.",
            "Check the printer output. Retrying may print another copy.")) },
        confirmButton = { TextButton(onClick = onConfirm) { Text(tr("Повторить", "Retry")) } },
        dismissButton = { TextButton(onClick = onDismiss) { Text(tr("Отмена", "Cancel")) } },
    )
}

@Composable
internal fun PrintingScreen(state: JobState) {
    Box(Modifier.fillMaxSize().background(Ink), contentAlignment = Alignment.Center) {
        Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(18.dp)) {
            if (state.active) CircularProgressIndicator(Modifier.size(32.dp), color = Paper, strokeWidth = 2.dp)
            else PechekSymbol(Symbol.PRINT)
            Text(state.label(), color = Paper)
        }
    }
}
