package com.baker.clipforge

import android.graphics.Bitmap
import android.net.Uri
import android.os.SystemClock
import android.util.Log
import android.view.InputDevice
import android.view.MotionEvent
import androidx.lifecycle.ViewModelProvider
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.uiautomator.By
import androidx.test.uiautomator.UiDevice
import androidx.test.uiautomator.Until
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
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

    private val device = UiDevice.getInstance(instrumentation)

    /** A drag that rests before lifting, so the toolbar moves a set distance and never flings past a tool. */
    private fun scroll(fromX: Int, toX: Int, y: Int) {
        val start = SystemClock.uptimeMillis()
        fun send(action: Int, x: Float) {
            val event = MotionEvent.obtain(start, SystemClock.uptimeMillis(), action, x, y.toFloat(), 0)
            event.source = InputDevice.SOURCE_TOUCHSCREEN
            instrumentation.uiAutomation.injectInputEvent(event, true)
            event.recycle()
        }
        send(MotionEvent.ACTION_DOWN, fromX.toFloat())
        for (i in 1..20) {
            SystemClock.sleep(10)
            send(MotionEvent.ACTION_MOVE, fromX + (toX - fromX) * i / 20f)
        }
        repeat(5) {
            SystemClock.sleep(60)
            send(MotionEvent.ACTION_MOVE, toX.toFloat())
        }
        send(MotionEvent.ACTION_UP, toX.toFloat())
    }

    /** Opens something by its label and takes a picture, then backs out. */
    private fun visit(label: String, name: String) {
        var target = device.wait(Until.findObject(By.text(label)), 3000)
        // Tools further along the toolbar are off screen: swipe one way, then back.
        val y = device.displayHeight * 905 / 1000
        val right = device.displayWidth * 7 / 10
        val left = device.displayWidth * 4 / 10
        var swipes = 0
        while (target == null && swipes < 36) {
            if (swipes < 12) scroll(right, left, y) else scroll(left, right, y)
            swipes++
            target = device.wait(Until.findObject(By.text(label)), 1000)
        }
        if (target == null) shoot("failed-$name")
        assertNotNull("No \"$label\" button", target)
        // A tap on a toolbar that is still gliding only stops it, so let it settle and look again.
        SystemClock.sleep(1500)
        device.findObject(By.text(label))!!.click()
        shoot(name)
        device.pressBack()
        SystemClock.sleep(800)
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
            visit("Filters", "2a-filters")
            visit("Ratio", "2b-ratio")
            visit("Text", "2c-text")
            visit("Export", "2d-export-sheet")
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
            visit("Trim", "4a-trim")
            visit("Speed", "4b-speed")
            visit("Effects", "4c-effects-panel")
            // Back to a full-size preview after panels of different heights.
            shoot("4d-after-panels")
            ui { vm.selectedId = null }
            var before = 0
            ui { before = vm.project.clips.size; vm.freeze(600) }
            val frozenBy = SystemClock.elapsedRealtime() + 120_000
            var freezing = true
            while (freezing && SystemClock.elapsedRealtime() < frozenBy) {
                SystemClock.sleep(500)
                ui { freezing = vm.freezing }
            }
            var after = 0
            ui { Log.i("SmokeTest", "freeze message=${vm.message}"); after = vm.project.clips.size }
            assertTrue("Freeze frame added no clip", after > before)
            shoot("4f-freeze")
            ui { vm.selectedId = null }
            ui { vm.selectedId = vm.project.clips[1].id }
            visit("Transition", "4g-transition")
            ui {
                vm.edit {
                    it.copy(clips = it.clips.mapIndexed { i, c ->
                        if (i == 0) c else c.copy(transition = Transition.entries[1 + (i - 1) % 5])
                    })
                }
                vm.selectedId = null
                vm.speak(vm.project.texts.first())
            }
            val spokenBy = SystemClock.elapsedRealtime() + 60_000
            var speaking = true
            while (speaking && SystemClock.elapsedRealtime() < spokenBy) {
                SystemClock.sleep(500)
                ui { speaking = vm.speaking }
            }
            // A virtual phone may have no voice installed, so this is reported rather than required.
            ui { Log.i("SmokeTest", "speech takes=${vm.project.voices.size} message=${vm.message}") }
            ui {
                vm.edit {
                    it.copy(clips = it.clips.mapIndexed { i, c ->
                        if (i == 0) c.copy(zoom = 2f, panX = 1f, voiceFx = VoiceFx.CHIPMUNK) else c
                    })
                }
                vm.selectedId = vm.project.clips.first().id
            }
            visit("Zoom", "4h-zoom")
            visit("Voice FX", "4i-voice")
            ui { vm.selectedId = null }
            ui { vm.addPip(Uri.fromFile(video), 0) }
            ui { vm.edit { it.copy(clips = it.clips.mapIndexed { i, c -> if (i == 1) c.copy(fx = VideoFx.SWIRL) else c }) } }
            shoot("4e-pip")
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
