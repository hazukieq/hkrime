package com.hazukieq.hkrime.testing

import android.graphics.Rect
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33])
class DebugLayoutRobolectricTest {
    @Test fun scrolledLabelsStayWithinTheirHitBox() {
        val label = android.widget.TextView(RuntimeEnvironment.getApplication())
        label.layout(0, 0, 170, 60)
        label.scrollTo(524200, 0)
        val rect = Rect(524200, 0, 524370, 60)
        assertTrue(com.hazukieq.hkrime.visibleBounds(label, rect))
        assertEquals(Rect(0, 0, 170, 60), rect)
    }
}
