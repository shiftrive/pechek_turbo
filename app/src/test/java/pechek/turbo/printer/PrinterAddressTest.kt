package pechek.turbo.printer

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.net.InetAddress

class PrinterAddressTest {
    @Test fun onlyLocalDestinationsCanReceivePrintData() {
        for (local in listOf("127.0.0.1", "10.24.2.3", "192.168.1.20", "::1", "fe80::1", "fd12::4")) {
            assertTrue(local, isLocalPrinterAddress(InetAddress.getByName(local)))
        }
        for (external in listOf("8.8.8.8", "2001:4860:4860::8888", "224.0.0.251", "0.0.0.0")) {
            assertFalse(external, isLocalPrinterAddress(InetAddress.getByName(external)))
        }
    }
}
