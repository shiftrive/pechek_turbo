package pechek.turbo.printer

import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive

/** Standard Shtrih link. Never drain an outstanding reply or repeat a print command. */
internal suspend fun PrinterConnection.shtrih(code: Int, params: ByteArray = byteArrayOf()): ByteArray {
    require(code in listOf(0xfc, 0xf7, 0x10, 0xc5, 0x12, 0x25, 0x29, 0x4e, 0x4d) && params.size <= 254)
    val start = System.nanoTime()
    suspend fun next(): Int {
        currentCoroutineContext().ensureActive()
        if (System.nanoTime() - start > 4_000_000_000L) throw PrinterException(PrinterIssue.UNREACHABLE, "Shtrih reply timeout")
        return readStatus()
    }
    fun invalid(): Nothing = throw PrinterException(PrinterIssue.UNREACHABLE, "Invalid Shtrih response")
    write(byteArrayOf(0x05)) // ENQ
    when (next()) {
        0x15 -> Unit // NAK, ready
        0x06 -> throw PrinterException(PrinterIssue.OFFLINE, "Shtrih reply pending")
        else -> invalid()
    }
    val request = byteArrayOf(2, (params.size + 1).toByte(), code.toByte()) + params
    var lrc = 0
    for (i in 1 until request.size) lrc = lrc xor request[i].toInt()
    write(request + lrc.toByte())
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
    if (next() != checksum || data[0] != code.toByte()) invalid()
    write(byteArrayOf(6))
    val error = data[1].toInt() and 255
    if (error != 0) throw PrinterException(when (error) {
        0x71 -> PrinterIssue.REGISTER_CUTTER
        0x6b -> PrinterIssue.PAPER
        0x4f -> PrinterIssue.REGISTER_PASSWORD
        else -> PrinterIssue.UNREACHABLE
    }, "Shtrih %02X returned %02X".format(code, error))
    return data
}

internal suspend fun PrinterConnection.identifyShtrih(): String {
    val data = shtrih(0xfc)
    val size = data.size
    if (size < 8) throw PrinterException(PrinterIssue.UNREACHABLE, "Short FC reply")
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
