package com.hazukieq.hkrime.core.multikey

import com.hazukieq.hkrime.core.panel.EngineLocalState
import com.hazukieq.hkrime.core.panel.PanelMode
import com.hazukieq.hkrime.core.panel.PanelSnapshot
import com.hazukieq.hkrime.core.panel.PanelSnapshotCommon
import com.hazukieq.hkrime.core.panel.PanelTuning

import com.hazukieq.hkrime.core.Hkrime
import com.hazukieq.hkrime.core.nativeengine.HkCoreEngineAdapter
import com.hazukieq.hkrime.core.panel.CandidateItem
import com.hazukieq.hkrime.core.panel.EngineCandidateSpan
import com.hazukieq.hkrime.core.panel.Fallback
import com.hazukieq.hkrime.core.panel.INITIAL_CHAR_SEGMENT
import com.hazukieq.hkrime.core.panel.INITIAL_LETTER_SEGMENT
import com.hazukieq.hkrime.core.panel.RECOMMEND_SEGMENT
import com.hazukieq.hkrime.core.panel.RecommendationLayer
import com.hazukieq.hkrime.core.panel.SyllableGroup
import com.hazukieq.hkrime.util.DiagLog

/**
 * 統一多鍵模糊方案快照構建器（客語 12 鍵、普通話 9 鍵及所有未來多鍵音碼方案共用）。
 *
 * 單一事實源架構：
 * - 候選、預編輯與左側音節欄均直接消費 `hkrime-core` 引擎輸出（`candidatesSnapshot` /
 *   `query_sidebar_syllables` / `query_syllable_chars`），零前端影子詞典依賴、零幽靈音節；
 * - 推薦編排統一委託 [RecommendationLayer]；
 * - 嚴禁裸露內部多鍵 token handle（如 `HDAHFJ`），鎖定態空候選自動優雅降級；
 * - 離線純 JVM 單測未載入 `.so` 時自動回退到 [MultiKeyProfile] 測試表。
 */
object MultiKeySnapshotBuilder {

    fun build(
        local: EngineLocalState,
        maxCandidates: Int = PanelTuning.MAX_CANDIDATES,
        wantGroups: Boolean = true,
        candidatesOverride: List<CandidateItem>? = null,
        phonetics: List<PhoneticSelection> = emptyList(),
        preFetchedSnapshot: List<Array<String>>? = null,
        preFetchedInlinePrefix: String? = null,
        prefixCandidates: List<CandidateItem> = emptyList(),
        profile: MultiKeyProfile = MultiKeyProfile.active,
    ): PanelSnapshot = buildWithPrefetch(
        local = local,
        maxCandidates = maxCandidates,
        wantGroups = wantGroups,
        candidatesOverride = candidatesOverride,
        phonetics = phonetics,
        preFetchedSnapshot = preFetchedSnapshot,
        preFetchedInlinePrefix = preFetchedInlinePrefix,
        prefixCandidates = prefixCandidates,
        preFetchedSidebar = null,
        preFetchedFirstChars = null,
        profile = profile,
    )

    internal fun buildWithPrefetch(
        local: EngineLocalState,
        maxCandidates: Int = PanelTuning.MAX_CANDIDATES,
        wantGroups: Boolean = true,
        candidatesOverride: List<CandidateItem>? = null,
        phonetics: List<PhoneticSelection> = emptyList(),
        preFetchedSnapshot: List<Array<String>>? = null,
        preFetchedInlinePrefix: String? = null,
        prefixCandidates: List<CandidateItem> = emptyList(),
        preFetchedSidebar: List<HkCoreEngineAdapter.NativeSidebarSyllable>? = null,
        preFetchedFirstChars: List<String>? = null,
        profile: MultiKeyProfile = MultiKeyProfile.active,
    ): PanelSnapshot {
        if (local.isEmpty) return PanelSnapshot.EMPTY
        val input = local.input
        val consumedEnd = local.consumedEnd
        val remaining = local.remaining
        val probeMore = wantGroups && phonetics.isNotEmpty() &&
            maxCandidates >= PanelTuning.CONFIRM_RECOMMEND_LIMIT &&
            maxCandidates < PanelTuning.CONFIRM_ALL_LIMIT

        val flat: List<CandidateItem>
        var degraded = false
        val hasEngineMore: Boolean
        if (candidatesOverride != null) {
            hasEngineMore = probeMore && candidatesOverride.size > maxCandidates
            flat = candidatesOverride.take(maxCandidates)
        } else {
            val fetchLimit = if (probeMore) maxCandidates + 1 else maxCandidates
            val snapshot = preFetchedSnapshot ?: runCatching { Hkrime.candidatesSnapshot(fetchLimit) }.getOrNull()
            if (snapshot != null) {
                hasEngineMore = probeMore && snapshot.size > maxCandidates
                flat = snapshot.take(maxCandidates).mapIndexed { index, row ->
                    CandidateItem(
                        text = row.getOrNull(0) ?: "",
                        comment = PanelSnapshotCommon.cleanComment(row.getOrNull(1)),
                        index = row.getOrNull(5)?.toIntOrNull() ?: index,
                        engineSpan = EngineCandidateSpan.fromRow(row),
                        openccModified = row.getOrNull(6) == "1",
                        isUserPhrase = row.getOrNull(8) == "1",
                        sourceType = row.getOrNull(9),
                    )
                }
            } else {
                degraded = true
                hasEngineMore = false
                val page = runCatching { Hkrime.getCandidatesWithoutSwitch() }.getOrNull().orEmpty()
                flat = page.mapIndexed { index, cand ->
                    CandidateItem(
                        text = cand.text ?: "",
                        comment = PanelSnapshotCommon.cleanComment(cand.comment),
                        index = index,
                    )
                }
            }
        }

        if (phonetics.isNotEmpty()) {
            return phoneticSnapshot(
                local = local,
                flat = flat,
                wantGroups = wantGroups,
                phonetics = phonetics,
                degraded = degraded,
                maxCandidates = maxCandidates,
                hasEngineMore = hasEngineMore,
                useNativeSpans = (candidatesOverride == null),
                preFetchedInlinePrefix = preFetchedInlinePrefix,
                preFetchedSidebar = preFetchedSidebar,
                preFetchedFirstChars = preFetchedFirstChars,
                profile = profile,
            )
        }

        val barOrdered = if (wantGroups && flat.size > PanelTuning.BAR_CANDIDATES) {
            flat.subList(0, PanelTuning.BAR_CANDIDATES)
        } else {
            flat
        }
        val inputBinder = CandidateSelection.InputBinder(remaining, consumedEnd)
        val sidebarConfirm = confirmGroups(
            code = remaining,
            phonetics = emptyList(),
            profile = profile,
            preFetchedSidebar = preFetchedSidebar,
            allowNativeSidebarQuery = (candidatesOverride == null),
        )
        val firstSegmentSyllables = sidebarConfirm
            .asSequence()
            .filter { it.segment != INITIAL_LETTER_SEGMENT && it.reading.isNotBlank() }
            .map { it.reading }
            .toSet()
        val rec = RecommendationLayer.normal(
            ordered = flat,
            barOrdered = barOrdered,
            fallbackChars = emptyList(),
            prefixCandidates = prefixCandidates,
            remaining = remaining,
            inputBinder = inputBinder,
            wantGroups = wantGroups,
            mapFallbackLetters = true,
            firstSegmentSyllables = firstSegmentSyllables,
        )
        val boundBar = rec.barEntries.take(PanelTuning.BAR_ITEMS).map { if (it.inputSpan != null) it else inputBinder.bind(it) }
        val boundRecommend = rec.recommend.map { if (it.inputSpan != null) it else inputBinder.bind(it) }
        val groupsWithRecommend = if (!wantGroups) {
            emptyList()
        } else {
            val recommendRow = if (boundRecommend.isEmpty()) {
                emptyList()
            } else {
                listOf(SyllableGroup("", emptyList(), boundRecommend, RECOMMEND_SEGMENT))
            }
            recommendRow + sidebarConfirm
        }
        val previewText = boundBar.firstOrNull { it.text.isNotEmpty() }?.text ?: ""
        val inlineText = (preFetchedInlinePrefix ?: runCatching { Hkrime.getCompositionPrefix() }.getOrDefault("")) + previewText
        val fallback = if (boundBar.isEmpty() && remaining.isNotEmpty()) {
            val raw = remaining.takeLast(PanelTuning.MAX_FALLBACK_CODE)
            val letters = buildString {
                for (ch in raw) append(profile.fallbackLetter(ch))
            }
            val looksLikeInternalHandles = letters.isNotEmpty() &&
                letters.all { it in 'A'..'Z' || it == '\'' }
            if (looksLikeInternalHandles) null else Fallback(rawCode = raw, letters = letters)
        } else {
            null
        }
        DiagLog.d(
            "snapshot",
            "build code=$input mode=multikey(${profile.id}) wantGroups=$wantGroups groups=${groupsWithRecommend.size}" +
                " bar=${boundBar.size} engine=${flat.size}",
        )
        return PanelSnapshot(
            input = input,
            consumedEnd = consumedEnd,
            remaining = remaining,
            groups = groupsWithRecommend,
            fallback = fallback,
            degradedToSinglePage = degraded,
            barEntries = boundBar,
            recommend = boundRecommend,
            previewText = previewText,
            inlineText = inlineText,
            contextKey = local.contextKey,
            rawPreedit = local.rawPreedit,
            initialChoices = if (wantGroups) InitialDisambiguation.choices(remaining) else emptyList(),
            initial = null,
            phoneticNavigation = true,
            mode = PanelMode.MULTI_KEY,
            sidebarGroups = sidebarConfirm,
        )
    }

    private fun phoneticSnapshot(
        local: EngineLocalState,
        flat: List<CandidateItem>,
        wantGroups: Boolean,
        phonetics: List<PhoneticSelection>,
        degraded: Boolean,
        maxCandidates: Int,
        hasEngineMore: Boolean,
        useNativeSpans: Boolean,
        preFetchedInlinePrefix: String?,
        preFetchedSidebar: List<HkCoreEngineAdapter.NativeSidebarSyllable>?,
        preFetchedFirstChars: List<String>?,
        profile: MultiKeyProfile,
    ): PanelSnapshot {
        val code = local.remaining
        val plan = CandidateInputBoundary.InputPlan(code)
        val binder = CandidateSelection.InputBinder(code, local.consumedEnd)
        val confirmedTotalEnd = phonetics.sumOf { it.code.length }.coerceAtMost(code.length)
        val matchCache = HashMap<Pair<String, Int>, Boolean>()
        val matched = ArrayList<CandidateItem>(flat.size)
        val barMatched = ArrayList<CandidateItem>(minOf(flat.size, PanelTuning.BAR_CANDIDATES))
        flat.forEachIndexed { idx, rawItem ->
            val item = binder.bind(rawItem)
            val span = item.inputSpan ?: return@forEachIndexed
            val ok = matchCache.getOrPut(span.reading to span.end) {
                val parsedTokens = PanelSnapshotCommon.splitReadingTokens(span.reading)
                if (!PhoneticSelection.matches(span.reading, phonetics, parsedTokens)) {
                    false
                } else if (useNativeSpans && rawItem.engineSpan != null) {
                    if (parsedTokens.size <= phonetics.size) {
                        val segEnd = phonetics.take(parsedTokens.size).sumOf { it.code.length }.coerceAtMost(code.length)
                        var coreEnd = segEnd
                        while (coreEnd > 0 && (code[coreEnd - 1] == '\'' || code[coreEnd - 1].isWhitespace())) coreEnd--
                        span.end in coreEnd..code.length &&
                            (span.end <= segEnd || code.substring(segEnd, span.end).all { it == '\'' || it.isWhitespace() })
                    } else {
                        span.end > confirmedTotalEnd && span.end <= code.length
                    }
                } else {
                    PhoneticSelection.matchesInput(span.reading, code, span.end, phonetics, parsedTokens, plan)
                }
            }
            if (ok) {
                matched.add(item)
                if (idx < PanelTuning.BAR_CANDIDATES) barMatched.add(item)
            }
        }
        val words = matched.distinctBy { it.text }
        val first = phonetics.firstOrNull()
        val exactRun = phonetics.takeWhile { !it.initialOnly && it.reading.isNotBlank() }
        val confirmedExactEnd = exactRun.sumOf { it.code.length }
        val firstRestCode = if (first != null && first.code.length <= code.length) {
            code.substring(first.code.length)
        } else {
            ""
        }
        val nativeFirstChars = if (first != null && !first.initialOnly && first.reading.isNotBlank()) {
            val rawChars = preFetchedFirstChars ?: if (useNativeSpans) {
                runCatching { Hkrime.query_syllable_chars(first.reading, 64)?.toList() }
                    .getOrNull()
                    .orEmpty()
            } else {
                emptyList()
            }
            rawChars.map { ch ->
                binder.bind(
                    CandidateItem(
                        text = ch,
                        comment = first.reading,
                        index = -1,
                        segment = INITIAL_CHAR_SEGMENT,
                        restCode = firstRestCode,
                        sourceType = "char",
                    ),
                )
            }
        } else {
            emptyList()
        }
        val firstChars = if (nativeFirstChars.isNotEmpty()) {
            nativeFirstChars
        } else {
            words.filter {
                com.hazukieq.hkrime.core.panel.CandidateRanking.isSingleCjkChar(it.text)
            }
        }
        val rec = RecommendationLayer.confirmed(
            engineWords = words.take(maxCandidates),
            barEngineWords = barMatched.distinctBy { it.text },
            firstChars = firstChars,
            confirmedExactEnd = confirmedExactEnd,
            codeLength = code.length,
            exactCount = exactRun.size,
            wantGroups = wantGroups,
            remaining = code,
            inputBinder = binder,
        )
        val recommend = rec.recommend
        val hasMore = wantGroups && !degraded &&
            hasEngineMore &&
            maxCandidates < PanelTuning.CONFIRM_ALL_LIMIT
        // 鎖定態極端無匹配時優雅降級到引擎前綴候選，絕不空欄或裸露內部編碼。
        val bar = if (rec.barEntries.isNotEmpty()) {
            rec.barEntries
        } else {
            flat.take(PanelTuning.BAR_ITEMS).map(binder::bind)
        }
        val sidebarConfirm = confirmGroups(
            code = code,
            phonetics = phonetics,
            profile = profile,
            preFetchedSidebar = preFetchedSidebar,
            allowNativeSidebarQuery = useNativeSpans,
        )
        val groups = if (wantGroups) {
            listOf(SyllableGroup("", emptyList(), recommend, RECOMMEND_SEGMENT)) +
                sidebarConfirm
        } else emptyList()
        val preview = bar.firstOrNull()?.text.orEmpty()
        val inlinePrefix = preFetchedInlinePrefix ?: if (useNativeSpans) {
            runCatching { Hkrime.getCompositionPrefix() }.getOrDefault("")
        } else {
            ""
        }
        DiagLog.d(
            "snapshot",
            "build code=${local.input} mode=multikey-confirm(${profile.id}) wantGroups=$wantGroups" +
                " groups=${groups.size} bar=${bar.size} words=${words.size} hasMore=$hasMore" +
                " phonetics=${phonetics.joinToString(" ")}",
        )
        return PanelSnapshot(
            input = local.input,
            consumedEnd = local.consumedEnd,
            remaining = code,
            groups = groups,
            fallback = null,
            degradedToSinglePage = degraded,
            barEntries = bar,
            recommend = recommend,
            previewText = preview,
            inlineText = inlinePrefix + preview,
            contextKey = local.contextKey,
            rawPreedit = local.rawPreedit,
            initialChoices = PanelSnapshotCommon.phoneticLetterChoices(code, phonetics),
            initial = PanelSnapshotCommon.phoneticSelectedLetter(code, phonetics),
            phonetics = phonetics,
            phoneticNavigation = true,
            hasMore = hasMore,
            mode = PanelMode.MULTI_KEY,
            sidebarGroups = sidebarConfirm,
        )
    }

    /** 樂觀瞬時快照（<1ms，不碰引擎）：互斥聲母切換時跳過舊池無效綁定，左列保持恆定順序不重排。 */
    fun optimisticPhonetic(
        previous: PanelSnapshot,
        remaining: String,
        phonetics: List<PhoneticSelection>,
        profile: MultiKeyProfile = MultiKeyProfile.active,
    ): PanelSnapshot? {
        if (remaining.isEmpty() || previous.isEmpty || previous.remaining != remaining) return null
        // 撤銷音節/聲母確認（約束放寬）時，previous 僅含舊約束篩選後的子集，
        // 未命中緩存時不以舊約束子集充當放寬結果，等待後台引擎重放真實候選。
        if (phonetics.size < previous.phonetics.size) return null
        val pending = PhoneticSelection.pending(remaining, phonetics)
        // 純 SchemaDriven 模式下禁止在主線程樂觀讀取尚未 flush 的舊引擎 query_sidebar_syllables，
        // 交由後台 refreshTwelveKey 在數毫秒內原子產出候選/preedit/左列嚴格同幀的真實快照。
        if (profile is MultiKeyProfile.SchemaDriven && pending.isNotEmpty()) return null
        val binder = CandidateSelection.InputBinder(remaining, 0)
        val pool = if (previous.recommend.isNotEmpty()) previous.recommend else previous.barEntries
        val prevFirst = previous.phonetics.firstOrNull()
        val nextFirst = phonetics.firstOrNull()
        val disjointFirst = prevFirst != null && nextFirst != null &&
            prevFirst.reading != nextFirst.reading &&
            !nextFirst.reading.startsWith(prevFirst.reading) &&
            !prevFirst.reading.startsWith(nextFirst.reading)
        val matched = when {
            phonetics.isEmpty() -> pool
            disjointFirst -> emptyList()
            else -> pool.take(PanelTuning.CONFIRM_RECOMMEND_LIMIT).map { item ->
                binder.bind(item.copy(index = -1, engineSpan = null))
            }.filter { item ->
                val span = item.inputSpan ?: return@filter false
                PhoneticSelection.matches(span.reading, phonetics) &&
                    PhoneticSelection.matchesInput(span.reading, remaining, span.end, phonetics)
            }
        }
        val words = matched.distinctBy { it.text }
        val recommend = words.take(PanelTuning.CONFIRM_RECOMMEND_LIMIT)
        val bar = words.take(PanelTuning.BAR_ITEMS)
        val sidebarConfirm = if (pending.isEmpty() && previous.sidebarGroups.isNotEmpty()) {
            previous.sidebarGroups
        } else {
            confirmGroups(remaining, phonetics, profile, preFetchedSidebar = null, allowNativeSidebarQuery = false)
        }
        val groups = listOf(SyllableGroup("", emptyList(), recommend, RECOMMEND_SEGMENT)) +
            sidebarConfirm
        val preview = bar.firstOrNull()?.text.orEmpty()
        return PanelSnapshot(
            input = previous.input,
            consumedEnd = previous.consumedEnd,
            remaining = remaining,
            groups = groups,
            fallback = null,
            degradedToSinglePage = false,
            barEntries = bar,
            recommend = recommend,
            previewText = preview,
            inlineText = runCatching { Hkrime.getCompositionPrefix() }.getOrDefault("") + preview,
            contextKey = previous.contextKey,
            rawPreedit = previous.rawPreedit,
            initialChoices = PanelSnapshotCommon.phoneticLetterChoices(remaining, phonetics),
            initial = PanelSnapshotCommon.phoneticSelectedLetter(remaining, phonetics),
            phonetics = phonetics,
            phoneticNavigation = true,
            mode = PanelMode.MULTI_KEY,
            sidebarGroups = sidebarConfirm,
        )
    }

    /**
     * 非客語多鍵方案左列確認行（恆定順序不變量）：
     * 無論當前處於未選態、選中完整音節（如普通話 `e`）或選中聲母（如 `f`），
     * 同段編碼 [segCode] 永遠產出完全相同的列表順序，只切換選中高亮，絕不出現 `e d f → d e f` 重排。
     */
    internal fun confirmGroups(
        code: String,
        phonetics: List<PhoneticSelection>,
        profile: MultiKeyProfile = MultiKeyProfile.active,
        preFetchedSidebar: List<HkCoreEngineAdapter.NativeSidebarSyllable>? = null,
        allowNativeSidebarQuery: Boolean = true,
    ): List<SyllableGroup> {
        val pending = PhoneticSelection.pending(code, phonetics)
        val segCode = if (pending.isNotEmpty()) {
            pending
        } else {
            phonetics.lastOrNull()?.code?.trim { it == '\'' || it.isWhitespace() }.orEmpty()
        }
        if (segCode.isEmpty()) return emptyList()

        // 生產環境優先直接消費 hkrime-core 引擎音節欄（100% 基於已載入 .hkdict，零幽靈音節；
        // pending 為空即 atTail 時，引擎同樣返回末段同碼兄弟音節以便原地切換）；
        // 離線純 JVM 單測未載入 native 引擎時回退 profile.syllablesCompletingPrefix。
        val nativeSidebar = preFetchedSidebar ?: if (allowNativeSidebarQuery) {
            runCatching { Hkrime.query_sidebar_syllables(PanelTuning.MAX_CONFIRM_SYLLABLES) }
                .getOrDefault(emptyList())
        } else {
            emptyList()
        }
        val syllables = if (nativeSidebar.isNotEmpty()) {
            nativeSidebar.filter { !it.isInitialOnly }.map { it.reading }
        } else {
            profile.syllablesCompletingPrefix(segCode)
                .take(PanelTuning.MAX_CONFIRM_SYLLABLES)
        }
        val letters = if (nativeSidebar.isNotEmpty() && syllables.isEmpty()) {
            nativeSidebar.filter { it.isInitialOnly }.map { it.reading }
                .ifEmpty { InitialDisambiguation.choices(segCode) }
        } else {
            InitialDisambiguation.choices(segCode)
        }
        val last = if (pending.isEmpty()) phonetics.lastOrNull() else null

        // 單鍵（如 9 鍵 `3` = def 或 12 鍵含組合聲母 `ng`/`th`/`nz`）：將單鍵完整音節與聲母
        // 按原始按鍵 token 順序合併排列，初始態 / 點完整音節 / 點聲母永遠固定順序，絕不跳位重排或拆散組合聲母。
        if (segCode.length == 1) {
            val syllableSet = LinkedHashSet(syllables)
            if (last != null && !last.initialOnly && last.reading.isNotBlank()) {
                syllableSet.add(last.reading)
            }
            val keyOrder = MultiKeyTokenBindings.snapshot()[segCode[0]]
                ?.map { it.lowercase() }
                ?.takeIf { it.isNotEmpty() }
                ?: profile.keyLetters(segCode[0]).map { it.toString() }
            val merged = LinkedHashSet<String>(keyOrder.size + syllableSet.size + letters.size)
            for (k in keyOrder) {
                if (k in syllableSet || k in letters) merged.add(k)
            }
            for (s in syllableSet) merged.add(s)
            for (l in letters) merged.add(l)
            return merged.map { token ->
                if (token in syllableSet) {
                    SyllableGroup(token, listOf(token), emptyList())
                } else {
                    SyllableGroup(token, emptyList(), emptyList(), INITIAL_LETTER_SEGMENT)
                }
            }
        }

        // 多鍵段（如 `32` = da/fa）：先列完整音節，再列首鍵未重複的聲母，pending 與 atTail 走同一套順序。
        val rows = ArrayList<SyllableGroup>(syllables.size + letters.size)
        val seen = HashSet<String>(syllables.size + letters.size)
        val orderedSyllables = if (last != null && !last.initialOnly && last.reading.isNotBlank() && last.reading !in syllables) {
            listOf(last.reading) + syllables
        } else {
            syllables
        }
        orderedSyllables.forEach { syllable ->
            if (seen.add(syllable)) {
                rows.add(SyllableGroup(syllable, listOf(syllable), emptyList()))
            }
        }
        letters.forEach { letter ->
            if (seen.add(letter)) {
                rows.add(SyllableGroup(letter, emptyList(), emptyList(), INITIAL_LETTER_SEGMENT))
            }
        }
        return rows
    }
}
