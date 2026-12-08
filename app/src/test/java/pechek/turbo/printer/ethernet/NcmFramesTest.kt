package pechek.turbo.printer.ethernet

import java.io.IOException
import org.junit.Assert.*
import org.junit.Test

class NcmFramesTest {
    private val parameters = NcmParameters(16384, 16384, 4, 0, 4, false)

    @Test
    fun ethernetPayloadSurvivesUsbFraming() {
        val frame = ByteArray(1500) { it.toByte() }
        val block = encodeNcmFrame(frame, 42, parameters, 512)
        val header = block.littleEndian()
        val table = header.u16(10)
        assertEquals(42, header.u16(6))
        assertEquals(block.size, header.u16(8))
        assertEquals(0, table % parameters.outputAlignment)
        assertEquals(0, (header.u16(table + 8) + 14) % parameters.outputDivisor)
        assertArrayEquals(frame, decode(block).single())
    }

    @Test
    fun transfersOnUsbPacketBoundaryUseAnExtraByte() {
        val frame = ByteArray(482)
        val block = encodeNcmFrame(frame, 0, parameters, 512)
        assertEquals(513, block.size)
        assertEquals(513, block.littleEndian().u16(8))
        assertArrayEquals(frame, decode(block).single())
    }

    @Test
    fun aggregatedTransfersDecodeBothBlocks() {
        val first = ByteArray(60) { 0x11 }
        val second = ByteArray(1456) { 0x22 }
        val block = encodeNcmFrame(first, 0, parameters, 512) + encodeNcmFrame(second, 1, parameters, 512)
        val frames = decode(block)
        assertEquals(2, frames.size)
        assertArrayEquals(first, frames[0])
        assertArrayEquals(second, frames[1])
    }

    @Test
    fun malformedDatagramOffsetsAreRejected() {
        val block = encodeNcmFrame(ByteArray(64), 1, parameters, 512)
        block.littleEndian().apply {
            putShort(u16(10) + 8, 0x7fff)
        }
        assertThrows(IOException::class.java) { decode(block) }
    }

    @Test
    fun loopsInDatagramTableAreRejected() {
        val block = encodeNcmFrame(ByteArray(64), 1, parameters, 512)
        block.littleEndian().apply {
            val table = u16(10)
            putShort(table + 6, table.toShort())
        }
        assertThrows(IOException::class.java) { decode(block) }
    }

    @Test
    fun controllerCapabilitiesAreReadFromTheSelectedUsbConfiguration() {
        val bytes = byteArrayOf(
            9, 2, 0, 0, 1, 1, 0, 0, 0,
            9, 4, 4, 0, 0, 2, 13, 0, 0,
            5, 0x24, 6, 4, 5,
            4, 0x24, 0x0f, 9,
            6, 0x24, 0x1a, 0, 1, 0x11,
            9, 2, 0, 0, 1, 2, 0, 0, 0,
            9, 4, 4, 0, 0, 2, 13, 0, 0,
            5, 0x24, 6, 4, 8,
            4, 0x24, 0x0f, 10,
            6, 0x24, 0x1a, 0, 1, 0x10,
        )
        assertEquals(CdcEthernetDescriptors(8, 10, 0x10), findCdcEthernetDescriptors(bytes, 2, 4, ncm = true))
        assertNull(findCdcEthernetDescriptors(bytes, 2, 3, ncm = true))
        assertEquals(CdcEthernetDescriptors(8, 10, null), findCdcEthernetDescriptors(bytes, 2, 4, ncm = false))
    }

    private fun decode(block: ByteArray): List<ByteArray> = buildList {
        decodeNcmFrames(block, block.size) { bytes, offset, length ->
            add(bytes.copyOfRange(offset, offset + length))
        }
    }
}
