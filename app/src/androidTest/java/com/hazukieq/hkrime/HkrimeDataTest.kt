package com.hazukieq.hkrime

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.hazukieq.hkrime.core.nativeengine.HkCoreNative as Native
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

/** Exercise the APK's JNI library and assets without touching the active IME's files. */
@RunWith(AndroidJUnit4::class)
class HkrimeDataTest {
    private fun deployed(test: (Long) -> Unit) {
        val ctx = InstrumentationRegistry.getInstrumentation().targetContext
        val root = kotlin.io.path.createTempDirectory(ctx.cacheDir.toPath(), "jni").toFile()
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
                assertTrue(Native.engineFlush(engine))
            } finally {
                Native.engineDestroy(engine)
            }
        } finally {
            root.deleteRecursively()
        }
    }

    @Test
    fun selectionTransactionAndRareFirstPick() = deployed { session ->
        val fields = arrayOf("的", "dit", "", "", "一", "jit", "", "")
        val token = Native.sessionRecordSelection(session, fields, "", "")
        assertTrue(token != 0L)
        assertEquals(token, Native.sessionLastTransaction(session))
        assertFalse(Native.sessionUndoTransaction(session, token + 1))
        assertTrue(Native.sessionUndoTransaction(session, token))
        assertFalse(Native.sessionUndoTransaction(session, token))
        Native.sessionSetFlags(session, Native.FLAG_PRIVATE_MODE, Native.FLAG_PRIVATE_MODE)
        assertEquals(0L, Native.sessionRecordSelection(session, fields, "", ""))
        Native.sessionSetFlags(session, Native.FLAG_PRIVATE_MODE, 0)
        for ((code, top, rare) in listOf(Triple("fu", "乎", "沪"), Triple("cin", "清", "烬"), Triple("jam", "掩", "餍"))) {
            fun type() = code.forEach { assertTrue(Native.sessionKeyEvent(session, it.code, 0)) }
            Native.sessionReset(session)
            type()
            val cold = requireNotNull(Native.sessionSnapshot(session, 64))
            assertEquals(top, cold.rawTexts.first())
            val index = cold.rawTexts.indexOf(rare)
            assertTrue(index > 0)
            assertTrue(Native.sessionSelectCandidate(session, index))
            val pick = Native.sessionLastTransaction(session)
            type()
            val contextual = requireNotNull(Native.sessionSnapshot(session, 64)).rawTexts.first()
            assertFalse(code, contextual == rare)
            assertEquals(code, contextual, Native.sessionQuerySyllableChars(session, code, 64).first())
            assertTrue(Native.sessionUndoTransaction(session, pick))

            // Compare identical contexts independently of the LM's previous word.
            Native.sessionReset(session)
            type()
            val fresh = requireNotNull(Native.sessionSnapshot(session, 64))
            assertTrue(Native.sessionSelectCandidate(session, fresh.rawTexts.indexOf(rare)))
            Native.sessionEditorBoundary(session)
            type()
            assertEquals(code, top, requireNotNull(Native.sessionSnapshot(session, 64)).rawTexts.first())
            assertEquals(code, top, Native.sessionQuerySyllableChars(session, code, 64).first())
        }
    }

    @Test
    fun schemaSwitchAndSelection() = deployed { session ->
        for ((schema, code, word) in listOf(Triple("hakka", "dit", "的"), Triple("rime_ice", "nihao", "你好"))) {
            assertTrue(Native.sessionSelectSchema(session, schema))
            code.forEach { assertTrue(Native.sessionKeyEvent(session, it.code, 0)) }
            val snap = requireNotNull(Native.sessionSnapshot(session, 64))
            assertEquals(schema, snap.schemaId)
            assertEquals(code, snap.rawInput)
            assertTrue(snap.isComposing)
            assertEquals("", snap.commitText)
            assertTrue(listOf(snap.displayTexts.size, snap.readings.size, snap.comments.size,
                snap.consumedEnds.size, snap.scores.size, snap.kinds.size).all { it == snap.size })
            assertTrue(snap.scores.all { it.isFinite() })
            val index = snap.rawTexts.indices.first { snap.rawTexts[it] == word && snap.consumedEnds[it] == code.length }
            assertTrue(Native.sessionSelectCandidate(session, index))
            assertEquals(word, Native.sessionSnapshot(session, 0)?.commitText)
            assertEquals("", Native.sessionSnapshot(session, 64)?.commitText)
        }
    }

    @Test
    fun multiKeyConfirmUndoAndCancel() = deployed { session ->
        assertTrue(Native.sessionSelectSchema(session, "rime_ice"))
        for (atoms in listOf("mno", "ghi", "ghi", "abc", "mno")) {
            assertTrue(Native.sessionPushTokens(session, atoms.map { it.toString() }.toTypedArray()))
        }
        fun snapshot() = requireNotNull(Native.sessionSnapshot(session, 100))
        val before = snapshot()
        assertTrue(Native.sessionConfirmSpan(session, "ni", 2))
        assertEquals(2, snapshot().confirmedEnd)
        assertTrue(snapshot().rawTexts.contains("你好"))
        assertTrue(Native.sessionKeyEvent(session, Native.KEY_BACKSPACE, 0))
        val undo = snapshot()
        assertEquals(0, undo.confirmedEnd)
        assertEquals(before.rawInput, undo.rawInput)
        assertArrayEquals(before.rawTexts, undo.rawTexts)
        assertTrue(Native.sessionKeyEvent(session, Native.KEY_ESCAPE, 0))
        assertFalse(snapshot().isComposing)
        assertEquals("", snapshot().commitText)
    }

    @Test
    fun traditionalRenderingAndPrivateBoundary() = deployed { session ->
        assertTrue(Native.sessionSelectSchema(session, "rime_ice"))
        Native.sessionSetFlags(session, Native.FLAG_TRADITIONAL, Native.FLAG_TRADITIONAL)
        "guojia".forEach { assertTrue(Native.sessionKeyEvent(session, it.code, 0)) }
        val snap = requireNotNull(Native.sessionSnapshot(session, 64))
        val index = snap.rawTexts.indices.first { snap.rawTexts[it] == "国家" && snap.consumedEnds[it] == 6 }
        assertEquals("國家", snap.displayTexts[index])
        assertTrue(Native.sessionSelectCandidate(session, index))
        assertEquals("國家", Native.sessionSnapshot(session, 0)?.commitText)
        "nihao".forEach { assertTrue(Native.sessionKeyEvent(session, it.code, 0)) }
        assertTrue(Native.sessionSelectCandidate(session, 0))
        Native.sessionSetFlags(session, Native.FLAG_PRIVATE_MODE, Native.FLAG_PRIVATE_MODE)
        assertEquals("", Native.sessionSnapshot(session, 0)?.commitText)
        assertEquals("国家", snap.rawTexts[index])
    }
}
