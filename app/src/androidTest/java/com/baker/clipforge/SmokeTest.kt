package com.baker.clipforge

import android.graphics.Bitmap
import android.net.Uri
import android.os.SystemClock
import android.util.Log
import androidx.lifecycle.ViewModelProvider
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.assertNotNull
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

/** Drives the real app on a virtual phone: imports a clip, edits it, takes pictures and exports. */
@RunWith(AndroidJUnit4::class)
class SmokeTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val app = instrumentation.targetContext
    private val shots = File(app.getExternalFilesDir(null), "shots").apply { mkdirs() }

    private fun shoot(name: String) {
        SystemClock.sleep(2500)
        val image = instrumentation.uiAutomation.takeScreenshot() ?: return
        File(shots, "$name.png").outputStream().use { image.compress(Bitmap.CompressFormat.PNG, 90, it) }
    }

    @Test
    fun editAndExport() {
        val video = File(app.filesDir, "sample.mp4")
        instrumentation.context.assets.open("sample.mp4").use { input ->
            video.outputStream().use { input.copyTo(it) }
        }
        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            lateinit var vm: EditorViewModel
            fun ui(block: () -> Unit) = scenario.onActivity { block() }
            scenario.onActivity { vm = ViewModelProvider(it)[EditorViewModel::class.java] }

            shoot("1-home")
            ui { vm.newDraft(listOf(Uri.fromFile(video), Uri.fromFile(video))) }
            shoot("2-editor")
            ui {
                vm.edit {
                    it.copy(texts = listOf(TextItem(90, "Hello Mambrui", -1, 0.09f, y = 0.3f, boxed = true)))
                }
                vm.selectedId = vm.project.clips.first().id
            }
            shoot("3-clip-selected")
            ui { vm.updateSelected { it.copy(fx = VideoFx.GLITCH, speed = 2f) } }
            ui { vm.edit { it.copy(enhance = true, filter = Filter.SEPIA, fades = true) } }
            shoot("4-effects")
            ui { vm.selectedId = null }
            ui { vm.export() }
            val deadline = SystemClock.elapsedRealtime() + 240_000
            var done = false
            while (!done && SystemClock.elapsedRealtime() < deadline) {
                SystemClock.sleep(1000)
                ui { done = !vm.exporting }
            }
            ui { Log.i("SmokeTest", "export message=${vm.message} uri=${vm.exported}") }
            shoot("5-exported")
            var saved: Uri? = null
            ui { saved = vm.exported }
            saved?.let { uri ->
                app.contentResolver.openInputStream(uri)!!.use { input ->
                    File(shots, "export.mp4").outputStream().use { input.copyTo(it) }
                }
            }
            assertNotNull("Export did not finish", saved)
            ui { vm.exported = null; vm.closeDraft() }
            shoot("6-drafts")
        }
    }
}
