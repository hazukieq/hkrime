package com.hazukieq.hkrime.core.panel

import com.hazukieq.hkrime.core.multikey.CompositionSession
import com.hazukieq.hkrime.core.multikey.MultiKeyProfile
import com.hazukieq.hkrime.core.multikey.MultiKeySnapshotBuilder
import com.hazukieq.hkrime.core.multikey.MultiKeyTokenBindings
import com.hazukieq.hkrime.core.multikey.PhoneticSelection
import com.hazukieq.hkrime.core.multikey.PhonologySpec
import com.hazukieq.hkrime.core.multikey.PreeditPresentation
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

class PanelNavigationTest {

    private var prevProfile: MultiKeyProfile = MultiKeyProfile.active
    private var prevSpec: PhonologySpec = PhonologySpec.active

    @Before
    fun setUp() {
        prevProfile = MultiKeyProfile.active
        prevSpec = PhonologySpec.active
        MultiKeyTokenBindings.update(emptyMap())
        MultiKeyProfile.active = MultiKeyProfile.Mandarin9Key
    }

    @After
    fun tearDown() {
        PreeditPresentation.invalidate("")
        MultiKeyTokenBindings.update(emptyMap())
        PhonologySpec.updateActive(prevSpec)
        MultiKeyProfile.active = prevProfile
    }

    private fun snapshot(code: String, candidates: List<CandidateItem> = emptyList(), raw: String = code): PanelSnapshot =
        MultiKeySnapshotBuilder.build(
            EngineLocalState(code, 0, code, "", raw),
            candidatesOverride = candidates,
        )

    /** 多鍵模式：左列是音節/首拼確認行（無冗餘「推荐」tab）、右列固定當前確認序列的候選；導航與預覽都不消費原碼。 */
    @Test
    fun leftConfirmRowsAreDecoupledFromTheRightGrid() {
        val original = "82453725322" // tai ke pa le ba
        val cands = listOf(
            CandidateItem("太可怕了吧", "tai ke pa le ba", 0, engineSpan = EngineCandidateSpan(0, original.length, "tai ke pa le ba")),
            CandidateItem("太", "tai", 1, engineSpan = EngineCandidateSpan(0, 3, "tai")),
        )
        val snap = snapshot(original, cands)
        val navigation = PanelNavigation()
        navigation.submit(snap)
        // 右列載體使用 RECOMMEND_SEGMENT，而左列 UI 只展示非空音節/字母行（不顯示「推荐」tab）
        assertEquals(RECOMMEND_SEGMENT, navigation.groups.first().segment)
        assertTrue("右列應有候選", navigation.groups.first().items.isNotEmpty())
        val visibleLeftLabels = navigation.groups
            .filter { it.segment != RECOMMEND_SEGMENT && it.reading.isNotBlank() }
            .map { it.reading }
        assertTrue("左列應有完整音節確認行", "tai" in visibleLeftLabels)
        assertTrue("左列應有首拼確認行", navigation.groups.any { it.segment == INITIAL_LETTER_SEGMENT })
        assertTrue("左列不得出現「推荐」tab", "推荐" !in visibleLeftLabels)
        assertTrue(navigation.groups.all { it.segment == RECOMMEND_SEGMENT || it.segment <= 0 })

        val session = CompositionSession()
        session.input(original)
        val before = session.picks
        repeat(30) {
            navigation.select(0, "", snap.contextKey)
            PreeditPresentation.publish(snap, session.selectedText)
            PreeditPresentation.render("garbled display $it", session.remaining)
            PreeditPresentation.preview("garbled display $it", session.remaining)
            assertEquals(original, session.remaining)
            assertEquals(before, session.picks)
            assertNull(session.completed())
        }
    }

    @Test
    fun staleLeftClicksAreRejectedAndSubmitKeepsGridActive() {
        val navigation = PanelNavigation()
        val first = snapshot(
            "46",
            listOf(CandidateItem("好", "hao", 0, engineSpan = EngineCandidateSpan(0, 2, "hao"))),
        )
        navigation.submit(first)
        val ho = navigation.groups.indexOfFirst { it.reading == "go" || it.reading == "ho" || it.reading == "g" }
        assertTrue("46 的確認行應含合法行", ho >= 0)
        val reading = navigation.groups[ho].reading
        assertTrue(navigation.select(ho, reading, first.contextKey))
        assertEquals(reading, navigation.groups[navigation.activeIndex].reading)
        assertFalse("舊 contextKey 的左列點擊必須拒絕", navigation.select(ho, reading, "stale"))
        assertFalse(navigation.select(999, reading, first.contextKey))
        navigation.submit(
            snapshot("824", listOf(CandidateItem("太", "tai", 0, engineSpan = EngineCandidateSpan(0, 3, "tai")))),
        )
        assertEquals(RECOMMEND_SEGMENT, navigation.groups[navigation.activeIndex].segment)
        assertFalse(navigation.select(ho, reading, first.contextKey))
    }

    @Test
    fun multiSyllableConfirmAdvancesPastNzinAndRetainsKoPaPhrase() {
        val hakkaSpec = PhonologySpec.fromJson(
            """
            {"present":true,"multigraphs":["th","nz","ng"],"initialOnlyTokens":["th","nz","ng"],
             "singles":["b","c","d","f","g","h","j","k","l","m","n","p","q","s","t","v","z"],
             "zeroVowels":["a","e","i","o","u"],"syllabicConsonants":["m","ng"],
             "suffixOnly":["r"],"abbrevEnabled":true,"abbrevIncludeZeroVowels":false}
            """.trimIndent(),
        )
        PhonologySpec.updateActive(hakkaSpec)
        MultiKeyProfile.active = MultiKeyProfile.forSchemaDriven("12key")
        val bindings = mapOf(
            'A' to listOf("z", "j"),
            'B' to listOf("v", "u", "r"),
            'C' to listOf("m", "n", "o"),
            'D' to listOf("g", "h", "i"),
            'E' to listOf("d", "e", "f"),
            'F' to listOf("a", "b", "c"),
            'G' to listOf("nz"),
            'H' to listOf("k", "l"),
            'I' to listOf("q", "t"),
            'J' to listOf("p", "s"),
        )
        MultiKeyTokenBindings.update(bindings)
        // zung(ABCD) fa(EF) nzin(GDC) min(CDC) kiung(HDBCD) fo(EC) get(DEI)
        val fullCode = "ABCDEFGDCCDCHDBCDECDEI"
        val session = CompositionSession()
        session.input(fullCode)
        for (syll in listOf("zung", "fa", "nzin", "min", "kiung", "fo", "get")) {
            assertTrue("確認音節 $syll 應成功推進", session.confirmPhonetic(syll, initialOnly = false))
        }
        assertEquals(listOf("zung", "fa", "nzin", "min", "kiung", "fo", "get"), session.phonetics.map { it.reading })
        assertEquals("", session.pending)

        // ko(HC) pa(JF): 兩段確認後仍應保留「可怕」(ko pa) 完整詞組候選
        val kopaCode = "HCJF"
        val snap = MultiKeySnapshotBuilder.build(
            EngineLocalState(kopaCode, 0, kopaCode, "", kopaCode),
            wantGroups = true,
            candidatesOverride = listOf(
                CandidateItem("可怕", "ko pa", 0, engineSpan = EngineCandidateSpan(0, 4, "ko pa")),
            ),
            phonetics = listOf(
                PhoneticSelection("ko", "HC", initialOnly = false),
                PhoneticSelection("pa", "JF", initialOnly = false),
            ),
        )
        assertTrue(snap.recommend.any { it.text == "可怕" })
        assertTrue(snap.barEntries.any { it.text == "可怕" })
    }
}
