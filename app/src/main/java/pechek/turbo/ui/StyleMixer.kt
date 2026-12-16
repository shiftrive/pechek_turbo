package pechek.turbo.ui

import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import pechek.turbo.imageprocessing.PrintPreset
import pechek.turbo.settings.*
import kotlin.math.roundToInt
import kotlin.random.Random

private enum class MixerPanel { BASE, MIX, EFFECTS, GENERATOR }

@Composable
internal fun MixerLayout(
    config: BoothSettings, model: BoothViewModel, preview: (StyleSettings) -> Unit, saveStyle: () -> Unit,
    tone: @Composable () -> Unit,
) {
    var panel by rememberSaveable { mutableStateOf(MixerPanel.BASE) }
    val preset = config.preset
    val style = config.style
    val recipe = style.recipe
    val presets = PrintPreset.entries.map { it.localizedLabel() }
    val fx = listOf(tr("Контуры", "Outlines"), tr("Штриховка", "Hatching"), tr("Эхо", "Echo"),
        tr("Разрез", "Slices"), tr("Зерно", "Grain"), tr("Постеризация", "Posterize"),
        tr("Волна", "Wave"), tr("Рельеф", "Emboss"), tr("Соляризация", "Solarize"), tr("Зеркало", "Mirror"))
    val blendNames = listOf(tr("Диагональ", "Diagonal"), tr("Полосы", "Stripes"), tr("Тени", "Shadows"),
        tr("В центре", "Center"), tr("Слева", "Left"), tr("Россыпь", "Scatter"))
    val tabs = listOf(tr("Основа", "Base"), tr("Смешать", "Mix"),
        tr("Приёмы", "Effects") + if (recipe.steps.isEmpty()) "" else " · ${recipe.steps.size}", tr("Генератор", "Generator"))
    fun draft(value: Recipe) = preview(style.copy(recipe = value))
    fun save(value: Recipe) { draft(value); saveStyle() }
    var undo by remember(preset, config.activeSlot) { mutableStateOf<Recipe?>(null) }
    val summary = buildList {
        add(presets[preset.ordinal])
        if (recipe.newspaper && preset != PrintPreset.NEWSPAPER) add(presets[PrintPreset.NEWSPAPER.ordinal])
        recipe.second?.let { add(presets[it.preset.ordinal] + " · " + blendNames[recipe.blend.ordinal]) }
        recipe.steps.filter { it.enabled }.forEach { add(fx[it.effect.ordinal] + " " + it.strength + "%") }
    }.joinToString("  /  ")
    val controls: @Composable () -> Unit = {
        Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            MixerPanel.entries.forEach { item ->
                FilterChip(panel == item, { panel = item }, label = { Text(tabs[item.ordinal]) })
            }
        }
        key(panel, preset) {
            Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(bottom = 28.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text(summary, style = MaterialTheme.typography.bodySmall)
                if (panel != MixerPanel.GENERATOR && config.generator.mode != RotationMode.FIXED) {
                    TextButton(onClick = { panel = MixerPanel.GENERATOR }) {
                        Text(if (config.generator.mode == RotationMode.SLOTS) tr("Для гостей · случайный слот", "Guests · random slot")
                            else tr("Для гостей · автогенерация", "Guests · auto generation"))
                    }
                }
                when (panel) {
                    MixerPanel.BASE -> {
                        Choice(tr("Стиль", "Style"), PrintPreset.entries, preset, { presets[it.ordinal] }) { selected ->
                            model.update { it.copy(preset = selected) }
                        }
                        if (preset != PrintPreset.NEWSPAPER) {
                            Toggle(tr("Газета · вырезать лица", "Newspaper · cut out faces"), recipe.newspaper) {
                                save(recipe.copy(newspaper = it))
                            }
                        }
                        tone()
                    }
                    MixerPanel.MIX -> {
                        val layer = recipe.second
                        val choices = PrintPreset.entries.filter { it != PrintPreset.NEWSPAPER && it != preset }
                        Toggle(tr("Второй стиль", "Second style"), layer != null) {
                            save(recipe.copy(second = if (it) config.inkLayer(choices.last()) else null))
                        }
                        if (layer != null) {
                            Choice(tr("Второй слой", "Second layer"), choices, layer.preset, { presets[it.ordinal] }) {
                                save(recipe.copy(second = config.inkLayer(it)))
                            }
                            if (config.slots.isNotEmpty()) {
                                Text(tr("Взять тон и растр из слота", "Copy tone and screen from slot"),
                                    style = MaterialTheme.typography.bodySmall)
                                Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                                    horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                    config.slots.toSortedMap().forEach { (index, slot) ->
                                        val ink = InkLayer(slot.preset, slot.style.filter, slot.style.invert)
                                        FilterChip(layer == ink, { save(recipe.copy(second = ink)) },
                                            label = { Text("$index · " + presets[slot.preset.ordinal]) })
                                    }
                                }
                            }
                            Choice(tr("Смешивание", "Blending"), Blend.entries, recipe.blend, { blendNames[it.ordinal] }) {
                                save(recipe.copy(blend = it))
                            }
                            Amount(tr("Доля второго слоя", "Second layer amount"), recipe.share, 1..99, saveStyle) {
                                draft(recipe.copy(share = it))
                            }
                            Toggle(tr("Инверсия второго слоя", "Invert second layer"), layer.invert) {
                                save(recipe.copy(second = layer.copy(invert = it)))
                            }
                            Text(tr("При выборе копируются тон, растр и инверсия. Приёмы общие для обоих слоёв.",
                                "Selecting a layer copies its tone, screen and inversion. Effects apply to both layers."),
                                style = MaterialTheme.typography.bodySmall)
                        }
                    }
                    MixerPanel.EFFECTS -> EditSteps(recipe, fx, ::save, ::draft, saveStyle)
                    MixerPanel.GENERATOR -> GeneratorOptions(config, model, fx, undo != null, {
                        undo = recipe
                        save(config.generatedRecipe(recipe, Random.Default))
                    }, {
                        undo?.let { save(it) }
                        undo = null
                    })
                }
                HorizontalDivider()
                TestPrint(config, model)
            }
        }
    }
    BoxWithConstraints(Modifier.fillMaxSize().padding(horizontal = 14.dp)) {
        if (maxWidth > maxHeight * 1.55f) {
            Row(horizontalArrangement = Arrangement.spacedBy(14.dp)) {
                Column(Modifier.weight(.38f).verticalScroll(rememberScrollState())) {
                    PrintPreview(config, model, compact = true)
                }
                Column(Modifier.weight(.62f)) { controls() }
            }
        } else {
            Column {
                PrintPreview(config, model, compact = true)
                controls()
            }
        }
    }
}

@Composable
private fun Amount(label: String, value: Int, range: IntRange, finish: () -> Unit, set: (Int) -> Unit) {
    Column {
        Text("$label · $value%")
        Slider(value.toFloat(), { set(it.roundToInt()) }, valueRange = range.first.toFloat()..range.last.toFloat(),
            onValueChangeFinished = finish, modifier = Modifier.semantics { contentDescription = label })
    }
}

@Composable
private fun EditSteps(recipe: Recipe, names: List<String>, save: (Recipe) -> Unit,
    preview: (Recipe) -> Unit, finish: () -> Unit) {
    val steps = recipe.steps
    var adding by remember { mutableStateOf(false) }
    Text(tr("Сверху вниз · до пяти приёмов. Закреплённые остаются при генерации.",
        "Top to bottom · up to five effects. Pinned effects survive generation."), style = MaterialTheme.typography.bodySmall)
    Box {
        OutlinedButton({ adding = true }, enabled = steps.size < MAX_EFFECTS) {
            Text(tr("Добавить приём", "Add effect"))
        }
        DropdownMenu(adding, { adding = false }) {
            for (effect in Effect.entries) if (steps.none { it.effect == effect }) {
                DropdownMenuItem({ Text(names[effect.ordinal]) }, {
                    adding = false
                    save(recipe.copy(steps = steps + Step(effect)))
                })
            }
        }
    }
    steps.forEachIndexed { index, step ->
        key(step.effect) {
            fun replace(updated: Step) = recipe.copy(steps = steps.toMutableList().apply { set(index, updated) })
            fun move(delta: Int) = save(recipe.copy(steps = steps.toMutableList().apply { add(index + delta, removeAt(index)) }))
            val name = names[step.effect.ordinal]
            HorizontalDivider()
            Toggle("${index + 1} · $name", step.enabled) { save(replace(step.copy(enabled = it))) }
            if (step.enabled) Amount(tr("Сила", "Strength"), step.strength, 1..100, finish) {
                preview(replace(step.copy(strength = it)))
            }
            val up = tr("Выше", "Move up")
            val down = tr("Ниже", "Move down")
            Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()), verticalAlignment = Alignment.CenterVertically) {
                IconButton({ move(-1) }, enabled = index > 0, modifier = Modifier.semantics { contentDescription = "$name · $up" }) { Text("↑") }
                IconButton({ move(1) }, enabled = index < steps.lastIndex, modifier = Modifier.semantics { contentDescription = "$name · $down" }) { Text("↓") }
                FilterChip(step.locked, { save(replace(step.copy(locked = !step.locked))) },
                    label = { Text(if (step.locked) tr("Закреплён", "Pinned") else tr("Закрепить", "Pin")) })
                TextButton({ save(recipe.copy(steps = steps - step)) }) { Text(tr("Убрать", "Remove")) }
            }
        }
    }
}

@Composable
@OptIn(ExperimentalLayoutApi::class)
private fun GeneratorOptions(config: BoothSettings, model: BoothViewModel, names: List<String>,
    canUndo: Boolean, generate: () -> Unit, undo: () -> Unit) {
    val options = config.generator
    var maxStrength by remember(options.maxStrength) { mutableIntStateOf(options.maxStrength) }
    val slots = config.slots.keys.sorted()
    fun change(value: Generator) = model.update { it.copy(generator = value) }
    val modes = listOf(tr("Текущий стиль", "Current style"), tr("Новая комбинация для каждого", "Generate for each visitor"),
        tr("Случайный слот", "Random slot"))
    val autoSlots = options.mode == RotationMode.SLOTS
    val available = if (slots.isEmpty()) RotationMode.entries.filterNot { it == RotationMode.SLOTS } else RotationMode.entries
    Choice(tr("Для посетителей", "For visitors"), available, options.mode, { modes[it.ordinal] }) {
        change(options.copy(mode = it, slots = if (it == RotationMode.SLOTS && options.slots.isEmpty()) slots.toSet() else options.slots))
    }
    if (autoSlots) {
        Text(tr("Отметьте слоты для случайного выбора. В примере и на тестовой печати — текущий стиль.",
            "Select slots for random draws. Preview and test prints use the current style."), style = MaterialTheme.typography.bodySmall)
        for (index in slots) {
            val slot = config.slots.getValue(index)
            val selected = index in options.slots
            FilterChip(selected, onClick = {
                change(options.copy(slots = if (selected) options.slots - index else options.slots + index))
            }, enabled = !selected || options.slots.size > 1, label = { Text("$index · " + slot.preset.localizedLabel()) })
        }
        if (options.slots.size == 1) Text(tr("Для чередования выберите ещё один слот.",
            "Select another slot to alternate."), style = MaterialTheme.typography.bodySmall)
        return
    }
    val free = MAX_EFFECTS - config.style.recipe.steps.count { it.locked }
    val hasEffects = options.effects.any { kind -> config.style.recipe.steps.none { it.locked && it.effect == kind } }
    val canGenerate = options.changeLayer || (free > 0 && hasEffects)
    Row(verticalAlignment = Alignment.CenterVertically) {
        Button(onClick = generate, enabled = canGenerate) { Text(tr("Сгенерировать", "Generate")) }
        TextButton(onClick = undo, enabled = canUndo) { Text(tr("Отменить", "Undo")) }
    }
    Text(if (options.mode == RotationMode.GENERATE)
        tr("Для каждого нового задания меняются незакреплённые приёмы. Для повторения примера выберите «Текущий стиль».",
            "Each new job varies the unpinned effects. Select Current style to keep the preview.")
    else tr("Сгенерируйте вариант и сохраните его в слот сверху. Основа и закреплённые приёмы сохраняются.",
        "Generate a look and save it in a slot above. The base and pinned effects stay in place."),
        style = MaterialTheme.typography.bodySmall)
    if (!canGenerate) Text(tr("Освободите место для приёма или разрешите менять второй слой.",
        "Unpin an effect or allow changes to the second layer."))
    Toggle(tr("Менять второй слой и смешивание", "Vary second layer and blending"), options.changeLayer) {
        change(options.copy(changeLayer = it))
    }
    Choice(tr("Новых приёмов, до", "New effects, up to"), (1..MAX_EFFECTS).toList(),
        options.count, Int::toString) { change(options.copy(count = it)) }
    Amount(tr("Максимальная сила", "Maximum strength"), maxStrength, 10..100,
        { change(options.copy(maxStrength = maxStrength)) }) { maxStrength = it }
    Text(tr("Приёмы для генерации", "Effect pool"), style = MaterialTheme.typography.titleMedium)
    FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        for (kind in Effect.entries) {
            val selected = kind in options.effects
            FilterChip(selected, onClick = {
                change(options.copy(effects = if (selected) options.effects - kind else options.effects + kind))
            }, enabled = !selected || options.effects.size > 1, label = { Text(names[kind.ordinal]) })
        }
    }
    if (slots.isEmpty()) Text(tr("Сохраните варианты в слоты, чтобы включить случайный выбор из них.",
        "Save looks to slots to unlock random slot selection."), style = MaterialTheme.typography.bodySmall)
}
