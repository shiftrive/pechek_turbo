package pechek.turbo.imageprocessing

/** Small bitmap type drawn directly on the print head's dot grid. */
internal object AsciiRenderer {
    private const val WIDTH = 5
    private const val HEIGHT = 7
    private const val AREA = WIDTH * HEIGHT

    // Four ink columns and six rows, plus one dot of letter/line spacing.
    // Each hex digit describes one row of the glyph, most significant bit at left.
    private val alphabet = mapOf(
        ' ' to "000000", '.' to "000002", ',' to "000024", ':' to "020020",
        ';' to "020024", '\'' to "440000", '"' to "AA0000", '-' to "000F00",
        '_' to "00000F", '=' to "00F0F0", '+' to "004E40", '*' to "0A4EA0",
        '/' to "112488", '\\' to "884211", '|' to "444444", '!' to "444404",
        '(' to "248842", ')' to "842248", '<' to "012421", '>' to "084248",
        '[' to "E8888E", ']' to "722227", '^' to "4A0000", '~' to "005A00",
        '#' to "AFAFAA", '%' to "912489", '@' to "699BD6", '&' to "696A95",
        '?' to "690204", '0' to "699996", '1' to "46444E", '2' to "69124F",
        '3' to "E1611E", '4' to "26AF22", '5' to "F8E11E", '6' to "68E996",
        '7' to "F12244", '8' to "696996", '9' to "699716", 'A' to "699F99",
        'B' to "E9E99E", 'C' to "788887", 'D' to "E9999E", 'E' to "F8E88F",
        'F' to "F8E888", 'G' to "788B97", 'H' to "99F999", 'I' to "E4444E",
        'J' to "111196", 'K' to "9ACA99", 'L' to "88888F", 'M' to "9FF999",
        'N' to "9DDB99", 'O' to "699996", 'P' to "E99E88", 'Q' to "6999A5",
        'R' to "E99EA9", 'S' to "78611E", 'T' to "F44444", 'U' to "999996",
        'V' to "9999A4", 'W' to "999FF9", 'X' to "996699", 'Y' to "99A444",
        'Z' to "F1248F",
    )

    // Six regions describe where ink lies within a character. This distinguishes,
    // for example, rising and falling strokes with exactly the same total ink.
    private val region = IntArray(AREA) { i -> (i / WIDTH * 3 / HEIGHT) * 2 + i % WIDTH * 2 / WIDTH }
    private val counts = IntArray(6).also { for (r in region) it[r]++ }
    private data class Glyph(val ink: BooleanArray, val mean: Float, val regions: FloatArray)

    private val glyphs = alphabet.mapValues { (_, rows) ->
        listOf(false, true).map { reverse ->
            val ink = BooleanArray(AREA) { i ->
                val x = i % WIDTH
                val y = i / WIDTH
                val stroke = x < 4 && y < 6 && (rows[y].digitToInt(16) and (8 shr x)) != 0
                stroke != reverse
            }
            val sums = FloatArray(6)
            for (i in ink.indices) if (ink[i]) sums[region[i]] += 255f
            Glyph(ink, sums.sum() / AREA, FloatArray(6) { sums[it] / counts[it] })
        }
    }

    // Restrict shape matching to characters near the requested tone. Built once,
    // so the camera preview uses the same full-resolution matcher as a still.
    private val byAlphabet = AsciiAlphabet.entries.associateWith { set ->
        val available = glyphs.filterKeys { char ->
            char == ' ' || when (set) {
                AsciiAlphabet.MIXED -> true
                AsciiAlphabet.ALPHANUMERIC -> char.isLetterOrDigit()
                AsciiAlphabet.PUNCTUATION -> !char.isLetterOrDigit()
            }
        }.values.flatten()
        Array(256) { tone -> available.filter { kotlin.math.abs(it.mean - tone) <= 35f }.toTypedArray() }
    }

    fun render(image: GrayImage, settings: ProcessingSettings, checkCancelled: () -> Unit): Raster {
        val width = image.width
        val height = image.height
        val pixels = IntArray(image.values.size)
        val levels = FloatArray(6)
        val byTone = byAlphabet.getValue(settings.asciiAlphabet)
        val columns = (width + WIDTH - 1) / WIDTH
        val below = FloatArray(columns)
        for (top in 0 until height step HEIGHT) {
            checkCancelled()
            val order = if ((top / HEIGHT) % 2 == 0) 0 until columns else columns - 1 downTo 0
            var carry = 0f
            for (column in order) {
                val left = column * WIDTH
                levels.fill(0f)
                var total = 0f
                for (y in 0 until HEIGHT) {
                    val row = minOf(top + y, height - 1) * width
                    for (x in 0 until WIDTH) {
                        val ink = 255f - image.values[row + minOf(left + x, width - 1)]
                        total += ink
                        levels[region[y * WIDTH + x]] += ink
                    }
                }
                val mean = total / AREA
                // Carry the difference between the requested ink and the chosen glyph
                // into neighbouring cells, keeping subtle gradients visible on paper.
                val tone = if (mean == 0f || mean == 255f) mean else (mean + carry + below[column]).coerceIn(0f, 255f)
                for (r in levels.indices) levels[r] /= counts[r].toFloat()
                val candidates = byTone[tone.toInt().coerceIn(0, 255)]
                var best = candidates.first()
                var lowest = Float.POSITIVE_INFINITY
                for (glyph in candidates) {
                    val delta = glyph.mean - tone
                    var score = AREA * 2f * delta * delta
                    for (r in levels.indices) {
                        val diff = levels[r] + (tone - mean) - glyph.regions[r]
                        score += settings.asciiContours * counts[r] * diff * diff
                    }
                    if (score < lowest) {
                        best = glyph
                        lowest = score
                    }
                }
                val residual = tone - best.mean
                carry = if (column == order.last) 0f else residual * 0.5f
                below[column] = residual - carry
                for (y in 0 until minOf(HEIGHT, height - top)) {
                    val start = (top + y) * width + left
                    for (x in 0 until minOf(WIDTH, width - left)) {
                        pixels[start + x] = if (best.ink[y * WIDTH + x]) ImageProcessor.BLACK else ImageProcessor.WHITE
                    }
                }
            }
        }
        checkCancelled()
        return Raster(width, height, pixels)
    }
}
