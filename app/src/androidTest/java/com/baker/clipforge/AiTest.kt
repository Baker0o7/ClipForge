package com.baker.clipforge

import android.graphics.Bitmap
import android.net.Uri
import android.os.SystemClock
import android.util.Log
import androidx.lifecycle.ViewModelProvider
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

/** Runs the real speech model and face detector on a virtual phone. */
@RunWith(AndroidJUnit4::class)
class AiTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val app = instrumentation.targetContext
    private val shots = File(app.getExternalFilesDir(null), "shots").apply { mkdirs() }

    private fun shoot(name: String) {
        SystemClock.sleep(2500)
        val image = instrumentation.uiAutomation.takeScreenshot() ?: return
        File(shots, "$name.png").outputStream().use { image.compress(Bitmap.CompressFormat.PNG, 90, it) }
    }

    private fun asset(name: String): Uri {
        val file = File(app.filesDir, name)
        instrumentation.context.assets.open(name).use { input -> file.outputStream().use { input.copyTo(it) } }
        return Uri.fromFile(file)
    }

    @Test
    fun captionsAndReframe() {
        val speech = asset("speech.mp4")
        val face = asset("face.mp4")
        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            lateinit var vm: EditorViewModel
            fun ui(block: () -> Unit) = scenario.onActivity { block() }
            scenario.onActivity { vm = ViewModelProvider(it)[EditorViewModel::class.java] }
            fun waitUntil(what: String, minutes: Int, done: () -> Boolean) {
                val deadline = SystemClock.elapsedRealtime() + minutes * 60_000L
                var finished = false
                while (!finished && SystemClock.elapsedRealtime() < deadline) {
                    SystemClock.sleep(1000)
                    ui { finished = done() }
                }
                assertTrue("$what did not finish", finished)
            }

            ui { vm.newDraft(listOf(speech)) }
            waitUntil("Import", 1) { vm.project.clips.isNotEmpty() }
            val began = SystemClock.elapsedRealtime()
            ui { vm.generateCaptions(SpeechLanguage.ENGLISH, SpeechModel.FAST) }
            waitUntil("Captions", 15) { vm.working == null }
            var text = ""
            ui {
                text = vm.project.captions.joinToString(" | ") { "${it.startMs}-${it.endMs} ${it.text}" }
                Log.i("AiTest", "captions took ${(SystemClock.elapsedRealtime() - began) / 1000}s message=${vm.message}")
            }
            Log.i("AiTest", "captions: $text")
            assertTrue("Speech not recognised: $text", listOf("welcome", "beach", "everyone").any { it in text.lowercase() })
            ui { File(shots, "captions.srt").writeText(srt(vm.project.captions)) }
            assertNotNull("SRT was not saved", saveSrt(app, vm.project.captions))
            shoot("9a-captions")
            ui { vm.export() }
            waitUntil("Export", 5) { !vm.exporting }
            var saved: Uri? = null
            ui { saved = vm.exported; vm.exported = null }
            assertNotNull("Export with captions failed", saved)
            app.contentResolver.openInputStream(saved!!)!!.use { input ->
                File(shots, "captioned.mp4").outputStream().use { input.copyTo(it) }
            }
            ui { vm.closeDraft() }

            ui { vm.newDraft(listOf(face)) }
            waitUntil("Import", 1) { vm.project.clips.isNotEmpty() }
            var original: Uri? = null
            ui { original = vm.project.clips.first().uri; vm.reframe(null) }
            waitUntil("Reframe", 8) { vm.working == null }
            var after: Uri? = null
            ui {
                after = vm.project.clips.first().uri
                Log.i("AiTest", "reframe message=${vm.message} ratio=${vm.project.ratio}")
            }
            assertNotEquals("Clip was not reframed", original, after)
            File(after!!.path!!).copyTo(File(shots, "reframed.mp4"), overwrite = true)
            shoot("9b-reframed")
            ui { vm.closeDraft() }
        }
    }
}
