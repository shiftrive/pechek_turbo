package pechek.turbo.printer.ethernet

import java.nio.ByteBuffer
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import pechek.turbo.settings.BoothSettings
import pechek.turbo.printer.PrinterProfile
import pechek.turbo.printer.Transport

internal fun ipv4(text: String): Int? {
    val parts = text.split('.')
    if (parts.size != 4) return null
    var value = 0
    for (part in parts) {
        val n = part.toIntOrNull() ?: return null
        if (n !in 0..255 || n.toString() != part) return null
        value = (value shl 8) or n
    }
    return value.takeIf { usablePeer(it) }
}

private fun usablePeer(ip: Int) = ip ushr 24 in 1..223 && ip ushr 24 != 127 && (ip and 255) in 1..254

internal fun dotted(ip: Int) = (3 downTo 0).joinToString(".") { ((ip ushr (8 * it)) and 255).toString() }

internal fun localAddress(peer: Int): Int {
    val host = peer and 255
    val local = when (host % 4) {
        1 -> host + 1
        2 -> host - 1
        else -> if (host < 128) host + 1 else host - 1
    }
    return (peer and -256) or local
}

internal data class CablePeer(val ip: Int, val mac: String)
internal data class CableEndpoint(val peer: CablePeer, val port: Int) {
    val address get() = dotted(peer.ip)
    fun profile(saved: List<PrinterProfile>): PrinterProfile {
        val old = saved.firstOrNull { it.transport == Transport.DIRECT_ETHERNET && it.peerMac == peer.mac }
            ?: saved.firstOrNull { it.transport == Transport.DIRECT_ETHERNET && it.peerMac.isEmpty() && it.address == address }
        val base = old ?: PrinterProfile(id = "ethernet-${peer.mac}", name = "Ethernet · ${peer.mac}",
            transport = Transport.DIRECT_ETHERNET)
        return base.copy(address = address, port = port, peerMac = peer.mac)
    }
}

internal fun cableTargets(known: List<Int>): List<Int> {
    val networks = (known + listOf("192.168.0.1", "192.168.1.1", "192.168.123.1", "10.0.0.1").mapNotNull(::ipv4))
        .map { it and -256 }.distinct().take(12)
    return (known + networks.flatMap { prefix -> (1..254).map { prefix or it } }).distinct()
}

// RFC 5227 probe, before assigning any IPv4 address to the USB link.
internal fun arpProbe(mac: ByteArray, target: Int): ByteArray = ByteBuffer.allocate(60).apply {
    put(ByteArray(6) { -1 }); put(mac); putShort(0x0806)
    putShort(1); putShort(0x0800); put(6); put(4); putShort(1)
    put(mac); putInt(0); put(ByteArray(6)); putInt(target)
}.array()

internal fun readCablePeer(frame: ByteArray, offset: Int, size: Int, ownMac: ByteArray): CablePeer? {
    if (offset < 0 || size < 42 || offset > frame.size - size) return null
    val b = ByteBuffer.wrap(frame, offset, size).slice()
    val mac = ByteArray(6) { b.get(6 + it) }
    if (mac.contentEquals(ownMac) || mac.all { it.toInt() == 0 } || mac[0].toInt() and 1 != 0) return null
    val address = when (b.getShort(12).toInt()) {
        0x0806 -> {
            if (b.getShort(14).toInt() != 1 || b.getShort(16).toInt() != 0x0800 ||
                b.get(18).toInt() != 6 || b.get(19).toInt() != 4 || b.getShort(20).toInt() !in 1..2 ||
                mac.indices.any { mac[it] != b.get(22 + it) }) return null
            b.getInt(28)
        }
        0x0800 -> {
            // Local broadcast/multicast advertisements may arrive before the first ARP.
            val headerSize = (b.get(14).toInt() and 15) * 4
            val length = b.getShort(16).toInt() and 65535
            if (b.get(0).toInt() and 1 == 0 || b.get(14).toInt() ushr 4 != 4 ||
                headerSize < 20 || length !in headerSize..(size - 14)) return null
            b.getInt(26)
        }
        else -> return null
    }
    return if (usablePeer(address)) CablePeer(address, mac.joinToString(":") { "%02x".format(it) }) else null
}

internal suspend fun discoverPeers(link: CableLink, known: List<Int>): Set<CablePeer> {
    val peers = linkedSetOf<CablePeer>()
    fun listen(ms: Int) = link.receive(ms) { data, offset, count ->
        readCablePeer(data, offset, count, link.mac)?.let { peer ->
            peers.add(peer)
            require(peers.size <= 64) { "Too many wired peers for direct cable discovery" }
        }
    }
    val targets = cableTargets(known + listOfNotNull(ipv4(SAM4S_ADDRESS)))
    repeat(2) {
        for (group in targets.chunked(8)) {
            currentCoroutineContext().ensureActive()
            for (address in group) link.send(arpProbe(link.mac, address))
            listen(12)
        }
        repeat(12) { currentCoroutineContext().ensureActive(); listen(40) }
    }
    return peers
}

internal fun BoothSettings.withCableDiscovery(found: List<CableEndpoint>): BoothSettings {
    var updated = this
    for (endpoint in found) {
        val resolved = endpoint.profile(profiles)
        if (found.size == 1 || profiles.any { it.id == resolved.id }) {
            updated = updated.saveProfile(resolved)
        }
    }
    val only = found.singleOrNull()
    val selection = if (only != null && (printer == null || printer?.transport == Transport.DIRECT_ETHERNET)) {
        only.profile(profiles).id
    } else activeId
    return updated.copy(activeId = selection)
}
