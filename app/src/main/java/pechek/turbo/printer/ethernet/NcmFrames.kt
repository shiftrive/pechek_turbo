package pechek.turbo.printer.ethernet

import java.io.IOException
import java.nio.ByteBuffer
import java.nio.ByteOrder

private const val NTH16 = 0x484d434e
private const val NDP16 = 0x304d434e
private const val HEADER_SIZE = 12
private const val TABLE_SIZE = 16
private const val ETHERNET_HEADER = 14
private const val MAX_ETHERNET_FRAME = 1514
internal const val MIN_NTB_SIZE = 2048
internal const val MAX_USB_NTB_SIZE = 16384

internal data class NcmParameters(
    val inputSize: Int,
    val outputSize: Int,
    val outputDivisor: Int,
    val outputRemainder: Int,
    val outputAlignment: Int,
    val supportsNtb32: Boolean,
) {
    companion object {
        fun read(data: ByteArray): NcmParameters {
            if (data.size < 28) throw IOException("Incomplete CDC-NCM NTB parameters")
            val input = data.littleEndian()
            val formats = input.u16(2)
            if (input.u16(0) < 28 || formats and 1 == 0) throw IOException("CDC-NCM NTB16 unavailable")
            val outputDivisor = input.u16(20)
            val outputRemainder = input.u16(22)
            val outputAlignment = input.u16(24)
            if (outputDivisor !in 4..512 || outputDivisor and (outputDivisor - 1) != 0 ||
                outputRemainder >= outputDivisor || outputAlignment !in 4..512 ||
                outputAlignment and (outputAlignment - 1) != 0
            ) throw IOException("Invalid CDC-NCM alignment")
            fun size(offset: Int): Int {
                val value = input.getInt(offset).toLong() and 0xffffffffL
                if (value < MIN_NTB_SIZE) throw IOException("CDC-NCM NTB size is too small")
                return value.coerceAtMost(MAX_USB_NTB_SIZE.toLong()).toInt()
            }
            return NcmParameters(size(4), size(16), outputDivisor, outputRemainder, outputAlignment, formats and 2 != 0)
        }
    }
}

internal fun encodeNcmFrame(
    frame: ByteArray,
    sequence: Int,
    parameters: NcmParameters,
    packetSize: Int,
): ByteArray {
    require(frame.size in ETHERNET_HEADER..MAX_ETHERNET_FRAME && packetSize > 0)
    val table = align(HEADER_SIZE, parameters.outputAlignment, 0)
    // The CDC-NCM payload remainder is measured from the network-layer header.
    val frameOffset = align(table + TABLE_SIZE, parameters.outputDivisor, parameters.outputRemainder - ETHERNET_HEADER)
    val used = frameOffset + frame.size
    val size = if (used < parameters.outputSize && used % packetSize == 0) used + 1 else used
    if (size > parameters.outputSize) throw IOException("Ethernet frame exceeds the CDC-NCM output limit")

    return ByteArray(size).also { bytes ->
        val output = bytes.littleEndian()
        output.putInt(0, NTH16)
        output.putShort(4, HEADER_SIZE.toShort())
        output.putShort(6, sequence.toShort())
        output.putShort(8, size.toShort())
        output.putShort(10, table.toShort())
        output.putInt(table, NDP16)
        output.putShort(table + 4, TABLE_SIZE.toShort())
        output.putShort(table + 8, frameOffset.toShort())
        output.putShort(table + 10, frame.size.toShort())
        frame.copyInto(bytes, frameOffset)
    }
}

internal fun decodeNcmFrames(bytes: ByteArray, count: Int, onFrame: (ByteArray, Int, Int) -> Unit) {
    require(count in 0..bytes.size)
    val input = bytes.littleEndian()
    var block = 0
    while (block < count) {
        if (count - block < HEADER_SIZE || input.getInt(block) != NTH16 ||
            input.u16(block + 4) != HEADER_SIZE
        ) throw IOException("Invalid CDC-NCM transfer header")
        val blockSize = input.u16(block + 8)
        if (blockSize !in HEADER_SIZE..(count - block)) throw IOException("Truncated CDC-NCM transfer")

        var table = input.u16(block + 10)
        val seen = mutableSetOf<Int>()
        while (table != 0) {
            if (table !in HEADER_SIZE..(blockSize - TABLE_SIZE) || !seen.add(table)) {
                throw IOException("Invalid CDC-NCM datagram table offset")
            }
            val base = block + table
            val tableSize = input.u16(base + 4)
            if (input.getInt(base) != NDP16 || tableSize !in TABLE_SIZE..(blockSize - table) || tableSize % 4 != 0) {
                throw IOException("Invalid CDC-NCM datagram table")
            }
            var terminated = false
            for (entry in base + 8 until base + tableSize step 4) {
                val offset = input.u16(entry)
                val size = input.u16(entry + 2)
                if (offset == 0 && size == 0) {
                    terminated = true
                    break
                }
                if (offset < HEADER_SIZE || size !in ETHERNET_HEADER..MAX_ETHERNET_FRAME || offset + size > blockSize ||
                    (offset < table + tableSize && table < offset + size)
                ) throw IOException("Invalid CDC-NCM Ethernet frame")
                onFrame(bytes, block + offset, size)
            }
            if (!terminated) throw IOException("Unterminated CDC-NCM datagram table")
            table = input.u16(base + 6)
        }
        block += blockSize
    }
}

private fun align(offset: Int, divisor: Int, remainder: Int): Int =
    offset + Math.floorMod(remainder - offset, divisor)

internal fun ByteArray.littleEndian(): ByteBuffer = ByteBuffer.wrap(this).order(ByteOrder.LITTLE_ENDIAN)

internal fun ByteBuffer.u16(offset: Int): Int = getShort(offset).toInt() and 0xffff
