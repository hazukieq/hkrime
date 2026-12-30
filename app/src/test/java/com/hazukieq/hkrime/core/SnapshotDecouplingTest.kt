package com.hazukieq.hkrime.core

import com.hazukieq.hkrime.core.multikey.CandidateSelection
import com.hazukieq.hkrime.core.multikey.MultiKeyProfile
import com.hazukieq.hkrime.core.multikey.MultiKeySnapshotBuilder
import com.hazukieq.hkrime.core.multikey.MultiKeyTokenBindings
import com.hazukieq.hkrime.core.multikey.PhoneticSelection
import com.hazukieq.hkrime.core.panel.CandidateItem
import com.hazukieq.hkrime.core.panel.EngineLocalState
import com.hazukieq.hkrime.core.panel.PanelTuning
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/** 驗證 bar/full 候選條、preedit 與兜底一致，不受面板開合影響。 */
class SnapshotDecouplingTest {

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

    private fun local(code: String) = EngineLocalState(
        input = code,
        consumedEnd = 0,
        remaining = code,
        segmentsKey = "",
    )

    private val de5Candidates = listOf(
        CandidateItem("的", "de", 0),
        CandidateItem("得", "de", 1),
        CandidateItem("地", "di", 2),
    )

    @Test
    fun barAndFullSnapshotsCarrySameCandidateContent() {
        val bar = MultiKeySnapshotBuilder.build(
            local("335"),
            wantGroups = false,
            candidatesOverride = de5Candidates,
        )
        val full = MultiKeySnapshotBuilder.build(
            local("335"),
            wantGroups = true,
            candidatesOverride = de5Candidates,
        )
        assertEquals(
            "候選條內容不能因 wantGroups 而變：bar=${bar.barEntries.map { it.text }} full=${full.barEntries.map { it.text }}",
            bar.barEntries.map { it.text },
            full.barEntries.map { it.text },
        )
        assertEquals("previewText 不能受面板影響", bar.previewText, full.previewText)
        assertEquals("inlineText 不能受面板影響", bar.inlineText, full.inlineText)
        assertNull("有候選就不該兜底（bar）", bar.fallback)
        assertNull("有候選就不該兜底（full）", full.fallback)
        assertTrue("full 模式必須建出分組", full.groups.isNotEmpty())
    }

    /** 面板全量枚舉不得改變固定條的順序與去重結果。 */
    @Test
    fun barIsUnaffectedByFullPanelEnumeration() {
        val code = "64426"
        val candidates = (0 until 80).map { i ->
            CandidateItem("候选$i", "ni hao", i)
        }
        val bar = MultiKeySnapshotBuilder.build(
            local(code),
            maxCandidates = PanelTuning.BAR_CANDIDATES,
            wantGroups = false,
            candidatesOverride = candidates,
        )
        val full = MultiKeySnapshotBuilder.build(
            local(code),
            maxCandidates = PanelTuning.MAX_CANDIDATES,
            wantGroups = true,
            candidatesOverride = candidates,
        )
        assertEquals(
            "候選條不能因展開面板（枚舉 600）而變：bar=${bar.barEntries.map { it.text }} " +
                "full=${full.barEntries.map { it.text }}",
            bar.barEntries.map { it.text },
            full.barEntries.map { it.text },
        )
        assertEquals("previewText 也要一致", bar.previewText, full.previewText)
    }

    @Test
    fun fallbackOnlyWhenEngineHasNoCandidates() {
        val empty = MultiKeySnapshotBuilder.build(
            local("9999"),
            wantGroups = false,
            candidatesOverride = emptyList(),
        )
        assertTrue("引擎沒候選時才兜底", empty.fallback != null)
        assertFalse("兜底快照不該自稱有候選", empty.hasCandidates)
    }

    @Test
    fun preeditUsesBarFirstCandidateRegardlessOfPanelState() {
        val bar = MultiKeySnapshotBuilder.build(
            local("335"),
            wantGroups = false,
            candidatesOverride = de5Candidates,
        )
        val full = MultiKeySnapshotBuilder.build(
            local("335"),
            wantGroups = true,
            candidatesOverride = de5Candidates,
        )
        val first = bar.barItems.first()
        val rendered = MultiKeyProfile.Mandarin9Key.rewritePreedit("33 5\u2038", first.text, first.comment, "335")
        assertEquals("de j", rendered)
        val fullFirst = full.barItems.first()
        assertEquals(rendered, MultiKeyProfile.Mandarin9Key.rewritePreedit("33 5\u2038", fullFirst.text, fullFirst.comment, "335"))
    }

    @Test
    fun phoneticContextKeySurvivesAsyncRefreshAndRejectsStaleDepth() {
        val base = MultiKeySnapshotBuilder.build(
            local("335335"),
            wantGroups = false,
            candidatesOverride = listOf(CandidateItem("的", "de", 0)),
        )
        val p1 = listOf(PhoneticSelection("de", "33", initialOnly = false))
        val optimistic = MultiKeySnapshotBuilder.optimisticPhonetic(base, "335335", p1)!!
        val clickedKey = CandidateSelection.phoneticContextKey(
            optimistic.remaining,
            optimistic.phonetics.size,
        )
        assertTrue(
            "樂觀推進後的有效音節點擊應被放行",
            CandidateSelection.isCurrent(
                clickedKey,
                CandidateSelection.phoneticContextKey("335335", 1),
            ),
        )
        assertFalse(
            "過期確認深度必須攔截",
            CandidateSelection.isCurrent(
                clickedKey,
                CandidateSelection.phoneticContextKey("335335", 2),
            ),
        )
        assertFalse(
            "已變化的剩餘碼必須攔截",
            CandidateSelection.isCurrent(
                clickedKey,
                CandidateSelection.phoneticContextKey("33533", 1),
            ),
        )
    }
}
