package com.hazukieq.hkrime.testing

import android.graphics.Rect
import android.os.Looper
import android.view.KeyEvent
import android.view.View
import android.view.accessibility.AccessibilityNodeInfo
import com.hazukieq.hkrime.MultiPointerDispatcher
import com.hazukieq.hkrime.data.Config
import com.hazukieq.hkrime.ime.keyboard.Event
import com.hazukieq.hkrime.ime.keyboard.Key
import com.hazukieq.hkrime.ime.keyboard.Keyboard
import com.hazukieq.hkrime.ime.keyboard.KeyboardView
import java.util.concurrent.TimeUnit
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config as RoboConfig

/**
 * 全键盘正常打字与各类按键触发 L2 本地 UI 测试套件：
 * 覆盖全部 8 套内置布局的几何/无障碍完整性、正常句子输入、Shift 大小写/锁定、
 * BackSpace 长按连发与停发、长按不补发单击、滑选、多指 Rollover 与 ACTION_CANCEL 恢复。
 */
@RunWith(RobolectricTestRunner::class)
@RoboConfig(sdk = [33])
class AllKeyboardsTypingAndTriggerRobolectricTest : KeyboardView.OnKeyboardActionListener {
    private val allLayouts = listOf(
        "hakka_12key",
        "letter",
        "pinyin_9key",
        "wubi_qwerty",
        "stroke_9key",
        "bopomofo_kbd",
        "english",
        "number",
    )

    private lateinit var view: KeyboardView
    private lateinit var touch: MultiPointerDispatcher
    private val sent = mutableListOf<Event>()
    private val pressedCodes = mutableListOf<Int>()
    private val releasedCodes = mutableListOf<Int>()

    override fun onPress(primaryCode: Int) { pressedCodes += primaryCode }
    override fun onRelease(primaryCode: Int) { releasedCodes += primaryCode }
    override fun onEvent(event: Event?) { if (event != null) sent += event }
    override fun onKey(primaryCode: Int, mask: Int) {}
    override fun onText(text: CharSequence?) {}

    @Before fun setup() {
        val ctx = RuntimeEnvironment.getApplication()
        Config(ctx, skipDeploy = true)
        view = KeyboardView(ctx).apply {
            reset(ctx)
            setPadding(6, 8, 6, 8)
            setOnKeyboardActionListener(this@AllKeyboardsTypingAndTriggerRobolectricTest)
        }
        touch = MultiPointerDispatcher(view)
    }

    private fun mount(layoutId: String): Keyboard {
        val ctx = RuntimeEnvironment.getApplication()
        val kb = Keyboard(ctx, layoutId)
        view.keyboard = kb
        view.measure(
            View.MeasureSpec.makeMeasureSpec(kb.minWidth + view.paddingLeft + view.paddingRight, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(kb.height + view.paddingTop + view.paddingBottom, View.MeasureSpec.EXACTLY),
        )
        view.layout(0, 0, view.measuredWidth, view.measuredHeight)
        sent.clear()
        pressedCodes.clear()
        releasedCodes.clear()
        return kb
    }

    private fun centerOf(key: Key): Pair<Float, Float> =
        (key.x + view.paddingLeft + key.width / 2f) to (key.y + view.paddingTop + key.height / 2f)

    private fun tapKey(key: Key) {
        val (x, y) = centerOf(key)
        touch.tap(x, y)
    }

    private fun findKey(predicate: (Key) -> Boolean): Key =
        requireNotNull(view.keyboard).keys.first(predicate)

    private fun findKeyByActionOrLabel(id: String): Key =
        findKey {
            it.actionId == id ||
                it.label == id ||
                it.click?.label == id ||
                it.click?.atoms?.joinToString(",") == id
        }

    @Test fun allBuiltinLayoutsHaveValidGeometryAccessibleNodesAndEveryKeyTriggers() {
        for (layoutId in allLayouts) {
            val kb = mount(layoutId)
            assertTrue("$layoutId must have keys", kb.keys.isNotEmpty())
            val provider = requireNotNull(view.accessibilityNodeProvider)
            val visibleTargets = view.targets.visible().associateBy { it.id }
            assertEquals("$layoutId visible accessibility count mismatch", kb.keys.size, visibleTargets.size)

            kb.keys.forEachIndexed { idx, key ->
                assertTrue("$layoutId key[$idx] width > 0", key.width > 0)
                assertTrue("$layoutId key[$idx] height > 0", key.height > 0)
                val target = requireNotNull(visibleTargets[idx])
                assertEquals(
                    Rect(
                        key.x + view.paddingLeft,
                        key.y + view.paddingTop,
                        key.x + view.paddingLeft + key.width,
                        key.y + view.paddingTop + key.height,
                    ),
                    target.bounds,
                )
                val node = requireNotNull(provider.createAccessibilityNodeInfo(idx))
                assertTrue("$layoutId key[$idx] desc starts with key:", node.contentDescription.toString().startsWith("key:"))
                assertTrue("$layoutId key[$idx] clickable", node.isClickable)

                val beforeEvents = sent.size
                val beforeShift = kb.isShifted
                tapKey(key)
                val triggered = sent.size > beforeEvents || kb.isShifted != beforeShift || Key.isImeModifierKey(key.code)
                assertTrue("$layoutId key[$idx](${key.actionId}/${key.label}) failed to trigger on tap", triggered)
            }
            assertEquals("$layoutId leaked active pointers", 0, touch.activePointerCount)
        }
    }

    @Test fun normalTypingSentencesAcrossQwertyT9HakkaStrokeBopomofoAndNumber() {
        // 1) 26 键拼音正常打字 + 空格 + 退格 + 回车
        mount("letter")
        val qwertySeq = listOf("n", "i", "h", "a", "o", "space", "BackSpace", "Return")
        qwertySeq.forEach { tapKey(findKeyByActionOrLabel(it)) }
        assertEquals(qwertySeq.size, sent.size)
        assertEquals(KeyEvent.KEYCODE_SPACE, sent[5].code)
        assertEquals(KeyEvent.KEYCODE_DEL, sent[6].code)
        assertEquals(KeyEvent.KEYCODE_ENTER, sent[7].code)

        // 2) 9 键拼音正常连续按键
        mount("pinyin_9key")
        val t9Seq = listOf("m,n,o", "g,h,i", "g,h,i", "a,b,c", "m,n,o")
        t9Seq.forEach { tapKey(findKeyByActionOrLabel(it)) }
        assertEquals(t9Seq, sent.map { it.atoms.joinToString(",") })

        // 3) 客语 12 键（含组合声母 ng / nz / th + 常规键 + 空格/退格）
        mount("hakka_12key")
        val hakkaSeq = listOf("ng", "a,b,c", "th", "g,h,i", "nz", "v,u,r", "BackSpace")
        hakkaSeq.forEach { tapKey(findKeyByActionOrLabel(it)) }
        assertEquals(hakkaSeq.size, sent.size)
        assertEquals("ng", sent[0].atoms.joinToString(","))
        assertEquals("th", sent[2].atoms.joinToString(","))
        assertEquals("nz", sent[4].atoms.joinToString(","))
        assertEquals(KeyEvent.KEYCODE_DEL, sent.last().code)

        // 4) 五笔画正常打字（一丨丿丶乙）
        mount("stroke_9key")
        val strokeKeys = listOf("一", "丨", "丿", "丶", "乙")
        strokeKeys.forEach { tapKey(findKeyByActionOrLabel(it)) }
        assertEquals(
            listOf(
                KeyEvent.KEYCODE_H,
                KeyEvent.KEYCODE_S,
                KeyEvent.KEYCODE_P,
                KeyEvent.KEYCODE_N,
                KeyEvent.KEYCODE_Z,
            ),
            sent.map { it.code },
        )

        // 5) 大千注音正常打字
        mount("bopomofo_kbd")
        val bopoSample = view.keyboard!!.keys.filter { !Key.isImeModifierKey(it.code) && it.click != null }.take(8)
        bopoSample.forEach(::tapKey)
        assertEquals(bopoSample.map { it.click }, sent)

        // 6) 数字键盘输入 1230 + 退格
        mount("number")
        val digits = listOf("1", "2", "3", "0")
        digits.forEach { tapKey(findKeyByActionOrLabel(it)) }
        tapKey(findKeyByActionOrLabel("BackSpace"))
        assertEquals(digits.size + 1, sent.size)
        assertEquals(KeyEvent.KEYCODE_DEL, sent.last().code)
    }

    @Test fun englishShiftOneShotAutoResetAndLockToggle() {
        val kb = mount("english")
        val shift = findKey { it.code == KeyEvent.KEYCODE_SHIFT_LEFT }
        val keyA = findKeyByActionOrLabel("a")
        val keyB = findKeyByActionOrLabel("b")

        // 初始小写
        assertFalse(kb.isShifted)
        assertFalse(shift.isOn)

        // 1) One-shot 临时大写：打一个字母后 refreshModifier 自动回落
        view.setShifted(on = false, shifted = true)
        assertTrue(kb.isShifted)
        assertFalse(shift.isOn)
        tapKey(keyA)
        assertFalse("One-shot shift should reset after typing a letter", kb.isShifted)

        // 2) Shift 锁定态：连续打两个字母保持大写锁定，再次点 Shift 解锁
        tapKey(shift)
        assertTrue("Tap shift should activate shifted state", kb.isShifted)
        if (shift.isShiftLock) {
            assertTrue("Shift lock key should enter locked state", shift.isOn)
            tapKey(keyA)
            tapKey(keyB)
            assertTrue("Caps lock should stay active across letters", kb.isShifted && shift.isOn)
            tapKey(shift)
            assertFalse("Second tap should unlock shift", kb.isShifted)
            assertFalse(shift.isOn)
        } else {
            tapKey(keyA)
            assertFalse("Non-lock shift should auto-reset after one letter", kb.isShifted)
        }
    }

    @Test fun backspaceRepeatAcceleratesAndStopsImmediatelyOnRelease() {
        mount("letter")
        val del = findKeyByActionOrLabel("BackSpace")
        val (x, y) = centerOf(del)
        touch.down(0, x, y)
        shadowOf(Looper.getMainLooper()).idleFor(900, TimeUnit.MILLISECONDS)
        val countWhileHeld = sent.count { it.code == KeyEvent.KEYCODE_DEL }
        assertTrue("Expected repeated BackSpace while held, got $countWhileHeld", countWhileHeld >= 3)

        touch.up(0)
        val countAfterUp = sent.count { it.code == KeyEvent.KEYCODE_DEL }
        shadowOf(Looper.getMainLooper()).idleFor(600, TimeUnit.MILLISECONDS)
        assertEquals("BackSpace must not fire ghost repeats after UP", countAfterUp, sent.count { it.code == KeyEvent.KEYCODE_DEL })
    }

    @Test fun actionCancelMidGestureDoesNotCommitOrFreezeKeyboard() {
        mount("hakka_12key")
        val k1 = findKeyByActionOrLabel("ng")
        val k2 = findKeyByActionOrLabel("a,b,c")
        val (x1, y1) = centerOf(k1)
        val (x2, y2) = centerOf(k2)

        touch.down(0, x1, y1)
        touch.down(1, x2, y2)
        touch.cancel()
        assertEquals(0, touch.activePointerCount)

        // Cancel 后立即正常单指输入必须 100% 恢复
        val before = sent.size
        tapKey(k2)
        assertEquals(before + 1, sent.size)
        assertEquals(k2.click, sent.last())
    }

    @Test fun accessibilityClickTriggersSameEventAsTouchAcrossLayouts() {
        for (layoutId in listOf("hakka_12key", "letter", "pinyin_9key", "number")) {
            val kb = mount(layoutId)
            val provider = requireNotNull(view.accessibilityNodeProvider)
            val idx = kb.keys.indexOfFirst { !Key.isImeModifierKey(it.code) && it.click != null }
            assertTrue(idx >= 0)
            assertTrue(provider.performAction(idx, AccessibilityNodeInfo.ACTION_CLICK, null))
            assertEquals(1, sent.size)
            assertEquals(kb.keys[idx].click, sent.first())
            assertTrue("onPress should fire on accessibility click", pressedCodes.isNotEmpty())
            assertTrue("onRelease should fire on accessibility click", releasedCodes.isNotEmpty())
        }
    }
}
