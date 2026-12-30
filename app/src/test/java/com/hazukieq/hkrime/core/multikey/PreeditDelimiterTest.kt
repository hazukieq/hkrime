package com.hazukieq.hkrime.core.multikey

import com.hazukieq.hkrime.core.panel.CandidateItem
import com.hazukieq.hkrime.core.panel.EngineCandidateSpan
import com.hazukieq.hkrime.core.panel.PanelSnapshot
import com.hazukieq.hkrime.core.panel.PanelSnapshotCommon
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

class PreeditDelimiterTest {

    private var prevProfile: MultiKeyProfile = MultiKeyProfile.active
    private var prevSpec: PhonologySpec = PhonologySpec.active

    private val hakkaSpec = PhonologySpec.fromJson(
        """
        {"present":true,"multigraphs":["th","nz","ng"],"initialOnlyTokens":["th","nz","ng"],
         "singles":["b","c","d","f","g","h","j","k","l","m","n","p","q","s","t","v","z"],
         "zeroVowels":["a","e","i","o","u"],"syllabicConsonants":["m","ng"],
         "suffixOnly":["r"],"abbrevEnabled":true,"abbrevIncludeZeroVowels":false}
        """.trimIndent(),
    )

    @Before
    fun setUp() {
        prevProfile = MultiKeyProfile.active
        prevSpec = PhonologySpec.active
        MultiKeyTokenBindings.update(emptyMap())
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
    fun nineKeyPreservesExplicitApostropheInPreedit() {
        MultiKeyProfile.active = MultiKeyProfile.Mandarin9Key
        assertEquals("ni'", MultiKeyProfile.Mandarin9Key.rewritePreedit("64 ‸", "你", "ni", rawInput = "64'"))
        assertEquals("ni'h", MultiKeyProfile.Mandarin9Key.rewritePreedit("64 4‸", "你好", "ni hao", rawInput = "64'4"))
        assertEquals("ni'hao", MultiKeyProfile.Mandarin9Key.rewritePreedit("64 426‸", "你好", "ni hao", rawInput = "64'426"))
        assertEquals("ni hao", MultiKeyProfile.Mandarin9Key.rewritePreedit("64 426‸", "你好", "ni hao", rawInput = "64426"))
    }

    @Test
    fun qwertyRestoresExplicitApostropheWithoutTouchingAutoSpaces() {
        assertEquals("an'", PanelSnapshotCommon.restoreDelimiters("an ‸", "an'"))
        assertEquals("an'ki", PanelSnapshotCommon.restoreDelimiters("an ki‸", "an'ki"))
        assertEquals("an ki", PanelSnapshotCommon.restoreDelimiters("an ki", "anki"))
    }

    @Test
    fun confirmedPhoneticPreeditPreservesTrailingAndInfixApostrophe() {
        MultiKeyProfile.active = MultiKeyProfile.Mandarin9Key
        val tai = listOf(PhoneticSelection("tai", "824", false))
        PreeditPresentation.invalidate("", tai)
        assertEquals("tai'", PreeditPresentation.render("824 ‸", "824'"))
        assertEquals("tai'ge", PreeditPresentation.render("824 43‸", "824'43", "太哥", "tai ge"))
        PreeditPresentation.invalidate("")
    }

    @Test
    fun composingCodeCapBlocksExtraAppendsAboveLimitWhileAllowingControlKeys() {
        val under = "a".repeat(CompositionInput.MAX_CODE_LENGTH - 1)
        val atLimit = "a".repeat(CompositionInput.MAX_CODE_LENGTH)
        assertFalse(CompositionInput.isCodeLimitReached(under))
        assertTrue(CompositionInput.isCodeLimitReached(atLimit))
        assertFalse(CompositionInput.shouldBlockOverLimit(under, 'b'.code, allowAppend = true))
        assertTrue(CompositionInput.shouldBlockOverLimit(atLimit, 'b'.code, allowAppend = true))
        assertTrue(CompositionInput.shouldBlockOverLimit(atLimit, '\''.code, allowAppend = true))
        assertFalse(CompositionInput.shouldBlockOverLimit(atLimit, 0xff08, allowAppend = true))
        assertFalse(CompositionInput.shouldBlockOverLimit(atLimit, ' '.code, allowAppend = true))
        assertFalse(CompositionInput.shouldBlockOverLimit(atLimit, 'b'.code, allowAppend = false))
    }

    @Test
    fun tokenSetRewriteDecodesUncoveredTailWithoutLeakingRawHandles() {
        PhonologySpec.updateActive(hakkaSpec)
        val profile = MultiKeyProfile.forSchemaDriven("12key")
        MultiKeyProfile.active = profile
        MultiKeyTokenBindings.update(
            mapOf(
                'A' to listOf("g", "h", "i"),
                'B' to listOf("m", "n", "o"),
                'C' to listOf("k", "l"),
                'D' to listOf("ng"),
                'E' to listOf("a", "b", "c"),
                'F' to listOf("d", "e", "f"),
            ),
        )
        val rendered = profile.rewritePreedit(
            raw = "go loiDEFAB‸",
            firstText = "过来",
            firstComment = "go loi",
            rawInput = "ABCBADEFAB",
        )!!
        assertTrue("Expected go loi prefix: $rendered", rendered.startsWith("go loi "))
        assertFalse("Raw handle letters must not leak into preedit: $rendered", rendered.any { it in 'A'..'Z' })
        assertTrue("Decoded tail should contain decoded onset ng: $rendered", rendered.contains("ng"))
    }

    @Test
    fun onctDigraphDelimiterNeverDropsOrFlickersOnConfirmAndBackspace() {
        PhonologySpec.updateActive(hakkaSpec)
        MultiKeyProfile.active = MultiKeyProfile.forSchemaDriven("12key")
        MultiKeyTokenBindings.update(
            mapOf(
                'J' to listOf("ng"),
                'C' to listOf("g", "h", "i"),
            ),
        )
        fun onctSnap(input: String, raw: String, text: String, comment: String, verts: List<Int>): PanelSnapshot {
            val item = CandidateItem(
                text = text,
                comment = comment,
                index = 0,
                engineSpan = EngineCandidateSpan(0, verts.last(), comment, verts),
            )
            return PanelSnapshot(
                input = input,
                consumedEnd = 0,
                remaining = input,
                groups = emptyList(),
                fallback = null,
                barEntries = listOf(item),
                previewText = text,
                inlineText = text,
                rawPreedit = raw,
                contextKey = input,
            )
        }

        PreeditPresentation.publish(onctSnap("J'", "ng‸", "五", "ng", listOf(0, 1)), "")
        assertEquals("ng'", PreeditPresentation.render("ng‸", "J'"))
        PreeditPresentation.publish(onctSnap("J'", "ng‸", "五", "ng", listOf(0, 2)), "")
        assertEquals("ng'", PreeditPresentation.render("ng‸", "J'"))

        PreeditPresentation.publish(onctSnap("J'C", "ng g‸", "五個", "ng ge", listOf(0, 1, 3)), "")
        assertEquals("ng'g", PreeditPresentation.render("ng g‸", "J'C"))
        PreeditPresentation.publish(onctSnap("J'C", "ng g‸", "五個", "ng ge", listOf(0, 2, 3)), "")
        assertEquals("ng'g", PreeditPresentation.render("ng g‸", "J'C"))

        PreeditPresentation.publish(onctSnap("JC", "ng g‸", "五個", "ng ge", listOf(0, 1, 2)), "")
        assertEquals("ng g", PreeditPresentation.render("ng g‸", "JC"))

        val noQuotePhonetics = listOf(
            PhoneticSelection("ng", "J", true),
            PhoneticSelection("h", "C", true),
        )
        PreeditPresentation.invalidate("", noQuotePhonetics)
        val renderedNoQuote = PreeditPresentation.render("ng h‸", "JC", "五好", "ng hau")
        assertEquals("ng h", renderedNoQuote)
        assertEquals(0 to 4, PreeditPresentation.confirmedUnderlineRange(renderedNoQuote!!))

        val withQuotePhonetics = listOf(
            PhoneticSelection("ng", "J", true),
            PhoneticSelection("h", "'C", true),
        )
        PreeditPresentation.invalidate("", withQuotePhonetics)
        val renderedWithQuote = PreeditPresentation.render("ng h‸", "J'C", "五好", "ng hau")
        assertEquals("ng'h", renderedWithQuote)
        assertEquals(0 to 4, PreeditPresentation.confirmedUnderlineRange(renderedWithQuote!!))

        assertEquals("ng'", PreeditPresentation.renderReadableCode("J'"))
        assertEquals("ng'g", PreeditPresentation.renderReadableCode("J'C"))
    }

    @Test
    fun onctSpanNeverLeaksUntypedFinalsAndRespectsExplicitDelimiter() {
        PhonologySpec.updateActive(hakkaSpec)
        MultiKeyProfile.active = MultiKeyProfile.forSchemaDriven("12key")
        MultiKeyTokenBindings.update(
            mapOf(
                'A' to listOf("ng"),
                'D' to listOf("a", "b", "c"),
                'E' to listOf("g", "h", "i"),
            ),
        )
        fun onctSnap(input: String, raw: String, text: String, comment: String, verts: List<Int>): PanelSnapshot {
            val item = CandidateItem(
                text = text,
                comment = comment,
                index = 0,
                engineSpan = EngineCandidateSpan(0, verts.last(), comment, verts),
            )
            return PanelSnapshot(
                input = input,
                consumedEnd = 0,
                remaining = input,
                groups = emptyList(),
                fallback = null,
                barEntries = listOf(item),
                previewText = text,
                inlineText = text,
                rawPreedit = raw,
                contextKey = input,
            )
        }

        assertEquals("nga", PreeditPresentation.materializeSyllableForSpan("AD", "ngai", MultiKeyProfile.active))
        assertEquals("ngai", PreeditPresentation.materializeSyllableForSpan("ADE'", "ngai", MultiKeyProfile.active))

        PreeditPresentation.publish(onctSnap("ADE'E", "nga g g‸", "我个个", "ngai ge ge", listOf(0, 2, 4, 5)), "")
        assertEquals("nga g'g", PreeditPresentation.render("nga g g‸", "ADE'E"))

        PreeditPresentation.publish(onctSnap("ADE'E", "ngai g‸", "吾个", "ngai ge", listOf(0, 4, 5)), "")
        assertEquals("ngai'g", PreeditPresentation.render("ngai g‸", "ADE'E"))

        val confirmedNgai = listOf(PhoneticSelection("ngai", "ADE", false))
        PreeditPresentation.invalidate("", confirmedNgai)
        assertEquals("ngai'g", PreeditPresentation.render("ngai g‸", "ADE'E", "吾个", "ngai ge"))
        assertEquals("ngai'", PreeditPresentation.render("ngai‸", "ADE'"))
    }

    @Test
    fun hkCoreTokenSetWithoutOnctVerticesPreservesTrailingAndInternalDelimiterWithDigraphOnset() {
        PhonologySpec.updateActive(hakkaSpec)
        MultiKeyProfile.active = MultiKeyProfile.forSchemaDriven("12key")
        MultiKeyTokenBindings.update(
            mapOf(
                'A' to listOf("ng"),
                'B' to listOf("a", "b", "c"),
                'C' to listOf("d", "e", "f"),
                'D' to listOf("g", "h", "i"),
                'E' to listOf("q", "t"),
                'F' to listOf("v", "u", "r"),
                'G' to listOf("k", "l"),
            ),
        )
        fun hkCoreSnap(input: String, raw: String, text: String, comment: String): PanelSnapshot {
            val item = CandidateItem(
                text = text,
                comment = comment,
                index = 0,
                engineSpan = EngineCandidateSpan(0, input.length, comment, emptyList()),
            )
            return PanelSnapshot(
                input = input,
                consumedEnd = 0,
                remaining = input,
                groups = emptyList(),
                fallback = null,
                barEntries = listOf(item),
                previewText = text,
                inlineText = text,
                rawPreedit = raw,
                contextKey = input,
            )
        }

        PreeditPresentation.publish(hkCoreSnap("ABCD'", "nga di'", "我知", "nga di"), "")
        assertEquals("nga di'", PreeditPresentation.render("nga di'", "ABCD'"))

        PreeditPresentation.publish(hkCoreSnap("ABCD'EBFG", "nga di tau l", "我知道了", "nga di tau liau"), "")
        assertEquals("nga di'tau l", PreeditPresentation.render("nga di tau l", "ABCD'EBFG"))
    }
}
