package com.hazukieq.hkrime.testing

import android.text.Spanned
import android.text.style.UnderlineSpan
import android.view.View
import android.view.accessibility.AccessibilityNodeInfo
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.hazukieq.hkrime.MultiPointerDispatcher
import com.hazukieq.hkrime.ime.text.Candidate
import com.hazukieq.hkrime.ime.text.CandidateGroupAdapter
import com.hazukieq.hkrime.ime.text.CandidatePanelAdapter
import com.hazukieq.hkrime.ime.text.Composition
import com.hazukieq.hkrime.ime.text.TouchPreeditDisplayState
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33])
class CandidatePanelRobolectricTest {
    @Test fun popupTracksAnchorAndInsets() {
        val anchor = View(RuntimeEnvironment.getApplication())
        anchor.layout(0, 430, 800, 700)
        val popup = com.hazukieq.hkrime.ime.text.TouchPreeditPopupWindow
        assertEquals(340, popup.popupTop(anchor.top, 80, 10, 0))
        anchor.offsetTopAndBottom(40)
        assertEquals(356, popup.popupTop(anchor.top, 80, 10, 24))
    }

    @Test fun barExposesOnlyVisibleWordsAndKeepsToolbarSeparate() {
        val ctx = RuntimeEnvironment.getApplication()
        com.hazukieq.hkrime.data.Config(ctx, skipDeploy = true)
        val bar = Candidate(ctx)
        bar.reset(ctx)
        bar.setCandidates(List(48) { Candidate.BarEntry("word-$it", null) })
        bar.measure(
            View.MeasureSpec.makeMeasureSpec(600, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(120, View.MeasureSpec.EXACTLY),
        )
        bar.layout(0, 0, 600, 120)
        val targets = bar.targets.visible().toList()
        val words = targets.filter { it.name.startsWith("bar:word:") }
        val expand = targets.single { it.name == "bar:▼" }
        assertTrue(words.size in 1..47)
        assertEquals("bar:word:word-0", words.first().name)
        assertTrue(words.all { it.bounds.right <= expand.bounds.left })
        bar.setCandidates(emptyList())
        assertTrue(bar.targets.visible().none { it.name.startsWith("bar:word:") })
        assertTrue(bar.targets.visible().any { it.name == "bar:⌨" })
    }

    @Test fun barDragScrollUpdatesVisibleTargetsAndDispatchesExactCandidateIndex() {
        val ctx = RuntimeEnvironment.getApplication()
        com.hazukieq.hkrime.data.Config(ctx, skipDeploy = true)
        val pressedWords = mutableListOf<Int>()
        val pressedSymbols = mutableListOf<String>()
        val bar = Candidate(ctx).apply {
            reset(ctx)
            setCandidateListener(object : Candidate.EventListener {
                override fun onCandidatePressed(index: Int) { pressedWords += index }
                override fun onCandidateSymbolPressed(arrow: String) { pressedSymbols += arrow }
                override fun onCandidateLongClicked(index: Int) {}
            })
            setCandidates(List(48) { Candidate.BarEntry("候选词$it", null) })
            measure(
                View.MeasureSpec.makeMeasureSpec(600, View.MeasureSpec.EXACTLY),
                View.MeasureSpec.makeMeasureSpec(120, View.MeasureSpec.EXACTLY),
            )
            layout(0, 0, 600, 120)
        }

        val initialFirst = bar.targets.visible().first { it.name.startsWith("bar:word:") }.name
        assertEquals("bar:word:候选词0", initialFirst)

        // 向左拖拽滚动候选条
        val touch = MultiPointerDispatcher(bar)
        touch.down(0, 420f, 60f)
        for (step in 1..8) {
            touch.move(0, 420f - step * 45f, 60f)
        }
        touch.up(0)
        assertTrue("Drag scroll should not falsely click a candidate", pressedWords.isEmpty())

        val scrolledWords = bar.targets.visible().filter { it.name.startsWith("bar:word:") }.toList()
        val expand = bar.targets.visible().single { it.name == "bar:▼" }
        assertTrue(scrolledWords.isNotEmpty())
        assertNotEquals("Scrolling should advance visible candidates", initialFirst, scrolledWords.first().name)
        assertTrue("Scrolled candidates must stay left of expand button", scrolledWords.all { it.bounds.right <= expand.bounds.left })

        // 通过无障碍点击当前滚动后可见的第一个词，应精确命中其全局下标
        val target = scrolledWords.first()
        val expectedIdx = target.name.removePrefix("bar:word:候选词").toInt()
        val provider = requireNotNull(bar.accessibilityNodeProvider)
        assertTrue(provider.performAction(target.id, AccessibilityNodeInfo.ACTION_CLICK, null))
        assertEquals(listOf(expectedIdx), pressedWords)

        // 点击右侧固定展开按钮
        assertTrue(provider.performAction(expand.id, AccessibilityNodeInfo.ACTION_CLICK, null))
        assertEquals(listOf("▼"), pressedSymbols)
    }

    @Test fun emptyBarToolbarButtonsAllExposeAndTrigger() {
        val ctx = RuntimeEnvironment.getApplication()
        com.hazukieq.hkrime.data.Config(ctx, skipDeploy = true)
        val symbols = mutableListOf<String>()
        val bar = Candidate(ctx).apply {
            reset(ctx)
            setCandidateListener(object : Candidate.EventListener {
                override fun onCandidatePressed(index: Int) {}
                override fun onCandidateSymbolPressed(arrow: String) { symbols += arrow }
                override fun onCandidateLongClicked(index: Int) {}
            })
            setCandidates(emptyList())
            measure(
                View.MeasureSpec.makeMeasureSpec(900, View.MeasureSpec.EXACTLY),
                View.MeasureSpec.makeMeasureSpec(120, View.MeasureSpec.EXACTLY),
            )
            layout(0, 0, 900, 120)
        }
        val toolbarTargets = bar.targets.visible().toList()
        assertEquals("Empty bar should expose 7 toolbar icons", 7, toolbarTargets.size)
        val provider = requireNotNull(bar.accessibilityNodeProvider)
        toolbarTargets.forEach { t ->
            assertTrue(provider.performAction(t.id, AccessibilityNodeInfo.ACTION_CLICK, null))
        }
        assertEquals(7, symbols.size)
    }

    @Test fun expandedPanelAdapterExposesCandidateDescriptionsAndDispatchesPick() {
        val ctx = RuntimeEnvironment.getApplication()
        com.hazukieq.hkrime.data.Config(ctx, skipDeploy = true)
        val picked = mutableListOf<CandidatePanelAdapter.Item>()
        val list = RecyclerView(ctx).apply { layoutManager = LinearLayoutManager(ctx) }
        val adapter = CandidatePanelAdapter(ctx) { picked += it }
        list.adapter = adapter
        val items = listOf(
            CandidatePanelAdapter.Item("你好", "ni hao", index = 0),
            CandidatePanelAdapter.Item("输入法", "shu ru fa", index = 1, openccModified = true),
            CandidatePanelAdapter.Item("全部", "", index = -1, isLoadAll = true),
        )
        adapter.submit(items)
        list.measure(
            View.MeasureSpec.makeMeasureSpec(600, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(600, View.MeasureSpec.EXACTLY),
        )
        list.layout(0, 0, 600, 600)

        assertEquals(3, list.childCount)
        assertEquals("candidate:你好", list.getChildAt(0).contentDescription)
        assertEquals("candidate:输入法", list.getChildAt(1).contentDescription)
        list.getChildAt(1).performClick()
        assertEquals(listOf("输入法"), picked.map { it.text })
    }

    @Test fun redrawClearsOldUnderline() {
        val view = Composition(RuntimeEnvironment.getApplication())
        for (end in listOf(2, 5, 0)) {
            view.render(TouchPreeditDisplayState("ni hao", 0, 6, 0, end))
            val text = view.text as Spanned
            val spans = text.getSpans(0, text.length, UnderlineSpan::class.java)
            assertEquals(
                if (end == 0) emptyList() else listOf(0 to end),
                spans.map { text.getSpanStart(it) to text.getSpanEnd(it) },
            )
        }
    }

    @Test fun sidebarRebindsAfterCollapse() {
        val ctx = RuntimeEnvironment.getApplication()
        com.hazukieq.hkrime.data.Config(ctx, skipDeploy = true)
        val list = RecyclerView(ctx).apply { layoutManager = LinearLayoutManager(ctx) }
        val groups = CandidateGroupAdapter(ctx, compact = true) {}
        list.adapter = groups
        for (labels in listOf(listOf("ni", "n"), emptyList(), listOf("hao"))) {
            groups.submit(labels.mapIndexed { i, label -> CandidateGroupAdapter.GroupItem(i, label, i == 0) })
            list.measure(
                View.MeasureSpec.makeMeasureSpec(384, View.MeasureSpec.EXACTLY),
                View.MeasureSpec.makeMeasureSpec(768, View.MeasureSpec.EXACTLY),
            )
            list.layout(0, 0, list.measuredWidth, list.measuredHeight)
            assertEquals(labels.mapIndexed { i, label -> if (i == 0) "*$label" else label }, groups.debugVisibleLabels())
            assertEquals(labels.size, list.childCount)
        }
    }
}
