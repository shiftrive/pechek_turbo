package pechek.turbo.ui

import android.app.Application
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import pechek.turbo.TurboApplication
import android.os.SystemClock
import pechek.turbo.printer.Transport
import pechek.turbo.printer.ethernet.CableEndpoint
import pechek.turbo.printer.ethernet.withCableDiscovery
import pechek.turbo.printer.JobState
import pechek.turbo.printer.PrintJob
import pechek.turbo.printer.PrinterException
import pechek.turbo.printer.PrinterIssue
import pechek.turbo.printer.PrinterProfile
import pechek.turbo.settings.BoothSettings
import java.io.File
import java.io.IOException
import java.util.UUID

internal sealed interface BoothScreen {
    data object Camera : BoothScreen
    data class Review(val file: File, val jobId: String? = null, val issue: PrinterIssue? = null) : BoothScreen
    data class Printing(val file: File, val jobId: String? = null, val state: JobState = JobState.WAITING) : BoothScreen
    data object Settings : BoothScreen
}

internal data class ProbeResult(
    val profile: PrinterProfile,
    val running: Boolean = false,
    val issue: PrinterIssue? = null,
    val sentTestLine: Boolean = false,
)

internal data class CableSearch(
    val running: Boolean = false,
    val endpoints: List<CableEndpoint> = emptyList(),
    val issue: PrinterIssue? = null,
    val completed: Boolean = false,
)

internal class BoothViewModel(application: Application) : AndroidViewModel(application) {
    val app = application as TurboApplication
    private val mutableScreen = MutableStateFlow<BoothScreen>(BoothScreen.Camera)
    val screen = mutableScreen.asStateFlow()
    val settings = app.settings.settings.stateIn(viewModelScope, SharingStarted.Eagerly, null)
    val jobs = app.queue.jobs
    val unreadableCount = app.queue.unreadableCount
    val logs = app.diagnostics.entries
    private val mutableProbe = MutableStateFlow<ProbeResult?>(null)
    val probe = mutableProbe.asStateFlow()
    private val mutableSettingsIssue = MutableStateFlow<PrinterIssue?>(null)
    val settingsIssue = mutableSettingsIssue.asStateFlow()
    private var draft: File? = null
    private var expiration: Job? = null
    private var capturePending = false

    init {
        viewModelScope.launch {
            guard("queue startup", { mutableSettingsIssue.value = it }) { app.queue.resumePending() }
            settings.first { it != null }?.printer?.takeUnless { it.transport == Transport.DIRECT_ETHERNET }?.let(::probe)
        }
    }

    private val mutableCable = MutableStateFlow(CableSearch())
    val cable = mutableCable.asStateFlow()
    private var adapterId: Int? = null
    private var scanJob: Job? = null
    private var requestedCablePermission = false
    private var nextSearch = 0L

    fun pollCable(force: Boolean = false) {
        val config = settings.value ?: return
        val adapter = app.connections.cableAdapterId()
        if (adapter != adapterId) {
            scanJob?.cancel()
            scanJob = null
            adapterId = adapter
            nextSearch = 0L
            requestedCablePermission = false
            mutableCable.value = CableSearch()
        }
        if (adapter == null || scanJob?.isActive == true) return
        if (mutableCable.value.running) mutableCable.value = mutableCable.value.copy(running = false)
        val profile = PrinterProfile.sam4sDirect()
        try {
            if (!app.connections.hasUsbPermission(profile)) {
                if (force || (!requestedCablePermission && (config.printer == null || config.printer?.transport == Transport.DIRECT_ETHERNET))) {
                    requestedCablePermission = true
                    app.connections.requestUsbPermission(profile)
                }
                mutableCable.value = CableSearch(issue = PrinterIssue.PERMISSION)
                return
            }
        } catch (error: Exception) {
            mutableCable.value = CableSearch(issue = (error as? PrinterException)?.issue ?: PrinterIssue.PERMISSION)
            return
        }
        if (!force && (SystemClock.elapsedRealtime() < nextSearch || jobs.value.any { it.state.active })) return
        scanJob = viewModelScope.launch {
            mutableCable.value = CableSearch(running = true)
            nextSearch = SystemClock.elapsedRealtime() + 30_000
            guard("direct Ethernet discovery", { mutableCable.value = CableSearch(issue = it) }) {
                val found = app.printer.discoverCable(config.profiles)
                if (adapter != app.connections.cableAdapterId()) return@guard
                if (found.isNotEmpty()) {
                    app.settings.update { it.withCableDiscovery(found) }
                    nextSearch = SystemClock.elapsedRealtime() + 120_000
                }
                mutableCable.value = CableSearch(endpoints = found, completed = true)
            }
        }
    }

    fun selectCable(endpoint: CableEndpoint) {
        update { config ->
            val profile = endpoint.profile(config.profiles)
            config.saveProfile(profile).copy(activeId = profile.id)
        }
    }

    fun permitsGesture() = !discarding && !capturePending && (screen.value is BoothScreen.Camera || screen.value is BoothScreen.Review)

    fun beginCapture(): File? {
        if (screen.value != BoothScreen.Camera || capturePending) return null
        capturePending = true
        return File(app.drafts, "${UUID.randomUUID()}.jpg").also { draft = it }
    }

    fun captured(file: File) {
        if (draft != file || screen.value != BoothScreen.Camera) {
            delete(file)
            return
        }
        capturePending = false
        review(BoothScreen.Review(file))
    }

    fun captureFailed(file: File?, error: Throwable? = null) {
        if (file != null && file != draft) {
            delete(file)
            return
        }
        capturePending = false
        discardDraft()
        if (error != null) app.scope.launch(Dispatchers.IO) { app.diagnostics.record("camera", error) }
    }

    fun openSettings() {
        if (!permitsGesture()) return
        discardDraft()
        mutableSettingsIssue.value = null
        mutableScreen.value = BoothScreen.Settings
    }

    fun camera() {
        if (screen.value is BoothScreen.Printing) return
        discardDraft()
        mutableScreen.value = BoothScreen.Camera
    }

    private var discarding = false

    fun retake() {
        val page = screen.value as? BoothScreen.Review ?: return
        if (discarding) return
        val id = page.jobId ?: return camera()
        expiration?.cancel()
        discarding = true
        // Explicit rejection removes both the review draft and the failed job.
        // A timeout or the owner opening settings must still allow a manual retry.
        app.scope.launch {
            try {
                guard("discard print", { if (screen.value == page) review(page.copy(issue = it)) }) {
                    if (!app.queue.remove(id) && jobs.value.any { it.id == id }) {
                        throw IOException("Could not erase rejected print")
                    }
                    if (screen.value == page) camera()
                }
            } finally {
                discarding = false
            }
        }
    }

    fun confirm(confirmedUnknown: Boolean = false) {
        if (discarding) return
        val review = screen.value as? BoothScreen.Review ?: return
        val config = settings.value ?: return
        val existingId = review.jobId
        val previous = jobs.value.firstOrNull { it.id == existingId }
        if (previous?.state == JobState.UNKNOWN && !confirmedUnknown) return
        expiration?.cancel()
        scanJob?.cancel()
        mutableScreen.value = BoothScreen.Printing(review.file, existingId)
        viewModelScope.launch {
            guard("enqueue/retry", { review(review.copy(issue = it)) }) {
                val id = if (existingId == null) app.queue.enqueue(review.file, config) else {
                    if (!app.queue.retry(existingId, confirmedUnknown, config.profiles)) throw PrinterException(PrinterIssue.STORAGE, "Job no longer retryable")
                    existingId
                }
                var finished: PrintJob? = null
                jobs.first { jobs ->
                    val task = jobs.firstOrNull { it.id == id } ?: return@first false
                    mutableScreen.value = BoothScreen.Printing(review.file, id, task.state)
                    if (!task.state.active) finished = task
                    finished != null
                }
                val job = requireNotNull(finished)
                if (job.state.delivered) {
                    discardDraft()
                    delay(1000)
                    mutableScreen.value = BoothScreen.Camera
                } else if (job.issue == PrinterIssue.NO_FACE) {
                    review(BoothScreen.Review(review.file, issue = job.issue))
                    app.queue.remove(id)
                } else review(BoothScreen.Review(review.file, id, job.issue))
            }
        }
    }

    private fun review(screen: BoothScreen.Review) {
        expiration?.cancel()
        mutableScreen.value = screen
        expiration = viewModelScope.launch {
            delay(5 * 60_000L)
            camera()
        }
    }

    fun update(change: (BoothSettings) -> BoothSettings) {
        viewModelScope.launch {
            guard("save settings", { mutableSettingsIssue.value = it }) {
                try {
                    app.settings.update(change)
                    if (mutableSettingsIssue.value == PrinterIssue.INVALID_SETTINGS) mutableSettingsIssue.value = null
                } catch (error: IllegalArgumentException) {
                    throw PrinterException(PrinterIssue.INVALID_SETTINGS, cause = error)
                }
            }
        }
    }

    fun clearRegisterProbe() {
        val previous = mutableProbe.value ?: return
        if (!previous.running && previous.profile.transport == Transport.USB_RNDIS) mutableProbe.value = null
    }

    fun probe(profile: PrinterProfile, testLine: Boolean = false) {
        if (mutableProbe.value?.running == true) return
        mutableProbe.value = ProbeResult(profile, running = true)
        viewModelScope.launch {
            guard("connect", { mutableProbe.value = ProbeResult(profile, issue = it) }) {
                if (testLine) app.printer.testDirectEthernet(profile) else app.printer.probe(profile)
                mutableProbe.value = ProbeResult(profile, sentTestLine = testLine)
            }
        }
    }

    private val mutablePaperSeed = MutableStateFlow(pechek.turbo.newspaper.Stories.nextSeed())
    val paperSeed = mutablePaperSeed.asStateFlow()
    fun shufflePoster(poster: pechek.turbo.poster.PosterSettings) {
        mutablePaperSeed.value = poster.nextSeed(paperSeed.value)
    }

    fun shufflePaper() {
        mutablePaperSeed.value = pechek.turbo.newspaper.Stories.nextSeed(paperSeed.value)
    }

    fun testPrint(config: BoothSettings, previewFortune: String?, calibration: Boolean = false) {
        if (jobs.value.any { it.sample && it.state.active } || testEnqueuing) return
        testEnqueuing = true
        scanJob?.cancel()
        viewModelScope.launch {
            mutableSettingsIssue.value = null
            try {
                guard("test print", { mutableSettingsIssue.value = it }) { app.queue.enqueue(null, config, previewFortune, paperSeed.value, calibration) }
            } finally {
                testEnqueuing = false
            }
        }
    }
    private var testEnqueuing = false

    fun retry(job: PrintJob, confirmedUnknown: Boolean) {
        viewModelScope.launch {
            guard("retry job", { mutableSettingsIssue.value = it }) {
                if (!app.queue.retry(job.id, confirmedUnknown, settings.value?.profiles.orEmpty())) throw PrinterException(PrinterIssue.STORAGE, "Job expired or already queued")
            }
        }
    }

    fun remove(job: PrintJob) {
        viewModelScope.launch {
            guard("delete job", { mutableSettingsIssue.value = it }) {
                if (!app.queue.remove(job.id)) throw IOException("Could not delete job")
            }
        }
    }

    fun eraseUnreadable() {
        viewModelScope.launch { guard("remove unreadable jobs", { mutableSettingsIssue.value = it }) {
            app.queue.eraseUnreadable()
        } }
    }

    fun cleanup() {
        viewModelScope.launch { guard("cleanup", { mutableSettingsIssue.value = it }) { app.queue.cleanup() } }
    }

    fun report(operation: String, error: Throwable) {
        app.scope.launch(Dispatchers.IO) { app.diagnostics.record(operation, error) }
    }

    private suspend fun guard(operation: String, onError: (PrinterIssue) -> Unit, block: suspend () -> Unit) {
        try {
            block()
        } catch (error: CancellationException) {
            throw error
        } catch (error: Exception) {
            report(operation, error)
            onError(when (error) {
                is PrinterException -> error.issue
                is SecurityException -> PrinterIssue.PERMISSION
                is IOException -> PrinterIssue.STORAGE
                else -> PrinterIssue.CONNECTION
            })
        } catch (error: OutOfMemoryError) {
            report(operation, error)
            onError(PrinterIssue.OUT_OF_MEMORY)
        }
    }

    private fun delete(file: File) {
        app.scope.launch(Dispatchers.IO) { file.delete() }
    }

    private fun discardDraft() {
        expiration?.cancel()
        expiration = null
        draft?.let(::delete)
        draft = null
        capturePending = false
    }

    override fun onCleared() {
        discardDraft()
        super.onCleared()
    }
}
