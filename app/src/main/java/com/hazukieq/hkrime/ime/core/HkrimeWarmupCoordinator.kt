package com.hazukieq.hkrime.ime.core

import android.content.Context
import android.os.Handler
import android.os.Looper
import android.os.MessageQueue
import android.view.View
import com.hazukieq.hkrime.core.Hkrime
import com.hazukieq.hkrime.core.HkrimeEngineExecutor
import com.hazukieq.hkrime.core.multikey.PhonologySpec
import com.hazukieq.hkrime.core.twelvekey.TwelveKeyPreedit
import timber.log.Timber

/**
 * UI 先行（First-Frame-First）引擎預熱與佈局對齊協調器：
 * - 等鍵盤首幀繪製提交到 Choreographer 後，再於主線程首個 Idle 觸發 Hkrime / NeuralLM / TwelveKeyPreedit 預熱；
 * - 統一檢測真實方案與快取佈局是否失配（消除 `onStartInputView` 與 `onAsyncEngineReady` 的重複邏輯）。
 */
internal class HkrimeWarmupCoordinator(
    private val mainUiHandler: Handler,
) {
    private var postFirstFrameWarmupScheduled: Boolean = false
    private var pendingWarmupIdleHandler: MessageQueue.IdleHandler? = null
    private var pendingAsciiModeAfterWarmup: Boolean? = null

    fun setPendingAsciiModeAfterWarmup(asciiMode: Boolean) {
        pendingAsciiModeAfterWarmup = asciiMode
    }

    fun schedulePostFirstFrameWarmup(appContext: Context, anchor: View?, onReady: () -> Unit) {
        if (postFirstFrameWarmupScheduled) return
        postFirstFrameWarmupScheduled = true
        val startWarmup = Runnable {
            HkrimeEngineExecutor.post {
                Hkrime.get(appContext, false)
                mainUiHandler.post(onReady)
            }
            // 單一事實源：音節欄、單字兜底與候選均已收歸 hkrime-core，
            // 冷啟動不再於前端加載 TwelveKeyPreedit 影子詞典與緩存。
        }
        if (anchor != null) {
            anchor.post {
                val handler = MessageQueue.IdleHandler {
                    pendingWarmupIdleHandler = null
                    startWarmup.run()
                    false
                }
                pendingWarmupIdleHandler = handler
                Looper.myQueue().addIdleHandler(handler)
            }
        } else {
            startWarmup.run()
        }
    }

    fun hasSchemaLayoutMismatch(service: HkrimeService, liveSchema: String?): Boolean {
        if (liveSchema.isNullOrEmpty() || liveSchema == ".default") return false
        if (liveSchema != service.imeConfig.schemaId) return true
        val switcher = service.keyboardSwitcher ?: return false
        val resolvedDefault = service.imeConfig.resolvedDefaultLayoutId
        if (switcher.keyboardNames.isNotEmpty() && switcher.keyboardNames[0] != resolvedDefault) {
            return true
        }
        if (switcher.currentId == 0 && switcher.keyboardNames.isNotEmpty() &&
            switcher.getCurrentKeyboardName() != resolvedDefault
        ) {
            return true
        }
        val renderedKb = service.currentRenderedKeyboard()
        return renderedKb != null && renderedKb !== switcher.currentKeyboard
    }

    fun onAsyncEngineReady(
        service: HkrimeService,
        onHardwareReady: () -> Unit,
        onUpdateEngineOption: () -> Unit,
    ) {
        if (!Hkrime.isInitialized()) return
        if (!Hkrime.isEmpty()) {
            PhonologySpec.updateActive(PhonologySpec.fromJson(Hkrime.getPhonologySpecJson()))
        }
        if (service.isHardwareKeyboardModeActive) {
            onHardwareReady()
            return
        }
        val liveSchema = Hkrime.getSchemaId()
        if (Hkrime.consumeKeyboardRebindPending() || hasSchemaLayoutMismatch(service, liveSchema)) {
            Timber.i(
                "onAsyncEngineReady: rebind keyboard for schema=%s (configSchema=%s)",
                liveSchema,
                service.imeConfig.schemaId,
            )
            service.initKeyboard()
        } else {
            service.syncHandwritingLayoutState()
        }
        onUpdateEngineOption()
        val pendingAscii = pendingAsciiModeAfterWarmup
        if (pendingAscii != null) {
            pendingAsciiModeAfterWarmup = null
            Hkrime.setOption("ascii_mode", pendingAscii)
        }
    }

    fun destroy() {
        pendingWarmupIdleHandler?.let {
            Looper.myQueue().removeIdleHandler(it)
            pendingWarmupIdleHandler = null
        }
    }
}
