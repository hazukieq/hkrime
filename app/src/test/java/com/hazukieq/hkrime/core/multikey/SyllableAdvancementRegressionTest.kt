package com.hazukieq.hkrime.core.multikey

import com.hazukieq.hkrime.core.nativeengine.HkCoreEngineAdapter
import com.hazukieq.hkrime.core.panel.CandidateItem
import com.hazukieq.hkrime.core.panel.EngineLocalState
import com.hazukieq.hkrime.core.panel.INITIAL_CHAR_SEGMENT
import com.hazukieq.hkrime.core.panel.INITIAL_LETTER_SEGMENT
import com.hazukieq.hkrime.core.panel.PanelTuning
import com.hazukieq.hkrime.ime.text.TouchPreeditPopupWindow
import java.util.Random
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/**
 * 音节推进全链路回归测试：
 * 覆盖纯 SchemaDriven（12 键含组合声母 ng/nz/th + 9 键含零声母 a/e/o）的
 * Logic（跨度绑定/候选筛选/退格撤回）、UI 模型（Preedit 下划线/左列不跳序/防旧帧闪回）
 * 与多线程并发压力测试。
 */
class SyllableAdvancementRegressionTest {

    private lateinit var prevProfile: MultiKeyProfile
    private lateinit var prevSpec: PhonologySpec
    private lateinit var prevBindings: Map<Char, List<String>>

    @Before
    fun setUp() {
        prevProfile = MultiKeyProfile.active
        prevSpec = PhonologySpec.active
        prevBindings = MultiKeyTokenBindings.snapshot()
        setHakka12SchemaDriven()
    }

    @After
    fun tearDown() {
        MultiKeyProfile.active = prevProfile
        PhonologySpec.updateActive(prevSpec)
        MultiKeyTokenBindings.update(prevBindings)
        PreeditPresentation.invalidate("")
    }

    private fun setHakka12SchemaDriven() {
        PhonologySpec.updateActive(
            PhonologySpec.fromJson(
                """
                {"present":true,"multigraphs":["ng","nz","th"],"initialOnlyTokens":["ng","nz","th"],
                 "singles":["b","c","d","f","g","h","j","k","l","m","n","p","q","s","t","v","z"],
                 "zeroVowels":["a","e","i","o","u"],"syllabicConsonants":["m","ng"],
                 "suffixOnly":["r"],"abbrevEnabled":true,"abbrevIncludeZeroVowels":false}
                """.trimIndent(),
            ),
        )
        MultiKeyTokenBindings.update(
            mapOf(
                'A' to listOf("a", "b"),
                'B' to listOf("d", "f"),
                'C' to listOf("g", "h"),
                'D' to listOf("ng", "u"),
                'E' to listOf("i", "j"),
                'F' to listOf("k", "l"),
                'G' to listOf("m", "n"),
                'H' to listOf("nz", "r"),
            ),
        )
        MultiKeyProfile.active = MultiKeyProfile.forSchemaDriven("12key")
    }

    private fun setMandarin9SchemaDriven() {
        PhonologySpec.updateActive(
            PhonologySpec.fromJson(
                """
                {"present":true,"multigraphs":["zh","ch","sh"],"initialOnlyTokens":[],
                 "singles":["b","p","m","f","d","t","n","l","g","k","h","j","q","x","r","z","c","s","y","w"],
                 "zeroVowels":["a","e","o"],"syllabicConsonants":["m","n","ng"],
                 "suffixOnly":[],"abbrevEnabled":true,"abbrevIncludeZeroVowels":true}
                """.trimIndent(),
            ),
        )
        MultiKeyTokenBindings.update(
            mapOf(
                'A' to listOf("a", "b", "c"),
                'B' to listOf("d", "e", "f"),
                'C' to listOf("g", "h", "i"),
                'D' to listOf("j", "k", "l"),
                'E' to listOf("m", "n", "o"),
                'F' to listOf("p", "q", "r", "s"),
                'G' to listOf("t", "u", "v"),
                'H' to listOf("w", "x", "y", "z"),
            ),
        )
        MultiKeyProfile.active = MultiKeyProfile.forSchemaDriven("9key")
    }

    @Test
    fun twelveKeyConfirmThenTypeMoreKeysPreservesBindingAndPreedit() {
        val profile = MultiKeyProfile.active
        val confirmed = listOf(PhoneticSelection("da", "BA", initialOnly = false))
        val local = EngineLocalState(
            input = "BAD",
            consumedEnd = 0,
            remaining = "BAD",
            segmentsKey = "",
            rawPreedit = "da ng",
        )
        val rows = listOf(
            arrayOf("大崖", "da ngai", "0", "3", "da ngai", "0", "0", "", "0", "phrase"),
            arrayOf("大唔", "da ng", "0", "3", "da ng", "1", "0", "", "0", "phrase"),
            arrayOf("大", "da", "0", "2", "da", "2", "0", "", "0", "char"),
        )
        val sidebar = listOf(
            HkCoreEngineAdapter.NativeSidebarSyllable("ng", 3, false),
        )
        val snap = MultiKeySnapshotBuilder.buildWithPrefetch(
            local = local,
            maxCandidates = PanelTuning.MAX_CANDIDATES,
            wantGroups = true,
            candidatesOverride = null,
            phonetics = confirmed,
            preFetchedSnapshot = rows,
            preFetchedInlinePrefix = "",
            preFetchedSidebar = sidebar,
            preFetchedFirstChars = listOf("大", "打"),
            profile = profile,
        )

        // 原生候选不误杀，且补入的首段单字带合法 inputSpan（仅消费首段 2 键）。
        assertTrue(snap.barEntries.any { it.text == "大崖" })
        val firstChar = snap.recommend.firstOrNull { it.text == "打" }
        assertNotNull(firstChar)
        assertEquals(INITIAL_CHAR_SEGMENT, firstChar!!.segment)
        assertEquals("D", firstChar.restCode)
        assertNotNull(firstChar.inputSpan)
        assertEquals(2, firstChar.inputSpan!!.end)

        // Preedit 与悬浮窗下划线区间精确对齐，零句柄泄露。
        PreeditPresentation.publish(snap, "")
        val rendered = PreeditPresentation.render("da ng", "BAD", "大崖", "da ngai")
        assertEquals("da ng", rendered)
        assertEquals(0 to 2, PreeditPresentation.confirmedUnderlineRange(rendered!!))
        val uiState = TouchPreeditPopupWindow.resolveDisplayState(
            rawText = rendered,
            rawStart = 0,
            rawEnd = rendered.length,
            materializeFromCandidate = false,
            topCandidateComment = null,
        ).copy(underlineStart = 0, underlineEnd = 2)
        assertEquals("da ng", uiState.text)
        assertEquals(0, uiState.underlineStart)
        assertEquals(2, uiState.underlineEnd)

        // frame == null（新键异步快照尚未落地）时不得借用滞后旧 comment 或裸露句柄。
        PreeditPresentation.invalidate("", confirmed)
        val pendingRender = PreeditPresentation.render("BAD", "BAD", "旧词", "da fa")
        assertNotNull(pendingRender)
        assertTrue(pendingRender!!.startsWith("da "))
        assertFalse(pendingRender.any { it in 'A'..'H' })

        // 再敲第二键 BADA（da nga）/ 第三键 BADAE（da ngai）：matchesInput 前向逐键匹配不误杀未完音节。
        assertTrue(
            PhoneticSelection.matchesInput(
                reading = "da ngai",
                code = "BADAE",
                end = 5,
                selections = confirmed,
            ),
        )
        assertTrue(
            PhoneticSelection.matchesInput(
                reading = "da ngai",
                code = "BADA",
                end = 4,
                selections = confirmed,
            ),
        )

        // CompositionSession：确认 da → 追加 D → 退格 1 次只删 D 保留 da → 再退格撤回 da。
        val session = CompositionSession()
        session.input("BA")
        assertTrue(session.confirmPhonetic("da", initialOnly = false))
        assertEquals(listOf(PhoneticSelection("da", "BA", false)), session.phonetics)
        session.input("BAD")
        assertFalse(session.shouldUndoOnBackspace)
        session.input("BA")
        assertTrue(session.shouldUndoOnBackspace)
        assertEquals("BA", session.undo())
        assertTrue(session.phonetics.isEmpty())
    }

    @Test
    fun atTailConfirmGroupsPreservesSiblingSyllablesAndMultigraphOrder() {
        // 12 键单键组合声母：ng/nz 不得拆成 n/g。
        val singleConfirmed = listOf(PhoneticSelection("ng", "D", initialOnly = false))
        val ngSidebar = listOf(HkCoreEngineAdapter.NativeSidebarSyllable("ng", 1, false))
        val ngRows = MultiKeySnapshotBuilder.confirmGroups(
            code = "D",
            phonetics = singleConfirmed,
            profile = MultiKeyProfile.active,
            preFetchedSidebar = ngSidebar,
            allowNativeSidebarQuery = false,
        )
        assertEquals(listOf("ng"), ngRows.map { it.reading })
        assertTrue(ngRows.none { it.segment == INITIAL_LETTER_SEGMENT && it.reading == "n" })

        // 12 键多键段 atTail：同码兄弟音节完整保留。
        val daConfirmed = listOf(PhoneticSelection("da", "BA", initialOnly = false))
        val baSidebar = listOf(
            HkCoreEngineAdapter.NativeSidebarSyllable("da", 2, false),
            HkCoreEngineAdapter.NativeSidebarSyllable("fa", 2, false),
        )
        val baRows = MultiKeySnapshotBuilder.confirmGroups(
            code = "BA",
            phonetics = daConfirmed,
            profile = MultiKeyProfile.active,
            preFetchedSidebar = baSidebar,
            allowNativeSidebarQuery = false,
        )
        assertTrue(baRows.any { it.reading == "da" && it.segment != INITIAL_LETTER_SEGMENT })
        assertTrue(baRows.any { it.reading == "fa" && it.segment != INITIAL_LETTER_SEGMENT })

        // 9 键单键 `B`（d/e/f）确认完整音节 `e` 后顺序仍为 d, e, f 且 `e` 保持音节行。
        setMandarin9SchemaDriven()
        val nineConfirmed = listOf(PhoneticSelection("e", "B", initialOnly = false))
        val nineSidebar = listOf(HkCoreEngineAdapter.NativeSidebarSyllable("e", 1, false))
        val nineRows = MultiKeySnapshotBuilder.confirmGroups(
            code = "B",
            phonetics = nineConfirmed,
            profile = MultiKeyProfile.active,
            preFetchedSidebar = nineSidebar,
            allowNativeSidebarQuery = false,
        )
        assertEquals(listOf("d", "e", "f"), nineRows.map { it.reading })
        assertEquals(INITIAL_LETTER_SEGMENT, nineRows[0].segment)
        assertTrue(nineRows[1].segment != INITIAL_LETTER_SEGMENT)
        assertEquals(INITIAL_LETTER_SEGMENT, nineRows[2].segment)
    }

    @Test
    fun optimisticPhoneticReturnsNullForSchemaDrivenPendingAndReusesSidebarAtTail() {
        val local = EngineLocalState("BAD", 0, "BAD", "", "da ng")
        val prevSnap = MultiKeySnapshotBuilder.buildWithPrefetch(
            local = local,
            phonetics = emptyList(),
            preFetchedSnapshot = listOf(arrayOf("大崖", "da ngai", "0", "3", "da ngai", "0", "0", "", "0", "phrase")),
            preFetchedInlinePrefix = "",
            preFetchedSidebar = listOf(
                HkCoreEngineAdapter.NativeSidebarSyllable("da", 2, false),
                HkCoreEngineAdapter.NativeSidebarSyllable("fa", 2, false),
            ),
            profile = MultiKeyProfile.active,
        )

        // pending 非空：SchemaDriven 禁止乐观读取尚未 flush 的旧引擎。
        assertNull(
            MultiKeySnapshotBuilder.optimisticPhonetic(
                previous = prevSnap,
                remaining = "BAD",
                phonetics = listOf(PhoneticSelection("da", "BA", false)),
                profile = MultiKeyProfile.active,
            ),
        )

        // atTail（pending 为空）：原地切换复用 previous.sidebarGroups，顺序零跳变。
        val tailPrev = MultiKeySnapshotBuilder.buildWithPrefetch(
            local = EngineLocalState("BA", 0, "BA", "", "da"),
            phonetics = listOf(PhoneticSelection("da", "BA", false)),
            preFetchedSnapshot = listOf(arrayOf("大", "da", "0", "2", "da", "0", "0", "", "0", "char")),
            preFetchedInlinePrefix = "",
            preFetchedSidebar = listOf(
                HkCoreEngineAdapter.NativeSidebarSyllable("da", 2, false),
                HkCoreEngineAdapter.NativeSidebarSyllable("fa", 2, false),
            ),
            profile = MultiKeyProfile.active,
        )
        val switched = MultiKeySnapshotBuilder.optimisticPhonetic(
            previous = tailPrev,
            remaining = "BA",
            phonetics = listOf(PhoneticSelection("fa", "BA", false)),
            profile = MultiKeyProfile.active,
        )
        assertNotNull(switched)
        assertEquals(tailPrev.sidebarGroups, switched!!.sidebarGroups)
    }

    @Test
    fun phoneticContextKeyRejectsStaleClicksAndHandleRewriteHandlesMultigraphs() {
        val oldKey = CandidateSelection.phoneticContextKey("BA", 0)
        val newKey = CandidateSelection.phoneticContextKey("BAD", 1)
        assertFalse(CandidateSelection.isCurrent(oldKey, newKey))
        assertTrue(CandidateSelection.isCurrent(newKey, newKey))

        val rewritten = MultiKeyProfile.active.rewritePreedit("BADA", "大崖", "da ngai", "BADA")
        assertEquals("da nga", rewritten)
        val rewrittenFull = MultiKeyProfile.active.rewritePreedit("BADAE", "大崖", "da ngai", "BADAE")
        assertEquals("da ngai", rewrittenFull)
    }

    @Test
    fun chronologicalReplayPlansConfirmsAtSpanEndAndBackspaceStateMachineMatches() {
        val noDelim = HkCoreEngineAdapter.planChronologicalConfirms(
            planned = listOf('A', 'B', 'C', 'C'),
            rawConstraint = "=ngai",
        ) { _, off, r -> if (off == 0 && r == "ngai") 3 else 0 }
        assertEquals(
            listOf(HkCoreEngineAdapter.PlannedConfirm("=ngai", start = 0, end = 3, spanLen = 3)),
            noDelim,
        )

        val withDelim = HkCoreEngineAdapter.planChronologicalConfirms(
            planned = listOf('A', 'B', 'C', '\'', 'C'),
            rawConstraint = "=ngai ~h",
        ) { _, off, r -> if (off == 0 && r == "ngai") 3 else 0 }
        assertEquals(
            listOf(
                HkCoreEngineAdapter.PlannedConfirm("=ngai", start = 0, end = 3, spanLen = 3),
                HkCoreEngineAdapter.PlannedConfirm("~h", start = 4, end = 5, spanLen = 1),
            ),
            withDelim,
        )

        // CompositionSession state machine mirroring real hakka 12-key:
        // D A E (ngai) -> confirm ngai -> C (h) -> confirm ~h -> B (d) -> BS1..BS5
        val session = CompositionSession()
        session.input("DAE")
        assertTrue(session.confirmPhonetic("ngai", initialOnly = false))
        session.input("DAEC")
        assertTrue(session.confirmPhonetic("h", initialOnly = true))
        session.input("DAECB")

        // BS1: deletes appended B, preserves both confirmations
        assertFalse(session.shouldUndoOnBackspace)
        session.input("DAEC")
        assertEquals(2, session.phonetics.size)

        // BS2: undoes ~h, keeps ngai over DAE
        assertTrue(session.shouldUndoOnBackspace)
        assertEquals("DAEC", session.undo())
        assertEquals(listOf(PhoneticSelection("ngai", "DAE", false)), session.phonetics)

        // BS3: deletes trailing C -> DAE, keeping ngai!
        assertFalse(session.shouldUndoOnBackspace)
        session.input("DAE")
        assertEquals(listOf(PhoneticSelection("ngai", "DAE", false)), session.phonetics)

        // BS4: undoes ngai over DAE
        assertTrue(session.shouldUndoOnBackspace)
        assertEquals("DAE", session.undo())
        assertTrue(session.phonetics.isEmpty())

        // BS5: deletes E -> DA
        assertFalse(session.shouldUndoOnBackspace)
        session.input("DA")
        assertEquals("DA", session.remaining)
    }

    @Test
    fun concurrentMultiKeyStressTest() {
        val threads = 4
        val iterations = 500
        val errors = CopyOnWriteArrayList<Throwable>()
        val start = CountDownLatch(1)
        val pool = Executors.newFixedThreadPool(threads)
        val keys = listOf("BA", "BAD", "BADE", "BA'D", "D", "DE")

        repeat(threads) { tid ->
            pool.submit {
                val rng = Random(1000L + tid)
                val session = CompositionSession()
                try {
                    start.await()
                    for (i in 0 until iterations) {
                        val code = keys[rng.nextInt(keys.size)]
                        session.input(code)
                        if (rng.nextBoolean() && code.startsWith("BA")) {
                            session.confirmPhonetic("da", initialOnly = false)
                        }
                        if (rng.nextInt(4) == 0 && session.canUndo) {
                            session.undo()
                        }
                        val ph = session.phonetics
                        val snap = MultiKeySnapshotBuilder.buildWithPrefetch(
                            local = EngineLocalState(code, 0, code, "", if (ph.isEmpty()) "da" else "da ng"),
                            phonetics = ph,
                            preFetchedSnapshot = listOf(
                                arrayOf("大崖", "da ngai", "0", code.length.toString(), "da ngai", "0", "0", "", "0", "phrase"),
                            ),
                            preFetchedInlinePrefix = "",
                            preFetchedSidebar = listOf(
                                HkCoreEngineAdapter.NativeSidebarSyllable("ng", code.length, false),
                            ),
                            preFetchedFirstChars = listOf("大", "打"),
                            profile = MultiKeyProfile.active,
                        )
                        PreeditPresentation.publish(snap, session.selectedText)
                        val rendered = PreeditPresentation.render(snap.rawPreedit, code, "大崖", "da ngai")
                        if (rendered != null) {
                            assertFalse("Raw handle leaked: $rendered", rendered.any { it in 'A'..'H' })
                            val ul = PreeditPresentation.confirmedUnderlineRange(rendered)
                            if (ul != null) {
                                assertTrue(ul.first >= 0 && ul.second <= rendered.length && ul.first <= ul.second)
                            }
                        }
                        snap.recommend.forEach { item ->
                            item.inputSpan?.let { sp ->
                                assertTrue(sp.end in 1..code.length)
                            }
                        }
                    }
                } catch (t: Throwable) {
                    errors.add(t)
                }
            }
        }
        start.countDown()
        pool.shutdown()
        assertTrue("Stress test timed out", pool.awaitTermination(30, TimeUnit.SECONDS))
        if (errors.isNotEmpty()) {
            throw AssertionError("Concurrent stress failures (${errors.size}): ${errors.first()}", errors.first())
        }
    }
}
