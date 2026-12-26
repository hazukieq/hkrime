package com.hazukieq.hkrime.deploy

import android.content.ComponentCallbacks2
import com.hazukieq.hkrime.core.Hkrime
import com.hazukieq.hkrime.core.HkrimeEngineExecutor
import com.hazukieq.hkrime.core.nativeengine.HkCoreEngineAdapter
import java.util.concurrent.Executors
import java.util.concurrent.ScheduledFuture
import java.util.concurrent.TimeUnit
import timber.log.Timber

/**
 * Coordinates REC-0002 idle schema eviction on Android without running eviction on the main thread
 * or spawning a polling loop. Schedules at most ONE delayed task when `nextTrimDelayMs > 0`.
 */
object IdleEvictionScheduler {
    private val lock = Any()
    private val timer = Executors.newSingleThreadScheduledExecutor { r ->
        Thread(r, "hkrime-idle-evict").apply { isDaemon = true }
    }
    private var pendingTask: ScheduledFuture<*>? = null

    fun onSchemaSwitched() {
        scheduleImmediateTrim(forceAll = false, reason = "schema_switch")
    }

    fun onKeyboardHidden() {
        scheduleImmediateTrim(forceAll = false, reason = "keyboard_hidden")
    }

    fun onTrimMemory(level: Int) {
        if (level < ComponentCallbacks2.TRIM_MEMORY_RUNNING_LOW) return
        val forceAll = level >= ComponentCallbacks2.TRIM_MEMORY_RUNNING_CRITICAL ||
            level >= ComponentCallbacks2.TRIM_MEMORY_MODERATE ||
            level == ComponentCallbacks2.TRIM_MEMORY_UI_HIDDEN
        scheduleImmediateTrim(forceAll = forceAll, reason = "trim_memory_$level")
    }

    fun cancel() {
        synchronized(lock) {
            pendingTask?.cancel(false)
            pendingTask = null
        }
    }

    private fun scheduleImmediateTrim(forceAll: Boolean, reason: String) {
        if (!DeployFeatureFlags.idleSchemaEvictionEnabled) {
            cancel()
            return
        }
        HkrimeEngineExecutor.post { runTrim(forceAll, reason) }
    }

    private fun scheduleDelayed(delayMs: Long) {
        synchronized(lock) {
            pendingTask?.cancel(false)
            pendingTask = null
            if (delayMs <= 0L || !DeployFeatureFlags.idleSchemaEvictionEnabled) return
            pendingTask = timer.schedule(
                { HkrimeEngineExecutor.post { runTrim(forceAll = false, reason = "ttl_expired") } },
                delayMs,
                TimeUnit.MILLISECONDS,
            )
        }
    }

    private fun runTrim(forceAll: Boolean, reason: String) {
        if (!DeployFeatureFlags.idleSchemaEvictionEnabled) {
            cancel()
            return
        }
        if (AndroidDeployCoordinator.isBusy()) {
            // Retry shortly after flush/sync/deploy finishes.
            scheduleDelayed(500L)
            return
        }
        val res = synchronized(Hkrime.ENGINE_LOCK) {
            if (!Hkrime.isEngineReady()) return
            if (HkCoreEngineAdapter.isComposing()) {
                return@synchronized null
            }
            HkCoreEngineAdapter.setIdleEviction(true, 1, 60_000L)
            HkCoreEngineAdapter.trimIdle(forceAll)
        }
        if (res == null) {
            if (!forceAll) scheduleDelayed(1_000L)
            return
        }
        if (res.releasedCacheRefs > 0L || forceAll) {
            Timber.i(
                "IdleEviction(%s, force=%b): released=%d unmappedDicts=%d unloadedModels=%d active=%d idle=%d nextMs=%d",
                reason, forceAll,
                res.releasedCacheRefs, res.unmappedDicts, res.unloadedModels,
                res.stillReferenced, res.remainingIdle, res.nextTrimDelayMs,
            )
        }
        scheduleDelayed(res.nextTrimDelayMs)
    }
}
