package pechek.turbo.printer.ethernet

import java.nio.ByteBuffer
import org.junit.Assert.*
import org.junit.Test
import kotlinx.coroutines.runBlocking
import pechek.turbo.settings.BoothSettings
import pechek.turbo.printer.PrinterProfile

class CableDiscoveryTest {
    private val adapter = byteArrayOf(2, 1, 2, 3, 4, 5)
    private val device = byteArrayOf(2, 6, 7, 8, 9, 10)
    private val ip = requireNotNull(ipv4("192.168.22.145"))

    @Test fun passiveAnnouncementsAreParsedFromTheUsbFrameSlice() {
        val arp = arpProbe(device, ip)
        ByteBuffer.wrap(arp).putInt(28, ip)
        val transfer = ByteArray(9) + arp
        assertEquals(CablePeer(ip, "02:06:07:08:09:0a"), readCablePeer(transfer, 9, arp.size, adapter))
        assertNull(readCablePeer(transfer, 9, 38, adapter))
        assertNull(readCablePeer(transfer, 9, arp.size, device))
        assertNull(readCablePeer(arpProbe(device, ip), 0, 60, adapter))
    }

    @Test fun addressChangesKeepPhysicalIdentityAndPrintSettings() {
        val first = CableEndpoint(CablePeer(ip, "02:06:07:08:09:0a"), 9100)
        val stored = first.profile(emptyList()).copy(copies = 2)
        val moved = first.copy(peer = first.peer.copy(ip = ip + 1), port = 6001).profile(listOf(stored))
        moved.validate()
        assertEquals(stored.id, moved.id)
        assertEquals("192.168.22.146", moved.address)
        assertEquals(2, moved.copies)
        val saved = PrinterProfile.sam4sDirect()
        assertEquals(saved.id, first.copy(peer = first.peer.copy(ip = ipv4(saved.address)!!)).profile(listOf(saved)).id)
    }

    @Test fun findsQuietPrinterAndUnsolicitedPeerAcrossSubnets() = runBlocking {
        val quiet = ipv4("192.168.1.79")!!
        val secondMac = device.clone().also { it[5] = 11 }
        val link = object : CableLink {
            override val mac = adapter
            val pending = ArrayDeque<ByteArray>()
            init {
                val beacon = ByteBuffer.allocate(60)
                beacon.put(ByteArray(6) { -1 }).put(secondMac).putShort(0x0800)
                beacon.put(14, 0x45).putShort(16, 46).putInt(26, ip).putInt(30, -1)
                pending.add(beacon.array())
            }
            override fun send(frame: ByteArray) {
                val bytes = ByteBuffer.wrap(frame)
                assertEquals(0x0806, bytes.getShort(12).toInt())
                assertEquals(0, bytes.getInt(28))
                if (bytes.getInt(38) == quiet) {
                    val reply = arpProbe(device, 0)
                    ByteBuffer.wrap(reply).putInt(28, quiet).putShort(20, 2)
                    pending.add(reply)
                }
            }
            override fun receive(timeout: Int, onFrame: (ByteArray, Int, Int) -> Unit) {
                pending.removeFirstOrNull()?.let { onFrame(it, 0, it.size) }
            }
        }
        val peers = discoverPeers(link, emptyList())
        assertEquals(setOf(ip, quiet), peers.map { it.ip }.toSet())
        val endpoints = peers.map { CableEndpoint(it, 9100) }
        assertNull(BoothSettings().withCableDiscovery(endpoints).activeId)
        val one = BoothSettings().withCableDiscovery(endpoints.take(1))
        assertNull(one.printer)
        assertTrue(one.profiles.isEmpty())
        val tcp = PrinterProfile(name = "Other", address = "192.168.1.10")
        assertEquals(tcp.id, BoothSettings().saveProfile(tcp).withCableDiscovery(endpoints.take(1)).activeId)
    }

    @Test fun commonAndRememberedSubnetsIncludeQuietDevices() {
        val targets = cableTargets(listOf(ip))
        assertTrue(ip + 50 in targets)
        assertTrue(ipv4("192.168.123.201") in targets)
        assertEquals(targets.distinct(), targets)
        assertEquals("192.168.22.146", dotted(localAddress(ip)))
        assertNull(ipv4("192.168.1.255"))
    }
}
