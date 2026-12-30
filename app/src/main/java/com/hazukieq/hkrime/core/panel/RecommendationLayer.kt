package com.hazukieq.hkrime.core.panel

import com.hazukieq.hkrime.core.multikey.CandidateSelection

/**
 * App 側薄視圖適配層（Thin Recommendation Layer）。
 *
 * 職責邊界（單一事實來源 = `hkrime-core`）：
 * - 候選排序、整詞 vs 拼句優先級、短組合/長句配額與後驗門控、確認態全圖剪枝重算均由 `hkrime-core` 引擎負責；
 * - 本層不做長句截斷、不做字長配額、不做 `text.length >= 5` 或 `containsCjk` 語義猜測；
 * - 僅做純展示整理：正文去重保序、非正文符號/顏文字沉底、單字模式置頂、補齊兜底單字及首屏單字入口。
 */
internal object RecommendationLayer {

    private const val BAR_ITEMS = PanelTuning.BAR_ITEMS
    private const val FIRST_SCREEN_BAR_ITEMS = PanelTuning.FIRST_SCREEN_BAR_ITEMS
    private const val FIRST_SEGMENT_CHARS = PanelTuning.FIRST_SEGMENT_CHARS

    data class Result(
        val barEntries: List<CandidateItem>,
        val recommend: List<CandidateItem>,
    )

    private fun isNonTextExtra(item: CandidateItem): Boolean =
        item.openccModified && CandidateRanking.hasNonTextSymbol(item.text)

    private fun isSingleCharItem(item: CandidateItem): Boolean =
        item.sourceType == "char" || item.text.codePointCount(0, item.text.length) == 1

    /** 路徑 A：多鍵常規態（忠實消費引擎排序，僅做去重、首屏單字入口與顏文字沉底）。 */
    fun normal(
        ordered: List<CandidateItem>,
        barOrdered: List<CandidateItem>,
        fallbackChars: List<CandidateItem>,
        prefixCandidates: List<CandidateItem>,
        remaining: String,
        inputBinder: CandidateSelection.InputBinder,
        wantGroups: Boolean,
        mapFallbackLetters: Boolean,
        firstSegmentSyllables: Set<String> = emptySet(),
    ): Result {
        val barCandidates = if (mapFallbackLetters) {
            CandidateRanking.preferCompleteFirst(barOrdered.map(inputBinder::bind), remaining)
        } else {
            barOrdered
        }
        val barEntries = if (ordered.isEmpty() && fallbackChars.isNotEmpty()) {
            fallbackChars.take(BAR_ITEMS)
        } else {
            withFirstSegmentChars(
                CandidateRanking.rankBar(barCandidates, BAR_ITEMS),
                barCandidates,
                remaining,
                firstSegmentSyllables,
            )
        }
        val barWithPrefix = if (mapFallbackLetters && prefixCandidates.isNotEmpty()) {
            injectPrefixSentences(barEntries, prefixCandidates, remaining, BAR_ITEMS, maxInject = 2, minGapChars = 2)
        } else {
            barEntries
        }
        val finalBar = barWithPrefix.take(BAR_ITEMS)

        val recommend = if (wantGroups) {
            val bound = ordered.map(inputBinder::bind)
            val base = recommendWords(bound, fallbackChars, remaining)
            if (mapFallbackLetters && bound.none { it.covers(remaining) }) {
                injectPrefixSentences(base, prefixCandidates, remaining, base.size + 4, 4, 1)
            } else {
                base
            }
        } else {
            emptyList()
        }
        return Result(barEntries = finalBar, recommend = recommend)
    }

    /**
     * 路徑 C：多鍵讀音確認態（信任引擎 ConfirmSpan 全圖重算主序，不按字長/是否含漢字二次過濾或砍句）：
     * - 單音節全覆蓋時將單字置頂；其餘場景原序展示引擎結果，顏文字沉底，尾部補齊引擎字頻單字表。
     */
    fun confirmed(
        engineWords: List<CandidateItem>,
        barEngineWords: List<CandidateItem>,
        firstChars: List<CandidateItem>,
        confirmedExactEnd: Int,
        codeLength: Int,
        exactCount: Int,
        wantGroups: Boolean,
        remaining: String = "",
        inputBinder: CandidateSelection.InputBinder? = null,
    ): Result {
        val single = exactCount == 1 && confirmedExactEnd >= codeLength && codeLength > 0
        val recommend = if (wantGroups) {
            recommendWords(
                engineCandidates = engineWords,
                fallbackChars = firstChars,
                remaining = remaining,
                confirmed = true,
                single = single,
            )
        } else {
            emptyList()
        }
        val firstSyls = (barEngineWords.filter(::isSingleCharItem) + firstChars)
            .mapNotNull { it.comment.trim().substringBefore(' ').ifEmpty { null } }
            .toSet()
        val bar = withFirstSegmentChars(
            recommendWords(
                engineCandidates = barEngineWords,
                fallbackChars = firstChars,
                remaining = remaining,
                confirmed = true,
                single = single,
            ).take(BAR_ITEMS),
            barEngineWords + firstChars,
            remaining,
            firstSyls,
            firstScreenItems = if (exactCount == 1) 5 else FIRST_SCREEN_BAR_ITEMS,
        )
        return Result(barEntries = bar, recommend = recommend)
    }

    /**
     * 26 鍵音碼 / 雙拼與外設鍵盤共用的線性候選條編排：
     * - 嚴格保留引擎（userdb + KenLM + 引擎內建神經精排 + 動態 Bigram）主序；
     * - 將非正文符號/顏文字沉底，按正文去重。
     */
    internal fun directBar(
        displayFlat: List<CandidateItem>,
        remaining: String,
        consumedEnd: Int = 0,
        limit: Int = BAR_ITEMS,
    ): List<CandidateItem> {
        if (displayFlat.isEmpty() || limit <= 0) return emptyList()
        val main = ArrayList<CandidateItem>(displayFlat.size)
        val extras = ArrayList<CandidateItem>()
        val seen = HashSet<String>(displayFlat.size * 2)
        for (item in displayFlat) {
            val text = item.text
            if (text.isBlank()) continue
            if (item.isSentence && remaining.isNotEmpty() && !item.covers(remaining, consumedEnd)) continue
            if (!seen.add(text)) continue
            if (isNonTextExtra(item)) {
                extras.add(item)
            } else {
                main.add(item)
            }
        }
        val merged = if (extras.isEmpty()) main else main + extras
        return if (merged.size > limit) merged.subList(0, limit) else merged
    }

    /** 路徑 B：26 鍵音碼 / 雙拼展開區統一編排（忠實保留引擎順序，僅處理單字置頂與顏文字沉底）。 */
    fun direct(
        displayFlat: List<CandidateItem>,
        remaining: String,
        consumedEnd: Int = 0,
        single: Boolean = false,
        maxCandidates: Int = PanelTuning.CONFIRM_RECOMMEND_LIMIT,
    ): Result {
        val barSource = if (displayFlat.size > PanelTuning.BAR_CANDIDATES) {
            displayFlat.subList(0, PanelTuning.BAR_CANDIDATES)
        } else {
            displayFlat
        }
        val bar = directBar(barSource, remaining, consumedEnd, BAR_ITEMS)
        if (displayFlat.isEmpty()) return Result(barEntries = bar, recommend = emptyList())
        val arranged = recommendWords(
            engineCandidates = displayFlat,
            fallbackChars = emptyList(),
            remaining = remaining,
            confirmed = false,
            single = single,
            consumedEnd = consumedEnd,
        )
        val recommend = arranged.ifEmpty { directBar(displayFlat, remaining, consumedEnd, maxCandidates) }
        return Result(barEntries = bar, recommend = recommend)
    }

    private fun CandidateItem.covers(code: String, consumedEnd: Int = 0): Boolean =
        inputSpan?.let { it.matches(code) && it.end == code.length }
            ?: engineSpan?.let { code.isNotEmpty() && it.end >= consumedEnd + code.length }
            ?: false

    /**
     * 共用展開區整理：
     * - 保持引擎原序去重（不做長句截斷、不做字長配額、不按是否含漢字丟詞）；
     * - 非正文符號/顏文字統一沉底；
     * - `single = true`（單音節全覆蓋或單字模式）將單字置頂；
     * - `single = false`（「全部」模式）採用「高位高頻單字可保留在最前（最多 3 個）→ 詞區 → 單字區」，
     *   既讓「我/你/他」等高頻單字自然領先，又杜絕「單字→詞→單字→詞」三明治混排。
     */
    internal fun recommendWords(
        engineCandidates: List<CandidateItem>,
        fallbackChars: List<CandidateItem> = emptyList(),
        remaining: String = "",
        confirmed: Boolean = false,
        single: Boolean = false,
        exactEnd: Int? = null,
        preferred: CandidateItem? = null,
        consumedEnd: Int = 0,
        detectAbbrevSpan: Boolean = !confirmed,
        charLimit: Int = PanelTuning.RECOMMEND_CHARS,
    ): List<CandidateItem> {
        val leadingChars = ArrayList<CandidateItem>(3)
        val words = ArrayList<CandidateItem>(engineCandidates.size)
        val singles = ArrayList<CandidateItem>()
        val extras = ArrayList<CandidateItem>()
        val seen = HashSet<String>((engineCandidates.size + fallbackChars.size) * 2)

        for (item in engineCandidates) {
            val text = item.text
            if (text.isBlank()) continue
            if (item.isSentence && remaining.isNotEmpty() && !item.covers(remaining, consumedEnd)) continue
            if (!seen.add(text)) continue
            when {
                isNonTextExtra(item) -> extras.add(item)
                isSingleCharItem(item) -> {
                    if (!single && words.isEmpty() && leadingChars.size < 3) {
                        leadingChars.add(item)
                    } else {
                        singles.add(item)
                    }
                }
                else -> words.add(item)
            }
        }

        val fallbackOnly = ArrayList<CandidateItem>()
        for (ch in fallbackChars) {
            if (ch.text.isBlank()) continue
            if (seen.add(ch.text)) {
                fallbackOnly.add(ch)
            }
        }

        val ordered = if (single) {
            singles + fallbackOnly + words
        } else {
            leadingChars + words + singles + fallbackOnly
        }
        return if (extras.isEmpty()) ordered else ordered + extras
    }

    /**
     * 非 26 鍵展開面板「全部」模式單字池封頂（不影響候選條，也不影響「單字」篩選模式與純單字輸入）：
     * - 僅在同時存在多字詞與尾部單字時生效；若全為單字（無詞）則原樣全量展示；
     * - 尾部單字總池封頂 [maxTotal]（默認 32 = 8 行 ≈ 2 屏），其中覆蓋全部剩餘原碼的單字
     *   優先分配最多 [maxFullSpan]（默認 20）個，其餘名額分配給短切分單字（如 `jin/lin/ji/li`）；
     * - 任一桶不足時空餘名額自動補齊給另一桶，絕不浪費配額，且非正文符號/顏文字保持在末尾。
     */
    internal fun capAllModeSingleChars(
        items: List<CandidateItem>,
        remaining: String,
        consumedEnd: Int = 0,
        maxTotal: Int = PanelTuning.RECOMMEND_ALL_MODE_CHARS,
        maxFullSpan: Int = PanelTuning.RECOMMEND_ALL_MODE_FULL_SPAN_CHARS,
    ): List<CandidateItem> {
        if (items.size <= maxTotal || maxTotal <= 0) return items
        var firstWordIdx = -1
        var lastWordIdx = -1
        for (i in items.indices) {
            val item = items[i]
            if (!isNonTextExtra(item) && !isSingleCharItem(item)) {
                if (firstWordIdx < 0) firstWordIdx = i
                lastWordIdx = i
            }
        }
        if (firstWordIdx < 0) return items

        val prefix = items.subList(0, lastWordIdx + 1)
        val fullSpanSingles = ArrayList<CandidateItem>()
        val shortSpanSingles = ArrayList<CandidateItem>()
        val extras = ArrayList<CandidateItem>()
        for (i in (lastWordIdx + 1) until items.size) {
            val item = items[i]
            when {
                isNonTextExtra(item) -> extras.add(item)
                isSingleCharItem(item) -> {
                    if (remaining.isNotEmpty() && item.covers(remaining, consumedEnd)) {
                        fullSpanSingles.add(item)
                    } else {
                        shortSpanSingles.add(item)
                    }
                }
                else -> extras.add(item)
            }
        }
        if (fullSpanSingles.size + shortSpanSingles.size <= maxTotal) return items

        val baseFull = minOf(fullSpanSingles.size, maxFullSpan.coerceAtMost(maxTotal))
        val takeShort = minOf(shortSpanSingles.size, maxTotal - baseFull)
        val takeFull = minOf(fullSpanSingles.size, maxTotal - takeShort)

        val out = ArrayList<CandidateItem>(prefix.size + takeFull + takeShort + extras.size)
        out.addAll(prefix)
        for (i in 0 until takeFull) out.add(fullSpanSingles[i])
        for (i in 0 until takeShort) out.add(shortSpanSingles[i])
        out.addAll(extras)
        return out
    }

    /** 長句前綴成句保底：不搶佔 #0，重綁 inputSpan 確保可點擊截斷；候選條與面板分層配額。 */
    internal fun injectPrefixSentences(
        base: List<CandidateItem>,
        prefixes: List<CandidateItem>,
        remaining: String,
        limit: Int,
        maxInject: Int = 2,
        minGapChars: Int = 2,
    ): List<CandidateItem> {
        if (prefixes.isEmpty() || base.isEmpty() || maxInject <= 0) return base
        val existing = base.mapTo(HashSet(base.size)) { it.text }
        val candidates = prefixes.filter { item ->
            val span = item.inputSpan
            item.text.codePointCount(0, item.text.length) >= 2 &&
                item.text !in existing &&
                span != null &&
                span.end in 3 until remaining.length &&
                span.reading.isNotBlank()
        }.sortedByDescending { it.inputSpan!!.end }
        if (candidates.isEmpty()) return base

        val picked = ArrayList<CandidateItem>(maxInject)
        for (item in candidates) {
            val prev = picked.lastOrNull()
            if (prev != null && minGapChars > 1) {
                val gap = prev.text.codePointCount(0, prev.text.length) -
                    item.text.codePointCount(0, item.text.length)
                if (gap < minGapChars) continue
            }
            val span = item.inputSpan!!
            picked.add(
                item.copy(
                    index = -1,
                    engineSpan = null,
                    restCode = remaining.substring(span.end),
                    inputSpan = InputCodeSpan(code = remaining, end = span.end, reading = span.reading),
                ),
            )
            if (picked.size >= maxInject) break
        }
        if (picked.isEmpty()) return base
        val merged = ArrayList<CandidateItem>(base.size + picked.size)
        merged.add(base[0])
        merged.addAll(picked)
        for (i in 1 until base.size) merged.add(base[i])
        return if (merged.size > limit) merged.subList(0, limit) else merged
    }

    /** 多音節候選條首屏內全無單字時，在首屏末尾補最多 4 個首段單字，不擠掉首候選，後方保留可滾動長尾詞。 */
    private fun withFirstSegmentChars(
        bar: List<CandidateItem>,
        ranked: List<CandidateItem>,
        remaining: String,
        firstSegmentSyllables: Set<String>,
        firstScreenItems: Int = FIRST_SCREEN_BAR_ITEMS,
    ): List<CandidateItem> {
        if (remaining.isEmpty() || bar.isEmpty()) return bar
        if (bar.take(firstScreenItems).any(::isSingleCharItem)) return bar
        if (firstSegmentSyllables.isEmpty() || ranked.none(::isSingleCharItem)) return bar
        val chars = ranked.asSequence()
            .filter(::isSingleCharItem)
            .filter { it.comment.trim().substringBefore(' ') in firstSegmentSyllables }
            .distinctBy { it.text }
            .take(FIRST_SEGMENT_CHARS)
            .toList()
        if (chars.isEmpty()) return bar
        val headLimit = (firstScreenItems - chars.size).coerceAtLeast(1)
        val head = bar.take(headLimit)
        val tail = if (bar.size > headLimit) bar.subList(headLimit, bar.size) else emptyList()
        val merged = (head + chars + tail)
            .distinctBy { it.text }
            .take(BAR_ITEMS)
        return if (merged.firstOrNull()?.text == bar.first().text) merged else bar
    }
}
