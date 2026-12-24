package com.hazukieq.hkrime.ime.handwriting

import android.content.Context
import com.hazukieq.hkrime.core.Hkrime
import com.hazukieq.hkrime.core.nativeengine.HkCoreNative
import java.io.File
import timber.log.Timber

/**
 * 端側離線在線軌跡手寫識別引擎（HKHW v1 INT8，~3.08 MB，7,210 字符，零 Google / 第三方運行時依賴）。
 * 所有模型解包與推理均在後台線程執行，嚴禁阻塞主線程。
 */
object HandwritingEngine {
    private const val ASSET_MODEL_PATH = "hkrime/models/hkhw_v1_int8.bin"
    private const val LOCAL_MODEL_REL = "hkrime/models/hkhw_v1_int8.bin"

    data class Result(
        val text: String,
        val reading: String,
        /** 所屬疊寫槽位下標（-1 表示完整組句 #1，>=0 表示點擊後原地替換並鎖定該槽）。 */
        val sourceSlotIdx: Int = -1,
        /** 是否為已鎖定/固定拼接的組合候選（在候選條與展開面板顯示角標標識）。 */
        val isPinnedComposed: Boolean = false,
    )

    data class Slot(
        val candidates: List<Result>,
        val pinned: Boolean = false,
    )

    private val lock = Any()
    @Volatile
    private var nativePtr: Long = 0L
    @Volatile
    private var loadedModelBytes: Long = 0L

    /** 確保模型文件已從 assets 解包到本地私有目錄並載入原生實例（必須在後台線程調用）。 */
    fun ensureLoaded(context: Context): Boolean {
        if (nativePtr != 0L) return true
        synchronized(lock) {
            if (nativePtr != 0L) return true
            val modelFile = ensureModelExtracted(context.applicationContext) ?: return false
            val ptr = runCatching { HkCoreNative.hwOpen(modelFile.absolutePath) }
                .onFailure { Timber.e(it, "HandwritingEngine: hwOpen failed") }
                .getOrDefault(0L)
            if (ptr == 0L) {
                Timber.w("HandwritingEngine: hwOpen returned 0 for %s", modelFile.absolutePath)
                return false
            }
            nativePtr = ptr
            loadedModelBytes = modelFile.length()
            Timber.i("HandwritingEngine: loaded %s (%.2f MB)", modelFile.name, modelFile.length() / 1048576.0)
            return true
        }
    }

    /**
     * 在後台線程執行在線軌跡識別，並使用當前方案的 KenLM 語言模型重排 + 反查讀音。
     * - 單字/連寫均保留 CTC 原始排名並疊加輕量 KenLM 詞頻重排（把 `不耍/不騷` 糾成 `不要`）。
     */
    fun recognize(
        context: Context,
        strokes: List<List<Pair<Float, Float>>>,
        maxCandidates: Int = 12,
    ): List<Result> {
        if (strokes.isEmpty()) return emptyList()
        if (!ensureLoaded(context)) return emptyList()

        val validStrokes = strokes.filter { it.isNotEmpty() }
        if (validStrokes.isEmpty()) return emptyList()

        val totalPts = validStrokes.sumOf { it.size }
        val xy = FloatArray(totalPts * 2)
        val lens = IntArray(validStrokes.size)
        var offset = 0
        for (sIdx in validStrokes.indices) {
            val s = validStrokes[sIdx]
            lens[sIdx] = s.size
            for (pt in s) {
                xy[offset++] = pt.first
                xy[offset++] = pt.second
            }
        }

        val t0 = android.os.SystemClock.elapsedRealtime()
        val rawTexts = runNativeRecognize(validStrokes, maxCandidates)
        val elapsedMs = android.os.SystemClock.elapsedRealtime() - t0
        if (rawTexts.isEmpty()) {
            HandwritingDiagLog.logRecognize(loadedModelBytes, elapsedMs, validStrokes, emptyList(), emptyList())
            return emptyList()
        }

        val rawDedup = rawTexts.map { it.trim() }.filter { it.isNotEmpty() }.distinct()
        if (rawDedup.isEmpty()) return emptyList()
        val topIsSingle = rawDedup[0].codePointCount(0, rawDedup[0].length) == 1
        // 過濾掉 CTC 尾部低置信度的「符號/帶圈數字 + 漢字」雜訊組合（如 ⑧敏、⑥敏、“敏、1敏）
        val dedup = rawDedup.filterIndexed { idx, text ->
            if (idx == 0) return@filterIndexed true
            val cpCount = text.codePointCount(0, text.length)
            if (topIsSingle && cpCount > 1) {
                // 單字書寫時，丟棄混雜帶圈數字/標點/數字與漢字的尾端雜訊切分
                val hasCjk = text.any { ch -> Character.UnicodeScript.of(ch.code) == Character.UnicodeScript.HAN }
                val hasNonCjk = text.any { ch -> Character.UnicodeScript.of(ch.code) != Character.UnicodeScript.HAN }
                if (hasCjk && hasNonCjk) return@filterIndexed false
            }
            // 同時過濾極少用的帶圈數字符號（①..⑳）出現在尾部雜訊
            if (idx >= 3 && text.any { it in '\u2460'..'\u2473' }) return@filterIndexed false
            true
        }
        // 僅對多字連寫候選做「長度歸一化」KenLM 詞頻重排，避免 1 字短前綴因少扣一項對數概率而反超多字 #1（如 連 反超 連寫）
        val hasMultiChar = dedup.any { it.codePointCount(0, it.length) > 1 }
        val finalTexts = if (hasMultiChar && !topIsSingle) {
            rerankMultiCharCandidates(dedup) { Hkrime.scoreText(it) }
        } else {
            dedup
        }

        HandwritingDiagLog.logRecognize(
            modelBytes = loadedModelBytes,
            elapsedMs = elapsedMs,
            strokes = validStrokes,
            rawTexts = rawDedup,
            finalTexts = finalTexts,
        )

        return finalTexts.map { text ->
            Result(text = text, reading = Hkrime.queryTextReading(text))
        }
    }

    private fun runNativeRecognize(
        strokes: List<List<Pair<Float, Float>>>,
        maxCandidates: Int,
    ): Array<String> {
        val totalPts = strokes.sumOf { it.size }
        if (totalPts <= 0) return emptyArray()
        val xy = FloatArray(totalPts * 2)
        val lens = IntArray(strokes.size)
        var offset = 0
        for (sIdx in strokes.indices) {
            val s = strokes[sIdx]
            lens[sIdx] = s.size
            for (pt in s) {
                xy[offset++] = pt.first
                xy[offset++] = pt.second
            }
        }
        return synchronized(lock) {
            val ptr = nativePtr
            if (ptr == 0L) emptyArray()
            else runCatching { HkCoreNative.hwRecognize(ptr, xy, lens, maxCandidates) }
                .onFailure { Timber.e(it, "HandwritingEngine: hwRecognize failed") }
                .getOrDefault(emptyArray())
        }
    }

    internal fun rerankMultiCharCandidates(
        candidates: List<String>,
        lmScorer: (String) -> Float,
    ): List<String> = candidates.mapIndexed { rank, text ->
        val cp = text.codePointCount(0, text.length).coerceAtLeast(1)
        val rankScore = -rank * 0.65f
        val avgLm = lmScorer(text) / cp
        // 多字候選優先於同前綴單字，避免未歸一化求和把「連寫」壓到「連」後面
        val lengthBonus = if (cp >= 2) 0.35f else 0f
        Triple(text, rankScore + avgLm * 0.35f + lengthBonus, rank)
    }.sortedByDescending { it.second }.map { it.first }

    private fun isCjkText(text: String): Boolean =
        text.isNotEmpty() && text.all { ch ->
            Character.UnicodeScript.of(ch.code) == Character.UnicodeScript.HAN
        }

    /**
     * 疊寫組詞（模式 B 精簡版 + 單槽鎖定）：
     * - 僅保留 **1 條** 經 KenLM 重排後最優的完整組句作為 #1（`sourceSlotIdx = -1`，點擊上屏）；
     * - #2 起優先展示**最後一槽**的其餘備選（`sourceSlotIdx = lastIdx`），再補前面未鎖定槽的高置信備選，
     *   點擊任一備選即可原地替換並鎖定該槽（`pinned = true`），不上屏、可繼續往下寫；
     * - 非漢字槽位（數字/字母/標點）與已鎖定槽位（`pinned = true`）均鎖定首選，絕不被 KenLM 篡改。
     */
    fun composeSlots(
        slots: List<Slot>,
        maxCandidates: Int = 20,
        lmScorer: (String) -> Float = { Hkrime.scoreText(it) },
        readingLookup: (String) -> String = { Hkrime.queryTextReading(it) },
    ): List<Result> {
        val nonEmpty = slots.withIndex().filter { it.value.candidates.isNotEmpty() }
        if (nonEmpty.isEmpty()) return emptyList()
        if (nonEmpty.size == 1) {
            val sIdx = nonEmpty[0].index
            val isPinned = nonEmpty[0].value.pinned
            val cands = nonEmpty[0].value.candidates.take(maxCandidates)
            return cands.mapIndexed { i, r ->
                if (i == 0) {
                    r.copy(sourceSlotIdx = -1, isPinnedComposed = isPinned)
                } else {
                    r.copy(sourceSlotIdx = sIdx, isPinnedComposed = false)
                }
            }
        }

        data class Beam(val text: String, val acousticScore: Float, val chosenPerSlot: List<String>)
        var beams = listOf(Beam("", 0f, emptyList()))
        for ((_, slot) in nonEmpty) {
            val cands = slot.candidates
            val firstIsCjk = isCjkText(cands[0].text)
            val topSlot = when {
                slot.pinned -> cands.take(1)
                !firstIsCjk -> cands.take(1)
                else -> cands.filter { isCjkText(it.text) }.take(4).ifEmpty { cands.take(1) }
            }
            val next = ArrayList<Beam>(beams.size * topSlot.size)
            for (b in beams) {
                topSlot.forEachIndexed { idx, res ->
                    val stepPenalty = -idx * 0.75f
                    next.add(Beam(b.text + res.text, b.acousticScore + stepPenalty, b.chosenPerSlot + res.text))
                }
            }
            beams = if (next.size <= 1) {
                next
            } else {
                next.map { b ->
                    val lm = lmScorer(b.text)
                    b to (b.acousticScore + lm * 0.45f)
                }.sortedByDescending { it.second }
                    .take(12)
                    .map { it.first }
            }
        }

        val best = beams.firstOrNull() ?: return emptyList()
        val out = ArrayList<Result>(maxCandidates)
        // #1: 唯一一條最優完整句（固定拼接/多槽組合候選標記角標）
        out.add(
            Result(
                text = best.text,
                reading = readingLookup(best.text),
                sourceSlotIdx = -1,
                isPinnedComposed = true,
            ),
        )

        val seen = HashSet<String>(maxCandidates * 2)
        seen.add(best.text)
        // #2..: 優先展示當前最後一槽的其餘備選（原地修正剛寫的字）
        val lastOrigIdx = nonEmpty.last().index
        val lastChosen = best.chosenPerSlot.lastOrNull().orEmpty()
        for (alt in nonEmpty.last().value.candidates) {
            if (out.size >= maxCandidates) break
            if (alt.text != lastChosen && seen.add(alt.text)) {
                out.add(alt.copy(sourceSlotIdx = lastOrigIdx))
            }
        }
        // 其餘空位補前面未鎖定槽的前 3 個備選（便於寫到後面才發現首字/前字錯時也能一鍵修正）
        for (k in nonEmpty.lastIndex - 1 downTo 0) {
            if (out.size >= maxCandidates) break
            val origIdx = nonEmpty[k].index
            val slot = nonEmpty[k].value
            if (slot.pinned) continue
            val chosen = best.chosenPerSlot.getOrNull(k).orEmpty()
            var added = 0
            for (alt in slot.candidates) {
                if (out.size >= maxCandidates || added >= 3) break
                if (alt.text != chosen && seen.add(alt.text)) {
                    out.add(alt.copy(sourceSlotIdx = origIdx))
                    added++
                }
            }
        }
        return out
    }

    fun composeStackedSlots(
        slots: List<List<Result>>,
        maxCandidates: Int = 20,
        pinLastSlotFirst: Boolean = false,
        lmScorer: (String) -> Float = { Hkrime.scoreText(it) },
        readingLookup: (String) -> String = { Hkrime.queryTextReading(it) },
    ): List<Result> = composeSlots(
        slots = slots.mapIndexed { idx, list ->
            Slot(candidates = list, pinned = pinLastSlotFirst && idx == slots.lastIndex)
        },
        maxCandidates = maxCandidates,
        lmScorer = lmScorer,
        readingLookup = readingLookup,
    )

    fun close() {
        synchronized(lock) {
            val ptr = nativePtr
            nativePtr = 0L
            if (ptr != 0L) {
                runCatching { HkCoreNative.hwClose(ptr) }
            }
        }
    }

    private fun ensureModelExtracted(appContext: Context): File? {
        val target = File(appContext.filesDir, LOCAL_MODEL_REL)
        val stampFile = File(target.parentFile, target.name + ".stamp")
        val apkStamp = runCatching {
            val pkg = appContext.packageManager.getPackageInfo(appContext.packageName, 0)
            "${pkg.lastUpdateTime}:${pkg.longVersionCode}"
        }.getOrDefault("")
        val cachedStamp = runCatching {
            if (stampFile.isFile) stampFile.readText().trim() else ""
        }.getOrDefault("")
        if (target.isFile && target.length() > 1024L && apkStamp.isNotEmpty() && cachedStamp == apkStamp) {
            return target
        }
        return runCatching {
            target.parentFile?.mkdirs()
            val tmp = File(target.parentFile, target.name + ".tmp")
            appContext.assets.open(ASSET_MODEL_PATH).use { input ->
                tmp.outputStream().use { output -> input.copyTo(output) }
            }
            if (!tmp.renameTo(target)) {
                tmp.copyTo(target, overwrite = true)
                tmp.delete()
            }
            if (apkStamp.isNotEmpty()) {
                runCatching { stampFile.writeText(apkStamp) }
            }
            target
        }.onFailure {
            Timber.e(it, "HandwritingEngine: failed to extract %s", ASSET_MODEL_PATH)
        }.getOrNull()
    }
}
