package com.hazukieq.hkrime.core.multikey

import com.hazukieq.hkrime.core.panel.CandidateItem
import com.hazukieq.hkrime.core.panel.InputCodeSpan
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

class CandidateSelectionTest {
    private var prevProfile: MultiKeyProfile = MultiKeyProfile.active

    @Before
    fun setUp() {
        prevProfile = MultiKeyProfile.active
        MultiKeyTokenBindings.update(emptyMap())
        MultiKeyProfile.active = MultiKeyProfile.Mandarin9Key
    }

    @After
    fun tearDown() {
        MultiKeyTokenBindings.update(emptyMap())
        MultiKeyProfile.active = prevProfile
    }

    private fun boundEnd(item: CandidateItem, code: String, origin: CompositionSession.Origin): Int? =
        CandidateSelection.consumedEnd(CandidateSelection.bind(item, code), code, origin)

    @Test
    fun allOriginsShareTheSamePartialBoundary() {
        CompositionSession.Origin.values().filter { it != CompositionSession.Origin.FALLBACK }.forEach { origin ->
            val item = CandidateItem("太", "tai", 0)
            assertEquals(3, boundEnd(item, "824435478", origin))
        }
    }

    @Test
    fun unknownReadingIsUnresolvedRatherThanComplete() {
        assertNull(boundEnd(CandidateItem("未知", "", 0), "55", CompositionSession.Origin.BAR))
        assertNull(boundEnd(CandidateItem("未知", "???", -1, segment = 1), "43", CompositionSession.Origin.PANEL))
        assertFalse(CandidateSelection.isCurrent("", ""))
        assertFalse(CandidateSelection.isCurrent("old", "new"))
        val before = CandidateSelection.contextKey("same input", 1, 0)
        assertFalse(CandidateSelection.isCurrent(before, CandidateSelection.contextKey("same input", 2, 0)))
        assertFalse(CandidateSelection.isCurrent(before, CandidateSelection.contextKey("same input", 1, 1)))
    }

    @Test
    fun explicitSegmentSplitConsumesOnlyItsOwnSpan() {
        val item = CandidateItem("哥", "ge", -1, segment = com.hazukieq.hkrime.core.panel.INITIAL_CHAR_SEGMENT, restCode = "5478")
        assertEquals(2, boundEnd(item, "435478", CompositionSession.Origin.PANEL))
        assertNull(boundEnd(item.copy(restCode = "wrong"), "435478", CompositionSession.Origin.PANEL))
    }

    @Test
    fun abbreviationAliasesAndPartialTailKeepUnselectedCode() {
        assertEquals(1, CandidateInputBoundary.selectedInputEnd("ka", "55"))
        assertEquals(3, CandidateInputBoundary.selectedInputEnd("tai", "82455"))
        assertEquals(3, CandidateInputBoundary.selectedInputEnd("tai", "824'43"))
        assertEquals("43", CandidateInputBoundary.remainingCodeAfter("tai", "824'43"))
    }

    @Test
    fun aSharedInputPlanKeepsDifferentPrefixReadingsAndOffsetsSeparate() {
        val plan = CandidateInputBoundary.InputPlan("824435478") // tai(824) ge(43) ji(54) pu(78)
        // 同一候選窗口先遇到長詞，再遇到它的短前綴，消費長度不能串用。
        assertEquals(7, CandidateInputBoundary.selectedInputEnd("tai ge ji", plan))
        assertEquals(3, CandidateInputBoundary.selectedInputEnd("tai", plan))
        assertEquals(5, CandidateInputBoundary.selectedInputEnd("tai ge", plan))
        assertEquals(7, CandidateInputBoundary.selectedInputEnd("tai ge ji", plan))
        val quoted = CandidateInputBoundary.InputPlan("824'43'54")
        assertEquals(6, CandidateInputBoundary.selectedInputEnd("tai ge", quoted))
        assertEquals(3, CandidateInputBoundary.selectedInputEnd("tai", quoted))
    }

    @Test
    fun fallbackRequiresAnExplicitConfirmationOfTheEntireCode() {
        val original = CandidateSelection.fallback("jk", "55")
        assertEquals(2, CandidateSelection.consumedEnd(original, "55", CompositionSession.Origin.FALLBACK))
        assertNull(CandidateSelection.consumedEnd(original, "555", CompositionSession.Origin.FALLBACK))
    }

    @Test
    fun clickRequiresABoundSpanAndDoesNotReparseDisplayComment() {
        val code = "824435478"
        val unbound = CandidateItem("太", "tai", 0)
        assertNull(CandidateSelection.consumedEnd(unbound, code, CompositionSession.Origin.BAR))
        val bound = CandidateSelection.bind(unbound, code)
        assertEquals(InputCodeSpan(code, 3, "tai"), bound.inputSpan)
        val displayed = bound.copy(comment = "太 · 任意显示长度 ge ji li pu")
        assertEquals(3, CandidateSelection.consumedEnd(displayed, code, CompositionSession.Origin.BAR))
        assertEquals("tai", displayed.inputSpan!!.reading)
        // 同長度的其他原碼不能借用舊跨度。
        assertNull(CandidateSelection.consumedEnd(bound, "324435478", CompositionSession.Origin.BAR))
        assertNull(
            CandidateSelection.consumedEnd(
                bound.copy(inputSpan = InputCodeSpan(code, 999, "tai")),
                code,
                CompositionSession.Origin.BAR,
            ),
        )
    }

    @Test
    fun punctuationInputIsRoutedToTheEngineNotTheCodeJournal() {
        assertTrue(CompositionInput.isCodeString("824435478"))
        assertTrue(CompositionInput.isCodeString("824' 43"))
        for (input in listOf("/", "、", "，", "÷", "", "824/")) {
            assertFalse("input=$input", CompositionInput.isCodeString(input))
        }
        assertNull(boundEnd(CandidateItem("、", "全角", 0), "/", CompositionSession.Origin.BAR))
        assertNull(boundEnd(CandidateItem("/", "半角", 2), "/", CompositionSession.Origin.BAR))
    }
}
