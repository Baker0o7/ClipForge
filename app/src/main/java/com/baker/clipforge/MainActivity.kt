package com.baker.clipforge

import android.app.UiModeManager
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.SystemBarStyle
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.key
import androidx.compose.ui.graphics.Color
import androidx.lifecycle.viewmodel.compose.viewModel

private val Orange = Color(0xFFFF8A3D)
private val Panel = Color(0xFF1C1C1E)

/** One accent on black and neutral greys, replacing Material's purple defaults. */
private val Colors = darkColorScheme(
    primary = Orange,
    onPrimary = Color.Black,
    secondaryContainer = Orange,
    onSecondaryContainer = Color.Black,
    background = Color.Black,
    surface = Color.Black,
    surfaceVariant = Color(0xFF2C2C2E),
    surfaceContainerLow = Panel,
    surfaceContainer = Panel,
    surfaceContainerHigh = Panel,
    surfaceContainerHighest = Color(0xFF2C2C2E),
)

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (Build.VERSION.SDK_INT >= 31) {
            getSystemService(UiModeManager::class.java).setApplicationNightMode(UiModeManager.MODE_NIGHT_YES)
        }
        val bars = SystemBarStyle.dark(android.graphics.Color.BLACK)
        enableEdgeToEdge(bars, bars)
        setContent {
            MaterialTheme(Colors) {
                Surface {
                    val vm: EditorViewModel = viewModel()
                    when (val id = vm.draftId) {
                        null -> HomeScreen(vm)
                        // A fresh editor, with fresh players, for each draft.
                        else -> key(id) { EditorScreen(vm) }
                    }
                }
            }
        }
    }
}
