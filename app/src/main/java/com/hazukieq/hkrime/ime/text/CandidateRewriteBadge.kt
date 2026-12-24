package com.hazukieq.hkrime.ime.text

import android.graphics.Canvas
import android.graphics.DashPathEffect
import android.graphics.Paint
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.drawable.GradientDrawable
import android.view.View
import androidx.core.graphics.ColorUtils
import com.hazukieq.hkrime.data.AppPrefs
import com.hazukieq.hkrime.data.Config

/**
 * 候選轉換提示（表情/顏文字聯想、手寫固定拼接）UI 標記的唯一收口裝飾器。
 *
 * 職責：
 * - 統一讀取用戶開關與樣式偏好，支持「圓點 / 虛線框 / 圓點+虛線框 / 柔光底紋」四種樣式；
 * - 配色自動取當前主題的 accent（`hilited_candidate_text_color`），與任意深淺主題自然相襯；
 * - 繁簡轉換不再觸發本提示；所有繪製畫筆在主線程複用，熱路徑零分配。
 */
object CandidateRewriteBadge {
    enum class Style(val key: String) {
        DOT("dot"),
        DASHED("dashed"),
        DOT_DASHED("dot_dashed"),
        TINT("tint"),
        ;

        companion object {
            @JvmStatic
            fun fromKey(key: String?): Style = when (key) {
                "dashed" -> DASHED
                "dot_dashed" -> DOT_DASHED
                "tint" -> TINT
                else -> DOT
            }
        }
    }

    private const val FALLBACK_LIGHT_ACCENT = 0xFFD97706.toInt()
    private const val FALLBACK_DARK_ACCENT = 0xFFFBBF24.toInt()
    private const val DOT_ALPHA = 235

    /** 測試/代碼級總開關；默認 true，實際顯示還受用戶偏好 `looks__rewrite_badge_enabled` 控制。 */
    @JvmField
    @Volatile
    var enabled: Boolean = true

    /** 僅在主線程 onDraw 複用的畫筆與矩形，避免繪製熱路徑分配對象。 */
    private val dotPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
    }
    private val linePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
    }
    private val tintPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
    }
    private val tmpRectF = RectF()
    private var cachedDashDp: Float = -1f
    private var cachedDashEffect: DashPathEffect? = null

    @JvmStatic
    fun isEnabled(): Boolean {
        if (!enabled) return false
        return runCatching { AppPrefs.defaultInstance().looks.rewriteBadgeEnabled }.getOrDefault(true)
    }

    @JvmStatic
    fun currentStyle(): Style {
        val raw = runCatching { AppPrefs.defaultInstance().looks.rewriteBadgeStyle }.getOrDefault("dot")
        return Style.fromKey(raw)
    }

    @JvmStatic
    fun isCommentEnabled(): Boolean =
        runCatching { AppPrefs.defaultInstance().looks.showCandidateComment }.getOrDefault(true)

    /** 從當前主題配置解析與主題相襯的強調色。 */
    @JvmStatic
    fun resolveThemeAccent(cfg: Config?, isDark: Boolean): Int {
        val accent = cfg?.getColor("hilited_candidate_text_color")
            ?: cfg?.getColor("hilited_text_color")
        if (accent != null && android.graphics.Color.alpha(accent) > 0) {
            return ColorUtils.setAlphaComponent(accent, 255)
        }
        return if (isDark) FALLBACK_DARK_ACCENT else FALLBACK_LIGHT_ACCENT
    }

    @JvmStatic
    fun accentColorForDark(isDark: Boolean, themeAccent: Int = 0): Int =
        if (themeAccent != 0) ColorUtils.setAlphaComponent(themeAccent, 255)
        else if (isDark) FALLBACK_DARK_ACCENT else FALLBACK_LIGHT_ACCENT

    @JvmStatic
    fun accentColorForInk(refInk: Int, themeAccent: Int = 0): Int =
        accentColorForDark(ColorUtils.calculateLuminance(refInk) > 0.5, themeAccent)

    @JvmStatic
    fun borderColorForDark(isDark: Boolean, themeAccent: Int = 0): Int {
        val base = accentColorForDark(isDark, themeAccent)
        val alpha = ((if (isDark) 0.78f else 0.72f) * 255f).toInt().coerceIn(0, 255)
        return ColorUtils.setAlphaComponent(base, alpha)
    }

    private fun dashEffectFor(dp: Float): DashPathEffect {
        if (cachedDashEffect == null || kotlin.math.abs(cachedDashDp - dp) > 0.05f) {
            cachedDashDp = dp
            cachedDashEffect = DashPathEffect(floatArrayOf(3.2f * dp, 2.2f * dp), 0f)
        }
        return cachedDashEffect!!
    }

    /** 固定候選條背景底紋（僅 `TINT` 樣式在繪製文字前調用）。 */
    @JvmStatic
    fun drawBarBackground(
        canvas: Canvas,
        geom: Rect,
        dp: Float,
        refInk: Int,
        themeAccent: Int = 0,
    ) {
        if (!isEnabled() || currentStyle() != Style.TINT) return
        val isDark = ColorUtils.calculateLuminance(refInk) > 0.5
        val accent = accentColorForDark(isDark, themeAccent)
        tintPaint.color = ColorUtils.setAlphaComponent(accent, if (isDark) 44 else 28)
        val insetH = 2.5f * dp
        val insetV = 4.5f * dp
        tmpRectF.set(
            geom.left + insetH,
            geom.top + insetV,
            geom.right - insetH,
            geom.bottom - insetV,
        )
        canvas.drawRoundRect(tmpRectF, 7f * dp, 7f * dp, tintPaint)
    }

    /** 固定候選條前景標記（圓點 / 底部虛線 / 圓點+虛線）。 */
    @JvmStatic
    fun drawBarDot(
        canvas: Canvas,
        geom: Rect,
        wordTopY: Float,
        candidatePadding: Int,
        dp: Float,
        refInk: Int,
        themeAccent: Int = 0,
    ) {
        if (!isEnabled()) return
        val style = currentStyle()
        if (style == Style.TINT) return
        val isDark = ColorUtils.calculateLuminance(refInk) > 0.5
        val accent = accentColorForDark(isDark, themeAccent)

        if (style == Style.DOT || style == Style.DOT_DASHED) {
            dotPaint.color = ColorUtils.setAlphaComponent(accent, DOT_ALPHA)
            val dotR = 2.3f * dp
            val dotX = geom.right - maxOf(5.5f * dp, candidatePadding * 0.6f)
            val dotY = maxOf(geom.top + 5.5f * dp, wordTopY + 2.0f * dp)
            canvas.drawCircle(dotX, dotY, dotR, dotPaint)
        }
        if (style == Style.DASHED || style == Style.DOT_DASHED) {
            linePaint.color = ColorUtils.setAlphaComponent(accent, if (isDark) 200 else 185)
            linePaint.strokeWidth = 1.4f * dp
            linePaint.pathEffect = dashEffectFor(dp)
            val inset = maxOf(6f * dp, candidatePadding * 0.7f)
            val y = geom.bottom - 5.0f * dp
            if (geom.right - inset > geom.left + inset + 4f * dp) {
                canvas.drawLine(geom.left + inset, y, geom.right - inset, y, linePaint)
            }
        }
    }

    /** 物理鍵盤懸浮候選條標記（支持全部四種樣式）。 */
    @JvmStatic
    fun drawOverlayDot(
        canvas: Canvas,
        slotRight: Float,
        slotTop: Float,
        textRightX: Float,
        textTopY: Float,
        dp: Float,
        refInk: Int,
        themeAccent: Int = 0,
    ) {
        if (!isEnabled()) return
        val style = currentStyle()
        val isDark = ColorUtils.calculateLuminance(refInk) > 0.5
        val accent = accentColorForDark(isDark, themeAccent)
        when (style) {
            Style.DOT, Style.DOT_DASHED -> {
                dotPaint.color = ColorUtils.setAlphaComponent(accent, DOT_ALPHA)
                val dotX = (textRightX + 3f * dp).coerceAtMost(slotRight - 4f * dp)
                val dotY = (textTopY + 2f * dp).coerceAtLeast(slotTop + 4f * dp)
                canvas.drawCircle(dotX, dotY, 2f * dp, dotPaint)
            }
            Style.DASHED, Style.TINT -> {
                dotPaint.color = ColorUtils.setAlphaComponent(accent, if (style == Style.TINT) 165 else 210)
                val barW = 6f * dp
                val barH = 2f * dp
                val cx = (textRightX + 2f * dp).coerceAtMost(slotRight - barW * 0.5f - 2f * dp)
                val cy = (textTopY + 2f * dp).coerceAtLeast(slotTop + 4f * dp)
                tmpRectF.set(cx - barW * 0.5f, cy - barH * 0.5f, cx + barW * 0.5f, cy + barH * 0.5f)
                canvas.drawRoundRect(tmpRectF, dp, dp, dotPaint)
            }
        }
    }

    /** 展開候選面板磁貼：按當前樣式渲染圓點 / 虛線框 / 圓點+虛線框 / 柔光底紋。 */
    @JvmStatic
    fun applyPanelTile(
        shape: GradientDrawable,
        dotShape: GradientDrawable,
        dotView: View,
        isModified: Boolean,
        isDark: Boolean,
        borderWidth: Int,
        defaultBorderColor: Int,
        dashWidth: Float,
        dashGap: Float,
        baseTileColor: Int = 0,
        themeAccent: Int = 0,
    ) {
        if (!isEnabled() || !isModified) {
            if (baseTileColor != 0) shape.setColor(baseTileColor)
            shape.setStroke(borderWidth, defaultBorderColor)
            dotView.visibility = View.GONE
            return
        }
        val accent = accentColorForDark(isDark, themeAccent)
        val borderAccent = borderColorForDark(isDark, themeAccent)
        when (currentStyle()) {
            Style.DOT -> {
                if (baseTileColor != 0) shape.setColor(baseTileColor)
                shape.setStroke(borderWidth, defaultBorderColor)
                dotShape.setColor(accent)
                dotView.visibility = View.VISIBLE
            }
            Style.DASHED -> {
                if (baseTileColor != 0) shape.setColor(baseTileColor)
                shape.setStroke(borderWidth, borderAccent, dashWidth, dashGap)
                dotView.visibility = View.GONE
            }
            Style.DOT_DASHED -> {
                if (baseTileColor != 0) shape.setColor(baseTileColor)
                shape.setStroke(borderWidth, borderAccent, dashWidth, dashGap)
                dotShape.setColor(accent)
                dotView.visibility = View.VISIBLE
            }
            Style.TINT -> {
                if (baseTileColor != 0) {
                    val ratio = if (isDark) 0.16f else 0.10f
                    shape.setColor(ColorUtils.blendARGB(baseTileColor, accent, ratio))
                }
                val softBorder = ColorUtils.setAlphaComponent(accent, if (isDark) 115 else 88)
                shape.setStroke(borderWidth, softBorder)
                dotView.visibility = View.GONE
            }
        }
    }

    /** 物理鍵盤幫助菜單圖例條目；未啟用時返回 null 自動隱藏。 */
    @JvmStatic
    fun legendEntryOrNull(): Pair<String, String>? {
        if (!isEnabled()) return null
        val label = when (currentStyle()) {
            Style.DOT -> "圆点标记"
            Style.DASHED -> "虚线标记"
            Style.DOT_DASHED -> "圆点虚线"
            Style.TINT -> "底纹高亮"
        }
        return "候选转换提示＝表情/颜文字/固定拼接" to label
    }
}
