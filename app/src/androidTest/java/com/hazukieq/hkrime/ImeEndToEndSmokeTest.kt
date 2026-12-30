package com.hazukieq.hkrime

import android.os.SystemClock
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.uiautomator.By
import androidx.test.uiautomator.BySelector
import androidx.test.uiautomator.UiDevice
import androidx.test.uiautomator.Until
import com.hazukieq.hkrime.core.AppSchemaConfig
import com.hazukieq.hkrime.core.Hkrime
import com.hazukieq.hkrime.data.AppPrefs
import java.io.File
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith

/** Isolated test device only. Exercise a single continuous IME session across layouts. */
@RunWith(AndroidJUnit4::class)
class ImeEndToEndSmokeTest {
    private val device = UiDevice.getInstance(InstrumentationRegistry.getInstrumentation())
    private val pkg = "com.hazukieq.hkrime"
    private val ime = "$pkg/.ime.core.HkrimeService"
    private fun shell(command: String) = device.executeShellCommand(command).trim()

    private fun tap(selector: BySelector) {
        val deadline = SystemClock.uptimeMillis() + 15000
        do {
            val node = device.findObject(selector)
            try {
                if (node != null && !node.visibleBounds.isEmpty) {
                    node.click()
                    return
                }
            } catch (_: androidx.test.uiautomator.StaleObjectException) {
                // Layout changes may invalidate a node between lookup and bounds resolution.
            }
            SystemClock.sleep(60)
        } while (SystemClock.uptimeMillis() < deadline)
        error("No visible bounds for $selector")
    }

    private fun keys(vararg actions: String) = actions.forEach { tap(By.desc("key:$it")) }

    private fun expect(host: ActivityScenario<TestHostEditorActivity>, expected: String) {
        val until = SystemClock.uptimeMillis() + 5000
        var actual = ""
        var composing = true
        do {
            host.onActivity { actual = it.text; composing = it.composing }
            if (actual == expected && !composing) return
            SystemClock.sleep(50)
        } while (SystemClock.uptimeMillis() < until)
        assertEquals(expected, actual)
        assertFalse("Unexpected composing span", composing)
    }

    @Test fun commitUndoPanelAndSwitch() {
        val previous = shell("settings get secure default_input_method")
        val hard = shell("settings get secure show_ime_with_hard_keyboard")
        val enabled = ime in shell("ime list -s").lines()
        // Revoking storage kills instrumentation. Only grant it on a disposable emulator.
        if (android.os.Build.VERSION.SDK_INT >= 30 && !android.os.Environment.isExternalStorageManager()) {
            check(shell("getprop ro.kernel.qemu") == "1" || shell("getprop ro.boot.qemu") == "1") {
                "Grant file access on the dedicated test device before running."
            }
            shell("appops set $pkg MANAGE_EXTERNAL_STORAGE allow")
        }
        val prefs = AppPrefs.defaultInstance()
        val schemas = AppSchemaConfig.loadSelectedSchemaIds()
        val layout = prefs.looks.selectedKeyboardLayout("hakka")
        val direct = prefs.looks.selectedKeyboardLayout("rime_ice")
        val hw = prefs.keyboard.hwKeyboardMode
        val active = prefs.general.lastActiveSchemaId
        val last = prefs.general.lastActiveLayoutId
        try {
            shell("settings put secure show_ime_with_hard_keyboard 1")
            prefs.keyboard.hwKeyboardMode = false
            AppSchemaConfig.saveSelectedSchemaIds(listOf("hakka", "rime_ice"))
            prefs.general.lastActiveSchemaId = "hakka"
            prefs.general.lastActiveLayoutId = "hakka_12key"
            prefs.looks.setSelectedKeyboardLayout("hakka", "hakka_12key")
            if (previous == ime) {
                // Instrumentation replaces the process behind the existing IME binding.
                shell("ime list -s").lines().firstOrNull { it != ime && "/" in it }?.let { shell("ime set $it") }
            }
            prefs.looks.setSelectedKeyboardLayout("rime_ice", "letter")
            shell("ime enable $ime")
            shell("ime set $ime")
            assertEquals(ime, shell("settings get secure default_input_method"))
            ActivityScenario.launch(TestHostEditorActivity::class.java).use { host ->
                tap(By.res(pkg, "test_host_editor"))
                val deadline = SystemClock.uptimeMillis() + 60000
                while (!Hkrime.isEngineReady() && SystemClock.uptimeMillis() < deadline) SystemClock.sleep(100)
                check(Hkrime.isEngineReady()) { "Engine did not finish deployment" }
                // 1. Delete an uncommitted code. Wait for the idle toolbar.
                keys("d,e,f", "BackSpace")
                assertTrue(device.wait(Until.hasObject(By.desc("bar:⌨")), 5000))
                expect(host, "")
                // 2. Select the deployed corpus anchor through the twelve-key bar.
                keys("d,e,f", "g,h,i", "q,t")
                tap(By.desc("bar:word:的"))
                expect(host, "的")
                // 3. Confirm a reading, then commit through the expanded panel.
                keys("d,e,f", "g,h,i", "q,t")
                tap(By.desc("bar:▼"))
                val rail = requireNotNull(device.wait(Until.findObject(By.res(pkg, "candidate_group_list")), 5000))
                requireNotNull(rail.wait(Until.findObject(By.text("dit")), 5000)).click()
                expect(host, "的")
                tap(By.desc("candidate:的"))
                expect(host, "的的")
                // 4. Switch layout and repeat through the direct pipeline.
                tap(By.desc("bar:⌨"))
                tap(By.text("letter"))
                keys("d", "i", "t")
                tap(By.desc("bar:word:的"))
                expect(host, "的的的")
                // 4b. Verify DEBUG_DUMP_LAYOUT broadcast writes valid geometry without leaking host editor buffer.
                val dumpFile = File(InstrumentationRegistry.getInstrumentation().targetContext.filesDir, "layout-dump.json")
                dumpFile.delete()
                shell("am broadcast -a com.hazukieq.hkrime.DEBUG_DUMP_LAYOUT -p $pkg")
                val dumpDeadline = SystemClock.uptimeMillis() + 5000
                while ((!dumpFile.exists() || dumpFile.length() == 0L) && SystemClock.uptimeMillis() < dumpDeadline) {
                    SystemClock.sleep(50)
                }
                assertTrue("DEBUG_DUMP_LAYOUT did not write layout-dump.json", dumpFile.exists() && dumpFile.length() > 0L)
                val dumpRaw = dumpFile.readText()
                assertFalse("Layout dump must never leak host editor text", dumpRaw.contains("的的的"))
                val nodes = JSONObject(dumpRaw).getJSONArray("nodes")
                assertTrue("Layout dump must contain nodes", nodes.length() > 0)
                var keyNodes = 0
                for (i in 0 until nodes.length()) {
                    val row = nodes.getJSONArray(i)
                    val name = row.getString(1)
                    val w = row.getInt(4)
                    val h = row.getInt(5)
                    assertTrue("Node $name must have positive geometry", w > 0 && h > 0)
                    if (name.startsWith("key:")) keyNodes++
                }
                assertTrue("Layout dump must include keyboard key nodes", keyNodes >= 20)
                // 4c. Switch to number keyboard, type digits + backspace, then return to main keyboard.
                tap(By.desc("key:Keyboard_number"))
                keys("num_1", "num_2", "num_3", "BackSpace")
                expect(host, "的的的12")
                tap(By.desc("key:Keyboard_default"))
                // 5. Switch schema without losing the editor, type word + space.
                tap(By.desc("bar:⧉"))
                tap(By.text("雾凇拼音"))
                keys("n", "i", "h", "a", "o")
                tap(By.desc("bar:word:你好"))
                keys("space")
                expect(host, "的的的12你好 ")
            }
        } finally {
            prefs.looks.setSelectedKeyboardLayout("hakka", layout)
            prefs.looks.setSelectedKeyboardLayout("rime_ice", direct)
            prefs.keyboard.hwKeyboardMode = hw
            prefs.general.lastActiveLayoutId = last
            prefs.general.lastActiveSchemaId = active
            AppSchemaConfig.saveSelectedSchemaIds(schemas)
            if (previous != ime && '/' in previous) shell("ime set $previous")
            if (!enabled) shell("ime disable $ime")
            if (hard == "null") shell("settings delete secure show_ime_with_hard_keyboard")
            else shell("settings put secure show_ime_with_hard_keyboard $hard")
        }
    }
}
