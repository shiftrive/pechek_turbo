package pechek.turbo.printer

import pechek.core.renderPrintPhoto
import pechek.core.settings.StyleSettings
import android.util.Log
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import java.io.File
import java.security.MessageDigest
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import pechek.turbo.R
import pechek.core.imageprocessing.*
import pechek.core.poster.*
import pechek.turbo.receipt.*
import pechek.turbo.settings.*
import pechek.core.storage.BitmapCodec

/** Compare on the same Android image: glyph rasterization and CPU inference depend on the device. */
@RunWith(AndroidJUnit4::class)
class StyleParityTest {
    @Test fun renderMatrix() = runBlocking {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val renderer = PrintRenderer(context)
        val file = File.createTempFile("style-test", ".jpg", context.cacheDir)
        try {
            context.resources.openRawResource(R.drawable.test_photo).use { input ->
                file.outputStream().use { input.copyTo(it) }
            }
            val source = BitmapCodec.decode(file)
            val ticket = ReceiptLayout(enabled = true, fortuneStyle = FortuneStyle(font = FortuneFont.MONTSERRAT, bold = true))
            val results = mutableListOf<String>()
            fun record(key: String, frame: Raster) {
                val bytes = PackedRaster.from(frame).bytes
                val hash = MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }
                results.add("$key ${frame.width}x${frame.height} $hash")
                Log.i("StyleParity", results.last())
            }
            for (width in listOf(384, 512)) {
                val profile = PrinterProfile.preview().copy(dotWidth = width, paperMm = if (width == 384) 58 else 80)
                val spec = profile.printSpec(PhotoAspect.PORTRAIT)
                for (preset in PrintPreset.entries) for (custom in listOf(false, true)) {
                    val style = if (!custom) StyleSettings(preset.defaults) else StyleSettings(
                        preset.defaults.copy(brightness = -.08f, contrast = 1.24f, gamma = .83f, threshold = 133f,
                            asciiScale = 2, asciiContours = 1.5f, asciiAlphabet = AsciiAlphabet.PUNCTUATION),
                        invert = true, fontDots = 21, gapDots = 9,
                        poster = PosterSettings(source = HeadlineSource.FILE, lines = PosterSettings.importLines(listOf("Апрель", "Июнь")),
                            layout = PosterLayout.RANDOM, font = PosterFont.MONTSERRAT, pitch = 4, headsOnly = true))
                    val seed = if (custom) -85 else 42
                    val key = "${preset.id}/$width/$seed"
                    record("$key/preview", renderPrintPhoto(source, spec, preset, style) {})
                    val photo = renderer.preparePhoto(null, spec, preset, style, seed)
                    record("$key/sample", photo)
                    val expected = composeTicket(context, photo, spec, profile, ticket, "Иркутск", {})
                    val actual = renderer.render(file, profile, PhotoAspect.PORTRAIT, preset, style, ticket, "Иркутск", seed)
                    record("$key/ticket", actual)
                    org.junit.Assert.assertArrayEquals(key, expected.pixels, actual.pixels)
                }
            }
            assertEquals(108, results.size)
            File(context.cacheDir, "style-parity.txt").writeText(results.joinToString("\n", postfix = "\n"))
        } finally { file.delete() }
    }
}
