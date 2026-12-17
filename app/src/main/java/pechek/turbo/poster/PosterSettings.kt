package pechek.turbo.poster

import kotlin.random.Random

enum class PosterLayout { CLASSIC, TILT, REPEAT, COVER, RANDOM }
enum class HeadlineSource { BUILTIN, CUSTOM, FILE }
enum class PosterFont { RUBIK, MONTSERRAT }

data class PosterSettings(
    val source: HeadlineSource = HeadlineSource.BUILTIN,
    val title: String = "",
    val lines: List<String> = emptyList(),
    val font: PosterFont = PosterFont.RUBIK,
    val layout: PosterLayout = PosterLayout.CLASSIC,
    val headsOnly: Boolean = false,
    val titleHeight: Int = 39,
    val subjectSize: Int = 78,
    val position: Int = 50,
    val pitch: Int = 5,
    val outline: Int = 3,
    val shadow: Int = 5,
    val brush: Int = 28,
    val wear: Int = 18,
) {
    fun headline(seed: Int): String {
        if (source == HeadlineSource.CUSTOM && title.isNotBlank()) return title.trim().uppercase()
        val words = if (source == HeadlineSource.FILE && lines.isNotEmpty()) lines else builtIn
        return words[Math.floorMod(seed, words.size)].uppercase()
    }

    fun nextSeed(previous: Int? = null): Int {
        val n = Random.nextInt()
        return if (previous != null && headline(n) == headline(previous)) n xor 1 else n
    }

    fun composition(seed: Int) = if (layout == PosterLayout.RANDOM)
        PosterLayout.entries.filterNot { it == PosterLayout.RANDOM }.random(Random(seed xor 7045)) else layout

    companion object {
        const val MAX_TITLE = 24
        const val MAX_LINES = 256
        fun importLines(input: List<String>): List<String> {
            val words = input.map { it.trim().uppercase() }.filter { it.isNotEmpty() }.distinct()
            require(words.size in 1..MAX_LINES && words.all { it.length <= MAX_TITLE })
            return words
        }

        private val builtIn = listOf("СЕЙЧАС", "ИРКУТСК", "ЕЩЁ ОДНУ", "КАК ЕСТЬ", "ДО УТРА", "МЫ ЗДЕСЬ",
            "НА СВЯЗИ", "ПОКА МОЛОДЫ", "ВНЕ ПЛАНА", "БЫТЬ!", "ВСЁ БУДЕТ", "ЭТО Я", "МОМЕНТ", "ВМЕСТЕ")
    }
}
