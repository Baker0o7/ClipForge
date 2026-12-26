package com.baker.clipforge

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

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val bars = SystemBarStyle.dark(android.graphics.Color.BLACK)
        enableEdgeToEdge(bars, bars)
        setContent {
            MaterialTheme(darkColorScheme(primary = Color(0xFFFF8A3D), background = Color.Black, surface = Color.Black)) {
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
