package com.hazukieq.hkrime.ime.text

import android.content.Context
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.util.TypedValue
import android.view.Gravity
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.widget.PopupWindow
import androidx.core.graphics.ColorUtils
import com.blankj.utilcode.util.BarUtils
import com.hazukieq.hkrime.core.Hkrime
import com.hazukieq.hkrime.core.multikey.PreeditPresentation
import com.hazukieq.hkrime.data.Config
import com.hazukieq.hkrime.data.KeyboardLayoutResolver
import com.hazukieq.hkrime.databinding.CompositionRootBinding
import timber.log.Timber
import java.lang.ref.WeakReference
import kotlin.math.min
import kotlin.math.roundToInt

/** 觸屏模式懸浮編碼條展示邏輯產出的不可變視圖狀態（與 Android View / PopupWindow 解耦）。 */
data class TouchPreeditDisplayState(
    val text: String,
    val highlightStart: Int,
    val highlightEnd: Int,
    val underlineStart: Int = 0,
    val underlineEnd: Int = 0,
) {
    val isEmpty: Boolean get() = text.isEmpty()

    companion object {
        @JvmField
        val EMPTY = TouchPreeditDisplayState("", 0, 0)
    }
}

/**
 * 觸屏軟鍵盤模式專用的懸浮窗容器（Android `PopupWindow`）：
 * - **術語邊界**：本類是承載顯示的 **PopupWindow（UI 懸浮窗容器）**，不是 **Preedit（編碼預覽文本模型）**；
 *   Preedit 文本的計算與對齊歸屬 `PreeditPresentation` / `MultiKeyProfile`，本類僅負責窗口生命週期、幾何定位與繪製。
 * - 與外設鍵盤模式（`ime/hardware` 的 `Hardware*Overlay`）徹底隔離，不承載物理鍵盤懸浮窗；
 * - 所有佈局/尺寸/位置/觸摸滾動策略均由系統鎖定，不再對主題開放自定義參數；
 * - 主題僅提供配色（`text_back_color`、`text_color`、`hilited_text_color`、`hilited_back_color`）與字體。
 */
class TouchPreeditPopupWindow(private val appContext: Context) {

    private val handler = Handler(Looper.getMainLooper())
    private var binding: CompositionRootBinding? = null
    private var popupWindow: PopupWindow? = null
    private var anchorRef: WeakReference<View>? = null

    var isEnabled: Boolean = false
        private set

    private var prefEnabled: Boolean = false

    private var edgeMarginPx: Int = 0
    private var bottomGapPx: Int = 0
    private var pendingState: TouchPreeditDisplayState = TouchPreeditDisplayState.EMPTY
    private var limitHintActive: Boolean = false
    private var lastPopupX: Int = Int.MIN_VALUE
    private var lastPopupY: Int = Int.MIN_VALUE
    private var lastPopupW: Int = -1
    private var lastPopupH: Int = -1

    /** 點擊懸浮編碼條中第 N（>= 1）個未鎖定音節時回調，用於局部糾錯。 */
    var onSyllableTapListener: ((syllableIndex: Int) -> Unit)? = null
        set(value) {
            field = value
            binding?.compositions?.onSyllableTapListener = value
        }

    private val hideLimitHintRunnable = Runnable {
        limitHintActive = false
        val b = binding ?: return@Runnable
        if (b.codeLimitHint.visibility == View.GONE) return@Runnable
        b.codeLimitHint.visibility = View.GONE
        if (isEnabled && !pendingState.isEmpty) {
            handler.removeCallbacks(showOrUpdateRunnable)
            handler.post(showOrUpdateRunnable)
        }
    }

    private val showOrUpdateRunnable = Runnable { showOrUpdateNow() }

    private val deferredUpdateRunnable = Runnable {
        val b = binding ?: return@Runnable
        val anchor = anchorRef?.get() ?: return@Runnable
        if (!isEnabled || anchor.windowToken == null) return@Runnable
        applyLiveUpdate(anchor, b)
    }

    private fun showOrUpdateNow() {
        val win = popupWindow ?: return
        val b = binding ?: return
        val anchor = anchorRef?.get() ?: return
        if (!isEnabled || anchor.windowToken == null || pendingState.isEmpty) return

        val maxW = PreeditScrollView.resolveFixedMaxWidthPx(appContext)
        b.compositionRoot.measure(
            View.MeasureSpec.makeMeasureSpec(maxW, View.MeasureSpec.AT_MOST),
            View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED),
        )
        val popupW = min(b.compositionRoot.measuredWidth, maxW).coerceAtLeast(1)
        val popupH = b.compositionRoot.measuredHeight.coerceAtLeast(1)

        val loc = IntArray(2)
        anchor.getLocationOnScreen(loc)
        val x = edgeMarginPx
        val y = popupTop(loc[1], popupH, bottomGapPx,
            if (Build.VERSION.SDK_INT < Build.VERSION_CODES.M) BarUtils.getStatusBarHeight() else 0)
        try {
            if (!win.isShowing) {
                win.width = popupW
                win.height = popupH
                win.showAtLocation(anchor, Gravity.START or Gravity.TOP, x, y)
                lastPopupX = x
                lastPopupY = y
                lastPopupW = popupW
                lastPopupH = popupH
            } else if (x != lastPopupX || y != lastPopupY || popupW != lastPopupW || popupH != lastPopupH) {
                win.update(x, y, popupW, popupH)
                lastPopupX = x
                lastPopupY = y
                lastPopupW = popupW
                lastPopupH = popupH
            }
        } catch (e: WindowManager.BadTokenException) {
            isEnabled = false
            Timber.w(e, "無法顯示候選懸浮窗（系統窗口權限限制），本次會話已停用懸浮窗")
            if (win.isShowing) win.dismiss()
            resetPopupGeometryCache()
        }
    }

    private fun resetPopupGeometryCache() {
        lastPopupX = Int.MIN_VALUE
        lastPopupY = Int.MIN_VALUE
        lastPopupW = -1
        lastPopupH = -1
    }

    fun create(overlayContext: Context, windowLayoutType: Int) {
        destroy()
        val density = appContext.resources.displayMetrics.density.let { if (it > 0f) it else 1f }
        edgeMarginPx = (FIXED_EDGE_MARGIN_DP * density).roundToInt()
        bottomGapPx = (FIXED_BOTTOM_GAP_DP * density).roundToInt()

        val b = CompositionRootBinding.inflate(LayoutInflater.from(overlayContext))
        val padH = (FIXED_PADDING_H_DP * density).roundToInt()
        val padV = (FIXED_PADDING_V_DP * density).roundToInt()
        val textPx = TypedValue.applyDimension(
            TypedValue.COMPLEX_UNIT_SP,
            FIXED_TEXT_SIZE_SP,
            appContext.resources.displayMetrics,
        ).roundToInt()
        b.compositions.applyFixedMetrics(textPx, FIXED_LETTER_SPACING, padH, padV)
        b.compositions.onSyllableTapListener = onSyllableTapListener
        b.codeLimitHint.setPadding(padH, (2f * density).roundToInt(), padH, 0)
        b.codeLimitHint.visibility = View.GONE
        limitHintActive = false

        val win = PopupWindow(b.compositionRoot).apply {
            isTouchable = true
            isClippingEnabled = false
            inputMethodMode = PopupWindow.INPUT_METHOD_NOT_NEEDED
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
                this.windowLayoutType = windowLayoutType
                setIsLaidOutInScreen(true)
            }
        }
        binding = b
        popupWindow = win
        hide()
    }

    fun reset(config: Config, prefEnabled: Boolean) {
        this.prefEnabled = prefEnabled
        isEnabled = prefEnabled && canShowFloatingWindow(appContext)
        binding?.compositions?.visibility = if (isEnabled) View.VISIBLE else View.GONE
        applyTheme(config)
        hide()
    }

    /** 用戶在輸入法運行期間授予或撤銷懸浮窗權限後，於下次喚起鍵盤/更新編碼時即時同步狀態。 */
    fun refreshPermissionState(): Boolean {
        val allowed = prefEnabled && canShowFloatingWindow(appContext)
        if (allowed != isEnabled) {
            isEnabled = allowed
            binding?.compositions?.visibility = if (allowed) View.VISIBLE else View.GONE
            if (!allowed) hide()
        }
        return isEnabled
    }

    fun applyTheme(config: Config) {
        val win = popupWindow
        if (win != null) {
            val fillColor = config.getColor("text_back_color") ?: config.getColor("back_color") ?: Color.WHITE
            val borderColor = config.getColor("border_color")
                ?: ColorUtils.setAlphaComponent(
                    if (ColorUtils.calculateLuminance(fillColor) < 0.4) Color.WHITE else Color.BLACK,
                    36,
                )
            val density = appContext.resources.displayMetrics.density.let { if (it > 0f) it else 1f }
            val strokePx = (0.75f * density).roundToInt().coerceAtLeast(1)
            val topRightRadius = FIXED_TOP_RIGHT_RADIUS_DP * density
            val bg = android.graphics.drawable.LayerDrawable(
                arrayOf(
                    GradientDrawable().apply {
                        shape = GradientDrawable.RECTANGLE
                        cornerRadii = floatArrayOf(0f, 0f, topRightRadius, topRightRadius, 0f, 0f, 0f, 0f)
                        setColor(fillColor)
                        setStroke(strokePx, borderColor)
                    },
                ),
            ).apply {
                // 紧贴左边缘与候选栏上沿：隐藏左/下边框，仅保留上/右极细分割线与右上圆角
                setLayerInset(0, -strokePx, 0, 0, -strokePx)
            }
            win.setBackgroundDrawable(bg)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.LOLLIPOP) {
                win.elevation = 0f
            }
        }
        val b = binding ?: return
        val textColor = config.getColor("text_color") ?: Color.BLACK
        val hilitedTextColor = config.getColor("hilited_text_color") ?: textColor
        val hilitedBackColor = config.getColor("hilited_back_color") ?: Color.TRANSPARENT
        val backColor = config.getColor("back_color") ?: Color.TRANSPARENT
        val tfText: Typeface? = config.getFont("text_font")
        b.compositions.applyThemeStyle(textColor, hilitedTextColor, hilitedBackColor, backColor, tfText)
        val hintColor = if (ColorUtils.calculateLuminance(textColor) > 0.5) {
            0xFFFBBF24.toInt()
        } else {
            0xFFD97706.toInt()
        }
        b.codeLimitHint.setTextColor(hintColor)
        if (tfText != null) b.codeLimitHint.typeface = tfText
    }

    fun showLimitNotice(limit: Int): Boolean {
        val b = binding ?: return false
        val anchor = anchorRef?.get() ?: return false
        if (!isEnabled || anchor.windowToken == null || pendingState.isEmpty) return false
        limitHintActive = true
        b.codeLimitHint.text = "已达 $limit 键编码上限"
        b.codeLimitHint.visibility = View.VISIBLE
        handler.removeCallbacks(hideLimitHintRunnable)
        handler.postDelayed(hideLimitHintRunnable, LIMIT_NOTICE_DURATION_MS)
        handler.removeCallbacks(showOrUpdateRunnable)
        handler.post(showOrUpdateRunnable)
        return true
    }

    fun update(anchor: View?) {
        val b = binding
        if (!isEnabled || anchor == null || b == null) {
            hide()
            return
        }
        // 原子單幀同步去閃爍：多鍵模式下若懸浮條已顯示上一幀，且新鍵異步快照尚未落地，
        // 暫緩繪製臨時猜測，待快照到達時與候選條同幀一次切換；超過 45ms 仍未到則兜底渲染。
        if (popupWindow?.isShowing == true && !pendingState.isEmpty && Hkrime.isTwelveKeySchema()) {
            val liveInput = Hkrime.getInput()
            if (liveInput.isNotEmpty() && !PreeditPresentation.hasPublishedFrame(liveInput)) {
                anchorRef = WeakReference(anchor)
                handler.removeCallbacks(deferredUpdateRunnable)
                handler.postDelayed(deferredUpdateRunnable, DEFERRED_PREEDIT_TIMEOUT_MS)
                return
            }
        }
        handler.removeCallbacks(deferredUpdateRunnable)
        applyLiveUpdate(anchor, b)
    }

    private fun applyLiveUpdate(anchor: View, b: CompositionRootBinding) {
        val state = buildLiveDisplayState()
        if (state.isEmpty) {
            hide()
            return
        }
        anchorRef = WeakReference(anchor)
        val sameState = state == pendingState && popupWindow?.isShowing == true
        pendingState = state
        if (!sameState) {
            b.compositionRoot.visibility = View.VISIBLE
            b.compositions.visibility = View.VISIBLE
            b.compositions.render(state)
        }
        handler.removeCallbacks(showOrUpdateRunnable)
        if (anchor.windowToken != null) {
            showOrUpdateNow()
        } else {
            handler.post(showOrUpdateRunnable)
        }
    }

    fun hide() {
        handler.removeCallbacks(showOrUpdateRunnable)
        handler.removeCallbacks(deferredUpdateRunnable)
        handler.removeCallbacks(hideLimitHintRunnable)
        limitHintActive = false
        binding?.codeLimitHint?.visibility = View.GONE
        pendingState = TouchPreeditDisplayState.EMPTY
        resetPopupGeometryCache()
        popupWindow?.let { win ->
            if (win.isShowing) win.dismiss()
        }
        binding?.compositions?.resetScrollState()
    }

    /** 診斷：直接讀取懸浮窗實際顯示狀態與 TextView 已渲染文字（不讀引擎內部變量）。 */
    fun debugUiState(): Pair<Boolean, String> {
        val showing = popupWindow?.isShowing == true && binding?.compositions?.visibility == View.VISIBLE
        val text = if (showing) binding?.compositions?.text?.toString().orEmpty() else ""
        return showing to text
    }

    fun destroy() {
        handler.removeCallbacks(showOrUpdateRunnable)
        handler.removeCallbacks(deferredUpdateRunnable)
        handler.removeCallbacks(hideLimitHintRunnable)
        limitHintActive = false
        pendingState = TouchPreeditDisplayState.EMPTY
        popupWindow?.let { win ->
            if (win.isShowing) win.dismiss()
        }
        popupWindow = null
        binding = null
        anchorRef = null
    }

    private fun buildLiveDisplayState(): TouchPreeditDisplayState {
        val comp = Hkrime.getComposition() ?: return TouchPreeditDisplayState.EMPTY
        val schemaId = Hkrime.getSchemaId()
        val raw = com.hazukieq.hkrime.core.panel.TableDisplayXlit.apply(schemaId, comp.text.orEmpty())
        if (raw.isEmpty()) return TouchPreeditDisplayState.EMPTY
        val isMultiKeySession = Hkrime.isTwelveKeySchema()
        val caps = KeyboardLayoutResolver.capabilitiesOf(
            Hkrime.getSchemaKeyboardType(schemaId),
        )
        val materialize = caps.materializePreeditFromCandidate && !isMultiKeySession
        val topComment = if (materialize) {
            Hkrime.getCandidates()?.firstOrNull()?.comment
        } else {
            null
        }
        val base = resolveDisplayState(
            rawText = raw,
            rawStart = comp.start,
            rawEnd = comp.end,
            materializeFromCandidate = materialize,
            topCandidateComment = topComment,
        )
        if (!isMultiKeySession) {
            val prefixEnd = comp.start.coerceIn(0, base.text.length)
            if (prefixEnd > 0 && prefixEnd < base.text.length) {
                return base.copy(underlineStart = 0, underlineEnd = prefixEnd)
            }
            return base
        }
        val ul = PreeditPresentation.confirmedUnderlineRange(base.text) ?: return base
        return base.copy(underlineStart = ul.first, underlineEnd = ul.second)
    }

    companion object {
        internal fun popupTop(anchorY: Int, height: Int, gap: Int, statusInset: Int): Int =
            anchorY - height - gap - statusInset

        private const val FIXED_TEXT_SIZE_SP = 14f
        private const val FIXED_LETTER_SPACING = 0.04f
        private const val FIXED_PADDING_H_DP = 10
        private const val FIXED_PADDING_V_DP = 4
        private const val FIXED_TOP_RIGHT_RADIUS_DP = 6f
        private const val FIXED_EDGE_MARGIN_DP = 0
        private const val FIXED_BOTTOM_GAP_DP = 0
        private const val LIMIT_NOTICE_DURATION_MS = 1600L
        private const val DEFERRED_PREEDIT_TIMEOUT_MS = 45L

        @JvmStatic
        fun canShowFloatingWindow(context: Context): Boolean =
            Build.VERSION.SDK_INT < Build.VERSION_CODES.M || Settings.canDrawOverlays(context)

        /** 純邏輯計算 preedit 顯示字串與高亮區間，便於單元測試與視圖分離。 */
        @JvmStatic
        fun resolveDisplayState(
            rawText: String?,
            rawStart: Int,
            rawEnd: Int,
            materializeFromCandidate: Boolean,
            topCandidateComment: String?,
        ): TouchPreeditDisplayState {
            val raw = rawText.orEmpty()
            if (raw.isEmpty()) return TouchPreeditDisplayState.EMPTY
            val rStart = rawStart.coerceIn(0, raw.length)
            var rEnd = rawEnd.coerceIn(rStart, raw.length)
            var display = raw
            if (materializeFromCandidate && !topCandidateComment.isNullOrBlank()) {
                val comment = topCandidateComment.trim()
                if (!comment.startsWith("~")) {
                    val prefix = raw.substring(0, rStart)
                    val active = raw.substring(rStart, rEnd)
                    val tail = raw.substring(rEnd)
                    val materialized = PreeditPresentation.materializeSegmentedPreedit(active, comment)
                    display = prefix + materialized + tail
                    rEnd = rStart + materialized.length
                }
            }
            return TouchPreeditDisplayState(
                text = display,
                highlightStart = rStart.coerceIn(0, display.length),
                highlightEnd = rEnd.coerceIn(rStart.coerceIn(0, display.length), display.length),
            )
        }
    }
}
