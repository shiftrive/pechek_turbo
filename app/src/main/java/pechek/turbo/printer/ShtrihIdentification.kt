package pechek.turbo.printer

import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive

/** Standard Shtrih link, command FC (device type) only. Never drain an outstanding reply. */
internal suspend fun PrinterConnection.identifyShtrih(): String {
    val start = System.nanoTime()
    suspend fun next(): Int {
        currentCoroutineContext().ensureActive()
        if (System.nanoTime() - start > 4_000_000_000L) throw PrinterException(PrinterIssue.UNREACHABLE, "FC timeout")
        return readStatus()
    }
    fun invalid(): Nothing = throw PrinterException(PrinterIssue.UNREACHABLE, "Invalid Shtrih identification response")
    write(byteArrayOf(0x05)) // ENQ
    when (next()) {
        0x15 -> Unit // NAK, ready
        0x06 -> throw PrinterException(PrinterIssue.OFFLINE, "Shtrih reply pending")
        else -> invalid()
    }
    write(byteArrayOf(2, 1, 0xfc.toByte(), 0xfd.toByte()))
    if (next() != 6 || next() != 2) invalid()
    val size = next()
    if (size !in 2..255) invalid()
    var checksum = size
    val data = ByteArray(size)
    for (index in data.indices) {
        val value = next()
        checksum = checksum xor value
        data[index] = value.toByte()
    }
    if (next() != checksum || data[0] != 0xfc.toByte()) invalid()
    write(byteArrayOf(6))
    if (size < 8 || data[1].toInt() != 0) invalid()
    val name = String(data, 8, size - 8, charset("windows-1251")).filterNot { it.isISOControl() }.trim().take(72)
    return name.ifBlank { "№" + (data[6].toInt() and 255) } +
        " · v" + (data[4].toInt() and 255) + "." + (data[5].toInt() and 255)
}

/** A single USB transfer can contain both the link ACK and the entire framed reply. */
internal class SerialInput(private val read: (ByteArray) -> Int) {
    private val buffer = ByteArray(1024)
    private var index = 0
    private var count = 0

    fun next(): Int {
        if (index >= count) {
            index = 0
            count = read(buffer)
            if (count <= 0) throw PrinterException(PrinterIssue.UNREACHABLE, "USB serial timeout")
        }
        return buffer[index++].toInt() and 255
    }
}
