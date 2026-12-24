package pechek.turbo.printer

import java.io.IOException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive

// All access, including idle TCP maintenance, runs under PrinterManager.channel.
internal class RegisterSession {
    private var link: PrinterConnection? = null
    private var bound: PrinterProfile? = null
    private var attachment = -1
    private var lastUse = 0L
    val connected get() = link != null

    fun drop() {
        val previous = link
        link = null
        bound = null
        attachment = -1
        previous?.close()
    }

    fun adopt(profile: PrinterProfile, deviceId: Int, connection: PrinterConnection) {
        check(link == null)
        bound = profile
        attachment = deviceId
        link = connection
        lastUse = System.nanoTime()
    }

    fun sameEndpoint(profile: PrinterProfile) = bound?.let {
        it.transport == Transport.USB_RNDIS && profile.transport == it.transport &&
            it.address == profile.address && it.peerMac == profile.peerMac && it.registerIp == profile.registerIp &&
            it.port == profile.port && it.model == profile.model
    } == true

    suspend fun idle(attached: (Int) -> Boolean, pump: suspend (PrinterConnection) -> Unit) {
        val current = link ?: return
        try {
            if (System.nanoTime() - lastUse > 120_000_000_000L || !attached(attachment)) drop()
            else pump(current)
        } catch (e: Exception) {
            drop()
            currentCoroutineContext().ensureActive()
        }
    }

    suspend fun <T> exchange(
        profile: PrinterProfile, attached: (Int) -> Boolean,
        open: suspend () -> Pair<Int, PrinterConnection>,
        verify: suspend (PrinterConnection) -> RegisterGraphics,
        operation: suspend (PrinterConnection, RegisterGraphics) -> T,
    ): T {
        if (link != null && (!sameEndpoint(profile) || !attached(attachment))) drop()
        // Only link setup and password-free FC/F7 are safe to repeat. Once control reaches
        // operation, never retry a status request with credentials or a C5 print command.
        var retry = true
        while (true) {
            val verified = try {
                if (link == null) {
                    val (deviceId, connection) = open()
                    adopt(profile, deviceId, connection)
                }
                val current = checkNotNull(link)
                current to verify(current)
            } catch (error: Throwable) {
                drop()
                val recoverable = error is IOException && (error !is PrinterException ||
                    error.issue == PrinterIssue.CONNECTION || error.issue == PrinterIssue.NETWORK)
                if (!retry || !recoverable) throw error
                retry = false
                delay(400)
                continue
            }
            try {
                return operation(verified.first, verified.second)
            } catch (error: Throwable) {
                // A complete error reply leaves the link usable, including a password rejection.
                if (error !is PrinterException || error.issue !in setOf(PrinterIssue.REGISTER_PASSWORD,
                        PrinterIssue.PAPER, PrinterIssue.COVER)) drop()
                throw error
            } finally {
                lastUse = System.nanoTime()
            }
        }
    }
}
