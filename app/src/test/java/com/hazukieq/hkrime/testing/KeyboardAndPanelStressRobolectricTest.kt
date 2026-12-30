package com.hazukieq.hkrime.testing

import android.os.Looper
import android.text.Spanned
import android.text.style.UnderlineSpan
import android.view.View
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.hazukieq.hkrime.MultiPointerDispatcher
import com.hazukieq.hkrime.core.multikey.CompositionSession
import com.hazukieq.hkrime.core.multikey.CompositionSession.Origin
import com.hazukieq.hkrime.core.multikey.MultiKeyProfile
import com.hazukieq.hkrime.data.Config
import com.hazukieq.hkrime.ime.core.EditorInstance
import com.hazukieq.hkrime.ime.enums.InlineModeType
import com.hazukieq.hkrime.ime.keyboard.Event
import com.hazukieq.hkrime.ime.keyboard.Key
import com.hazukieq.hkrime.ime.keyboard.Keyboard
import com.hazukieq.hkrime.ime.keyboard.KeyboardView
import com.hazukieq.hkrime.ime.text.Candidate
import com.hazukieq.hkrime.ime.text.CandidateGroupAdapter
import com.hazukieq.hkrime.ime.text.Composition
import com.hazukieq.hkrime.ime.text.TouchPreeditDisplayState
import java.util.Random
import java.util.concurrent.TimeUnit
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config as RoboConfig

/**
 * 业界规范级压力与模糊测试（Property-based Deterministic Fuzz + Latency Percentile Gate）：
 * 1) 固定 PRNG 种子确保任何故障 100% 可复现；
 * 2) 每步执行强不变式校验（Invariant Checking）：无残留指针、无越界选区、无非法提交、无节点遮挡；
 * 3) 采集纳秒级单步耗时分布（P50 / P95 / P99），守卫 O(N^2) 退化与主线程卡顿风险。
 */
@RunWith(RobolectricTestRunner::class)
@RoboConfig(sdk = [33])
class KeyboardAndPanelStressRobolectricTest {
    private val allLayouts = listOf(
        "hakka_12key",
        "letter",
        "pinyin_9key",
        "wubi_qwerty",
        "stroke_9key",
        "bopomofo_kbd",
        "english",
        "number",
    )

    private fun percentileMs(samplesNs: LongArray, p: Double): Double {
        val sorted = samplesNs.copyOf().apply { sort() }
        val idx = ((sorted.size - 1) * p).toInt().coerceIn(0, sorted.lastIndex)
        return sorted[idx] / 1_000_000.0
    }

    @Test fun deterministic3000StepMultiKeyboardTouchFuzzWithLatencyAndRecoveryGate() {
        val ctx = RuntimeEnvironment.getApplication()
        Config(ctx, skipDeploy = true)
        val sent = mutableListOf<Event>()
        val view = KeyboardView(ctx).apply {
            reset(ctx)
            setOnKeyboardActionListener(object : KeyboardView.OnKeyboardActionListener {
                override fun onPress(primaryCode: Int) {}
                override fun onRelease(primaryCode: Int) {}
                override fun onEvent(event: Event?) { if (event != null) sent += event }
                override fun onKey(primaryCode: Int, mask: Int) {}
                override fun onText(text: CharSequence?) {}
            })
        }
        val touch = MultiPointerDispatcher(view)
        val rng = Random(0x5EED_2026L)
        val keyboards = allLayouts.associateWith { Keyboard(ctx, it) }

        fun mount(kb: Keyboard, padH: Int, padV: Int) {
            view.setPadding(padH, padV, padH, padV)
            view.keyboard = kb
            view.measure(
                View.MeasureSpec.makeMeasureSpec(kb.minWidth + padH * 2, View.MeasureSpec.EXACTLY),
                View.MeasureSpec.makeMeasureSpec(kb.height + padV * 2, View.MeasureSpec.EXACTLY),
            )
            view.layout(0, 0, view.measuredWidth, view.measuredHeight)
        }

        var currentKb = keyboards.getValue("hakka_12key")
        mount(currentKb, 4, 6)

        val steps = 3000
        val stepLatenciesNs = LongArray(steps)

        for (step in 0 until steps) {
            val t0 = System.nanoTime()
            val keys = currentKb.keys
            val op = rng.nextInt(100)
            when {
                // 45% 正常单指打字（带轻微抖动）
                op < 45 -> {
                    val k = keys[rng.nextInt(keys.size)]
                    val x = k.x + view.paddingLeft + k.width * (0.2f + rng.nextFloat() * 0.6f)
                    val y = k.y + view.paddingTop + k.height * (0.2f + rng.nextFloat() * 0.6f)
                    touch.down(0, x, y)
                    if (rng.nextBoolean()) touch.move(0, x + rng.nextInt(5) - 2, y + rng.nextInt(5) - 2)
                    touch.up(0)
                }
                // 20% 2~4 指并发 Rollover（乱序抬指 + 过期指针抖动）
                op < 65 -> {
                    val fingers = 2 + rng.nextInt(3)
                    for (p in 0 until fingers) {
                        val k = keys[rng.nextInt(keys.size)]
                        touch.down(p, k.x + view.paddingLeft + k.width / 2f, k.y + view.paddingTop + k.height / 2f)
                    }
                    val order = (0 until fingers).toMutableList().apply { shuffle(rng) }
                    for (p in order) {
                        if (rng.nextBoolean()) touch.move(p, rng.nextFloat() * view.width, rng.nextFloat() * view.height)
                        touch.up(p)
                    }
                }
                // 10% 滑选跨键
                op < 75 -> {
                    val k1 = keys[rng.nextInt(keys.size)]
                    val k2 = keys[rng.nextInt(keys.size)]
                    touch.down(0, k1.x + view.paddingLeft + k1.width / 2f, k1.y + view.paddingTop + k1.height / 2f)
                    repeat(4) {
                        touch.move(0, k2.x + view.paddingLeft + k2.width / 2f, k2.y + view.paddingTop + k2.height / 2f)
                    }
                    touch.up(0)
                }
                // 8% 系统打断 ACTION_CANCEL
                op < 83 -> {
                    val k = keys[rng.nextInt(keys.size)]
                    touch.down(0, k.x + view.paddingLeft + k.width / 2f, k.y + view.paddingTop + k.height / 2f)
                    if (rng.nextBoolean()) {
                        val k2 = keys[rng.nextInt(keys.size)]
                        touch.down(1, k2.x + view.paddingLeft + k2.width / 2f, k2.y + view.paddingTop + k2.height / 2f)
                    }
                    touch.cancel()
                }
                // 7% 越界/边缘异常坐标 Fuzz
                op < 90 -> {
                    val badX = when (rng.nextInt(4)) {
                        0 -> -50f
                        1 -> view.width + 50f
                        2 -> 0f
                        else -> view.width.toFloat()
                    }
                    val badY = when (rng.nextInt(4)) {
                        0 -> -30f
                        1 -> view.height + 30f
                        2 -> 0f
                        else -> view.height.toFloat()
                    }
                    touch.tap(badX, badY)
                }
                // 5% 长按/连发 + 释放
                op < 95 -> {
                    val k = keys[rng.nextInt(keys.size)]
                    touch.down(0, k.x + view.paddingLeft + k.width / 2f, k.y + view.paddingTop + k.height / 2f)
                    shadowOf(Looper.getMainLooper()).idleFor((150 + rng.nextInt(400)).toLong(), TimeUnit.MILLISECONDS)
                    touch.up(0)
                }
                // 5% 热切换键盘布局与 padding
                else -> {
                    currentKb = keyboards.getValue(allLayouts[rng.nextInt(allLayouts.size)])
                    mount(currentKb, rng.nextInt(12), rng.nextInt(12))
                    assertEquals(currentKb.keys.size, view.targets.visible().count())
                }
            }
            assertEquals("Step $step leaked active pointer", 0, touch.activePointerCount)
            stepLatenciesNs[step] = System.nanoTime() - t0

            // 每 250 步做一次健康恢复探针：验证正常单指敲击绝不锁死
            if (step % 250 == 249) {
                val probe = currentKb.keys.first { !Key.isImeModifierKey(it.code) && it.click != null }
                val before = sent.size
                touch.tap(
                    probe.x + view.paddingLeft + probe.width / 2f,
                    probe.y + view.paddingTop + probe.height / 2f,
                )
                assertTrue("Keyboard froze after stress step $step on ${currentKb.minWidth}", sent.size > before)
            }
        }

        val p95Ms = percentileMs(stepLatenciesNs, 0.95)
        val p99Ms = percentileMs(stepLatenciesNs, 0.99)
        assertTrue("Touch stress must emit events", sent.size > 1000)
        // JVM Robolectric 环境下给宽松但有意义的退化门禁（防止 O(N^2) 回归）
        assertTrue("Touch dispatch P95 regressed: ${"%.2f".format(p95Ms)}ms", p95Ms < 15.0)
        assertTrue("Touch dispatch P99 regressed: ${"%.2f".format(p99Ms)}ms", p99Ms < 50.0)
    }

    @Test fun deterministic2000StepCandidateBarScrollPanelAndPreeditStress() {
        val ctx = RuntimeEnvironment.getApplication()
        Config(ctx, skipDeploy = true)
        val bar = Candidate(ctx).apply { reset(ctx) }
        val comp = Composition(ctx)
        val list = RecyclerView(ctx).apply { layoutManager = LinearLayoutManager(ctx) }
        val groups = CandidateGroupAdapter(ctx, compact = true) {}
        list.adapter = groups
        val touch = MultiPointerDispatcher(bar)
        val rng = Random(0xC0DE_4096L)

        val steps = 2000
        val latenciesNs = LongArray(steps)

        for (step in 0 until steps) {
            val t0 = System.nanoTime()
            val width = 480 + rng.nextInt(600)
            val count = when (rng.nextInt(10)) {
                0, 1 -> 0
                2 -> 1
                else -> 2 + rng.nextInt(47)
            }
            val entries = List(count) { i ->
                val text = if (i % 5 == 0) "长候选词$i" else "词$i"
                val comment = if (rng.nextInt(4) == 0) "pin$i" else null
                Candidate.BarEntry(text, comment, openccModified = (i % 7 == 0))
            }
            bar.setCandidates(entries)
            bar.measure(
                View.MeasureSpec.makeMeasureSpec(width, View.MeasureSpec.EXACTLY),
                View.MeasureSpec.makeMeasureSpec(120, View.MeasureSpec.EXACTLY),
            )
            bar.layout(0, 0, width, 120)

            // 随机横向拖拽滚动候选条
            if (count > 0 && rng.nextBoolean()) {
                val startX = width * 0.7f
                touch.down(0, startX, 60f)
                val delta = (rng.nextInt(400) - 200).toFloat()
                touch.move(0, (startX + delta * 0.5f).coerceIn(0f, width.toFloat()), 60f)
                touch.move(0, (startX + delta).coerceIn(0f, width.toFloat()), 60f)
                if (rng.nextInt(10) == 0) touch.cancel() else touch.up(0)
            }

            // 不变式：无障碍可见词节点绝不与展开按钮重叠，且都在视口内
            val visible = bar.targets.visible().toList()
            if (count > 0) {
                val expand = visible.single { it.name == "bar:▼" }
                val words = visible.filter { it.name.startsWith("bar:word:") }
                assertTrue("Visible words must stay left of expand button at step $step", words.all { it.bounds.right <= expand.bounds.left })
                assertTrue("Visible words must stay within bar bounds at step $step", words.all { it.bounds.left >= 0 && it.bounds.right <= width })
            } else {
                assertTrue("Empty bar must not leak word targets", visible.none { it.name.startsWith("bar:word:") })
            }

            // 同步压测预编辑下划线与侧边栏分组重绑定
            val preedit = "ni hao shi jie ce shi".take(1 + rng.nextInt(20))
            val underlineEnd = rng.nextInt(preedit.length + 1)
            comp.render(TouchPreeditDisplayState(preedit, 0, preedit.length, 0, underlineEnd))
            val spanned = comp.text as Spanned
            val spans = spanned.getSpans(0, spanned.length, UnderlineSpan::class.java)
            assertTrue("At most one underline span", spans.size <= 1)
            if (spans.isNotEmpty()) {
                val s = spanned.getSpanStart(spans[0])
                val e = spanned.getSpanEnd(spans[0])
                assertTrue("Underline span out of bounds: [$s, $e] in len=${spanned.length}", s in 0..e && e <= spanned.length)
            }

            if (step % 4 == 0) {
                val gCount = rng.nextInt(10)
                groups.submit(List(gCount) { i -> CandidateGroupAdapter.GroupItem(i, "syl$i", i == 0) })
                list.measure(
                    View.MeasureSpec.makeMeasureSpec(320, View.MeasureSpec.EXACTLY),
                    View.MeasureSpec.makeMeasureSpec(640, View.MeasureSpec.EXACTLY),
                )
                list.layout(0, 0, 320, 640)
                assertEquals(gCount, groups.debugVisibleLabels().size)
            }

            latenciesNs[step] = System.nanoTime() - t0
        }

        val p95Ms = percentileMs(latenciesNs, 0.95)
        assertTrue("Candidate/panel stress P95 regressed: ${"%.2f".format(p95Ms)}ms", p95Ms < 15.0)
    }

    @Test fun deterministic1500StepEditorAndSessionStateMachineFuzz() {
        val savedProfile = MultiKeyProfile.active
        try {
            MultiKeyProfile.active = MultiKeyProfile.Mandarin9Key
            val rng = Random(0xF00D_1500L)
            var host = FakeInputConnection()
            val session = CompositionSession()
            val editor = EditorInstance({ host.connection }, { null }, { text, owner, write ->
                session.commitThrough(text, owner, write) != null
            })
            val modes = InlineModeType.values()
            val codes = listOf("64", "426", "64426", "824'43", "94664486")
            val words = listOf("你", "好", "你好", "太", "哥", "中国")

            for (step in 0 until 1500) {
                when (rng.nextInt(100)) {
                    in 0..24 -> {
                        val code = codes[rng.nextInt(codes.size)]
                        session.bindEditor(CompositionSession.EditorIdentity(null, host.connection))
                        session.input(code)
                    }
                    in 25..39 -> {
                        val mode = modes[rng.nextInt(modes.size)]
                        host.rejectComposing = rng.nextInt(6) == 0
                        editor.updateInline(host.connection, mode, { words[rng.nextInt(words.size)] }, { "ni hao" })
                        host.rejectComposing = false
                    }
                    in 40..54 -> {
                        if (session.active && session.pending.isNotEmpty()) {
                            val consume = 1 + rng.nextInt(session.pending.length)
                            session.pick(words[rng.nextInt(words.size)], "syl", consume, Origin.BAR)
                        }
                    }
                    in 55..69 -> {
                        host.rejectCommit = rng.nextInt(5) == 0
                        editor.commitText(words[rng.nextInt(words.size)])
                        host.rejectCommit = false
                    }
                    in 70..79 -> {
                        session.undo()
                    }
                    in 80..87 -> {
                        editor.performImeUndo()
                    }
                    in 88..93 -> {
                        // 模拟切焦点：旧宿主结束 composing，切换新宿主
                        host.connection.finishComposingText()
                        editor.resetInlineComposingCache()
                        host = FakeInputConnection()
                        session.cancel()
                        assertFalse(session.active)
                    }
                    else -> {
                        session.confirmPhonetic(if (rng.nextBoolean()) "ni" else "hao", rng.nextBoolean())
                    }
                }

                // 强不变式（每步必过）
                val len = host.buffer.length
                assertTrue("selectionStart out of range at step $step", host.selectionStart in 0..len)
                assertTrue("selectionEnd out of range at step $step", host.selectionEnd in 0..len)
                assertEquals("batchEditDepth leaked at step $step", 0, host.batchEditDepth)
                if (host.composingStart >= 0) {
                    assertTrue(
                        "Invalid composing span [${host.composingStart}, ${host.composingEnd}] len=$len at step $step",
                        host.composingStart <= host.composingEnd && host.composingEnd <= len,
                    )
                }
            }
        } finally {
            MultiKeyProfile.active = savedProfile
        }
    }
}
