package com.hazukieq.hkrime.ime.keyboard

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class BackspaceRepeatPolicyTest {

    @Test
    fun startDelayIsFasterThanStandardLongPress() {
        assertEquals(280L, BackspaceRepeatPolicy.START_DELAY_MS)
    }

    @Test
    fun threeStageAccelerationCurveProgressesFrom50To30To20Ms() {
        val policy = BackspaceRepeatPolicy()
        policy.onPress(isBackspaceKey = true, isComposingNow = false)
        assertTrue(policy.shouldSendOnRelease())

        for (i in 1..6) {
            assertEquals("stage 1 count=$i", 50L, policy.nextIntervalMs())
        }
        for (i in 7..14) {
            assertEquals("stage 2 count=$i", 30L, policy.nextIntervalMs())
        }
        for (i in 15..20) {
            assertEquals("stage 3 count=$i", 20L, policy.nextIntervalMs())
        }
        assertFalse("after repeat fires, release must not send an extra delete", policy.shouldSendOnRelease())
    }

    @Test
    fun composingBoundaryBrakeStopsImmediatelyOnceComposingEmpties() {
        val policy = BackspaceRepeatPolicy()
        policy.onPress(isBackspaceKey = true, isComposingNow = true)

        assertTrue(policy.shouldContinueRepeat(isComposingNow = true))
        policy.nextIntervalMs()
        assertFalse(
            "backspace started while composing must brake once composing becomes empty",
            policy.shouldContinueRepeat(isComposingNow = false),
        )
    }

    @Test
    fun nonComposingBackspaceAndCursorKeysNeverBrakeOnEmptyComposing() {
        val bs = BackspaceRepeatPolicy()
        bs.onPress(isBackspaceKey = true, isComposingNow = false)
        assertTrue(bs.shouldContinueRepeat(isComposingNow = false))

        val cursor = BackspaceRepeatPolicy()
        cursor.onPress(isBackspaceKey = false, isComposingNow = true)
        assertTrue(cursor.shouldContinueRepeat(isComposingNow = false))
    }

    @Test
    fun shortTapStillSendsOnceOnReleaseAndResetClearsState() {
        val policy = BackspaceRepeatPolicy()
        policy.onPress(isBackspaceKey = true, isComposingNow = true)
        assertTrue(policy.shouldSendOnRelease())

        policy.nextIntervalMs()
        assertFalse(policy.shouldSendOnRelease())

        policy.reset()
        assertTrue(policy.shouldSendOnRelease())
        assertFalse(policy.startedWhileComposing)
    }
}
