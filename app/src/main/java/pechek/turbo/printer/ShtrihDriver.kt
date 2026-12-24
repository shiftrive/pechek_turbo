package pechek.turbo.printer

import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.nio.ByteBuffer
import java.nio.ByteOrder
import pechek.turbo.printer.ethernet.RndisStage

internal data class RegisterGraphics(val stride: Int, val flags: Long,
    val bufferStride: Int = 0, val bufferLines: Int = 0,
) {
    val supportsCutter get() = has(13)
    val supportsBands get() = has(42) && stride == 64 && bufferStride == 64 && bufferLines >= 600
    val width get() = stride * 8
    fun has(bit: Int) = (flags and (1L shl bit)) != 0L
}

// Shtrih protocol 1.18, F7 subrequest 1. Read model flags, line width and graphics buffer limits.
// Discard the rest of the response, which may contain factory settings.
internal suspend fun PrinterConnection.readGraphicsInfo(): RegisterGraphics {
    val reply = shtrih(0xf7, byteArrayOf(1))
    try {
        val stride = reply.getOrNull(29)?.toInt()?.and(255)
        if (stride == null || stride !in listOf(40, 64, 72))
            throw PrinterException(PrinterIssue.UNREACHABLE, "F7 unsupported C5 width")
        val view = ByteBuffer.wrap(reply).order(ByteOrder.LITTLE_ENDIAN)
        return RegisterGraphics(stride, view.getLong(2), reply.getOrNull(30)?.toInt()?.and(255) ?: 0,
            if (reply.size >= 33) view.getShort(31).toInt() and 65535 else 0)
    } finally {
        reply.fill(0)
    }
}

internal fun operatorBytes(password: Int) = ByteArray(4) { (password ushr (8 * it)).toByte() }

internal suspend fun PrinterConnection.checkRegister(info: RegisterGraphics, password: Int, after: Boolean = false) {
    repeat(12) {
        val status = registerStatus(info, password)
        if (!after || status.submode != 5) {
            status.checkReady()
            if (after && status.printResult != null && status.printResult != 0) {
                throw PrinterException(if (status.printResult == 1) PrinterIssue.PAPER else PrinterIssue.OFFLINE,
                    "Register print status " + status.printResult)
            }
            return
        }
        delay(100)
    }
    throw PrinterException(PrinterIssue.OFFLINE, "Register busy")
}

internal suspend fun PrinterConnection.sendRegisterRaster(
    info: RegisterGraphics, password: Int, profile: PrinterProfile, raster: PackedRaster,
    transfer: RegisterTransfer = RegisterTransfer(RegisterLength.forJob(profile, raster.height)),
) {
    require(raster.width == info.width && profile.dotWidth == info.width)
    val stride = info.stride
    val start = if (info.has(37)) 7 else 6
    val params = ByteArray(start + stride)
    operatorBytes(password).copyInto(params)
    if (info.has(37)) params[6] = 2 // receipt paper only, no deferred or slip operation
    // Bound each command and recheck the register between bands. A command already in the
    // printer's buffer cannot be recalled, even when the user presses Stop.
    val limit = 16
    var band = 0
    suspend fun line(repeats: Int) {
        transfer.check()
        require(repeats in 1..limit)
        if (band + repeats > 64) {
            checkRegister(info, password, after = true)
            transfer.check()
            band = 0
        }
        params[4] = repeats.toByte()
        params[5] = (repeats ushr 8).toByte()
        val reply = shtrih(0xc5, params)
        if (reply.size != 3) throw PrinterException(PrinterIssue.UNREACHABLE, "Unexpected C5 reply")
        transfer.acknowledged(repeats)
        band += repeats
    }
    try {
        var row = 0
        while (row < raster.height) {
            currentCoroutineContext().ensureActive()
            val offset = row * stride
            var count = 1
            while (count < limit && row + count < raster.height &&
                (0 until stride).all { raster.bytes[offset + it] == raster.bytes[offset + count * stride + it] }) count++
            for (index in 0 until stride) {
                val pixel = raster.bytes[offset + index]
                val dest = if (info.has(26)) stride - index - 1 else index
                params[start + dest] = if (profile.reverseBits) (Integer.reverse(pixel.toInt()) ushr 24).toByte() else pixel
            }
            line(count)
            row += count
        }
        val feed = profile.dots(profile.feedMm)
        if (feed > 0) {
            params.fill(0, start)
            var pending = feed
            while (pending > 0) {
                val part = minOf(limit, pending)
                line(part)
                pending -= part
            }
        }
    } finally {
        params.fill(0)
    }
}

// Each copy is one complete print + optional cut.
// Never put the cut in a finally block or retry it after a lost acknowledgement.
internal suspend fun PrinterConnection.printRegisterCopies(
    info: RegisterGraphics, password: Int, profile: PrinterProfile, raster: PackedRaster,
    transfer: RegisterTransfer, beforeTransfer: suspend () -> Unit,
) {
    require(profile.transport == Transport.USB_RNDIS && raster.width == info.width && profile.dotWidth == info.width)
    if (profile.useGraphics512 && !info.supportsBands)
        throw PrinterException(PrinterIssue.INVALID_SETTINGS, "Graphics-512 not confirmed")
    repeat(profile.copies) { copy ->
        transfer.check()
        checkRegister(info, password)
        transfer.check()
        if (copy == 0) beforeTransfer()
        if (profile.useGraphics512) sendRegisterBands(info, password, profile, raster, transfer)
        else sendRegisterRaster(info, password, profile, raster, transfer)
        checkRegister(info, password, after = true)
        finishRegisterTicket(info, password, profile, transfer)
    }
}

internal class ShtrihDriver(private val factory: ConnectionFactory) : PrinterDriver {
    override val id = "shtrih"
    private var operator: Int? = null
    private val live = MutableStateFlow<RegisterTransfer?>(null)
    val transfer = live.asStateFlow()
    private val active = MutableStateFlow<PrinterProfile?>(null)
    val authorized = active.asStateFlow()
    private val graphics = MutableStateFlow<RegisterGraphics?>(null)
    val capabilities = graphics.asStateFlow()

    fun forget() {
        operator = null
        active.value = null
        graphics.value = null
    }

    private suspend fun <T> useRegister(
        profile: PrinterProfile, progress: (RndisStage) -> Unit = {},
        operation: suspend (PrinterConnection, RegisterGraphics) -> T,
    ) = factory.registerSession.exchange(profile, factory::registerAttached, { factory.openRegister(profile, progress) },
        verify = { link ->
            progress(RndisStage.IDENTIFY)
            if (link.identifyShtrih() != profile.model)
                throw PrinterException(PrinterIssue.USB_MISSING, "Register identity changed")
            progress(RndisStage.GRAPHICS)
            link.readGraphicsInfo().also {
                if (it.width != profile.dotWidth) throw PrinterException(PrinterIssue.INVALID_SETTINGS, "Register width changed")
            }
        }, operation = operation)

    suspend fun authorize(profile: PrinterProfile, value: Int, progress: (RndisStage) -> Unit) {
        require(profile.transport == Transport.USB_RNDIS && value in 0..99999999)
        forget()
        useRegister(profile, progress) { link, info ->
            progress(RndisStage.STATUS)
            link.checkRegister(info, value)
            graphics.value = info
        }
        operator = value
        active.value = profile
    }

    private fun password(profile: PrinterProfile): Int {
        val bound = active.value
        if (bound == null || !bound.sameRegister(profile)) throw PrinterException(PrinterIssue.REGISTER_LOGIN, "Register operator required")
        return operator ?: throw PrinterException(PrinterIssue.REGISTER_LOGIN, "Register operator required")
    }

    // Never reuse a password rejected by the register on a later job or probe.
    private suspend fun <T> withSession(block: suspend () -> T): T {
        try {
            return block()
        } catch (error: PrinterException) {
            if (error.issue == PrinterIssue.REGISTER_PASSWORD) forget()
            throw error
        }
    }

    suspend fun diagnose(profile: PrinterProfile, test: RegisterTest) = withSession {
        val value = password(profile)
        useRegister(profile) { link, info ->
            graphics.value = info
            link.runRegisterTest(info, value, profile, test)
        }
    }

    override suspend fun probe(profile: PrinterProfile) = withSession {
        useRegister(profile) { link, info ->
            if (active.value?.sameRegister(profile) == true) link.checkRegister(info, password(profile))
        }
    }

    override suspend fun print(profile: PrinterProfile, raster: PackedRaster, beforeTransfer: suspend () -> Unit): PrintCompletion = withSession {
        val value = password(profile)
        useRegister(profile) { link, info ->
            graphics.value = info
            val transfer = RegisterTransfer(RegisterLength.forJob(profile, raster.height))
            live.value = transfer
            try {
                link.printRegisterCopies(info, value, profile, raster, transfer, beforeTransfer)
            } finally {
                live.value = null
            }
        }
        PrintCompletion.TRANSFERRED
    }
}

internal fun PrinterProfile.sameRegister(other: PrinterProfile) =
    transport == Transport.USB_RNDIS && other.transport == transport && id == other.id &&
        address == other.address && registerIp == other.registerIp && port == other.port &&
        peerMac == other.peerMac && model == other.model
