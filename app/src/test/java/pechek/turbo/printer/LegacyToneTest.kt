package pechek.turbo.printer

import java.security.MessageDigest
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Test
import pechek.core.imageprocessing.PrintPreset
import pechek.core.imageprocessing.Raster
import pechek.core.receiptrenderer.PrintSpec
import pechek.core.renderPrintPhoto
import pechek.core.settings.StyleSettings

/** One digest per preset over the binary pixels produced by Turbo a80d163.
 * Newspaper and Poster compositions with real faces are tested on Android. */
class LegacyToneTest {
    private val baseline = mapOf(
        "receipt" to "5e98f42c28a509dd42d7a168fac1d8d309bd4fda768b58ac690972a44803f91b",
        "soft" to "19cebcac877b83e13f45826996340ccfcf3af6d716798c44675a59f297920d2d",
        "retro" to "ee92fd3855b04da39ff33b4a6649bed0f514f5013fee62ac920a05118e1a63e6",
        "raster" to "fa52791e9acde1f5a81ca2fe63d1d75f407ece0d2a5e6f093873089325052591",
        "coarse" to "f93132a7a0b8c46c9d0e9065037f68050c36ce6c08058f275c351d86c5a5fe29",
        "graphic" to "a86df5e49b391ce98a28cede489bb7fde89a63bd81d853ea8dc7517d3d54565d",
        "ascii" to "7c35508f1955396b4715c26becc2454ff88462879f2f460fd50d44882634e455",
        "newspaper" to "0eb16e087786f6fd590e9c4429c26deada5b02d715c2ae358948829186be678c",
        "poster" to "5433e57ab4b5c709908a5036919fa0c282b7b22b7a70249425403bae6eda7c6f",
    )

    @Test fun previewMatchesLegacyAcrossCropsAndInversion() {
        val config = checkNotNull(javaClass.getResourceAsStream("/turbo-1.13.1/config.json"))
            .bufferedReader().use { JSONObject(it.readText()) }
        val styles = config.getJSONObject("styles")
        val source = Raster(317, 263, IntArray(317 * 263) { i ->
            -0x1000000 or ((i * 7919 + i / 317 * 7049) and 0xffffff)
        })
        assertEquals(baseline.keys, PrintPreset.entries.map { it.id }.toSet())
        for (preset in PrintPreset.entries) {
            val hash = MessageDigest.getInstance("SHA-256")
            for (width in listOf(160, 384, 512, 576)) {
                for ((w, h) in listOf(1 to 1, 3 to 4, 4 to 3, 9 to 16, 16 to 9)) {
                    val spec = PrintSpec(width, w, h, 0, 0, 0, 0)
                    val custom = StyleSettings.fromJson(styles.getJSONObject(preset.id), preset)
                    for (style in listOf(StyleSettings(preset.defaults), custom.copy(invert = false), custom.copy(invert = true))) {
                        val photo = renderPrintPhoto(source, spec, preset, style) {}
                        assertEquals(width, photo.width)
                        assertEquals(spec.printHeight, photo.height)
                        val pixels = ByteArray(photo.pixels.size) { photo.pixels[it].toByte() }
                        hash.update(pixels)
                    }
                }
            }
            assertEquals(preset.id, baseline.getValue(preset.id), hash.digest().joinToString("") { "%02x".format(it) })
        }
    }
}
