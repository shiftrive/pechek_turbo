package pechek.turbo.printer

import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive

// Use only a small, explicitly reserved range within the documented 1..600 lines.
// Shtrih 1.x accepts 255-byte messages: 11 bytes of header plus at most three 64-byte rows.
internal const val FIRST_GRAPHICS_ROW = 409
internal const val BAND_ROWS = 192

private fun Int.lo() = toByte()
private fun Int.hi() = (this ushr 8).toByte()

internal suspend fun PrinterConnection.sendRegisterBands(
    info: RegisterGraphics, password: Int, profile: PrinterProfile, raster: PackedRaster, transfer: RegisterTransfer,
) {
    if (!profile.useGraphics512 || !info.supportsBands || raster.width != 512 || profile.dotWidth != 512)
        throw PrinterException(PrinterIssue.INVALID_SETTINGS, "Graphics-512 unavailable")
    val key = operatorBytes(password)
    val rows = raster.height + profile.dots(profile.feedMm)
    var used = 0
    suspend fun load(start: Int, height: Int, imageOffset: Int?) {
        for (index in 0 until height step 3) {
            currentCoroutineContext().ensureActive()
            transfer.check()
            val count = minOf(3, height - index)
            val first = start + index
            require(first >= FIRST_GRAPHICS_ROW && first + count <= 601)
            val params = ByteArray(10 + count * 64)
            key.copyInto(params)
            params[4] = 64
            params[5] = first.lo()
            params[6] = first.hi()
            params[7] = count.lo()
            params[9] = 1
            if (imageOffset != null) {
                val source = (imageOffset + index) * 64
                val length = minOf(count * 64, (raster.bytes.size - source).coerceAtLeast(0))
                for (byte in 0 until length) {
                    val pixel = raster.bytes[source + byte]
                    params[10 + byte] = if (profile.reverseBits) (Integer.reverse(pixel.toInt()) ushr 24).toByte() else pixel
                }
            }
            if (shtrih(0x4e, params).size != 3)
                throw PrinterException(PrinterIssue.UNREACHABLE, "Unexpected 4E reply")
        }
    }
    for (offset in 0 until rows step BAND_ROWS) {
        val count = minOf(BAND_ROWS, rows - offset)
        load(FIRST_GRAPHICS_ROW, count, offset)
        used = maxOf(used, count)
        transfer.check()
        checkRegister(info, password)
        transfer.check()
        val last = FIRST_GRAPHICS_ROW + count - 1
        val params = key + byteArrayOf(FIRST_GRAPHICS_ROW.lo(), FIRST_GRAPHICS_ROW.hi(),
            last.lo(), last.hi(), 1, 1, 2)
        if (shtrih(0x4d, params).size != 3)
            throw PrinterException(PrinterIssue.UNREACHABLE, "Unexpected 4D reply")
        transfer.acknowledged(count)
        checkRegister(info, password, after = true)
    }
    // Blank the used part after a complete job. No further commands on stop or loss of link.
    load(FIRST_GRAPHICS_ROW, used, null)
}
