package com.kingzcheung.xime.password

import android.os.Bundle
import androidx.activity.ComponentActivity
import com.kingzcheung.xime.ui.settings.PasswordSettingsContent

class BitwardenProviderSettingsActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setVaultContent { PasswordSettingsContent(onBack = { finish() }) }
    }
}
