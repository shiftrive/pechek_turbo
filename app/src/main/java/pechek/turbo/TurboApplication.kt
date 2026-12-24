package pechek.turbo

import android.app.Application
import android.content.Context
import androidx.camera.camera2.Camera2Config
import androidx.camera.core.CameraSelector
import androidx.camera.core.CameraXConfig
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import pechek.turbo.printer.ConnectionFactory
import pechek.turbo.printer.Diagnostics
import pechek.turbo.printer.PrintJobManager
import pechek.turbo.printer.PrintRenderer
import pechek.turbo.printer.PrinterDiscovery
import pechek.turbo.printer.PrinterManager
import pechek.turbo.printer.SunmiDriver
import pechek.turbo.settings.SettingsRepository
import java.io.File
import java.util.UUID
import java.util.concurrent.TimeUnit

class TurboApplication : Application(), CameraXConfig.Provider {
    // A front-only booth must not fail initialization if the device advertises a missing rear camera.
    override fun getCameraXConfig(): CameraXConfig =
        CameraXConfig.Builder.fromConfig(Camera2Config.defaultConfig())
            .setAvailableCamerasLimiter(CameraSelector.DEFAULT_FRONT_CAMERA)
            .build()

    internal val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    internal val settings by lazy { SettingsRepository(this) }
    internal val connections by lazy { ConnectionFactory(this) }
    internal val discovery by lazy { PrinterDiscovery(this) }
    internal val printer by lazy { PrinterManager(connections, listOf(SunmiDriver(this)), scope) }
    internal val renderer by lazy { PrintRenderer(this) }
    internal val diagnostics by lazy { Diagnostics(File(noBackupFilesDir, "diagnostics.log")) }
    internal val queue by lazy { PrintJobManager(File(noBackupFilesDir, "print-queue"), printer, renderer, diagnostics, scope) }
    internal val drafts by lazy { File(cacheDir, "camera/${UUID.randomUUID()}").also { it.mkdirs() } }

    override fun onCreate() {
        super.onCreate()
        // No unconfirmed capture is restored. Directory names are process-specific so cleanup cannot race a new capture.
        val current = drafts
        scope.launch(Dispatchers.IO) {
            diagnostics.load()
            current.parentFile?.listFiles().orEmpty().filter { it != current }.forEach { it.deleteRecursively() }
        }
        WorkManager.getInstance(this).enqueueUniquePeriodicWork("print-retention",
            ExistingPeriodicWorkPolicy.KEEP, PeriodicWorkRequestBuilder<RetentionWorker>(1, TimeUnit.HOURS).build())
    }

}

class RetentionWorker(context: Context, parameters: WorkerParameters) : CoroutineWorker(context, parameters) {
    override suspend fun doWork(): Result {
        val app = applicationContext as TurboApplication
        return try {
            app.queue.cleanup()
            Result.success()
        } catch (error: java.io.IOException) {
            app.diagnostics.record("cleanup", error)
            Result.retry()
        }
    }
}
