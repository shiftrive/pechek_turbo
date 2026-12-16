package pechek.turbo.settings

import org.json.JSONArray
import org.json.JSONObject
import pechek.turbo.imageprocessing.PrintPreset
import pechek.turbo.imageprocessing.ProcessingSettings
import kotlin.random.Random

const val MAX_EFFECTS = 5

enum class Effect { OUTLINE, HATCH, ECHO, SLICE, GRAIN, POSTER, WAVE, RELIEF, SOLAR, MIRROR }
enum class Blend { DIAGONAL, STRIPS, SHADOWS, CENTER, LEFT, SCATTER }
enum class RotationMode { FIXED, GENERATE, SLOTS }

data class Step(val effect: Effect, val strength: Int = 50, val locked: Boolean = false, val enabled: Boolean = true) {
    init { require(strength in 1..100) }
}

// A snapshot of the second print process. Do not reference another mutable style or nest its effects.
data class InkLayer(val preset: PrintPreset, val filter: ProcessingSettings, val invert: Boolean)

data class Recipe(
    val steps: List<Step> = emptyList(),
    val second: InkLayer? = null,
    val blend: Blend = Blend.DIAGONAL,
    val share: Int = 50,
    val newspaper: Boolean = false,
) {
    init { require(steps.size <= MAX_EFFECTS && share in 1..99) }

    fun json(): JSONObject = JSONObject().apply {
        put("steps", JSONArray().apply {
            steps.forEach { step ->
                put(JSONObject().put("effect", step.effect.name).put("amount", step.strength)
                    .put("locked", step.locked).put("enabled", step.enabled))
            }
        })
        second?.let { layer ->
            put("layer", StyleSettings(layer.filter, layer.invert).toJson().put("id", layer.preset.id))
        }
        put("blend", blend.name)
        put("share", share)
        put("paper", newspaper)
    }

    companion object {
        fun read(data: JSONObject?): Recipe {
            if (data == null) return Recipe()
            val array = data.optJSONArray("steps") ?: JSONArray()
            val steps = (0 until minOf(array.length(), MAX_EFFECTS)).mapNotNull { i ->
                val entry = array.optJSONObject(i) ?: return@mapNotNull null
                val effect = Effect.entries.find { it.name == entry.optString("effect") } ?: return@mapNotNull null
                Step(effect, entry.optInt("amount", 50).coerceIn(1, 100), entry.optBoolean("locked"), entry.optBoolean("enabled", true))
            }
            val layer = data.optJSONObject("layer")?.let { raw ->
                val preset = PrintPreset.entries.find { it.id == raw.optString("id") } ?: return@let null
                val style = StyleSettings.fromJson(raw, preset, readRecipe = false)
                InkLayer(preset, style.filter, style.invert)
            }
            return Recipe(steps, layer, Blend.entries.find { it.name == data.optString("blend") } ?: Blend.DIAGONAL,
                data.optInt("share", 50).coerceIn(1, 99), data.optBoolean("paper"))
        }
    }
}

data class Generator(
    val mode: RotationMode = RotationMode.FIXED,
    val effects: Set<Effect> = Effect.entries.toSet(),
    val count: Int = 2,
    val maxStrength: Int = 65,
    val changeLayer: Boolean = true,
    val slots: Set<Int> = emptySet(),
) {
    init { require(count in 1..MAX_EFFECTS && maxStrength in 10..100 && effects.isNotEmpty()) }

    fun json(): JSONObject = JSONObject().apply {
        put("mode", mode.name)
        put("effects", JSONArray(effects.map { it.name }))
        put("count", count)
        put("max", maxStrength)
        put("changeLayer", changeLayer)
        put("slots", JSONArray(slots.toList()))
    }

    companion object {
        fun read(data: JSONObject?, available: Set<Int>): Generator {
            if (data == null) return Generator()
            val ids = data.optJSONArray("slots") ?: JSONArray()
            val chosen = (0 until ids.length()).map { ids.optInt(it) }.filter { it in available }.toSet()
            val names = data.optJSONArray("effects") ?: JSONArray()
            val pool = (0 until names.length()).mapNotNull { i -> Effect.entries.find { it.name == names.optString(i) } }.toSet()
            val mode = RotationMode.entries.find { it.name == data.optString("mode") } ?: RotationMode.FIXED
            return Generator(if (mode == RotationMode.SLOTS && chosen.isEmpty()) RotationMode.FIXED else mode,
                pool.ifEmpty { Effect.entries.toSet() }, data.optInt("count", 2).coerceIn(1, MAX_EFFECTS),
                data.optInt("max", 65).coerceIn(10, 100), data.optBoolean("changeLayer", true), chosen)
        }
    }
}

fun BoothSettings.inkLayer(base: PrintPreset): InkLayer {
    val saved = styles[base]
    return InkLayer(base, saved?.filter ?: base.defaults, saved?.invert ?: false)
}

fun BoothSettings.generatedRecipe(original: Recipe, random: Random): Recipe {
    val locked = original.steps.filter { it.locked }
    val pool = generator.effects.sortedBy { it.ordinal }.filterNot { kind -> locked.any { it.effect == kind } }
    val generated = pool.shuffled(random).take(minOf(generator.count, MAX_EFFECTS - locked.size)).map {
        Step(it, random.nextInt(generator.maxStrength / 3, generator.maxStrength + 1))
    }.toMutableList()
    // Keep pinned steps in their relative positions, even if the requested list gets shorter.
    original.steps.forEachIndexed { i, step -> if (step.locked) generated.add(minOf(i, generated.size), step) }
    val next = original.copy(steps = generated)
    if (!generator.changeLayer) return next
    val other = PrintPreset.entries.filter { it != preset && it != PrintPreset.NEWSPAPER }.random(random)
    return next.copy(second = inkLayer(other), blend = Blend.entries.random(random), share = random.nextInt(25, 76))
}

data class StyleTurn(val seed: Int = Random.nextInt(), val previous: StyleSlot? = null)

fun BoothSettings.forVisitor(turn: StyleTurn): BoothSettings {
    val random = Random(turn.seed)
    return when (generator.mode) {
        RotationMode.FIXED -> this
        RotationMode.SLOTS -> {
            val choices = generator.slots.sorted().mapNotNull { slots[it] }.distinct()
            val slot = choices.filter { it != turn.previous }.ifEmpty { choices }.randomOrNull(random) ?: return this
            copy(preset = slot.preset, styles = styles + (slot.preset to slot.style))
        }
        RotationMode.GENERATE -> {
            var next = style.copy(recipe = generatedRecipe(style.recipe, random))
            repeat(5) {
                if (StyleSlot(preset, next) == turn.previous) next = style.copy(recipe = generatedRecipe(style.recipe, random))
            }
            copy(styles = styles + (preset to next))
        }
    }
}
