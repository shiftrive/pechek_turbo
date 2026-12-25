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
import pechek.core.settings.StyleCollection
import pechek.core.settings.StyleSettings
import pechek.core.settings.StyleSlot
import org.json.JSONArray
import org.json.JSONObject
import pechek.core.imageprocessing.PrintPreset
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
    private val collection get() = StyleCollection(preset, styles, slots, activeSlot)
    val style get() = collection.style
    val printer get() = profiles.find { it.id == activeId }

    private fun withStyles(value: StyleCollection) = copy(
        preset = value.preset, styles = value.styles, slots = value.slots, activeSlot = value.activeSlot,
    )
    fun saveSlot(index: Int) = withStyles(collection.saveSlot(index))
    fun applySlot(index: Int) = withStyles(collection.applySlot(index))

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
        collection.writeInto(this)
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
            val collection = StyleCollection.read(json)
            val profiles = json.optJSONArray("profiles") ?: JSONArray()
            val camera = json.optJSONObject("camera") ?: JSONObject()
            return BoothSettings(
                useNewYear = json.optBoolean("newYear"),
                slots = collection.slots, activeSlot = collection.activeSlot,
                receipt = ReceiptLayout.read(json.optJSONObject("receipt")),
                fortunes = FortuneBank.read(json.optJSONObject("fortunes")),
                preset = collection.preset, styles = collection.styles,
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
