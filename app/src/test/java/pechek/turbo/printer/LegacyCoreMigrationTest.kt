package pechek.turbo.printer

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import pechek.core.imageprocessing.PrintPreset
import pechek.core.poster.PosterSettings
import pechek.turbo.settings.BoothSettings
import pechek.turbo.settings.PhotoAspect

// Synthetic owner settings and an interrupted booth session serialized with
// BoothSettings.encode / PrintJob.encode from 1.13.1 (a80d163). Never regenerate
// these fixtures with the new serializer: that would mask schema regressions.
class LegacyCoreMigrationTest {
    private fun fixture(name: String) =
        checkNotNull(javaClass.getResourceAsStream("/turbo-1.13.1/$name.json"))
            .bufferedReader().use { it.readText() }

    // Object key order is irrelevant. Arrays (especially titles) must retain order.
    private fun tree(value: Any): Any = when (value) {
        is JSONObject -> value.keys().asSequence().associateWith { tree(value.get(it)) }
        is JSONArray -> List(value.length()) { tree(value.get(it)) }
        else -> value
    }

    @Test fun configRoundTripsAllIdsAndFifteenSlotsWithoutLosingOwnerSettings() {
        val raw = fixture("config")
        val settings = BoothSettings.decode(raw)
        val ids = setOf("receipt", "soft", "retro", "raster", "coarse", "graphic", "ascii", "newspaper", "poster")
        assertEquals(ids, settings.styles.keys.map { it.id }.toSet())
        assertEquals((1..15).toSet(), settings.slots.keys)
        assertEquals(9, settings.activeSlot)
        assertEquals(PrintPreset.POSTER, settings.preset)
        assertEquals(PhotoAspect.WIDE, settings.camera.aspect)
        assertTrue(settings.camera.printPreview)
        val register = checkNotNull(settings.printer)
        assertTrue(register.useGraphics512 && register.reverseBits)
        assertEquals(RegisterCut.PARTIAL, register.registerCut)
        assertEquals(4, register.registerCutFeedLines)
        assertEquals(tree(JSONObject(raw)), tree(JSONObject(settings.encode())))
    }

    @Test fun editingOneVariantLeavesOtherSlotsAndImportedHeadlinesIntact() {
        val settings = BoothSettings.decode(fixture("config"))
        val ascii = settings.applySlot(7)
        assertEquals(PrintPreset.ASCII, ascii.preset)
        assertEquals("PUNCTUATION", ascii.style.filter.asciiAlphabet.name)
        assertEquals(3, ascii.style.filter.asciiScale)
        val changed = ascii.copy(styles = ascii.styles + (ascii.preset to ascii.style.copy(invert = false))).saveSlot(10)
        val restored = BoothSettings.decode(changed.encode())
        assertEquals(10, restored.activeSlot)
        assertFalse(restored.style.invert)
        assertTrue(restored.applySlot(7).style.invert)
        assertEquals(settings.slots - 10, restored.slots - 10)
        val newspaper = restored.applySlot(8).style
        assertEquals(24, newspaper.fontDots)
        assertEquals(9, newspaper.gapDots)
        val poster = restored.applySlot(9).style.poster
        assertEquals(PosterSettings.importLines(listOf(" Байкал ", "НОВЫЙ ГОД", "байкал", "", "урицкого")), poster.lines)
        assertEquals("УРИЦКОГО", poster.headline(-7))
        assertEquals("В ДЕКАБРЕ", restored.applySlot(15).style.poster.headline(-7))
    }

    @Test fun unknownAndInvalidEntriesDoNotResetOtherStylesOrHardware() {
        val json = JSONObject(fixture("config"))
        json.getJSONObject("slots").getJSONObject("9").put("preset", "unsupported")
        json.getJSONObject("styles").getJSONObject("ascii").put("gamma", -1)
        val loaded = BoothSettings.decode(json.toString())
        assertNull(loaded.activeSlot)
        assertEquals(14, loaded.slots.size)
        assertFalse(loaded.styles.containsKey(PrintPreset.ASCII))
        assertEquals("test-register", loaded.printer?.id)
        assertEquals(3, loaded.applySlot(7).style.filter.asciiScale)
        val beforeSlots = BoothSettings.decode("""{"preset":"retro","styles":{"retro":{"contrast":1.75}}}""")
        assertEquals(PrintPreset.RETRO, beforeSlots.preset)
        assertEquals(1.75f, beforeSlots.style.filter.contrast, 0f)
        assertTrue(beforeSlots.slots.isEmpty())
    }

    @Test fun manualRetryUsesOriginalFrozenPosterFortuneAndSeed() {
        val raw = fixture("job")
        val job = PrintJob.decode(raw)
        assertEquals(tree(JSONObject(raw)), tree(JSONObject(job.encode())))
        val current = BoothSettings.decode(fixture("config")).applySlot(15)
        val retry = job.forRetry(current.profiles)
        assertEquals(job.copy(state = JobState.WAITING, issue = null), retry)
        assertEquals(-7, retry.paperSeed)
        assertEquals(987, retry.preparedRows)
        assertEquals("УРИЦКОГО", retry.style.poster.headline(retry.paperSeed))
        assertTrue(retry.style.poster.lines.isEmpty())
        assertEquals("Будет снег", retry.fortune)
        assertEquals(current.receipt, retry.receipt)
    }
}
