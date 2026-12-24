package com.hazukieq.hkrime.ime.keyboard

/**
 * 纯 Kotlin 退格/重复键长按连发策略（与 Android View 解耦，可直接 JVM 单测）。
 *
 * 契约：
 * 1. 起步延迟 280ms（独立于普通键长按符号弹窗的 400–500ms）；
 * 2. 分段加速：前 6 次 50ms → 第 7–14 次 30ms → 第 15 次起 20ms；
 * 3. 组字态边界刹车：若本次按住退格开始时处于组字态，编码被删空后立即停住，绝不越界误删已上屏正文；
 * 4. 防松手过冲：一旦进入过连删（repeatCount > 0），松手 ACTION_UP 不再补发一次删除。
 */
internal class BackspaceRepeatPolicy {
    var repeatCount: Int = 0
        private set
    var startedWhileComposing: Boolean = false
        private set
    var isBackspace: Boolean = false
        private set

    fun onPress(isBackspaceKey: Boolean, isComposingNow: Boolean) {
        repeatCount = 0
        isBackspace = isBackspaceKey
        startedWhileComposing = isBackspaceKey && isComposingNow
    }

    fun reset() {
        repeatCount = 0
        startedWhileComposing = false
        isBackspace = false
    }

    /** 本次定时回调前校验是否允许继续连发；若触发组字态边界刹车则返回 false。 */
    fun shouldContinueRepeat(isComposingNow: Boolean): Boolean {
        if (isBackspace && startedWhileComposing && !isComposingNow) {
            return false
        }
        return true
    }

    /** 记录一次连发并返回下一次连发的调度间隔（ms）。 */
    fun nextIntervalMs(): Long {
        repeatCount++
        return intervalForCount(repeatCount)
    }

    /** 松手 ACTION_UP 时是否应发送按键：仅从未触发过连发（短按）时返回 true，避免松手多删 1 次。 */
    fun shouldSendOnRelease(): Boolean = repeatCount == 0

    companion object {
        const val START_DELAY_MS: Long = 280L
        const val INTERVAL_STAGE1_MS: Long = 50L
        const val INTERVAL_STAGE2_MS: Long = 30L
        const val INTERVAL_STAGE3_MS: Long = 20L
        const val STAGE1_MAX_COUNT: Int = 6
        const val STAGE2_MAX_COUNT: Int = 14

        fun intervalForCount(count: Int): Long = when {
            count <= STAGE1_MAX_COUNT -> INTERVAL_STAGE1_MS
            count <= STAGE2_MAX_COUNT -> INTERVAL_STAGE2_MS
            else -> INTERVAL_STAGE3_MS
        }
    }
}
