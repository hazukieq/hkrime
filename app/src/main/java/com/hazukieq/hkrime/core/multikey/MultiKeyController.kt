package com.hazukieq.hkrime.core.multikey

import com.hazukieq.hkrime.core.Hkrime
import com.hazukieq.hkrime.core.HkrimeEngineExecutor
import com.hazukieq.hkrime.core.nativeengine.HkCoreEngineAdapter
import com.hazukieq.hkrime.core.panel.EngineLocalState
import com.hazukieq.hkrime.core.panel.PanelSnapshot
import com.hazukieq.hkrime.core.panel.PanelSnapshotCommon
import com.hazukieq.hkrime.core.panel.PanelTuning
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import timber.log.Timber

/**
 * 統一多鍵快照控制器（客語 12 鍵、普通話 9 鍵與未來多鍵方案共用同一條鏈路）。
 * refresh 在 Default 線程持 ENGINE_LOCK 讀取狀態與構建，Main 發布；
 * generation 丟棄過期結果；候選條枚舉 64、面板 600；快照帶 contextKey 供點擊校驗。
 */
class MultiKeyController(
    private val scope: CoroutineScope,
    private val onSnapshot: (PanelSnapshot) -> Unit,
    private val onTokenBindingsSynced: ((Map<Char, List<String>>) -> Unit)? = null,
) {

    var snapshot: PanelSnapshot = PanelSnapshot.EMPTY
        private set

    @Volatile var phonetics: List<PhoneticSelection> = emptyList()
        set(value) {
            if (field == value) return
            field = value.toList()
            generation++
            refreshJob?.cancel()
        }

    @Volatile private var pendingRestore: Pair<String, List<PhoneticSelection>>? = null

    fun scheduleRestore(code: String, confirmed: List<PhoneticSelection>) {
        phonetics = confirmed
        pendingRestore = code to confirmed.toList()
    }

    /** 必須在 ENGINE_LOCK 內調用；在按鍵或後台枚舉前把待重放的碼串與約束落到引擎。 */
    fun flushPendingRestoreLocked() {
        val pending = pendingRestore ?: return
        pendingRestore = null
        val (code, confirmed) = pending
        val constraint = PhoneticSelection.constraint(confirmed)
        val prevConstraint = Hkrime.getProperty(InitialDisambiguation.PROPERTY).orEmpty()
        val sameTokenInput = code.isNotEmpty() && code == Hkrime.getInput() &&
            (Hkrime.isMultiKeySpeller() || MultiKeyTokenBindings.isActive())
        if (prevConstraint != constraint) {
            Hkrime.setProperty(InitialDisambiguation.PROPERTY, constraint)
        }
        if (!sameTokenInput || prevConstraint == constraint) {
            replayEngineCodeLocked(code, onTokenBindingsSynced)
        }
    }

    var segmentAnchor: Char? = null
    var segmentMode: Boolean = false

    private var optionsVersion = 0

    fun invalidateForOptions() {
        optionsVersion++
        generation++
        refreshJob?.cancel()
    }

    fun invalidateForEngine() {
        pendingRestore = null
        engineVersion++
        generation++
        refreshJob?.cancel()
    }

    private var engineVersion = 0

    private val snapshots = object :
        LinkedHashMap<String, PanelSnapshot>(CACHE_CAPACITY, 0.75f, true) {
        override fun removeEldestEntry(
            eldest: MutableMap.MutableEntry<String, PanelSnapshot>?,
        ): Boolean = size > CACHE_CAPACITY
    }

    /** 低內存告警時僅清理可重建的快照 LRU 緩存，不影響當前活躍組字態。 */
    fun clearSnapshotCache() {
        synchronized(snapshots) {
            snapshots.clear()
        }
    }

    private inline fun <T> cacheLookup(key: String, block: (PanelSnapshot?) -> T): T =
        synchronized(snapshots) { block(snapshots[key]) }

    private fun cachePut(key: String, value: PanelSnapshot) {
        synchronized(snapshots) { snapshots[key] = value }
    }

    private fun assocTag(@Suppress("UNUSED_PARAMETER") profile: MultiKeyProfile): String = ""

    private fun logTag(profile: MultiKeyProfile): String = when {
        profile == MultiKeyProfile.Hakka12Key || profile.id == "schema:12key" -> "hakka12"
        profile == MultiKeyProfile.Mandarin9Key || profile.id == "schema:9key" -> "p9key"
        else -> "multikey"
    }

    private fun fastCacheKey(
        profile: MultiKeyProfile,
        remaining: String,
        full: Boolean,
        constraint: String,
        loadAll: Boolean = false,
    ): String =
        "f|p${profile.id}|$remaining|${if (full) (if (loadAll) "all" else "full") else "bar"}" +
            (if (segmentAnchor == null) "" else "|a" + segmentAnchor!!.code) +
            (if (segmentMode) "|seg" else "") +
            "|h$constraint|o$optionsVersion|e$engineVersion${assocTag(profile)}"

    fun lookupCached(
        remaining: String,
        confirmed: List<PhoneticSelection>,
        full: Boolean,
    ): PanelSnapshot? {
        if (remaining.isEmpty()) return null
        val profile = MultiKeyProfile.active
        val constraint = PhoneticSelection.constraint(confirmed)
        val key = fastCacheKey(profile, remaining, full, constraint)
        return cacheLookup(key) { it }
    }

    private var generation = 0
    private var refreshJob: Job? = null

    fun refresh(immediate: Boolean = false, full: Boolean = false, loadAll: Boolean = false) {
        val gen = ++generation
        refreshJob?.cancel()
        refreshJob = scope.launch(HkrimeEngineExecutor.dispatcher) {
            if (!immediate) delay(DEBOUNCE_MS)
            val activeAtStart = MultiKeyProfile.active
            val result = run {
                var offLockFetch: Triple<EngineLocalState, String, String>? = null
                var offLockLimit = 0
                var offLockRaw: List<Array<String>>? = null
                var offLockSidebar: List<HkCoreEngineAdapter.NativeSidebarSyllable>? = null
                var offLockFirstChars: List<String>? = null
                var offLockPrefix = ""
                var offLockConfirmed: List<PhoneticSelection> = emptyList()
                var offLockProfile: MultiKeyProfile = activeAtStart

                val immediateResult = synchronized(ENGINE_LOCK) {
                    runCatching {
                        val flushedRestore = (pendingRestore != null)
                        flushPendingRestoreLocked()
                        val profile = MultiKeyProfile.active
                        val confirmed = phonetics
                        val constraint = PhoneticSelection.constraint(confirmed)
                        if (Hkrime.getProperty(InitialDisambiguation.PROPERTY).orEmpty() != constraint) {
                            Hkrime.setProperty(InitialDisambiguation.PROPERTY, constraint)
                        }
                        val local = EngineLocalState.read()
                        if (local.isEmpty) {
                            Triple(local, PanelSnapshot.EMPTY, false)
                        } else {
                            val key = PanelSnapshotCommon.cacheKey(
                                local = local,
                                profileId = profile.id,
                                full = full,
                                segmentAnchor = segmentAnchor,
                                segmented = segmentMode,
                            ) + (if (full && loadAll) "|all" else "") +
                                "|h" + constraint + "|o" + optionsVersion + "|e" + engineVersion +
                                assocTag(profile)
                            val fKey = fastCacheKey(profile, local.remaining, full, constraint, full && loadAll)
                            val cached = if (flushedRestore || HkCoreEngineAdapter.isSnapshotTokensStale()) {
                                null
                            } else {
                                cacheLookup(key) { it } ?: cacheLookup(fKey) { it }
                            }
                            val limit = when {
                                !full -> BAR_CANDIDATES
                                loadAll -> PanelTuning.CONFIRM_ALL_LIMIT
                                confirmed.isNotEmpty() -> PanelTuning.CONFIRM_RECOMMEND_LIMIT
                                else -> PanelTuning.MAX_CANDIDATES
                            }
                            if (cached != null) {
                                Timber.d("%s:build %s cached=true ms=0.0", logTag(profile), key.replace('\u0000', '|'))
                                val synced = if (cached.contextKey == local.contextKey) {
                                    cached
                                } else {
                                    cached.copy(contextKey = local.contextKey)
                                }
                                Triple(local, synced, true)
                            } else {
                                val probeMore = full && confirmed.isNotEmpty() &&
                                    limit >= PanelTuning.CONFIRM_RECOMMEND_LIMIT &&
                                    limit < PanelTuning.CONFIRM_ALL_LIMIT
                                val fetchLimit = if (probeMore) limit + 1 else limit
                                offLockRaw = runCatching { Hkrime.candidatesSnapshot(fetchLimit) }.getOrNull()
                                offLockSidebar = runCatching {
                                    Hkrime.query_sidebar_syllables(PanelTuning.MAX_CONFIRM_SYLLABLES)
                                }.getOrNull()
                                val firstConfirmed = confirmed.firstOrNull()
                                offLockFirstChars = if (firstConfirmed != null &&
                                    !firstConfirmed.initialOnly && firstConfirmed.reading.isNotBlank()
                                ) {
                                    runCatching {
                                        Hkrime.query_syllable_chars(firstConfirmed.reading, 64)?.toList().orEmpty()
                                    }.getOrDefault(emptyList())
                                } else {
                                    null
                                }
                                // candidatesSnapshot 已同步更新 mContext；必須在拉取候選後重讀 local，
                                // 否則 rawPreedit / contextKey 會滯留上一鍵的舊快照（9 鍵截斷成上一鍵）。
                                val freshLocal = EngineLocalState.read().takeUnless { it.isEmpty } ?: local
                                val freshKey = if (freshLocal == local) {
                                    key
                                } else {
                                    PanelSnapshotCommon.cacheKey(
                                        local = freshLocal,
                                        profileId = profile.id,
                                        full = full,
                                        segmentAnchor = segmentAnchor,
                                        segmented = segmentMode,
                                    ) + (if (full && loadAll) "|all" else "") +
                                        "|h" + constraint + "|o" + optionsVersion + "|e" + engineVersion +
                                        assocTag(profile)
                                }
                                offLockPrefix = runCatching { Hkrime.getCompositionPrefix() }.getOrDefault("")
                                offLockLimit = limit
                                offLockConfirmed = confirmed
                                offLockProfile = profile
                                offLockFetch = Triple(freshLocal, freshKey, fKey)
                                null
                            }
                        }
                    }.getOrNull()
                }
                if (immediateResult != null) {
                    immediateResult
                } else if (offLockFetch != null) {
                    val (local, key, fKey) = offLockFetch!!
                    if (gen != generation) return@launch
                    val t0 = System.nanoTime()
                    val profile = offLockProfile
                    val built = MultiKeySnapshotBuilder.buildWithPrefetch(
                        local = local,
                        maxCandidates = offLockLimit,
                        wantGroups = full,
                        phonetics = offLockConfirmed,
                        preFetchedSnapshot = offLockRaw,
                        preFetchedInlinePrefix = offLockPrefix,
                        preFetchedSidebar = offLockSidebar,
                        preFetchedFirstChars = offLockFirstChars,
                        profile = profile,
                    )
                    Timber.d(
                        "%s:build %s cached=false ms=%.1f",
                        logTag(profile),
                        key.replace('\u0000', '|'),
                        (System.nanoTime() - t0) / 1e6,
                    )
                    if (built.hasCandidates) {
                        cachePut(key, built)
                        cachePut(fKey, built)
                    }
                    Triple(local, built, true)
                } else {
                    null
                }
            } ?: return@launch
            if (gen != generation) return@launch
            val (local, built, _) = result
            withContext(Dispatchers.Main.immediate) {
                if (gen != generation) return@withContext
                if (full && snapshot.groups.isEmpty() && built.barEntries.isNotEmpty() &&
                    snapshot.contextKey == contextKey(local) &&
                    snapshot.phonetics == built.phonetics
                ) {
                    val prev = snapshot.barEntries.take(12).map { it.text }
                    val now = built.barEntries.take(12).map { it.text }
                    if (prev != now) {
                        com.hazukieq.hkrime.util.DiagLog.d(
                            "bar",
                            "drift limited=${prev} full=${now}",
                        )
                    }
                }
                val t = System.nanoTime()
                if (local.isEmpty) emit(PanelSnapshot.EMPTY) else emit(built)
                val emitMs = (System.nanoTime() - t) / 1e6
                if (emitMs > 20.0) Timber.w("%s:emit %.1fms", logTag(MultiKeyProfile.active), emitMs)
            }
        }
    }

    fun reset() {
        generation++
        refreshJob?.cancel()
        emit(PanelSnapshot.EMPTY)
    }

    fun contextKey(local: EngineLocalState): String =
        CandidateSelection.contextKey(local.contextKey, engineVersion, optionsVersion)

    private fun emit(next: PanelSnapshot) {
        val published = if (next.isEmpty) next else next.copy(
            contextKey = CandidateSelection.contextKey(next.contextKey, engineVersion, optionsVersion),
        )
        snapshot = published
        onSnapshot(published)
        if (next.hasCandidates) fallbackRetryCount = 0
        if (!next.isEmpty && !next.hasCandidates) scheduleFallbackRetry()
    }

    private var fallbackRetryJob: Job? = null
    private var fallbackRetryCount = 0

    private fun scheduleFallbackRetry() {
        if (fallbackRetryCount >= MAX_FALLBACK_RETRIES) return
        fallbackRetryCount++
        fallbackRetryJob?.cancel()
        val gen = generation
        fallbackRetryJob = scope.launch {
            delay(FALLBACK_RETRY_MS)
            if (gen != generation) return@launch
            if (!Hkrime.isComposing()) return@launch
            refresh(immediate = true)
        }
    }

    companion object {
        private const val BAR_CANDIDATES = PanelTuning.BAR_CANDIDATES
        val ENGINE_LOCK: Any = Hkrime.ENGINE_LOCK
        private const val CACHE_CAPACITY = 24
        private const val FALLBACK_RETRY_MS = 90L
        private const val MAX_FALLBACK_RETRIES = 3
        private const val DEBOUNCE_MS = 120L
        private const val IDLE_WARMUP_THRESHOLD_MS = 60_000L
        @Volatile private var lastWindowHiddenMs: Long = 0L
        @Volatile private var lastWarmupMs: Long = 0L

        @JvmStatic
        fun noteWindowHidden() {
            lastWindowHiddenMs = android.os.SystemClock.elapsedRealtime()
        }

        /**
         * 冷喚醒定向預熱：僅在鍵盤隱藏閒置超過 60s 後、於後台 `hkrime-engine` 單線程輕觸詞典只讀索引頁，
         * 避免息屏/切應用後首鍵在主線程撞上 mmap Major Page Fault；不修改 Context、不整文件 madvise。
         */
        @JvmStatic
        fun warmupAfterIdle() {
            val now = android.os.SystemClock.elapsedRealtime()
            val hiddenAt = lastWindowHiddenMs
            if (hiddenAt <= 0L || (now - hiddenAt) < IDLE_WARMUP_THRESHOLD_MS) return
            if ((now - lastWarmupMs) < IDLE_WARMUP_THRESHOLD_MS) return
            lastWarmupMs = now
            HkrimeEngineExecutor.post {
                runCatching {
                    synchronized(ENGINE_LOCK) {
                        if (!Hkrime.isComposing()) {
                            Hkrime.query_syllable_chars("a", 1)
                        }
                    }
                }
            }
        }

        /** 在 ENGINE_LOCK 內按當前 speller 類型（Token-Set 句柄 / 傳統鍵碼）重放待選原碼。 */
        fun replayEngineCodeLocked(
            code: String,
            onTokenBindingsSynced: ((Map<Char, List<String>>) -> Unit)? = null,
        ) {
            if (Hkrime.isMultiKeySpeller() || MultiKeyTokenBindings.isActive()) {
                if (code.isEmpty()) Hkrime.clearComposition() else Hkrime.setTokenInput(code)
                val bindings = Hkrime.getTokenBindings()
                MultiKeyTokenBindings.update(bindings)
                onTokenBindingsSynced?.invoke(bindings)
            } else {
                Hkrime.clearComposition()
                if (code.isNotEmpty()) Hkrime.onText(code)
                Hkrime.getContexts()
            }
        }
    }
}
