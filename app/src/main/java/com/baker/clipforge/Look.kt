package com.baker.clipforge

import android.app.UiModeManager
import android.content.Context
import android.os.Build
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue

enum class ThemeMode(val label: String) { SYSTEM("System"), LIGHT("Light"), DARK("Dark") }

/** How the app looks, as chosen on the home screen. */
class Appearance(private val context: Context) {
    private val saved = context.getSharedPreferences("appearance", Context.MODE_PRIVATE)

    var mode by mutableStateOf(
        ThemeMode.entries.find { it.name == saved.getString("mode", null) } ?: ThemeMode.SYSTEM
    )
        private set

    /** Material You: colours taken from the phone's wallpaper, on Android 12 and later. */
    var wallpaper by mutableStateOf(saved.getBoolean("wallpaper", true))
        private set

    fun choose(mode: ThemeMode = this.mode, wallpaper: Boolean = this.wallpaper) {
        this.mode = mode
        this.wallpaper = wallpaper
        saved.edit().putString("mode", mode.name).putBoolean("wallpaper", wallpaper).apply()
        applyNightMode()
    }

    /** Tells the system too, so that the launch screen matches. */
    fun applyNightMode() {
        if (Build.VERSION.SDK_INT < 31) return
        context.getSystemService(UiModeManager::class.java).setApplicationNightMode(
            when (mode) {
                ThemeMode.SYSTEM -> UiModeManager.MODE_NIGHT_AUTO
                ThemeMode.LIGHT -> UiModeManager.MODE_NIGHT_NO
                ThemeMode.DARK -> UiModeManager.MODE_NIGHT_YES
            }
        )
    }
}
