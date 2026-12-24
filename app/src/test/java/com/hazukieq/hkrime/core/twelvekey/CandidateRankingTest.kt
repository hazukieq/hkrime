package com.hazukieq.hkrime.core.twelvekey

import com.hazukieq.hkrime.core.panel.CandidateItem
import com.hazukieq.hkrime.core.panel.CandidateRanking

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * 固定候選區 + 展開面板的排序規則測試（純 JVM，不點 UI）。
 *
 * 兩個版塊的規則都是「比較鍵的字典序 + 穩定排序」，最容易在後續改動裡悄悄回歸；
 * 這裡把每一級比較鍵、分區、截斷、分組都覆蓋到，並用真實字表/詞表做一次數據校驗。
 */
class CandidateRankingTest {

    private fun item(text: String, comment: String = "", index: Int = 0, segment: Int = -1) =
        CandidateItem(text = text, comment = comment, index = index, segment = segment)

    // ------------------------------------------------------------------ 固定候選區

    @Test
    fun `isWordLike accepts 2 plus chars containing CJK`() {
        assertTrue(CandidateRanking.isWordLike("你好"))
        assertTrue(CandidateRanking.isWordLike("㐀㐁")) // 擴展 A（0x3400..0x4DBF）
        assertTrue(CandidateRanking.isWordLike("b站"))
        assertFalse(CandidateRanking.isWordLike("")) // 空
        assertFalse(CandidateRanking.isWordLike("你")) // 單字
        assertFalse(CandidateRanking.isWordLike("abc")) // 純拉丁
        assertFalse(CandidateRanking.isWordLike("(＞﹏＜)")) // 顏文字（無漢字）
    }

    @Test
    fun `rankBar keeps engine order, truncates and drops empties`() {
        val ranked = listOf(
            item("以", index = 0),
            item("你好", index = 1),
            item("", index = 2), // 空文字不顯示
            item("而", index = 3),
            item("爾雅", index = 4),
            item("abc", index = 5),
        )
        val bar = CandidateRanking.rankBar(ranked, barSize = 4)
        assertEquals(listOf("以", "你好", "而", "爾雅"), bar.map { it.text })
        // 原始下標必須保留（點擊要回傳引擎全局下標）
        assertEquals(listOf(0, 1, 3, 4), bar.map { it.index })
    }

    @Test
    fun `rankBar does not put words before single chars`() {
        // 詞與單字保留引擎順序。
        val ranked = listOf(
            item("以", index = 0),
            item("你好", index = 1),
            item("而", index = 2),
            item("爾雅", index = 3),
        )
        val bar = CandidateRanking.rankBar(ranked, barSize = 12)
        assertEquals(listOf("以", "你好", "而", "爾雅"), bar.map { it.text })
    }

    @Test
    fun `rankBar dedupes identical texts but keeps engine order`() {
        val ranked = listOf(
            item("半截碼", "ban zet ma", 0),
            item("半截碼", "ban zet ma", 1),
            item("半截", "ban zet", 2),
            item("半", "ban", 3),
        )
        val bar = CandidateRanking.rankBar(ranked, barSize = 12)
        assertEquals(listOf("半截碼", "半截", "半"), bar.map { it.text })
        assertEquals(listOf(0, 2, 3), bar.map { it.index })
    }

    @Test
    fun `rankBar on empty or blank input returns what remains`() {
        assertEquals(emptyList<CandidateItem>(), CandidateRanking.rankBar(emptyList(), barSize = 12))
        assertEquals(
            emptyList<CandidateItem>(),
            CandidateRanking.rankBar(listOf(item("", index = 0), item("", index = 1)), barSize = 12),
        )
    }

    @Test
    fun `rankBar keeps engine order among single chars`() {
        val ranked = (1..20).map { item("字$it", index = it) }
        val bar = CandidateRanking.rankBar(ranked, barSize = 12)
        assertEquals(12, bar.size)
        assertEquals((1..12).toList(), bar.map { it.index })
    }

    // ------------------------------------------------------------------ 展開面板

    @Test
    fun `groupCandidates puts single syllable groups first and blank comment last`() {
        val items = listOf(
            item("你好", comment = "ni hau", index = 0),
            item("惹", comment = "nzia", index = 1),
            item("而已", comment = "nzi ji", index = 2),
            item("以", comment = "ji", index = 3),
            item("…字", comment = "", index = 4),
            item("", comment = "x", index = 5), // 空文字被丟棄
        )
        val groups = CandidateRanking.groupCandidates(items, blankReading = "…", maxGroups = 200)
        // 單音節組最前（ji → nzia），再按音節數升序，空讀音（…）永遠最後
        assertEquals(listOf("ji", "nzia", "ni hau", "nzi ji", "…"), groups.map { it.reading })
        assertEquals(listOf("ji"), groups[0].syllables)
        assertTrue(groups.last().syllables.isEmpty())
        assertEquals(listOf("惹"), groups[1].items.map { it.text })
    }

    @Test
    fun `groupCandidates preserves item order inside a group and caps group count`() {
        val items = (1..5).map { item("字$it", comment = "ji", index = it) } +
            (1..5).map { item("詞$it", comment = "ji ha", index = 100 + it) }
        val groups = CandidateRanking.groupCandidates(items)
        assertEquals(2, groups.size)
        assertEquals((1..5).toList(), groups[0].items.map { it.index })
        val capped = CandidateRanking.groupCandidates(items, maxGroups = 1)
        assertEquals(1, capped.size)
    }

    // ------------------------------------------------------------------ 真實數據校驗

    private val assetDir = File("src/main/assets/hkrime/dicts")

    @Test
    fun `real data - bar preserves mixed engine order`() {
        val words = ArrayList<String>()
        File(assetDir, "hakka_general.tsv").forEachLine { raw ->
            if (words.size >= 5) return@forEachLine
            if (raw.isBlank() || raw.startsWith("#") || raw.contains(':')) return@forEachLine
            val word = raw.substringBefore('\t').trim()
            if (word.length >= 2 && CandidateRanking.isWordLike(word) && word !in words) words.add(word)
        }
        assertTrue("必須使用當前進口詞表", words.size >= 5)
        val singles = listOf("以", "而", "如", "意")
        val engine = singles.mapIndexed { i, ch -> item(ch, comment = "ji", index = i) } +
            words.mapIndexed { i, w -> item(w, comment = "ji ji", index = 100 + i) }
        val bar = CandidateRanking.rankBar(engine, barSize = 9)
        // 單字在前或詞在前都不作類型分區。
        assertEquals(engine.take(9).map { it.text }, bar.map { it.text })
        assertEquals(engine.take(9).map { it.index }, bar.map { it.index })
    }

    // ------------------------------------------------------------------ 推薦組（候選條續頁）

    @Test
    fun `fullBarOrder keeps given order and dedupes texts`() {
        // 混排結果只按文字去重，不另作詞/字分區。
        val ranked = listOf(
            item("以", index = 0),
            item("你好", index = 1),
            item("爾雅", index = 2),
            item("吧", index = 3),
        )
        assertEquals(listOf("以", "你好", "爾雅", "吧"), CandidateRanking.fullBarOrder(ranked).map { it.text })
    }

    @Test
    fun `fullBarOrder dedupes by text keeping the first occurrence`() {
        val ranked = listOf(
            item("你好", index = 0),
            item("以", index = 1),
            item("你好", index = 2),
        )
        assertEquals(listOf("你好", "以"), CandidateRanking.fullBarOrder(ranked).map { it.text })
    }

    @Test
    fun `recommend groups words before trailing singles without sandwiching while keeping top leading singles`() {
        fun cjk(n: Int): Char = (0x4E00 + n).toChar()
        fun withSpan(text: String, end: Int, idx: Int) = CandidateItem(
            text = text,
            comment = "",
            index = idx,
            inputSpan = com.hazukieq.hkrime.core.panel.InputCodeSpan(code = "ABCABD", end = end, reading = ""),
        )
        val tier1Words = listOf(
            withSpan("回复", end = 6, idx = 0),
            withSpan("恢复", end = 6, idx = 1),
        )
        val tier1Singles = (1..10).map { i -> withSpan("${cjk(i + 900)}", end = 3, idx = 10 + i) }
        val tier2Abbrevs = (1..5).map { i -> withSpan("${cjk(i)}${cjk(i + 1)}${cjk(i + 2)}${cjk(i + 3)}", end = 6, idx = 100 + i) }
        val input = tier1Words + tier1Singles + tier2Abbrevs
        val recommend = TwelveKeySnapshotBuilder.recommendWords(input, emptyList())
        assertEquals((tier1Words + tier2Abbrevs + tier1Singles).map { it.text }, recommend.map { it.text })

        // High-frequency leading single chars (e.g. 我/你/他) before the first word stay at the front (up to 3),
        // followed by all words, followed by remaining single chars.
        val leadingSingles = listOf(item("我", index = 0), item("握", index = 1))
        val mixed = leadingSingles + tier1Words + tier1Singles + tier2Abbrevs
        val mixedOut = TwelveKeySnapshotBuilder.recommendWords(mixed, emptyList())
        assertEquals((leadingSingles + tier1Words + tier2Abbrevs + tier1Singles).map { it.text }, mixedOut.map { it.text })
    }

    @Test
    fun `recommend shows words in candidate bar order then single chars`() {
        val engineWords = listOf(item("你好", index = 0), item("爾雅", index = 1))
        val engineSingles = listOf(item("以", index = 2), item("夜", index = 3))
        val fallbackChars = listOf(item("以", "ji", -1, segment = 0), item("也", "ja", -1, segment = 0))
        val recommend = TwelveKeySnapshotBuilder.recommendWords(engineWords + engineSingles, fallbackChars)
        assertEquals(listOf("你好", "爾雅", "以", "夜", "也"), recommend.map { it.text })
    }

    @Test
    fun `recommend preserves mixed CJK and ASCII engine words like b站 and Linux`() {
        val engine = listOf(item("你好", index = 0), item("b站", index = 1), item("Linux", index = 2))
        val recommend = TwelveKeySnapshotBuilder.recommendWords(engine)
        assertEquals(listOf("你好", "b站", "Linux"), recommend.map { it.text })
    }

    @Test
    fun `recommend fills chars from fallback when engine is empty`() {
        val fallbackChars = listOf(item("以", "ji", -1, segment = 0), item("夜", "ja", -1, segment = 0))
        val recommend = TwelveKeySnapshotBuilder.recommendWords(emptyList(), fallbackChars)
        assertEquals(listOf("以", "夜"), recommend.map { it.text })
    }

    @Test
    fun `recommend preserves all engine two-char words in engine order without frontend quota`() {
        fun cjk(n: Int): Char = (0x4E00 + n).toChar()
        val words = (1..50).map { i -> item("${cjk(i)}${cjk(i + 200)}", index = i) }
        val recommend = TwelveKeySnapshotBuilder.recommendWords(words)
        assertEquals(50, recommend.size)
        assertEquals(words.map { it.text }, recommend.map { it.text })
    }

    @Test
    fun `recommend includes ASCII engine words that carry a reading comment`() {
        val engine = listOf(item("Linux", "li nak si", index = 0), item("你好", index = 1))
        val recommend = TwelveKeySnapshotBuilder.recommendWords(engine)
        assertEquals(listOf("Linux", "你好"), recommend.map { it.text })
    }

    @Test
    fun `capAllModeSingleChars caps trailing singles to 32 balancing full and short spans without touching pure-char lists`() {
        fun cjk(n: Int): Char = (0x4E00 + n).toChar()
        fun charItem(n: Int, end: Int, idx: Int) = CandidateItem(
            text = "${cjk(n)}",
            comment = if (end == 4) "jing" else "ji",
            index = idx,
            sourceType = "char",
            inputSpan = com.hazukieq.hkrime.core.panel.InputCodeSpan(code = "5464", end = end, reading = ""),
        )
        val words = listOf(
            CandidateItem(
                text = "厘米",
                comment = "li mi",
                index = 0,
                inputSpan = com.hazukieq.hkrime.core.panel.InputCodeSpan(code = "5464", end = 4, reading = "li mi"),
            ),
            CandidateItem(
                text = "机密",
                comment = "ji mi",
                index = 1,
                inputSpan = com.hazukieq.hkrime.core.panel.InputCodeSpan(code = "5464", end = 4, reading = "ji mi"),
            ),
        )
        val fullSingles = (0 until 30).map { i -> charItem(i, end = 4, idx = 10 + i) }
        val shortSingles = (30 until 60).map { i -> charItem(i, end = 2, idx = 10 + i) }

        val capped = com.hazukieq.hkrime.core.panel.RecommendationLayer.capAllModeSingleChars(
            items = words + fullSingles + shortSingles,
            remaining = "5464",
        )
        assertEquals(2 + 32, capped.size)
        assertEquals(listOf("厘米", "机密"), capped.take(2).map { it.text })
        val trailing = capped.drop(2)
        assertEquals(20, trailing.count { it.inputSpan?.end == 4 })
        assertEquals(12, trailing.count { it.inputSpan?.end == 2 })

        // Pure single-char list (no words): never capped.
        val pureChars = fullSingles + shortSingles
        assertEquals(60, com.hazukieq.hkrime.core.panel.RecommendationLayer.capAllModeSingleChars(pureChars, "5464").size)
    }
}
