package com.hazukieq.hkrime.core.multikey

import com.hazukieq.hkrime.core.panel.CandidateItem
import com.hazukieq.hkrime.core.panel.PanelSnapshot
import com.hazukieq.hkrime.core.panel.SyllableGroup
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

class PreeditPresentationTest {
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

    private fun frame(code: String, text: String, reading: String, raw: String = code + "\u2038") =
        PanelSnapshot(
            code,
            0,
            code,
            emptyList(),
            null,
            barEntries = listOf(CandidateItem(text, reading, 0)),
            previewText = text,
            inlineText = text,
            rawPreedit = raw,
            contextKey = code,
        )

    @Test
    fun panelOpeningDoesNotChangeDisplayedPreeditOrSelectedPrefix() {
        val bar = frame("43", "哥", "ge")
        assertTrue(PreeditPresentation.publish(bar, "太"))
        assertEquals("太ge", PreeditPresentation.render("43\u2038", "43", "好", "hao"))
        assertFalse(
            PreeditPresentation.publish(
                bar.copy(groups = listOf(SyllableGroup("ge", listOf("ge"), bar.barItems))),
                "太",
            ),
        )
        assertEquals("太哥", PreeditPresentation.preview("43\u2038", "43"))
    }

    @Test
    fun stalePreferredCommentCannotRenderDifferentInputOrNativeSelection() {
        PreeditPresentation.publish(frame("824", "太", "tai"), "")
        assertEquals("ge", PreeditPresentation.render("43\u2038", "43", "哥", "ge"))
        // 即使原碼不變，原生選中前綴已不同，也不能復用舊快照的 tai
        val rendered = PreeditPresentation.render("太 ge\u2038", "824", "哥", "")
        assertEquals("太 ge", rendered)
    }

    @Test
    fun pendingSurvivesEmptyRawFrameButCancelClearsIt() {
        PreeditPresentation.invalidate("太")
        assertEquals("太", PreeditPresentation.render("\u2038", ""))
        assertEquals("太", PreeditPresentation.render(null, ""))
        PreeditPresentation.invalidate("")
        assertNull(PreeditPresentation.render(null, ""))
    }

    @Test
    fun preferredFrameIsPublishedAtomicallyAndInvalidatedBeforeNewKeys() {
        PreeditPresentation.publish(frame("43", "哥", "ge"), "太")
        PreeditPresentation.invalidate("太")
        assertEquals("太he", PreeditPresentation.render("43\u2038", "43", "和", "he"))
        assertTrue(PreeditPresentation.preview("54\u2038", "54").startsWith("太"))
    }

    @Test
    fun tokenBindingsAlignNgFinalWithoutCorruptingTrailingNzin() {
        val hakkaSpec = PhonologySpec.fromJson(
            """
            {"present":true,"multigraphs":["th","nz","ng"],"initialOnlyTokens":["th","nz","ng"],
             "singles":["b","c","d","f","g","h","j","k","l","m","n","p","q","s","t","v","z"],
             "zeroVowels":["a","e","i","o","u"],"syllabicConsonants":["m","ng"],
             "suffixOnly":["r"],"abbrevEnabled":true,"abbrevIncludeZeroVowels":false}
            """.trimIndent(),
        )
        PhonologySpec.updateActive(hakkaSpec)
        val profile = MultiKeyProfile.forSchemaDriven("12key")
        MultiKeyProfile.active = profile
        MultiKeyTokenBindings.update(
            mapOf(
                'A' to listOf("a", "b", "c"),
                'B' to listOf("d", "e", "f"),
                'C' to listOf("ng"),
                'D' to listOf("g", "h", "i"),
                'E' to listOf("z"),
                'F' to listOf("u", "v"),
                'G' to listOf("m", "n", "o"),
                'H' to listOf("q", "t"),
                'I' to listOf("nz"),
            ),
        )
        val code4KeyNg = "CADBEFGDDBHIDG"
        val rendered4 = profile.rewritePreedit(
            raw = "nga he zung get nzin\u2038",
            firstText = "我系中国人",
            firstComment = "nga he zung get nzin",
            rawInput = code4KeyNg,
        )
        assertEquals("nga he zung get nzin", rendered4)
        assertEquals("EFGD", profile.codeOf("zung"))
        assertEquals("CGGD", profile.codeOf("ngong"))
        assertEquals(4, profile.resolveExactCodeLength("zung", "EFGD"))
        assertNull(profile.resolveExactCodeLength("zung", "EFC"))
    }

    @Test
    fun undoPhoneticFromCachedSnapshotRendersRestoredPreeditDespiteStaleEngineRaw() {
        MultiKeyProfile.active = MultiKeyProfile.forSchemaDriven("12key")
        MultiKeyTokenBindings.update(
            mapOf(
                'A' to listOf("m", "n", "o"),
                'B' to listOf("g", "h", "i"),
                'C' to listOf("a", "b", "c"),
                'D' to listOf("t", "u", "v"),
            ),
        )
        val cachedNiHau = frame(code = "ABBCD", text = "你好", reading = "ni hau", raw = "ni hau")
        assertTrue(PreeditPresentation.publish(cachedNiHau, ""))
        assertEquals(
            "ni hau",
            PreeditPresentation.render(
                raw = "m giau",
                input = "ABBCD",
                engineText = "唔教",
                engineComment = "m giau",
            ),
        )
        val confirmedM = PanelSnapshot(
            input = "ABBCD",
            consumedEnd = 0,
            remaining = "ABBCD",
            groups = emptyList(),
            fallback = null,
            barEntries = listOf(CandidateItem("唔教", "m giau", 0)),
            recommend = listOf(CandidateItem("唔教", "m giau", 0)),
            previewText = "唔教",
            inlineText = "唔教",
            rawPreedit = "m giau",
            contextKey = "ABBCD",
            phonetics = listOf(PhoneticSelection("m", "A", false)),
        )
        assertNull(MultiKeySnapshotBuilder.optimisticPhonetic(confirmedM, "ABBCD", emptyList()))
    }

    @Test
    fun nineKeyUndoPhoneticRendersRestoredPreeditDespiteStaleEngineRaw() {
        MultiKeyProfile.active = MultiKeyProfile.Mandarin9Key
        val cachedNiHao = frame(code = "64426", text = "你好", reading = "ni hao", raw = "ni hao")
        assertTrue(PreeditPresentation.publish(cachedNiHao, ""))
        assertEquals(
            "ni hao",
            PreeditPresentation.render(
                raw = "mi gao",
                input = "64426",
                engineText = "米糕",
                engineComment = "mi gao",
            ),
        )
    }

    @Test
    fun nineKeyRendersFullPreeditOnFreshFrameAndEmptyFirstKeyRaw() {
        MultiKeyProfile.active = MultiKeyProfile.Mandarin9Key
        val firstKey = frame(code = "3", text = "发", reading = "fa", raw = "f")
        assertTrue(PreeditPresentation.publish(firstKey, ""))
        assertEquals("f", PreeditPresentation.render(raw = "", input = "3"))

        val fourthKey = frame(code = "3264", text = "放", reading = "fang", raw = "fang")
        assertTrue(PreeditPresentation.publish(fourthKey, ""))
        assertEquals(
            "fang",
            PreeditPresentation.render(
                raw = "fan",
                input = "3264",
                engineText = "反",
                engineComment = "fan",
            ),
        )

        val multiSyl = frame(
            code = "88742694664",
            text = "图片中",
            reading = "tu pian zhong",
            raw = "tu pian zhong",
        )
        assertTrue(PreeditPresentation.publish(multiSyl, ""))
        assertEquals(
            "tu pian zhong",
            PreeditPresentation.render(
                raw = "tu pian yi mo",
                input = "88742694664",
                engineText = "图片一模",
                engineComment = "tu pian yi mo",
            ),
        )

        val trailingDelim = frame(code = "64'", text = "你", reading = "ni", raw = "ni")
        assertTrue(PreeditPresentation.publish(trailingDelim, ""))
        assertEquals("ni'", PreeditPresentation.render(raw = "ni", input = "64'"))

        val midDelim = frame(code = "64'426", text = "你好", reading = "ni hao", raw = "ni hao")
        assertTrue(PreeditPresentation.publish(midDelim, ""))
        assertEquals("ni'hao", PreeditPresentation.render(raw = "ni hao", input = "64'426"))
    }
}
