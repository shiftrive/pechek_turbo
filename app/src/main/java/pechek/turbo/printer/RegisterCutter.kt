package pechek.turbo.printer

import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive

// Shtrih 1.18: F7/01 bit 13, 29h (receipt feed in text lines), 25h (cut).
// Called only after an accepted print and a successful status check. The printer may
// suppress a cut mechanically, so an ACK is never reported as physical completion.
internal suspend fun PrinterConnection.finishRegisterTicket(
    info: RegisterGraphics, password: Int, profile: PrinterProfile, transfer: RegisterTransfer? = null,
) {
    require(profile.transport == Transport.USB_RNDIS)
    if (!info.supportsCutter || profile.registerCut == RegisterCut.OFF) return
    val lines = profile.registerCutFeedLines
    require(lines in 0..8)
    suspend fun send(code: Int, vararg args: Byte) {
        currentCoroutineContext().ensureActive()
        transfer?.check()
        val response = shtrih(code, operatorBytes(password) + args)
        if (response.size != 3)
            throw PrinterException(PrinterIssue.REGISTER_CUTTER, "Unexpected %02X reply".format(code))
        checkRegister(info, password, after = true)
    }
    if (lines > 0) send(0x29, 2, lines.toByte())
    send(0x25, if (profile.registerCut == RegisterCut.FULL) 0 else 1)
}
