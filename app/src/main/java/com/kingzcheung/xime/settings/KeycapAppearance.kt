package com.kingzcheung.xime.settings

import androidx.annotation.StringRes
import com.kingzcheung.xime.R

enum class KeycapStyle(val id: String, @StringRes val label: Int) {
    AUTO("auto", R.string.keycaps_auto),
    CLASSIC("classic", R.string.keycaps_classic),
    ROUND("round", R.string.keycaps_round),
    RAISED("raised", R.string.keycaps_raised),
    BARE("bare", R.string.keycaps_bare);

    companion object {
        fun fromId(id: String?) = entries.firstOrNull { it.id == id } ?: AUTO
    }
}

data class KeycapAppearance(
    val style: KeycapStyle = KeycapStyle.AUTO,
    val radius: Int = DEFAULT_RADIUS,
) {
    companion object {
        const val DEFAULT_RADIUS = -1
        const val MAX_RADIUS = 24

        fun fromPrefs(styleId: String?, radius: Int) = KeycapAppearance(
            KeycapStyle.fromId(styleId),
            radius.takeIf { it in 0..MAX_RADIUS } ?: DEFAULT_RADIUS,
        )
    }
}
