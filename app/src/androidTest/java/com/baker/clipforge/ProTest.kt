package com.baker.clipforge

import android.graphics.Bitmap
import android.graphics.Rect
import android.net.Uri
import android.os.Build
import android.os.SystemClock
import android.util.Log
import android.view.accessibility.AccessibilityNodeInfo
import androidx.lifecycle.ViewModelProvider
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.uiautomator.By
import androidx.test.uiautomator.UiDevice
import androidx.test.uiautomator.Until
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

/** Green screen, beat sync, the mixing transitions, colour grading and the export options. */
@RunWith(AndroidJUnit4::class)
class ProTest {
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

    private fun scroll(forward: Boolean) {
        val top = device.displayHeight * 85 / 100
        fun find(node: AccessibilityNodeInfo?): AccessibilityNodeInfo? {
            node ?: return null
            val bounds = Rect().also(node::getBoundsInScreen)
            if (node.isScrollable && bounds.top >= top) return node
            for (i in 0 until node.childCount) find(node.getChild(i))?.let { return it }
            return null
        }
        find(instrumentation.uiAutomation.rootInActiveWindow)?.performAction(
            if (forward) AccessibilityNodeInfo.ACTION_SCROLL_FORWARD else AccessibilityNodeInfo.ACTION_SCROLL_BACKWARD
        )
        SystemClock.sleep(600)
        if (Build.VERSION.SDK_INT >= 34) instrumentation.uiAutomation.clearCache()
    }

    private fun tap(label: String) {
        var target = device.wait(Until.findObject(By.text(label)), 3000)
        var swipes = 0
        while (target == null && swipes < 12) {
            scroll(forward = swipes < 6)
            swipes++
            target = device.wait(Until.findObject(By.text(label)), 1000)
        }
        if (target == null) shoot("failed-$label")
        assertNotNull("No \"$label\" button", target)
        SystemClock.sleep(1200)
        device.findObject(By.text(label))!!.click()
        SystemClock.sleep(800)
    }

    @Test
    fun proFeatures() {
        val sample = asset("sample.mp4")
        val green = asset("green.mp4")
        val picture = asset("bg.png")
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
            fun exportTo(name: String) {
                ui { vm.message = null; vm.export() }
                waitUntil("Export $name", 6) { !vm.exporting }
                var saved: Uri? = null
                ui {
                    val job = vm.jobs.last()
                    Log.i("ProTest", "$name: ${job.state} ${job.detail}")
                    saved = job.uri
                    vm.exported = null
                }
                assertNotNull("Export $name failed", saved)
                app.contentResolver.openInputStream(saved!!)!!.use { input ->
                    File(shots, "$name.mp4").outputStream().use { input.copyTo(it) }
                }
            }

            // Green screen, with a picture and then a video behind.
            ui { vm.newDraft(listOf(green)) }
            waitUntil("Import", 1) { vm.project.clips.isNotEmpty() }
            var id = 0L
            ui { id = vm.project.clips.first().id; vm.selectedId = id }
            tap("Background")
            shoot("p1-green-sheet")
            device.pressBack()
            SystemClock.sleep(800)
            for ((name, backdrop) in listOf("keyed" to Backdrop.Picture(picture), "keyedvideo" to Backdrop.Video(sample))) {
                ui { vm.message = null; vm.greenScreen(id, ChromaKey(color = 0xFF00B140.toInt()), backdrop) }
                waitUntil("Green screen", 6) { vm.working == null }
                ui {
                    val clip = vm.project.clips.first()
                    assertNotNull("Green screen failed: ${vm.message}", clip.original)
                    File(clip.uri.path!!).copyTo(File(shots, "$name.mp4"), overwrite = true)
                }
            }
            shoot("p2-green-done")
            ui {
                vm.removeGreenScreen(id)
                val clip = vm.project.clips.first()
                assertNull(clip.original)
                assertEquals("Original not restored", green, clip.uri)
                vm.selectedId = null
                vm.closeDraft()
            }

            // Beats from a click track at 120 a minute, then cuts synced to them.
            ui { vm.newDraft(listOf(sample, sample, sample)) }
            waitUntil("Import", 1) { vm.project.clips.size == 3 }
            ui { vm.setMusic(clicks); vm.detectBeats() }
            waitUntil("Beats", 3) { vm.working == null }
            ui {
                val p = vm.project
                Log.i("ProTest", "beats=${p.beats.size} tempo=${tempo(p.beats)} first=${p.beats.take(6)}")
                assertTrue("Wrong tempo ${tempo(p.beats)}", tempo(p.beats) in 116..124)
                vm.syncCuts(3)
                val lengths = vm.project.clips.map { it.outputMs }
                Log.i("ProTest", "synced=$lengths")
                assertTrue("Cuts not on beats: $lengths", lengths.all { it in 1200..1800 })
            }
            tap("Audio")
            tap("Beats")
            shoot("p3-beats")
            device.pressBack()
            ui { vm.closeDraft() }

            // Each kind of new transition, between clips that look different.
            ui { vm.newDraft(listOf(green, sample, green, sample, green, sample)) }
            waitUntil("Import", 1) { vm.project.clips.size == 6 }
            val kinds = listOf(Transition.CROSSFADE, Transition.SWIPE, Transition.SMOOTH_ZOOM, Transition.BLUR, Transition.WHIP)
            ui {
                vm.edit { p ->
                    p.copy(clips = p.clips.mapIndexed { i, c ->
                        c.copy(endMs = 1500, transition = if (i == 0) Transition.NONE else kinds[i - 1])
                    })
                }
                vm.selectedId = vm.project.clips[2].id
            }
            tap("Transition")
            tap("Swipe")
            SystemClock.sleep(400)
            exportTo("transitions")
            ui { vm.selectedId = null; vm.closeDraft() }

            // Grading with a preset, a curve, a wheel and a LUT, exported two ways from the queue.
            ui { vm.newDraft(listOf(sample)) }
            waitUntil("Import", 1) { vm.project.clips.size == 1 }
            tap("Look")
            shoot("p3a-look-tools")
            tap("Grade")
            shoot("p4-grade-presets")
            tap("Curves")
            shoot("p5-grade-curves")
            tap("Wheels")
            shoot("p6-grade-wheels")
            val lut = File(app.filesDir, "invert.cube")
            lut.writeText(buildString {
                appendLine("LUT_3D_SIZE 2")
                for (b in 0..1) for (g in 0..1) for (r in 0..1) appendLine("${1 - r} ${1 - g} ${1 - b}")
            })
            ui { vm.importLut(Uri.fromFile(lut)) }
            waitUntil("LUT", 1) { vm.project.grade.lut != null }
            tap("LUT")
            shoot("p7-grade-lut")
            device.pressBack()
            // Undo takes back the grade but not the chosen export settings.
            ui {
                val lutPath = vm.project.grade.lut
                vm.setExport { it.copy(fps = 30) }
                vm.undo()
                assertEquals(30, vm.project.export.fps)
                vm.redo()
                assertEquals(lutPath, vm.project.grade.lut)
            }
            ui {
                vm.edit { it.copy(export = ExportSettings(shortSide = 1440, fps = 24, hevc = true)) }
                vm.export()
                vm.edit { it.copy(export = ExportSettings(width = 640, height = 800, mbps = 3), grade = Grade(GradePreset.TEAL_ORANGE)) }
                vm.export()
                assertEquals(1, vm.jobs.count { it.state == JobState.QUEUED })
            }
            waitUntil("Queue", 8) { !vm.exporting }
            var done = emptyList<ExportJob>()
            ui { done = vm.jobs.takeLast(2); vm.exported = null }
            tap("Export")
            shoot("p8-export-sheet")
            device.pressBack()
            SystemClock.sleep(800)
            done.forEachIndexed { i, job ->
                Log.i("ProTest", "queued$i: ${job.state} ${job.detail}")
                assertNotNull("Queued export $i failed: ${job.detail}", job.uri)
                app.contentResolver.openInputStream(job.uri!!)!!.use { input ->
                    File(shots, "queued$i.mp4").outputStream().use { input.copyTo(it) }
                }
            }
            ui { vm.closeDraft() }
            shoot("p9-home")
        }
    }
}
