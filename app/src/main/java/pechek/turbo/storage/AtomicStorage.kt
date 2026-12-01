package pechek.turbo.storage

import android.system.ErrnoException
import android.system.Os
import android.system.OsConstants
import java.io.File
import java.io.FileOutputStream
import java.io.IOException

internal fun writeAtomic(destination: File, write: (FileOutputStream) -> Unit) {
    val directory = requireNotNull(destination.parentFile)
    val temporary = File(directory, "${destination.name}.part")
    try {
        FileOutputStream(temporary).use { stream ->
            write(stream)
            stream.flush()
            stream.fd.sync()
        }
        if (!temporary.renameTo(destination)) throw IOException("Cannot replace ${destination.name}")
        syncDirectory(directory)
    } finally {
        temporary.delete()
    }
}

internal fun syncDirectory(directory: File) {
    try {
        val descriptor = Os.open(directory.path, OsConstants.O_RDONLY, 0)
        try {
            Os.fsync(descriptor)
        } finally {
            Os.close(descriptor)
        }
    } catch (error: ErrnoException) {
        throw IOException("Cannot sync ${directory.name}", error)
    }
}
