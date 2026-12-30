package com.baker.clipforge

import android.app.Application
import android.os.Build
import java.io.File

/** Keeps a note of a crash, so that it can be shared the next time the app opens. */
class App : Application() {
    override fun onCreate() {
        super.onCreate()
        val before = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { thread, error ->
            runCatching {
                val version = packageManager.getPackageInfo(packageName, 0).versionName
                crashFile(this).writeText(
                    "ClipForge $version on ${Build.MANUFACTURER} ${Build.MODEL}, Android ${Build.VERSION.RELEASE}\n\n" +
                        error.stackTraceToString().take(20_000)
                )
            }
            before?.uncaughtException(thread, error)
        }
    }

    companion object {
        fun crashFile(context: android.content.Context) = File(context.filesDir, "last-crash.txt")
    }
}
