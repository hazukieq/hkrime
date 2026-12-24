package com.hazukieq.hkrime.core.twelvekey

import com.hazukieq.hkrime.core.panel.CandidateItem
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** Thin-Frontend 推薦層回歸：忠實保留引擎排序與配額，不按字長/是否含漢字在前端丟詞或截斷。 */
class RecommendQuotaTest {

    private fun word(len: Int, idx: Int): CandidateItem {
        val base = 0x4E00 + len * 100 + idx * len
        val text = buildString { repeat(len) { k -> append((base + k).toChar()) } }
        return CandidateItem(text = text, comment = "", index = idx)
    }

    private fun words(len: Int, count: Int, startIdx: Int): List<CandidateItem> =
        (0 until count).map { i -> word(len, startIdx + i) }

    @Test
    fun recommendedWordsPreserveStrictEngineOrderAcrossLengths() {
        val all = listOf(
            word(2, 0), word(3, 1), word(4, 2), word(2, 3), word(4, 4),
            word(3, 5), word(2, 6), word(4, 7), word(3, 8), word(2, 9),
        )
        val picked = TwelveKeySnapshotBuilder.recommendWords(all, emptyList())
        assertEquals(all.map { it.text }, picked.map { it.text })
    }

    @Test
    fun fourCharWordsArePreservedWithoutFrontendQuota() {
        val all = words(4, 6, 0) + words(2, 10, 10)
        val picked = TwelveKeySnapshotBuilder.recommendWords(all, emptyList())
        assertEquals(all.map { it.text }, picked.map { it.text })
    }

    @Test
    fun confirmedTwoSyllablesPreservesEngineOrderAndAppendsFallbackSingleChars() {
        fun spanItem(text: String, end: Int, idx: Int) = CandidateItem(
            text = text,
            comment = "",
            index = idx,
            inputSpan = com.hazukieq.hkrime.core.panel.InputCodeSpan(
                code = "HFBCAGEFCBEAGEF",
                end = end,
                reading = "",
            ),
        )
        val engineWords = listOf(
            spanItem("月影电影", end = 15, idx = 0),
            spanItem("热映电影", end = 15, idx = 1),
            spanItem("月正电影", end = 15, idx = 2),
            spanItem("月影", end = 8, idx = 5),
            spanItem("热映", end = 8, idx = 6),
        )
        val firstChars = listOf(
            CandidateItem(text = "月", comment = "nziet", index = -1),
            CandidateItem(text = "热", comment = "nziet", index = -1),
        )
        val res = com.hazukieq.hkrime.core.panel.RecommendationLayer.confirmed(
            engineWords = engineWords,
            barEngineWords = engineWords,
            firstChars = firstChars,
            confirmedExactEnd = 8,
            codeLength = 15,
            exactCount = 2,
            wantGroups = true,
            remaining = "HFBCAGEFCBEAGEF",
        )
        val texts = res.recommend.map { it.text }
        assertEquals(listOf("月影电影", "热映电影", "月正电影", "月影", "热映", "月", "热"), texts)
    }

    @Test
    fun recommendedLongSentencesPreserveEngineOutputWithoutFrontendTruncation() {
        val long1 = CandidateItem(text = "今天天气真不错", comment = "", index = 0)
        val long2 = CandidateItem(text = "今天天气真好啊", comment = "", index = 1)
        val long3 = CandidateItem(text = "今天天气真舒服", comment = "", index = 2)
        val long4 = CandidateItem(text = "今天天气真暖和", comment = "", index = 3)
        val w2 = word(2, 0)
        val picked = TwelveKeySnapshotBuilder.recommendWords(
            listOf(long1, long2, long3, long4, w2),
            emptyList(),
        )
        assertEquals(listOf("今天天气真不错", "今天天气真好啊", "今天天气真舒服", "今天天气真暖和", w2.text), picked.map { it.text })
    }

    @Test
    fun asciiDictionaryPhrasesSurviveRecommendAndConfirmedExactReading() {
        val commit = CandidateItem(
            text = "commit",
            comment = "ko mit",
            index = 0,
            sourceType = "phrase",
            inputSpan = com.hazukieq.hkrime.core.panel.InputCodeSpan(
                code = "KOMIT",
                end = 5,
                reading = "ko mit",
            ),
        )
        val gemini = CandidateItem(
            text = "gemini",
            comment = "ze mi nai",
            index = 1,
            sourceType = "phrase",
        )
        val char1 = CandidateItem(text = "可", comment = "ko", index = 2, sourceType = "char")

        val recommended = TwelveKeySnapshotBuilder.recommendWords(
            listOf(commit, gemini, char1),
            emptyList(),
        )
        assertTrue("commit should survive recommendWords", recommended.any { it.text == "commit" })
        assertTrue("gemini should survive recommendWords", recommended.any { it.text == "gemini" })

        val confirmed = com.hazukieq.hkrime.core.panel.RecommendationLayer.confirmed(
            engineWords = listOf(commit),
            barEngineWords = listOf(commit, char1),
            firstChars = listOf(char1),
            confirmedExactEnd = 5,
            codeLength = 5,
            exactCount = 2,
            wantGroups = true,
            remaining = "KOMIT",
        )
        assertEquals("commit", confirmed.recommend.first().text)
    }

    @Test
    fun surrogatePairSingleCharIsRecognizedAsSingleChar() {
        val ngai = CandidateItem(text = "\uD840\uDE8E", comment = "ngai", index = 0, sourceType = "char")
        val w2 = CandidateItem(text = "你好", comment = "ni hau", index = 1, sourceType = "phrase")
        val picked = TwelveKeySnapshotBuilder.recommendWords(listOf(w2, ngai), emptyList())
        assertTrue("surrogate pair single char 𠊎 should be kept", picked.any { it.text == "\uD840\uDE8E" })
    }

    @Test
    fun engineOrderWordsAndSingleCharsArePreservedWithoutDroppingEither() {
        val manyTwoChar = words(2, 40, 0)
        val singles = listOf(
            CandidateItem(text = "雨", comment = "ji", index = 50),
            CandidateItem(text = "医", comment = "ji", index = 51),
        )
        val picked = TwelveKeySnapshotBuilder.recommendWords(manyTwoChar + singles, emptyList())
        assertEquals(42, picked.size)
        assertEquals(listOf("雨", "医"), picked.takeLast(2).map { it.text })
    }

    @Test
    fun incompleteSentenceIsFilteredWhilePrefixPhraseBeforeAsciiIsPreserved() {
        val code = "NGAGOKDETKOJIKOMITLIAU"
        val partialSentence = CandidateItem(
            text = "我觉得可以科",
            comment = "nga gok det ko ji ko",
            index = 0,
            sourceType = "sentence",
            inputSpan = com.hazukieq.hkrime.core.panel.InputCodeSpan(code = code, end = 15, reading = ""),
        )
        val prefixPhrase = CandidateItem(
            text = "我觉得可以",
            comment = "nga gok det ko ji",
            index = 1,
            sourceType = "phrase",
            inputSpan = com.hazukieq.hkrime.core.panel.InputCodeSpan(code = code, end = 13, reading = ""),
        )
        val fullSentence = CandidateItem(
            text = "我觉得可以科密了",
            comment = "nga gok det ko ji ko mit liau",
            index = 2,
            sourceType = "sentence",
            inputSpan = com.hazukieq.hkrime.core.panel.InputCodeSpan(code = code, end = code.length, reading = ""),
        )
        val res = com.hazukieq.hkrime.core.panel.RecommendationLayer.confirmed(
            engineWords = listOf(fullSentence, partialSentence, prefixPhrase),
            barEngineWords = listOf(fullSentence, partialSentence, prefixPhrase),
            firstChars = emptyList(),
            confirmedExactEnd = 0,
            codeLength = code.length,
            exactCount = 0,
            wantGroups = true,
            remaining = code,
        )
        assertEquals(listOf("我觉得可以科密了", "我觉得可以"), res.recommend.map { it.text })
    }

    @Test
    fun emojiAndKaomojiSinkToTailWithoutDisplacingNormalWords() {
        val normal1 = CandidateItem(text = "你好", comment = "ni hau", index = 0, sourceType = "phrase")
        val emoji = CandidateItem(
            text = "👋",
            comment = "ni hau",
            index = 1,
            sourceType = "phrase",
            openccModified = true,
        )
        val normal2 = CandidateItem(text = "你搞", comment = "ni gau", index = 2, sourceType = "phrase")
        val picked = TwelveKeySnapshotBuilder.recommendWords(listOf(normal1, emoji, normal2), emptyList())
        assertEquals(listOf("你好", "你搞", "👋"), picked.map { it.text })
    }

    @Test
    fun singleCharModePrioritizesSingleCharsAndSurrogatePairs() {
        val phrase = CandidateItem(text = "你好", comment = "ni hau", index = 0, sourceType = "phrase")
        val ngai = CandidateItem(text = "\uD840\uDE8E", comment = "ngai", index = 1, sourceType = "char")
        val wo = CandidateItem(text = "我", comment = "nga", index = 2, sourceType = "char")
        val picked = com.hazukieq.hkrime.core.panel.RecommendationLayer.recommendWords(
            engineCandidates = listOf(phrase, ngai, wo),
            fallbackChars = emptyList(),
            remaining = "NG",
        )
        assertEquals(listOf("你好", "\uD840\uDE8E", "我"), picked.map { it.text })
    }

    @Test
    fun singleSyllableExactModePrioritizesFirstCharsBeforePhrases() {
        val phrase = CandidateItem(text = "你好", comment = "ni hau", index = 0, sourceType = "phrase")
        val c1 = CandidateItem(text = "你", comment = "ni", index = -1, sourceType = "char")
        val c2 = CandidateItem(text = "泥", comment = "ni", index = -1, sourceType = "char")
        val res = com.hazukieq.hkrime.core.panel.RecommendationLayer.confirmed(
            engineWords = listOf(phrase),
            barEngineWords = listOf(phrase),
            firstChars = listOf(c1, c2),
            confirmedExactEnd = 2,
            codeLength = 2,
            exactCount = 1,
            wantGroups = true,
            remaining = "NI",
        )
        assertEquals(listOf("你", "泥", "你好"), res.recommend.map { it.text })
    }

    @Test
    fun deduplicationPreservesFirstOccurrenceInEngineOrder() {
        val a1 = CandidateItem(text = "commit", comment = "ko mit", index = 0, sourceType = "phrase")
        val b = CandidateItem(text = "科密", comment = "ko mit", index = 1, sourceType = "phrase")
        val a2 = CandidateItem(text = "commit", comment = "ko mit", index = 2, sourceType = "phrase")
        val picked = TwelveKeySnapshotBuilder.recommendWords(listOf(a1, b, a2), emptyList())
        assertEquals(listOf("commit", "科密"), picked.map { it.text })
        assertEquals(0, picked.first().index)
    }

    @Test
    fun mixedAsciiCjkLongSentenceSurvivesConfirmedWithoutTruncation() {
        val code = "NGAGOKDETKOJIKOMITLIAU"
        val learned = CandidateItem(
            text = "我觉得可以commit了",
            comment = "nga gok det ko ji ko mit liau",
            index = 0,
            sourceType = "phrase",
            inputSpan = com.hazukieq.hkrime.core.panel.InputCodeSpan(code = code, end = code.length, reading = ""),
        )
        val res = com.hazukieq.hkrime.core.panel.RecommendationLayer.confirmed(
            engineWords = listOf(learned),
            barEngineWords = listOf(learned),
            firstChars = emptyList(),
            confirmedExactEnd = 0,
            codeLength = code.length,
            exactCount = 0,
            wantGroups = true,
            remaining = code,
        )
        assertEquals(listOf("我觉得可以commit了"), res.recommend.map { it.text })
    }

    @Test
    fun withFirstSegmentCharsInjectsSingleCharIntoBarWhenEngineWordsFillFirstScreen() {
        val barWords = words(2, 6, 0)
        val firstChar = CandidateItem(text = "我", comment = "nga", index = -1, sourceType = "char")
        val res = com.hazukieq.hkrime.core.panel.RecommendationLayer.confirmed(
            engineWords = barWords,
            barEngineWords = barWords,
            firstChars = listOf(firstChar),
            confirmedExactEnd = 3,
            codeLength = 6,
            exactCount = 1,
            wantGroups = false,
            remaining = "NGAGOK",
        )
        assertTrue(
            "first-screen bar should include fallback single char",
            res.barEntries.take(5).any { it.text == "我" },
        )
    }

    @Test
    fun isSingleCjkCharHandlesSurrogatePairsAndRejectsAsciiWords() {
        assertTrue(com.hazukieq.hkrime.core.panel.CandidateRanking.isSingleCjkChar("我"))
        assertTrue(com.hazukieq.hkrime.core.panel.CandidateRanking.isSingleCjkChar("\uD840\uDE8E"))
        assertEquals(false, com.hazukieq.hkrime.core.panel.CandidateRanking.isSingleCjkChar("commit"))
        assertEquals(false, com.hazukieq.hkrime.core.panel.CandidateRanking.isSingleCjkChar("你好"))
    }
}
