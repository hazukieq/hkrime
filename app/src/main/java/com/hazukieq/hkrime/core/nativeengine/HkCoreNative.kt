package com.hazukieq.hkrime.core.nativeengine

/**
 * Atomic Structure-of-Arrays (SoA) snapshot returned by [HkCoreNative.sessionSnapshot]
 * in a single JNI round-trip. Avoids per-candidate object allocations on hot keystrokes.
 */
class HkSnapshotData(
    val isComposing: Boolean,
    val isAsciiMode: Boolean,
    val schemaId: String,
    val schemaName: String,
    val rawInput: String,
    val preedit: String,
    val caretPos: Int,
    val confirmedEnd: Int,
    val commitText: String,
    val hasMore: Boolean,
    val rawTexts: Array<String>,
    val displayTexts: Array<String>,
    val readings: Array<String>,
    val comments: Array<String>,
    val consumedEnds: IntArray,
    val kinds: ByteArray,
    val scores: FloatArray,
) {
    val size: Int get() = rawTexts.size
}

/**
 * Zero-dependency JNI contract mirroring `hkrime-core/include/hkrime/core_c_api.h` 1:1.
 * Backed by `libhkrime_jni.so`.
 */
object HkCoreNative {
    const val FLAG_ASCII_MODE = 1 shl 0
    const val FLAG_TRADITIONAL = 1 shl 1
    const val FLAG_EMOJI = 1 shl 2
    const val FLAG_KAOMOJI = 1 shl 3
    const val FLAG_CUSTOM_PHRASE = 1 shl 4
    const val FLAG_GRAMMAR = 1 shl 5
    const val FLAG_NEURAL_LM = 1 shl 6
    const val FLAG_PRIVATE_MODE = 1 shl 7
    const val FLAG_NEURAL_LEARNING = 1 shl 8
    const val FLAG_NEURAL_MANDARIN = 1 shl 9
    const val FLAG_PERSONAL_CORPUS = 1 shl 10
    const val FLAG_ENGLISH_MIX = 1 shl 11
    const val FLAG_SHOW_TONE = 1 shl 12
    const val FLAG_AUTO_SPACE = 1 shl 13

    const val CAND_SENTENCE: Byte = 0
    const val CAND_PHRASE: Byte = 1
    const val CAND_CHAR: Byte = 2
    const val CAND_CUSTOM_PHRASE: Byte = 3
    const val CAND_EMOJI: Byte = 4
    const val CAND_KAOMOJI: Byte = 5

    const val KEY_BACKSPACE = 0xff08
    const val KEY_TAB = 0xff09
    const val KEY_RETURN = 0xff0d
    const val KEY_ESCAPE = 0xff1b
    const val KEY_LEFT = 0xff51
    const val KEY_UP = 0xff52
    const val KEY_RIGHT = 0xff53
    const val KEY_DOWN = 0xff54
    const val KEY_PAGE_UP = 0xff55
    const val KEY_PAGE_DOWN = 0xff56

    init {
        System.loadLibrary("hkrime_jni")
    }

    @JvmStatic external fun setLogLevel(minLevel: Int)

    @JvmStatic external fun engineCreate(dataDir: String, userDir: String): Long
    @JvmStatic external fun engineDestroy(enginePtr: Long)
    @JvmStatic external fun engineDeploy(enginePtr: Long, forceRebuild: Boolean): Boolean
    @JvmStatic external fun prepareDictionaries(
        dataDir: String,
        userDir: String,
        forceRebuild: Boolean,
    ): Boolean
    @JvmStatic external fun engineOpenPrepared(enginePtr: Long, initialSchema: String?): Boolean
    @JvmStatic external fun engineSetIdleEviction(
        enginePtr: Long,
        enabled: Boolean,
        maxIdleSchemas: Int,
        idleTtlMs: Long,
    )
    @JvmStatic external fun engineTrimIdle(enginePtr: Long, forceAll: Boolean): LongArray
    @JvmStatic external fun engineResourceStats(enginePtr: Long): LongArray
    @JvmStatic external fun engineIsSchemaWarm(enginePtr: Long, schemaId: String): Boolean
    @JvmStatic external fun prepareSchemaReadOnly(
        dataDir: String,
        userDir: String,
        schemaId: String,
    ): Long
    @JvmStatic external fun preparedSchemaDestroy(prepPtr: Long)
    @JvmStatic external fun sessionCreatePrepared(enginePtr: Long, prepPtr: Long): Long
    @JvmStatic external fun sessionSelectPrepared(sessionPtr: Long, prepPtr: Long): Boolean
    @JvmStatic external fun engineFlush(enginePtr: Long): Boolean
    @JvmStatic external fun engineSyncDir(enginePtr: Long, syncDir: String, deviceId: String): Boolean
    @JvmStatic external fun engineListSchemas(enginePtr: Long): Array<String>

    @JvmStatic external fun sessionCreate(enginePtr: Long, schemaId: String?): Long
    @JvmStatic external fun sessionDestroy(sessionPtr: Long)
    @JvmStatic external fun sessionSelectSchema(sessionPtr: Long, schemaId: String): Boolean
    @JvmStatic external fun sessionSupportsSentences(sessionPtr: Long): Boolean
    @JvmStatic external fun sessionSetTableOptions(
        sessionPtr: Long,
        maxLength: Int,
        autoSelect: Int,
        completion: Int,
    ): Boolean
    @JvmStatic external fun sessionSetFlags(sessionPtr: Long, mask: Int, value: Int)
    @JvmStatic external fun sessionGetFlags(sessionPtr: Long): Int

    @JvmStatic external fun sessionKeyEvent(sessionPtr: Long, keyval: Int, modifiers: Int): Boolean
    @JvmStatic external fun sessionPushTokens(sessionPtr: Long, atoms: Array<String>): Boolean
    @JvmStatic external fun sessionPushUnit(sessionPtr: Long, unit: String): Boolean
    @JvmStatic external fun sessionTransformLast(sessionPtr: Long): Boolean
    @JvmStatic external fun sessionConfirmSpan(sessionPtr: Long, token: String, spanLen: Int): Boolean
    @JvmStatic external fun sessionSelectCandidate(sessionPtr: Long, index: Int): Boolean
    @JvmStatic external fun sessionLockPrefixSyllables(sessionPtr: Long, syllableCount: Int): Boolean
    @JvmStatic external fun sessionCandidatePreedit(
        sessionPtr: Long,
        index: Int,
        previewMode: Boolean,
    ): String
    @JvmStatic external fun sessionReset(sessionPtr: Long)
    @JvmStatic external fun sessionEditorBoundary(sessionPtr: Long)

    @JvmStatic external fun sessionSnapshot(sessionPtr: Long, maxCandidates: Int): HkSnapshotData?
    @JvmStatic external fun sessionQuerySyllableChars(
        sessionPtr: Long,
        syllable: String,
        limit: Int,
    ): Array<String>

    @JvmStatic external fun sessionSidebarSyllables(
        sessionPtr: Long,
        limit: Int,
    ): Array<String>
    @JvmStatic external fun sessionLastTransaction(sessionPtr: Long): Long
    @JvmStatic external fun sessionUndoTransaction(sessionPtr: Long, token: Long): Boolean
    /** Each part carries text, reading, skipped text and skipped reading, in that order. */
    @JvmStatic external fun sessionRecordSelection(
        sessionPtr: Long,
        fields: Array<String>,
        skippedFull: String,
        skippedReading: String,
    ): Long
    @JvmStatic external fun sessionRecordCommit(
        sessionPtr: Long,
        rawText: String,
        reading: String,
    )
    @JvmStatic external fun sessionLearnPhrase(
        sessionPtr: Long,
        rawText: String,
        reading: String,
    )
    @JvmStatic external fun sessionRecordCorrection(
        sessionPtr: Long,
        winnerText: String,
        loserText: String,
    )
    @JvmStatic external fun sessionSetFuzzyRules(sessionPtr: Long, spec: String)
    @JvmStatic external fun sessionSetToneTrigger(sessionPtr: Long, triggerChar: Int)
    @JvmStatic external fun sessionSetToneDisplayMode(sessionPtr: Long, mode: String)
    @JvmStatic external fun sessionSetGlossMode(sessionPtr: Long, mode: String)
    @JvmStatic external fun sessionIsAwaitingTone(sessionPtr: Long): Boolean
    @JvmStatic external fun sessionQueryTextReading(sessionPtr: Long, utf8Text: String): String
    @JvmStatic external fun sessionScoreText(sessionPtr: Long, utf8Text: String): Float

    @JvmStatic external fun hwOpen(modelPath: String): Long
    @JvmStatic external fun hwClose(hwPtr: Long)
    @JvmStatic external fun hwRecognize(
        hwPtr: Long,
        xyPoints: FloatArray,
        strokeLengths: IntArray,
        maxCandidates: Int,
    ): Array<String>
}
