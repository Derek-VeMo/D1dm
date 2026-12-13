package com.example

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.runtime.getValue
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.domain.model.ThemeMode
import com.example.ui.navigation.D1dmAppRoot
import com.example.ui.theme.D1dmTheme

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()

        val container = (application as D1dmApplication).container

        setContent {
            val settings by container.settingsRepository.settings
                .collectAsStateWithLifecycle(
                    initialValue = com.example.domain.model.AppSettings(themeMode = ThemeMode.SYSTEM)
                )

            D1dmTheme(themeMode = settings.themeMode) {
                D1dmAppRoot(container = container)
            }
        }
    }
}
