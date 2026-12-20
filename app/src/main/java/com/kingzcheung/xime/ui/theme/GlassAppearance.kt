// Adapted from Lucent Player 9f29d73c. Copyright (c) 2026 Chengeeker. MIT, see assets/NOTICE.txt.
package com.kingzcheung.xime.ui.theme

import androidx.compose.runtime.Immutable
import org.json.JSONArray
import org.json.JSONObject

/** Optics shared by the lens preview and the app. Blur is measured in logical pixels. */
@Immutable
data class LucentGlass(
    val refraction: Int = 100,
    val dispersion: Int = 63,
    val blur: Float = 1f,
    val highlight: Int = 80,
) {
    init {
        require(refraction in 0..145 && dispersion in 0..250 && highlight in 0..200)
        require(blur in 0f..24f && (blur * 2f) % 1f == 0f)
    }
}

data class GlassPreset(val name: String, val glass: LucentGlass) {
    init { require(name == name.trim() && isValidName(name)) }

    val summary: String get() = with(glass) {
        val radius = blur.toString().removeSuffix(".0")
        "折射 $refraction% · 色散 $dispersion%\n模糊 $radius px · 高光 $highlight%"
    }

    companion object {
        const val MAX_COUNT = 20
        const val MAX_NAME_LENGTH = 20
        fun isValidName(raw: String): Boolean =
            raw.trim().length in 1..MAX_NAME_LENGTH &&
                raw.none { it.isISOControl() || it == '\u2028' || it == '\u2029' }
    }
}

private val defaultGlass = LucentGlass()

internal fun LucentGlass.fields() = mapOf<String, Number>(
    "glassRefraction" to refraction,
    "glassDispersion" to dispersion,
    "glassBlur" to blur.toDouble(),
    "glassHighlight" to highlight,
)

internal fun JSONObject.glassSettings() = LucentGlass(
    refraction = optInt("glassRefraction", defaultGlass.refraction),
    dispersion = optInt("glassDispersion", defaultGlass.dispersion),
    blur = optDouble("glassBlur", defaultGlass.blur.toDouble()).toFloat(),
    highlight = optInt("glassHighlight", defaultGlass.highlight),
)

// LucentGlass checks ranges and steps. Reject missing fields, strings and lossy conversions too.
internal fun JSONObject.validatedGlassSettings(): LucentGlass = glassSettings().also { value ->
    for ((key, number) in value.fields()) {
        require(opt(key) is Number && getDouble(key) == number.toDouble()) { "液态玻璃参数不正确" }
    }
}

internal fun JSONObject.glassPresets(): List<GlassPreset> {
    val items = optJSONArray("glassPresets") ?: return emptyList()
    val names = mutableSetOf<String>()
    return buildList {
        for (index in 0 until items.length()) {
            if (size == GlassPreset.MAX_COUNT) break
            val entry = items.optJSONObject(index) ?: continue
            val name = entry.opt("name") as? String ?: continue
            val preset = runCatching { GlassPreset(name, entry.validatedGlassSettings()) }.getOrNull() ?: continue
            if (names.add(name)) add(preset)
        }
    }
}

internal fun List<GlassPreset>.toGlassArray() = JSONArray().also { items ->
    for (preset in this) items.put(JSONObject(preset.glass.fields()).put("name", preset.name))
}

enum class GlassMode { FROSTED, CLASSIC, CUSTOM }

@Immutable
data class GlassAppearance(
    val mode: GlassMode = GlassMode.FROSTED,
    val accent: Int = BLUE,
    val custom: LucentGlass = LucentGlass(),
    val presets: List<GlassPreset> = emptyList(),
    val selectedPreset: String? = null,
) {
    init {
        require(accent in 0..0xFFFFFF)
        require(presets.size <= GlassPreset.MAX_COUNT && presets.distinctBy { it.name }.size == presets.size)
    }

    val activePreset: GlassPreset?
        get() = presets.firstOrNull { it.name == selectedPreset && it.glass == custom }

    fun encode(): String = JSONObject(custom.fields())
        .put("selectedPreset", activePreset?.name)
        .put("mode", mode.name)
        .put("accent", accent)
        .put("glassPresets", presets.toGlassArray())
        .toString()

    companion object {
        const val BLUE = 0x306FEC

        fun decode(raw: String?): GlassAppearance {
            if (raw.isNullOrBlank() || raw.length > 16_384) return GlassAppearance()
            return runCatching {
                val data = JSONObject(raw)
                val custom = runCatching { data.validatedGlassSettings() }.getOrDefault(defaultGlass)
                val presets = runCatching { data.glassPresets() }.getOrDefault(emptyList())
                GlassAppearance(
                    mode = GlassMode.entries.firstOrNull { it.name == data.optString("mode") } ?: GlassMode.FROSTED,
                    accent = data.optInt("accent", BLUE).takeIf { it in 0..0xFFFFFF } ?: BLUE,
                    custom = custom,
                    presets = presets,
                    selectedPreset = presets.firstOrNull {
                        it.name == data.optString("selectedPreset") && it.glass == custom
                    }?.name,
                )
            }.getOrDefault(GlassAppearance())
        }
    }
}
