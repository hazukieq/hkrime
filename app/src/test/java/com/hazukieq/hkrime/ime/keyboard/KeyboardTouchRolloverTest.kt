package com.hazukieq.hkrime.ime.keyboard

import android.view.MotionEvent
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 12 键 / 26 键触摸点击与双指快打（Rollover）行为测试集：
 * 直接驱动真实 [TouchRolloverTracker] 状态机，验证所有快敲多指场景下按键顺序、坐标隔离与防重发。
 */
class KeyboardTouchRolloverTest {

    /** 模拟 12 键网格坐标（按 x 坐标映射键名），把 UP 事件结算为实际发出的按键序列。 */
    private class TouchHarness {
        val tracker = TouchRolloverTracker()
        val pointers = LinkedHashMap<Int, Pair<Float, Float>>()
        val emittedKeys = ArrayList<String>()
        var currentKey: String? = null
        var aborted: Boolean = false
        var time: Long = 1000L

        private fun keyAt(x: Float): String = when {
            x < 100f -> "kl"
            x < 200f -> "abc"
            x < 300f -> "vur"
            x < 400f -> "mno"
            else -> "other"
        }

        private fun dispatch(action: Int, pointerId: Int, x: Float, y: Float) {
            time += 12L
            when (action) {
                MotionEvent.ACTION_DOWN, MotionEvent.ACTION_POINTER_DOWN, MotionEvent.ACTION_MOVE -> {
                    pointers[pointerId] = x to y
                }
            }
            val steps = tracker.onTouch(
                actionMasked = action,
                actionPointerId = pointerId,
                actionX = x,
                actionY = y,
                eventTime = time,
                hasActiveKey = (currentKey != null),
                currentKeyAborted = aborted,
                activePointerPos = { pointers[tracker.activePointerId] },
            )
            for (step in steps) {
                when (step.action) {
                    TouchRolloverTracker.StepAction.DOWN -> {
                        aborted = false
                        currentKey = keyAt(step.x)
                    }
                    TouchRolloverTracker.StepAction.MOVE -> {
                        currentKey = keyAt(step.x)
                    }
                    TouchRolloverTracker.StepAction.UP -> {
                        if (!aborted) emittedKeys.add(keyAt(step.x))
                        currentKey = null
                    }
                    TouchRolloverTracker.StepAction.CANCEL -> {
                        aborted = true
                        currentKey = null
                    }
                }
            }
            when (action) {
                MotionEvent.ACTION_UP, MotionEvent.ACTION_POINTER_UP -> pointers.remove(pointerId)
                MotionEvent.ACTION_CANCEL -> pointers.clear()
            }
        }

        fun down(id: Int, x: Float, y: Float = 50f) = dispatch(
            if (pointers.isEmpty()) MotionEvent.ACTION_DOWN else MotionEvent.ACTION_POINTER_DOWN,
            id, x, y,
        )

        fun move(id: Int, x: Float, y: Float = 50f) = dispatch(MotionEvent.ACTION_MOVE, id, x, y)

        fun up(id: Int, x: Float? = null, y: Float? = null) {
            val pos = pointers[id] ?: (0f to 50f)
            val action = if (pointers.size > 1) MotionEvent.ACTION_POINTER_UP else MotionEvent.ACTION_UP
            dispatch(action, id, x ?: pos.first, y ?: pos.second)
        }

        fun cancel() = dispatch(MotionEvent.ACTION_CANCEL, pointers.keys.firstOrNull() ?: 0, 0f, 0f)
    }

    @Test
    fun singleFingerNormalTapEmitsExactKeyOnce() {
        val h = TouchHarness()
        h.down(0, 50f)   // kl
        h.move(0, 55f)
        h.up(0)
        assertEquals(listOf("kl"), h.emittedKeys)
        assertEquals(MotionEvent.INVALID_POINTER_ID, h.tracker.activePointerId)
    }

    @Test
    fun twoThumbRolloverFirstFingerLiftsFirstEmitsStrictPressOrderWithoutDuplicate() {
        val h = TouchHarness()
        // 快速连敲 kau: kl(50) -> abc(150) -> vur(250)，每键在前一指未抬起时按下
        h.down(0, 50f)   // kl
        h.down(1, 150f)  // abc (立刻结算 kl)
        h.up(0)          // kl 迟抬（应忽略，不重发）
        h.down(2, 250f)  // vur (立刻结算 abc)
        h.up(1)          // abc 迟抬（应忽略）
        h.up(2)          // vur 抬起
        assertEquals(listOf("kl", "abc", "vur"), h.emittedKeys)
    }

    @Test
    fun twoThumbInvertedLiftSecondFingerLiftsBeforeFirstNeverSwapsKeyOrder() {
        val h = TouchHarness()
        // 典型快敲乱序诱因：左拇指按 kl(50)，右拇指按 abc(150) 且右拇指比左拇指先抬起！
        h.down(0, 50f)   // kl
        h.down(1, 150f)  // abc (立刻结算 kl)
        h.up(1)          // abc 先抬起（结算 abc）
        h.up(0)          // kl 后抬起（已结算，必须忽略）
        assertEquals(listOf("kl", "abc"), h.emittedKeys)
    }

    @Test
    fun fastRolloverKauVanDoubleVurPreservesExactSixKeySequence() {
        val h = TouchHarness()
        // kau van = kl(50) abc(150) vur(250) vur(250) abc(150) mno(350)
        h.down(0, 50f)   // k
        h.down(1, 150f)  // a -> emits kl
        h.up(0)
        h.down(2, 250f)  // u -> emits abc
        h.up(1)
        h.up(2)          // -> emits vur
        h.down(3, 250f)  // v (same vur key)
        h.down(4, 150f)  // a -> emits vur
        h.up(4)          // inverted lift -> emits abc
        h.up(3)          // late lift -> ignored
        h.down(5, 350f)  // n
        h.up(5)          // -> emits mno
        assertEquals(listOf("kl", "abc", "vur", "vur", "abc", "mno"), h.emittedKeys)
    }

    @Test
    fun threeFingerBurstRolloverPreservesExactPressOrder() {
        val h = TouchHarness()
        h.down(0, 50f)   // kl
        h.down(1, 150f)  // abc (emits kl)
        h.down(2, 250f)  // vur (emits abc)
        h.up(0)          // ignored
        h.up(2)          // emits vur
        h.up(1)          // ignored
        assertEquals(listOf("kl", "abc", "vur"), h.emittedKeys)
    }

    @Test
    fun staleCommittedPointerMoveCannotCorruptActivePointerCoordinates() {
        val h = TouchHarness()
        h.down(0, 50f)   // kl
        h.down(1, 250f)  // vur (emits kl, active = 1)
        // 已结算的旧指针 0 滑动到 mno(350)，不得影响当前指针 1 的 vur(250)
        h.move(0, 350f)
        h.up(0)
        h.up(1)
        assertEquals(listOf("kl", "vur"), h.emittedKeys)
    }

    @Test
    fun abortedFirstPointerDoesNotEmitPhantomKeyOnSecondPointerDown() {
        val h = TouchHarness()
        h.down(0, 50f)   // kl
        h.aborted = true // 模拟长按/重复键已中止第一指
        h.down(1, 150f)  // abc 不应补发 kl
        h.up(0)
        h.up(1)
        assertEquals(listOf("abc"), h.emittedKeys)
    }

    @Test
    fun cancelResetsActivePointerSoNextTapWorksCleanly() {
        val h = TouchHarness()
        h.down(0, 50f)
        h.down(1, 150f)  // emits kl
        h.cancel()       // cancels abc
        assertEquals(MotionEvent.INVALID_POINTER_ID, h.tracker.activePointerId)
        h.down(2, 250f)
        h.up(2)
        assertEquals(listOf("kl", "vur"), h.emittedKeys)
        assertTrue(h.pointers.isEmpty())
    }
}
