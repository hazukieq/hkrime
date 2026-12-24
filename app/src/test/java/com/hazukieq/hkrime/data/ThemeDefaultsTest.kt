package com.hazukieq.hkrime.data

import com.hazukieq.hkrime.ui.theme.ThemeMetrics
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ThemeDefaultsTest {

    @Test
    fun systemStyleDefaultsContainBaselineKeys() {
        val defaults = ThemeDefaults.systemStyleDefaults()
        val metrics = ThemeMetrics()
        assertEquals("zh_CN", defaults["locale"])
        assertEquals(true, defaults["reset_ascii_mode"])
        assertNotNull(defaults["enter_labels"])
        assertEquals(metrics.heightPortrait, defaults["keyboard_height"])
        assertEquals(metrics.gapX, defaults["horizontal_gap"])
        assertEquals(metrics.gapY, defaults["vertical_gap"])
        assertEquals(metrics.cornerRadius, defaults["round_corner"])
        assertEquals(metrics.candidateHeight, defaults["candidate_view_height"])
        assertEquals(metrics.candidateTextSize, defaults["candidate_text_size"])
    }

    @Test
    fun defaultFallbackColorsContainNoCycles() {
        val chain = ThemeDefaults.defaultFallbackColors()
        assertTrue(chain.isNotEmpty())
        for (start in chain.keys) {
            val visited = HashSet<String>()
            var cur: String? = start
            while (cur != null && chain.containsKey(cur)) {
                assertFalse("Cycle detected at $cur", cur in visited)
                visited.add(cur)
                cur = chain[cur]
            }
        }
    }
}
