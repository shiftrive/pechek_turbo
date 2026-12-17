package pechek.turbo.imageprocessing

/** Stable identifiers are persisted; labels and processing parameters remain separate. */
enum class PrintPreset(
    val id: String,
    val label: String,
    val defaults: ProcessingSettings,
    val dotScale: Int = 1,
) {
    RECEIPT("receipt", "Чек", ProcessingSettings(0.03f, 1.15f, 1f, DitherAlgorithm.FLOYD_STEINBERG)),
    SOFT("soft", "Мягкий", ProcessingSettings(0.04f, 1f, 1.15f, DitherAlgorithm.FLOYD_STEINBERG)),
    RETRO("retro", "Ретро", ProcessingSettings(0.02f, 1.1f, 1f, DitherAlgorithm.ATKINSON)),
    RASTER("raster", "Растр", ProcessingSettings(0.02f, 1.1f, 1f, DitherAlgorithm.BAYER)),
    COARSE("coarse", "Крупный", ProcessingSettings(0.03f, 1.15f, 1f, DitherAlgorithm.FLOYD_STEINBERG), dotScale = 2),
    GRAPHIC("graphic", "Графика", ProcessingSettings(0f, 1f, 1f, DitherAlgorithm.THRESHOLD)),
    ASCII("ascii", "ASCII", ProcessingSettings(0f, 1f, 1f, DitherAlgorithm.ASCII)),
    NEWSPAPER("newspaper", "Газета", ProcessingSettings(0.02f, 1.12f, 1f)),
    POSTER("poster", "Афиша", ProcessingSettings(0.01f, 1.22f, 1f));

    companion object {
        fun fromId(id: String?): PrintPreset = entries.find { it.id == id } ?: RECEIPT
    }
}
