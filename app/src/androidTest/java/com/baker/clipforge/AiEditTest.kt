package com.baker.clipforge

import android.graphics.Bitmap
import android.graphics.Color
import android.media.MediaMetadataRetriever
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
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

/** Cutting pauses, auto colour and cutting a person out of their background. */
@RunWith(AndroidJUnit4::class)
class AiEditTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val app = instrumentation.targetContext
    private val shots = File(app.getExternalFilesDir(null), "shots").apply { mkdirs() }
    private val device = UiDevice.getInstance(instrumentation)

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
    fun aiEditing() {
        val pauses = asset("pauses.mp4")
        val person = asset("person.mp4")
        val speech = asset("speech.mp4")
        val clicks = asset("clicks.wav")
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

            ui { vm.newDraft(listOf(pauses)) }
            waitUntil("Import", 1) { vm.project.clips.size == 1 }
            device.wait(Until.findObject(By.text("AI")), 5000)!!.click()
            shoot("a1-ai-panel")
            device.pressBack()
            ui { vm.removePauses(550) }
            waitUntil("Pauses", 3) { vm.working == null }
            ui {
                val lengths = vm.project.clips.map { it.outputMs }
                Log.i("AiEditTest", "pauses: $lengths message=${vm.message}")
                assertEquals("Pieces: $lengths", 3, lengths.size)
                assertTrue("Pieces: $lengths", lengths.all { it in 900..1700 })
                vm.undo()
                assertEquals(1, vm.project.clips.size)
                vm.closeDraft()
            }

            // Auto edit: talking, with captions.
            ui { vm.newDraft(listOf(pauses)) }
            waitUntil("Import", 1) { vm.project.clips.size == 1 }
            // The toolbar's own button, which needs no panel open first.
            SystemClock.sleep(1200)
            device.wait(Until.findObject(By.text("Auto edit")), 5000)!!.click()
            assertNotNull("No auto edit sheet", device.wait(Until.findObject(By.text("Highlights")), 8000))
            shoot("a5-auto-sheet")
            device.pressBack()
            SystemClock.sleep(800)
            ui { vm.autoEdit(AutoOptions(EditStyle.TALKING, captions = false, vertical = false)) }
            waitUntil("Talking", 5) { vm.working == null }
            assertNotNull("No Undo offered", device.wait(Until.findObject(By.text("Undo")), 5000))
            shoot("a6-auto-done")
            ui {
                val clips = vm.project.clips
                Log.i("AiEditTest", "talking: ${clips.map { it.outputMs to it.zoom }} message=${vm.message}")
                assertEquals(3, clips.size)
                assertTrue("No punch-in", clips[1].zoom > 1f && clips[0].zoom == 1f)
                vm.undo()
                assertEquals(1, vm.project.clips.size)
                assertTrue(vm.project.grade.isNeutral)
                vm.closeDraft()
            }
            ui { vm.newDraft(listOf(speech)) }
            waitUntil("Import", 1) { vm.project.clips.size == 1 }
            ui { vm.autoEdit(AutoOptions(EditStyle.TALKING, captions = true, vertical = false)) }
            waitUntil("Talking with captions", 15) { vm.working == null }
            ui {
                Log.i("AiEditTest", "captioned: ${vm.project.captions.joinToString(" | ") { it.text }} message=${vm.message}")
                assertTrue("No captions: ${vm.message}", vm.project.captions.isNotEmpty())
                // Cutting a caption line takes that stretch out of the video.
                val length = vm.project.durationMs
                val lines = vm.project.captions.size
                vm.cutCaption(vm.project.captions[1].id)
                Log.i("AiEditTest", "cut line: $length -> ${vm.project.durationMs} lines $lines -> ${vm.project.captions.size}")
                assertTrue("Nothing cut", vm.project.durationMs < length && vm.project.captions.size < lines)
                vm.undo()
                assertEquals(length, vm.project.durationMs)
                vm.closeDraft()
            }

            // Stumbles: fillers and restarts go, deliberate repeats stay.
            val said = listOf("So", "um", "I", "I", "went", "to", "the", "to", "the", "very", "very", "nice", "beach")
                .mapIndexed { i, w -> Word(w, i * 500L, i * 500L + 400) }
            val stumbles = findStumbles(said)
            assertEquals(listOf(500L..900L, 1000L..1500L, 2500L..3500L), stumbles)
            var pieceId = 100L
            val cut = removeStretches(listOf(Clip(1, pauses, 8000, 0, 8000)), stumbles) { pieceId++ }
            Log.i("AiEditTest", "stumbles cut: ${cut.map { it.startMs to it.endMs }}")
            assertEquals(listOf(0L to 500L, 900L to 1000L, 1500L to 2500L, 3500L to 8000L).filter { it.second - it.first >= MIN_CLIP_MS },
                cut.map { it.startMs to it.endMs })

            // Tidying as part of the auto edit, on speech with nothing to tidy.
            ui { vm.newDraft(listOf(speech)) }
            waitUntil("Import", 1) { vm.project.clips.size == 1 }
            ui { vm.autoEdit(AutoOptions(EditStyle.TALKING, captions = true, vertical = false, tidy = true)) }
            waitUntil("Tidy", 15) { vm.working == null }
            ui {
                assertTrue("No captions after tidying", vm.project.captions.isNotEmpty())
                vm.closeDraft()
            }

            // A punch-in aims at the face.
            ui { vm.newDraft(listOf(person, person)) }
            waitUntil("Import", 1) { vm.project.clips.size == 2 }
            lateinit var app: android.app.Application
            lateinit var clips: List<Clip>
            ui { app = vm.getApplication(); clips = vm.project.clips }
            // Off the main thread, as the app does it: the face detector refuses to be waited for there.
            val aimed = withPunchIns(app, clips, 9f / 16)
            Log.i("AiEditTest", "punch-in: ${aimed[1].zoom} ${aimed[1].panX} ${aimed[1].panY}")
            // This face is left of the middle and below it.
            assertTrue("Did not aim at the face", aimed[1].panX < 0f && aimed[1].panY > 0f)
            val scores = scoreClip(app, clips[0]) {}
            Log.i("AiEditTest", "face scores=${scores.values.toList()}")
            assertTrue("The face did not count", scores.values.all { it > 0.5f })
            ui { vm.closeDraft() }

            // Highlights cut to the beat of a click track, then exported.
            ui { vm.newDraft(listOf(speech, pauses, person)) }
            waitUntil("Import", 1) { vm.project.clips.size == 3 }
            ui { vm.setMusic(clicks); vm.autoEdit(AutoOptions(EditStyle.HIGHLIGHTS, captions = false, vertical = false, lengthMs = 10_000)) }
            waitUntil("Highlights", 6) { vm.working == null }
            ui {
                val p = vm.project
                Log.i("AiEditTest", "highlights: ${p.clips.map { it.outputMs }} total=${p.durationMs} message=${vm.message}")
                assertTrue("Too few shots", p.clips.size >= 3)
                assertTrue("Wrong length ${p.durationMs}", p.durationMs in 6000..14000)
                assertTrue("No transitions", p.clips.any { it.transition != Transition.NONE })
                assertTrue("Sound not muted for the music", p.originalMuted)
                vm.message = null
                vm.export()
            }
            waitUntil("Export", 8) { !vm.exporting }
            ui {
                val job = vm.jobs.last()
                Log.i("AiEditTest", "highlights export: ${job.state} ${job.detail}")
                assertNotNull("Export failed: ${job.detail}", job.uri)
                vm.exported = null
                vm.closeDraft()
            }

            // Cinematic, with the vertical crop as well.
            ui { vm.newDraft(listOf(person, speech)) }
            waitUntil("Import", 1) { vm.project.clips.size == 2 }
            ui { vm.autoEdit(AutoOptions(EditStyle.CINEMATIC, captions = false, vertical = true)) }
            waitUntil("Cinematic", 8) { vm.working == null }
            ui {
                Log.i("AiEditTest", "cinematic: ${vm.project.clips.map { it.outputMs }} message=${vm.message}")
                assertEquals(Transition.CROSSFADE, vm.project.clips[1].transition)
                assertEquals(GradePreset.FILM, vm.project.grade.preset)
                vm.closeDraft()
            }

            ui { vm.newDraft(listOf(person)) }
            waitUntil("Import", 1) { vm.project.clips.size == 1 }
            ui { vm.autoColor() }
            waitUntil("Auto colour", 3) { vm.working == null }
            var id = 0L
            ui {
                Log.i("AiEditTest", "curves=${vm.project.grade.curves} message=${vm.message}")
                assertTrue("Auto colour changed nothing", !vm.project.grade.isNeutral)
                vm.undo()
                id = vm.project.clips.first().id
                vm.selectedId = id
            }

            for ((name, backdrop) in listOf("blurred" to Backdrop.Blurred, "person" to Backdrop.Plain(Color.RED))) {
                ui { vm.message = null; vm.greenScreen(id, null, backdrop) }
                waitUntil("Cut-out", 8) { vm.working == null }
                ui {
                    val clip = vm.project.clips.first()
                    assertNotNull("Cut-out failed: ${vm.message}", clip.original)
                    File(clip.uri.path!!).copyTo(File(shots, "$name.mp4"), overwrite = true)
                }
            }
            // The wall above the portrait should now be red, and the face should not.
            val retriever = MediaMetadataRetriever()
            retriever.setDataSource(File(shots, "person.mp4").path)
            val frame = retriever.getFrameAtTime(1_000_000)!!
            retriever.release()
            fun at(x: Float, y: Float) = frame.getPixel((x * frame.width).toInt(), (y * frame.height).toInt())
            val wall = at(0.5f, 0.1f)
            val face = at(309f / 720, 729f / 1280)
            Log.i("AiEditTest", "wall=${Integer.toHexString(wall)} face=${Integer.toHexString(face)}")
            assertTrue("Background not replaced", Color.red(wall) > 180 && Color.green(wall) < 80 && Color.blue(wall) < 80)
            assertTrue("Face was removed", !(Color.red(face) > 180 && Color.green(face) < 80 && Color.blue(face) < 80))

            shoot("a2-background-done")
            ui { vm.selectedId = null }
            SystemClock.sleep(1000)
            device.wait(Until.findObject(By.text("AI")), 8000)!!.click()
            SystemClock.sleep(1200)
            device.wait(Until.findObject(By.text("Change background")), 5000)!!.click()
            assertNotNull("No background sheet", device.wait(Until.findObject(By.text("AI cut-out")), 8000))
            // The portrait has no green screen, so the cut-out is chosen and can blur.
            val blur = device.wait(Until.findObject(By.text("Blur")), 8000) ?: run {
                device.swipe(device.displayWidth / 2, device.displayHeight * 85 / 100, device.displayWidth / 2, device.displayHeight / 4, 20)
                device.wait(Until.findObject(By.text("Blur")), 8000)
            }
            shoot("a3-background-sheet")
            assertNotNull("No Blur choice", blur)
            blur!!.click()
            shoot("a4-background-blur")
            device.pressBack()
            SystemClock.sleep(800)
            ui { vm.selectedId = null; vm.closeDraft() }
        }
    }
}
