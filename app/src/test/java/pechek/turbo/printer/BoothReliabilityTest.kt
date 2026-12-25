package pechek.turbo.printer

import pechek.core.settings.StyleSettings
import org.junit.Assert.*
import org.junit.Test
import pechek.core.imageprocessing.ImageProcessor
import pechek.core.imageprocessing.PrintPreset
import pechek.core.imageprocessing.Raster
import pechek.turbo.printer.ethernet.*
import pechek.turbo.settings.*

class BoothReliabilityTest {
    private val saved = PrinterProfile.sam4sDirect().copy(peerMac = "00:13:62:0c:de:25")
    private val moved = CableEndpoint(CablePeer(ipv4("192.168.48.163")!!, saved.peerMac), 6001)
    private val preset = PrintPreset.POSTER
    private val failed = PrintJob("example", 42, JobState.ERROR, saved, preset, StyleSettings(preset.defaults),
        PhotoAspect.PORTRAIT, false, PrinterIssue.NETWORK, fortune = "Фраза", paperSeed = 17)

    @Test fun onlyConfirmedDeviceFollowsAddressChanges() {
        assertTrue(moved.peer.ip in cableTargets(emptyList()))
        val other = moved.copy(peer = moved.peer.copy(mac = "02:00:00:00:00:01"))
        val settings = BoothSettings().saveProfile(saved)
        assertEquals(settings, settings.withCableDiscovery(listOf(other)))
        val unbound = settings.saveProfile(saved.copy(peerMac = "", address = moved.address))
        assertEquals(unbound, unbound.withCableDiscovery(listOf(moved)))
        assertEquals(saved.peerMac, moved.profile(unbound.profiles).peerMac)
        val updated = settings.withCableDiscovery(listOf(moved, other))
        assertEquals(saved.copy(address = moved.address), updated.printer)
        assertEquals(settings.activeId, updated.activeId)
        assertEquals(1, updated.profiles.size)
    }

    @Test fun oldJobsAreNeverAutomaticallyReplayed() {
        for (state in JobState.entries) {
            val result = recoveredJob(failed.copy(state = state))
            assertFalse(result.state.active)
            if (state == JobState.SENDING) assertEquals(JobState.UNKNOWN, result.state)
            else if (state.active) {
                assertEquals(JobState.ERROR, result.state)
                assertEquals(PrinterIssue.INTERRUPTED, result.issue)
            } else assertEquals(state, result.state)
        }
    }

    @Test fun retryRefreshesOnlyEndpointOfSameDevice() {
        val updated = saved.copy(address = moved.address, port = 9100, copies = 3, sideMm = 1)
        val expected = failed.copy(profile = saved.copy(address = moved.address, port = 9100),
            state = JobState.WAITING, issue = null)
        assertEquals(expected, failed.forRetry(listOf(updated)))
        assertEquals(saved, failed.forRetry(listOf(updated.copy(peerMac = "02:00:00:00:00:02"))).profile)
        assertEquals(saved, failed.forRetry(listOf(updated.copy(id = "other"))).profile)
        assertEquals(PrinterIssue.INVALID_SETTINGS, (runCatching {
            failed.forRetry(listOf(updated.copy(dotWidth = 576)))
        }.exceptionOrNull() as PrinterException).issue)
    }

    @Test fun sam4sAndIndependentMarginsKeepFullHeadWidth() {
        assertEquals(80, saved.paperMm)
        assertEquals(512, saved.dotWidth)
        val legacy = saved.copy(sideMm = 3)
        assertEquals(legacy.dots(3), legacy.printSpec(PhotoAspect.SQUARE).marginRight)
        val custom = legacy.copy(rightMm = 5)
        val spec = custom.printSpec(PhotoAspect.SQUARE)
        assertEquals(24, spec.marginLeft)
        assertEquals(40, spec.marginRight)
        assertEquals(448, spec.printWidth)
        val profile = custom.copy(transport = Transport.TCP, peerMac = "", address = moved.address)
        assertEquals(profile.copy(transport = Transport.DIRECT_ETHERNET), profile.asDirectEthernet())
        val paper = calibrationTicket(custom)
        assertEquals(64, PackedRaster.from(paper).rowBytes)
        val y = custom.dots(12)
        for (x in 0 until 512) {
            assertEquals(ImageProcessor.BLACK, paper.pixels[custom.dots(2) * 512 + x])
            assertEquals(x in 24 until 472, paper.pixels[y * 512 + x] == ImageProcessor.BLACK)
        }
    }

    @Test fun columnWritesStayWithinLimitWithoutChangingCommands() {
        for (w in listOf(384, 512, 576, 1024)) for (h in listOf(1, 24, 49)) {
            val packed = PackedRaster(w, h, ByteArray(w / 8 * h) { (it * 81).toByte() })
            fun commands(limit: Int) = imageCommands(packed, PrinterCapabilities(RasterMode.COLUMN, blockBytes = limit)).toList()
            val actual = commands(1024)
            assertTrue(actual.all { it.size <= 1024 })
            assertArrayEquals(commands(16384).reduce { a, b -> a + b }, actual.reduce { a, b -> a + b })
        }
    }

    @Test fun portraitInputIsCenteredBeforeDetectionForAllFiveFormats() {
        val source = Raster(160, 160, IntArray(160 * 160) { it })
        for (aspect in PhotoAspect.entries) {
            val spec = saved.printSpec(aspect)
            val crop = spec.cropPortrait(source) {}
            assertEquals(aspect.width.toDouble() / aspect.height, crop.width.toDouble() / crop.height, 0.01)
            assertEquals((160 - crop.height) / 2 * 160 + (160 - crop.width) / 2, crop.pixels.first())
        }
    }
}
