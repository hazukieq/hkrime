package com.hazukieq.hkrime

import android.text.Spanned
import android.text.style.UnderlineSpan
import android.view.View
import android.widget.FrameLayout
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.hazukieq.hkrime.core.nativeengine.HkCoreNative as Native
import com.hazukieq.hkrime.ime.text.CandidateGroupAdapter
import com.hazukieq.hkrime.ime.text.Composition
import com.hazukieq.hkrime.ime.text.TouchPreeditDisplayState
import java.io.File
import java.util.Random
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/**
 * 真机/容器 UI 仪器测试：使用真实 libhkrime_jni.so、真实资产词典与真实 Android View
 * （Composition + UnderlineSpan + RecyclerView + CandidateGroupAdapter）验证音节推进闭环与 100 步压力循环。
 */
@RunWith(AndroidJUnit4::class)
class SyllableAdvancementUiTest {

    private fun withDeployedSession(test: (Long) -> Unit) {
        val ctx = InstrumentationRegistry.getInstrumentation().targetContext
        val root = kotlin.io.path.createTempDirectory(ctx.cacheDir.toPath(), "syl-ui").toFile()
        fun copy(path: String) {
            val children = requireNotNull(ctx.assets.list("hkrime/$path"))
            val target = File(root, path)
            if (children.isEmpty()) {
                target.parentFile!!.mkdirs()
                ctx.assets.open("hkrime/$path").use { src ->
                    target.outputStream().use { src.copyTo(it) }
                }
            } else {
                children.forEach { copy("$path/$it") }
            }
        }
        try {
            listOf("schemas", "dicts", "conv", "models", "assoc", "scoring_profile.toml").forEach { copy(it) }
            val engine = Native.engineCreate(root.path, File(root, "user").path)
            assertTrue(engine != 0L)
            try {
                assertTrue(Native.engineDeploy(engine, true))
                val session = Native.sessionCreate(engine, "hakka")
                assertTrue(session != 0L)
                try {
                    test(session)
                } finally {
                    Native.sessionDestroy(session)
                }
            } finally {
                Native.engineDestroy(engine)
            }
        } finally {
            root.deleteRecursively()
        }
    }

    private fun measureAndRenderViews(
        preeditText: String,
        underlineEnd: Int,
        sidebarEntries: Array<String>,
        selectedReading: String?,
        outLabels: MutableList<String>,
        outSpans: MutableList<Pair<Int, Int>>,
    ) {
        val inst = InstrumentationRegistry.getInstrumentation()
        val ctx = inst.targetContext
        inst.runOnMainSync {
            val container = FrameLayout(ctx)
            val composition = Composition(ctx).apply {
                applyFixedMetrics(textSizePx = 36, letterSpacing = 0.04f, paddingH = 16, paddingV = 8)
                applyThemeStyle(0xFF000000.toInt(), 0xFF1A73E8.toInt(), 0, 0, null)
            }
            val rv = RecyclerView(ctx).apply {
                layoutManager = LinearLayoutManager(ctx)
            }
            val adapter = CandidateGroupAdapter(ctx, compact = true) {}
            rv.adapter = adapter
            container.addView(composition)
            container.addView(rv)

            val state = TouchPreeditDisplayState(
                text = preeditText,
                highlightStart = 0,
                highlightEnd = preeditText.length,
                underlineStart = 0,
                underlineEnd = underlineEnd.coerceIn(0, preeditText.length),
            )
            composition.render(state)

            val groupItems = sidebarEntries.mapIndexedNotNull { idx, raw ->
                val parts = raw.split('\t')
                if (parts.size < 3 || parts[0].isEmpty()) return@mapIndexedNotNull null
                CandidateGroupAdapter.GroupItem(
                    index = idx,
                    reading = parts[0],
                    selected = (selectedReading != null && parts[0] == selectedReading),
                    count = 0,
                )
            }
            adapter.submit(groupItems)

            val wSpec = View.MeasureSpec.makeMeasureSpec(600, View.MeasureSpec.EXACTLY)
            val hSpec = View.MeasureSpec.makeMeasureSpec(400, View.MeasureSpec.AT_MOST)
            container.measure(wSpec, hSpec)
            container.layout(0, 0, 600, 400)

            assertEquals(preeditText, composition.text.toString())
            outSpans.clear()
            val spanned = composition.text as? Spanned
            if (spanned != null) {
                for (span in spanned.getSpans(0, spanned.length, UnderlineSpan::class.java)) {
                    outSpans.add(spanned.getSpanStart(span) to spanned.getSpanEnd(span))
                }
            }
            outLabels.clear()
            outLabels.addAll(adapter.debugVisibleLabels(32))
        }
    }

    @Test
    fun hakka12KeyAndRimeIce9KeyConfirmAppendAndBackspaceUiFlow() = withDeployedSession { session ->
        // 1) Hakka 12-key: type "ng ai" ([ng,u], [a,b], [i,j]) + confirm "=ngai" + append [h,g]
        assertTrue(Native.sessionSelectSchema(session, "hakka"))
        for (atoms in listOf(arrayOf("ng", "u"), arrayOf("a", "b"), arrayOf("i", "j"))) {
            assertTrue(Native.sessionPushTokens(session, atoms))
        }
        val labels = mutableListOf<String>()
        val spans = mutableListOf<Pair<Int, Int>>()
        var sidebar = Native.sessionSidebarSyllables(session, 16)
        assertTrue("Expected sidebar entries for hakka", sidebar.isNotEmpty())
        val firstExact = sidebar.map { it.split('\t') }.firstOrNull { it.size >= 3 && it[2] == "0" }
        assertNotNull("Expected at least one exact syllable", firstExact)
        val confirmReading = firstExact!![0]
        val confirmSpan = firstExact[1].toInt()
        assertTrue(Native.sessionConfirmSpan(session, "=$confirmReading", confirmSpan))

        // Append one more key after confirmation -> confirmedEnd stays intact, preedit advances.
        assertTrue(Native.sessionPushTokens(session, arrayOf("g", "h")))
        var snap = requireNotNull(Native.sessionSnapshot(session, 32))
        assertEquals(confirmSpan, snap.confirmedEnd)
        assertTrue("Expected preedit to start with '$confirmReading', got '${snap.preedit}'", snap.preedit.startsWith(confirmReading))
        sidebar = Native.sessionSidebarSyllables(session, 16)
        measureAndRenderViews(snap.preedit, confirmReading.length, sidebar, null, labels, spans)
        assertEquals(listOf(0 to confirmReading.length), spans)
        assertTrue(labels.isNotEmpty())

        // Backspace #1: removes appended key, keeps confirmed span!
        assertTrue(Native.sessionKeyEvent(session, Native.KEY_BACKSPACE, 0))
        snap = requireNotNull(Native.sessionSnapshot(session, 32))
        assertEquals(confirmSpan, snap.confirmedEnd)

        // Backspace #2: unconfirms span!
        assertTrue(Native.sessionKeyEvent(session, Native.KEY_BACKSPACE, 0))
        snap = requireNotNull(Native.sessionSnapshot(session, 32))
        assertEquals(0, snap.confirmedEnd)

        // 2) Mandarin 9-key: "ni" ([m,n,o], [g,h,i]) -> confirm "=ni" -> atTail keeps sibling list -> append [g,h,i] -> backspace preserves "=ni"
        assertTrue(Native.sessionSelectSchema(session, "rime_ice"))
        assertTrue(Native.sessionPushTokens(session, arrayOf("m", "n", "o")))
        assertTrue(Native.sessionPushTokens(session, arrayOf("g", "h", "i")))
        val nineBefore = Native.sessionSidebarSyllables(session, 16)
        assertTrue(nineBefore.isNotEmpty())
        assertTrue(Native.sessionConfirmSpan(session, "=ni", 2))
        val nineAtTail = Native.sessionSidebarSyllables(session, 16)
        assertEquals("At-tail sidebar must retain sibling syllables", nineBefore.toList(), nineAtTail.toList())
        measureAndRenderViews("ni", 2, nineAtTail, "ni", labels, spans)
        assertEquals(listOf(0 to 2), spans)
        assertTrue(labels.contains("*ni"))

        assertTrue(Native.sessionPushTokens(session, arrayOf("g", "h", "i")))
        snap = requireNotNull(Native.sessionSnapshot(session, 32))
        assertEquals(2, snap.confirmedEnd)
        assertTrue(Native.sessionKeyEvent(session, Native.KEY_BACKSPACE, 0))
        snap = requireNotNull(Native.sessionSnapshot(session, 32))
        assertEquals(2, snap.confirmedEnd)
        assertTrue(Native.sessionKeyEvent(session, Native.KEY_BACKSPACE, 0))
        snap = requireNotNull(Native.sessionSnapshot(session, 32))
        assertEquals(0, snap.confirmedEnd)
    }

    @Test
    fun chronologicalReplayUnconfirmThenBackspaceDeletesTrailingKey() = withDeployedSession { session ->
        assertTrue(Native.sessionSelectSchema(session, "hakka"))
        // ABC -> confirm =ngai (3) -> push C (ABCC) -> confirm ~h (1) -> push D (ABCCD)
        assertTrue(Native.sessionPushTokens(session, arrayOf("ng", "u")))
        assertTrue(Native.sessionPushTokens(session, arrayOf("a", "b")))
        assertTrue(Native.sessionPushTokens(session, arrayOf("i", "j")))
        assertTrue(Native.sessionConfirmSpan(session, "=ngai", 3))
        assertTrue(Native.sessionPushTokens(session, arrayOf("g", "h")))
        assertTrue(Native.sessionConfirmSpan(session, "~h", 1))
        assertTrue(Native.sessionPushTokens(session, arrayOf("d", "e", "f")))

        // BS1: deletes trailing D, keeps confirmedEnd == 4 ("ngaig")
        assertTrue(Native.sessionKeyEvent(session, Native.KEY_BACKSPACE, 0))
        var snap = requireNotNull(Native.sessionSnapshot(session, 32))
        assertEquals("ngaig", snap.rawInput)
        assertEquals(4, snap.confirmedEnd)

        // BS2 simulated via chronological replay (unconfirm ~h, keep =ngai at token_count_at_confirm == 3)
        Native.sessionReset(session)
        assertTrue(Native.sessionPushTokens(session, arrayOf("ng", "u")))
        assertTrue(Native.sessionPushTokens(session, arrayOf("a", "b")))
        assertTrue(Native.sessionPushTokens(session, arrayOf("i", "j")))
        assertTrue(Native.sessionConfirmSpan(session, "=ngai", 3))
        assertTrue(Native.sessionPushTokens(session, arrayOf("g", "h")))
        snap = requireNotNull(Native.sessionSnapshot(session, 32))
        assertEquals("ngaig", snap.rawInput)
        assertEquals(3, snap.confirmedEnd)

        // BS3: MUST delete trailing C and preserve =ngai!
        assertTrue(Native.sessionKeyEvent(session, Native.KEY_BACKSPACE, 0))
        snap = requireNotNull(Native.sessionSnapshot(session, 32))
        assertEquals("ngai", snap.rawInput)
        assertEquals(3, snap.confirmedEnd)

        // BS4: unconfirms =ngai
        assertTrue(Native.sessionKeyEvent(session, Native.KEY_BACKSPACE, 0))
        snap = requireNotNull(Native.sessionSnapshot(session, 32))
        assertEquals("ngai", snap.rawInput)
        assertEquals(0, snap.confirmedEnd)

        // BS5: deletes trailing key -> "nga"
        assertTrue(Native.sessionKeyEvent(session, Native.KEY_BACKSPACE, 0))
        snap = requireNotNull(Native.sessionSnapshot(session, 32))
        assertEquals("nga", snap.rawInput)
    }

    @Test
    fun rapid100StepSyllableAdvancementUiStress() = withDeployedSession { session ->
        assertTrue(Native.sessionSelectSchema(session, "rime_ice"))
        val keys = listOf(
            arrayOf("a", "b", "c"),
            arrayOf("d", "e", "f"),
            arrayOf("g", "h", "i"),
            arrayOf("m", "n", "o"),
            arrayOf("p", "q", "r", "s"),
        )
        val rng = Random(2026)
        val labels = mutableListOf<String>()
        val spans = mutableListOf<Pair<Int, Int>>()

        for (step in 0 until 100) {
            val op = rng.nextInt(5)
            val snap = requireNotNull(Native.sessionSnapshot(session, 16))
            when {
                op <= 1 && snap.rawInput.length < 10 -> {
                    Native.sessionPushTokens(session, keys[rng.nextInt(keys.size)])
                }
                op == 2 && snap.isComposing -> {
                    val sidebar = Native.sessionSidebarSyllables(session, 16)
                    if (sidebar.isNotEmpty()) {
                        val parts = sidebar[rng.nextInt(sidebar.size)].split('\t')
                        if (parts.size >= 3) {
                            val prefix = if (parts[2] == "1") "~" else "="
                            val end = parts[1].toIntOrNull() ?: 0
                            val spanLen = if (end > snap.confirmedEnd) end - snap.confirmedEnd else 0
                            Native.sessionConfirmSpan(session, "$prefix${parts[0]}", spanLen)
                        }
                    }
                }
                op == 3 && snap.isComposing -> {
                    Native.sessionKeyEvent(session, Native.KEY_BACKSPACE, 0)
                }
                op == 4 && snap.size > 0 -> {
                    Native.sessionSelectCandidate(session, 0)
                }
            }
            val after = requireNotNull(Native.sessionSnapshot(session, 16))
            if (after.isComposing) {
                val sidebar = Native.sessionSidebarSyllables(session, 16)
                measureAndRenderViews(after.preedit, after.confirmedEnd.coerceAtMost(after.preedit.length), sidebar, null, labels, spans)
            }
        }
    }
}
