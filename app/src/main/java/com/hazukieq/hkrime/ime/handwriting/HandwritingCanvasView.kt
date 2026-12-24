package com.hazukieq.hkrime.ime.handwriting

import android.animation.Animator
import android.animation.AnimatorListenerAdapter
import android.animation.ValueAnimator
import android.content.Context
import android.graphics.Canvas
import android.graphics.DashPathEffect
import android.graphics.Paint
import android.graphics.Path
import android.util.AttributeSet
import android.view.MotionEvent
import android.view.View

/**
 * 半屏手寫畫布（對齊 Gboard 手寫行為）：
 * - 支持單字、橫排多字連寫與疊字書寫；
 * - 抬筆識別完成後支持筆跡平滑淡出並清空畫布（候選條保留待選詞）；
 * - 淡出清空後若直接落筆寫下一字，透過 [onNewWritingSession] 通知控制器自動上屏上一字首候選。
 */
class HandwritingCanvasView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
) : View(context, attrs) {

    var onStrokeFinished: ((List<List<Pair<Float, Float>>>) -> Unit)? = null
    var onStrokeStarted: (() -> Unit)? = null
    /** 當畫布已清空（上一字已完成並淡出）而用戶重新落筆時觸發，用於自動上屏上一字首候選以支持疊字連寫。 */
    var onNewWritingSession: (() -> Unit)? = null

    private val density = resources.displayMetrics.density

    private val inkPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 4.2f * density
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
        color = 0xFF141519.toInt()
    }

    private val guidePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 1f * density
        color = 0x26000000
        pathEffect = DashPathEffect(floatArrayOf(6f * density, 6f * density), 0f)
    }

    private val hintPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = 0x55727680
        textSize = 13.5f * density
        textAlign = Paint.Align.CENTER
    }

    private val strokes = ArrayList<MutableList<Pair<Float, Float>>>()
    private val paths = ArrayList<Path>()
    /** 正在淡出的上一字殘影圖層（純視覺展示，與當前書寫筆跡徹底隔離，支持在上一字尚未完全消失時直接疊寫下一字）。 */
    private val fadingPaths = ArrayList<Path>()
    private var activeStroke: MutableList<Pair<Float, Float>>? = null
    private var activePath: Path? = null
    private var lastX = 0f
    private var lastY = 0f
    private var inkBaseColor: Int = 0xFF141519.toInt()
    private var fadingAlpha: Int = 0
    private var fadeAnimator: ValueAnimator? = null

    fun applyTheme(inkColor: Int, guideColor: Int, hintColor: Int) {
        inkBaseColor = inkColor
        inkPaint.color = inkColor
        inkPaint.alpha = 255
        guidePaint.color = guideColor
        hintPaint.color = hintColor
        invalidate()
    }

    fun hasStrokes(): Boolean = strokes.isNotEmpty() || activeStroke != null

    fun snapshotStrokes(): List<List<Pair<Float, Float>>> =
        strokes.map { it.toList() }

    /**
     * 將當前已完成識別的筆跡移入淡出殘影圖層並立即釋放書寫緩衝：
     * 用戶即使在上一字筆跡尚未完全消失時直接原位落筆（搜狗式疊字連寫），
     * 新舊筆跡也絕不會混在一起，上一字殘影平滑淡出同時新字以滿不透明度繪製。
     */
    fun fadeOutAndClear(durationMs: Long = 260L) {
        if (strokes.isEmpty() || activeStroke != null) return
        fadeAnimator?.cancel()
        fadingPaths.clear()
        fadingPaths.addAll(paths)
        strokes.clear()
        paths.clear()
        fadingAlpha = 255
        val anim = ValueAnimator.ofInt(255, 0).apply {
            duration = durationMs
            addUpdateListener { va ->
                fadingAlpha = va.animatedValue as Int
                invalidate()
            }
            addListener(object : AnimatorListenerAdapter() {
                override fun onAnimationEnd(animation: Animator) {
                    fadeAnimator = null
                    fadingPaths.clear()
                    fadingAlpha = 0
                    invalidate()
                }
            })
        }
        fadeAnimator = anim
        anim.start()
    }

    fun clear() {
        fadeAnimator?.cancel()
        fadeAnimator = null
        fadingPaths.clear()
        fadingAlpha = 0
        strokes.clear()
        paths.clear()
        activeStroke = null
        activePath = null
        invalidate()
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val w = width.toFloat()
        val h = height.toFloat()
        if (w <= 0f || h <= 0f) return

        canvas.drawLine(12f * density, h * 0.25f, w - 12f * density, h * 0.25f, guidePaint)
        canvas.drawLine(12f * density, h * 0.50f, w - 12f * density, h * 0.50f, guidePaint)
        canvas.drawLine(12f * density, h * 0.75f, w - 12f * density, h * 0.75f, guidePaint)

        if (paths.isEmpty() && activePath == null && fadingPaths.isEmpty()) {
            val fm = hintPaint.fontMetrics
            val cy = h * 0.5f - (fm.ascent + fm.descent) * 0.5f
            canvas.drawText("手写区 · 支持单字、叠写与连写", w * 0.5f, cy, hintPaint)
            return
        }

        if (fadingPaths.isNotEmpty() && fadingAlpha > 0) {
            inkPaint.color = inkBaseColor
            inkPaint.alpha = fadingAlpha
            for (p in fadingPaths) {
                canvas.drawPath(p, inkPaint)
            }
        }

        if (paths.isNotEmpty() || activePath != null) {
            inkPaint.color = inkBaseColor
            inkPaint.alpha = 255
            for (p in paths) {
                canvas.drawPath(p, inkPaint)
            }
            activePath?.let { canvas.drawPath(it, inkPaint) }
        }
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        val x = event.x
        val y = event.y
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                parent?.requestDisallowInterceptTouchEvent(true)
                if (strokes.isEmpty()) {
                    onNewWritingSession?.invoke()
                }
                onStrokeStarted?.invoke()
                val stroke = ArrayList<Pair<Float, Float>>(32)
                stroke.add(x to y)
                val path = Path().apply { moveTo(x, y) }
                activeStroke = stroke
                activePath = path
                lastX = x
                lastY = y
                invalidate()
                return true
            }
            MotionEvent.ACTION_MOVE -> {
                val stroke = activeStroke ?: return true
                val path = activePath ?: return true
                for (i in 0 until event.historySize) {
                    val hx = event.getHistoricalX(i)
                    val hy = event.getHistoricalY(i)
                    appendPoint(stroke, path, hx, hy)
                }
                appendPoint(stroke, path, x, y)
                invalidate()
                return true
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                val stroke = activeStroke
                val path = activePath
                activeStroke = null
                activePath = null
                if (stroke != null && path != null) {
                    appendPoint(stroke, path, x, y)
                    if (stroke.size == 1) {
                        stroke.add((x + 1f) to (y + 1f))
                        path.lineTo(x + 1f, y + 1f)
                    }
                    strokes.add(stroke)
                    paths.add(path)
                    invalidate()
                    onStrokeFinished?.invoke(snapshotStrokes())
                }
                return true
            }
        }
        return super.onTouchEvent(event)
    }

    private fun appendPoint(
        stroke: MutableList<Pair<Float, Float>>,
        path: Path,
        x: Float,
        y: Float,
    ) {
        val dx = x - lastX
        val dy = y - lastY
        if (dx * dx + dy * dy < 4f) return
        val mx = (lastX + x) * 0.5f
        val my = (lastY + y) * 0.5f
        path.quadTo(lastX, lastY, mx, my)
        stroke.add(x to y)
        lastX = x
        lastY = y
    }
}
