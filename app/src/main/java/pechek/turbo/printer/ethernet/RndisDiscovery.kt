package pechek.turbo.printer.ethernet

import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import pechek.turbo.printer.PrinterException
import pechek.turbo.printer.PrinterIssue

internal const val RETAIL_IP = "192.168.137.111"
internal const val RETAIL_PORT = 7778

internal enum class RndisStage { USB, LINK, ADDRESS, TCP, IDENTIFY, GRAPHICS, STATUS, READY }

internal suspend fun findRegister(link: CableLink, preferred: Int, automatic: Boolean): CablePeer {
    val found = linkedSetOf<CablePeer>()
    fun listen(ms: Int) {
        link.receive(ms) { frame, offset, count ->
            readCablePeer(frame, offset, count, link.mac)?.let {
                if (found.size < 16 && (automatic || it.ip == preferred)) found.add(it)
            }
        }
    }
    fun result(): CablePeer? {
        if (found.size > 1) throw PrinterException(PrinterIssue.NETWORK, "Multiple RNDIS peers. Specify the register IP.")
        return found.singleOrNull()
    }
    // A dedicated USB link only. Never send probes through the phone's default network.
    repeat(2) {
        currentCoroutineContext().ensureActive()
        link.send(arpProbe(link.mac, preferred))
        repeat(5) { listen(45) }
        result()?.let { return it }
    }
    if (automatic) {
        for (prefix in listOf("192.168.137.1", "192.168.1.1", "192.168.0.1")) {
            val base = ipv4(prefix)!! and -256
            for (group in (1..254).chunked(6)) {
                currentCoroutineContext().ensureActive()
                if (link is RndisUsbLink) link.keepAlive()
                group.forEach { link.send(arpProbe(link.mac, base or it)) }
                listen(15)
                result()?.let { return it }
            }
        }
        repeat(6) { listen(40) }
    }
    return result() ?: throw PrinterException(PrinterIssue.NETWORK, "No RNDIS ARP reply")
}
