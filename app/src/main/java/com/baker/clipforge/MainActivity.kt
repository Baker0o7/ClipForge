package com.baker.clipforge

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.SystemBarStyle
import androidx.compose.material3.Surface
import androidx.compose.runtime.key
import androidx.compose.runtime.SideEffect
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.ui.Modifier
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewmodel.compose.viewModel

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val appearance = Appearance(this)
        appearance.applyNightMode()
        // Back to the draft that was open, if Android closed the app to free memory.
        val open = savedInstanceState?.getLong(DRAFT, 0) ?: 0
        val model = ViewModelProvider(this)[EditorViewModel::class.java]
        if (open != 0L && model.draftId == null) model.openDraft(open)
        enableEdgeToEdge()
        setContent {
            val vm: EditorViewModel = viewModel()
            val id = vm.draftId
            val dark = id != null || when (appearance.mode) {
                ThemeMode.SYSTEM -> isSystemInDarkTheme()
                ThemeMode.LIGHT -> false
                ThemeMode.DARK -> true
            }
            // Keeps the clock and battery readable against whatever is behind them.
            SideEffect {
                val clear = android.graphics.Color.TRANSPARENT
                val bars = if (dark) SystemBarStyle.dark(clear) else SystemBarStyle.light(clear, clear)
                enableEdgeToEdge(bars, bars)
            }
            ClipForgeTheme(dark, appearance.wallpaper) {
                Surface(Modifier.fillMaxSize()) {
                    when (id) {
                        null -> HomeScreen(vm, appearance)
                        // A fresh editor, with fresh players, for each draft.
                        else -> key(id) { EditorScreen(vm) }
                    }
                }
            }
        }
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putLong(DRAFT, ViewModelProvider(this)[EditorViewModel::class.java].draftId ?: 0)
    }

    private companion object {
        const val DRAFT = "draft"
    }
}
