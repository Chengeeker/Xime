package com.kingzcheung.xime.viewmodel

import android.app.Application
import androidx.lifecycle.AndroidViewModel
import com.kingzcheung.xime.settings.SettingsPreferences
import com.kingzcheung.xime.settings.KeycapAppearance
import com.kingzcheung.xime.ui.theme.GboardStyle
import com.kingzcheung.xime.ui.theme.KeyboardColorScheme
import com.kingzcheung.xime.ui.theme.KeyboardThemes
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update

data class ThemeUiState(
    val darkMode: Int = 0,
    val colorTheme: String = "lavender_purple",
    val keycaps: KeycapAppearance = KeycapAppearance(),
    val glassStrength: Int = SettingsPreferences.DEFAULT_GLASS_STRENGTH,
    val colorThemes: List<KeyboardColorScheme> = KeyboardThemes.themes,
)

class ThemeSettingsViewModel(application: Application) : AndroidViewModel(application) {
    private val context = application.applicationContext
    
    private val _uiState = MutableStateFlow(ThemeUiState(
        darkMode = SettingsPreferences.getDarkMode(context),
        keycaps = SettingsPreferences.getKeycaps(context),
        glassStrength = SettingsPreferences.getGlassStrength(context),
        colorTheme = GboardStyle.canonicalThemeId(SettingsPreferences.getKeyboardTheme(context)),
    ))
    val uiState: StateFlow<ThemeUiState> = _uiState.asStateFlow()
    
    fun setDarkMode(mode: Int) {
        SettingsPreferences.setDarkMode(context, mode)
        _uiState.update { it.copy(darkMode = mode) }
    }
    
    fun applyAppearance(themeId: String, keycaps: KeycapAppearance, glassStrength: Int) {
        val canonicalThemeId = GboardStyle.canonicalThemeId(themeId)
        SettingsPreferences.setKeyboardAppearance(context, canonicalThemeId, keycaps, glassStrength)
        _uiState.update { it.copy(colorTheme = canonicalThemeId, keycaps = keycaps, glassStrength = glassStrength) }
    }
}
