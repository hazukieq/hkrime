package com.hazukieq.hkrime.testing

import android.os.Looper
import android.view.View
import android.view.accessibility.AccessibilityNodeInfo
import com.hazukieq.hkrime.MultiPointerDispatcher
import com.hazukieq.hkrime.ime.keyboard.*
import java.util.concurrent.TimeUnit
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33])
class KeyboardViewRobolectricTest : KeyboardView.OnKeyboardActionListener {
    private lateinit var view: KeyboardView
    private lateinit var touch: MultiPointerDispatcher
    private val sent = mutableListOf<Event>()
    override fun onPress(primaryCode: Int) {}
    override fun onRelease(primaryCode: Int) {}
    override fun onEvent(event: Event?) { sent.add(requireNotNull(event)) }
    override fun onKey(primaryCode: Int, mask: Int) {}
    override fun onText(text: CharSequence?) {}

    @Before fun setup() {
        val ctx = RuntimeEnvironment.getApplication()
        com.hazukieq.hkrime.data.Config(ctx, skipDeploy = true)
        val kb = Keyboard(ctx, "hakka_12key")
        view = KeyboardView(ctx).apply {
            reset(ctx)
            setPadding(5, 7, 5, 7)
            keyboard = kb
            setOnKeyboardActionListener(this@KeyboardViewRobolectricTest)
            measure(View.MeasureSpec.makeMeasureSpec(kb.minWidth + 10, View.MeasureSpec.EXACTLY),
                View.MeasureSpec.makeMeasureSpec(kb.height + 14, View.MeasureSpec.EXACTLY))
            layout(0, 0, measuredWidth, measuredHeight)
        }
        touch = MultiPointerDispatcher(view)
    }

    private fun key(id: String) = view.keyboard!!.keys.first { it.actionId == id }
    private fun down(pointer: Int, key: Key) =
        touch.down(pointer, key.x + view.paddingLeft + key.width / 2f, key.y + view.paddingTop + key.height / 2f)

    @Test fun rolloverWithReverseLiftAndStaleMove() {
        down(0, key("ng"))
        down(1, key("a,b,c"))
        touch.up(1)
        touch.move(0, 1f, 1f)
        touch.up(0)
        assertEquals(listOf("ng", "a,b,c"), sent.map { it.atoms.joinToString(",") })
    }

    @Test fun threePointersAcrossDelimiter() {
        val delimiter = view.keyboard!!.keys.first { it.actionId == "Keyboard_en" || it.events.any { e -> e?.text == "'" } }
        val keys = listOf(key("ng"), key("a,b,c"), delimiter)
        keys.forEachIndexed(::down)
        listOf(1, 2, 0).forEach(touch::up)
        assertEquals(keys.map { it.click }, sent)
    }

    @Test fun deliberateSlideCommitsOnlyTheDestination() {
        down(0, key("ng"))
        val end = key("g,h,i")
        repeat(10) {
            touch.move(0, end.x + view.paddingLeft + end.width / 2f, end.y + view.paddingTop + end.height / 2f)
        }
        touch.up(0)
        assertEquals(listOf(end.click), sent)
    }

    @Test fun longPressDoesNotEmitTap() {
        val key = view.keyboard!!.keys.first { it.longClick != null && it.click?.isRepeatable != true }
        down(0, key)
        shadowOf(Looper.getMainLooper()).idleFor(2, TimeUnit.SECONDS)
        touch.up(0)
        assertEquals(listOf(key.longClick), sent)
    }

    @Test fun accessibleBoundsAndClickMatchTap() {
        val key = key("ng")
        val provider = requireNotNull(view.accessibilityNodeProvider)
        val id = view.keyboard!!.keys.indexOf(key)
        val node = requireNotNull(provider.createAccessibilityNodeInfo(id))
        assertEquals("key:ng", node.contentDescription)
        val rect = view.targets.visible().first { it.id == id }.bounds
        assertEquals(key.x + view.paddingLeft, rect.left)
        assertEquals(key.width, rect.width())
        assertTrue(provider.performAction(id, AccessibilityNodeInfo.ACTION_CLICK, null))
        touch.down(0, rect.left + 1f, rect.exactCenterY())
        touch.up(0)
        assertEquals(listOf(key.click, key.click), sent)
    }
}
