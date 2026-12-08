package pechek.turbo.camera

import android.graphics.Bitmap
import android.graphics.Matrix
import android.os.SystemClock
import androidx.camera.core.ImageProxy
import androidx.camera.view.LifecycleCameraController
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.core.content.ContextCompat
import pechek.turbo.imageprocessing.Raster
import pechek.turbo.printer.renderPrintPhoto
import pechek.turbo.receiptrenderer.PrintSpec
import pechek.turbo.settings.BoothSettings
import pechek.turbo.storage.BitmapCodec
import java.util.concurrent.CancellationException
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean

@Composable
internal fun livePrintFrame(
    controller: LifecycleCameraController, settings: BoothSettings, spec: PrintSpec, onError: (Throwable) -> Unit,
): Bitmap? {
    val main = ContextCompat.getMainExecutor(LocalContext.current)
    var latest by remember(controller, settings, spec) { mutableStateOf<Bitmap?>(null) }
    DisposableEffect(controller, settings, spec) {
        val worker = Executors.newSingleThreadExecutor()
        val active = AtomicBoolean(true)
        var nextFrame = 0L
        var failed = false
        controller.setImageAnalysisAnalyzer(worker) { image ->
            try {
                if (failed || !active.get() || SystemClock.elapsedRealtime() < nextFrame) return@setImageAnalysisAnalyzer
                nextFrame = SystemClock.elapsedRealtime() + 100
                val source = image.orientedRaster(settings.camera.mirrorPhoto)
                val result = renderPrintPhoto(source, spec, settings.preset, settings.style) {
                    if (!active.get()) throw CancellationException()
                }
                val bitmap = BitmapCodec.toBitmap(result)
                main.execute { if (active.get()) latest = bitmap else bitmap.recycle() }
            } catch (_: CancellationException) {
                // Screen disposed while processing a frame.
            } catch (error: Exception) {
                failed = true
                main.execute { if (active.get()) onError(error) }
            } catch (error: OutOfMemoryError) {
                failed = true
                main.execute { if (active.get()) onError(error) }
            } finally {
                image.close()
            }
        }
        onDispose {
            active.set(false)
            controller.clearImageAnalysisAnalyzer()
            worker.shutdown()
        }
    }
    return latest
}

private fun ImageProxy.orientedRaster(mirror: Boolean): Raster {
    val full = toBitmap()
    try {
        val crop = cropRect
        val transform = Matrix().apply {
            setRotate(imageInfo.rotationDegrees.toFloat())
            if (mirror) postScale(-1f, 1f)
        }
        val upright = Bitmap.createBitmap(full, crop.left, crop.top, crop.width(), crop.height(), transform, false)
        return try { BitmapCodec.toRaster(upright) } finally { if (upright !== full) upright.recycle() }
    } finally { full.recycle() }
}
