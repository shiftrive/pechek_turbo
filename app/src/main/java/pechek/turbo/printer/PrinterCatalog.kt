package pechek.turbo.printer

/** Starting values for one paper mode, never a claim about the connected printer's firmware. */
internal enum class Template(
    val brand: String = "", val model: String = "", val dots: Int = 576, val dpi: Int = 203,
    val paper: Int = if (dots <= 384) 58 else 80, val mode: RasterMode = RasterMode.RASTER,
) {
    CUSTOM,
    COMPACT(dots = 360, dpi = 180),
    PAPER_58(dots = 384),
    NARROW_80(dots = 504),
    PAPER_512(dots = 512),
    PAPER_80,
    LEGACY_58(dots = 384, mode = RasterMode.COLUMN),
    LEGACY_80(mode = RasterMode.COLUMN),
    GRAPHICS(mode = RasterMode.GRAPHICS),
    BIX350("BIXOLON", "SRP-350III", 512, 180),
    BIX352("BIXOLON", "SRP-352III"),
    CT310("Citizen", "CT-S310II"),
    CT801("Citizen", "CT-S801II"),
    T20II("Epson", "TM-T20II", mode = RasterMode.GRAPHICS),
    T20III("Epson", "TM-T20III", mode = RasterMode.GRAPHICS),
    T88V("Epson", "TM-T88V", 512, 180, mode = RasterMode.GRAPHICS),
    T88VI("Epson", "TM-T88VI", 512, 180, mode = RasterMode.GRAPHICS),
    T88VII("Epson", "TM-T88VII", 512, 180, mode = RasterMode.GRAPHICS),
    M30II("Epson", "TM-m30II", mode = RasterMode.GRAPHICS),
    M30III("Epson", "TM-m30III", mode = RasterMode.GRAPHICS),
    PT210("GOOJPRT", "PT-210", 384),
    TP805("HPRT", "TP805"),
    TP805L("HPRT", "TP805L"),
    AURA_8800("POSIFLEX", "PP-8800", 512),
    AURA_8800E("POSIFLEX", "PP-8800E", 512),
    AURA_9000("POSIFLEX", "PP-9000", 512),
    RP58E("Rongta", "RP58E", 384),
    SAM4S("SAM4S", "ELLIX 50D", 512),
    STAR("Star", "TSP650II"),
    SUNMI("SUNMI", "58 mm", 384),
    XP58("Xprinter", "XP-58IIHT", 384),
    XPP300("Xprinter", "XP-P300", 384);

    val title get() = if (brand.isEmpty()) "ESC/POS · ${mode.label}" else "$brand $model"
    val checkEmulation get() = brand == "BIXOLON" || brand == "Star"

    companion object {
        private val patterns by lazy {
            entries.filter { it.brand.isNotEmpty() && it != SUNMI }.associateWith { item ->
                val model = item.model.uppercase().replace(Regex("[- ]"), "[-_ ]*")
                Regex("(?<![A-Z0-9])" + model + "(?![A-Z0-9])")
            }
        }

        fun suggest(name: String): Template = patterns.entries.singleOrNull { it.value.containsMatchIn(name.uppercase()) }
            ?.key ?: CUSTOM
    }
}

internal fun applyTemplate(profile: PrinterProfile, template: Template): PrinterProfile {
    if (template == Template.CUSTOM) return profile
    if (template == Template.SAM4S && profile.transport == Transport.TCP && profile.address.isBlank()) {
        return PrinterProfile.sam4sDirect(profile.id)
    }
    val base = when {
        template == Template.SUNMI -> profile.copy(transport = Transport.SUNMI, address = "internal", driver = "sunmi", peerMac = "")
        profile.transport == Transport.SUNMI -> profile.copy(transport = Transport.TCP, address = "", driver = "escpos")
        else -> profile
    }
    val capabilities = when {
        template == Template.PT210 || template == Template.XPP300 -> PrinterCapabilities(blockBytes = 2048, pauseMs = 70)
        template.brand == "POSIFLEX" -> PrinterCapabilities(cutter = Cutter.PARTIAL)
        else -> PrinterCapabilities(raster = template.mode, speedControl = template == Template.T88VII)
    }
    return base.copy(
        name = if (template.brand.isEmpty()) base.name.ifBlank { "ESC/POS · " + template.dots } else template.title,
        manufacturer = template.brand, model = template.model, paperMm = template.paper, dotWidth = template.dots,
        dpi = template.dpi, autoCut = false, densityStep = 0, speedLevel = 0, capabilities = capabilities,
    )
}
