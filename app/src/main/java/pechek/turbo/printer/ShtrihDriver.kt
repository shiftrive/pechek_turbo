package pechek.turbo.printer

import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.nio.ByteBuffer
import java.nio.ByteOrder
import pechek.turbo.printer.ethernet.RndisStage

internal data class RegisterGraphics(val stride: Int, val flags: Long) {
    val width get() = stride * 8
    fun has(bit: Int) = (flags and (1L shl bit)) != 0L
}

// Shtrih protocol 1.18, F7 subrequest 1. Only read the model flags and the C5 line size.
// Discard the rest of the response, which may contain factory settings.
internal suspend fun PrinterConnection.readGraphicsInfo(): RegisterGraphics {
    val reply = shtrih(0xf7, byteArrayOf(1))
    try {
        val stride = reply.getOrNull(29)?.toInt()?.and(255)
        if (stride == null || stride !in listOf(40, 64, 72))
            throw PrinterException(PrinterIssue.UNREACHABLE, "F7 unsupported C5 width")
        return RegisterGraphics(stride, ByteBuffer.wrap(reply).order(ByteOrder.LITTLE_ENDIAN).getLong(2))
    } finally {
        reply.fill(0)
    }
}

private fun operatorBytes(password: Int) = ByteArray(4) { (password ushr (8 * it)).toByte() }

internal suspend fun PrinterConnection.checkRegister(info: RegisterGraphics, password: Int, after: Boolean = false) {
    repeat(12) {
        val status = shtrih(0x10, operatorBytes(password))
        if (status.size !in 16..17) throw PrinterException(PrinterIssue.UNREACHABLE, "Short 10 reply")
        val sensors = ByteBuffer.wrap(status).order(ByteOrder.LITTLE_ENDIAN).getShort(3).toInt()
        val mode = status[5].toInt() and 15
        val sub = status[6].toInt() and 255
        if (info.has(4) && sensors and 1024 != 0) throw PrinterException(PrinterIssue.COVER)
        if (sub in 1..3 || info.has(3) && sensors and 128 == 0) throw PrinterException(PrinterIssue.PAPER)
        if (mode !in listOf(2, 4)) throw PrinterException(PrinterIssue.OFFLINE, "Register mode " + mode)
        if (sub == 0) {
            if (after && info.has(34) && status.size == 17 && status[16].toInt() != 0) {
                throw PrinterException(if (status[16].toInt() == 1) PrinterIssue.PAPER else PrinterIssue.OFFLINE,
                    "Register print status " + status[16])
            }
            return
        }
        if (!after || sub != 5) throw PrinterException(PrinterIssue.OFFLINE, "Register submode " + sub)
        delay(100)
    }
    throw PrinterException(PrinterIssue.OFFLINE, "Register busy")
}

internal suspend fun PrinterConnection.sendRegisterRaster(
    info: RegisterGraphics, password: Int, profile: PrinterProfile, raster: PackedRaster,
) {
    require(raster.width == info.width && profile.dotWidth == info.width)
    val stride = info.stride
    val start = if (info.has(37)) 7 else 6
    val params = ByteArray(start + stride)
    operatorBytes(password).copyInto(params)
    if (info.has(37)) params[6] = 2 // receipt paper only, no deferred or slip operation
    suspend fun line(repeats: Int) {
        params[4] = repeats.toByte()
        params[5] = (repeats ushr 8).toByte()
        val reply = shtrih(0xc5, params)
        if (reply.size != 3) throw PrinterException(PrinterIssue.UNREACHABLE, "Unexpected C5 reply")
    }
    try {
        var row = 0
        while (row < raster.height) {
            currentCoroutineContext().ensureActive()
            val offset = row * stride
            var count = 1
            while (count < 1200 && row + count < raster.height &&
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
            line(feed)
        }
    } finally {
        params.fill(0)
    }
}

internal class ShtrihDriver(private val factory: ConnectionFactory) : PrinterDriver {
    override val id = "shtrih"
    private var operator: Int? = null
    private val active = MutableStateFlow<PrinterProfile?>(null)
    val authorized = active.asStateFlow()

    fun forget() {
        operator = null
        active.value = null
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

    override suspend fun probe(profile: PrinterProfile) = withSession {
        useRegister(profile) { link, info ->
            if (active.value?.sameRegister(profile) == true) link.checkRegister(info, password(profile))
        }
    }

    override suspend fun print(profile: PrinterProfile, raster: PackedRaster, beforeTransfer: suspend () -> Unit): PrintCompletion = withSession {
        val value = password(profile)
        useRegister(profile) { link, info ->
            require(raster.width == info.width)
            repeat(profile.copies) { copy ->
                link.checkRegister(info, value)
                if (copy == 0) beforeTransfer()
                link.sendRegisterRaster(info, value, profile, raster)
                link.checkRegister(info, value, after = true)
            }
        }
        PrintCompletion.TRANSFERRED
    }
}

internal fun PrinterProfile.sameRegister(other: PrinterProfile) =
    transport == Transport.USB_RNDIS && other.transport == transport && id == other.id &&
        address == other.address && registerIp == other.registerIp && port == other.port &&
        peerMac == other.peerMac && model == other.model
