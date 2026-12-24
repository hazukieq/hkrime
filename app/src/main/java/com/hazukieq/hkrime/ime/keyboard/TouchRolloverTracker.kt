package com.hazukieq.hkrime.ime.keyboard

import android.view.MotionEvent

/**
 * 纯 Kotlin 双指快速交替击键（Rollover）指针状态机（与 Android View 解耦，支持 JVM 行为单测）。
 *
 * 契约：
 * 1. 严格按「按下顺序」（Press-Order）触发按键：第二指按下（ACTION_POINTER_DOWN）瞬间立刻结算第一指，
 *    即使后按的手指先抬起也绝不乱序；
 * 2. 已被提前结算的旧指针，其后续 MOVE / POINTER_UP / UP 一律忽略，绝不重复触发或带偏新键坐标；
 * 3. 若第一指已中止（如长按/重复键），第二指按下不补发幽灵 UP，直接接管新指针。
 */
internal class TouchRolloverTracker {
    enum class StepAction { DOWN, MOVE, UP, CANCEL }

    data class Step(
        val action: StepAction,
        val x: Float,
        val y: Float,
        val eventTime: Long,
        val performClick: Boolean = false,
    )

    var activePointerId: Int = MotionEvent.INVALID_POINTER_ID
        private set

    fun reset() {
        activePointerId = MotionEvent.INVALID_POINTER_ID
    }

    fun onTouch(
        actionMasked: Int,
        actionPointerId: Int,
        actionX: Float,
        actionY: Float,
        eventTime: Long,
        hasActiveKey: Boolean,
        currentKeyAborted: Boolean,
        activePointerPos: () -> Pair<Float, Float>?,
    ): List<Step> = when (actionMasked) {
        MotionEvent.ACTION_DOWN -> {
            activePointerId = actionPointerId
            listOf(Step(StepAction.DOWN, actionX, actionY, eventTime))
        }

        MotionEvent.ACTION_POINTER_DOWN -> {
            val steps = ArrayList<Step>(2)
            if (activePointerId != MotionEvent.INVALID_POINTER_ID && hasActiveKey && !currentKeyAborted) {
                val pos = activePointerPos()
                if (pos != null) {
                    steps.add(Step(StepAction.UP, pos.first, pos.second, eventTime))
                }
            }
            activePointerId = actionPointerId
            steps.add(Step(StepAction.DOWN, actionX, actionY, eventTime))
            steps
        }

        MotionEvent.ACTION_MOVE -> {
            if (activePointerId == MotionEvent.INVALID_POINTER_ID) {
                emptyList()
            } else {
                val pos = activePointerPos()
                if (pos == null) emptyList() else listOf(Step(StepAction.MOVE, pos.first, pos.second, eventTime))
            }
        }

        MotionEvent.ACTION_POINTER_UP -> {
            if (actionPointerId != activePointerId) {
                emptyList()
            } else {
                activePointerId = MotionEvent.INVALID_POINTER_ID
                listOf(Step(StepAction.UP, actionX, actionY, eventTime))
            }
        }

        MotionEvent.ACTION_UP -> {
            val wasActive = (actionPointerId == activePointerId)
            activePointerId = MotionEvent.INVALID_POINTER_ID
            if (!wasActive) {
                emptyList()
            } else {
                listOf(Step(StepAction.UP, actionX, actionY, eventTime, performClick = true))
            }
        }

        MotionEvent.ACTION_CANCEL -> {
            activePointerId = MotionEvent.INVALID_POINTER_ID
            listOf(Step(StepAction.CANCEL, actionX, actionY, eventTime))
        }

        else -> emptyList()
    }
}
