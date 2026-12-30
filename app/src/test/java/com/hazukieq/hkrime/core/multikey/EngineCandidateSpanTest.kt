package com.hazukieq.hkrime.core.multikey

import com.hazukieq.hkrime.core.PackedCandidates
import com.hazukieq.hkrime.core.panel.CandidateItem
import com.hazukieq.hkrime.core.panel.EngineCandidateSpan
import com.hazukieq.hkrime.core.panel.InputCodeSpan
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

class EngineCandidateSpanTest {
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

    @Test
    fun packedRecordsPreserveEmojiMetadataAndLegacyOrder() {
        val rows = PackedCandidates.parse("加油\u0001ga jiu\u0002💪\u0001〔加油〕\u00010\u00015\u0001ga jiu\u0002空说明\u0001\u00010\u00011\u0001\u0002")
        assertEquals(3, rows.size)
        assertEquals(2, rows[0].size)
        assertEquals("💪", rows[1][0])
        assertEquals(EngineCandidateSpan(0, 5, "ga jiu"), EngineCandidateSpan.fromRow(rows[1]))
        assertEquals("", rows[2][4])
        assertTrue(PackedCandidates.parse(null).isEmpty())
        assertTrue(PackedCandidates.parse("truncated").isEmpty())
    }

    @Test
    fun nativeRangeOutranksDisplayCommentAndKeepsTailAndUndo() {
        val code = "54296824" // jia you tai
        for (label in listOf("〔加油〕", "[加油]", "", "unknown translator hint")) {
            val item = CandidateSelection.bind(
                CandidateItem(
                    "💪",
                    label,
                    3,
                    engineSpan = EngineCandidateSpan(0, 5, "jia you"),
                ),
                code,
            )
            assertEquals(InputCodeSpan(code, 5, "jia you"), item.inputSpan)
            val session = CompositionSession()
            session.input(code)
            assertTrue(
                session.pick(
                    item.text,
                    item.inputSpan!!.reading,
                    CandidateSelection.consumedEnd(item, code, CompositionSession.Origin.PANEL)!!,
                    CompositionSession.Origin.PANEL,
                ),
            )
            assertEquals("824", session.remaining)
            assertNull(session.completed())
            assertFalse(session.allowsCommit("💪"))
            assertEquals(code, session.undo())
        }
    }

    @Test
    fun nativeRangeNeedsExactStartValidEndAndAnEngineIndex() {
        val binder = CandidateSelection.InputBinder("54296", 3)
        val item = CandidateItem("💪", "〔加油〕", 0, engineSpan = EngineCandidateSpan(3, 8, "jia you"))
        assertEquals(InputCodeSpan("54296", 5, "jia you"), binder.bind(item).inputSpan)
        for (span in listOf(
            EngineCandidateSpan(0, 5, "jia you"),
            EngineCandidateSpan(3, 3, "jia you"),
            EngineCandidateSpan(3, 9, "jia you"),
            EngineCandidateSpan(-1, -1, "jia you"),
        )) {
            assertNull(binder.bind(item.copy(engineSpan = span)).inputSpan)
        }
        assertNull(binder.bind(item.copy(index = -1)).inputSpan)
    }

    @Test
    fun nativeRangeCannotBeShortenedByAnAmbiguousReading() {
        val item = CandidateSelection.bind(
            CandidateItem("真实候选", "jia", 0, engineSpan = EngineCandidateSpan(0, 5, "jia")),
            "54296",
        )
        assertEquals(5, item.inputSpan?.end)
    }

    @Test
    fun unknownTranslatorReadingCanSelectButCannotBecomePhoneticLearning() {
        val item = CandidateSelection.bind(
            CandidateItem("💪", "〔加油〕", 0, engineSpan = EngineCandidateSpan(0, 5, "〔加油〕")),
            "54296",
        )
        assertEquals(InputCodeSpan("54296", 5, ""), item.inputSpan)
        val legacy = item.copy(engineSpan = null, inputSpan = null)
        assertNull(CandidateSelection.bind(legacy, "54296").inputSpan)
    }
}
