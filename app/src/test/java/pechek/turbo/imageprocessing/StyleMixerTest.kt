package pechek.turbo.imageprocessing

import org.junit.Assert.*
import org.junit.Test
import pechek.turbo.settings.*
import kotlin.random.Random

class StyleMixerTest {
    private val original = GrayImage(103, 91, FloatArray(103 * 91) { i -> ((i % 103 + i / 103 * 4) % 256).toFloat() })
    private val base = PrintPreset.RECEIPT
    private val pixels = original.values.copyOf()

    private fun render(recipe: Recipe) = renderStyle(original, base, StyleSettings(base.defaults, recipe = recipe)) {}.pixels

    @Test fun unchangedPresetsStillRenderIdentically() {
        for (p in PrintPreset.entries) {
            val expected = ImageProcessor.renderPreset(original, p)
            val actual = renderStyle(original, p, StyleSettings(p.defaults)) {}
            assertArrayEquals(expected.pixels, actual.pixels)
        }
    }

    @Test fun eachEffectIsDeterministicAndNonDestructive() {
        val clean = render(Recipe())
        for (kind in Effect.entries) {
            val recipe = Recipe(listOf(Step(kind, 75)))
            val first = render(recipe)
            assertArrayEquals(first, render(recipe))
            assertFalse(kind.name, clean.contentEquals(first))
            assertArrayEquals(clean, render(Recipe(listOf(Step(kind, enabled = false)))))
            assertTrue(first.all { it == ImageProcessor.BLACK || it == ImageProcessor.WHITE })
        }
        assertArrayEquals(pixels, original.values, 0f)
    }

    @Test fun blendSelectsDotsFromIndependentScreens() {
        val layer = InkLayer(PrintPreset.ASCII, PrintPreset.ASCII.defaults.copy(asciiScale = 2), true)
        val other = ImageProcessor.renderPreset(original, layer.preset, layer.filter).pixels.map { it xor 0xffffff }
        val first = render(Recipe())
        for (blend in Blend.entries) {
            val mixed = render(Recipe(second = layer, blend = blend))
            assertFalse(first.contentEquals(mixed))
            assertFalse(other == mixed.toList())
            for (i in mixed.indices) {
                assertTrue(mixed[i] == first[i] || mixed[i] == other[i])
                if (blend == Blend.LEFT) assertEquals(if (i % 103 < 51) other[i] else first[i], mixed[i])
            }
        }
    }

    @Test fun orderAffectsResultAndChecksCancellation() {
        val steps = listOf(Step(Effect.OUTLINE, 85), Step(Effect.SLICE, 60))
        assertFalse(render(Recipe(steps)).contentEquals(render(Recipe(steps.reversed()))))
        var calls = 0
        assertThrows(InterruptedException::class.java) {
            renderStyle(original, base, StyleSettings(base.defaults, recipe = Recipe(steps))) {
                if (++calls == 4) throw InterruptedException()
            }
        }
    }

    @Test fun controlledRandomnessRespectsPinsAndOptions() {
        val pin = Step(Effect.ECHO, 99, locked = true)
        val ink = InkLayer(PrintPreset.SOFT, PrintPreset.SOFT.defaults, false)
        val recipe = Recipe(listOf(Step(Effect.MIRROR), pin), second = ink, newspaper = true)
        val setup = BoothSettings(generator = Generator(RotationMode.GENERATE, setOf(Effect.GRAIN, Effect.WAVE),
            count = 5, maxStrength = 38, changeLayer = false))
        val variants = (1..150).map { setup.generatedRecipe(recipe, Random(it)) }
        assertTrue(variants.distinct().size > 100)
        variants.forEach {
            assertEquals(ink, it.second)
            assertTrue(it.newspaper)
            assertEquals(pin, it.steps[1])
            assertEquals(3, it.steps.size)
            assertTrue(it.steps.filterNot { step -> step.locked }.all { step ->
                step.effect in setup.generator.effects && step.strength <= 38
            })
        }
        val seed = StyleTurn(45)
        val configured = setup.copy(styles = mapOf(base to StyleSettings(base.defaults, recipe = recipe)))
        assertEquals(configured.forVisitor(seed), configured.forVisitor(seed))
        assertNotEquals(configured.forVisitor(seed), configured.forVisitor(StyleTurn(400)))
    }

    @Test fun randomSlotsExcludeUnselectedAndAvoidImmediateRepeat() {
        val config = BoothSettings().saveSlot(1).copy(preset = PrintPreset.RETRO).saveSlot(2)
            .copy(preset = PrintPreset.NEWSPAPER).saveSlot(3)
            .copy(generator = Generator(mode = RotationMode.SLOTS, slots = setOf(1, 2)))
        var last: StyleSlot? = null
        repeat(50) {
            val next = config.forVisitor(StyleTurn(it, last))
            val look = StyleSlot(next.preset, next.style)
            assertNotEquals(last, look)
            assertNotEquals(PrintPreset.NEWSPAPER, look.preset)
            last = look
        }
        assertEquals(PrintPreset.NEWSPAPER, config.preset)
    }
}
