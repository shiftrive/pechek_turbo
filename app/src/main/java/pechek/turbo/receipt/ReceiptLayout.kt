package pechek.turbo.receipt

import org.json.JSONArray
import org.json.JSONObject
import java.io.InputStream
import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import kotlin.random.Random

enum class ReceiptPart { LOGO, PHOTO, FORTUNE }
enum class TicketLogo(val label: String) { SPACE("Пространство"), PENNY("Penny"), ROKKOLI("Rokkoli") }
enum class LogoAlign { LEFT, CENTER, RIGHT }

data class LogoLayout(
    val widthPercent: Int = 65,
    val align: LogoAlign = LogoAlign.CENTER,
    val topMm: Int = 2,
    val bottomMm: Int = 2,
    val leftMm: Int = 0,
    val rightMm: Int = 0,
) {
    fun json() = JSONObject().apply {
        put("width", widthPercent); put("align", align.name)
        put("top", topMm); put("bottom", bottomMm); put("left", leftMm); put("right", rightMm)
    }

    companion object {
        fun read(data: JSONObject?, fallback: LogoLayout): LogoLayout {
            if (data == null) return fallback
            return LogoLayout(
                data.optInt("width", fallback.widthPercent).coerceIn(10, 100),
                LogoAlign.entries.find { it.name == data.optString("align") } ?: fallback.align,
                data.optInt("top", fallback.topMm).coerceIn(0, 12), data.optInt("bottom", fallback.bottomMm).coerceIn(0, 12),
                data.optInt("left", fallback.leftMm).coerceIn(0, 12), data.optInt("right", fallback.rightMm).coerceIn(0, 12))
        }
    }
}

data class ReceiptLayout(
    val enabled: Boolean = false,
    val logo: TicketLogo = TicketLogo.SPACE,
    val order: List<ReceiptPart> = ReceiptPart.entries,
    val space: LogoLayout = LogoLayout(),
    val penny: LogoLayout = LogoLayout(widthPercent = 45),
    val showFortune: Boolean = true,
    val fortuneGapMm: Int = 3,
    val textMm: Int = 4,
    val rokkoli: LogoLayout = LogoLayout(widthPercent = 85),
) {
    val logoSettings get() = when (logo) {
        TicketLogo.SPACE -> space
        TicketLogo.PENNY -> penny
        TicketLogo.ROKKOLI -> rokkoli
    }

    fun withLogoSettings(brand: TicketLogo, change: (LogoLayout) -> LogoLayout) =
        when (brand) {
            TicketLogo.SPACE -> copy(space = change(space))
            TicketLogo.PENNY -> copy(penny = change(penny))
            TicketLogo.ROKKOLI -> copy(rokkoli = change(rokkoli))
        }

    fun move(part: ReceiptPart, offset: Int): ReceiptLayout {
        val from = order.indexOf(part)
        val to = from + offset
        if (from < 0 || to !in order.indices) return this
        return copy(order = order.toMutableList().apply { add(to, removeAt(from)) })
    }

    fun json() = JSONObject().apply {
        put("enabled", enabled); put("logo", logo.name); put("order", JSONArray(order.map { it.name }))
        put("space", space.json()); put("penny", penny.json()); put("fortune", showFortune)
        put("rokkoli", rokkoli.json())
        put("gap", fortuneGapMm); put("textMm", textMm)
    }

    companion object {
        fun read(data: JSONObject?): ReceiptLayout {
            val defaults = ReceiptLayout()
            if (data == null) return defaults
            val order = data.optJSONArray("order")
            val parts = (0 until (order?.length() ?: 0)).mapNotNull { i ->
                ReceiptPart.entries.find { it.name == order?.optString(i) }
            }
            return ReceiptLayout(data.optBoolean("enabled"),
                TicketLogo.entries.find { it.name == data.optString("logo") } ?: defaults.logo, (parts + defaults.order).distinct(),
                LogoLayout.read(data.optJSONObject("space"), defaults.space),
                LogoLayout.read(data.optJSONObject("penny"), defaults.penny),
                data.optBoolean("fortune", true), data.optInt("gap", 3).coerceIn(0, 12),
                data.optInt("textMm", 4).coerceIn(2, 6),
                LogoLayout.read(data.optJSONObject("rokkoli"), defaults.rokkoli))
        }
    }
}

data class FortuneBank(val name: String = "", val lines: List<String> = emptyList()) {
    fun pick(random: Random = Random.Default): String? = lines.randomOrNull(random)
    fun json() = JSONObject().apply { put("name", name); put("lines", JSONArray(lines)) }

    companion object {
        fun read(data: JSONObject?): FortuneBank {
            val lines = data?.optJSONArray("lines") ?: return FortuneBank()
            return FortuneBank(data.optString("name"), (0 until lines.length()).map { lines.getString(it) })
        }

        // Bound both the import and each individual ticket. Reject invalid files before replacing the current list.
        fun import(name: String, input: InputStream): FortuneBank {
            val bytes = ByteArrayOutputStream()
            val buffer = ByteArray(4096)
            while (true) {
                val count = input.read(buffer)
                if (count < 0) break
                require(bytes.size() + count <= 256 * 1024)
                bytes.write(buffer, 0, count)
            }
            val text = Charsets.UTF_8.newDecoder().decode(ByteBuffer.wrap(bytes.toByteArray())).toString()
            val lines = text.removePrefix("\uFEFF").lineSequence().map(String::trim).filter(String::isNotEmpty).toList()
            require(lines.isNotEmpty() && lines.all { line ->
                line.length <= 320 && line.none { it.isISOControl() && it != '\t' }
            })
            return FortuneBank(name, lines)
        }
    }
}
