package com.hazukieq.hkrime.testing

import android.view.KeyEvent
import com.hazukieq.hkrime.core.multikey.CompositionSession
import com.hazukieq.hkrime.core.multikey.CompositionSession.Origin
import com.hazukieq.hkrime.ime.core.EditorInstance
import com.hazukieq.hkrime.ime.enums.InlineModeType
import com.hazukieq.hkrime.ime.hardware.HardwareCandidatePagination
import org.junit.Assert.*
import org.junit.Test

class EditorCommitContractTest {
    private var host = FakeInputConnection()
    private val session = CompositionSession()
    private val editor = EditorInstance({ host.connection }, { null }, { text, owner, write ->
        session.commitThrough(text, owner, write) != null
    })

    @Test fun modesReplaceComposingOnce() {
        for (mode in InlineModeType.values()) {
            host = FakeInputConnection()
            session.input("nihao")
            repeat(2) { editor.updateInline(host.connection, mode, { "你好" }, { "ni hao" }) }
            val expected = when (mode) {
                InlineModeType.INLINE_NONE -> ""
                InlineModeType.INLINE_PREVIEW -> "你好"
                InlineModeType.INLINE_COMPOSITION -> "ni hao"
            }
            assertEquals(expected, host.buffer.toString())
            assertEquals(if (expected.isEmpty()) 0 else 1, host.events.size)
            assertTrue(session.pick("你好", "ni hao", 5, Origin.RETURN))
            assertTrue(editor.commitText("你好"))
            assertFalse(editor.commitText("你好"))
            assertEquals("你好", host.buffer.toString())
            assertEquals(-1, host.composingStart)
            assertEquals(1, host.events.count { it.name == "commitText" })
        }
    }

    @Test fun partialPickUndoAndRejectedWritePreserveJournal() {
        session.input("64426")
        assertTrue(session.pick("你", "ni", 2, Origin.PANEL))
        assertFalse(editor.commitText("你"))
        assertEquals("64426", session.undo())
        assertTrue(session.pick("你", "ni", 2, Origin.BAR))
        assertTrue(session.pick("好", "hao", 3, Origin.RETURN))
        host.rejectCommit = true
        assertFalse(editor.commitText("你好"))
        assertTrue(session.allowsCommit("你好"))
        host.rejectCommit = false
        assertTrue(editor.commitText("你好"))
        assertEquals("你好", host.buffer.toString())
        assertTrue(editor.performImeUndo())
        assertEquals("", host.buffer.toString())
    }

    @Test fun focusChangePreservesHostAndRejectsStalePermit() {
        val old = host
        session.bindEditor(CompositionSession.EditorIdentity(null, old.connection))
        session.input("ni")
        editor.updateInline(old.connection, InlineModeType.INLINE_PREVIEW, { "你" }, { "ni" })
        assertTrue(session.pick("你", "ni", 2, Origin.BAR))
        old.connection.finishComposingText()
        editor.resetInlineComposingCache()
        host = FakeInputConnection()
        assertFalse(editor.commitText("你"))
        session.cancel()
        assertFalse(session.active)
        assertEquals("你", old.buffer.toString())
        assertEquals(-1, old.composingEnd)
        assertEquals("", host.buffer.toString())
        editor.updateInline(host.connection, InlineModeType.INLINE_PREVIEW, { "你" }, { "ni" })
        assertEquals(0, host.composingStart)
    }

    @Test fun failedInlineWriteIsRetriedAndSelectionSurvivesClear() {
        fun preview() = editor.updateInline(host.connection, InlineModeType.INLINE_PREVIEW, { "你" }, { "ni" })
        host.rejectComposing = true
        preview()
        assertEquals("", host.buffer.toString())
        host.rejectComposing = false
        preview()
        host.connection.finishComposingText()
        host.connection.setSelection(1, 0)
        editor.updateInline(host.connection, InlineModeType.INLINE_NONE, { error("preview") }, { error("raw") })
        assertEquals("你", host.connection.getSelectedText(0))
    }

    @Test fun undoConfirmedReadingsBeforeAnyEditorCommit() {
        val profile = com.hazukieq.hkrime.core.multikey.MultiKeyProfile.active
        try {
            com.hazukieq.hkrime.core.multikey.MultiKeyProfile.active =
                com.hazukieq.hkrime.core.multikey.MultiKeyProfile.Mandarin9Key
            session.input("824'43")
            assertTrue(session.confirmPhonetic("tai", false))
            assertTrue(session.confirmPhonetic("ge", false))
            assertFalse(editor.commitText("太哥"))
            assertEquals("824'43", session.undo())
            assertEquals("43", session.pending)
            assertEquals("824'43", session.undo())
            assertTrue(session.phonetics.isEmpty())
            assertTrue(host.events.isEmpty())
        } finally {
            com.hazukieq.hkrime.core.multikey.MultiKeyProfile.active = profile
        }
    }

    @Test fun numericSelectionAndUndo() {
        val slot = HardwareCandidatePagination.numberSlot(KeyEvent.KEYCODE_2, 1, 3, 5)
        assertEquals(1, slot)
        assertNull(HardwareCandidatePagination.numberSlot(KeyEvent.KEYCODE_3, 1, 3, 5))
        session.input("ni")
        val text = listOf("妮", "你")[requireNotNull(slot)]
        host.connection.beginBatchEdit()
        try {
            assertTrue(session.pick(text, "ni", 2, Origin.BAR))
            assertTrue(editor.commitText(text))
            assertEquals("你", host.buffer.toString())
            assertTrue(editor.performImeUndo())
        } finally {
            host.connection.endBatchEdit()
        }
        assertEquals("", host.buffer.toString())
        assertEquals(0, host.batchEditDepth)
    }
}
