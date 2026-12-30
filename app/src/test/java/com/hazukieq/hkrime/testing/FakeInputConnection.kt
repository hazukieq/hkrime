package com.hazukieq.hkrime.testing

import android.view.inputmethod.InputConnection
import java.lang.reflect.Proxy

data class IcEvent(val name: String, val args: List<Any?>)

/** Strict API substitute. No Android stubs execute on the host JVM. Offsets are UTF-16. */
class FakeInputConnection {
    val buffer = StringBuilder()
    val events = mutableListOf<IcEvent>()
    var composingStart = -1
    var composingEnd = -1
    var selectionStart = 0
    var selectionEnd = 0
    var batchEditDepth = 0
    var rejectComposing = false
    var rejectCommit = false
    private val left get() = minOf(selectionStart, selectionEnd)
    private val right get() = maxOf(selectionStart, selectionEnd)

    private fun finish() {
        composingStart = -1
        composingEnd = -1
    }

    private fun replace(text: String, cursor: Int, composing: Boolean): Boolean {
        val start = if (composingStart >= 0) composingStart else left
        val end = if (composingEnd >= 0) composingEnd else right
        buffer.replace(start, end, text)
        finish()
        if (composing && text.isNotEmpty()) {
            composingStart = start
            composingEnd = start + text.length
        }
        selectionStart = (start + if (cursor > 0) text.length + cursor - 1 else cursor)
            .coerceIn(0, buffer.length)
        selectionEnd = selectionStart
        return true
    }

    val connection = Proxy.newProxyInstance(javaClass.classLoader, arrayOf(InputConnection::class.java)) { obj, method, raw ->
        val a = raw?.toList().orEmpty()
        events += IcEvent(method.name, a)
        when (method.name) {
            "toString" -> "FakeInputConnection"
            "hashCode" -> System.identityHashCode(obj)
            "equals" -> obj === a[0]
            "beginBatchEdit" -> { batchEditDepth++; true }
            "endBatchEdit" -> { check(batchEditDepth > 0); --batchEditDepth > 0 }
            "setSelection" -> {
                selectionStart = a[0] as Int
                selectionEnd = a[1] as Int
                check(left >= 0 && right <= buffer.length)
                true
            }
            "getSelectedText" -> buffer.substring(left, right)
            "getTextBeforeCursor" -> buffer.substring(maxOf(0, left - (a[0] as Int)), left)
            "getTextAfterCursor" -> buffer.substring(right, minOf(buffer.length, right + (a[0] as Int)))
            "setComposingText" -> !rejectComposing && replace(a[0].toString(), a[1] as Int, true)
            "finishComposingText" -> { finish(); true }
            "commitText" -> !rejectCommit && replace(a[0].toString(), a[1] as Int, false)
            "deleteSurroundingText" -> {
                val start = if (composingStart < 0) left else minOf(left, composingStart)
                val end = maxOf(right, composingEnd)
                val count = minOf(start, a[0] as Int)
                buffer.delete(end, minOf(buffer.length, end + (a[1] as Int)))
                buffer.delete(start - count, start)
                selectionStart -= count
                selectionEnd -= count
                if (composingStart >= 0) { composingStart -= count; composingEnd -= count }
                true
            }
            "clearMetaKeyStates" -> true
            else -> error("Unhandled InputConnection method: ${method.name}")
        }
    } as InputConnection
}
