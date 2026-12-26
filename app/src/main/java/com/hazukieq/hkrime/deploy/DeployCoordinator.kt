package com.hazukieq.hkrime.deploy

import android.content.Context
import android.os.Handler
import android.os.Looper
import com.hazukieq.hkrime.core.Hkrime
import com.hazukieq.hkrime.core.HkrimeEngineExecutor
import com.hazukieq.hkrime.core.HkrimeLifecycle
import com.hazukieq.hkrime.core.nativeengine.HkCoreEngineAdapter
import com.hazukieq.hkrime.core.nativeengine.HkCoreNative
import com.hazukieq.hkrime.data.AppPrefs
import com.hazukieq.hkrime.util.HkrimeUtils
import com.hazukieq.hkrime.util.SchemaSpecValidator
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong
import timber.log.Timber

/**
 * Pure-JVM testable gateway encapsulating native engine/session deployment and schema switching.
 */
internal interface NativeDeployGateway {
    fun engineLock(): Any
    fun hasActiveEngine(): Boolean
    fun isEngineReady(): Boolean
    fun engineGeneration(): Long
    fun currentSchemaId(): String?
    fun preferredSchemaId(): String?
    fun isComposing(): Boolean
    fun hasPendingCommit(): Boolean
    fun isSchemaWarm(schemaId: String): Boolean
    fun engineCreate(dataDir: String, userDir: String): Long
    fun engineOpenPrepared(enginePtr: Long, initialSchema: String?): Boolean
    fun engineListSchemaIds(enginePtr: Long): List<String>
    fun engineDestroy(enginePtr: Long)
    fun sessionDestroy(sessionPtr: Long)
    fun prepareSchemaReadOnly(dataDir: String, userDir: String, schemaId: String): Long
    fun preparedSchemaDestroy(prepPtr: Long)
    fun publishPreparedEngine(
        candEnginePtr: Long,
        prepPtr: Long,
        targetSchemaId: String,
        sharedDataDir: String,
        userDataDir: String,
        idleEvictionEnabled: Boolean,
    ): HkCoreEngineAdapter.PublishOutcome
    fun selectWarmSchema(schemaId: String): Boolean
    fun selectPreparedSchema(prepPtr: Long, schemaId: String): Boolean
    fun legacyCreateAndDeployDetached(dataDir: String, userDir: String, forceRebuild: Boolean): Long
    fun legacyAttachDeployedEngine(
        newEnginePtr: Long,
        dataDir: String,
        userDir: String,
        preferredSchema: String?,
    ): Boolean
    fun onPublishSuccess()
    fun onDeployStateChanged(deploying: Boolean, maintenancePending: Boolean)
    fun clearMainCallbacks()
    fun scheduleKeyboardRebind()
    fun showColdInitNotification(done: Boolean, ok: Boolean)
    fun validateSchema(schemaId: String): Boolean
}

/**
 * Coordinates cold-start fast open, isolated `:dict_builder` hot rebuilds,
 * read-only off-lock schema prewarming, transactional learning handoff, and
 * version-guarded async schema switching (A->B->C safe).
 */
internal class DeployCoordinator(
    private val native: NativeDeployGateway,
    private val builder: DictBuilderGateway,
    private val isolatedBuildEnabled: () -> Boolean = { DeployFeatureFlags.isolatedDictBuildEnabled },
    private val lazyActivationEnabled: () -> Boolean = { DeployFeatureFlags.lazySchemaActivationEnabled },
    private val idleEvictionEnabled: () -> Boolean = { DeployFeatureFlags.idleSchemaEvictionEnabled },
    private val sleepMs: (Long) -> Unit = { Thread.sleep(it) },
    private val maxColdRetries: Int = 2,
    private val idleWaitTimeoutMs: Long = 5_000L,
    private val onIdleScheduleRefresh: () -> Unit = {},
) {
    private val configVersion = AtomicLong(0L)
    private val requestIdGen = AtomicLong(0L)
    private val schemaSwitchVersion = AtomicLong(0L)
    private val syncInFlight = AtomicBoolean(false)
    private val flushInFlight = AtomicBoolean(false)
    private val deployInFlight = AtomicBoolean(false)
    private val coldRetryCount = AtomicInteger(0)

    fun isSyncInFlight(): Boolean = syncInFlight.get()
    fun isFlushInFlight(): Boolean = flushInFlight.get()
    fun isDeploying(): Boolean = deployInFlight.get()
    fun isBusy(): Boolean = deployInFlight.get() || syncInFlight.get() || flushInFlight.get()

    fun setFlushInFlight(active: Boolean) {
        flushInFlight.set(active)
    }

    fun <T> withSyncInFlight(block: () -> T): T {
        syncInFlight.set(true)
        try {
            return block()
        } finally {
            syncInFlight.set(false)
        }
    }

    fun bumpConfigVersion(): Long = configVersion.incrementAndGet()

    fun deploy(
        sharedDataDir: String,
        userDataDir: String,
        full: Boolean,
        coldStart: Boolean,
    ): Boolean {
        val myVersion = configVersion.incrementAndGet()
        val useIsolated = isolatedBuildEnabled()
        val useLazy = lazyActivationEnabled()
        val useIdle = idleEvictionEnabled()
        Timber.i(
            "DeployCoordinator.deploy(cold=%b, full=%b, ver=%d, isolated=%b, lazy=%b, idle=%b)",
            coldStart, full, myVersion, useIsolated, useLazy, useIdle,
        )
        deployInFlight.set(true)
        try {
            if (!useLazy) {
                return deployLegacyEager(sharedDataDir, userDataDir, full, coldStart)
            }
            return if (coldStart) {
                deployColdStart(sharedDataDir, userDataDir, full, myVersion, useIsolated, useIdle)
            } else {
                deployHot(sharedDataDir, userDataDir, full, myVersion, useIsolated, useIdle)
            }
        } finally {
            deployInFlight.set(false)
        }
    }

    private fun deployColdStart(
        sharedDataDir: String,
        userDataDir: String,
        forceRebuild: Boolean,
        myVersion: Long,
        useIsolated: Boolean,
        useIdle: Boolean,
    ): Boolean {
        synchronized(native.engineLock()) {
            if (native.isEngineReady()) return true
            native.onDeployStateChanged(deploying = true, maintenancePending = true)
        }
        val preferred = native.preferredSchemaId()

        // Fast hot-start path: try opening prepared catalog + prewarming ONLY the active schema.
        // Zero builds and zero :dict_builder binds when artifacts are already valid.
        if (!forceRebuild) {
            val fastOk = tryOpenAndPublishPrepared(
                sharedDataDir = sharedDataDir,
                userDataDir = userDataDir,
                preferredSchema = preferred,
                myVersion = myVersion,
                useIdle = useIdle,
                waitForIdle = false,
            )
            if (fastOk == OpenPublishStatus.PUBLISHED) {
                coldRetryCount.set(0)
                return true
            }
            if (fastOk == OpenPublishStatus.ABORTED_FLUSH || fastOk == OpenPublishStatus.SUPERSEDED) {
                synchronized(native.engineLock()) {
                    native.onDeployStateChanged(deploying = false, maintenancePending = false)
                }
                return false
            }
        }

        // Artifacts missing, stale, corrupt, or forceRebuild requested.
        if (!useIsolated) {
            // Only allowed when the user/flag explicitly disabled isolated build.
            return deployLegacyEager(sharedDataDir, userDataDir, forceRebuild, coldStart = true)
        }

        val attempt = coldRetryCount.getAndIncrement()
        if (attempt >= maxColdRetries) {
            Timber.e("DeployCoordinator: cold-start retry budget exhausted (%d/%d)", attempt, maxColdRetries)
            synchronized(native.engineLock()) {
                native.onDeployStateChanged(deploying = false, maintenancePending = false)
            }
            return false
        }

        val buildRes = builder.build(
            DictBuildRequest(
                requestId = requestIdGen.incrementAndGet(),
                sharedDataDir = sharedDataDir,
                userDataDir = userDataDir,
                configVersion = myVersion,
                forceRebuild = forceRebuild,
            ),
        )
        if (!buildRes.success) {
            Timber.e(
                "DeployCoordinator: isolated cold build failed code=%s msg=%s (no eager in-process fallback)",
                buildRes.errorCode,
                buildRes.errorMessage,
            )
            synchronized(native.engineLock()) {
                native.onDeployStateChanged(deploying = false, maintenancePending = false)
            }
            return false
        }
        if (myVersion != configVersion.get()) {
            synchronized(native.engineLock()) {
                native.onDeployStateChanged(deploying = false, maintenancePending = false)
            }
            return false
        }

        val status = tryOpenAndPublishPrepared(
            sharedDataDir = sharedDataDir,
            userDataDir = userDataDir,
            preferredSchema = preferred,
            myVersion = myVersion,
            useIdle = useIdle,
            waitForIdle = false,
        )
        val ok = status == OpenPublishStatus.PUBLISHED
        if (ok) {
            coldRetryCount.set(0)
        } else {
            synchronized(native.engineLock()) {
                native.onDeployStateChanged(deploying = false, maintenancePending = false)
            }
        }
        return ok
    }

    private fun deployHot(
        sharedDataDir: String,
        userDataDir: String,
        full: Boolean,
        myVersion: Long,
        useIsolated: Boolean,
        useIdle: Boolean,
    ): Boolean {
        if (!useIsolated) {
            return deployLegacyEager(sharedDataDir, userDataDir, full, coldStart = false)
        }

        // Old engine stays 100% live throughout isolated build and off-lock read-only prewarm.
        val buildRes = builder.build(
            DictBuildRequest(
                requestId = requestIdGen.incrementAndGet(),
                sharedDataDir = sharedDataDir,
                userDataDir = userDataDir,
                configVersion = myVersion,
                forceRebuild = full,
            ),
        )
        if (!buildRes.success) {
            Timber.e(
                "DeployCoordinator: isolated hot build failed code=%s msg=%s (keeping old engine live)",
                buildRes.errorCode,
                buildRes.errorMessage,
            )
            return false
        }
        if (myVersion != configVersion.get()) {
            Timber.i("DeployCoordinator: discarding superseded hot build ver=%d", myVersion)
            return false
        }

        val targetSchema = synchronized(native.engineLock()) {
            native.currentSchemaId()?.takeIf { it.isNotEmpty() && it != ".default" }
        } ?: native.preferredSchemaId()

        val status = tryOpenAndPublishPrepared(
            sharedDataDir = sharedDataDir,
            userDataDir = userDataDir,
            preferredSchema = targetSchema,
            myVersion = myVersion,
            useIdle = useIdle,
            waitForIdle = true,
        )
        return status == OpenPublishStatus.PUBLISHED
    }

    private enum class OpenPublishStatus {
        PUBLISHED,
        NEEDS_BUILD,
        ABORTED_FLUSH,
        SUPERSEDED,
        FAILED,
    }

    private fun tryOpenAndPublishPrepared(
        sharedDataDir: String,
        userDataDir: String,
        preferredSchema: String?,
        myVersion: Long,
        useIdle: Boolean,
        waitForIdle: Boolean,
    ): OpenPublishStatus {
        val candEng = native.engineCreate(sharedDataDir, userDataDir)
        if (candEng == 0L) return OpenPublishStatus.FAILED
        var ownedEng = candEng
        var prepPtr = 0L
        try {
            // Open catalog with initialSchema=null so ZERO userdb/neural_cache files are opened yet!
            if (!native.engineOpenPrepared(ownedEng, null)) {
                return OpenPublishStatus.NEEDS_BUILD
            }
            val catalogIds = native.engineListSchemaIds(ownedEng)
            if (catalogIds.isEmpty()) return OpenPublishStatus.NEEDS_BUILD

            var targetId = resolveTargetSchema(catalogIds, preferredSchema)
            prepPtr = native.prepareSchemaReadOnly(sharedDataDir, userDataDir, targetId)
            if (prepPtr == 0L) {
                return OpenPublishStatus.NEEDS_BUILD
            }

            if (waitForIdle && !waitUntilIdleBoundary(myVersion)) {
                return OpenPublishStatus.SUPERSEDED
            }

            // Retry once if the user switched schemas while we were prewarming/waiting.
            for (attempt in 0..1) {
                if (myVersion != configVersion.get()) {
                    return OpenPublishStatus.SUPERSEDED
                }
                var rePrewarmId: String? = null
                var outcome: HkCoreEngineAdapter.PublishOutcome? = null
                synchronized(native.engineLock()) {
                    if (myVersion != configVersion.get()) {
                        return OpenPublishStatus.SUPERSEDED
                    }
                    if (waitForIdle && (native.isComposing() || native.hasPendingCommit() ||
                            syncInFlight.get() || flushInFlight.get())
                    ) {
                        return OpenPublishStatus.SUPERSEDED
                    }
                    val liveSchema = native.currentSchemaId()
                        ?.takeIf { it.isNotEmpty() && it != ".default" }
                    if (liveSchema != null && liveSchema != targetId && liveSchema in catalogIds && attempt == 0) {
                        rePrewarmId = liveSchema
                    } else {
                        outcome = native.publishPreparedEngine(
                            candEnginePtr = ownedEng,
                            prepPtr = prepPtr,
                            targetSchemaId = targetId,
                            sharedDataDir = sharedDataDir,
                            userDataDir = userDataDir,
                            idleEvictionEnabled = useIdle,
                        )
                        if (outcome is HkCoreEngineAdapter.PublishOutcome.Success) {
                            ownedEng = 0L // ownership moved into adapter
                            native.onPublishSuccess()
                        }
                    }
                }
                if (rePrewarmId != null) {
                    native.preparedSchemaDestroy(prepPtr)
                    prepPtr = 0L
                    targetId = rePrewarmId!!
                    prepPtr = native.prepareSchemaReadOnly(sharedDataDir, userDataDir, targetId)
                    if (prepPtr == 0L) return OpenPublishStatus.NEEDS_BUILD
                    continue
                }
                return when (val out = outcome) {
                    is HkCoreEngineAdapter.PublishOutcome.Success -> {
                        // Destroy old session/engine & prep handle outside ENGINE_LOCK.
                        if (prepPtr != 0L) {
                            native.preparedSchemaDestroy(prepPtr)
                            prepPtr = 0L
                        }
                        if (out.oldSessionPtr != 0L) native.sessionDestroy(out.oldSessionPtr)
                        if (out.oldEnginePtr != 0L) native.engineDestroy(out.oldEnginePtr)
                        native.scheduleKeyboardRebind()
                        onIdleScheduleRefresh()
                        OpenPublishStatus.PUBLISHED
                    }
                    HkCoreEngineAdapter.PublishOutcome.FlushFailed -> {
                        Timber.e("DeployCoordinator: final flush failed, keeping old engine and dirty learning")
                        OpenPublishStatus.ABORTED_FLUSH
                    }
                    else -> OpenPublishStatus.FAILED
                }
            }
            return OpenPublishStatus.FAILED
        } finally {
            if (prepPtr != 0L) native.preparedSchemaDestroy(prepPtr)
            if (ownedEng != 0L) native.engineDestroy(ownedEng)
        }
    }

    private fun waitUntilIdleBoundary(myVersion: Long): Boolean {
        val deadline = System.currentTimeMillis() + idleWaitTimeoutMs
        while (System.currentTimeMillis() < deadline) {
            if (myVersion != configVersion.get()) return false
            val busy = synchronized(native.engineLock()) {
                native.isComposing() || native.hasPendingCommit() ||
                    syncInFlight.get() || flushInFlight.get()
            }
            if (!busy) return true
            sleepMs(50L)
        }
        Timber.w("DeployCoordinator: timed out waiting for idle handoff boundary")
        return false
    }

    private fun resolveTargetSchema(catalogIds: List<String>, preferred: String?): String {
        if (!preferred.isNullOrEmpty() && preferred != ".default" && preferred in catalogIds) {
            return preferred
        }
        if ("hakka" in catalogIds) return "hakka"
        return catalogIds.first()
    }

    private fun deployLegacyEager(
        sharedDataDir: String,
        userDataDir: String,
        full: Boolean,
        coldStart: Boolean,
    ): Boolean {
        var preferredSchema: String? = null
        val hadActiveEngine: Boolean
        synchronized(native.engineLock()) {
            hadActiveEngine = native.hasActiveEngine()
            if (coldStart && native.isEngineReady()) return true
            preferredSchema = native.currentSchemaId()
                ?.takeIf { it.isNotEmpty() && it != ".default" }
                ?: native.preferredSchemaId()
            if (!hadActiveEngine) {
                native.onDeployStateChanged(deploying = true, maintenancePending = true)
            }
        }
        val newEnginePtr = native.legacyCreateAndDeployDetached(sharedDataDir, userDataDir, full)
        var ok = false
        native.clearMainCallbacks()
        synchronized(native.engineLock()) {
            if (newEnginePtr != 0L) {
                ok = native.legacyAttachDeployedEngine(
                    newEnginePtr, sharedDataDir, userDataDir, preferredSchema,
                )
            }
            if (ok) {
                native.onPublishSuccess()
            } else {
                native.onDeployStateChanged(deploying = false, maintenancePending = false)
            }
        }
        if (ok) {
            native.scheduleKeyboardRebind()
            onIdleScheduleRefresh()
        }
        return ok
    }

    /**
     * Async schema switch with A->B->C version guard.
     * - Warm target switches immediately under lock without calling `prepareSchemaReadOnly`.
     * - Cold target prewarms read-only off-lock, verifies switch version & engine generation
     *   under lock before adopting; stale prewarm results are cleanly destroyed.
     */
    fun switchSchemaAsync(
        sharedDataDir: String,
        userDataDir: String,
        schemaId: String,
        runOffLock: (() -> Unit) -> Unit,
        onComplete: (Boolean) -> Unit,
    ) {
        if (!native.validateSchema(schemaId)) {
            onComplete(false)
            return
        }
        val myVer = schemaSwitchVersion.incrementAndGet()
        val capturedGen: Long
        synchronized(native.engineLock()) {
            if (!native.isEngineReady()) {
                onComplete(false)
                return
            }
            if (native.currentSchemaId() == schemaId) {
                onComplete(true)
                return
            }
            if (!lazyActivationEnabled() || native.isSchemaWarm(schemaId)) {
                val ok = native.selectWarmSchema(schemaId)
                if (ok) onIdleScheduleRefresh()
                onComplete(ok)
                return
            }
            capturedGen = native.engineGeneration()
        }

        runOffLock {
            val prepPtr = native.prepareSchemaReadOnly(sharedDataDir, userDataDir, schemaId)
            if (prepPtr == 0L) {
                Timber.w("DeployCoordinator: read-only prewarm failed for schema=%s", schemaId)
                onComplete(false)
                return@runOffLock
            }
            var adopted = false
            var discard = false
            try {
                synchronized(native.engineLock()) {
                    if (myVer != schemaSwitchVersion.get() ||
                        capturedGen != native.engineGeneration() ||
                        !native.isEngineReady()
                    ) {
                        discard = true
                    } else {
                        adopted = native.selectPreparedSchema(prepPtr, schemaId)
                    }
                }
            } finally {
                native.preparedSchemaDestroy(prepPtr)
            }
            if (discard) {
                Timber.d("DeployCoordinator: discarded stale schema prewarm %s (ver=%d)", schemaId, myVer)
                return@runOffLock
            }
            if (adopted) {
                onIdleScheduleRefresh()
            }
            onComplete(adopted)
        }
    }
}

/**
 * Default Android singleton wiring [DeployCoordinator] to [HkCoreEngineAdapter],
 * [DictionaryBuildClient], [Hkrime], and [HkrimeEngineExecutor].
 */
object AndroidDeployCoordinator {
    private val mainHandler = Handler(Looper.getMainLooper())
    private val prewarmExecutor = Executors.newSingleThreadExecutor { r ->
        Thread(r, "hkrime-schema-prewarm").apply { isDaemon = true }
    }

    @Volatile
    private var client: DictionaryBuildClient? = null

    @Volatile
    private var coordinator: DeployCoordinator? = null

    private fun getOrCreate(context: Context): DeployCoordinator {
        coordinator?.let { return it }
        synchronized(this) {
            coordinator?.let { return it }
            val buildClient = DictionaryBuildClient(context.applicationContext)
            client = buildClient
            val created = DeployCoordinator(
                native = object : NativeDeployGateway {
                    override fun engineLock(): Any = Hkrime.ENGINE_LOCK
                    override fun hasActiveEngine(): Boolean =
                        Hkrime.isSelfActive() && HkCoreEngineAdapter.hasSession()
                    override fun isEngineReady(): Boolean = Hkrime.isEngineReady()
                    override fun engineGeneration(): Long = HkCoreEngineAdapter.engineGeneration()
                    override fun currentSchemaId(): String? =
                        runCatching { Hkrime.getSchemaId() }.getOrNull()
                    override fun preferredSchemaId(): String? =
                        runCatching { AppPrefs.defaultInstance().general.lastActiveSchemaId }.getOrNull()
                    override fun isComposing(): Boolean = HkCoreEngineAdapter.isComposing()
                    override fun hasPendingCommit(): Boolean = HkCoreEngineAdapter.hasPendingCommit()
                    override fun isSchemaWarm(schemaId: String): Boolean =
                        HkCoreEngineAdapter.isSchemaWarm(schemaId)
                    override fun engineCreate(dataDir: String, userDir: String): Long =
                        runCatching { HkCoreNative.engineCreate(dataDir, userDir) }.getOrDefault(0L)
                    override fun engineOpenPrepared(enginePtr: Long, initialSchema: String?): Boolean =
                        runCatching { HkCoreNative.engineOpenPrepared(enginePtr, initialSchema) }
                            .getOrDefault(false)
                    override fun engineListSchemaIds(enginePtr: Long): List<String> =
                        HkCoreEngineAdapter.listSchemasForEngine(enginePtr)
                            .mapNotNull { it["schema_id"] }
                    override fun engineDestroy(enginePtr: Long) {
                        runCatching { HkCoreNative.engineDestroy(enginePtr) }
                    }
                    override fun sessionDestroy(sessionPtr: Long) {
                        runCatching { HkCoreNative.sessionDestroy(sessionPtr) }
                    }
                    override fun prepareSchemaReadOnly(
                        dataDir: String,
                        userDir: String,
                        schemaId: String,
                    ): Long = runCatching {
                        HkCoreNative.prepareSchemaReadOnly(dataDir, userDir, schemaId)
                    }.getOrDefault(0L)
                    override fun preparedSchemaDestroy(prepPtr: Long) {
                        runCatching { HkCoreNative.preparedSchemaDestroy(prepPtr) }
                    }
                    override fun publishPreparedEngine(
                        candEnginePtr: Long,
                        prepPtr: Long,
                        targetSchemaId: String,
                        sharedDataDir: String,
                        userDataDir: String,
                        idleEvictionEnabled: Boolean,
                    ): HkCoreEngineAdapter.PublishOutcome = HkCoreEngineAdapter.publishPreparedEngine(
                        candEnginePtr, prepPtr, targetSchemaId, sharedDataDir, userDataDir, idleEvictionEnabled,
                    )
                    override fun selectWarmSchema(schemaId: String): Boolean {
                        val ok = HkCoreEngineAdapter.selectSchema(schemaId)
                        if (ok) Hkrime.getContexts()
                        return ok
                    }
                    override fun selectPreparedSchema(prepPtr: Long, schemaId: String): Boolean {
                        val ok = HkCoreEngineAdapter.selectPreparedSchema(prepPtr, schemaId)
                        if (ok) Hkrime.getContexts()
                        return ok
                    }
                    override fun legacyCreateAndDeployDetached(
                        dataDir: String,
                        userDir: String,
                        forceRebuild: Boolean,
                    ): Long = HkCoreEngineAdapter.createAndDeployDetached(dataDir, userDir, forceRebuild)
                    override fun legacyAttachDeployedEngine(
                        newEnginePtr: Long,
                        dataDir: String,
                        userDir: String,
                        preferredSchema: String?,
                    ): Boolean = HkCoreEngineAdapter.attachDeployedEngine(
                        newEnginePtr, dataDir, userDir, preferredSchema,
                    )
                    override fun onPublishSuccess() {
                        Hkrime.markReadyAfterPublish()
                        HkrimeLifecycle.initSchema()
                    }
                    override fun onDeployStateChanged(deploying: Boolean, maintenancePending: Boolean) {
                        Hkrime.isDeploying = deploying
                        Hkrime.setMaintenancePending(maintenancePending)
                    }
                    override fun clearMainCallbacks() {
                        HkrimeLifecycle.clearMainCallbacks()
                    }
                    override fun scheduleKeyboardRebind() {
                        HkrimeLifecycle.scheduleKeyboardRebind()
                    }
                    override fun showColdInitNotification(done: Boolean, ok: Boolean) {
                        HkrimeUtils.showColdInitNotification(context.applicationContext, done = done, ok = ok)
                    }
                    override fun validateSchema(schemaId: String): Boolean {
                        val validation = SchemaSpecValidator.logAndCheckLoaded(schemaId)
                        if (!validation.valid) {
                            HkrimeLifecycle.notifyRejectedSchema(validation.formatMessage())
                            return false
                        }
                        return true
                    }
                },
                builder = buildClient,
                onIdleScheduleRefresh = { IdleEvictionScheduler.onSchemaSwitched() },
            )
            coordinator = created
            return created
        }
    }

    fun isBusy(): Boolean = coordinator?.isBusy() == true
    fun setFlushInFlight(active: Boolean) {
        coordinator?.setFlushInFlight(active)
    }
    fun <T> withSyncInFlight(block: () -> T): T {
        val c = coordinator
        return if (c != null) c.withSyncInFlight(block) else block()
    }

    fun deploy(context: Context, full: Boolean, coldStart: Boolean): Boolean {
        val prefs = AppPrefs.defaultInstance().conf
        return getOrCreate(context).deploy(
            sharedDataDir = prefs.sharedDataDir,
            userDataDir = prefs.userDataDir,
            full = full,
            coldStart = coldStart,
        )
    }

    fun switchSchemaAsync(
        context: Context,
        schemaId: String,
        onComplete: ((Boolean) -> Unit)? = null,
    ) {
        val prefs = AppPrefs.defaultInstance().conf
        getOrCreate(context).switchSchemaAsync(
            sharedDataDir = prefs.sharedDataDir,
            userDataDir = prefs.userDataDir,
            schemaId = schemaId,
            runOffLock = { task -> prewarmExecutor.execute(task) },
            onComplete = { ok ->
                if (onComplete != null) {
                    mainHandler.post { onComplete(ok) }
                }
            },
        )
    }

    fun prewarmSchemaOffLock(schemaId: String): Long {
        val prefs = AppPrefs.defaultInstance().conf
        return runCatching {
            HkCoreNative.prepareSchemaReadOnly(prefs.sharedDataDir, prefs.userDataDir, schemaId)
        }.getOrDefault(0L)
    }
}
