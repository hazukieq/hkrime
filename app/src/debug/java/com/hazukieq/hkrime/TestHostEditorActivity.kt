package com.hazukieq.hkrime

import android.app.Activity
import android.os.Bundle
import android.view.Gravity
import android.view.inputmethod.BaseInputConnection
import android.view.inputmethod.InputMethodManager
import android.widget.EditText

class TestHostEditorActivity : Activity() {
    private lateinit var editor: EditText
    val text get() = editor.text.toString()
    val composing get() = BaseInputConnection.getComposingSpanStart(editor.text) >= 0

    override fun onCreate(state: Bundle?) {
        super.onCreate(state)
        editor = EditText(this).apply {
            id = R.id.test_host_editor
            gravity = Gravity.TOP or Gravity.START
        }
        setContentView(editor)
        editor.requestFocus()
    }

    override fun onWindowFocusChanged(focused: Boolean) {
        super.onWindowFocusChanged(focused)
        if (focused) editor.post {
            (getSystemService(INPUT_METHOD_SERVICE) as InputMethodManager).showSoftInput(editor, 0)
        }
    }
}
