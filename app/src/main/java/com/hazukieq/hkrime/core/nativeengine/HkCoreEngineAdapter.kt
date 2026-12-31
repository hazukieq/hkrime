package com.hazukieq.hkrime.core.nativeengine

import android.os.Looper
import androidx.annotation.VisibleForTesting
import com.hazukieq.hkrime.BuildConfig
import com.hazukieq.hkrime.core.AppSchemaConfig
import com.hazukieq.hkrime.core.Hkrime
import com.hazukieq.hkrime.core.HkrimeSchemaMeta
import com.hazukieq.hkrime.core.multikey.PhonologySpec
import com.hazukieq.hkrime.data.AppPrefs
import com.hazukieq.hkrime.deploy.DeployFeatureFlags
import java.util.concurrent.atomic.AtomicLong
import timber.log.Timber

/**
 * Pure zero-librime engine adapter backed 1:1 by [HkCoreNative] (`libhkrime_jni.so`).
 *
 * Responsibilities:
 * - Lifecycle of native `HkEngine*` and `HkSession*` handles;
 * - Single atomic [HkSnapshotData] cache with hardware pagination (`pageNo` / `pageSize`);
 * - Data-driven 1-char-per-key multi-key `TokenHandleRegistry` + `confirmSpan` sync;
 * - Separation of native engine flags vs. Android UI-local options (`_hide_*`, `_horizontal`, etc.).
 *
 * Mobile-only schema/keyboard metadata lives in [AppSchemaConfig].
 */
internal object HkCoreEngineAdapter {

    // X11 / IBus modifier masks aligned with core_c_api.h (HkKeyModifiers)
    const val MOD_SHIFT = 1 shl 0
    const val MOD_CAPS = 1 shl 1
    const val MOD_CTRL = 1 shl 2
    const val MOD_ALT = 1 shl 3
    const val MOD_SUPER = 1 shl 4
    const val MOD_RELEASE = 1 shl 30

    private const val DEFAULT_SNAPSHOT_LIMIT = 64
    private const val DEFAULT_PAGE_SIZE = 5
    private const val HANDLE_POOL = "ABCDEFGHIJKLMNOPQRSTUVWXYZ0123456789"

    data class TrimResultData(
        val releasedCacheRefs: Long,
        val unmappedDicts: Long,
        val unloadedModels: Long,
        val stillReferenced: Long,
        val remainingIdle: Long,
        val nextTrimDelayMs: Long,
    )

    data class ResourceStatsData(
        val catalogSchemas: Long,
        val activeSchemas: Long,
        val idleCachedSchemas: Long,
        val liveRuntimes: Long,
        val liveDictReaders: Long,
        val uniqueDictMaps: Long,
        val uniqueKenlmModels: Long,
        val dictMappedBytes: Long,
        val kenlmMappedBytes: Long,
        val nextTrimDelayMs: Long,
    )

    sealed class PublishOutcome {
        data class Success(
            val oldEnginePtr: Long,
            val oldSessionPtr: Long,
            val activeSchemaId: String,
        ) : PublishOutcome()
        object FlushFailed : PublishOutcome()
        object SessionFailed : PublishOutcome()
    }

    @Volatile private var enginePtr: Long = 0L
    @Volatile private var sessionPtr: Long = 0L
    @Volatile private var dataDirPath: String = ""
    @Volatile private var userDirPath: String = ""
    @Volatile private var currentSchemaId: String = ""
    @Volatile private var lastSnapshot: HkSnapshotData? = null
    @Volatile private var pendingCommit: String = ""
    private var pendingTransaction = 0L
    private var observedTransaction = 0L
    @Volatile private var pageNo: Int = 0
    @Volatile private var pageSize: Int = DEFAULT_PAGE_SIZE
    @Volatile private var activeFuzzyRules: String = ""
    @Volatile private var tableMaxLen: Int = -1
    @Volatile private var tableAutoSelect: Int = -1
    @Volatile private var tableCompletion: Int = -1
    private val engineGeneration = AtomicLong(0L)
    private val learningVersion = AtomicLong(0L)

    fun engineGeneration(): Long = engineGeneration.get()
    fun learningVersion(): Long = learningVersion.get()
    fun isComposing(): Boolean = tokenHandles.isNotEmpty() || (lastSnapshot?.isComposing == true)
    fun hasPendingCommit(): Boolean = pendingCommit.isNotEmpty()

    @VisibleForTesting
    internal var mainThreadCheckOverride: (() -> Boolean)? = null

    private fun isOnMainThread(): Boolean {
        mainThreadCheckOverride?.let { return it() }
        return runCatching {
            val main = Looper.getMainLooper()
            main != null && Looper.myLooper() === main
        }.getOrDefault(false)
    }

    internal fun assertNotHeavyDecodeOnMainThread(maxCandidates: Int, hasActiveTokens: Boolean) {
        if (!hasActiveTokens || maxCandidates <= 1) return
        if (!isOnMainThread()) return
        val msg = "Forbidden heavy native decode (maxCandidates=$maxCandidates) on main thread during multi-key composition"
        Timber.e(IllegalStateException(msg), msg)
        if (BuildConfig.DEBUG || mainThreadCheckOverride != null) {
            throw IllegalStateException(msg)
        }
    }

    private val properties = HashMap<String, String>()
    private val uiOptions = HashMap<String, Boolean>()
    private val selectedSchemaIds = ArrayList<String>()
    private var selectedSchemasLoaded = false

    // Data-driven multi-key token handle registry: 1 physical key press == 1 handle char
    private data class AppliedSpan(
        val spec: String,
        val start: Int,
        val end: Int,
        val tokenCountAtConfirm: Int,
    )
    private val atomsToHandle = LinkedHashMap<List<String>, Char>()
    private val handleToAtoms = LinkedHashMap<Char, List<String>>()
    private val tokenHandles = StringBuilder()
    private val appliedSpans = ArrayDeque<AppliedSpan>()
    @Volatile private var lastSnapshotTokens: String = ""

    internal fun isSnapshotTokensStale(): Boolean =
        tokenHandles.isNotEmpty() && tokenHandles.toString() != lastSnapshotTokens

    fun isReady(): Boolean = enginePtr != 0L && sessionPtr != 0L

    fun sharedDataDir(): String = dataDirPath
    fun userDataDir(): String = userDirPath
    fun syncDir(): String = if (userDirPath.isNotEmpty()) "$userDirPath/sync" else ""

    fun setPageSize(size: Int) {
        pageSize = size.coerceIn(3, 9)
        pageNo = 0
    }

    fun initialize(sharedDataDir: String?, userDataDir: String?) {
        val d = sharedDataDir.orEmpty()
        val u = userDataDir.orEmpty()
        dataDirPath = d
        userDirPath = u
        if (enginePtr != 0L) {
            destroy()
        }
        if (d.isEmpty() || u.isEmpty()) return
        ensureSelectedSchemasLoaded()
        enginePtr = runCatching { HkCoreNative.engineCreate(d, u) }
            .onFailure { Timber.e(it, "HkCoreEngineAdapter: engineCreate failed") }
            .getOrDefault(0L)
        HkrimeSchemaMeta.clearCache()
    }

    fun deploy(forceRebuild: Boolean): Boolean {
        val eng = enginePtr
        if (eng == 0L) return false
        val activeSchema = currentSchemaId
        if (sessionPtr != 0L) {
            HkCoreNative.sessionDestroy(sessionPtr)
            sessionPtr = 0L
        }
        clearTokenState()
        lastSnapshot = null
        pageNo = 0
        val ok = runCatching { HkCoreNative.engineDeploy(eng, forceRebuild) }
            .onFailure { Timber.e(it, "HkCoreEngineAdapter: engineDeploy failed") }
            .getOrDefault(false)
        if (ok) {
            HkrimeSchemaMeta.clearCache()
            createSession(activeSchema.ifEmpty { null })
        }
        return ok
    }

    /**
     * Lock-free detached engine creation & deployment for background threads.
     * Caller MUST NOT hold [Hkrime.ENGINE_LOCK] while invoking this so the UI thread never ANRs.
     */
    fun createAndDeployDetached(
        sharedDataDir: String,
        userDataDir: String,
        forceRebuild: Boolean,
    ): Long {
        if (sharedDataDir.isEmpty() || userDataDir.isEmpty()) return 0L
        val eng = runCatching { HkCoreNative.engineCreate(sharedDataDir, userDataDir) }
            .onFailure { Timber.e(it, "HkCoreEngineAdapter: detached engineCreate failed") }
            .getOrDefault(0L)
        if (eng == 0L) return 0L
        val ok = runCatching { HkCoreNative.engineDeploy(eng, forceRebuild) }
            .onFailure { Timber.e(it, "HkCoreEngineAdapter: detached engineDeploy failed") }
            .getOrDefault(false)
        if (!ok) {
            runCatching { HkCoreNative.engineDestroy(eng) }
            return 0L
        }
        return eng
    }

    /**
     * Atomically swaps a pre-deployed detached engine handle into the adapter.
     * Caller MUST hold [Hkrime.ENGINE_LOCK]. Executes in < 2 ms.
     */
    fun attachDeployedEngine(
        newEnginePtr: Long,
        sharedDataDir: String,
        userDataDir: String,
        preferredSchema: String?,
    ): Boolean {
        if (newEnginePtr == 0L) return false
        if (enginePtr != 0L) {
            destroy()
        }
        dataDirPath = sharedDataDir
        userDirPath = userDataDir
        ensureSelectedSchemasLoaded()
        enginePtr = newEnginePtr
        engineGeneration.incrementAndGet()
        runCatching {
            HkCoreNative.engineSetIdleEviction(
                newEnginePtr,
                DeployFeatureFlags.idleSchemaEvictionEnabled,
                1,
                60_000L,
            )
        }
        HkrimeSchemaMeta.clearCache()
        return createSession(preferredSchema?.ifEmpty { null })
    }

    /**
     * Transactional publication of a prepared candidate engine + read-only prewarmed schema.
     * Caller MUST hold [Hkrime.ENGINE_LOCK]. Flushes the old engine BEFORE creating the new
     * session (so `userdb` & `neural_cache` inherit the latest writes) and leaves the old
     * engine/session untouched if flush or candidate session/snapshot validation fails.
     * Caller destroys returned `oldSessionPtr` / `oldEnginePtr` OUTSIDE [Hkrime.ENGINE_LOCK].
     */
    fun publishPreparedEngine(
        candEnginePtr: Long,
        prepPtr: Long,
        targetSchemaId: String,
        sharedDataDir: String,
        userDataDir: String,
        idleEvictionEnabled: Boolean,
    ): PublishOutcome {
        if (candEnginePtr == 0L || prepPtr == 0L) return PublishOutcome.SessionFailed
        val oldEng = enginePtr
        val oldSess = sessionPtr

        // Step 1: final flush of old engine MUST succeed before touching candidate userdb.
        if (oldEng != 0L) {
            val flushOk = runCatching { HkCoreNative.engineFlush(oldEng) }
                .onFailure { Timber.e(it, "HkCoreEngineAdapter: final flush failed") }
                .getOrDefault(false)
            if (!flushOk) return PublishOutcome.FlushFailed
        }

        // Capture live session state to restore onto the candidate session.
        val prevFlags = if (oldSess != 0L) {
            runCatching { HkCoreNative.sessionGetFlags(oldSess) }.getOrDefault(0)
        } else {
            0
        }
        val prevFuzzy = activeFuzzyRules
        val prevMaxLen = tableMaxLen
        val prevAutoSel = tableAutoSelect
        val prevComp = tableCompletion

        // Step 2: create candidate session from read-only prewarmed schema (binds user_db after flush).
        val candSess = runCatching { HkCoreNative.sessionCreatePrepared(candEnginePtr, prepPtr) }
            .onFailure { Timber.e(it, "HkCoreEngineAdapter: sessionCreatePrepared failed") }
            .getOrDefault(0L)
        if (candSess == 0L) return PublishOutcome.SessionFailed

        // Step 3: restore flags, tone preferences, fuzzy rules, and table options.
        // Personal corpus collection (FLAG_PERSONAL_CORPUS) is OFF by default.
        val baseLearn = HkCoreNative.FLAG_NEURAL_LEARNING
        if (oldSess != 0L) {
            val preserveMask = HkCoreNative.FLAG_ASCII_MODE or
                HkCoreNative.FLAG_TRADITIONAL or
                HkCoreNative.FLAG_EMOJI or
                HkCoreNative.FLAG_KAOMOJI or
                HkCoreNative.FLAG_CUSTOM_PHRASE or
                HkCoreNative.FLAG_GRAMMAR or
                HkCoreNative.FLAG_NEURAL_LM or
                HkCoreNative.FLAG_PRIVATE_MODE or
                HkCoreNative.FLAG_NEURAL_LEARNING or
                HkCoreNative.FLAG_NEURAL_MANDARIN or
                HkCoreNative.FLAG_PERSONAL_CORPUS or
                HkCoreNative.FLAG_ENGLISH_MIX or
                HkCoreNative.FLAG_SHOW_TONE or
                HkCoreNative.FLAG_AUTO_SPACE
            runCatching { HkCoreNative.sessionSetFlags(candSess, preserveMask, prevFlags) }
        } else {
            runCatching {
                HkCoreNative.sessionSetFlags(
                    candSess,
                    baseLearn or HkCoreNative.FLAG_PERSONAL_CORPUS,
                    baseLearn,
                )
            }
        }
        applyTonePrefsForSchema(candSess, targetSchemaId)
        if (prevFuzzy.isNotEmpty()) {
            runCatching { HkCoreNative.sessionSetFuzzyRules(candSess, prevFuzzy) }
        }
        if (prevMaxLen >= 0 || prevAutoSel >= 0 || prevComp >= 0) {
            runCatching { HkCoreNative.sessionSetTableOptions(candSess, prevMaxLen, prevAutoSel, prevComp) }
        }

        // Step 4: verify initial snapshot before replacing old generation.
        val candSnap = runCatching { HkCoreNative.sessionSnapshot(candSess, DEFAULT_SNAPSHOT_LIMIT) }
            .onFailure { Timber.e(it, "HkCoreEngineAdapter: candidate sessionSnapshot failed") }
            .getOrNull()
        if (candSnap == null) {
            runCatching { HkCoreNative.sessionDestroy(candSess) }
            return PublishOutcome.SessionFailed
        }

        runCatching {
            HkCoreNative.engineSetIdleEviction(candEnginePtr, idleEvictionEnabled, 1, 60_000L)
        }

        // Step 5: atomic handle swap; never leak stale pending commits across generations.
        dataDirPath = sharedDataDir
        userDirPath = userDataDir
        ensureSelectedSchemasLoaded()
        enginePtr = candEnginePtr
        sessionPtr = candSess
        clearTokenState()
        pendingCommit = ""
        pendingTransaction = 0L
        lastSnapshot = candSnap
        val resolvedId = candSnap.schemaId.ifEmpty { targetSchemaId }
        currentSchemaId = resolvedId
        HkrimeSchemaMeta.clearCache()
        engineGeneration.incrementAndGet()
        return PublishOutcome.Success(oldEng, oldSess, resolvedId)
    }

    fun isSchemaWarm(schemaId: String): Boolean {
        val eng = enginePtr
        if (eng == 0L || schemaId.isEmpty()) return false
        return runCatching { HkCoreNative.engineIsSchemaWarm(eng, schemaId) }.getOrDefault(false)
    }

    fun setIdleEviction(enabled: Boolean, maxIdle: Int = 1, ttlMs: Long = 60_000L) {
        val eng = enginePtr
        if (eng == 0L) return
        runCatching { HkCoreNative.engineSetIdleEviction(eng, enabled, maxIdle, ttlMs) }
    }

    fun trimIdle(forceAll: Boolean): TrimResultData? {
        val eng = enginePtr
        if (eng == 0L) return null
        val arr = runCatching { HkCoreNative.engineTrimIdle(eng, forceAll) }.getOrNull()
            ?: return null
        if (arr.size < 6) return null
        return TrimResultData(
            releasedCacheRefs = arr[0],
            unmappedDicts = arr[1],
            unloadedModels = arr[2],
            stillReferenced = arr[3],
            remainingIdle = arr[4],
            nextTrimDelayMs = arr[5],
        )
    }

    fun resourceStats(): ResourceStatsData? {
        val eng = enginePtr
        if (eng == 0L) return null
        val arr = runCatching { HkCoreNative.engineResourceStats(eng) }.getOrNull()
            ?: return null
        if (arr.size < 10) return null
        return ResourceStatsData(
            catalogSchemas = arr[0],
            activeSchemas = arr[1],
            idleCachedSchemas = arr[2],
            liveRuntimes = arr[3],
            liveDictReaders = arr[4],
            uniqueDictMaps = arr[5],
            uniqueKenlmModels = arr[6],
            dictMappedBytes = arr[7],
            kenlmMappedBytes = arr[8],
            nextTrimDelayMs = arr[9],
        )
    }

    fun flush(): Boolean {
        val eng = enginePtr
        if (eng == 0L) return false
        return runCatching { HkCoreNative.engineFlush(eng) }.getOrDefault(false)
    }

    fun syncDir(syncDir: String, deviceId: String): Boolean {
        val eng = enginePtr
        if (eng == 0L || syncDir.isBlank()) return false
        return runCatching { HkCoreNative.engineSyncDir(eng, syncDir, deviceId) }
            .onFailure { Timber.e(it, "HkCoreEngineAdapter: engineSyncDir failed") }
            .getOrDefault(false)
    }

    fun createSession(schemaId: String? = null): Boolean {
        val eng = enginePtr
        if (eng == 0L) return false
        if (sessionPtr != 0L) return true
        val availableIds = listSchemas().mapNotNull { it["schema_id"] }.toSet()
        val persisted = runCatching { AppPrefs.defaultInstance().general.lastActiveSchemaId }.getOrNull()
        val initialId = listOf(schemaId, currentSchemaId, persisted, "hakka")
            .firstOrNull { !it.isNullOrEmpty() && it != ".default" && it in availableIds }
        val ptr = runCatching { HkCoreNative.sessionCreate(eng, initialId) }
            .onFailure { Timber.e(it, "HkCoreEngineAdapter: sessionCreate failed") }
            .getOrDefault(0L)
        if (ptr == 0L) return false
        sessionPtr = ptr
        pageNo = 0
        if (!initialId.isNullOrEmpty()) currentSchemaId = initialId
        HkCoreNative.sessionSetFlags(
            ptr,
            HkCoreNative.FLAG_NEURAL_LEARNING or HkCoreNative.FLAG_PERSONAL_CORPUS,
            HkCoreNative.FLAG_NEURAL_LEARNING,
        )
        applyTonePrefsForSchema(ptr, currentSchemaId)
        if (activeFuzzyRules.isNotEmpty()) {
            runCatching { HkCoreNative.sessionSetFuzzyRules(ptr, activeFuzzyRules) }
        }
        refreshSnapshot(DEFAULT_SNAPSHOT_LIMIT)
        return true
    }

    private fun applyTonePrefsForSchema(sess: Long, schemaId: String) {
        val cfg = runCatching { com.hazukieq.hkrime.data.PeripheralConfigStore.load() }.getOrNull()
        val ov = cfg?.schemaOverrides?.get(schemaId)
        val effToneMode = ov?.toneDisplayMode ?: cfg?.toneDisplayMode.orEmpty()
        val effToneTrig = ov?.toneTrigger ?: cfg?.toneTrigger.orEmpty()
        val effGlossMode = ov?.glossMode?.takeIf { it.isNotEmpty() } ?: "both"
        val showToneFlag = if (effToneMode != "off" && cfg?.showTone != false) HkCoreNative.FLAG_SHOW_TONE else 0
        runCatching {
            HkCoreNative.sessionSetFlags(sess, HkCoreNative.FLAG_SHOW_TONE, showToneFlag)
            HkCoreNative.sessionSetToneDisplayMode(sess, effToneMode)
            HkCoreNative.sessionSetGlossMode(sess, effGlossMode)
            val trigCh = when {
                effToneTrig.equals("tab", ignoreCase = true) -> '\t'.code
                effToneTrig.length == 1 -> effToneTrig[0].code
                else -> 0
            }
            HkCoreNative.sessionSetToneTrigger(sess, trigCh)
        }
    }

    fun hasSession(): Boolean = sessionPtr != 0L

    fun destroySession(): Boolean {
        val sess = sessionPtr
        sessionPtr = 0L
        clearTokenState()
        lastSnapshot = null
        pendingCommit = ""
        pendingTransaction = 0L
        pageNo = 0
        if (sess == 0L) return false
        runCatching { HkCoreNative.sessionDestroy(sess) }
        return true
    }

    fun destroy() {
        destroySession()
        val eng = enginePtr
        enginePtr = 0L
        engineGeneration.incrementAndGet()
        if (eng != 0L) {
            runCatching {
                HkCoreNative.engineFlush(eng)
                HkCoreNative.engineDestroy(eng)
            }
        }
        properties.clear()
        atomsToHandle.clear()
        handleToAtoms.clear()
        currentSchemaId = ""
        tableMaxLen = -1
        tableAutoSelect = -1
        tableCompletion = -1
    }

    private fun clearTokenState() {
        tokenHandles.setLength(0)
        appliedSpans.clear()
        lastSnapshotTokens = ""
        pageNo = 0
    }

    private fun syncInitialPropertyFromAppliedSpans() {
        if (appliedSpans.isEmpty()) {
            properties.remove("hkrime_initial")
        } else {
            properties["hkrime_initial"] = appliedSpans.joinToString(" ") { it.spec }
        }
    }

    private fun shiftAppliedSpans(consumed: Int) {
        if (consumed <= 0 || appliedSpans.isEmpty()) return
        val shifted = ArrayList<AppliedSpan>(appliedSpans.size)
        for (cs in appliedSpans) {
            if (cs.start >= consumed) {
                val newStart = cs.start - consumed
                val newEnd = cs.end - consumed
                val newTcount = (cs.tokenCountAtConfirm - consumed).coerceAtLeast(newEnd)
                shifted.add(AppliedSpan(cs.spec, newStart, newEnd, newTcount))
            }
        }
        appliedSpans.clear()
        appliedSpans.addAll(shifted)
        syncInitialPropertyFromAppliedSpans()
    }

    private fun handleForAtoms(atoms: List<String>): Char {
        atomsToHandle[atoms]?.let { return it }
        val h = HANDLE_POOL.firstOrNull { !handleToAtoms.containsKey(it) }
            ?: (0xE001 + handleToAtoms.size).toChar()
        atomsToHandle[atoms] = h
        handleToAtoms[h] = atoms
        return h
    }

    private fun ensureSelectedSchemasLoaded() {
        if (selectedSchemasLoaded) return
        selectedSchemasLoaded = true
        selectedSchemaIds.clear()
        selectedSchemaIds.addAll(AppSchemaConfig.loadSelectedSchemaIds())
    }

    fun listSchemasForEngine(eng: Long): List<Map<String?, String?>> {
        if (eng == 0L) return emptyList()
        val raw = runCatching { HkCoreNative.engineListSchemas(eng) }.getOrNull() ?: return emptyList()
        val out = ArrayList<Map<String?, String?>>(raw.size)
        for (line in raw) {
            val tab = line.indexOf('\t')
            val id = if (tab >= 0) line.substring(0, tab) else line
            val name = if (tab >= 0) line.substring(tab + 1) else id
            if (id.isNotEmpty()) {
                out.add(mapOf("schema_id" to id, "name" to name))
            }
        }
        return out
    }

    fun listSchemas(): List<Map<String?, String?>> = listSchemasForEngine(enginePtr)

    fun selectedSchemas(): List<Map<String?, String?>> {
        ensureSelectedSchemasLoaded()
        val all = listSchemas()
        if (selectedSchemaIds.isEmpty()) return all
        val byId = all.associateBy { it["schema_id"].orEmpty() }
        val filtered = selectedSchemaIds.mapNotNull { byId[it] }
        return filtered.ifEmpty { all }
    }

    fun setSelectedSchemas(ids: Array<String>?): Boolean {
        selectedSchemasLoaded = true
        selectedSchemaIds.clear()
        if (ids != null) {
            for (id in ids) {
                if (id.isNotBlank()) selectedSchemaIds.add(id)
            }
        }
        AppSchemaConfig.saveSelectedSchemaIds(selectedSchemaIds)
        return true
    }

    fun currentSchema(): String {
        val sid = lastSnapshot?.schemaId
        if (!sid.isNullOrEmpty()) {
            currentSchemaId = sid
            return sid
        }
        return currentSchemaId.ifEmpty { ".default" }
    }

    fun selectSchema(schemaId: String?): Boolean {
        val sess = sessionPtr
        if (sess == 0L || schemaId.isNullOrEmpty()) return false
        val ok = runCatching { HkCoreNative.sessionSelectSchema(sess, schemaId) }.getOrDefault(false)
        if (ok) {
            clearTokenState()
            currentSchemaId = schemaId
            tableMaxLen = -1
            tableAutoSelect = -1
            tableCompletion = -1
            applyTonePrefsForSchema(sess, schemaId)
            val snap = refreshSnapshot(DEFAULT_SNAPSHOT_LIMIT)
            val name = snap?.schemaName?.takeIf { it.isNotEmpty() } ?: schemaId
            Hkrime.handleNotification("schema", "$schemaId/$name")
        }
        return ok
    }

    fun selectPreparedSchema(prepPtr: Long, schemaId: String): Boolean {
        val sess = sessionPtr
        if (sess == 0L || prepPtr == 0L || schemaId.isEmpty()) return false
        val ok = runCatching { HkCoreNative.sessionSelectPrepared(sess, prepPtr) }.getOrDefault(false)
        if (ok) {
            clearTokenState()
            currentSchemaId = schemaId
            tableMaxLen = -1
            tableAutoSelect = -1
            tableCompletion = -1
            applyTonePrefsForSchema(sess, schemaId)
            val snap = refreshSnapshot(DEFAULT_SNAPSHOT_LIMIT)
            val name = snap?.schemaName?.takeIf { it.isNotEmpty() } ?: schemaId
            Hkrime.handleNotification("schema", "$schemaId/$name")
        }
        return ok
    }

    fun supportsSentences(): Boolean {
        val sess = sessionPtr
        if (sess == 0L) return false
        return runCatching { HkCoreNative.sessionSupportsSentences(sess) }.getOrDefault(false)
    }

    private fun isNativeFlagOption(option: String): Boolean = when (option) {
        "ascii_mode", "simplification", "traditionalization", "global_script_convert",
        "emoji_suggestion", "emoji", "global_emoji",
        "kaomoji", "global_ywz",
        "custom_phrase", "global_custom_phrase",
        "english_mix", "global_english_mix",
        "auto_space", "global_auto_space",
        "show_tone",
        "hkrime_grammar_off", "neural_lm", "neural_learning", "hkrime_neural_mandarin", "private_mode",
        -> true
        else -> false
    }

    fun setOption(option: String?, value: Boolean) {
        if (option.isNullOrEmpty()) return
        val prev = getOption(option)
        if (!isNativeFlagOption(option)) {
            uiOptions[option] = value
            if (prev != value && !Hkrime.isOnMessage()) {
                Hkrime.handleNotification("option", if (value) option else "!$option")
            }
            return
        }
        val sess = sessionPtr
        if (sess == 0L) return
        when (option) {
            "ascii_mode" -> setFlag(sess, HkCoreNative.FLAG_ASCII_MODE, value)
            "simplification" -> setFlag(sess, HkCoreNative.FLAG_TRADITIONAL, !value)
            "traditionalization", "global_script_convert" ->
                setFlag(sess, HkCoreNative.FLAG_TRADITIONAL, value)
            "emoji_suggestion", "emoji", "global_emoji" ->
                setFlag(sess, HkCoreNative.FLAG_EMOJI, value)
            "kaomoji", "global_ywz" -> setFlag(sess, HkCoreNative.FLAG_KAOMOJI, value)
            "custom_phrase", "global_custom_phrase" ->
                setFlag(sess, HkCoreNative.FLAG_CUSTOM_PHRASE, value)
            "english_mix", "global_english_mix" ->
                setFlag(sess, HkCoreNative.FLAG_ENGLISH_MIX, value)
            "auto_space", "global_auto_space" ->
                setFlag(sess, HkCoreNative.FLAG_AUTO_SPACE, value)
            "show_tone" -> setFlag(sess, HkCoreNative.FLAG_SHOW_TONE, value)
            "hkrime_grammar_off" -> setFlag(sess, HkCoreNative.FLAG_GRAMMAR, !value)
            "neural_lm" -> setFlag(sess, HkCoreNative.FLAG_NEURAL_LM, value)
            "neural_learning" -> {
                setFlag(sess, HkCoreNative.FLAG_NEURAL_LEARNING, value)
            }
            "personal_corpus" -> {
                setFlag(sess, HkCoreNative.FLAG_PERSONAL_CORPUS, value)
            }
            "hkrime_neural_mandarin" -> setFlag(sess, HkCoreNative.FLAG_NEURAL_MANDARIN, value)
            "private_mode" -> setFlag(sess, HkCoreNative.FLAG_PRIVATE_MODE, value)
        }
        refreshSnapshot(DEFAULT_SNAPSHOT_LIMIT)
        if (prev != value && !Hkrime.isOnMessage()) {
            Hkrime.handleNotification("option", if (value) option else "!$option")
        }
    }

    fun getOption(option: String?): Boolean {
        if (option.isNullOrEmpty()) return false
        if (!isNativeFlagOption(option)) {
            return uiOptions[option] ?: false
        }
        val sess = sessionPtr
        if (sess == 0L) return false
        val flags = runCatching { HkCoreNative.sessionGetFlags(sess) }.getOrDefault(0)
        return when (option) {
            "ascii_mode" -> (flags and HkCoreNative.FLAG_ASCII_MODE) != 0
            "simplification" -> (flags and HkCoreNative.FLAG_TRADITIONAL) == 0
            "traditionalization", "global_script_convert" ->
                (flags and HkCoreNative.FLAG_TRADITIONAL) != 0
            "emoji_suggestion", "emoji", "global_emoji" ->
                (flags and HkCoreNative.FLAG_EMOJI) != 0
            "kaomoji", "global_ywz" -> (flags and HkCoreNative.FLAG_KAOMOJI) != 0
            "custom_phrase", "global_custom_phrase" ->
                (flags and HkCoreNative.FLAG_CUSTOM_PHRASE) != 0
            "english_mix", "global_english_mix" ->
                (flags and HkCoreNative.FLAG_ENGLISH_MIX) != 0
            "auto_space", "global_auto_space" ->
                (flags and HkCoreNative.FLAG_AUTO_SPACE) != 0
            "show_tone" -> (flags and HkCoreNative.FLAG_SHOW_TONE) != 0
            "hkrime_grammar_off" -> (flags and HkCoreNative.FLAG_GRAMMAR) == 0
            "neural_lm" -> (flags and HkCoreNative.FLAG_NEURAL_LM) != 0
            "neural_learning" -> (flags and HkCoreNative.FLAG_NEURAL_LEARNING) != 0
            "hkrime_neural_mandarin" -> (flags and HkCoreNative.FLAG_NEURAL_MANDARIN) != 0
            "private_mode" -> (flags and HkCoreNative.FLAG_PRIVATE_MODE) != 0
            else -> false
        }
    }

    private fun setFlag(sess: Long, bit: Int, enabled: Boolean) {
        HkCoreNative.sessionSetFlags(sess, bit, if (enabled) bit else 0)
    }

    fun setProperty(prop: String?, value: String?) {
        if (prop.isNullOrEmpty()) return
        val prev = properties[prop].orEmpty()
        val next = value.orEmpty()
        if (next.isEmpty()) properties.remove(prop) else properties[prop] = next
        if (prop == "hkrime_initial" && prev != next && sessionPtr != 0L && tokenHandles.isNotEmpty()) {
            setTokenInput(tokenHandles.toString())
        }
    }

    fun getProperty(prop: String?): String? = if (prop == null) null else properties[prop]

    fun processKey(keycode: Int, mask: Int): Boolean {
        val sess = sessionPtr
        if (sess == 0L) return false
        // Handle hardware keyboard candidate pagination locally over the atomic snapshot
        if ((mask and MOD_RELEASE) == 0) {
            val snap = lastSnapshot
            if (snap != null && snap.isComposing && snap.size > 0) {
                if (keycode == HkCoreNative.KEY_PAGE_DOWN || keycode == '='.code) {
                    val nextStart = (pageNo + 1) * pageSize
                    if (nextStart < snap.size || snap.hasMore) {
                        val wantLimit = ((pageNo + 2) * pageSize).coerceAtLeast(DEFAULT_SNAPSHOT_LIMIT)
                        val refreshed = if (nextStart >= snap.size) refreshSnapshot(wantLimit) else snap
                        if (refreshed != null && nextStart < refreshed.size) {
                            pageNo++
                        }
                        return true
                    }
                } else if (keycode == HkCoreNative.KEY_PAGE_UP || keycode == '-'.code) {
                    if (pageNo > 0) {
                        pageNo--
                        return true
                    }
                }
            }
        }

        val hadTokenHandles = tokenHandles.isNotEmpty()
        val consumed = runCatching { HkCoreNative.sessionKeyEvent(sess, keycode, mask) }
            .getOrDefault(false)
        if (consumed) {
            learningVersion.incrementAndGet()
            pageNo = 0
            if (hadTokenHandles) {
                when (keycode) {
                    HkCoreNative.KEY_BACKSPACE -> {
                        lastSnapshotTokens = ""
                        if (appliedSpans.isNotEmpty() &&
                            tokenHandles.length <= appliedSpans.last().tokenCountAtConfirm
                        ) {
                            appliedSpans.removeLast()
                            syncInitialPropertyFromAppliedSpans()
                        } else if (tokenHandles.isNotEmpty()) {
                            tokenHandles.deleteCharAt(tokenHandles.length - 1)
                            while (appliedSpans.isNotEmpty() &&
                                appliedSpans.last().end > tokenHandles.length
                            ) {
                                appliedSpans.removeLast()
                            }
                            syncInitialPropertyFromAppliedSpans()
                        }
                        if (tokenHandles.isEmpty()) {
                            refreshSnapshot(1)
                        }
                    }
                    HkCoreNative.KEY_ESCAPE -> {
                        clearTokenState()
                        refreshSnapshot(1)
                    }
                    '\''.code -> {
                        lastSnapshotTokens = ""
                        if (tokenHandles.isNotEmpty() && tokenHandles.last() != '\'') {
                            tokenHandles.append('\'')
                        }
                    }
                    else -> {
                        // Never trigger a synchronous 64-candidate decode on the main thread while
                        // multi-key token handles are active; MultiKeyController refreshes async.
                    }
                }
                return true
            }
            val snap = refreshSnapshot(DEFAULT_SNAPSHOT_LIMIT)
            if (snap == null || !snap.isComposing) {
                clearTokenState()
            }
        }
        return consumed
    }

    fun simulateKeySequence(seq: String?): Boolean {
        val sess = sessionPtr
        if (sess == 0L || seq.isNullOrEmpty()) return false
        if (seq == "'" && tokenHandles.isNotEmpty()) {
            val ok = runCatching { HkCoreNative.sessionKeyEvent(sess, '\''.code, 0) }
                .getOrDefault(false)
            if (ok) {
                pageNo = 0
                lastSnapshotTokens = ""
                if (tokenHandles.last() != '\'') {
                    tokenHandles.append('\'')
                }
            }
            return ok
        }
        clearTokenState()
        var any = false
        for (ch in seq) {
            if (HkCoreNative.sessionKeyEvent(sess, ch.code, 0)) any = true
        }
        refreshSnapshot(DEFAULT_SNAPSHOT_LIMIT)
        return any
    }

    fun pushTokenKey(tokens: Array<String>?): Boolean {
        val sess = sessionPtr
        if (sess == 0L || tokens.isNullOrEmpty()) return false
        val clean = tokens.map { it.trim() }.filter { it.isNotEmpty() }
        if (clean.isEmpty()) return false
        val ok = runCatching { HkCoreNative.sessionPushTokens(sess, clean.toTypedArray()) }
            .getOrDefault(false)
        if (ok) {
            pageNo = 0
            lastSnapshotTokens = ""
            tokenHandles.append(handleForAtoms(clean))
            // Do NOT call refreshSnapshot(64) synchronously on the UI thread: MultiKeyController
            // decodes asynchronously via enumerateCandidatesRows() immediately after key dispatch.
        }
        return ok
    }

    fun pushUnit(unit: String): Boolean {
        val sess = sessionPtr
        if (sess == 0L || unit.isEmpty()) return false
        val ok = runCatching { HkCoreNative.sessionPushUnit(sess, unit) }.getOrDefault(false)
        if (ok) {
            pageNo = 0
            refreshSnapshot(DEFAULT_SNAPSHOT_LIMIT)
        }
        return ok
    }

    fun transformLast(): Boolean {
        val sess = sessionPtr
        if (sess == 0L) return false
        val ok = runCatching { HkCoreNative.sessionTransformLast(sess) }.getOrDefault(false)
        if (ok) {
            pageNo = 0
            refreshSnapshot(DEFAULT_SNAPSHOT_LIMIT)
        }
        return ok
    }

    internal data class PlannedConfirm(
        val spec: String,
        val start: Int,
        val end: Int,
        val spanLen: Int,
    )

    internal fun planChronologicalConfirms(
        planned: List<Char>,
        rawConstraint: String,
        matchSpan: (List<Char>, Int, String) -> Int,
    ): List<PlannedConfirm> {
        val raw = rawConstraint.trim()
        if (raw.isEmpty() || planned.isEmpty()) return emptyList()
        val out = ArrayList<PlannedConfirm>()
        var offset = 0
        for (part in raw.split(' ')) {
            while (offset < planned.size && planned[offset] == '\'') offset++
            if (part.length < 2 || offset >= planned.size) continue
            val kind = part[0]
            val reading = part.substring(1)
            if (reading.isEmpty()) continue
            val spanLen = if (kind == '~') 1 else matchSpan(planned, offset, reading)
            if (spanLen > 0 && offset + spanLen <= planned.size) {
                out.add(PlannedConfirm("$kind$reading", offset, offset + spanLen, spanLen))
                offset += spanLen
                while (offset < planned.size && planned[offset] == '\'') offset++
            } else {
                break
            }
        }
        return out
    }

    fun setTokenInput(handles: String?): Boolean {
        val sess = sessionPtr
        if (sess == 0L) return false
        HkCoreNative.sessionReset(sess)
        clearTokenState()
        if (handles.isNullOrEmpty()) {
            refreshSnapshot(1)
            return true
        }
        val planned = ArrayList<Char>(handles.length)
        val fallbackChars = ArrayList<Char>()
        for (h in handles) {
            if (h.isWhitespace()) continue
            if (h == '\'') {
                if (planned.isNotEmpty()) {
                    if (planned.last() != '\'') planned.add('\'')
                } else {
                    fallbackChars.add('\'')
                }
            } else if (handleToAtoms.containsKey(h)) {
                planned.add(h)
            } else {
                fallbackChars.add(h)
            }
        }
        if (planned.isEmpty()) {
            var anyFallback = false
            for (ch in fallbackChars) {
                if (HkCoreNative.sessionKeyEvent(sess, ch.code, 0)) anyFallback = true
            }
            return anyFallback
        }
        val plannedConfirms = planChronologicalConfirms(
            planned,
            properties["hkrime_initial"].orEmpty(),
        ) { p, off, r -> matchTokenSpan(p, off, r) }
        var ok = false
        var confirmIdx = 0
        for (h in planned) {
            val pushedOk = if (h == '\'') {
                HkCoreNative.sessionPushTokens(sess, arrayOf("'"))
            } else {
                val atoms = handleToAtoms[h]
                atoms != null && HkCoreNative.sessionPushTokens(sess, atoms.toTypedArray())
            }
            if (!pushedOk) {
                confirmIdx = plannedConfirms.size
                continue
            }
            tokenHandles.append(h)
            ok = true
            val curLen = tokenHandles.length
            while (confirmIdx < plannedConfirms.size && plannedConfirms[confirmIdx].end == curLen) {
                val pc = plannedConfirms[confirmIdx]
                if (HkCoreNative.sessionConfirmSpan(sess, pc.spec, pc.spanLen)) {
                    appliedSpans.add(AppliedSpan(pc.spec, pc.start, pc.end, curLen))
                    confirmIdx++
                } else {
                    confirmIdx = plannedConfirms.size
                    break
                }
            }
        }
        // Do NOT call refreshSnapshot(64) here: MultiKeyController decodes asynchronously
        // via enumerateCandidatesRows() right after restoring token input.
        return ok
    }

    private fun matchTokenSpan(pushed: List<Char>, start: Int, reading: String): Int {
        val target = reading.lowercase()
        if (target.isEmpty() || start >= pushed.size) return 0
        val spec = PhonologySpec.active

        fun matchForward(idx: Int, rPos: Int): Int {
            if (rPos == target.length) return idx - start
            if (idx >= pushed.size || pushed[idx] == '\'') return 0
            val atoms = handleToAtoms[pushed[idx]] ?: return 0
            val ordered = if (atoms.size > 1) atoms.sortedByDescending { it.length } else atoms
            for (atom in ordered) {
                if (atom.isEmpty()) continue
                if (rPos > 0 && spec.isInitialOnlyToken(atom)) continue
                if (target.startsWith(atom, startIndex = rPos)) {
                    val found = matchForward(idx + 1, rPos + atom.length)
                    if (found > 0) return found
                }
            }
            return 0
        }

        return matchForward(start, 0)
    }

    fun tokenBindingsPacked(): String {
        if (handleToAtoms.isEmpty()) return ""
        val sb = StringBuilder()
        for ((h, atoms) in handleToAtoms) {
            sb.append(h)
            for (a in atoms) {
                sb.append('\u0001').append(a)
            }
            sb.append('\u0002')
        }
        return sb.toString()
    }

    fun confirmSpan(token: String?, spanLen: Int): Boolean {
        val sess = sessionPtr
        if (sess == 0L || token.isNullOrEmpty() || spanLen < 0) return false
        val ok = runCatching { HkCoreNative.sessionConfirmSpan(sess, token, spanLen) }
            .getOrDefault(false)
        if (ok) {
            pageNo = 0
            if (spanLen == 0) {
                if (appliedSpans.isNotEmpty()) {
                    val last = appliedSpans.removeLast()
                    appliedSpans.add(AppliedSpan(token, last.start, last.end, last.tokenCountAtConfirm))
                    syncInitialPropertyFromAppliedSpans()
                }
            } else {
                var start = appliedSpans.lastOrNull()?.end ?: 0
                while (start < tokenHandles.length && tokenHandles[start] == '\'') start++
                appliedSpans.add(AppliedSpan(token, start, start + spanLen, tokenHandles.length))
                syncInitialPropertyFromAppliedSpans()
            }
        }
        return ok
    }

    fun selectCandidate(globalIndex: Int): Boolean {
        val sess = sessionPtr
        if (sess == 0L || globalIndex < 0) return false
        val prev = lastSnapshot
        val consumed = if (prev != null && globalIndex < prev.size) prev.consumedEnds[globalIndex] else 0
        val ok = runCatching { HkCoreNative.sessionSelectCandidate(sess, globalIndex) }
            .getOrDefault(false)
        if (ok) {
            learningVersion.incrementAndGet()
            pageNo = 0
            if (tokenHandles.isNotEmpty() && consumed > 0) {
                if (consumed >= tokenHandles.length) {
                    clearTokenState()
                    properties.remove("hkrime_initial")
                } else {
                    tokenHandles.delete(0, consumed)
                    shiftAppliedSpans(consumed)
                }
            }
            val snap = refreshSnapshot(DEFAULT_SNAPSHOT_LIMIT)
            if (snap != null && !snap.isComposing) {
                clearTokenState()
                properties.remove("hkrime_initial")
            }
        }
        return ok
    }

    fun selectCandidateOnCurrentPage(pageIndex: Int): Boolean =
        if (pageIndex < 0) false else selectCandidate(pageNo * pageSize + pageIndex)

    /**
     * 鎖定當前 Top-1 的前 [syllableCount] 個音節作為局部糾錯前綴，
     * 剩餘音節立即置於候選條與左側音節欄首位供重選；按退格鍵可無損撤銷。
     */
    fun lockPrefixSyllables(syllableCount: Int): Boolean {
        val sess = sessionPtr
        if (sess == 0L || syllableCount <= 0) return false
        val ok = runCatching { HkCoreNative.sessionLockPrefixSyllables(sess, syllableCount) }
            .getOrDefault(false)
        if (ok) {
            pageNo = 0
            val snap = refreshSnapshot(DEFAULT_SNAPSHOT_LIMIT)
            if (snap != null && tokenHandles.isNotEmpty()) {
                val rem = snap.rawInput.length
                if (rem <= 0) {
                    clearTokenState()
                    properties.remove("hkrime_initial")
                } else if (rem < tokenHandles.length) {
                    val consumed = tokenHandles.length - rem
                    tokenHandles.delete(0, consumed)
                    shiftAppliedSpans(consumed)
                }
            }
        }
        return ok
    }

    fun commitComposition(): Boolean {
        val sess = sessionPtr
        if (sess == 0L) return false
        val snap = lastSnapshot ?: refreshSnapshot(DEFAULT_SNAPSHOT_LIMIT)
        if (snap == null || !snap.isComposing) return false
        val ok = if (snap.size > 0) {
            HkCoreNative.sessionSelectCandidate(sess, 0)
        } else {
            HkCoreNative.sessionKeyEvent(sess, HkCoreNative.KEY_RETURN, 0)
        }
        if (ok) learningVersion.incrementAndGet()
        clearTokenState()
        refreshSnapshot(1)
        return ok
    }

    fun clearComposition() {
        val sess = sessionPtr
        if (sess == 0L) return
        clearTokenState()
        HkCoreNative.sessionReset(sess)
        refreshSnapshot(1)
    }

    fun onEditorBoundary() {
        val sess = sessionPtr
        if (sess == 0L) return
        clearTokenState()
        HkCoreNative.sessionEditorBoundary(sess)
        refreshSnapshot(1)
    }

    fun querySyllableChars(syllable: String?, limit: Int): Array<String> {
        val sess = sessionPtr
        if (sess == 0L || syllable.isNullOrEmpty() || limit <= 0) return emptyArray()
        return runCatching { HkCoreNative.sessionQuerySyllableChars(sess, syllable, limit) }
            .getOrDefault(emptyArray())
    }

    fun candidatePreedit(index: Int, previewMode: Boolean = false): String {
        val sess = sessionPtr
        if (sess == 0L || index < 0) return ""
        return runCatching { HkCoreNative.sessionCandidatePreedit(sess, index, previewMode) }
            .getOrDefault("")
    }

    data class NativeSidebarSyllable(
        val reading: String,
        val consumedEnd: Int,
        val isInitialOnly: Boolean,
    )

    fun querySidebarSyllables(limit: Int = 32): List<NativeSidebarSyllable> {
        val sess = sessionPtr
        if (sess == 0L || limit <= 0) return emptyList()
        val raw = runCatching { HkCoreNative.sessionSidebarSyllables(sess, limit) }
            .getOrDefault(emptyArray())
        if (raw.isEmpty()) return emptyList()
        val out = ArrayList<NativeSidebarSyllable>(raw.size)
        for (entry in raw) {
            val parts = entry.split('\t')
            if (parts.size >= 3 && parts[0].isNotEmpty()) {
                val end = parts[1].toIntOrNull() ?: continue
                out.add(NativeSidebarSyllable(parts[0], end, parts[2] == "1"))
            }
        }
        return out
    }

    fun queryTextReading(utf8Text: String?): String {
        val sess = sessionPtr
        if (sess == 0L || utf8Text.isNullOrEmpty()) return ""
        return runCatching { HkCoreNative.sessionQueryTextReading(sess, utf8Text) }
            .getOrDefault("")
    }

    fun scoreText(utf8Text: String?): Float {
        val sess = sessionPtr
        if (sess == 0L || utf8Text.isNullOrEmpty()) return 0f
        return runCatching { HkCoreNative.sessionScoreText(sess, utf8Text) }
            .getOrDefault(0f)
    }

    fun refreshSnapshot(maxCandidates: Int = DEFAULT_SNAPSHOT_LIMIT): HkSnapshotData? {
        val sess = sessionPtr
        if (sess == 0L) return null
        assertNotHeavyDecodeOnMainThread(maxCandidates, tokenHandles.isNotEmpty())
        val t0 = System.nanoTime()
        val snap = runCatching { HkCoreNative.sessionSnapshot(sess, maxCandidates) }
            .onFailure { Timber.e(it, "HkCoreEngineAdapter: sessionSnapshot failed") }
            .getOrNull()
        val elapsedMs = (System.nanoTime() - t0) / 1e6
        if (elapsedMs > 8.0 && isOnMainThread()) {
            Timber.e("HkCoreEngineAdapter: slow main-thread sessionSnapshot(max=%d) took %.1fms", maxCandidates, elapsedMs)
        }
        if (snap != null) {
            lastSnapshot = snap
            lastSnapshotTokens = tokenHandles.toString()
            if (snap.schemaId.isNotEmpty()) currentSchemaId = snap.schemaId
            if (snap.commitText.isNotEmpty()) {
                // Punctuation and raw key commits can retain the previous transaction.
                // Only a newly observed id may be attached to this editor insertion.
                val token = HkCoreNative.sessionLastTransaction(sess)
                if (token != observedTransaction) {
                    pendingTransaction = token
                    observedTransaction = token
                }
                pendingCommit += snap.commitText
            }
            if (!snap.isComposing) {
                clearTokenState()
            }
        }
        return snap
    }

    fun consumeCommit(out: Hkrime.HkrimeCommit?): Boolean {
        if (pendingCommit.isEmpty()) return false
        if (out != null) {
            out.transaction = pendingTransaction
            out.text = pendingCommit
            out.data_size = pendingCommit.length
        }
        pendingCommit = ""
        pendingTransaction = 0L
        return true
    }

    fun fillContext(out: Hkrime.HkrimeContext?): Boolean {
        val snap = lastSnapshot ?: refreshSnapshot(DEFAULT_SNAPSHOT_LIMIT) ?: return false
        if (out == null) return true
        // pushTokenKey/setTokenInput 後異步快照尚未落地時，tokenHandles 已領先 lastSnapshot，
        // 絕不能把上一鍵的舊候選讀音（engineComment）與新鍵碼混拼給 PreeditPresentation，否則會閃現錯誤音節切分。
        val currentTokens = if (tokenHandles.isNotEmpty()) tokenHandles.toString() else ""
        val tokensStale = currentTokens.isNotEmpty() && currentTokens != lastSnapshotTokens
        val preedit = if (tokensStale) currentTokens else snap.preedit
        val preBytes = preedit.toByteArray(Charsets.UTF_8)
        out.composition = Hkrime.HkrimeComposition().apply {
            this.preedit = preedit
            this.bytes = preBytes
            this.length = preBytes.size
            this.cursor_pos = if (tokensStale) preBytes.size else snap.caretPos.coerceIn(0, preBytes.size)
            this.sel_start = if (!tokensStale && tokenHandles.isEmpty() && snap.confirmedEnd > 0) {
                snap.confirmedEnd.coerceIn(0, preBytes.size)
            } else {
                0
            }
            this.sel_end = preBytes.size
        }
        out.commit_text_preview = if (!tokensStale && snap.size > 0) snap.displayTexts[0] else ""
        val start = if (tokensStale) 0 else (pageNo * pageSize).coerceAtMost(snap.size)
        val end = if (tokensStale) 0 else (start + pageSize).coerceAtMost(snap.size)
        val pageCount = (end - start).coerceAtLeast(0)
        val hasGloss = com.hazukieq.hkrime.core.AppSchemaConfig.schemaHasGloss(currentSchemaId)
        val useDisplayComment = supportsSentences() || hasGloss
        val cands = Array(pageCount) { offset ->
            val i = start + offset
            Hkrime.HkrimeCandidate().apply {
                text = snap.displayTexts[i]
                comment = if (hasGloss) {
                    snap.comments[i]
                } else if (useDisplayComment && snap.comments[i].isNotEmpty()) {
                    snap.comments[i]
                } else {
                    snap.readings[i].ifEmpty { snap.comments[i] }
                }
                val isAssoc = snap.kinds[i] == HkCoreNative.CAND_EMOJI ||
                    snap.kinds[i] == HkCoreNative.CAND_KAOMOJI
                opencc_modified = isAssoc
            }
        }
        val effectivePageSize = pageSize.coerceIn(3, 9)
        out.select_labels = Array(effectivePageSize) { i -> (i + 1).toString() }
        out.menu = Hkrime.HkrimeMenu().apply {
            page_size = effectivePageSize
            page_no = pageNo
            is_last_page = (end >= snap.size) && !snap.hasMore
            highlighted_candidate_index = 0
            num_candidates = pageCount
            candidates = cands
            select_keys = "123456789".take(effectivePageSize)
        }
        return true
    }

    fun fillStatus(out: Hkrime.HkrimeStatus?): Boolean {
        val snap = lastSnapshot ?: refreshSnapshot(DEFAULT_SNAPSHOT_LIMIT) ?: return false
        if (out == null) return true
        val flags = if (sessionPtr != 0L) HkCoreNative.sessionGetFlags(sessionPtr) else 0
        val trad = (flags and HkCoreNative.FLAG_TRADITIONAL) != 0
        out.schema_id = snap.schemaId
        out.schema_name = snap.schemaName
        out.is_disabled = false
        out.is_composing = tokenHandles.isNotEmpty() || snap.isComposing
        out.is_ascii_mode = snap.isAsciiMode
        out.is_full_shape = false
        out.is_simplified = !trad
        out.is_traditional = trad
        out.is_ascii_punct = snap.isAsciiMode
        return true
    }

    fun enumerateCandidatesRows(maxCount: Int): List<Array<String>> {
        val snap = refreshSnapshot(maxCount.coerceAtLeast(1)) ?: return emptyList()
        val n = snap.size
        val rows = ArrayList<Array<String>>(n)
        val hasGloss = com.hazukieq.hkrime.core.AppSchemaConfig.schemaHasGloss(currentSchemaId)
        val useDisplayComment = supportsSentences() || hasGloss
        val rawHandles = if (tokenHandles.isNotEmpty()) tokenHandles.toString() else ""
        for (i in 0 until n) {
            // 12 鍵內部 token handle（如 HDAHFJ）絕不應裸露為候選字給用戶。
            if (rawHandles.isNotEmpty() && snap.displayTexts[i] == rawHandles) {
                continue
            }
            val kindName = when (snap.kinds[i]) {
                HkCoreNative.CAND_SENTENCE -> "sentence"
                HkCoreNative.CAND_PHRASE -> "phrase"
                HkCoreNative.CAND_CHAR -> "char"
                HkCoreNative.CAND_CUSTOM_PHRASE -> "user_phrase"
                HkCoreNative.CAND_EMOJI -> "emoji"
                HkCoreNative.CAND_KAOMOJI -> "kaomoji"
                else -> "phrase"
            }
            val rawReading = snap.readings[i].ifEmpty { snap.comments[i] }
            val displayComment = if (hasGloss) {
                snap.comments[i]
            } else if (useDisplayComment && snap.comments[i].isNotEmpty()) {
                snap.comments[i]
            } else {
                rawReading
            }
            val isAssoc = snap.kinds[i] == HkCoreNative.CAND_EMOJI ||
                snap.kinds[i] == HkCoreNative.CAND_KAOMOJI
            val modified = if (isAssoc) "1" else "0"
            val isUser = if (snap.kinds[i] == HkCoreNative.CAND_CUSTOM_PHRASE) "1" else "0"
            rows.add(
                arrayOf(
                    snap.displayTexts[i],            // 0: text
                    displayComment,                  // 1: display comment (e.g. lü)
                    "0",                             // 2: start
                    snap.consumedEnds[i].toString(), // 3: end
                    rawReading,                      // 4: sourceComment (raw ASCII reading for learning/matching)
                    i.toString(),                    // 5: engine index
                    modified,                        // 6: script converted flag
                    "",                              // 7: vertices (optional)
                    isUser,                          // 8: isUserPhrase
                    kindName,                        // 9: sourceType
                ),
            )
        }
        return rows
    }

    fun rawInput(): String =
        if (tokenHandles.isNotEmpty()) tokenHandles.toString() else lastSnapshot?.rawInput.orEmpty()

    fun caretPos(): Int =
        if (tokenHandles.isNotEmpty()) tokenHandles.length else (lastSnapshot?.caretPos ?: 0)

    fun phonologySpecJson(): String =
        AppSchemaConfig.phonologySpecJson(currentSchema(), userDirPath, dataDirPath)

    fun recordSelection(fields: Array<String>, skipped: String, reading: String): Long {
        if (sessionPtr == 0L) return 0L
        val token = HkCoreNative.sessionRecordSelection(sessionPtr, fields, skipped, reading)
        observedTransaction = token
        if (token != 0L) learningVersion.incrementAndGet()
        return token
    }

    fun undoTransaction(token: Long): Boolean {
        if (sessionPtr == 0L || token == 0L || !HkCoreNative.sessionUndoTransaction(sessionPtr, token)) return false
        learningVersion.incrementAndGet()
        return true
    }

    fun recordCommit(rawText: String, reading: String) {
        val sess = sessionPtr
        if (sess == 0L || rawText.isEmpty()) return
        learningVersion.incrementAndGet()
        runCatching {
            HkCoreNative.sessionRecordCommit(sess, rawText, reading)
            observedTransaction = HkCoreNative.sessionLastTransaction(sess)
        }
    }

    fun learnPhrase(rawText: String, reading: String) {
        val sess = sessionPtr
        if (sess == 0L || rawText.isEmpty() || reading.isBlank()) return
        learningVersion.incrementAndGet()
        runCatching { HkCoreNative.sessionLearnPhrase(sess, rawText, reading) }
    }

    fun recordCorrection(winnerText: String, loserText: String) {
        val sess = sessionPtr
        if (sess == 0L || winnerText.isEmpty() || loserText.isEmpty() || winnerText == loserText) return
        learningVersion.incrementAndGet()
        runCatching { HkCoreNative.sessionRecordCorrection(sess, winnerText, loserText) }
    }

    fun setFuzzyRules(spec: String) {
        val clean = spec.trim()
        val prev = activeFuzzyRules
        activeFuzzyRules = clean
        val sess = sessionPtr
        if (sess == 0L) return
        runCatching { HkCoreNative.sessionSetFuzzyRules(sess, clean) }
        if (prev != clean) {
            refreshSnapshot(DEFAULT_SNAPSHOT_LIMIT)
            if (!Hkrime.isOnMessage()) {
                Hkrime.handleNotification("option", "fuzzy_rules")
            }
        }
    }

    fun setToneTrigger(trigger: String) {
        val sess = sessionPtr
        if (sess == 0L) return
        val ch = when {
            trigger.equals("tab", ignoreCase = true) -> '\t'.code
            trigger.length == 1 -> trigger[0].code
            else -> 0
        }
        runCatching { HkCoreNative.sessionSetToneTrigger(sess, ch) }
    }

    fun setToneDisplayMode(mode: String) {
        val sess = sessionPtr
        if (sess == 0L) return
        runCatching { HkCoreNative.sessionSetToneDisplayMode(sess, mode.trim()) }
        refreshSnapshot(DEFAULT_SNAPSHOT_LIMIT)
    }

    fun setGlossMode(mode: String) {
        val sess = sessionPtr
        if (sess == 0L) return
        runCatching { HkCoreNative.sessionSetGlossMode(sess, mode.trim()) }
        refreshSnapshot(DEFAULT_SNAPSHOT_LIMIT)
    }

    fun isAwaitingTone(): Boolean {
        val sess = sessionPtr
        if (sess == 0L) return false
        return runCatching { HkCoreNative.sessionIsAwaitingTone(sess) }.getOrDefault(false)
    }

    fun setTableOptions(maxLength: Int, autoSelect: Int, completion: Int): Boolean {
        val sess = sessionPtr
        if (sess == 0L) return false
        val ok = runCatching { HkCoreNative.sessionSetTableOptions(sess, maxLength, autoSelect, completion) }
            .getOrDefault(false)
        if (ok) {
            tableMaxLen = maxLength
            tableAutoSelect = autoSelect
            tableCompletion = completion
            refreshSnapshot(DEFAULT_SNAPSHOT_LIMIT)
        }
        return ok
    }

    fun schemaGetValue(schemaId: String?, key: String?): Any? =
        AppSchemaConfig.getSchemaValue(schemaId, key, userDirPath, dataDirPath)

    fun modifierByName(name: String?): Int = when (name) {
        "Shift", "Shift_L", "Shift_R" -> MOD_SHIFT
        "Lock", "Caps_Lock" -> MOD_CAPS
        "Control", "Control_L", "Control_R" -> MOD_CTRL
        "Alt", "Alt_L", "Alt_R", "Mod1" -> MOD_ALT
        "Super", "Super_L", "Super_R", "Mod4" -> MOD_SUPER
        "Meta", "Meta_L", "Meta_R" -> MOD_ALT
        "Release" -> MOD_RELEASE
        else -> 0
    }

    fun keycodeByName(name: String?): Int {
        if (name.isNullOrEmpty()) return 0
        if (name.length == 1) return name[0].code
        return when (name) {
            "BackSpace" -> HkCoreNative.KEY_BACKSPACE
            "Tab" -> HkCoreNative.KEY_TAB
            "Return", "KP_Enter" -> HkCoreNative.KEY_RETURN
            "Escape" -> HkCoreNative.KEY_ESCAPE
            "space" -> 0x20
            "Left" -> HkCoreNative.KEY_LEFT
            "Up" -> HkCoreNative.KEY_UP
            "Right" -> HkCoreNative.KEY_RIGHT
            "Down" -> HkCoreNative.KEY_DOWN
            "Page_Up", "Prior" -> HkCoreNative.KEY_PAGE_UP
            "Page_Down", "Next" -> HkCoreNative.KEY_PAGE_DOWN
            "Shift_L" -> 0xffe1
            "Shift_R" -> 0xffe2
            "Control_L" -> 0xffe3
            "Control_R" -> 0xffe4
            "Caps_Lock" -> 0xffe5
            "Alt_L" -> 0xffe9
            "Alt_R" -> 0xffea
            "apostrophe" -> '\''.code
            "minus" -> '-'.code
            "equal" -> '='.code
            "comma" -> ','.code
            "period" -> '.'.code
            "slash" -> '/'.code
            "semicolon" -> ';'.code
            "bracketleft" -> '['.code
            "bracketright" -> ']'.code
            "braceleft" -> '{'.code
            "braceright" -> '}'.code
            "VoidSymbol" -> 0xffffff
            else -> 0
        }
    }
}
