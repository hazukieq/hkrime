package com.hazukieq.hkrime.core.multikey

import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

class MultiKeyProfileTest {

    private var prevProfile: MultiKeyProfile = MultiKeyProfile.active
    private var prevSpec: PhonologySpec = PhonologySpec.active

    @Before
    fun setUp() {
        prevProfile = MultiKeyProfile.active
        prevSpec = PhonologySpec.active
    }

    @After
    fun tearDown() {
        MultiKeyProfile.syllableSortModeOverrideForTest = null
        MultiKeyTokenBindings.update(emptyMap())
        PhonologySpec.updateActive(prevSpec)
        MultiKeyProfile.active = prevProfile
    }

    @Test
    fun mandarin9KeyPartialSelectionKeepsRemainingBaWithoutEarlyCommit() {
        MultiKeyProfile.active = MultiKeyProfile.Mandarin9Key
        MultiKeyTokenBindings.update(emptyMap())
        val fullCode = "82453725322" // tai(824) ke(53) pa(72) le(53) ba(22)

        val end = CandidateInputBoundary.selectedInputEnd("tai ke pa le", fullCode)
        assertEquals(9, end)
        assertFalse(CompositionInput.coversFullCode(fullCode, end!!))
        assertEquals("22", CandidateInputBoundary.remainingCodeAfter("tai ke pa le", fullCode))

        val fullEnd = CandidateInputBoundary.selectedInputEnd("tai ke pa le ba", fullCode)
        assertEquals(11, fullEnd)
        assertTrue(CompositionInput.coversFullCode(fullCode, fullEnd!!))
    }

    @Test
    fun mandarin9KeyConfirmPhoneticAdvancesLeftRailStepByStep() {
        MultiKeyProfile.active = MultiKeyProfile.Mandarin9Key
        MultiKeyTokenBindings.update(emptyMap())
        val fullCode = "82453725322"

        val step0 = MultiKeySnapshotBuilder.confirmGroups(fullCode, emptyList(), MultiKeyProfile.Mandarin9Key).map { it.reading }
        assertTrue("tai should appear in step 0: $step0", "tai" in step0)
        assertTrue("t should appear in step 0: $step0", "t" in step0)
        assertFalse("u must not appear as Mandarin initial", "u" in step0)

        val first = PhoneticSelection.resolve("tai", fullCode, initialOnly = false)!!
        assertEquals("824", first.code)
        assertEquals("53725322", PhoneticSelection.pending(fullCode, listOf(first)))

        val step1 = MultiKeySnapshotBuilder.confirmGroups(fullCode, listOf(first), MultiKeyProfile.Mandarin9Key).map { it.reading }
        assertTrue("ke should appear after confirming tai: $step1", "ke" in step1)
        assertTrue("le should appear after confirming tai: $step1", "le" in step1)
        assertTrue("k should appear after confirming tai: $step1", "k" in step1)

        val second = PhoneticSelection.resolve("ke", "53725322", initialOnly = false)!!
        assertEquals("53", second.code)
        assertEquals("725322", PhoneticSelection.pending(fullCode, listOf(first, second)))

        val step2 = MultiKeySnapshotBuilder.confirmGroups(fullCode, listOf(first, second), MultiKeyProfile.Mandarin9Key).map { it.reading }
        assertTrue("pa should appear after confirming tai+ke: $step2", "pa" in step2)
    }

    @Test
    fun mandarin9KeyWxyzMnoProducesOnlyValidSyllablesAndComboInitials() {
        MultiKeyProfile.active = MultiKeyProfile.Mandarin9Key
        MultiKeyTokenBindings.update(emptyMap())
        val code = "96" // wxyz + mno

        assertEquals(listOf("wo", "yo"), MultiKeyProfile.Mandarin9Key.syllablesCompletingPrefix(code))
        assertEquals(listOf("w", "x", "y", "z"), InitialDisambiguation.choices(code))
        assertFalse(MultiKeyProfile.Mandarin9Key.allowLongCodeSynthesis)

        assertEquals(2, CandidateInputBoundary.selectedInputEnd("wo men", code))
        assertEquals(2, CandidateInputBoundary.selectedInputEnd("zen me", code))

        val w = PhoneticSelection.resolve("w", code, initialOnly = true)!!
        assertEquals("9", w.code)
        assertEquals("6", PhoneticSelection.pending(code, listOf(w)))
        assertEquals(listOf("m", "n", "o"), InitialDisambiguation.choices("6"))
        assertEquals("~w", PhoneticSelection.constraint(listOf(w)))
    }

    @Test
    fun schemaDriven12KeyDynamicTokenBindingsDecoupleAppFromManualKeyEncodings() {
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
                'A' to listOf("th"),
                'B' to listOf("a", "b", "c"),
                'C' to listOf("m", "n", "o"),
                'D' to listOf("d", "e", "f"),
                'E' to listOf("v", "u", "r"),
            ),
        )
        val handles = "ABCDEC" // th-a-m d-u-n
        assertTrue(CompositionInput.isCodeString(handles))
        assertEquals("th", profile.keyLetters('A'))
        assertEquals(listOf("th"), profile.keyInitialUnits('A', isLast = false))
        assertEquals("ABC", profile.codeOf("tham"))
        assertEquals("ABCDEC", profile.codeOf("tham") + profile.codeOf("dun"))

        val end = CandidateInputBoundary.selectedInputEnd("tham", handles)
        assertEquals(3, end)
        assertEquals("DEC", CandidateInputBoundary.remainingCodeAfter("tham", handles))

        assertEquals(listOf("th"), InitialDisambiguation.choices(handles))
        assertEquals("th", profile.fallbackLetter('A'))
        assertEquals("v", profile.fallbackLetter('E'))
    }

    @Test
    fun mandarin9KeyDynamicTokenBindingsDecoupleAppFromDigitEncodings() {
        MultiKeyProfile.active = MultiKeyProfile.Mandarin9Key
        MultiKeyTokenBindings.update(
            mapOf(
                'A' to listOf("t", "u", "v"),
                'B' to listOf("a", "b", "c"),
                'C' to listOf("g", "h", "i"),
                'D' to listOf("j", "k", "l"),
                'E' to listOf("d", "e", "f"),
            ),
        )
        val handles = "ABCDE" // t-a-i k-e
        assertTrue(CompositionInput.isCodeString(handles))
        assertEquals("tuv", MultiKeyProfile.Mandarin9Key.keyLetters('A'))
        assertEquals("ABC", MultiKeyProfile.Mandarin9Key.codeOf("tai"))
        assertEquals("ABCDE", MultiKeyProfile.Mandarin9Key.codeOf("tai") + MultiKeyProfile.Mandarin9Key.codeOf("ke"))
        assertTrue("tai" in MultiKeyProfile.Mandarin9Key.exactSyllables("ABC"))
        assertEquals(listOf("t"), InitialDisambiguation.choices(handles))

        val end = CandidateInputBoundary.selectedInputEnd("tai", handles)
        assertEquals(3, end)
        assertEquals("DE", CandidateInputBoundary.remainingCodeAfter("tai", handles))
        assertEquals(5, CandidateInputBoundary.selectedInputEnd("tai ke", handles))
    }

    @Test
    fun mandarin9KeyConfirmGroupsNeverReorderBetweenInitialAndSyllable() {
        MultiKeyProfile.active = MultiKeyProfile.Mandarin9Key
        MultiKeyTokenBindings.update(emptyMap())
        val code = "3" // def：e 為獨立音節，d/f 為聲母
        val initial = MultiKeySnapshotBuilder.confirmGroups(code, emptyList(), MultiKeyProfile.Mandarin9Key).map { it.reading }
        val afterE = MultiKeySnapshotBuilder.confirmGroups(
            code,
            listOf(PhoneticSelection("e", code, initialOnly = false)),
            MultiKeyProfile.Mandarin9Key,
        ).map { it.reading }
        val afterF = MultiKeySnapshotBuilder.confirmGroups(
            code,
            listOf(PhoneticSelection("f", code, initialOnly = true)),
            MultiKeyProfile.Mandarin9Key,
        ).map { it.reading }
        val afterD = MultiKeySnapshotBuilder.confirmGroups(
            code,
            listOf(PhoneticSelection("d", code, initialOnly = true)),
            MultiKeyProfile.Mandarin9Key,
        ).map { it.reading }
        assertEquals(listOf("d", "e", "f"), initial)
        assertEquals("選中 e 後順序必須恆定不重排", initial, afterE)
        assertEquals("再選中 f 後順序必須恆定不重排", initial, afterF)
        assertEquals("再選中 d 後順序必須恆定不重排", initial, afterD)
    }

    @Test
    fun resolveExactCodeLengthMatchesActualHandlesEvenWithOverlappingBindings() {
        MultiKeyProfile.active = MultiKeyProfile.Mandarin9Key
        MultiKeyTokenBindings.update(
            mapOf(
                'B' to listOf("ng", "n", "m"),
                'D' to listOf("g", "h", "i"),
                'E' to listOf("w", "x", "y", "z"),
                'F' to listOf("d", "e", "f"),
                'H' to listOf("m", "n", "o"),
            ),
        )
        assertEquals(4, MultiKeyProfile.Mandarin9Key.resolveExactCodeLength("zhen", "EDFHFF"))
        assertEquals(2, MultiKeyProfile.Mandarin9Key.resolveExactCodeLength("me", "HFF"))
        assertEquals(3, MultiKeyProfile.Mandarin9Key.resolveExactCodeLength("zhe", "EDFHFF"))
    }

    @Test
    fun schemaDrivenAtomicOnsetBlocksCodaReuseOfInitialOnlyTokens() {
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
                'A' to listOf("ng"),
                'B' to listOf("m", "n", "o"),
                'C' to listOf("g", "h", "i"),
                'D' to listOf("a", "b", "c"),
                'E' to listOf("z", "j"),
                'F' to listOf("v", "u", "r"),
            ),
        )
        // 聲母 ng 使用專屬鍵 A，但韻尾 -ng 必須拆為 B(n)+C(g)，嚴禁復用 initialOnlyToken 'A'
        assertEquals("EFBC", profile.codeOf("zung"))
        assertEquals("ABBC", profile.codeOf("ngong"))
        assertEquals(4, profile.resolveExactCodeLength("zung", "EFBC"))
        assertEquals(null, profile.resolveExactCodeLength("zung", "EFA"))
        assertEquals(4, profile.resolveExactCodeLength("mang", "BDBC"))
    }

    @Test
    fun syllableSortModeWeightVsAlphaForMandarin9Key() {
        val mandarinSpec = PhonologySpec.fromJson(
            """{"present":true,"multigraphs":["zh","ch","sh"],"initialOnlyTokens":[],"zeroVowels":["a","e","o"]}""",
        )
        assertFalse(mandarinSpec.isInitialOnlyToken("zh"))

        MultiKeyProfile.active = MultiKeyProfile.Mandarin9Key
        MultiKeyTokenBindings.update(emptyMap())
        MultiKeyProfile.syllableSortModeOverrideForTest = "weight"
        val manWeight = MultiKeyProfile.Mandarin9Key.syllablesCompletingPrefix("9426")
        assertTrue("9鍵應正常拼入 zhan/zhao（z+h不應被誤攔截）: $manWeight", "zhan" in manWeight && "zhao" in manWeight)
        val groups = listOf(listOf("xian", "xiao", "zhan", "zhao"), listOf("xia", "zha"), listOf("yi", "zi", "xi"))
        groups.zipWithNext().forEach { (longer, shorter) ->
            assertTrue(manWeight.toString(), manWeight.containsAll(longer + shorter))
            assertTrue(manWeight.toString(), longer.maxOf { manWeight.indexOf(it) } < shorter.minOf { manWeight.indexOf(it) })
        }
        assertTrue("9鍵同 2 鍵內 yi 須在 zi 前: $manWeight", manWeight.indexOf("yi") in 0 until manWeight.indexOf("zi"))

        MultiKeyProfile.syllableSortModeOverrideForTest = "alpha"
        val manAlpha = MultiKeyProfile.Mandarin9Key.syllablesCompletingPrefix("9426")
        val manLen4Alpha = manAlpha.filter { it in setOf("xian", "zhan") }
        assertEquals("9鍵 alpha 模式同 4 鍵按字母序: $manLen4Alpha", listOf("xian", "zhan"), manLen4Alpha)
        assertTrue("9鍵 alpha 模式 4 鍵仍須在 2 鍵 xi 前: $manAlpha", manAlpha.indexOf("zhan") in 0 until manAlpha.indexOf("xi"))
    }
}
