package pechek.turbo.printer.ethernet;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import org.junit.Test;

public class NativeDirectTcpTest {
    private static final byte[] LOCAL_MAC = {2, 1, 2, 3, 4, 5};
    private static final byte[] PRINTER_MAC = {2, 6, 7, 8, 9, 10};
    private static final int LOCAL_IP = 0x0a050407;
    private static final int PRINTER_IP = 0x0a050406;
    private static final int PRINTER_PORT = 9100;
    private static final int PRINTER_SEQUENCE = 100_000;
    private static final int TCP_FLAGS_OFFSET = 47;

    @Test
    public void printerAcknowledgesTheTestLineOverDirectEthernet() {
        NativeDirectTcp tcp = NativeDirectTcp.INSTANCE;
        for (int attempt = 0; attempt < 2; attempt++) {
            try {
                connect(tcp, 0x76543210 + attempt);
                byte[] line = "Ethernet print test\n".getBytes(StandardCharsets.US_ASCII);
                assertEquals(line.length, tcp.queue(line, 0, line.length));
                assertEquals(0, tcp.flush());
                byte[] frame = nextTcpFrame(tcp, 0x18);
                int ipHeaderLength = (frame[14] & 15) * 4;
                int tcpOffset = 14 + ipHeaderLength;
                int tcpHeaderLength = ((frame[tcpOffset + 12] & 0xff) >>> 4) * 4;
                int packetEnd = 14 + unsignedShort(frame, 16);
                assertArrayEquals(line, Arrays.copyOfRange(frame, tcpOffset + tcpHeaderLength, packetEnd));
                assertEquals(line.length, tcp.pending());

                int localPort = unsignedShort(frame, tcpOffset);
                int nextLocalSequence = ByteBuffer.wrap(frame).getInt(tcpOffset + 4) + line.length;
                receive(tcp, packet(localPort, PRINTER_SEQUENCE + 1, nextLocalSequence, 0x18, new byte[]{0x12}));
                assertEquals(0, tcp.pending());
                assertEquals(0x12, tcp.readByte());

                tcp.finish();
                nextTcpFrame(tcp, 0x11);
            } finally {
                tcp.stop();
            }
        }
    }

    private static void connect(NativeDirectTcp tcp, int seed) {
        assertTrue(tcp.start(LOCAL_MAC, seed, LOCAL_IP, PRINTER_IP, PRINTER_PORT));
        byte[] buffer = new byte[1514];
        boolean asksForPrinter = false;
        int length;
        while ((length = tcp.nextFrame(buffer)) > 0) {
            if (length >= 42 && unsignedShort(buffer, 12) == 0x0806 &&
                unsignedShort(buffer, 20) == 1 && ByteBuffer.wrap(buffer).getInt(38) == PRINTER_IP) {
                asksForPrinter = true;
            }
        }
        assertTrue(asksForPrinter);

        ByteBuffer arp = ByteBuffer.allocate(42);
        arp.put(LOCAL_MAC).put(PRINTER_MAC).putShort((short) 0x0806);
        arp.putShort((short) 1).putShort((short) 0x0800).put((byte) 6).put((byte) 4).putShort((short) 2);
        arp.put(PRINTER_MAC).putInt(PRINTER_IP).put(LOCAL_MAC).putInt(LOCAL_IP);
        receive(tcp, arp.array());

        byte[] syn = nextTcpFrame(tcp, 0x02);
        assertEquals(PRINTER_PORT, unsignedShort(syn, 36));
        assertEquals(LOCAL_IP, ByteBuffer.wrap(syn).getInt(26));
        assertEquals(PRINTER_IP, ByteBuffer.wrap(syn).getInt(30));
        int localPort = unsignedShort(syn, 34);
        int sequence = ByteBuffer.wrap(syn).getInt(38);
        receive(tcp, packet(localPort, PRINTER_SEQUENCE, sequence + 1, 0x12, new byte[0]));
        assertEquals(1, tcp.state());
    }

    private static void receive(NativeDirectTcp tcp, byte[] frame) {
        assertEquals(0, tcp.receiveFrame(frame, 0, frame.length));
    }

    private static byte[] nextTcpFrame(NativeDirectTcp tcp, int flags) {
        byte[] frame = new byte[1514];
        int length;
        while ((length = tcp.nextFrame(frame)) > 0) {
            if (length > TCP_FLAGS_OFFSET && unsignedShort(frame, 12) == 0x0800 &&
                frame[23] == 6 && (frame[TCP_FLAGS_OFFSET] & flags) == flags) {
                return Arrays.copyOf(frame, length);
            }
        }
        throw new AssertionError("Expected TCP flags 0x" + Integer.toHexString(flags));
    }

    private static byte[] packet(int localPort, int sequence, int acknowledgement, int flags, byte[] payload) {
        int tcpLength = 20 + payload.length;
        ByteBuffer frame = ByteBuffer.allocate(14 + 20 + tcpLength);
        frame.put(LOCAL_MAC).put(PRINTER_MAC).putShort((short) 0x0800);
        frame.put((byte) 0x45).put((byte) 0).putShort((short) (20 + tcpLength));
        frame.putShort((short) 1).putShort((short) 0x4000).put((byte) 64).put((byte) 6);
        frame.putShort((short) 0).putInt(PRINTER_IP).putInt(LOCAL_IP);
        frame.putShort((short) PRINTER_PORT).putShort((short) localPort);
        frame.putInt(sequence).putInt(acknowledgement).put((byte) 0x50).put((byte) flags);
        frame.putShort((short) 4096).putShort((short) 0).putShort((short) 0).put(payload);
        frame.putShort(24, checksum(frame.array(), 14, 20));
        ByteBuffer pseudoHeader = ByteBuffer.allocate(12 + tcpLength);
        pseudoHeader.putInt(PRINTER_IP).putInt(LOCAL_IP).put((byte) 0).put((byte) 6)
            .putShort((short) tcpLength).put(frame.array(), 34, tcpLength);
        frame.putShort(50, checksum(pseudoHeader.array(), 0, pseudoHeader.capacity()));
        return frame.array();
    }

    private static short checksum(byte[] bytes, int first, int size) {
        int sum = 0;
        int end = first + size;
        for (int i = first; i < end; i += 2) {
            sum += (bytes[i] & 0xff) << 8;
            if (i + 1 < end) sum += bytes[i + 1] & 0xff;
        }
        while ((sum >>> 16) != 0) sum = (sum & 0xffff) + (sum >>> 16);
        return (short) ~sum;
    }

    private static int unsignedShort(byte[] bytes, int offset) {
        return ByteBuffer.wrap(bytes).getShort(offset) & 0xffff;
    }
}
