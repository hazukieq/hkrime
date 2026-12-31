package com.hazukieq.hkrime.ime.core

import android.inputmethodservice.InputMethodService
import android.os.SystemClock
import android.view.InputDevice
import android.view.KeyCharacterMap
import android.view.KeyEvent
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputConnection
import com.hazukieq.hkrime.core.Hkrime
import com.hazukieq.hkrime.core.multikey.CompositionSession.EditorIdentity
import com.hazukieq.hkrime.data.AppPrefs
import com.hazukieq.hkrime.ime.enums.InlineModeType
import com.hazukieq.hkrime.ime.text.TextInputManager
import timber.log.Timber

class EditorInstance internal constructor(
    private val connection: () -> InputConnection?,
    private val info: () -> EditorInfo?,
    private val commit: (String, EditorIdentity, () -> Boolean) -> Boolean,
    private val ims: InputMethodService? = null,
) {
    constructor(service: InputMethodService) : this(
        { service.currentInputConnection }, { service.currentInputEditorInfo },
        { text, editor, write -> (service as HkrimeService).textInputManager.commitEditorText(text, editor, write) },
        service,
    )

    val prefs get() = AppPrefs.defaultInstance()
    val inputConnection: InputConnection?
        get() = connection()
    val editorInfo: EditorInfo?
        get() = info()
    val cursorCapsMode: Int
        get() {
            val ic = inputConnection ?: return 0
            val ei = editorInfo ?: return 0
            return if (ei.inputType != EditorInfo.TYPE_NULL) {
                ic.getCursorCapsMode(ei.inputType)
            } else 0
        }
    val textInputManager: TextInputManager
        get() = (ims as HkrimeService).textInputManager

    var lastCommittedText: CharSequence = ""
    private var lastInlineComposingText: String = ""

    private sealed class EditUndoOp {
        data class Insert(val text: String, var transaction: Long = 0L) : EditUndoOp()
        data class Delete(val text: String) : EditUndoOp()
    }
    private val undoStack = ArrayDeque<EditUndoOp>()
    private var undoOwnerPackage: String? = null
    private var undoOwnerFieldId: Int = 0
    private val maxUndoOps = 24

    private fun syncUndoOwner() {
        val ei = editorInfo
        val pkg = ei?.packageName
        val fid = ei?.fieldId ?: 0
        if (pkg != undoOwnerPackage || fid != undoOwnerFieldId) {
            undoStack.clear()
            undoOwnerPackage = pkg
            undoOwnerFieldId = fid
        }
    }

    fun recordUndoInsert(text: String) {
        if (text.isEmpty()) return
        syncUndoOwner()
        if (undoStack.size >= maxUndoOps) undoStack.removeFirst()
        undoStack.addLast(EditUndoOp.Insert(text))
    }

    fun bindLearningTransaction(text: String, token: Long) {
        syncUndoOwner()
        val insert = undoStack.lastOrNull() as? EditUndoOp.Insert ?: return
        if (insert.text == text) insert.transaction = token
    }

    fun recordUndoDelete(text: String) {
        if (text.isEmpty()) return
        syncUndoOwner()
        if (undoStack.size >= maxUndoOps) undoStack.removeFirst()
        undoStack.addLast(EditUndoOp.Delete(text))
    }

    fun performImeUndo(): Boolean {
        val ic = inputConnection ?: return false
        syncUndoOwner()
        while (undoStack.isNotEmpty()) {
            when (val op = undoStack.removeLast()) {
                is EditUndoOp.Insert -> {
                    val n = op.text.length
                    val before = runCatching { ic.getTextBeforeCursor(n, 0)?.toString() }.getOrNull()
                    if (before == op.text) {
                        if (!ic.deleteSurroundingText(n, 0)) {
                            undoStack.addLast(op)
                            return false
                        }
                        if (op.transaction != 0L) Hkrime.undoTransaction(op.transaction)
                        return true
                    }
                }
                is EditUndoOp.Delete -> {
                    return ic.commitText(op.text, 1)
                }
            }
        }
        return false
    }

    fun resetInlineComposingCache() {
        lastInlineComposingText = ""
    }

    fun commitText(text: CharSequence, dispatchToEngine: Boolean = true): Boolean = commitToEditor(text)

    fun commitText(text: CharSequence): Boolean = commitToEditor(text)

    private fun commitToEditor(text: CharSequence): Boolean {
        val ic = inputConnection ?: return false
        if (!commit(text.toString(),
                EditorIdentity(editorInfo, ic)) { ic.commitText(text, 1) }) return false
        lastCommittedText = text
        lastInlineComposingText = ""
        recordUndoInsert(text.toString())
        if (ims != null) com.hazukieq.hkrime.util.SentenceCorpusRecorder.onCommitText(
            text, editorInfo, Hkrime.getSchemaId(),
        )
        runCatching { ic.clearMetaKeyStates(KeyEvent.getModifierMetaStateMask()) }
        return true
    }

    /**
     * Commits the text got from Hkrime.
     */
    @JvmOverloads
    fun commitEngineText(updateUi: Boolean = true): Boolean {
        if ((textInputManager.isMultiKeyMode() && !Hkrime.isAsciiMode()) || textInputManager.hasMultiKeySession()) {
            return textInputManager.consumeMultiKeyEngineCommit()
        }
        val ret = Hkrime.getCommit()
        if (ret) {
            writeEngineCommit()
            lastInlineComposingText = ""
        }
        if (updateUi) {
            Timber.i("\t<HkrimeInput>\tcommitEngineText()\tupdateComposing")
            (ims as HkrimeService).updateComposing()
        }
        return ret
    }

    /** A native selection may have already learned before the host accepts its text. */
    internal fun writeEngineCommit() {
        val text = Hkrime.getCommitText()
        val token = Hkrime.commitTransaction()
        var accepted = false
        try {
            accepted = commitText(text, false)
            if (accepted && token != 0L) bindLearningTransaction(text, token)
        } finally {
            if (!accepted && token != 0L) Hkrime.undoTransaction(token)
        }
    }

    fun updateComposingText() {
        val isHwMode = (ims as? HkrimeService)?.isHardwareKeyboardModeActive == true
        val ic = inputConnection ?: return
        val inlineMode = if (isHwMode) prefs.keyboard.hwInlinePreedit else prefs.keyboard.inlinePreedit
        val isMultiKey = !isHwMode && (textInputManager.isMultiKeyMode() || textInputManager.hasMultiKeySession())
        updateInline(ic, inlineMode, preview = {
            if (isMultiKey) {
                val inp = Hkrime.getInput().orEmpty()
                com.hazukieq.hkrime.core.multikey.PreeditPresentation.currentPreviewOrNull(inp)
                    ?: Hkrime.getComposingText().orEmpty().ifEmpty { return }
            } else Hkrime.getComposingText()
        }, composition = {
            com.hazukieq.hkrime.core.panel.TableDisplayXlit.apply(
                Hkrime.getSchemaId(), Hkrime.getCompositionText().orEmpty(),
            )
        })
    }

    internal inline fun updateInline(
        ic: InputConnection, mode: InlineModeType, preview: () -> String?, composition: () -> String?,
    ) {
        val composingText = when (mode) {
            InlineModeType.INLINE_PREVIEW -> preview()
            InlineModeType.INLINE_COMPOSITION -> composition()
            InlineModeType.INLINE_NONE -> ""
        }.orEmpty()
        // 快速路徑：INLINE_NONE 或空串且上次已清空，跳過昂貴的同步 Binder IPC（getSelectedText）
        if (composingText.isEmpty() && lastInlineComposingText.isEmpty()) return
        if (composingText == lastInlineComposingText) return
        // 短路求值：composingText 非空時絕不呼叫阻塞式 ic.getSelectedText(0)
        if (composingText.isNotEmpty() || ic.getSelectedText(0).isNullOrEmpty()) {
            if (ic.setComposingText(composingText, 1)) lastInlineComposingText = composingText
        }
    }

    /**
     * Gets [n] characters after the cursor's current position. The resulting string may be any
     * length ranging from 0 to n.
     *
     * @param n The number of characters to get after the cursor. Must be greater than 0 or this
     *  method will fail.
     * @return [n] or less characters after the cursor.
     */
    fun getTextAfterCursor(n: Int): String {
        val ic = inputConnection
        if (ic == null || n < 1) {
            return ""
        }
        return ic.getTextAfterCursor(n, 0)?.toString() ?: ""
    }

    /**
     * Gets [n] characters before the cursor's current position. The resulting string may be any
     * length ranging from 0 to n.
     *
     * @param n The number of characters to get before the cursor. Must be greater than 0 or this
     *  method will fail.
     * @return [n] or less characters before the cursor.
     */
    fun getTextBeforeCursor(n: Int): String {
        val ic = inputConnection
        if (ic == null || n < 1) {
            return ""
        }
        return ic.getTextBeforeCursor(n.coerceAtMost(1024), 0)?.toString() ?: ""
    }

    /**
     * Constructs a meta state integer flag which can be used for setting the `metaState` field when sending a KeyEvent
     * to the input connection. If this method is called without a meta modifier set to true, the default value `0` is
     * returned.
     *
     * @param ctrl Set to true to enable the CTRL meta modifier. Defaults to false.
     * @param alt Set to true to enable the ALT meta modifier. Defaults to false.
     * @param shift Set to true to enable the SHIFT meta modifier. Defaults to false.
     *
     * @return An integer containing all meta flags passed and formatted for use in a [KeyEvent].
     */
    fun meta(
        ctrl: Boolean = false,
        alt: Boolean = false,
        shift: Boolean = false,
        meta: Boolean = false,
        sym: Boolean = false,
    ): Int {
        var metaState = 0
        if (ctrl) {
            metaState = metaState or KeyEvent.META_CTRL_ON or KeyEvent.META_CTRL_LEFT_ON
        }
        if (alt) {
            metaState = metaState or KeyEvent.META_ALT_ON or KeyEvent.META_ALT_LEFT_ON
        }
        if (shift) {
            metaState = metaState or KeyEvent.META_SHIFT_ON or KeyEvent.META_SHIFT_LEFT_ON
        }
        if (meta) {
            metaState = metaState or KeyEvent.META_META_ON or KeyEvent.META_META_LEFT_ON
        }
        if (sym) {
            metaState = metaState or KeyEvent.META_SYM_ON
        }

        return metaState
    }

    private fun sendDownKeyEvent(eventTime: Long, keyEventCode: Int, metaState: Int): Boolean {
        val ic = inputConnection ?: return false
        return ic.sendKeyEvent(
            KeyEvent(
                eventTime,
                eventTime,
                KeyEvent.ACTION_DOWN,
                keyEventCode,
                0,
                metaState,
                KeyCharacterMap.VIRTUAL_KEYBOARD,
                0,
                KeyEvent.FLAG_SOFT_KEYBOARD or KeyEvent.FLAG_KEEP_TOUCH_MODE,
                InputDevice.SOURCE_KEYBOARD
            )
        )
    }

    private fun sendUpKeyEvent(eventTime: Long, keyEventCode: Int, metaState: Int): Boolean {
        val ic = inputConnection ?: return false
        return ic.sendKeyEvent(
            KeyEvent(
                eventTime,
                SystemClock.uptimeMillis(),
                KeyEvent.ACTION_UP,
                keyEventCode,
                0,
                metaState,
                KeyCharacterMap.VIRTUAL_KEYBOARD,
                0,
                KeyEvent.FLAG_SOFT_KEYBOARD or KeyEvent.FLAG_KEEP_TOUCH_MODE,
                InputDevice.SOURCE_KEYBOARD
            )
        )
    }

    /**
     * Same as [InputMethodService.sendDownUpKeyEvents] but also allows to set meta state.
     *
     * @param keyEventCode The key code to send, use a key code defined in Android's [KeyEvent].
     * @param metaState Flags indicating which meta keys are currently pressed.
     * @param count How often the key is pressed while the meta keys passed are down. Must be greater than or equal to
     *  `1`, else this method will immediately return false.
     *
     * @return True on success, false if an error occurred or the input connection is invalid.
     */
    fun sendDownUpKeyEvent(keyEventCode: Int, metaState: Int = meta(), count: Int = 1): Boolean {
        if (count < 1) return false
        val ic = inputConnection ?: return false
        ic.clearMetaKeyStates(
            KeyEvent.META_FUNCTION_ON
                or KeyEvent.META_SHIFT_MASK
                or KeyEvent.META_ALT_MASK
                or KeyEvent.META_CTRL_MASK
                or KeyEvent.META_META_MASK
                or KeyEvent.META_SYM_ON
        )
        ic.beginBatchEdit()
        val eventTime = SystemClock.uptimeMillis()
        if (metaState and KeyEvent.META_CTRL_ON != 0) {
            sendDownKeyEvent(eventTime, KeyEvent.KEYCODE_CTRL_LEFT, 0)
        }
        if (metaState and KeyEvent.META_ALT_ON != 0) {
            sendDownKeyEvent(eventTime, KeyEvent.KEYCODE_ALT_LEFT, 0)
        }
        if (metaState and KeyEvent.META_SHIFT_ON != 0) {
            sendDownKeyEvent(eventTime, KeyEvent.KEYCODE_SHIFT_LEFT, 0)
        }
        if (metaState and KeyEvent.META_META_ON != 0) {
            sendDownKeyEvent(eventTime, KeyEvent.KEYCODE_META_LEFT, 0)
        }

        if (metaState and KeyEvent.META_SYM_ON != 0) {
            sendDownKeyEvent(eventTime, KeyEvent.KEYCODE_SYM, 0)
        }

        for (n in 0 until count) {
            sendDownKeyEvent(eventTime, keyEventCode, metaState)
            sendUpKeyEvent(eventTime, keyEventCode, metaState)
        }
        if (metaState and KeyEvent.META_SHIFT_ON != 0) {
            sendUpKeyEvent(eventTime, KeyEvent.KEYCODE_SHIFT_LEFT, 0)
        }
        if (metaState and KeyEvent.META_ALT_ON != 0) {
            sendUpKeyEvent(eventTime, KeyEvent.KEYCODE_ALT_LEFT, 0)
        }
        if (metaState and KeyEvent.META_CTRL_ON != 0) {
            sendUpKeyEvent(eventTime, KeyEvent.KEYCODE_CTRL_LEFT, 0)
        }

        if (metaState and KeyEvent.META_META_ON != 0) {
            sendUpKeyEvent(eventTime, KeyEvent.KEYCODE_META_LEFT, 0)
        }

        if (metaState and KeyEvent.META_SYM_ON != 0) {
            sendUpKeyEvent(eventTime, KeyEvent.KEYCODE_SYM, 0)
        }

        ic.endBatchEdit()
        if (metaState == 0) {
            if (keyEventCode == KeyEvent.KEYCODE_DEL) {
                repeat(count) {
                    if (ims != null) com.hazukieq.hkrime.util.SentenceCorpusRecorder.onBackspace()
                }
            } else if (keyEventCode == KeyEvent.KEYCODE_ENTER) {
                if (ims != null) com.hazukieq.hkrime.util.SentenceCorpusRecorder.onEditorBoundary()
            }
        }
        return true
    }
}
