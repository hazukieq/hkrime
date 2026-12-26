package com.hazukieq.hkrime.deploy

import com.hazukieq.hkrime.core.nativeengine.HkCoreEngineAdapter
import java.util.concurrent.CountDownLatch
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class DeployCoordinatorTest {

    @After
    fun tearDown() {
        DeployFeatureFlags.resetOverrides()
    }

    private class FakeNativeGateway : NativeDeployGateway {
        val lock = Any()
        var activeEnginePtr = 0L
        var activeSessionPtr = 0L
        var ready = false
        var generation = 0L
        var schemaId: String? = null
        var preferredId: String? = "hakka"
        var composing = false
        var pendingCommit = false

        var catalogIds = listOf("hakka", "rime_ice", "stroke")
        var openPreparedResults = ArrayDeque<Boolean>()
        var prewarmResults = mutableMapOf<String, Boolean>()
        var warmSchemas = mutableSetOf<String>()
        var publishOutcome: HkCoreEngineAdapter.PublishOutcome? = null

        val nextPtr = AtomicLong(100L)
        val openPreparedInitialArgs = mutableListOf<String?>()
        val prewarmedSchemas = mutableListOf<String>()
        val destroyedPrepPtrs = mutableListOf<Long>()
        val destroyedEngines = mutableListOf<Long>()
        val destroyedSessions = mutableListOf<Long>()
        val legacyDeployCalls = AtomicInteger(0)
        val selectWarmCalls = mutableListOf<String>()
        val selectPreparedCalls = mutableListOf<String>()
        val passedIdleFlags = mutableListOf<Boolean>()
        val prepIdByPtr = mutableMapOf<Long, String>()

        var onPublishHook: (() -> Unit)? = null
        var onPrewarmHook: ((String) -> Unit)? = null

        override fun engineLock(): Any = lock
        override fun hasActiveEngine(): Boolean = activeEnginePtr != 0L && activeSessionPtr != 0L
        override fun isEngineReady(): Boolean = ready
        override fun engineGeneration(): Long = generation
        override fun currentSchemaId(): String? = schemaId
        override fun preferredSchemaId(): String? = preferredId
        override fun isComposing(): Boolean = composing
        override fun hasPendingCommit(): Boolean = pendingCommit
        override fun isSchemaWarm(schemaId: String): Boolean = schemaId in warmSchemas

        override fun engineCreate(dataDir: String, userDir: String): Long = nextPtr.incrementAndGet()

        override fun engineOpenPrepared(enginePtr: Long, initialSchema: String?): Boolean {
            openPreparedInitialArgs.add(initialSchema)
            return if (openPreparedResults.isNotEmpty()) openPreparedResults.removeFirst() else true
        }

        override fun engineListSchemaIds(enginePtr: Long): List<String> = catalogIds

        override fun engineDestroy(enginePtr: Long) {
            destroyedEngines.add(enginePtr)
        }

        override fun sessionDestroy(sessionPtr: Long) {
            destroyedSessions.add(sessionPtr)
        }

        override fun prepareSchemaReadOnly(dataDir: String, userDir: String, schemaId: String): Long {
            prewarmedSchemas.add(schemaId)
            onPrewarmHook?.invoke(schemaId)
            if (prewarmResults[schemaId] == false) return 0L
            val p = nextPtr.incrementAndGet()
            prepIdByPtr[p] = schemaId
            return p
        }

        override fun preparedSchemaDestroy(prepPtr: Long) {
            destroyedPrepPtrs.add(prepPtr)
        }

        override fun publishPreparedEngine(
            candEnginePtr: Long,
            prepPtr: Long,
            targetSchemaId: String,
            sharedDataDir: String,
            userDataDir: String,
            idleEvictionEnabled: Boolean,
        ): HkCoreEngineAdapter.PublishOutcome {
            passedIdleFlags.add(idleEvictionEnabled)
            val forced = publishOutcome
            if (forced != null) return forced
            val oldEng = activeEnginePtr
            val oldSess = activeSessionPtr
            activeEnginePtr = candEnginePtr
            activeSessionPtr = nextPtr.incrementAndGet()
            schemaId = targetSchemaId
            warmSchemas.clear()
            warmSchemas.add(targetSchemaId)
            generation++
            return HkCoreEngineAdapter.PublishOutcome.Success(oldEng, oldSess, targetSchemaId)
        }

        override fun selectWarmSchema(schemaId: String): Boolean {
            selectWarmCalls.add(schemaId)
            this.schemaId = schemaId
            return true
        }

        override fun selectPreparedSchema(prepPtr: Long, schemaId: String): Boolean {
            selectPreparedCalls.add(schemaId)
            this.schemaId = schemaId
            warmSchemas.add(schemaId)
            return true
        }

        override fun legacyCreateAndDeployDetached(
            dataDir: String,
            userDir: String,
            forceRebuild: Boolean,
        ): Long {
            legacyDeployCalls.incrementAndGet()
            return nextPtr.incrementAndGet()
        }

        override fun legacyAttachDeployedEngine(
            newEnginePtr: Long,
            dataDir: String,
            userDataDir: String,
            preferredSchema: String?,
        ): Boolean {
            activeEnginePtr = newEnginePtr
            activeSessionPtr = nextPtr.incrementAndGet()
            schemaId = preferredSchema ?: "hakka"
            generation++
            return true
        }

        override fun onPublishSuccess() {
            ready = true
            onPublishHook?.invoke()
        }

        override fun onDeployStateChanged(deploying: Boolean, maintenancePending: Boolean) {}
        override fun clearMainCallbacks() {}
        override fun scheduleKeyboardRebind() {}
        override fun showColdInitNotification(done: Boolean, ok: Boolean) {}
        override fun validateSchema(schemaId: String): Boolean = true
    }

    private class FakeBuilderGateway(
        var result: (DictBuildRequest) -> DictBuildResult = { req ->
            DictBuildResult(req.requestId, req.configVersion, true, 12L, "")
        },
    ) : DictBuilderGateway {
        val requests = mutableListOf<DictBuildRequest>()
        override fun build(request: DictBuildRequest, timeoutMs: Long): DictBuildResult {
            requests.add(request)
            return result(request)
        }
    }

    @Test
    fun hotStartWithValidPreparedArtifactsSkipsDictBuilderAndEagerDeploy() {
        val native = FakeNativeGateway()
        val builder = FakeBuilderGateway()
        val coord = DeployCoordinator(native, builder, { true }, { true }, { true })

        val ok = coord.deploy("/data", "/user", full = false, coldStart = true)
        assertTrue(ok)
        assertEquals(0, builder.requests.size)
        assertEquals(0, native.legacyDeployCalls.get())
        assertEquals(listOf<String?>(null), native.openPreparedInitialArgs)
        assertEquals(listOf("hakka"), native.prewarmedSchemas)
        assertEquals("hakka", native.schemaId)
        assertEquals(listOf(true), native.passedIdleFlags)
    }

    @Test
    fun coldStartWithMissingDictInvokesBuilderOnceThenPublishes() {
        val native = FakeNativeGateway()
        native.prewarmResults["hakka"] = false
        val builder = FakeBuilderGateway { req ->
            native.prewarmResults["hakka"] = true
            DictBuildResult(req.requestId, req.configVersion, true, 50L, "")
        }
        val coord = DeployCoordinator(native, builder, { true }, { true }, { true })

        val ok = coord.deploy("/data", "/user", full = false, coldStart = true)
        assertTrue(ok)
        assertEquals(1, builder.requests.size)
        assertEquals(0, native.legacyDeployCalls.get())
        assertTrue(native.ready)
    }

    @Test
    fun builderFailureKeepsOldEngineAndNeverFallsBackToEagerInProcessDeploy() {
        val native = FakeNativeGateway().apply {
            activeEnginePtr = 1L
            activeSessionPtr = 2L
            ready = true
            schemaId = "hakka"
        }
        val builder = FakeBuilderGateway { req ->
            DictBuildResult(req.requestId, req.configVersion, false, 5L, "BINDING_DIED", "died")
        }
        val coord = DeployCoordinator(native, builder, { true }, { true }, { true })

        assertFalse(coord.deploy("/data", "/user", full = true, coldStart = false))
        assertEquals(1L, native.activeEnginePtr)
        assertEquals(2L, native.activeSessionPtr)
        assertEquals(0, native.legacyDeployCalls.get())

        // Cold-start bounded retry respects maxColdRetries=2.
        val coldNative = FakeNativeGateway().apply { prewarmResults["hakka"] = false }
        val coldCoord = DeployCoordinator(coldNative, builder, { true }, { true }, { true }, maxColdRetries = 2)
        assertFalse(coldCoord.deploy("/data", "/user", full = false, coldStart = true))
        assertFalse(coldCoord.deploy("/data", "/user", full = false, coldStart = true))
        assertFalse(coldCoord.deploy("/data", "/user", full = false, coldStart = true))
        // 1 from hot test + 2 from cold test (3rd cold call blocked by retry budget).
        assertEquals(3, builder.requests.size)
        assertEquals(0, coldNative.legacyDeployCalls.get())
    }

    @Test
    fun flushFailureAndSessionFailureAbortPublicationAndPreserveOldEngine() {
        val native = FakeNativeGateway().apply {
            activeEnginePtr = 10L
            activeSessionPtr = 20L
            ready = true
            schemaId = "hakka"
            publishOutcome = HkCoreEngineAdapter.PublishOutcome.FlushFailed
        }
        val builder = FakeBuilderGateway()
        val coord = DeployCoordinator(native, builder, { true }, { true }, { true })

        assertFalse(coord.deploy("/data", "/user", full = true, coldStart = false))
        assertEquals(10L, native.activeEnginePtr)
        assertEquals(20L, native.activeSessionPtr)
        assertTrue(native.destroyedEngines.isNotEmpty())
        assertTrue(native.destroyedPrepPtrs.isNotEmpty())

        native.destroyedEngines.clear()
        native.destroyedPrepPtrs.clear()
        native.publishOutcome = HkCoreEngineAdapter.PublishOutcome.SessionFailed
        assertFalse(coord.deploy("/data", "/user", full = true, coldStart = false))
        assertEquals(10L, native.activeEnginePtr)
        assertEquals(20L, native.activeSessionPtr)
        assertTrue(native.destroyedEngines.isNotEmpty())
        assertTrue(native.destroyedPrepPtrs.isNotEmpty())
    }

    @Test
    fun hotRebuildWaitsForCompositionAndDiscardsSupersededVersion() {
        val native = FakeNativeGateway().apply {
            activeEnginePtr = 10L
            activeSessionPtr = 20L
            ready = true
            schemaId = "hakka"
            composing = true
        }
        var sleeps = 0
        val builder = FakeBuilderGateway()
        val coord = DeployCoordinator(
            native, builder, { true }, { true }, { true },
            sleepMs = {
                sleeps++
                if (sleeps == 2) native.composing = false
            },
        )
        assertTrue(coord.deploy("/data", "/user", full = true, coldStart = false))
        assertEquals(2, sleeps)
        assertTrue(native.activeEnginePtr != 10L)

        // Superseded configVersion during build discards candidate without swapping.
        val prevEng = native.activeEnginePtr
        val builder2 = FakeBuilderGateway()
        val coord2 = DeployCoordinator(native, builder2, { true }, { true }, { true })
        builder2.result = { req ->
            coord2.bumpConfigVersion()
            DictBuildResult(req.requestId, req.configVersion, true, 1L, "")
        }
        assertFalse(coord2.deploy("/data", "/user", full = true, coldStart = false))
        assertEquals(prevEng, native.activeEnginePtr)
    }

    @Test
    fun schemaChangeDuringHotRebuildRePrewarmsForNewSchema() {
        val native = FakeNativeGateway().apply {
            activeEnginePtr = 10L
            activeSessionPtr = 20L
            ready = true
            schemaId = "hakka"
        }
        var switchedOnce = false
        native.onPrewarmHook = { id ->
            if (!switchedOnce && id == "hakka") {
                switchedOnce = true
                native.schemaId = "rime_ice"
            }
        }
        val builder = FakeBuilderGateway()
        val coord = DeployCoordinator(native, builder, { true }, { true }, { true })

        assertTrue(coord.deploy("/data", "/user", full = true, coldStart = false))
        assertEquals(listOf("hakka", "rime_ice"), native.prewarmedSchemas)
        assertEquals("rime_ice", native.schemaId)
    }

    @Test
    fun asyncSchemaSwitchGuardsAgainstLateCallbackAndReusesWarmTarget() {
        val native = FakeNativeGateway().apply {
            activeEnginePtr = 10L
            activeSessionPtr = 20L
            ready = true
            schemaId = "hakka"
            warmSchemas.add("hakka")
            warmSchemas.add("stroke")
        }
        val builder = FakeBuilderGateway()
        val coord = DeployCoordinator(native, builder, { true }, { true }, { true })

        // Warm target switches directly without prewarming.
        var warmOk = false
        coord.switchSchemaAsync("/data", "/user", "stroke", { it() }, { warmOk = it })
        assertTrue(warmOk)
        assertEquals(listOf("stroke"), native.selectWarmCalls)
        assertTrue(native.prewarmedSchemas.isEmpty())

        // A -> B (slow) -> C (fast): late B must be discarded and destroyed.
        val deferred = mutableListOf<() -> Unit>()
        val results = mutableListOf<String>()
        coord.switchSchemaAsync(
            "/data", "/user", "rime_ice",
            runOffLock = { deferred.add(it) },
            onComplete = { results.add("B:$it") },
        )
        coord.switchSchemaAsync(
            "/data", "/user", "hakka",
            runOffLock = { it() },
            onComplete = { results.add("C:$it") },
        )
        // Complete slow B after C already finished.
        deferred.single().invoke()
        assertEquals("hakka", native.schemaId)
        assertTrue(native.selectPreparedCalls.isEmpty())
        assertEquals(1, native.destroyedPrepPtrs.size)
        assertEquals(listOf("C:true"), results)
    }

    @Test
    fun coalescingBuildQueueMergesRequestsAndPreservesForceRebuild() {
        val executed = mutableListOf<Pair<Boolean, List<Long>>>()
        var finishFirst: (() -> Unit)? = null
        val queue = CoalescingBuildQueue<Unit> { job, onDone ->
            executed.add(job.forceRebuild to job.waiters.map { it.requestId })
            if (executed.size == 1) {
                finishFirst = onDone
            } else {
                onDone()
            }
        }
        queue.enqueue("/d", "/u", requestId = 1, configVersion = 1, forceRebuild = false, reply = Unit)
        queue.enqueue("/d", "/u", requestId = 2, configVersion = 2, forceRebuild = true, reply = Unit)
        queue.enqueue("/d", "/u", requestId = 3, configVersion = 3, forceRebuild = false, reply = Unit)
        finishFirst?.invoke()

        assertEquals(2, executed.size)
        assertEquals(false to listOf(1L), executed[0])
        assertEquals(true to listOf(2L, 3L), executed[1])
    }

    @Test
    fun disablingIdleEvictionFlagPassesFalseToEngine() {
        val native = FakeNativeGateway()
        val builder = FakeBuilderGateway()
        val coord = DeployCoordinator(native, builder, { true }, { true }, { false })

        assertTrue(coord.deploy("/data", "/user", full = false, coldStart = true))
        assertEquals(listOf(false), native.passedIdleFlags)
    }
}
