package com.hazukieq.hkrime

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.graphics.Rect
import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import com.hazukieq.hkrime.ime.core.HkrimeService
import com.hazukieq.hkrime.ime.keyboard.KeyboardView
import com.hazukieq.hkrime.ime.text.Candidate
import org.json.JSONArray
import org.json.JSONObject

/** Shell-only, synchronous snapshot. Never read the editor buffer. */
class DebugLayoutReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != "com.hazukieq.hkrime.DEBUG_DUMP_LAYOUT") return
        val nodes = JSONArray()
        val result = JSONObject().put("nodes", nodes)
        fun visit(view: View, parent: String) {
            val visible = Rect()
            if (!view.isShown || !view.getLocalVisibleRect(visible)) return
            if (!visibleBounds(view, visible)) return
            val id = if (view.id > 0) runCatching {
                view.resources.getResourceEntryName(view.id)
            }.getOrNull() ?: parent else parent
            val origin = IntArray(2)
            view.getLocationOnScreen(origin)
            fun emit(name: String, rect: Rect) {
                if (!rect.intersect(visible)) return
                nodes.put(JSONArray(listOf(id, name, origin[0] + rect.left, origin[1] + rect.top,
                    rect.width(), rect.height())))
            }
            emit((view as? TextView)?.text?.toString().orEmpty(), Rect(visible))
            val targets = when (view) {
                is KeyboardView -> view.targets
                is Candidate -> view.targets
                else -> null
            }
            targets?.visible()?.forEach { emit(it.name, it.bounds) }
            if (view is ViewGroup) for (i in 0 until view.childCount) visit(view.getChildAt(i), id)
        }
        val service = HkrimeService.getServiceOrNull()
        if (service != null && !service.privateInputActive && service.isInputViewShown) {
            service.window?.window?.decorView?.let { visit(it, "") }
            val (shown, text) = service.debugTouchPreeditUiState()
            result.put("preeditShowing", shown).put("preedit", text)
        }
        context.openFileOutput("layout-dump.json", Context.MODE_PRIVATE).bufferedWriter().use {
            it.write(result.toString())
        }
    }
}

// TextView marquee and centered text can have large internal scroll offsets.
internal fun visibleBounds(view: View, visible: Rect): Boolean {
    visible.offset(-view.scrollX, -view.scrollY)
    return visible.intersect(0, 0, view.width, view.height)
}
