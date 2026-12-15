package com.polyrythm

import android.content.Intent
import android.graphics.Color
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.viewModels
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import com.polyrythm.engine.ColorMode
import com.polyrythm.ui.controls.MainScreen
import com.polyrythm.ui.controls.SequencerViewModel
import com.polyrythm.ui.theme.PolyrythmTheme

class MainActivity : ComponentActivity() {
    private val viewModel: SequencerViewModel by viewModels()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val sharedText = if (intent?.action == Intent.ACTION_SEND && intent.type == "text/plain") {
            intent.getStringExtra(Intent.EXTRA_TEXT)
        } else null

        setContent {
            val settings by viewModel.settings.collectAsState()
            val isDark = when (settings.colorMode) {
                ColorMode.SYSTEM -> isSystemInDarkTheme()
                ColorMode.LIGHT -> false
                ColorMode.DARK -> true
            }
            LaunchedEffect(isDark) {
                if (isDark) {
                    enableEdgeToEdge(
                        statusBarStyle = SystemBarStyle.dark(Color.parseColor("#121417")),
                        navigationBarStyle = SystemBarStyle.dark(Color.parseColor("#121417"))
                    )
                } else {
                    enableEdgeToEdge(
                        statusBarStyle = SystemBarStyle.light(
                            Color.parseColor("#F4F1EA"),
                            Color.parseColor("#F4F1EA")
                        ),
                        navigationBarStyle = SystemBarStyle.light(
                            Color.parseColor("#F4F1EA"),
                            Color.parseColor("#F4F1EA")
                        )
                    )
                }
            }
            PolyrythmTheme(colorMode = settings.colorMode) {
                MainScreen(vm = viewModel, incomingImportText = sharedText)
            }
        }
    }
}
