package com.hazukieq.hkrime.core.multikey

import com.hazukieq.hkrime.core.panel.EngineLocalState
import org.junit.After
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/**
 * Reproduces silent candidate-bar tap drops after:
 * type syllables -> accidental extra key -> Backspace -> tap candidate.
 */
class CandidateBarTapDropReproTest {

    private lateinit var prevProfile: MultiKeyProfile
    private lateinit var prevSpec: PhonologySpec
    private lateinit var prevBindings: Map<Char, List<String>>

    @Before
    fun setUp() {
        prevProfile = MultiKeyProfile.active
        prevSpec = PhonologySpec.active
        prevBindings = MultiKeyTokenBindings.snapshot()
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
                'A' to listOf("a", "b", "c"),
                'B' to listOf("d", "e", "f"),
                'C' to listOf("g", "h", "i"),
                'D' to listOf("m", "n", "o"),
                'E' to listOf("v", "u", "r"),
            ),
        )
        MultiKeyProfile.active = MultiKeyProfile.forSchemaDriven("12key")
    }

    @After
    fun tearDown() {
        MultiKeyProfile.active = prevProfile
        PhonologySpec.updateActive(prevSpec)
        MultiKeyTokenBindings.update(prevBindings)
    }

    @Test
    fun staleRawPreeditInContextKeyRejectsValidCandidateTap() {
        // State A: typed 4 keys, snapshot cached with rawPreedit="ni ha"
        val localA = EngineLocalState(
            input = "DCCA",
            consumedEnd = 0,
            remaining = "DCCA",
            segmentsKey = "0,4,1",
            rawPreedit = "ni ha",
        )
        val cachedSnapshotKey = CandidateSelection.contextKey(localA.contextKey, engineVersion = 1, optionsVersion = 0)

        // State after accidental extra key + Backspace when mContext.rawPreedit is stale ("ni ha u")
        // while input/remaining is identical ("DCCA"):
        val localAfterBackspace = localA.copy(rawPreedit = "ni ha u")
        val actualKey = CandidateSelection.contextKey(localAfterBackspace.contextKey, engineVersion = 1, optionsVersion = 0)

        // Demonstrates Suspect #1: exact same remaining code "DCCA", yet rawPreedit drift
        // causes CandidateSelection.isCurrent() to reject the tap!
        assertFalse(
            "rawPreedit drift breaks CandidateSelection.isCurrent even when remaining code matches",
            CandidateSelection.isCurrent(cachedSnapshotKey, actualKey),
        )
    }

    @Test
    fun compositionSessionPickSucceedsAfterExtraKeyAndBackspace() {
        val session = CompositionSession()
        val editor = CompositionSession.EditorIdentity("info", "conn")
        assertTrue(session.bindEditor(editor))

        // 1) Type 4 keys ("DCCA" = ni ha), confirm first syllable "ni" (2 keys "DC")
        session.input("DCCA")
        assertTrue(session.confirmPhonetic("ni", initialOnly = false))

        // 2) Accidental extra key -> "DCCAE"
        session.input("DCCAE")
        // 3) Backspace -> back to "DCCA" (shouldUndoOnBackspace is false, deletes 'E' only)
        assertFalse(session.shouldUndoOnBackspace)
        session.input("DCCA")

        // 4) Tap full-span candidate (consumedEnd = 4) -> must succeed
        assertTrue(
            "Full-span candidate pick must succeed after extra key + Backspace",
            session.pick("你好", "ni ha", 4, CompositionSession.Origin.BAR),
        )
    }

    @Test
    fun compositionSessionPickRejectsWhenConsumedSplitsConfirmedPhonetic() {
        val session = CompositionSession()
        val editor = CompositionSession.EditorIdentity("info", "conn")
        assertTrue(session.bindEditor(editor))

        // Confirm 3-key phonetic span "nin" ("DCD")
        session.input("DCDA")
        assertTrue(session.confirmPhonetic("nin", initialOnly = false))

        // If a candidate from a stale/cached snapshot has consumedEnd = 2 (splits "DCD"),
        // CompositionSession.pick silently returns false!
        assertFalse(
            "Splitting a confirmed phonetic span rejects pick()",
            session.pick("你", "ni", 2, CompositionSession.Origin.BAR),
        )
    }
}
