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

    /** Moves the toolbar along by asking it to scroll, which cannot overshoot the way a swipe can. */
    private fun scroll(forward: Boolean) {
        val toolbarTop = device.displayHeight * 85 / 100
        fun find(node: AccessibilityNodeInfo?): AccessibilityNodeInfo? {
            node ?: return null
            val bounds = Rect().also(node::getBoundsInScreen)
            if (node.isScrollable && bounds.top >= toolbarTop) return node
            for (i in 0 until node.childCount) find(node.getChild(i))?.let { return it }
            return null
        }
        val bar = find(instrumentation.uiAutomation.rootInActiveWindow)
        val moved = bar?.performAction(
            if (forward) AccessibilityNodeInfo.ACTION_SCROLL_FORWARD else AccessibilityNodeInfo.ACTION_SCROLL_BACKWARD
        )
        Log.i("SmokeTest", "scroll forward=$forward bar=${bar != null} moved=$moved")
        SystemClock.sleep(600)
        // UiAutomator can otherwise keep answering from how the toolbar looked before it moved.
        if (Build.VERSION.SDK_INT >= 34) instrumentation.uiAutomation.clearCache()
        val top = device.displayHeight * 85 / 100
        val seen = device.findObjects(By.pkg(app.packageName))
            .mapNotNull { o -> runCatching { o.text?.takeIf { o.visibleBounds.top >= top } }.getOrNull() }
        Log.i("SmokeTest", "toolbar shows $seen")
    }

    /** Opens something by its label and takes a picture, then backs out. */
    private fun visit(label: String, name: String, group: String? = null) {
        if (group != null) {
            device.wait(Until.findObject(By.text(group)), 3000) ?: scroll(forward = true)
            device.wait(Until.findObject(By.text(group)), 3000)!!.click()
            SystemClock.sleep(800)
        }
        var target = device.wait(Until.findObject(By.text(label)), 3000)
        // Tools further along the toolbar are off screen: swipe one way, then back.
        var swipes = 0
        while (target == null && swipes < 16) {
            scroll(forward = swipes < 6)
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
        // The first Back only puts the keyboard away.
        if (device.hasObject(By.text("Add text"))) {
            device.pressBack()
            SystemClock.sleep(800)
        }
        // And one more leaves the group of tools.
        if (group != null) {
            device.pressBack()
            SystemClock.sleep(800)
        }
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
            visit("Filters", "2a-filters", group = "Look")
            visit("Ratio", "2b-ratio", group = "Frame")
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
            device.findObject(By.desc("Appearance"))!!.click()
            shoot("6a-appearance")
            device.findObject(By.text("Dark"))!!.click()
            device.pressBack()
            shoot("6b-home-dark")
            device.findObject(By.desc("Appearance"))!!.click()
            device.wait(Until.findObject(By.text("Light")), 5000)!!.click()
            device.pressBack()
            shoot("6c-home-light")
        }
    }
}
