package com.hazukieq.hkrime.core

import com.hazukieq.hkrime.core.nativeengine.HkCoreEngineAdapter
import org.junit.After
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.io.File

/**
 * 架构级主线程解码检查点（Checkpoint）：
 * 1) 运行时守卫：多键输入态严禁在主线程触发重型 native 解码（refreshSnapshot(maxCandidates > 1)）；
 * 2) 静态契约：pushTokenKey / setTokenInput / confirmSpan 不得同步调用 refreshSnapshot(DEFAULT_SNAPSHOT_LIMIT)；
 * 3) 触摸契约：KeyboardView 必须保持双指 Rollover 指针状态机（mActivePointerId），防止快敲乱序回退。
 */
class MainThreadDecodeGuardTest {

    @After
    fun tearDown() {
        HkCoreEngineAdapter.mainThreadCheckOverride = null
    }

    @Test
    fun runtimeGuardThrowsOnMainThreadHeavyMultiKeyDecode() {
        HkCoreEngineAdapter.mainThreadCheckOverride = { true }
        try {
            HkCoreEngineAdapter.assertNotHeavyDecodeOnMainThread(maxCandidates = 64, hasActiveTokens = true)
            fail("Expected IllegalStateException for heavy main-thread decode during multi-key composition")
        } catch (_: IllegalStateException) {
            // Expected checkpoint failure
        }
    }

    @Test
    fun runtimeGuardAllowsBackgroundThreadAndEmptyReset() {
        HkCoreEngineAdapter.mainThreadCheckOverride = { false }
        HkCoreEngineAdapter.assertNotHeavyDecodeOnMainThread(maxCandidates = 64, hasActiveTokens = true)

        HkCoreEngineAdapter.mainThreadCheckOverride = { true }
        HkCoreEngineAdapter.assertNotHeavyDecodeOnMainThread(maxCandidates = 1, hasActiveTokens = true)
        HkCoreEngineAdapter.assertNotHeavyDecodeOnMainThread(maxCandidates = 64, hasActiveTokens = false)
    }

    private fun resolveSourceFile(relativePath: String): File {
        val candidates = listOf(
            File(relativePath),
            File("app/$relativePath"),
        )
        return candidates.firstOrNull { it.isFile }
            ?: error("Source file not found: $relativePath (cwd=${File(".").absolutePath})")
    }

    private fun extractMethodBody(source: String, signaturePrefix: String): String {
        val start = source.indexOf(signaturePrefix)
        assertTrue("Method '$signaturePrefix' not found", start >= 0)
        val braceStart = source.indexOf('{', start)
        assertTrue("Opening brace for '$signaturePrefix' not found", braceStart >= 0)
        var depth = 0
        for (i in braceStart until source.length) {
            when (source[i]) {
                '{' -> depth++
                '}' -> {
                    depth--
                    if (depth == 0) {
                        return source.substring(braceStart, i + 1)
                            .lineSequence()
                            .map { it.substringBefore("//") }
                            .joinToString("\n")
                    }
                }
            }
        }
        error("Unbalanced braces for '$signaturePrefix'")
    }

    @Test
    fun multiKeyHotPathsNeverSynchronouslyDecodeOnMainThread() {
        val adapterSrc = resolveSourceFile(
            "src/main/java/com/hazukieq/hkrime/core/nativeengine/HkCoreEngineAdapter.kt",
        ).readText()

        val pushBody = extractMethodBody(adapterSrc, "fun pushTokenKey(")
        assertFalse(
            "pushTokenKey must not call refreshSnapshot synchronously on UI thread",
            pushBody.contains("refreshSnapshot("),
        )

        val setTokenBody = extractMethodBody(adapterSrc, "fun setTokenInput(")
        assertFalse(
            "setTokenInput must not call refreshSnapshot(DEFAULT_SNAPSHOT_LIMIT) synchronously",
            setTokenBody.contains("refreshSnapshot(DEFAULT_SNAPSHOT_LIMIT)"),
        )

        val confirmBody = extractMethodBody(adapterSrc, "fun confirmSpan(")
        assertFalse(
            "confirmSpan must not call refreshSnapshot synchronously on UI thread",
            confirmBody.contains("refreshSnapshot("),
        )

        val processKeyBody = extractMethodBody(adapterSrc, "fun processKey(")
        assertTrue(
            "processKey must short-circuit all token-mode keys before refreshSnapshot(DEFAULT_SNAPSHOT_LIMIT)",
            processKeyBody.contains("if (hadTokenHandles)"),
        )

        val refreshBody = extractMethodBody(adapterSrc, "fun refreshSnapshot(")
        assertTrue(
            "refreshSnapshot must enforce assertNotHeavyDecodeOnMainThread checkpoint",
            refreshBody.contains("assertNotHeavyDecodeOnMainThread("),
        )
    }

    @Test
    fun keyboardViewUsesRolloverActivePointerOrdering() {
        val kbSrc = resolveSourceFile(
            "src/main/java/com/hazukieq/hkrime/ime/keyboard/KeyboardView.kt",
        ).readText()

        val touchBody = extractMethodBody(kbSrc, "override fun onTouchEvent(")
        assertTrue("onTouchEvent must delegate to mRolloverTracker for two-thumb rollover", touchBody.contains("mRolloverTracker.onTouch("))
        assertFalse("onTouchEvent must not re-enable legacy chorded mComboMode = true", touchBody.contains("mComboMode = true"))
    }

    @Test
    fun deferredMultiKeyDecodeSyncsContextAndReReadsLocalStateAfterSnapshot() {
        val hkrimeSrc = resolveSourceFile(
            "src/main/java/com/hazukieq/hkrime/core/Hkrime.kt",
        ).readText()
        val snapBody = extractMethodBody(hkrimeSrc, "fun candidatesSnapshot(")
        val enumIdx = snapBody.indexOf("enumerateCandidatesRows(")
        val fillIdx = snapBody.indexOf("fillContext(")
        assertTrue(
            "Hkrime.candidatesSnapshot must sync mContext via fillContext after enumerateCandidatesRows",
            enumIdx >= 0 && fillIdx > enumIdx,
        )

        val controllerSrc = resolveSourceFile(
            "src/main/java/com/hazukieq/hkrime/core/multikey/MultiKeyController.kt",
        ).readText()
        val refreshBody = extractMethodBody(controllerSrc, "fun refresh(")
        val fetchIdx = refreshBody.indexOf("Hkrime.candidatesSnapshot(")
        val reReadIdx = refreshBody.indexOf("EngineLocalState.read()", startIndex = fetchIdx.coerceAtLeast(0))
        assertTrue(
            "MultiKeyController.refresh must re-read EngineLocalState.read() AFTER Hkrime.candidatesSnapshot so rawPreedit never lags 1 key behind",
            fetchIdx >= 0 && reReadIdx > fetchIdx,
        )
    }
}
