/*
 * Copyright (C) 2015-present, osfans
 * waxaca@163.com https://github.com/osfans
 *
 * This program is free software: you can redistribute it and/or modify
 * it under the terms of the GNU General Public License as published by
 * the Free Software Foundation, either version 3 of the License, or
 * (at your option) any later version.
 *
 * This program is distributed in the hope that it will be useful,
 * but WITHOUT ANY WARRANTY; without even the implied warranty of
 * MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.  See the
 * GNU General Public License for more details.
 *
 * You should have received a copy of the GNU General Public License
 * along with this program.  If not, see <http://www.gnu.org/licenses/>.
 */

package com.hazukieq.hkrime.ime.text

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Typeface
import android.text.SpannableStringBuilder
import android.text.Spanned
import android.text.TextUtils
import android.text.style.BackgroundColorSpan
import android.text.style.ForegroundColorSpan
import android.text.style.UnderlineSpan
import android.util.AttributeSet
import android.util.TypedValue
import android.view.Gravity
import android.view.MotionEvent
import android.view.ViewConfiguration
import androidx.appcompat.widget.AppCompatTextView
import androidx.core.graphics.ColorUtils
import kotlin.math.abs
import kotlin.math.ceil

/**
 * 純 preedit 文本繪製視圖：只負責單行編碼顯示與高亮配色，
 * 不再讀取主題尺寸參數、不查詢引擎狀態、不管理 PopupWindow。
 * 寬度上限與橫向觸摸滾動由外層 [PreeditScrollView] 與 [TouchPreeditPopupWindow] 集中控制。
 */
class Composition @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
) : AppCompatTextView(context, attrs) {

    private var textColor: Int = 0
    private var hilitedTextColor: Int = 0
    private var hilitedBackColor: Int = 0
    private var backColor: Int = 0
    private var lastRenderedState: TouchPreeditDisplayState? = null
    private var lastRenderedText: CharSequence = ""
    private var lastHighlightStart: Int = 0
    private val touchSlopPx: Int = ViewConfiguration.get(context).scaledTouchSlop
    private var downX: Float = 0f
    private var downY: Float = 0f
    private var movedBeyondSlop: Boolean = false

    /** 點擊未鎖定編碼段中的第 N（>= 1）個音節時回調，用於觸發前綴鎖定局部糾錯。 */
    var onSyllableTapListener: ((syllableIndex: Int) -> Unit)? = null

    init {
        isSingleLine = true
        includeFontPadding = false
        gravity = Gravity.CENTER_VERTICAL
        setHorizontallyScrolling(true)
        ellipsize = null
        minWidth = 0
        maxWidth = Int.MAX_VALUE
        minHeight = 0
        maxHeight = Int.MAX_VALUE
    }

    /** 由 [TouchPreeditPopupWindow] 注入系統固定的字號、字距與內邊距，並鎖定固定最小高度防止中英混排高度跳動。 */
    fun applyFixedMetrics(textSizePx: Int, letterSpacing: Float, paddingH: Int, paddingV: Int) {
        setTextSize(TypedValue.COMPLEX_UNIT_PX, textSizePx.toFloat())
        this.letterSpacing = letterSpacing
        setPadding(paddingH, paddingV, paddingH, paddingV)
        val fm = paint.fontMetricsInt
        val lineH = (fm.descent - fm.ascent).coerceAtLeast(ceil(textSizePx * 1.35f).toInt())
        minHeight = lineH + paddingV * 2
    }

    /** 由 [TouchPreeditPopupWindow] 注入主題配色與字體。 */
    fun applyThemeStyle(
        textColor: Int,
        hilitedTextColor: Int,
        hilitedBackColor: Int,
        backColor: Int,
        typeface: Typeface?,
    ) {
        this.textColor = textColor
        this.hilitedTextColor = hilitedTextColor
        this.hilitedBackColor = hilitedBackColor
        this.backColor = backColor
        lastRenderedState = null
        setTextColor(textColor)
        if (typeface != null) {
            setTypeface(typeface)
        }
    }

    /** 僅渲染已算好的 [TouchPreeditDisplayState]；等值狀態直接跳過重排，文本變更時滾至尾端。 */
    fun render(state: TouchPreeditDisplayState) {
        val text = state.text
        if (text.isEmpty()) {
            resetScrollState()
            setText("")
            return
        }
        if (state == lastRenderedState) return
        lastRenderedState = state
        val textChanged = !TextUtils.equals(lastRenderedText, text)
        if (textChanged) {
            lastRenderedText = text
        }
        val len = text.length
        val hiStart = state.highlightStart.coerceIn(0, len)
        val hiEnd = state.highlightEnd.coerceIn(hiStart, len)
        lastHighlightStart = hiStart

        val ss = SpannableStringBuilder(text)
        ss.setSpan(ForegroundColorSpan(textColor), 0, len, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
        if (backColor != 0) {
            ss.setSpan(BackgroundColorSpan(backColor), 0, len, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
        }
        if (hiEnd > hiStart) {
            ss.setSpan(
                ForegroundColorSpan(hilitedTextColor),
                hiStart,
                hiEnd,
                Spanned.SPAN_EXCLUSIVE_EXCLUSIVE,
            )
            if (hilitedBackColor != 0) {
                ss.setSpan(
                    BackgroundColorSpan(hilitedBackColor),
                    hiStart,
                    hiEnd,
                    Spanned.SPAN_EXCLUSIVE_EXCLUSIVE,
                )
            }
        }
        val ulStart = state.underlineStart.coerceIn(0, len)
        val ulEnd = state.underlineEnd.coerceIn(ulStart, len)
        if (ulEnd > ulStart) {
            ss.setSpan(UnderlineSpan(), ulStart, ulEnd, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
        }
        // 顯式分詞符 `'` 使用柔和半透明色，既清晰分隔音節又不搶主視覺。
        if (text.indexOf('\'') >= 0) {
            val baseColor = if (hiEnd > hiStart) hilitedTextColor else textColor
            val sepColor = ColorUtils.setAlphaComponent(baseColor, 140)
            for (i in 0 until len) {
                if (text[i] == '\'') {
                    ss.setSpan(ForegroundColorSpan(sepColor), i, i + 1, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                }
            }
        }
        setText(ss)
        val scroller = parent as? PreeditScrollView
        if (textChanged && scroller != null) {
            post { scroller.scrollToTail() }
        }
    }

    fun resetScrollState() {
        lastRenderedState = null
        lastRenderedText = ""
        (parent as? PreeditScrollView)?.resetScroll()
    }

    @SuppressLint("ClickableViewAccessibility")
    override fun onTouchEvent(event: MotionEvent): Boolean {
        val listener = onSyllableTapListener ?: return false
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                downX = event.x
                downY = event.y
                movedBeyondSlop = false
                return true
            }
            MotionEvent.ACTION_MOVE -> {
                if (abs(event.x - downX) > touchSlopPx || abs(event.y - downY) > touchSlopPx) {
                    movedBeyondSlop = true
                }
                return false
            }
            MotionEvent.ACTION_UP -> {
                if (!movedBeyondSlop) {
                    val tappedIdx = resolveTappedSyllableIndex(event.x)
                    if (tappedIdx >= 1) {
                        listener.invoke(tappedIdx)
                        return true
                    }
                }
                return false
            }
            else -> return false
        }
    }

    private fun resolveTappedSyllableIndex(touchX: Float): Int {
        val textLayout = layout ?: return -1
        val full = text?.toString() ?: return -1
        if (full.isEmpty() || lastHighlightStart >= full.length) return -1
        val contentX = (touchX - totalPaddingLeft + scrollX).coerceAtLeast(0f)
        val offset = textLayout.getOffsetForHorizontal(0, contentX)
        if (offset < lastHighlightStart) return -1
        var sylIdx = 0
        var inTok = false
        for (i in lastHighlightStart until offset.coerceAtMost(full.length)) {
            if (full[i] == ' ') {
                if (inTok) {
                    sylIdx++
                    inTok = false
                }
            } else {
                inTok = true
            }
        }
        return sylIdx
    }
}
