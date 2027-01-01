package com.baker.clipforge

import android.graphics.Bitmap
import android.net.Uri
import android.os.SystemClock
import android.util.Log
import androidx.lifecycle.ViewModelProvider
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.uiautomator.By
import androidx.test.uiautomator.UiDevice
import androidx.test.uiautomator.Until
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
        val arabic = asset("arabic.mp4")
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
            ui { vm.message = null }
            val device = UiDevice.getInstance(instrumentation)
            device.wait(Until.findObject(By.text("Captions")), 5000)!!.click()
            shoot("9a-captions-sheet")
            device.pressBack()
            SystemClock.sleep(800)
            // Cutting away the first three seconds should bring the later captions forward with their video.
            ui {
                vm.split(3000)
                vm.selectedId = vm.project.clips.first().id
                vm.deleteSelected()
            }
            ui {
                val first = vm.project.captions.first()
                Log.i("AiTest", "after cut: ${vm.project.captions.joinToString(" | ") { "${it.startMs} ${it.text}" }}")
                assertTrue("Captions did not follow the cut: ${first.startMs} ${first.text}", first.startMs in 200..900 && first.text.startsWith("Today"))
            }
            shoot("9c-after-cut")
            ui { vm.undo(); vm.undo() }
            ui { assertTrue("Undo lost captions", vm.project.captions.first().text.startsWith("Hello")) }
            ui { vm.export() }
            waitUntil("Export", 5) { !vm.exporting }
            var saved: Uri? = null
            ui { saved = vm.exported; vm.exported = null }
            assertNotNull("Export with captions failed", saved)
            app.contentResolver.openInputStream(saved!!)!!.use { input ->
                File(shots, "captioned.mp4").outputStream().use { input.copyTo(it) }
            }
            ui { vm.closeDraft() }

            // Arabic is reported and pictured; a synthetic voice is too rough to hold to exact words.
            ui { vm.newDraft(listOf(arabic)) }
            waitUntil("Import", 1) { vm.project.clips.isNotEmpty() }
            ui { vm.generateCaptions(SpeechLanguage.ARABIC, SpeechModel.BETTER) }
            waitUntil("Arabic captions", 25) { vm.working == null }
            var spoken = ""
            ui { spoken = vm.project.captions.joinToString(" | ") { it.text } }
            Log.i("AiTest", "arabic: $spoken")
            assertTrue("No Arabic text: $spoken", spoken.any { it in '\u0600'..'\u06FF' })
            ui { vm.export() }
            waitUntil("Arabic export", 5) { !vm.exporting }
            var arabicSaved: Uri? = null
            ui { arabicSaved = vm.exported; vm.exported = null }
            app.contentResolver.openInputStream(arabicSaved!!)!!.use { input ->
                File(shots, "arabic.mp4").outputStream().use { input.copyTo(it) }
            }
            ui { vm.closeDraft() }

            // The same Arabic, as English captions. What it says is reported, for a person to judge.
            ui { vm.newDraft(listOf(arabic)) }
            waitUntil("Import", 1) { vm.project.clips.isNotEmpty() }
            ui { vm.generateCaptions(SpeechLanguage.ARABIC, SpeechModel.BETTER, translate = true) }
            waitUntil("Translation", 25) { vm.working == null }
            var english = ""
            ui { english = vm.project.captions.joinToString(" | ") { "${it.startMs}-${it.endMs} ${it.text}" } }
            Log.i("AiTest", "translated: $english")
            assertTrue("No English text: $english", english.any { it in 'a'..'z' } && english.none { it in '\u0600'..'\u06FF' })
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
