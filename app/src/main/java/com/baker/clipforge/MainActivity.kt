package com.baker.clipforge

import android.app.UiModeManager
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.SystemBarStyle
import androidx.compose.material3.Surface
import androidx.compose.runtime.key
import androidx.lifecycle.viewmodel.compose.viewModel

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (Build.VERSION.SDK_INT >= 31) {
            getSystemService(UiModeManager::class.java).setApplicationNightMode(UiModeManager.MODE_NIGHT_YES)
        }
        val bars = SystemBarStyle.dark(android.graphics.Color.BLACK)
        enableEdgeToEdge(bars, bars)
        setContent {
            ClipForgeTheme {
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
