package com.hazukieq.hkrime.core.multikey

import com.hazukieq.hkrime.core.panel.CandidateItem
import com.hazukieq.hkrime.core.panel.EngineCandidateSpan
import com.hazukieq.hkrime.core.panel.EngineLocalState
import com.hazukieq.hkrime.core.panel.InputCodeSpan
import com.hazukieq.hkrime.core.panel.RecommendationLayer
import com.hazukieq.hkrime.core.panel.SYNTHETIC_SEGMENT
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/**
 * 長碼防退化驗證：
 * 1. 已廢除逐鍵假詞合成（SYNTHETIC_SEGMENT），候選條 #0 永遠保持真實引擎候選；
 * 2. 未覆蓋尾碼由 PreeditPresentation 純展示具象化為可讀小寫拼音/首拼，不裸露內部句柄；
 * 3. 長句前綴成句保底（RecommendationLayer.injectPrefixSentences）重綁 inputSpan 確保可點擊截斷，且候選條與面板分層配額。
 */
class LongCodeSynthTest {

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
        MultiKeyTokenBindings.update(emptyMap())
        PhonologySpec.updateActive(prevSpec)
        MultiKeyProfile.active = prevProfile
    }

    @Test
    fun unclosedTrailingKeyKeepsRealEngineFirstWithoutFakeSynthesis() {
        val code = "9642653634648"
        val prefix = CandidateItem(
            text = "我敢肯定",
            comment = "wo gan ken ding",
            index = 0,
            engineSpan = EngineCandidateSpan(0, 12, "wo gan ken ding"),
        )
        val snap = MultiKeySnapshotBuilder.build(
            EngineLocalState(code, 0, code, "", code),
            candidatesOverride = listOf(prefix),
            wantGroups = false,
        )
        val first = snap.barItems.firstOrNull()
        assertNotNull(first)
        assertEquals("我敢肯定", first!!.text)
        assertTrue(snap.barItems.none { it.segment == SYNTHETIC_SEGMENT })
    }

    @Test
    fun preeditReadableCodeTranslatesUnclosedKeysWithoutRawLeak() {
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
        MultiKeyTokenBindings.update(
            mapOf(
                'A' to listOf("k", "l"),
                'B' to listOf("th"),
                'C' to listOf("d", "e", "f"),
            ),
        )
        val rendered = PreeditPresentation.renderReadableCode("ABC")
        assertTrue("應翻譯為小寫可讀拼音，實際: $rendered", rendered.isNotEmpty())
        assertFalse("不得殘留大寫鍵位原碼: $rendered", rendered.any { it in 'A'..'Z' })
        assertTrue("應包含 th 聲母: $rendered", rendered.contains("th"))
    }

    @Test
    fun injectPrefixSentencesRebindsSpanForClickAndDifferentiatesBarVsPanel() {
        val fullCode = "964362362894434" // 15 鍵
        val base = listOf(
            CandidateItem(
                text = "我根本不知得车系",
                comment = "wo gen ben bu zhi de che xi",
                index = 0,
                inputSpan = InputCodeSpan(fullCode, fullCode.length, "wo gen ben bu zhi de che xi"),
            ),
            CandidateItem(
                text = "我",
                comment = "wo",
                index = 1,
                inputSpan = InputCodeSpan(fullCode, 2, "wo"),
            ),
        )
        val p1 = CandidateItem("我根本", "wo gen ben", -1, inputSpan = InputCodeSpan(fullCode.substring(0, 6), 6, "wo gen ben"))
        val p2 = CandidateItem("我根本不", "wo gen ben bu", -1, inputSpan = InputCodeSpan(fullCode.substring(0, 8), 8, "wo gen ben bu"))
        val p3 = CandidateItem("我根本不知得", "wo gen ben bu zhi de", -1, inputSpan = InputCodeSpan(fullCode.substring(0, 11), 11, "wo gen ben bu zhi de"))
        val p4 = CandidateItem("我根本不知得其", "wo gen ben bu zhi de qi", -1, inputSpan = InputCodeSpan(fullCode.substring(0, 13), 13, "wo gen ben bu zhi de qi"))
        val prefixes = listOf(p4, p3, p2, p1)

        val bar = RecommendationLayer.injectPrefixSentences(base, prefixes, fullCode, limit = 12, maxInject = 2, minGapChars = 2)
        assertEquals("我根本不知得车系", bar[0].text)
        assertEquals("我根本不知得其", bar[1].text)
        assertEquals("我根本不", bar[2].text)
        assertEquals("我", bar[3].text)
        assertEquals(fullCode, bar[1].inputSpan?.code)
        assertEquals(13, CandidateSelection.consumedEnd(bar[1], fullCode, CompositionSession.Origin.BAR))
        assertEquals(fullCode.substring(13), bar[1].restCode)

        val panel = RecommendationLayer.injectPrefixSentences(base, prefixes, fullCode, limit = 20, maxInject = 4, minGapChars = 1)
        assertEquals(
            listOf("我根本不知得车系", "我根本不知得其", "我根本不知得", "我根本不", "我根本", "我"),
            panel.map { it.text },
        )
    }
}
