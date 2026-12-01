package pechek.turbo.printer

import android.util.Log
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import pechek.turbo.storage.writeAtomic
import java.io.File

internal class Diagnostics(private val file: File) {
    private val mutableEntries = MutableStateFlow<List<String>>(emptyList())
    val entries = mutableEntries.asStateFlow()

    @Synchronized
    fun load() {
        if (file.exists()) {
            runCatching { file.bufferedReader().use { it.readLines().takeLast(64) } }.onSuccess {
                mutableEntries.value = it
            }
        }
    }

    @Synchronized
    fun record(operation: String, error: Throwable) {
        val entry = listOf(System.currentTimeMillis(), operation, error.javaClass.simpleName,
            error.message.orEmpty().replace(Regex("[\\r\\n]+"), " ").take(220)).joinToString("\t")
        val lines = (mutableEntries.value + entry).takeLast(64)
        mutableEntries.value = lines
        runCatching { writeAtomic(file) { it.write(lines.joinToString("\n").toByteArray()) } }
            .onFailure { Log.w("PechekTurbo", "Could not persist diagnostics", it) }
    }
}
