package pechek.turbo.settings

import android.content.Context
import androidx.datastore.core.handlers.ReplaceFileCorruptionHandler
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.emptyPreferences
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import kotlinx.coroutines.delay
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.retryWhen
import pechek.turbo.receipt.ReceiptLayout
import pechek.turbo.receipt.FortuneBank
import pechek.turbo.poster.PosterSettings
import pechek.turbo.poster.readPoster
import pechek.turbo.poster.toJson
import org.json.JSONArray
import org.json.JSONObject
import pechek.turbo.imageprocessing.AsciiAlphabet
import pechek.turbo.imageprocessing.DitherAlgorithm
import pechek.turbo.imageprocessing.PrintPreset
import pechek.turbo.imageprocessing.ProcessingSettings
import pechek.turbo.printer.PrinterProfile
import java.io.IOException

enum class PhotoAspect(val label: String, val width: Int, val height: Int) {
    PORTRAIT("3:4", 3, 4), SQUARE("1:1", 1, 1), TALL("9:16", 9, 16),
    LANDSCAPE("4:3", 4, 3), WIDE("16:9", 16, 9)
}
enum class CaptureResolution(val label: String, val edge: Int) {
    STANDARD("1280 px", 1280), HIGH("2048 px", 2048)
}
enum class AppLanguage { SYSTEM, RUSSIAN, ENGLISH }
enum class AppTheme { ORIGINAL, SYSTEM, LIGHT }

data class CameraSettings(
    val mirrorPreview: Boolean = true,
    val mirrorPhoto: Boolean = true,
    val aspect: PhotoAspect = PhotoAspect.PORTRAIT,
    val resolution: CaptureResolution = CaptureResolution.STANDARD,
    val timer: Int = 0,
    val printPreview: Boolean = false,
)

data class StyleSettings(
    val filter: ProcessingSettings,
    val invert: Boolean = false,
    val fontDots: Int = 18,
    val gapDots: Int = 5,
    val poster: PosterSettings = PosterSettings(),
) {
    fun toJson() = JSONObject().apply {
        put("brightness", filter.brightness.toDouble()); put("contrast", filter.contrast.toDouble())
        put("gamma", filter.gamma.toDouble()); put("threshold", filter.threshold.toDouble())
        if (filter.algorithm == DitherAlgorithm.ASCII) {
            put("asciiScale", filter.asciiScale)
            put("asciiContours", filter.asciiContours.toDouble())
            put("asciiAlphabet", filter.asciiAlphabet.name)
        }
        if (poster != PosterSettings()) put("poster", poster.toJson())
        put("invert", invert)
        put("font", fontDots); put("gap", gapDots)
    }

    companion object {
        fun fromJson(json: JSONObject, preset: PrintPreset) = with(json) {
            val defaults = preset.defaults
            StyleSettings(
                defaults.copy(
                    asciiScale = optInt("asciiScale", defaults.asciiScale).coerceIn(1, 3),
                    asciiContours = optDouble("asciiContours", defaults.asciiContours.toDouble()).toFloat().coerceIn(0f, 2f),
                    asciiAlphabet = AsciiAlphabet.entries.find { it.name == optString("asciiAlphabet") } ?: defaults.asciiAlphabet,
                    brightness = optDouble("brightness", defaults.brightness.toDouble()).toFloat(),
                    contrast = optDouble("contrast", defaults.contrast.toDouble()).toFloat(),
                    gamma = optDouble("gamma", defaults.gamma.toDouble()).toFloat(),
                    threshold = optDouble("threshold", defaults.threshold.toDouble()).toFloat(),
                ),
                optBoolean("invert"), optInt("font", 18).coerceIn(10, 36), optInt("gap", 5).coerceIn(0, 24),
                readPoster(optJSONObject("poster")),
            )
        }
    }
}

data class StyleSlot(val preset: PrintPreset, val style: StyleSettings)

const val SLOT_COUNT = 15

data class BoothSettings(
    val preset: PrintPreset = PrintPreset.RECEIPT,
    val styles: Map<PrintPreset, StyleSettings> = emptyMap(),
    val profiles: List<PrinterProfile> = emptyList(),
    val activeId: String? = null,
    val camera: CameraSettings = CameraSettings(),
    val language: AppLanguage = AppLanguage.SYSTEM,
    val theme: AppTheme = AppTheme.ORIGINAL,
    val receipt: ReceiptLayout = ReceiptLayout(),
    val fortunes: FortuneBank = FortuneBank(),
    val slots: Map<Int, StyleSlot> = emptyMap(),
    val activeSlot: Int? = null,
    val useNewYear: Boolean = false,
) {
    val activeFortunes get() = if (useNewYear) FortuneBank.newYear else fortunes
    val style get() = styles[preset] ?: StyleSettings(preset.defaults)
    val printer get() = profiles.find { it.id == activeId }

    fun saveSlot(index: Int): BoothSettings {
        require(index in 1..SLOT_COUNT)
        return copy(slots = slots + (index to StyleSlot(preset, style)), activeSlot = index)
    }

    fun applySlot(index: Int): BoothSettings {
        val slot = slots[index] ?: return this
        return copy(preset = slot.preset, styles = styles + (slot.preset to slot.style), activeSlot = index)
    }

    fun saveProfile(profile: PrinterProfile): BoothSettings {
        profile.validate()
        val updated = profiles.map {
            when {
                it.id != profile.id -> it
                it.samePrintSetup(profile) -> profile
                else -> profile.copy(confirmedSample = "")
            }
        }
        return copy(
            profiles = if (updated.any { it.id == profile.id }) updated else updated + profile,
            activeId = activeId ?: profile.id,
        )
    }

    private fun toJson() = JSONObject().apply {
        put("receipt", receipt.json()); put("fortunes", fortunes.json())
        put("newYear", useNewYear)
        put("selectedSlot", activeSlot)
        put("slots", JSONObject().apply {
            slots.forEach { (index, slot) -> put(index.toString(), slot.style.toJson().put("preset", slot.preset.id)) }
        })
        put("preset", preset.id)
        put("styles", JSONObject().apply { styles.forEach { (preset, style) -> put(preset.id, style.toJson()) } })
        put("profiles", JSONArray().apply { profiles.forEach { put(it.toJson()) } })
        put("active", activeId)
        put("camera", JSONObject().apply {
            put("printPreview", camera.printPreview)
            put("previewMirror", camera.mirrorPreview); put("photoMirror", camera.mirrorPhoto)
            put("aspect", camera.aspect.name); put("resolution", camera.resolution.name); put("timer", camera.timer)
        })
        put("language", language.name); put("theme", theme.name)
    }

    internal fun encode(): String = toJson().toString()

    companion object {
        internal fun decode(value: String?): BoothSettings {
            val json = runCatching { JSONObject(value ?: "{}") }.getOrElse { JSONObject() }
            val styles = json.optJSONObject("styles")
            val profiles = json.optJSONArray("profiles") ?: JSONArray()
            val camera = json.optJSONObject("camera") ?: JSONObject()
            val saved = json.optJSONObject("slots")
            val slots = (1..SLOT_COUNT).mapNotNull { index ->
                val data = saved?.optJSONObject(index.toString()) ?: return@mapNotNull null
                val preset = PrintPreset.entries.find { it.id == data.optString("preset") } ?: return@mapNotNull null
                runCatching { index to StyleSlot(preset, StyleSettings.fromJson(data, preset)) }.getOrNull()
            }.toMap()
            return BoothSettings(
                useNewYear = json.optBoolean("newYear"),
                slots = slots, activeSlot = json.optInt("selectedSlot").takeIf { it in slots },
                receipt = ReceiptLayout.read(json.optJSONObject("receipt")),
                fortunes = FortuneBank.read(json.optJSONObject("fortunes")),
                preset = PrintPreset.fromId(json.optString("preset")),
                styles = PrintPreset.entries.mapNotNull { preset ->
                    val entry = styles?.optJSONObject(preset.id) ?: return@mapNotNull null
                    runCatching { preset to StyleSettings.fromJson(entry, preset) }.getOrNull()
                }.toMap(),
                profiles = (0 until profiles.length()).mapNotNull { index ->
                    runCatching { PrinterProfile.fromJson(profiles.getJSONObject(index)) }.getOrNull()
                },
                activeId = json.optString("active").takeIf { it.isNotEmpty() },
                camera = CameraSettings(
                    printPreview = camera.optBoolean("printPreview", false),
                    mirrorPreview = camera.optBoolean("previewMirror", true),
                    mirrorPhoto = camera.optBoolean("photoMirror", true),
                    aspect = enumValue(camera.optString("aspect"), PhotoAspect.PORTRAIT),
                    resolution = enumValue(camera.optString("resolution"), CaptureResolution.STANDARD),
                    timer = camera.optInt("timer").takeIf { it in listOf(0, 3, 5, 10) } ?: 0,
                ),
                language = enumValue(json.optString("language"), AppLanguage.SYSTEM),
                theme = enumValue(json.optString("theme"), AppTheme.ORIGINAL),
            )
        }

        private inline fun <reified E : Enum<E>> enumValue(value: String, default: E): E =
            enumValues<E>().firstOrNull { it.name == value } ?: default
    }
}

private val Context.boothDataStore by preferencesDataStore("booth", ReplaceFileCorruptionHandler { emptyPreferences() })

class SettingsRepository(context: Context) {
    private val store = context.boothDataStore
    private val key = stringPreferencesKey("config")
    val settings = store.data.map { prefs ->
        // Warm the bundled list off the UI thread, retaining the owner's imported bank.
        BoothSettings.decode(prefs[key]).also { if (it.useNewYear) it.activeFortunes.sequence }
    }.flowOn(Dispatchers.IO).retryWhen { error, _ ->
        if (error is IOException) {
            emit(BoothSettings())
            delay(2000)
            true
        } else false
    }

    suspend fun update(change: (BoothSettings) -> BoothSettings) {
        store.edit { it[key] = change(BoothSettings.decode(it[key])).encode() }
    }
}
