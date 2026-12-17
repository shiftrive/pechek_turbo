package pechek.turbo.poster

import org.json.JSONArray
import org.json.JSONObject

internal fun PosterSettings.toJson() = JSONObject().apply {
    put("source", source.name)
    put("title", title)
    put("lines", JSONArray(lines))
    put("font", font.name)
    put("layout", layout.name)
    put("heads", headsOnly)
    put("height", titleHeight)
    put("size", subjectSize)
    put("position", position)
    put("pitch", pitch)
    put("outline", outline)
    put("shadow", shadow)
    put("brush", brush)
    put("wear", wear)
}

internal fun readPoster(data: JSONObject?): PosterSettings {
    val defaults = PosterSettings()
    if (data == null) return defaults
    val array = data.optJSONArray("lines")
    val lines = if (array == null) emptyList() else (0 until minOf(array.length(), PosterSettings.MAX_LINES))
        .map { array.optString(it).trim() }.filter { it.length in 1..PosterSettings.MAX_TITLE }
    return PosterSettings(
        source = HeadlineSource.entries.find { it.name == data.optString("source") } ?: defaults.source,
        title = data.optString("title").take(PosterSettings.MAX_TITLE),
        lines = lines,
        font = PosterFont.entries.find { it.name == data.optString("font") } ?: defaults.font,
        layout = PosterLayout.entries.find { it.name == data.optString("layout") } ?: defaults.layout,
        headsOnly = data.optBoolean("heads"),
        titleHeight = data.optInt("height", defaults.titleHeight).coerceIn(18, 75),
        subjectSize = data.optInt("size", defaults.subjectSize).coerceIn(35, 100),
        position = data.optInt("position", defaults.position).coerceIn(0, 100),
        pitch = data.optInt("pitch", defaults.pitch).coerceIn(2, 12),
        outline = data.optInt("outline", defaults.outline).coerceIn(0, 10),
        shadow = data.optInt("shadow", defaults.shadow).coerceIn(0, 20),
        brush = data.optInt("brush", defaults.brush).coerceIn(0, 75),
        wear = data.optInt("wear", defaults.wear).coerceIn(0, 75),
    )
}
