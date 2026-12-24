package pechek.turbo.printer

import java.io.IOException
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test

class RegisterSessionTest {
    private val profile = PrinterProfile(
        name = "РИТЕЙЛ-01ФМ", model = "РИТЕЙЛ-01ФМ · v1.14", driver = "shtrih",
        transport = Transport.USB_RNDIS, address = "18d1:4ee4/TEST01", registerIp = "192.168.137.111",
        port = 7778, peerMac = "02:03:04:05:06:07", paperMm = 80, dotWidth = 512
    )
    private val graphics = RegisterGraphics(64, 0)

    private class Link : PrinterConnection {
        var closed = false
        override fun close() { closed = true }
        override suspend fun write(bytes: ByteArray) = error("No commands expected")
        override suspend fun readStatus(): Int = error("No reads expected")
    }

    @Test fun discoveredLinkSurvivesSaveAuthorizationAndPrint() = runBlocking {
        val session = RegisterSession()
        val original = Link()
        session.adopt(profile, 1002, original)
        val saved = profile.copy(id = "saved")
        repeat(2) {
            session.exchange(saved, { it == 1002 }, { error("Must not reopen USB") }, { graphics }) { link, info ->
                assertSame(original, link)
                assertEquals(512, info.width)
            }
            session.idle({ true }) { assertSame(original, it) }
            assertFalse(original.closed)
        }
        session.idle({ false }) { fail("Detached device") }
        assertTrue(original.closed)
        assertFalse(session.connected)
    }

    @Test fun onlyReadOnlyPreflightIsRetried() = runBlocking {
        val session = RegisterSession()
        val stale = Link()
        val fresh = Link()
        session.adopt(profile, 1002, stale)
        var opens = 0
        var operations = 0
        val failure = runCatching {
            session.exchange(profile, { true }, {
                opens++
                1002 to fresh
            }, {
                if (it == stale) throw PrinterException(PrinterIssue.CONNECTION)
                graphics
            }) { link, _ ->
                assertSame(fresh, link)
                operations++
                throw IOException("Lost status or print reply")
            }
        }.exceptionOrNull()
        assertTrue(failure is IOException)
        assertTrue(fresh.closed && stale.closed)
        assertEquals(1, opens)
        assertEquals(1, operations)
    }

    @Test fun mismatchedDevicesAndRejectedCredentialsAreNeverRetried() = runBlocking {
        val session = RegisterSession()
        val old = Link()
        session.adopt(profile, 1002, old)
        var checks = 0
        val other = profile.copy(address = "18d1:4ee4/OTHER")
        val rejected = runCatching {
            session.exchange(other, { true }, { 1004 to Link() }, { graphics }) { link, _ ->
                assertNotSame(old, link)
                checks++
                throw PrinterException(PrinterIssue.REGISTER_PASSWORD)
            }
        }.exceptionOrNull()
        assertEquals(PrinterIssue.REGISTER_PASSWORD, (rejected as PrinterException).issue)
        assertTrue(old.closed)
        assertEquals(1, checks)
        session.drop()
    }
}
