package com.hazukieq.hkrime.ime.handwriting

import android.content.Context
import android.graphics.Rect
import android.graphics.drawable.GradientDrawable
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import androidx.core.graphics.ColorUtils
import com.hazukieq.hkrime.core.HkrimeEngineExecutor
import com.hazukieq.hkrime.core.panel.CandidateItem
import com.hazukieq.hkrime.core.panel.PanelMode
import com.hazukieq.hkrime.core.panel.PanelSnapshot
import com.hazukieq.hkrime.core.panel.SyllableGroup
import com.hazukieq.hkrime.data.Config
import com.hazukieq.hkrime.ime.text.Candidate
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * 半屏手寫畫布控制器（與原生 `hwriting` 內置鍵盤完全統一）：
 * - 右列功能鍵（`⌫ / ， / 。 / ？ / ！`）與底行功能鍵（`符 / 123 / 空格 / 英文 / 回車`）
 *   全部由原生 [KeyboardView] 繪製並走標準 `TextInputManager` 事件鏈，按壓手感、主題、長按連刪、
 *   重按清空、震動音效與 9 鍵 / 12 鍵 / 26 鍵 100% 一致；
 * - 本控制器僅在鍵盤左上留空矩形（`Keyboard.handwritingCanvasRect`）疊放 [HandwritingCanvasView]，
 *   並負責在線軌跡識別、模式 B 疊寫組詞、候選條發布與退格/上屏協同。
 */
class HandwritingPanelController(
    private val context: Context,
    private val keyboardView: View,
    private val inputArea: ViewGroup,
    private val candidateView: Candidate?,
    private val onCommitText: (text: String, reading: String) -> Unit,
    private val onDismissed: () -> Unit,
) {
    private val density = context.resources.displayMetrics.density
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

    private var canvasContainer: FrameLayout? = null
    private var canvasView: HandwritingCanvasView? = null
    private var recognizeJob: Job? = null
    private var fadeJob: Job? = null
    private var generation = 0

    /** 模式 B 疊寫組詞緩衝槽（支持逐槽 `pinned` 鎖定，已手動修正的字不會被後續 KenLM 篡改）。 */
    private val committedSlots = ArrayList<HandwritingEngine.Slot>()

    /** 當前正在畫布上書寫（尚未淡出鎖定）的即時識別槽。 */
    private var activeSlot: HandwritingEngine.Slot? = null
    private var currentResults: List<HandwritingEngine.Result> = emptyList()

    val isShown: Boolean get() = canvasContainer?.visibility == View.VISIBLE

    fun hasPendingCandidates(): Boolean = currentResults.isNotEmpty()

    /** 構建供現有 `CandidatePanelController` 展開網格展示的標準快照（含全部 Top-20 候選與反查讀音）。 */
    fun buildPanelSnapshot(): PanelSnapshot? {
        if (currentResults.isEmpty()) return null
        val items = currentResults.mapIndexed { idx, res ->
            CandidateItem(
                text = res.text,
                comment = res.reading,
                index = idx,
                openccModified = res.isPinnedComposed,
            )
        }
        val group = SyllableGroup("手写", emptyList(), items, segment = 0)
        return PanelSnapshot(
            input = "hw",
            consumedEnd = 0,
            remaining = "hw",
            groups = listOf(group),
            fallback = null,
            barEntries = items,
            recommend = items,
            previewText = items.firstOrNull()?.text.orEmpty(),
            inlineText = items.firstOrNull()?.text.orEmpty(),
            contextKey = "$HW_CONTEXT_PREFIX$generation",
            mode = PanelMode.DIRECT,
        )
    }

    /** 將手寫畫布對齊到 `hwriting` 鍵盤的左上留空矩形並顯示（絕不隱藏底部原生 `KeyboardView`）。 */
    fun show(canvasRect: Rect?) {
        val container = ensureViews()
        applyTheme()
        if (canvasRect != null && canvasRect.width() > 0 && canvasRect.height() > 0) {
            val lp = (container.layoutParams as? FrameLayout.LayoutParams)
                ?: FrameLayout.LayoutParams(
                    canvasRect.width(),
                    canvasRect.height(),
                    Gravity.TOP or Gravity.START,
                )
            lp.width = canvasRect.width()
            lp.height = canvasRect.height()
            lp.gravity = Gravity.TOP or Gravity.START
            lp.leftMargin = keyboardView.left + keyboardView.paddingLeft + canvasRect.left
            lp.topMargin = keyboardView.top + keyboardView.paddingTop + canvasRect.top
            container.layoutParams = lp
        }
        val wasShown = isShown
        container.visibility = View.VISIBLE
        container.bringToFront()
        if (!wasShown) {
            clearCanvasAndCandidates()
        }
        scope.launch(HkrimeEngineExecutor.dispatcher) {
            HandwritingEngine.ensureLoaded(context)
        }
    }

    fun setCanvasVisible(visible: Boolean) {
        val container = canvasContainer ?: return
        container.visibility = if (visible) View.VISIBLE else View.INVISIBLE
    }

    fun hide() {
        if (canvasContainer == null) return
        commitPendingTop1IfAny()
        recognizeJob?.cancel()
        fadeJob?.cancel()
        generation++
        clearCanvasAndCandidates()
        canvasContainer?.visibility = View.GONE
        onDismissed()
    }

    /**
     * 供 `TextInputManager` 在原生 `BackSpace` 按下時優先回退手寫狀態：
     * - 有未識別筆畫 → 清空畫布；
     * - 有疊寫候選槽 → 逐槽回退最後一字；
     * - 返回 `false` 表示手寫緩衝已空，交給原生 `BackSpace` 正常刪除編輯框文字（含長按連刪/重按清空）。
     */
    fun handleBackspace(): Boolean {
        if (!isShown) return false
        val canvas = canvasView
        return when {
            canvas != null && canvas.hasStrokes() -> {
                canvas.clear()
                activeSlot = null
                refreshComposedFromCommittedSlots()
                scope.launch(HkrimeEngineExecutor.dispatcher) {
                    HandwritingDiagLog.logBackspace("strokes", committedSlots.size)
                }
                true
            }
            activeSlot != null -> {
                activeSlot = null
                refreshComposedFromCommittedSlots()
                scope.launch(HkrimeEngineExecutor.dispatcher) {
                    HandwritingDiagLog.logBackspace("active", committedSlots.size)
                }
                true
            }
            committedSlots.isNotEmpty() -> {
                committedSlots.removeAt(committedSlots.lastIndex)
                refreshComposedFromCommittedSlots()
                val rem = committedSlots.size
                scope.launch(HkrimeEngineExecutor.dispatcher) {
                    HandwritingDiagLog.logBackspace("slot", rem)
                }
                true
            }
            else -> false
        }
    }

    /** 若存在待選手寫結果，將 #1 上屏並清空手寫緩衝，返回 `true`。 */
    fun commitPendingTop1IfAny(): Boolean {
        val first = currentResults.firstOrNull() ?: return false
        onCommitText(first.text, first.reading)
        clearCanvasAndCandidates()
        return true
    }

    /**
     * 候選條或展開面板點擊分發（方案 A 統一行為）：
     * - 點擊 `#1`（`index == 0`）：直接上屏並清空狀態（單字或整句均 1 下上屏）；
     * - 點擊 `#2..K`（`index > 0`）：無論第 1 字還是第 N 字，一律**原地替換並鎖定**對應槽位
     *   （`pinned = true`），清空畫布且**不強制上屏**，用戶可立即繼續書寫下一字（或點 `#1`/空格/回車上屏）。
     */
    fun handleCandidatePressed(index: Int): Boolean {
        if (!isShown && canvasContainer?.visibility != View.INVISIBLE) return false
        val item = currentResults.getOrNull(index) ?: return false
        val totalSlots = committedSlots.size + (if (activeSlot != null) 1 else 0)
        scope.launch(HkrimeEngineExecutor.dispatcher) {
            HandwritingDiagLog.logPick(index, item.text, totalSlots)
        }
        if (index > 0) {
            lockActiveSlotIfAny()
            if (committedSlots.isNotEmpty()) {
                val targetIdx = item.sourceSlotIdx.takeIf { it in committedSlots.indices }
                    ?: committedSlots.lastIndex
                val oldSlot = committedSlots[targetIdx]
                val reordered = listOf(item.copy(sourceSlotIdx = -1)) +
                    oldSlot.candidates.filter { it.text != item.text }
                committedSlots[targetIdx] = HandwritingEngine.Slot(candidates = reordered, pinned = true)
                canvasView?.clear()
                refreshComposedFromCommittedSlots()
                return true
            }
        }
        onCommitText(item.text, item.reading)
        clearCanvasAndCandidates()
        return true
    }

    fun clearCanvasAndCandidates() {
        recognizeJob?.cancel()
        fadeJob?.cancel()
        generation++
        committedSlots.clear()
        activeSlot = null
        currentResults = emptyList()
        canvasView?.clear()
        candidateView?.setShowComment(false)
        candidateView?.clearExternalCandidates()
    }

    fun destroy() {
        recognizeJob?.cancel()
        fadeJob?.cancel()
        scope.cancel()
        canvasContainer?.let { (it.parent as? ViewGroup)?.removeView(it) }
        canvasContainer = null
        canvasView = null
    }

    private fun lockActiveSlotIfAny() {
        val cur = activeSlot
        if (cur != null && cur.candidates.isNotEmpty()) {
            committedSlots.add(cur)
            activeSlot = null
        }
    }

    private fun refreshComposedFromCommittedSlots() {
        val gen = ++generation
        recognizeJob?.cancel()
        fadeJob?.cancel()
        if (committedSlots.isEmpty()) {
            currentResults = emptyList()
            candidateView?.setShowComment(false)
            candidateView?.clearExternalCandidates()
            return
        }
        val snapshotSlots = committedSlots.toList()
        recognizeJob = scope.launch {
            val composed = withContext(HkrimeEngineExecutor.dispatcher) {
                HandwritingEngine.composeSlots(
                    snapshotSlots,
                    maxCandidates = 20,
                )
            }
            if (gen != generation || !isShown) return@launch
            publishResults(composed)
        }
    }

    private fun publishResults(results: List<HandwritingEngine.Result>) {
        currentResults = results
        if (results.isEmpty()) {
            candidateView?.setShowComment(false)
            candidateView?.clearExternalCandidates()
        } else {
            val entries = results.map { Candidate.BarEntry(it.text, it.reading, it.isPinnedComposed) }
            candidateView?.setShowComment(com.hazukieq.hkrime.ime.text.CandidateRewriteBadge.isCommentEnabled())
            candidateView?.setCandidates(entries)
        }
    }

    private fun ensureViews(): FrameLayout {
        canvasContainer?.let { return it }

        val container = FrameLayout(context).apply {
            visibility = View.GONE
            isClickable = true
        }
        val canvas = HandwritingCanvasView(context).apply {
            layoutParams = FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.MATCH_PARENT,
            )
            onNewWritingSession = {
                lockActiveSlotIfAny()
            }
            onStrokeStarted = {
                recognizeJob?.cancel()
                fadeJob?.cancel()
                generation++
            }
            onStrokeFinished = { strokes ->
                scheduleRecognizeAndFade(strokes)
            }
        }
        container.addView(canvas)
        inputArea.addView(container)
        canvasContainer = container
        canvasView = canvas
        return container
    }

    private fun scheduleRecognizeAndFade(strokes: List<List<Pair<Float, Float>>>) {
        val gen = ++generation
        recognizeJob?.cancel()
        fadeJob?.cancel()
        if (strokes.isEmpty()) {
            currentResults = emptyList()
            candidateView?.setShowComment(false)
            candidateView?.clearExternalCandidates()
            return
        }
        // 階段 1：每抬一筆後 140ms 靜默實時預覽（絕不清畫布、絕不打斷書寫）：
        // 用戶完全無需關心淡出時機，可直接原位連續疊寫或橫排連寫，候選條實時刷新。
        recognizeJob = scope.launch {
            delay(PREVIEW_DEBOUNCE_MS)
            if (gen != generation || !isShown) return@launch
            val priorSlots = committedSlots.toList()
            val (slotResults, composed) = withContext(HkrimeEngineExecutor.dispatcher) {
                val single = HandwritingEngine.recognize(context, strokes, maxCandidates = 20)
                val allSlots = if (single.isEmpty()) {
                    priorSlots
                } else {
                    priorSlots + HandwritingEngine.Slot(candidates = single, pinned = false)
                }
                val all = HandwritingEngine.composeSlots(allSlots, maxCandidates = 20)
                single to all
            }
            if (gen != generation || !isShown) return@launch
            activeSlot = if (slotResults.isNotEmpty()) {
                HandwritingEngine.Slot(candidates = slotResults, pinned = false)
            } else {
                null
            }
            publishResults(composed)

            // 階段 2：僅當用戶長時間停筆（1.1s 無新落筆）才自然鎖定當前槽並平滑淡出清空畫布
            fadeJob = scope.launch {
                delay(IDLE_FADE_MS)
                if (gen != generation || !isShown) return@launch
                lockActiveSlotIfAny()
                canvasView?.fadeOutAndClear(FADE_DURATION_MS)
            }
        }
    }

    fun applyTheme() {
        val container = canvasContainer ?: return
        val cfg = runCatching { Config.get(context) }.getOrNull()
        val bg = cfg?.getColor("keyboard_back_color")
            ?: cfg?.getColor("back_color")
            ?: 0xFFD2D5DC.toInt()
        val keyBg = cfg?.getColor("key_back_color") ?: 0xFFFFFFFF.toInt()
        val textCol = cfg?.getColor("key_text_color") ?: 0xFF141519.toInt()
        val cornerDp = cfg?.getFloat("round_corner", 8f) ?: 8f
        val isDark = ColorUtils.calculateLuminance(bg) < 0.35

        container.background = GradientDrawable().apply {
            setColor(keyBg)
            cornerRadius = cornerDp * density
            setStroke(dp(1), ColorUtils.setAlphaComponent(textCol, if (isDark) 36 else 24))
        }
        canvasView?.applyTheme(
            inkColor = textCol,
            guideColor = ColorUtils.setAlphaComponent(textCol, if (isDark) 42 else 30),
            hintColor = ColorUtils.setAlphaComponent(textCol, if (isDark) 105 else 90),
        )
    }

    private fun dp(v: Int): Int = (v * density).toInt()

    companion object {
        const val HW_CONTEXT_PREFIX = "hw:"
        private const val PREVIEW_DEBOUNCE_MS = 120L
        private const val IDLE_FADE_MS = 450L
        private const val FADE_DURATION_MS = 160L
    }
}
