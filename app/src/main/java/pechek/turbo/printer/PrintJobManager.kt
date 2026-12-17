package pechek.turbo.printer

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import pechek.turbo.receipt.MAX_TICKET_ROWS
import pechek.turbo.receipt.ReceiptLayout
import org.json.JSONObject
import pechek.turbo.imageprocessing.PrintPreset
import pechek.turbo.settings.BoothSettings
import pechek.turbo.settings.PhotoAspect
import pechek.turbo.settings.StyleSettings
import pechek.turbo.storage.syncDirectory
import pechek.turbo.storage.writeAtomic
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.File
import java.io.IOException
import java.util.UUID

enum class JobState {
    WAITING, PREPARING, CONNECTING, SENDING, TRANSFERRED, PRINTED, ERROR, UNKNOWN;

    val active get() = this in listOf(WAITING, PREPARING, CONNECTING, SENDING)
    val delivered get() = this in listOf(TRANSFERRED, PRINTED)
    val retryable get() = this == ERROR || this == UNKNOWN
}

data class PrintJob(
    val id: String,
    val createdAt: Long,
    val state: JobState,
    val profile: PrinterProfile,
    val preset: PrintPreset,
    val style: StyleSettings,
    val aspect: PhotoAspect,
    val sample: Boolean,
    val issue: PrinterIssue? = null,
    val receipt: ReceiptLayout = ReceiptLayout(),
    val fortune: String? = null,
    val paperSeed: Int = 0,
) {
    internal fun encode() = JSONObject().apply {
        put("id", id); put("created", createdAt); put("state", state.name); put("profile", profile.toJson())
        put("preset", preset.id); put("style", style.toJson()); put("aspect", aspect.name)
        put("receipt", receipt.json()); put("fortune", fortune)
        put("paperSeed", paperSeed)
        put("sample", sample); put("issue", issue?.name)
    }.toString()

    companion object {
        internal fun decode(json: String) = with(JSONObject(json)) {
            val preset = PrintPreset.fromId(getString("preset"))
            PrintJob(
                getString("id"), getLong("created"), JobState.valueOf(getString("state")),
                PrinterProfile.fromJson(getJSONObject("profile")), preset,
                StyleSettings.fromJson(getJSONObject("style"), preset),
                PhotoAspect.valueOf(getString("aspect")), getBoolean("sample"),
                optString("issue").takeIf { it.isNotEmpty() }?.let(PrinterIssue::valueOf),
                ReceiptLayout.read(optJSONObject("receipt")), optString("fortune").takeIf(String::isNotEmpty), optInt("paperSeed"),
            )
        }
    }
}

internal fun recoveredJob(job: PrintJob): PrintJob = when (job.state) {
    JobState.SENDING -> job.copy(state = JobState.UNKNOWN, issue = PrinterIssue.UNKNOWN)
    JobState.PREPARING, JobState.CONNECTING -> job.copy(state = JobState.WAITING)
    else -> job
}

internal class PrintJobManager(
    private val root: File,
    private val printer: PrinterManager,
    private val renderer: PrintRenderer,
    private val diagnostics: Diagnostics,
    private val scope: CoroutineScope,
) {
    private val changes = Mutex()
    private val runner = Mutex()
    private val initialized = CompletableDeferred<Unit>()
    private val mutableJobs = MutableStateFlow<List<PrintJob>>(emptyList())
    val jobs = mutableJobs.asStateFlow()

    init {
        scope.launch(Dispatchers.IO) {
            try {
                if (!root.isDirectory) {
                    if (!root.mkdirs()) throw IOException("Cannot create queue")
                    syncDirectory(requireNotNull(root.parentFile))
                }
                val restored = root.listFiles().orEmpty().filter(File::isDirectory).mapNotNull { directory ->
                    try {
                        val entry = PrintJob.decode(journal(directory).readText())
                        require(entry.id == directory.name)
                        val job = recoveredJob(entry)
                        if (job != entry) {
                            runCatching { save(job) }.onFailure { diagnostics.record("recover status", it) }
                        }
                        if (job.state.delivered) removeImage(directory)
                        directory.listFiles().orEmpty().filter { it.name.endsWith(".part") }.forEach(File::delete)
                        job
                    } catch (error: Exception) {
                        diagnostics.record("recover", error)
                        directory.deleteRecursively()
                        null
                    }
                }
                mutableJobs.value = restored.sortedBy { it.createdAt }
                cleanupLocked()
                initialized.complete(Unit)
            } catch (error: Exception) {
                diagnostics.record("open queue", error)
                initialized.completeExceptionally(error)
            }
        }
    }

    suspend fun resumePending() {
        initialized.await()
        launchRunner()
    }

    suspend fun enqueue(source: File?, settings: BoothSettings, previewFortune: String? = null, previewSeed: Int = 0): String = withContext(Dispatchers.IO) {
        initialized.await()
        val profile = settings.printer ?: throw PrinterException(PrinterIssue.NO_PRINTER)
        val seed = if (source == null) previewSeed else when (settings.preset) {
            PrintPreset.NEWSPAPER -> pechek.turbo.newspaper.Stories.nextSeed(
                jobs.value.lastOrNull { it.preset == PrintPreset.NEWSPAPER }?.paperSeed)
            PrintPreset.POSTER -> settings.style.poster.nextSeed(
                jobs.value.lastOrNull { !it.sample && it.preset == PrintPreset.POSTER }?.paperSeed)
            else -> 0
        }
        // Keep only the selected headline in the journal. Retries reuse it and the same print texture.
        val style = if (settings.preset == PrintPreset.POSTER) {
            val poster = settings.style.poster
            settings.style.copy(poster = poster.copy(source = pechek.turbo.poster.HeadlineSource.CUSTOM,
                title = poster.headline(seed), lines = emptyList()))
        } else settings.style
        val job = PrintJob(UUID.randomUUID().toString(), System.currentTimeMillis(), JobState.WAITING,
            profile, settings.preset, style, settings.camera.aspect, sample = source == null,
            paperSeed = seed, receipt = settings.receipt)
        changes.withLock {
            cleanupLocked()
            if (mutableJobs.value.count { !it.state.delivered } >= MAX_RETAINED) {
                throw PrinterException(PrinterIssue.STORAGE, "Print queue full")
            }
            val directory = directory(job)
            if (!directory.mkdir()) throw IOException("Cannot create print job")
            try {
                syncDirectory(root)
                if (source != null) {
                    require(source.isFile && source.length() in 1..32_000_000)
                    writeAtomic(sourceFile(directory)) { output ->
                        source.inputStream().use { it.copyTo(output) }
                    }
                }
                val fortune = if (!settings.receipt.enabled || !settings.receipt.showFortune) null
                    else if (job.sample) {
                        val bank = settings.activeFortunes
                        previewFortune?.takeIf { it in bank.lines } ?: bank.pick()
                    } else reserveFortune(settings)
                publish(job.copy(fortune = fortune))
            } catch (error: Exception) {
                directory.deleteRecursively()
                throw error
            }
        }
        launchRunner()
        job.id
    }

    // Called under changes.withLock, once per new visitor job. Copies and retries use the job snapshot.
    private fun reserveFortune(settings: BoothSettings): String? {
        val file = File(root, if (settings.useNewYear) "new-year-2027.draw" else "custom.draw")
        val state = if (file.isFile) file.readBytes() else null
        val last = mutableJobs.value.lastOrNull { !it.sample && it.fortune != null }?.fortune
        val draw = settings.activeFortunes.sequence.draw(state, last) ?: return null
        writeAtomic(file) { it.write(draw.state) }
        return draw.text
    }

    suspend fun retry(id: String, confirmedUnknown: Boolean): Boolean = withContext(Dispatchers.IO) {
        initialized.await()
        val queued = changes.withLock {
            val job = mutableJobs.value.find { it.id == id } ?: return@withLock false
            if (!job.state.retryable || (job.state == JobState.UNKNOWN && !confirmedUnknown)) return@withLock false
            if (expired(job)) return@withLock false
            publish(job.copy(state = JobState.WAITING, issue = null))
            true
        }
        if (queued) launchRunner()
        queued
    }

    suspend fun remove(id: String): Boolean = withContext(Dispatchers.IO) {
        initialized.await()
        changes.withLock {
            val job = mutableJobs.value.find { it.id == id } ?: return@withLock false
            if (job.state.active) return@withLock false
            delete(job)
        }
    }

    suspend fun cleanup() = withContext(Dispatchers.IO) {
        initialized.await()
        changes.withLock { cleanupLocked() }
    }

    private fun launchRunner() {
        scope.launch(Dispatchers.IO) {
            runner.withLock {
                while (true) {
                    val next = changes.withLock {
                        cleanupLocked()
                        val waiting = mutableJobs.value.firstOrNull { it.state == JobState.WAITING }
                        if (waiting != null) {
                            try {
                                publish(waiting.copy(state = JobState.PREPARING))
                            } catch (error: IOException) {
                                diagnostics.record("claim job", error)
                                show(waiting.copy(state = JobState.ERROR, issue = PrinterIssue.STORAGE))
                                return@withLock null
                            }
                        }
                        waiting
                    } ?: break
                    runJob(next)
                }
            }
        }
    }

    private suspend fun runJob(job: PrintJob) {
        var phase = JobState.PREPARING
        val directory = directory(job)
        try {
            val encoded = File(directory, "raster.bin")
            val raster = if (encoded.isFile) readRaster(encoded) else {
                val input = sourceFile(directory).takeUnless { job.sample }
                val packed = PackedRaster.from(renderer.render(input, job.profile, job.aspect, job.preset, job.style, job.receipt, job.fortune, job.paperSeed))
                writeAtomic(encoded) { stream ->
                    DataOutputStream(stream).apply {
                        writeInt(packed.width)
                        writeInt(packed.height)
                        write(packed.bytes)
                        flush()
                    }
                }
                sourceFile(directory).delete()
                packed
            }
            phase = JobState.CONNECTING
            transition(job, phase)
            val completion = printer.print(job.profile, raster) {
                transition(job, JobState.SENDING)
                phase = JobState.SENDING
            }
            val finalState = when (completion) {
                PrintCompletion.TRANSFERRED -> JobState.TRANSFERRED
                PrintCompletion.PRINTED -> JobState.PRINTED
            }
            changes.withLock {
                publish(job.copy(state = finalState, issue = null))
                removeImage(directory)
            }
        } catch (error: CancellationException) {
            throw error
        } catch (error: Exception) {
            fail(job, phase, error)
        } catch (error: OutOfMemoryError) {
            fail(job, phase, error)
        }
    }

    private suspend fun fail(job: PrintJob, phase: JobState, error: Throwable) {
        diagnostics.record("print/$phase", error)
        val issue = when (error) {
            is PrinterException -> error.issue
            is SecurityException -> PrinterIssue.PERMISSION
            is OutOfMemoryError -> PrinterIssue.OUT_OF_MEMORY
            else -> if (phase == JobState.PREPARING) PrinterIssue.IMAGE else PrinterIssue.CONNECTION
        }
        val state = if (phase == JobState.SENDING) JobState.UNKNOWN else JobState.ERROR
        changes.withLock {
            val updated = job.copy(state = state, issue = issue)
            try {
                publish(updated)
            } catch (storageError: IOException) {
                // The last durable state still determines recovery after a process restart.
                diagnostics.record("save failure", storageError)
                show(updated)
            }
        }
    }

    private fun readRaster(file: File): PackedRaster = DataInputStream(file.inputStream()).use { input ->
        val width = input.readInt()
        val height = input.readInt()
        if (width !in 1..1024 || height !in 1..MAX_TICKET_ROWS) throw IOException("Invalid stored raster size")
        val bytes = ByteArray((width + 7) / 8 * height)
        input.readFully(bytes)
        if (input.read() != -1) throw IOException("Invalid stored raster length")
        PackedRaster(width, height, bytes)
    }

    private suspend fun transition(job: PrintJob, state: JobState) {
        changes.withLock { publish(job.copy(state = state, issue = null)) }
    }

    private fun publish(job: PrintJob) {
        save(job)
        show(job)
    }

    private fun show(job: PrintJob) {
        val list = mutableJobs.value
        mutableJobs.value = if (list.any { it.id == job.id }) list.map { if (it.id == job.id) job else it } else list + job
    }

    private fun directory(job: PrintJob) = File(root, job.id)
    private fun sourceFile(directory: File) = File(directory, "source.jpg")
    private fun journal(directory: File) = File(directory, "job.json")
    private fun save(job: PrintJob) = writeAtomic(journal(directory(job))) { it.write(job.encode().toByteArray()) }

    private fun removeImage(directory: File) {
        sourceFile(directory).delete()
        File(directory, "raster.bin").delete()
        runCatching { syncDirectory(directory) }.onFailure { diagnostics.record("erase image", it) }
    }

    private fun cleanupLocked() {
        val jobs = mutableJobs.value
        jobs.filter { (!it.state.active || it.state == JobState.WAITING) && expired(it) }.forEach(::delete)
        jobs.filter { it.state.delivered }.dropLast(16).forEach(::delete)
    }

    private fun delete(job: PrintJob): Boolean {
        val directory = directory(job)
        if (directory.exists() && !directory.deleteRecursively()) return false
        runCatching { syncDirectory(root) }.onFailure { diagnostics.record("erase job", it) }
        mutableJobs.value = mutableJobs.value.filterNot { it.id == job.id }
        return true
    }

    private fun expired(job: PrintJob) = System.currentTimeMillis() - job.createdAt >= RETENTION_MS

    companion object {
        private const val MAX_RETAINED = 24
        private const val RETENTION_MS = 24L * 60 * 60 * 1000
    }
}
