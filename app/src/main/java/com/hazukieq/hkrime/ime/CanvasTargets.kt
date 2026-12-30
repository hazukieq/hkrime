package com.hazukieq.hkrime.ime

import android.graphics.Rect
import android.os.Bundle
import android.view.View
import android.view.accessibility.AccessibilityEvent
import androidx.core.view.ViewCompat
import androidx.core.view.accessibility.AccessibilityNodeInfoCompat
import androidx.customview.widget.ExploreByTouchHelper

/** Resolve current geometry on demand, including candidate scrolling and keyboard padding. */
internal class CanvasTargets(
    private val host: View,
    private val count: () -> Int,
    private val resolve: (Int) -> Target?,
    private val click: (Int) -> Unit,
) : ExploreByTouchHelper(host) {
    data class Target(val id: Int, val name: String, val bounds: Rect)

    init { ViewCompat.setAccessibilityDelegate(host, this) }

    private fun target(id: Int): Target? =
        resolve(id)?.takeIf { it.bounds.intersect(0, 0, host.width, host.height) }

    fun visible(): Sequence<Target> = (0 until count()).asSequence().mapNotNull(::target)

    override fun getVisibleVirtualViews(ids: MutableList<Int>) {
        visible().forEach { ids.add(it.id) }
    }

    override fun getVirtualViewAt(x: Float, y: Float): Int =
        visible().firstOrNull { it.bounds.contains(x.toInt(), y.toInt()) }?.id ?: INVALID_ID

    override fun onPopulateNodeForVirtualView(id: Int, node: AccessibilityNodeInfoCompat) {
        val target = target(id)
        node.className = "android.widget.Button"
        node.contentDescription = target?.name.orEmpty()
        node.setBoundsInParent(target?.bounds ?: Rect())
        node.isEnabled = host.isEnabled && target != null
        node.isClickable = node.isEnabled
        if (node.isClickable) node.addAction(AccessibilityNodeInfoCompat.ACTION_CLICK)
    }

    override fun onPerformActionForVirtualView(id: Int, action: Int, args: Bundle?): Boolean {
        if (action != AccessibilityNodeInfoCompat.ACTION_CLICK || !host.isEnabled || target(id) == null) return false
        sendEventForVirtualView(id, AccessibilityEvent.TYPE_VIEW_CLICKED)
        click(id)
        return true
    }
}
