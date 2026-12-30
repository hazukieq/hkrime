package com.hazukieq.hkrime.core.multikey

import com.hazukieq.hkrime.core.Hkrime
import com.hazukieq.hkrime.core.panel.PanelTuning
import timber.log.Timber

/**
 * 候選熱路徑只讀微基準，測引擎當前組合枚舉；輸出固定格式供性能門禁判定。
 */
object PerfGate {

    private const val ENGINE_ROUNDS = 5

    @Volatile
    private var running = false

    /** 觸發一次門禁；後台線程執行，立即返回。 */
    fun run() {
        if (running) {
            Timber.i("perfgate: busy, skipped")
            return
        }
        running = true
        Thread({
            val started = System.nanoTime()
            try {
                measureEngine()
                Timber.i("perfgate: done total=%.1fms", msSince(started))
                runCatching { com.hazukieq.hkrime.util.LogFileTree.flushNow() }
            } catch (t: Throwable) {
                Timber.w(t, "perfgate: failed")
            } finally {
                running = false
            }
        }, "perfgate").apply { isDaemon = true }.start()
    }

    private fun measureEngine() {
        val t0 = System.nanoTime()
        var lastCount = 0
        repeat(ENGINE_ROUNDS) {
            lastCount = synchronized(MultiKeyController.ENGINE_LOCK) {
                runCatching { Hkrime.candidatesSnapshot(PanelTuning.MAX_CANDIDATES) }
                    .getOrNull()?.size ?: 0
            }
        }
        val avg = msSince(t0) / ENGINE_ROUNDS
        Timber.i("perfgate: op=engine avg=%.2fms n=%d count=%d", avg, ENGINE_ROUNDS, lastCount)
    }

    private fun msSince(t0: Long): Double = (System.nanoTime() - t0) / 1_000_000.0
}
