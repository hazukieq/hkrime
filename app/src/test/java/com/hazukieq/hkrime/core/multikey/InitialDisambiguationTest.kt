package com.hazukieq.hkrime.core.multikey

import com.hazukieq.hkrime.core.panel.CONFIRM_COMBO_SEGMENT
import com.hazukieq.hkrime.core.panel.CandidateItem
import com.hazukieq.hkrime.core.panel.CandidateRanking
import com.hazukieq.hkrime.core.panel.EngineCandidateSpan
import com.hazukieq.hkrime.core.panel.EngineLocalState
import com.hazukieq.hkrime.core.panel.INITIAL_CHAR_SEGMENT
import com.hazukieq.hkrime.core.panel.INITIAL_LETTER_SEGMENT
import com.hazukieq.hkrime.core.panel.InputCodeSpan
import com.hazukieq.hkrime.core.panel.PanelSnapshot
import com.hazukieq.hkrime.core.panel.PanelSnapshotCommon
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

class InitialDisambiguationTest {

    private var prevProfile: MultiKeyProfile = MultiKeyProfile.active
    private var prevSpec: PhonologySpec = PhonologySpec.active

    @Before
    fun setUp() {
        prevProfile = MultiKeyProfile.active
        prevSpec = PhonologySpec.active
        MultiKeyTokenBindings.update(emptyMap())
        MultiKeyProfile.active = MultiKeyProfile.Mandarin9Key
        PreeditPresentation.invalidate("")
    }

    @After
    fun tearDown() {
        PreeditPresentation.invalidate("")
        MultiKeyTokenBindings.update(emptyMap())
        PhonologySpec.updateActive(prevSpec)
        MultiKeyProfile.active = prevProfile
    }

    @Test
    fun letterConfirmIsChronologicalWithPicksAndUndo() {
        val session = CompositionSession()
        session.input("52454") // kai(524) ji(54)
        assertEquals(listOf("j", "k", "l"), InitialDisambiguation.choices(session.remaining))
        assertTrue(session.onInitialLetter("k"))
        assertEquals(listOf(PhoneticSelection("k", "5", true)), session.phonetics)
        assertEquals("2454", session.pending)
        assertFalse(session.allowsCommit("开"))
        assertEquals("", session.selectedText)
        assertTrue(session.pick("开", "kai", 3, CompositionSession.Origin.PANEL))
        assertEquals("54", session.remaining)
        assertEquals(emptyList<PhoneticSelection>(), session.phonetics)
        assertTrue(session.onInitialLetter("j"))
        assertEquals(listOf(PhoneticSelection("j", "5", true)), session.phonetics)
        assertEquals("4", session.pending)
        assertEquals("54", session.undo())
        assertEquals(emptyList<PhoneticSelection>(), session.phonetics)
        assertEquals("开", session.selectedText)
        assertEquals("52454", session.undo())
        assertEquals(listOf(PhoneticSelection("k", "5", true)), session.phonetics)
        assertEquals("k", session.initial)
        assertEquals("", session.selectedText)
        assertEquals("52454", session.undo())
        assertNull(session.initial)
        assertFalse(session.canUndo)
        assertFalse(session.allowsCommit("开"))
    }

    @Test
    fun lastInitialCanBeRefinedWithoutLosingKeys() {
        val session = CompositionSession()
        session.input("5")
        assertTrue(session.onInitialLetter("k"))
        assertEquals("", session.pending)
        assertTrue(session.refinable)
        assertFalse(session.onInitialLetter("k"))
        assertTrue(session.onInitialLetter("l"))
        assertTrue(session.onInitialLetter("k"))
        assertTrue(session.onInitialLetter("l"))
        assertEquals("l", session.initial)
        assertEquals(listOf(PhoneticSelection("l", "5", true)), session.phonetics)
        assertEquals("5", session.undo())
        assertNull(session.initial)
        assertFalse(session.canUndo)

        assertTrue(session.onInitialLetter("k"))
        session.input("54")
        assertEquals(listOf(PhoneticSelection("k", "5", true)), session.phonetics)
        assertEquals("4", session.pending)
        assertFalse(session.refinable)
        assertEquals(emptyList<CompositionSession.Pick>(), session.picks)
        assertNull(session.completed())
    }

    @Test
    fun editingTheHeadDropsConfirmedSegmentsButKeepsSelectedPicks() {
        val session = CompositionSession()
        session.input("52454")
        assertTrue(session.onInitialLetter("k"))
        assertTrue(session.pick("开", "kai", 3, CompositionSession.Origin.BAR))
        assertTrue(session.onInitialLetter("j"))
        session.input("43")
        assertEquals(emptyList<PhoneticSelection>(), session.phonetics)
        assertEquals("开", session.selectedText)
        assertEquals("52454", session.undo())
        assertEquals(listOf(PhoneticSelection("k", "5", true)), session.phonetics)
        assertEquals("k", session.initial)
        assertEquals("", session.selectedText)
        assertEquals("52454", session.undo())
        assertNull(session.initial)
        assertFalse(session.canUndo)
        assertNull(session.completed())
    }

    @Test
    fun confirmedInitialFiltersWordsBySpanAndListsNextInitialLetters() {
        val code = "52" // jkl + abc
        val local = EngineLocalState(code, 0, code, "")
        val engine = listOf(
            CandidateItem("开采", "kai cai", 0, engineSpan = EngineCandidateSpan(0, 2, "kai cai")),
            CandidateItem("空白", "kong bai", 1, engineSpan = EngineCandidateSpan(0, 2, "kong bai")),
            CandidateItem("卡", "ka", 2, engineSpan = EngineCandidateSpan(0, 2, "ka")),
        )
        val k = PhoneticSelection("k", "5", true)
        val snap = MultiKeySnapshotBuilder.build(
            local,
            600,
            wantGroups = true,
            candidatesOverride = engine,
            phonetics = listOf(k),
        )
        assertEquals(listOf("a", "b", "c"), snap.initialChoices)
        assertNull(snap.initial)
        assertEquals("开采", snap.barItems.first().text)
        assertEquals(listOf("开采", "空白"), snap.recommend.filter { it.index >= 0 }.map { it.text })
        assertTrue(snap.groups.any { it.segment == INITIAL_LETTER_SEGMENT && it.reading == "b" })
    }

    @Test
    fun refinedLetterFiltersWordsWithoutChangingTheCode() {
        val code = "52"
        val local = EngineLocalState(code, 0, code, "")
        val engine = listOf(
            CandidateItem("开采", "kai cai", 0, engineSpan = EngineCandidateSpan(0, 2, "kai cai")),
            CandidateItem("空白", "kong bai", 1, engineSpan = EngineCandidateSpan(0, 2, "kong bai")),
            CandidateItem("卡", "ka", 2, engineSpan = EngineCandidateSpan(0, 2, "ka")),
        )
        val k = PhoneticSelection("k", "5", true)
        val kb = PhoneticSelection("b", "2", true)
        val snap = MultiKeySnapshotBuilder.build(
            local,
            600,
            wantGroups = true,
            candidatesOverride = engine,
            phonetics = listOf(k, kb),
        )
        assertEquals(code, snap.remaining)
        assertEquals("b", snap.initial)
        assertEquals(listOf("a", "b", "c"), snap.initialChoices)
        assertEquals(listOf("空白"), snap.recommend.filter { it.index >= 0 }.map { it.text })
        assertTrue(snap.recommend.none { it.text == "卡" && it.index >= 0 })
    }

    @Test
    fun initialLetterChoicesFollowPendingAndRefinableSegments() {
        assertEquals(listOf("j", "k", "l"), PanelSnapshotCommon.phoneticLetterChoices("52", emptyList()))
        val k = PhoneticSelection("k", "5", true)
        assertEquals(listOf("a", "b", "c"), PanelSnapshotCommon.phoneticLetterChoices("52", listOf(k)))
        assertNull(PanelSnapshotCommon.phoneticSelectedLetter("52", listOf(k)))
        val kb = PhoneticSelection("b", "2", true)
        assertEquals(listOf("a", "b", "c"), PanelSnapshotCommon.phoneticLetterChoices("52", listOf(k, kb)))
        assertEquals("b", PanelSnapshotCommon.phoneticSelectedLetter("52", listOf(k, kb)))
        assertTrue(PanelSnapshotCommon.phoneticLetterChoices("52", listOf(PhoneticSelection("ka", "52", false))).isEmpty())
    }

    @Test
    fun firstSegmentCharSpanConsumesOnlyThatSegment() {
        val item = CandidateItem("康", "kang", -1, segment = INITIAL_CHAR_SEGMENT, restCode = "2")
        val bound = CandidateSelection.bind(item, "52")
        assertEquals(1, bound.inputSpan?.end)
        assertEquals("2", "52".substring(bound.inputSpan!!.end))
    }

    @Test
    fun segmentCharacterSupplementCannotReplaceTheFirstMatchingWord() {
        val code = "746426" // ping ban
        val words = List(12) { i ->
            CandidateItem(
                if (i == 0) "平板" else "候选$i",
                "ping ban",
                i,
                engineSpan = EngineCandidateSpan(0, 6, "ping ban"),
            )
        }
        val all = words + CandidateItem("平", "ping", 12, engineSpan = EngineCandidateSpan(0, 4, "ping"))
        val local = EngineLocalState(code, 0, code, "", "7464 26‸")
        val bar = MultiKeySnapshotBuilder.build(local, 64, wantGroups = false, candidatesOverride = all)
        val full = MultiKeySnapshotBuilder.build(local, candidatesOverride = all)
        assertEquals("平板", bar.barItems.first().text)
        assertEquals("平", bar.barItems[11].text)
        assertEquals(13, bar.barItems.size)
        assertEquals(bar.barItems, full.barItems)
        PreeditPresentation.publish(bar, "")
        assertEquals("ping ba", PreeditPresentation.render(local.rawPreedit, code))
    }

    @Test
    fun completeFirstUsesRawSpanAndKeepsOtherCandidatesInOrder() {
        val code = "746226"
        val partial = CandidateItem("品", "ping ban", 0, inputSpan = InputCodeSpan(code, 3, "pin"))
        val stale = CandidateItem("旧", "ping ban", 1, inputSpan = InputCodeSpan("123456", 6, "pin ban"))
        val full = CandidateItem("平板", "[说明]", 2, inputSpan = InputCodeSpan(code, 6, "pin ban"))
        val rest = CandidateItem("身", "shen", 3, inputSpan = InputCodeSpan(code, 3, "pin"))
        assertEquals(listOf(full, partial, stale, rest), CandidateRanking.preferCompleteFirst(listOf(partial, stale, full, rest), code))
        assertEquals(listOf(partial, stale, rest), CandidateRanking.preferCompleteFirst(listOf(partial, stale, rest), code))
    }

    @Test
    fun completeMatchOutsideTheFixedWindowCannotChangeTheFirstCandidate() {
        val code = "746226"
        val all = List(64) { i -> CandidateItem("候$i", "pin", i, engineSpan = EngineCandidateSpan(0, 3, "pin")) } +
            CandidateItem("平板", "pin ban", 64, engineSpan = EngineCandidateSpan(0, 6, "pin ban"))
        val local = EngineLocalState(code, 0, code, "")
        val bar = MultiKeySnapshotBuilder.build(local, 64, wantGroups = false, candidatesOverride = all)
        val full = MultiKeySnapshotBuilder.build(local, candidatesOverride = all)
        assertEquals("候0", bar.barItems.first().text)
        assertEquals(bar.barItems, full.barItems)
    }

    @Test
    fun delimiterAfterConfirmedPhoneticKeepsConfirmRowsAndMatchesInput() {
        val code = "824'43" // tai'ge
        val taiWithQuote = PhoneticSelection("tai", "824'", false)
        val taiNoQuote = PhoneticSelection("tai", "824", false)

        assertEquals("43", PhoneticSelection.pending(code, listOf(taiNoQuote)))
        assertEquals(listOf("g", "h"), InitialDisambiguation.choices("'43"))
        assertTrue(MultiKeySnapshotBuilder.confirmGroups(code, listOf(taiNoQuote)).any { it.reading == "ge" })

        assertTrue(PhoneticSelection.matchesInput("tai", code, 3, listOf(taiWithQuote)))
        assertTrue(PhoneticSelection.matchesInput("tai", code, 4, listOf(taiWithQuote)))
        assertTrue(PhoneticSelection.matchesInput("tai", code, 3, listOf(taiNoQuote)))
        assertTrue(PhoneticSelection.matchesInput("tai", code, 4, listOf(taiNoQuote)))
        assertFalse(PhoneticSelection.matchesInput("tai", code, 2, listOf(taiWithQuote)))

        val codeWithTrailingQuote = "746226'"
        val partial = CandidateItem("品", "pin", 0, inputSpan = InputCodeSpan(codeWithTrailingQuote, 3, "pin"))
        val full = CandidateItem("平板", "pin ban", 1, inputSpan = InputCodeSpan(codeWithTrailingQuote, 6, "pin ban"))
        assertEquals(
            listOf(full, partial),
            CandidateRanking.preferCompleteFirst(listOf(partial, full), codeWithTrailingQuote),
        )
    }

    @Test
    fun optimisticPhoneticRefusesStaleRemainingAfterPickUndo() {
        val prev = PanelSnapshot(
            input = "43",
            consumedEnd = 0,
            remaining = "43",
            groups = emptyList(),
            fallback = null,
            barEntries = listOf(CandidateItem("哥", "ge", 0, inputSpan = InputCodeSpan("43", 2, "ge"))),
            recommend = listOf(CandidateItem("哥", "ge", 0, inputSpan = InputCodeSpan("43", 2, "ge"))),
            contextKey = "stale-43",
            rawPreedit = "43",
        )
        assertNull(MultiKeySnapshotBuilder.optimisticPhonetic(prev, "82443", emptyList()))
        assertNull(MultiKeySnapshotBuilder.optimisticPhonetic(PanelSnapshot.EMPTY, "43", emptyList()))

        val same = MultiKeySnapshotBuilder.optimisticPhonetic(
            prev,
            "43",
            listOf(PhoneticSelection("g", "4", true)),
        )
        assertNotNull(same)
        assertEquals("43", same!!.input)
        assertEquals("43", same.remaining)
    }

    @Test
    fun confirmingSingleSyllableKeepsLeftRailVisibleForHighlightAndSiblingSwitch() {
        val code = "726" // pao / sao / rao / p / q / r / s
        val pao = PhoneticSelection("pao", code, false)
        val rows = MultiKeySnapshotBuilder.confirmGroups(code, listOf(pao))
        assertTrue("單音節確認後左列不能為空", rows.isNotEmpty())
        assertTrue("左列必須保留當前已選音節 pao", rows.any { it.reading == "pao" && it.segment != INITIAL_LETTER_SEGMENT })
        assertTrue("左列應保留同段其他可選音節 sao", rows.any { it.reading == "sao" && it.segment != INITIAL_LETTER_SEGMENT })
        assertTrue("左列應保留該段首拼行 p/s", rows.any { it.reading == "p" && it.segment == INITIAL_LETTER_SEGMENT })

        val multi = "74654" // pin(746) ji(54)/ki/li
        val pin = PhoneticSelection("pin", "746", false)
        val ji = PhoneticSelection("ji", "54", false)
        val tailRows = MultiKeySnapshotBuilder.confirmGroups(multi, listOf(pin, ji))
        assertTrue(tailRows.any { it.reading == "ji" && it.segment != INITIAL_LETTER_SEGMENT })
        assertTrue(tailRows.any { it.reading == "li" && it.segment != INITIAL_LETTER_SEGMENT })
    }

    @Test
    fun confirmedTieringKeepsFullCodeTopAndSurfacesExactWordsBeforeSingleChars() {
        val code = "968542636"
        val phonetics = listOf(
            PhoneticSelection("you", "968", false),
            PhoneticSelection("ji", "54", false),
        )
        val overLongEngine = List(20) { i ->
            CandidateItem(
                text = "长句猜$i",
                comment = "you ji an en",
                index = i,
                engineSpan = EngineCandidateSpan(0, code.length, "you ji an en"),
            )
        }
        val exactEngine = CandidateItem(
            text = "有机",
            comment = "you ji",
            index = 20,
            engineSpan = EngineCandidateSpan(0, 5, "you ji"),
        )
        val singleChar = CandidateItem(
            text = "有",
            comment = "you",
            index = 21,
            engineSpan = EngineCandidateSpan(0, 3, "you"),
        )
        val snap = MultiKeySnapshotBuilder.build(
            local = EngineLocalState(code, 0, code, "", code),
            wantGroups = true,
            candidatesOverride = overLongEngine + exactEngine + singleChar,
            phonetics = phonetics,
        )
        val recTexts = snap.recommend.map { it.text }
        assertEquals("长句猜0", recTexts[0])
        val exactIdx = recTexts.indexOf("有机")
        val firstSingleIdx = recTexts.indexOfFirst { it.length == 1 }
        assertTrue("精確確認詞『有机』應保留在展開列表且排在首段單字之前（exact=$exactIdx, single=$firstSingleIdx）", exactIdx > 0 && (firstSingleIdx < 0 || exactIdx < firstSingleIdx))
    }

    @Test
    fun confirmedRecommendationLayerFiltersKaomojiOutOfZone1AndNeverFabricatesCombos() {
        val code = "935426" // ye jian
        val phonetics = listOf(
            PhoneticSelection("ye", "93", false),
            PhoneticSelection("jian", "5426", false),
        )
        val engine = listOf(
            CandidateItem("夜间", "ye jian", 0, engineSpan = EngineCandidateSpan(0, 6, "ye jian")),
            CandidateItem(">ㅂ<", "ye", 1, engineSpan = EngineCandidateSpan(0, 2, "ye"), openccModified = true),
            CandidateItem("夜", "ye", 2, engineSpan = EngineCandidateSpan(0, 2, "ye")),
        )
        val snap = MultiKeySnapshotBuilder.build(
            local = EngineLocalState(code, 0, code, "", code),
            wantGroups = true,
            candidatesOverride = engine,
            phonetics = phonetics,
        )
        val recTexts = snap.recommend.map { it.text }
        assertEquals("引擎真詞『夜间』必須保持首位", "夜间", recTexts.first())
        assertTrue("App 側不再硬造確認態組合詞", snap.recommend.none { it.segment == CONFIRM_COMBO_SEGMENT })
        val singleIdx = recTexts.indexOf("夜")
        val kaomojiIdx = recTexts.indexOf(">ㅂ<")
        assertTrue("顏文字必須排在常用單字之後（single=$singleIdx, kaomoji=$kaomojiIdx）", singleIdx == 1 && kaomojiIdx > singleIdx)
    }

    @Test
    fun singleSyllableConfirmKeepsHighFreqCharsVisibleOnFirstBarScreen() {
        val multiWords = (1..15).map { idx ->
            CandidateItem("词$idx", "de ci", idx - 1, engineSpan = EngineCandidateSpan(0, 4, "de ci"))
        }
        val deChar = CandidateItem("的", "de", 15, engineSpan = EngineCandidateSpan(0, 2, "de"))
        val snap9 = MultiKeySnapshotBuilder.build(
            local = EngineLocalState("3324", 0, "3324", "", "3324"),
            wantGroups = true,
            candidatesOverride = multiWords + deChar,
            phonetics = listOf(PhoneticSelection("de", "33", false)),
            profile = MultiKeyProfile.Mandarin9Key,
        )
        val deBarIdx = snap9.barItems.indexOfFirst { it.text == "的" }
        assertTrue("9 鍵確認 de 時「的」必須出現在候選條第 5 位以內（actual=$deBarIdx, bar=${snap9.barItems.map { it.text }}）", deBarIdx in 0..4)

        val snap9Lead = MultiKeySnapshotBuilder.build(
            local = EngineLocalState("3324", 0, "3324", "", "3324"),
            wantGroups = true,
            candidatesOverride = listOf(deChar.copy(index = 0)) + multiWords,
            phonetics = listOf(PhoneticSelection("de", "33", false)),
            profile = MultiKeyProfile.Mandarin9Key,
        )
        assertEquals("引擎原生排首位的「的」必須保持 #0", "的", snap9Lead.barItems.first().text)
    }

    @Test
    fun singleSyllableConfirmPreservesEngineLongSentencesAndShortWords() {
        val code = "92642643546426"
        val engine = listOf(
            CandidateItem("药膏盒里面", "yao gao he li mian", 0, engineSpan = EngineCandidateSpan(0, code.length, "yao gao he li mian")),
            CandidateItem("约稿盒里面", "yao gao he li mian", 1, engineSpan = EngineCandidateSpan(0, code.length, "yao gao he li mian")),
            CandidateItem("药膏", "yao gao", 2, engineSpan = EngineCandidateSpan(0, 6, "yao gao")),
            CandidateItem("约稿", "yao gao", 3, engineSpan = EngineCandidateSpan(0, 6, "yao gao")),
        )
        val snap = MultiKeySnapshotBuilder.build(
            local = EngineLocalState(code, 0, code, "", code),
            wantGroups = true,
            candidatesOverride = engine,
            phonetics = listOf(PhoneticSelection("yao", "926", false)),
        )
        val barTexts = snap.barItems.map { it.text }
        assertEquals("首位應保持引擎最優長句", "药膏盒里面", barTexts[0])
        assertTrue("引擎次優長句應保留而非被前端砍掉", "约稿盒里面" in barTexts)
        assertTrue("2~4 字短詞「药膏」應保留在候選條內", "药膏" in barTexts)
        assertTrue("2~4 字短詞「约稿」應保留在候選條內", "约稿" in barTexts)
    }
}
