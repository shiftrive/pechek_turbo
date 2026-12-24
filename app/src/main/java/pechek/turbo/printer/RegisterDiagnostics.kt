package pechek.turbo.printer

import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow

internal data class RegisterStatus(
    val mode: Int, val submode: Int, val paper: Boolean?, val coverOpen: Boolean?, val printResult: Int?,
) {
    fun checkReady() {
        if (coverOpen == true) throw PrinterException(PrinterIssue.COVER)
        if (submode in 1..3 || paper == false) throw PrinterException(PrinterIssue.PAPER)
        if (mode != 2 && mode != 4) throw PrinterException(PrinterIssue.OFFLINE, "Register mode " + mode)
        if (submode != 0) throw PrinterException(PrinterIssue.OFFLINE, "Register submode " + submode)
    }
}

internal suspend fun PrinterConnection.registerStatus(info: RegisterGraphics, password: Int): RegisterStatus {
    val reply = shtrih(0x10, operatorBytes(password))
    if (reply.size !in 16..17) throw PrinterException(PrinterIssue.UNREACHABLE, "Short 10 reply")
    val sensors = (reply[3].toInt() and 255) or (reply[4].toInt() shl 8)
    return RegisterStatus(
        mode = reply[5].toInt() and 15, submode = reply[6].toInt() and 255,
        paper = if (info.has(3)) sensors and 128 != 0 else null,
        coverOpen = if (info.has(4)) sensors and 1024 != 0 else null,
        printResult = if (info.has(34)) reply.getOrNull(16)?.toInt()?.and(255) else null,
    )
}

// Only the text body. The caller handles feed and cutting once per test.
internal suspend fun PrinterConnection.registerTextTest(info: RegisterGraphics, password: Int) {
    registerStatus(info, password).checkReady()
    val text = "TEST 0123456789".padEnd(20).toByteArray(Charsets.US_ASCII)
    val response = shtrih(0x12, operatorBytes(password) + byteArrayOf(2) + text)
    if (response.size != 3) throw PrinterException(PrinterIssue.UNREACHABLE, "Unexpected 12 reply")
    checkRegister(info, password, after = true)
}

internal data class RegisterLength(val rows: Int, val dpi: Int, val feedDots: Int, val copies: Int) {
    val mmPerCopy get() = (rows + feedDots) * 25.4 / dpi
    val totalRows get() = (rows + feedDots) * copies

    companion object {
        fun forJob(profile: PrinterProfile, rows: Int) = RegisterLength(
            rows, profile.dpi, profile.dots(profile.feedMm), profile.copies)
    }
}

// One handle per transfer. A late tap on Stop must never affect the next customer.
internal class RegisterTransfer(val length: RegisterLength) {
    private val stopped = AtomicBoolean(false)
    private val mutableRows = MutableStateFlow(0)
    val rows = mutableRows.asStateFlow()
    fun stop() { stopped.set(true) }
    fun check() {
        if (stopped.get()) throw PrinterException(PrinterIssue.INTERRUPTED, "Stopped by user")
    }
    fun acknowledged(count: Int) {
        mutableRows.value += count
        check()
    }
}

internal enum class RegisterTest { STATUS, TEXT, STEPS }

// Three C5 commands, 8 rows each. The 3 bars must touch, regardless of bit order.
internal suspend fun PrinterConnection.registerSteps(info: RegisterGraphics, password: Int, profile: PrinterProfile) {
    require(!profile.useGraphics512)
    registerStatus(info, password).checkReady()
    val pixels = ByteArray(info.stride * 24)
    for (row in 0 until 24) {
        val start = row * info.stride + info.stride / 2 - 6
        pixels.fill(-1, start, start + 4 * (1 + row / 8))
    }
    sendRegisterRaster(info, password, profile.copy(feedMm = 0, copies = 1, registerCut = RegisterCut.OFF), PackedRaster(info.width, 24, pixels))
    checkRegister(info, password, after = true)
}

internal suspend fun PrinterConnection.runRegisterTest(
    info: RegisterGraphics, password: Int, profile: PrinterProfile, test: RegisterTest,
): RegisterStatus {
    when (test) {
        RegisterTest.STATUS -> return registerStatus(info, password)
        RegisterTest.TEXT -> registerTextTest(info, password)
        RegisterTest.STEPS -> registerSteps(info, password, profile)
    }
    finishRegisterTicket(info, password, profile)
    return registerStatus(info, password)
}
