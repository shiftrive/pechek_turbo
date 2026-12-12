package pechek.turbo.camera

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.provider.Settings
import android.util.Size
import android.view.View
import androidx.activity.compose.LocalActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.camera.core.CameraSelector
import androidx.camera.core.CameraState
import androidx.camera.core.ImageCapture
import androidx.camera.core.ImageCaptureException
import androidx.camera.core.resolutionselector.ResolutionSelector
import androidx.camera.core.resolutionselector.ResolutionStrategy
import androidx.camera.view.CameraController
import androidx.camera.view.LifecycleCameraController
import androidx.camera.view.PreviewView
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.displayCutout
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.material3.Button
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.app.ActivityCompat
import androidx.core.content.ContextCompat
import androidx.core.net.toUri
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.Observer
import androidx.lifecycle.compose.LocalLifecycleOwner
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import androidx.compose.foundation.Image
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import pechek.turbo.printer.PrinterProfile
import pechek.turbo.printer.printSpec
import pechek.turbo.settings.BoothSettings
import pechek.turbo.ui.PhotoFrame
import pechek.turbo.ui.BoothViewModel
import pechek.turbo.ui.Ink
import pechek.turbo.ui.Paper
import pechek.turbo.ui.Symbol
import pechek.turbo.ui.VisitorButton
import pechek.turbo.ui.tr
import java.io.File

@Composable
internal fun CameraScreen(settings: BoothSettings, model: BoothViewModel) {
    val landscape = androidx.compose.ui.platform.LocalConfiguration.current.orientation == android.content.res.Configuration.ORIENTATION_LANDSCAPE
    val config = settings.camera
    val spec = remember(settings.printer, config.aspect) {
        (settings.printer ?: PrinterProfile.preview()).printSpec(config.aspect)
    }
    val context = LocalContext.current
    val owner = LocalLifecycleOwner.current
    val activity = LocalActivity.current
    val scope = rememberCoroutineScope()
    val executor = remember(context) { ContextCompat.getMainExecutor(context) }
    fun hasPermission() = ContextCompat.checkSelfPermission(context, Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED

    var permission by remember { mutableStateOf(hasPermission()) }
    var requested by rememberSaveable { mutableStateOf(false) }
    var bound by remember { mutableStateOf(false) }
    var running by remember { mutableStateOf(false) }
    var preview by remember { mutableStateOf<PreviewView?>(null) }
    var failed by remember { mutableStateOf(false) }
    var retry by remember { mutableIntStateOf(0) }
    var captureFile by remember { mutableStateOf<File?>(null) }
    var timing by remember { mutableIntStateOf(0) }
    var timerTask by remember { mutableStateOf<Job?>(null) }
    var photoFailed by remember { mutableStateOf(false) }
    val launchPermission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { permission = it }
    val controller = remember(context, config.resolution, config.printPreview, retry) {
        LifecycleCameraController(context).apply {
            setEnabledUseCases(if (config.printPreview) CameraController.IMAGE_CAPTURE or CameraController.IMAGE_ANALYSIS
                else CameraController.IMAGE_CAPTURE)
            imageCaptureMode = ImageCapture.CAPTURE_MODE_MINIMIZE_LATENCY
            val edge = config.resolution.edge
            imageCaptureResolutionSelector = ResolutionSelector.Builder().setResolutionStrategy(
                ResolutionStrategy(Size(edge, edge * 3 / 4), ResolutionStrategy.FALLBACK_RULE_CLOSEST_LOWER_THEN_HIGHER),
            ).build()
        }
    }
    val cameraObserver = remember {
        Observer<CameraState> { state ->
            if (state.error != null && !failed) model.report("camera state", IllegalStateException("CameraX error ${state.error?.code}"))
            failed = state.error != null
        }
    }

    LaunchedEffect(permission) {
        if (!permission && !requested) {
            requested = true
            launchPermission.launch(Manifest.permission.CAMERA)
        }
    }

    DisposableEffect(owner) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) permission = hasPermission()
            if (event == Lifecycle.Event.ON_STOP) timerTask?.cancel()
        }
        owner.lifecycle.addObserver(observer)
        onDispose { owner.lifecycle.removeObserver(observer) }
    }

    DisposableEffect(controller, permission, owner, retry, preview) {
        val target = preview
        var disposed = false
        var observed: androidx.lifecycle.LiveData<CameraState>? = null
        fun observeCamera() {
            if (observed != null) return
            observed = controller.cameraInfo?.cameraState
            observed?.observe(owner, cameraObserver)
        }
        val streamObserver = Observer<PreviewView.StreamState> { state ->
            observeCamera()
            running = state == PreviewView.StreamState.STREAMING
        }
        val layoutListener = View.OnLayoutChangeListener { _, _, _, _, _, _, _, _, _ -> observeCamera() }
        bound = false
        running = false
        failed = false
        if (permission && target != null) {
            target.previewStreamState.observe(owner, streamObserver)
            target.addOnLayoutChangeListener(layoutListener)
            controller.initializationFuture.addListener({
                if (!disposed) {
                    try {
                        controller.initializationFuture.get()
                        check(controller.hasCamera(CameraSelector.DEFAULT_FRONT_CAMERA)) { "Front camera unavailable" }
                        controller.cameraSelector = CameraSelector.DEFAULT_FRONT_CAMERA
                        controller.bindToLifecycle(owner)
                        observeCamera()
                        bound = true
                    } catch (error: Exception) {
                        failed = true
                        model.report("bind camera", error)
                    }
                }
            }, executor)
        }
        onDispose {
            disposed = true
            target?.previewStreamState?.removeObserver(streamObserver)
            target?.removeOnLayoutChangeListener(layoutListener)
            observed?.removeObserver(cameraObserver)
            timerTask?.cancel()
            captureFile?.let { model.captureFailed(it) }
            if (permission && target != null) controller.unbind()
        }
    }

    LaunchedEffect(photoFailed) {
        if (photoFailed) {
            delay(2500)
            photoFailed = false
        }
    }

    var frameFailed by remember(controller) { mutableStateOf(false) }
    val frame = if (permission && config.printPreview) livePrintFrame(controller, settings, spec) {
        model.report("live print preview", it)
        frameFailed = true
    } else null

    Box(Modifier.fillMaxSize()) {
        PhotoFrame(spec, config.printPreview) {
            if (permission) {
                AndroidView(
                    factory = { PreviewView(it).apply {
                        implementationMode = PreviewView.ImplementationMode.COMPATIBLE
                        scaleType = PreviewView.ScaleType.FILL_CENTER
                        this.controller = controller
                        preview = this
                    } },
                    update = {
                        it.controller = controller
                        it.scaleX = if (config.mirrorPreview) 1f else -1f
                    },
                    modifier = Modifier.fillMaxSize(),
                )
                if (config.printPreview) {
                    Box(Modifier.fillMaxSize().background(Ink)) {
                        frame?.let { Image(it.asImageBitmap(), null, Modifier.fillMaxSize(), contentScale = ContentScale.Fit) }
                    }
                }
            }
        }
        if (!permission || failed || frameFailed) {
            Column(
                Modifier.align(Alignment.Center).padding(24.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                Text(if (permission) tr("Камера недоступна", "Camera unavailable")
                    else tr("Разрешите доступ к камере", "Allow camera access"), modifier = Modifier.background(Ink).padding(6.dp), color = Paper, textAlign = TextAlign.Center)
                Button(onClick = {
                    if (permission) retry++
                    else if (requested && activity != null && !ActivityCompat.shouldShowRequestPermissionRationale(activity, Manifest.permission.CAMERA)) {
                        context.startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, "package:${context.packageName}".toUri()))
                    } else launchPermission.launch(Manifest.permission.CAMERA)
                }) {
                    Text(if (permission) tr("Повторить", "Retry") else tr("Разрешить", "Allow"))
                }
            }
        } else {
            if (timing > 0) Text(timing.toString(), Modifier.align(Alignment.Center), color = Paper, fontSize = 72.sp)
            Column(
                Modifier.align(if (landscape) Alignment.CenterEnd else Alignment.BottomCenter)
                    .windowInsetsPadding(WindowInsets.displayCutout)
                    .padding(end = if (landscape) 24.dp else 0.dp, bottom = if (landscape) 0.dp else 26.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(14.dp),
            ) {
                if (photoFailed) Text(tr("Не удалось сделать снимок", "Could not take photo"),
                    color = Paper, modifier = Modifier.background(Ink).padding(10.dp))
                VisitorButton(
                    Symbol.CAMERA, tr("Сделать снимок", "Take photo"), primary = true,
                    enabled = bound && running && (!config.printPreview || frame != null) && captureFile == null,
                ) {
                    val file = model.beginCapture() ?: return@VisitorButton
                    captureFile = file
                    timerTask = scope.launch {
                        try {
                            for (count in config.timer downTo 1) {
                                timing = count
                                delay(1000)
                            }
                            timing = 0
                            val metadata = ImageCapture.Metadata().apply { isReversedHorizontal = config.mirrorPhoto }
                            val options = ImageCapture.OutputFileOptions.Builder(file).setMetadata(metadata).build()
                            controller.takePicture(options, executor, object : ImageCapture.OnImageSavedCallback {
                                override fun onImageSaved(result: ImageCapture.OutputFileResults) {
                                    captureFile = null
                                    model.captured(file)
                                }
                                override fun onError(exception: ImageCaptureException) {
                                    captureFile = null
                                    photoFailed = true
                                    model.captureFailed(file, exception)
                                }
                            })
                        } catch (error: CancellationException) {
                            timing = 0
                            captureFile = null
                            model.captureFailed(file)
                            throw error
                        } catch (error: Exception) {
                            timing = 0
                            captureFile = null
                            photoFailed = true
                            model.captureFailed(file, error)
                        }
                    }
                }
            }
        }
    }
}
