package com.hazukieq.hkrime

import android.os.SystemClock
import android.view.MotionEvent
import android.view.View

internal class MultiPointerDispatcher(private val view: View) {
    private val active = LinkedHashMap<Int, Pair<Float, Float>>()
    private var downTime = 0L
    private var clock = SystemClock.uptimeMillis()

    private fun send(actionMasked: Int, actionIndex: Int) {
        val count = active.size
        val props = Array(count) { i ->
            MotionEvent.PointerProperties().apply {
                id = active.keys.elementAt(i)
                toolType = MotionEvent.TOOL_TYPE_FINGER
            }
        }
        val coords = Array(count) { i ->
            val (x, y) = active.values.elementAt(i)
            MotionEvent.PointerCoords().apply {
                this.x = x
                this.y = y
                pressure = 1f
                size = 1f
            }
        }
        val action = if (count == 1 && (actionMasked == MotionEvent.ACTION_DOWN || actionMasked == MotionEvent.ACTION_UP)) {
            actionMasked
        } else {
            actionMasked or (actionIndex shl MotionEvent.ACTION_POINTER_INDEX_SHIFT)
        }
        val ev = MotionEvent.obtain(
            downTime, clock, action, count, props, coords,
            0, 0, 1f, 1f, 0, 0, 0, 0,
        )
        try {
            view.dispatchTouchEvent(ev)
        } finally {
            ev.recycle()
        }
        clock += 12L
    }

    val activePointerCount: Int get() = active.size

    fun advanceClock(deltaMs: Long) {
        if (deltaMs > 0L) clock += deltaMs
    }

    fun tap(x: Float, y: Float, pointerId: Int = 0, holdMs: Long = 12L) {
        down(pointerId, x, y)
        if (holdMs > 12L) advanceClock(holdMs - 12L)
        up(pointerId)
    }

    fun cancel() {
        if (active.isEmpty()) return
        send(MotionEvent.ACTION_CANCEL, 0)
        active.clear()
    }

    fun down(id: Int, x: Float, y: Float) {
        if (active.isEmpty()) downTime = clock
        active[id] = x to y
        val idx = active.keys.indexOf(id)
        send(if (active.size == 1) MotionEvent.ACTION_DOWN else MotionEvent.ACTION_POINTER_DOWN, idx)
    }

    fun move(id: Int, x: Float, y: Float) {
        if (id !in active) return
        active[id] = x to y
        val idx = active.keys.indexOf(id)
        send(MotionEvent.ACTION_MOVE, idx)
    }

    fun up(id: Int) {
        val idx = active.keys.indexOf(id)
        if (idx < 0) return
        send(if (active.size == 1) MotionEvent.ACTION_UP else MotionEvent.ACTION_POINTER_UP, idx)
        active.remove(id)
    }
}

