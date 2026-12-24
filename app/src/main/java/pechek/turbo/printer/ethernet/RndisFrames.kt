package pechek.turbo.printer.ethernet

import java.io.IOException
import java.nio.ByteBuffer
import java.nio.ByteOrder

internal object Rndis {
    const val RX_SIZE = 16384
    const val CURRENT_ADDRESS = 0x01010102
    const val PERMANENT_ADDRESS = 0x01010101
    const val PACKET_FILTER = 0x0001010e

    private fun message(vararg words: Int) = ByteBuffer.allocate(words.size * 4).order(ByteOrder.LITTLE_ENDIAN)
        .apply { words.forEach { putInt(it) } }.array()

    fun init(id: Int) = message(2, 24, id, 1, 0, RX_SIZE)
    fun query(id: Int, oid: Int) = message(4, 28, id, oid, 0, 20, 0)
    fun enable(id: Int) = message(5, 32, id, PACKET_FILTER, 4, 20, 0, 9) // directed + broadcast
    fun halt(id: Int) = message(3, 12, id)
    fun keepAlive(id: Int) = message(8, 12, id)

    fun response(raw: ByteArray, size: Int, type: Int, id: Int): ByteBuffer? {
        if (size !in 16..raw.size) return null
        val view = ByteBuffer.wrap(raw).order(ByteOrder.LITTLE_ENDIAN)
        if (view.getInt(0) != (type or Int.MIN_VALUE) || view.getInt(8) != id) return null
        val length = view.getInt(4)
        if (length !in 16..size || view.getInt(12) != 0) throw IOException("RNDIS rejected command " + type)
        return view.limit(length) as ByteBuffer
    }

    fun mac(reply: ByteBuffer): ByteArray {
        if (reply.limit() < 24 || reply.getInt(16) != 6) throw IOException("RNDIS MAC length")
        val start = 8 + reply.getInt(20)
        if (start !in 24..reply.limit() - 6) throw IOException("RNDIS MAC offset")
        val result = ByteArray(6) { reply.get(start + it) }
        if (result.all { it == 0.toByte() } || result[0].toInt() and 1 != 0) throw IOException("RNDIS invalid MAC")
        return result
    }

    fun encode(frame: ByteArray, packetSize: Int, limit: Int): ByteArray {
        require(frame.size in 14..1514 && packetSize > 0)
        val size = frame.size + 44
        if (size > limit) throw IOException("RNDIS frame exceeds negotiated transfer")
        // One trailing zero terminates a full USB packet. It is outside MessageLength.
        val padding = if (size < limit && size % packetSize == 0) 1 else 0
        return ByteBuffer.allocate(size + padding).order(ByteOrder.LITTLE_ENDIAN).apply {
            putInt(1); putInt(size); putInt(36); putInt(frame.size)
            position(44); put(frame)
        }.array()
    }

    fun decode(data: ByteArray, count: Int, consume: (ByteArray, Int, Int) -> Unit) {
        if (count !in 0..data.size) throw IOException("Invalid RNDIS transfer")
        val view = ByteBuffer.wrap(data).order(ByteOrder.LITTLE_ENDIAN)
        var offset = 0
        while (offset < count) {
            if (count - offset < 44) {
                if ((offset until count).any { data[it].toInt() != 0 }) throw IOException("Short RNDIS header")
                return
            }
            val size = view.getInt(offset + 4)
            val start = 8 + view.getInt(offset + 8)
            val length = view.getInt(offset + 12)
            if (view.getInt(offset) != 1 || size !in 44..count - offset || length !in 14..1514 ||
                start !in 44..size - length) throw IOException("Invalid RNDIS packet")
            consume(data, offset + start, length)
            offset += size
        }
    }
}
