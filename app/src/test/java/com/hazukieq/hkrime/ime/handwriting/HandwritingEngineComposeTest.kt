package com.hazukieq.hkrime.ime.handwriting

import org.junit.Assert.assertEquals
import org.junit.Test

class HandwritingEngineComposeTest {

    @Test
    fun digitsAreNotHijackedByChineseKenlm() {
        val slot0 = listOf(
            HandwritingEngine.Result("3", ""),
            HandwritingEngine.Result("了", "liau"),
        )
        val slot1 = listOf(
            HandwritingEngine.Result("2", ""),
            HandwritingEngine.Result("二", "ngi"),
        )
        // Simulate Chinese KenLM giving high score to "了2" and very low OOV score to "32"
        val res = HandwritingEngine.composeStackedSlots(
            slots = listOf(slot0, slot1),
            lmScorer = { text -> if (text.contains('了')) -2.0f else -13.0f },
            readingLookup = { "" },
        )
        assertEquals("32", res[0].text)
        assertEquals("二", res[1].text)
    }

    @Test
    fun cjkSlotsStillUseKenlmAndShowOnlyOneComposedSentence() {
        val slot0 = listOf(
            HandwritingEngine.Result("不", "but"),
            HandwritingEngine.Result("下", "ha"),
        )
        val slot1 = listOf(
            HandwritingEngine.Result("耍", "sa"),
            HandwritingEngine.Result("要", "jau"),
            HandwritingEngine.Result("西", "si"),
        )
        val res = HandwritingEngine.composeStackedSlots(
            slots = listOf(slot0, slot1),
            lmScorer = { text -> if (text == "不要") -1.0f else -8.0f },
            readingLookup = { if (it == "不要") "but jau" else "" },
        )
        assertEquals("不要", res[0].text)
        assertEquals("but jau", res[0].reading)
        // #2..#3 are last slot's alternatives, followed by unpinned earlier slot's alt
        assertEquals(listOf("不要", "耍", "西", "下"), res.map { it.text })
        assertEquals(-1, res[0].sourceSlotIdx)
        assertEquals(1, res[1].sourceSlotIdx)
        assertEquals(0, res[3].sourceSlotIdx)
    }

    @Test
    fun pinnedFirstSlotIsNeverOverwrittenByKenlmWhenNextCharArrives() {
        val slot0Pinned = HandwritingEngine.Slot(
            candidates = listOf(
                HandwritingEngine.Result("手", "su"),
                HandwritingEngine.Result("于", "ji"),
            ),
            pinned = true,
        )
        val slot1 = HandwritingEngine.Slot(
            candidates = listOf(
                HandwritingEngine.Result("写", "thia"),
            ),
            pinned = false,
        )
        // Even if KenLM prefers "于写", pinned slot 0 ("手") must stay locked
        val res = HandwritingEngine.composeSlots(
            slots = listOf(slot0Pinned, slot1),
            lmScorer = { text -> if (text == "于写") -1.0f else -10.0f },
            readingLookup = { "su thia" },
        )
        assertEquals("手写", res[0].text)
        assertEquals(true, res[0].isPinnedComposed)

        // Single pinned slot also marks #1 as pinned composed, while unpinned single slot does not
        val singlePinned = HandwritingEngine.composeSlots(listOf(slot0Pinned))
        assertEquals(true, singlePinned[0].isPinnedComposed)
        assertEquals(false, singlePinned[1].isPinnedComposed)
        val singleUnpinned = HandwritingEngine.composeSlots(listOf(slot1))
        assertEquals(false, singleUnpinned[0].isPinnedComposed)
    }

    @Test
    fun lengthNormalizedKenlmDoesNotDemoteMultiCharTop1BelowSingleChar() {
        val ranked = HandwritingEngine.rerankMultiCharCandidates(
            candidates = listOf("连写", "连", "涟写"),
            lmScorer = { text ->
                when (text) {
                    "连" -> -3.5f
                    "连写" -> -7.2f // raw sum is lower than 1-char "连", but avg per char (-3.6) is nearly identical
                    else -> -12.0f
                }
            },
        )
        assertEquals("连写", ranked[0])
    }
}
