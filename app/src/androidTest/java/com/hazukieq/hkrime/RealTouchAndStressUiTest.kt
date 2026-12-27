package com.hazukieq.hkrime

import android.os.SystemClock
import android.text.Spanned
import android.text.style.UnderlineSpan
import android.view.MotionEvent
import android.view.View
import android.widget.FrameLayout
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.hazukieq.hkrime.core.nativeengine.HkCoreNative as Native
import com.hazukieq.hkrime.data.Config
import com.hazukieq.hkrime.ime.keyboard.Event
import com.hazukieq.hkrime.ime.keyboard.Key
import com.hazukieq.hkrime.ime.keyboard.Keyboard
import com.hazukieq.hkrime.ime.keyboard.KeyboardView
import com.hazukieq.hkrime.ime.text.CandidateGroupAdapter
import com.hazukieq.hkrime.ime.text.Composition
import com.hazukieq.hkrime.ime.text.TouchPreeditDisplayState
import java.io.File
import java.util.Random
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/**
 * 真实 Android UI / 触摸与语料压测套件：
 * 1) 单键触发（ng / nz / th / mno -> m/o、9 键 a/e/o）+ 确认推进 + 退格撤回；
 * 2) 分词键 `'`（空态拒插、连按去重、12 键/9 键 `xi'an`/`fang'an`、跨分词确认与逐级退格）；
 * 3) 真实 `KeyboardView` 双指/三指快打 Rollover（正序/反序抬指、过期指针滑动隔离、分词键、22 键真实客语句子）；
 * 4) 真实语料长句（`hakka_400.tsv` 客语长句 + 真实用户日志普语 9 键长句）与 300 步双方案混合压测。
 */
@RunWith(AndroidJUnit4::class)
class RealTouchAndStressUiTest {

    private val hakka12Groups: List<Array<String>> = listOf(
        arrayOf("nz"),
        arrayOf("q", "t"),
        arrayOf("a", "b", "c"),
        arrayOf("d", "e", "f"),
        arrayOf("ng"),
        arrayOf("g", "h", "i"),
        arrayOf("k", "l"),
        arrayOf("m", "n", "o"),
        arrayOf("th"),
        arrayOf("p", "s"),
        arrayOf("v", "u", "r"),
        arrayOf("z", "j"),
    )

    private val hakka12Onsets = setOf("ng", "nz", "th")

    private val t9Groups: List<Array<String>> = listOf(
        arrayOf("a", "b", "c"),
        arrayOf("d", "e", "f"),
        arrayOf("g", "h", "i"),
        arrayOf("j", "k", "l"),
        arrayOf("m", "n", "o"),
        arrayOf("p", "q", "r", "s"),
        arrayOf("t", "u", "v"),
        arrayOf("w", "x", "y", "z"),
    )

    private fun encodeHakka12Atoms(reading: String): List<Array<String>> {
        val out = ArrayList<Array<String>>()
        val atomToGroup = HashMap<String, Array<String>>()
        for (g in hakka12Groups) {
            for (a in g) atomToGroup[a] = g
        }
        val allAtoms = atomToGroup.keys.toList()
        for (syl in reading.trim().split(Regex("\\s+"))) {
            if (syl.isEmpty()) continue
            var pos = 0
            while (pos < syl.length) {
                val best = allAtoms
                    .filter { syl.startsWith(it, pos) && (pos == 0 || it !in hakka12Onsets) }
                    .maxByOrNull { it.length }
                    ?: error("Unmapped hakka atom at '$syl'[$pos]")
                out.add(atomToGroup.getValue(best))
                pos += best.length
            }
        }
        return out
    }

    private fun encodeT9Atoms(reading: String): List<Array<String>> {
        val out = ArrayList<Array<String>>()
        for (ch in reading.lowercase()) {
            if (ch == ' ') continue
            if (ch == '\'') {
                out.add(arrayOf("'"))
                continue
            }
            val group = t9Groups.firstOrNull { ch.toString() in it }
                ?: error("Unmapped t9 char '$ch' in '$reading'")
            out.add(group)
        }
        return out
    }

    private fun withDeployedSession(test: (Long) -> Unit) {
        val ctx = InstrumentationRegistry.getInstrumentation().targetContext
        val root = kotlin.io.path.createTempDirectory(ctx.cacheDir.toPath(), "real-ui").toFile()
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
            } finally {
                Native.engineDestroy(engine)
            }
        } finally {
            root.deleteRecursively()
        }
    }

    private fun renderCompositionAndSidebar(
        preeditText: String,
        underlineEnd: Int,
        sidebarEntries: Array<String>,
        selectedReading: String? = null,
    ): Pair<List<Pair<Int, Int>>, List<String>> {
        val inst = InstrumentationRegistry.getInstrumentation()
        val ctx = inst.targetContext
        val spans = mutableListOf<Pair<Int, Int>>()
        val labels = mutableListOf<String>()
        inst.runOnMainSync {
            val container = FrameLayout(ctx)
            val composition = Composition(ctx).apply {
                applyFixedMetrics(textSizePx = 36, letterSpacing = 0.04f, paddingH = 16, paddingV = 8)
                applyThemeStyle(0xFF000000.toInt(), 0xFF1A73E8.toInt(), 0, 0, null)
            }
            val rv = RecyclerView(ctx).apply { layoutManager = LinearLayoutManager(ctx) }
            val adapter = CandidateGroupAdapter(ctx, compact = true) {}
            rv.adapter = adapter
            container.addView(composition)
            container.addView(rv)

            val clampedEnd = underlineEnd.coerceIn(0, preeditText.length)
            composition.render(
                TouchPreeditDisplayState(
                    text = preeditText,
                    highlightStart = 0,
                    highlightEnd = preeditText.length,
                    underlineStart = 0,
                    underlineEnd = clampedEnd,
                ),
            )
            adapter.submit(
                sidebarEntries.mapIndexedNotNull { idx, raw ->
                    val parts = raw.split('\t')
                    if (parts.size < 3 || parts[0].isEmpty()) return@mapIndexedNotNull null
                    CandidateGroupAdapter.GroupItem(
                        index = idx,
                        reading = parts[0],
                        selected = (selectedReading != null && parts[0] == selectedReading),
                        count = 0,
                    )
                },
            )
            val wSpec = View.MeasureSpec.makeMeasureSpec(1080, View.MeasureSpec.EXACTLY)
            val hSpec = View.MeasureSpec.makeMeasureSpec(480, View.MeasureSpec.AT_MOST)
            container.measure(wSpec, hSpec)
            container.layout(0, 0, 1080, 480)

            assertEquals(preeditText, composition.text.toString())
            val spanned = composition.text as? Spanned
            if (spanned != null) {
                for (span in spanned.getSpans(0, spanned.length, UnderlineSpan::class.java)) {
                    spans.add(spanned.getSpanStart(span) to spanned.getSpanEnd(span))
                }
            }
            labels.addAll(adapter.debugVisibleLabels(32))
        }
        return spans to labels
    }

    @Test
    fun singleKeyTriggersAndAdvancementMatrix() = withDeployedSession { session ->
        // 1) Hakka 12-key: single-key "ng" (~ng expands ngai/ngam, never truncated to "n")
        assertTrue(Native.sessionSelectSchema(session, "hakka"))
        assertTrue(Native.sessionPushTokens(session, arrayOf("ng")))
        assertTrue(Native.sessionConfirmSpan(session, "~ng", 1))
        var snap = requireNotNull(Native.sessionSnapshot(session, 48))
        assertEquals(1, snap.confirmedEnd)
        assertTrue(
            "~ng should expand multi-char ng syllables, got ${snap.readings.take(12)}",
            snap.readings.any { it.startsWith("ng") && it.length > 2 },
        )
        assertTrue(Native.sessionPushTokens(session, arrayOf("a", "b", "c")))
        assertTrue(Native.sessionPushTokens(session, arrayOf("g", "h", "i")))
        snap = requireNotNull(Native.sessionSnapshot(session, 48))
        assertTrue("Expected preedit starting with 'ng', got '${snap.preedit}'", snap.preedit.startsWith("ng"))
        val (ngSpans, ngLabels) = renderCompositionAndSidebar(snap.preedit, 2, Native.sessionSidebarSyllables(session, 16))
        assertEquals(listOf(0 to 2), ngSpans)
        assertTrue(ngLabels.isNotEmpty())
        assertTrue(Native.sessionKeyEvent(session, Native.KEY_BACKSPACE, 0)) // delete ghi
        assertTrue(Native.sessionKeyEvent(session, Native.KEY_BACKSPACE, 0)) // delete abc
        snap = requireNotNull(Native.sessionSnapshot(session, 16))
        assertEquals(1, snap.confirmedEnd)
        assertEquals("ng", snap.rawInput)
        assertTrue(Native.sessionKeyEvent(session, Native.KEY_BACKSPACE, 0)) // unconfirm ~ng
        assertEquals(0, requireNotNull(Native.sessionSnapshot(session, 16)).confirmedEnd)

        // 2) Hakka 12-key: single-key multigraph "nz" -> "nziong"
        Native.sessionReset(session)
        assertTrue(Native.sessionPushTokens(session, arrayOf("nz")))
        assertTrue(Native.sessionConfirmSpan(session, "~nz", 1))
        for (g in listOf(arrayOf("g", "h", "i"), arrayOf("m", "n", "o"), arrayOf("m", "n", "o"), arrayOf("g", "h", "i"))) {
            assertTrue(Native.sessionPushTokens(session, g))
        }
        snap = requireNotNull(Native.sessionSnapshot(session, 32))
        assertTrue("Expected nz preserved in '${snap.preedit}'", snap.preedit.startsWith("nz"))
        assertEquals(1, snap.confirmedEnd)

        // 3) Hakka 12-key: single-key multigraph "th" -> "thia"
        Native.sessionReset(session)
        assertTrue(Native.sessionPushTokens(session, arrayOf("th")))
        assertTrue(Native.sessionConfirmSpan(session, "~th", 1))
        assertTrue(Native.sessionPushTokens(session, arrayOf("g", "h", "i")))
        assertTrue(Native.sessionPushTokens(session, arrayOf("a", "b", "c")))
        snap = requireNotNull(Native.sessionSnapshot(session, 32))
        assertTrue("Expected th preserved in '${snap.preedit}'", snap.preedit.startsWith("th"))
        assertTrue(Native.sessionKeyEvent(session, Native.KEY_BACKSPACE, 0))
        assertTrue(Native.sessionKeyEvent(session, Native.KEY_BACKSPACE, 0))
        snap = requireNotNull(Native.sessionSnapshot(session, 16))
        assertEquals(1, snap.confirmedEnd)
        assertTrue(Native.sessionKeyEvent(session, Native.KEY_BACKSPACE, 0))
        assertEquals(0, requireNotNull(Native.sessionSnapshot(session, 16)).confirmedEnd)

        // 4) Hakka 12-key: single-key "mno" -> confirm "=m" -> append "abc" -> BS1/BS2
        Native.sessionReset(session)
        assertTrue(Native.sessionPushTokens(session, arrayOf("m", "n", "o")))
        val mnoSidebar = Native.sessionSidebarSyllables(session, 16).map { it.substringBefore('\t') }
        assertTrue("Expected m/n/o in mno sidebar, got $mnoSidebar", mnoSidebar.any { it == "m" || it == "n" || it == "o" })
        assertTrue(Native.sessionConfirmSpan(session, "=m", 1))
        assertTrue(Native.sessionPushTokens(session, arrayOf("a", "b", "c")))
        snap = requireNotNull(Native.sessionSnapshot(session, 16))
        assertEquals(1, snap.confirmedEnd)
        assertTrue(Native.sessionKeyEvent(session, Native.KEY_BACKSPACE, 0))
        assertEquals(1, requireNotNull(Native.sessionSnapshot(session, 16)).confirmedEnd)
        assertTrue(Native.sessionKeyEvent(session, Native.KEY_BACKSPACE, 0))
        assertEquals(0, requireNotNull(Native.sessionSnapshot(session, 16)).confirmedEnd)

        // 5) Mandarin 9-key: single keys "a", "e", "o" -> confirm "=e" -> append "ghi" -> BS1/BS2
        assertTrue(Native.sessionSelectSchema(session, "rime_ice"))
        assertTrue(Native.sessionPushTokens(session, arrayOf("d", "e", "f")))
        assertTrue(Native.sessionConfirmSpan(session, "=e", 1))
        assertTrue(Native.sessionPushTokens(session, arrayOf("g", "h", "i")))
        snap = requireNotNull(Native.sessionSnapshot(session, 32))
        assertEquals(1, snap.confirmedEnd)
        assertTrue("Expected preedit starting with 'e', got '${snap.preedit}'", snap.preedit.startsWith("e"))
        val (eSpans, eLabels) = renderCompositionAndSidebar(snap.preedit, 1, Native.sessionSidebarSyllables(session, 16))
        assertEquals(listOf(0 to 1), eSpans)
        assertTrue(eLabels.isNotEmpty())
        assertTrue(Native.sessionKeyEvent(session, Native.KEY_BACKSPACE, 0))
        assertEquals(1, requireNotNull(Native.sessionSnapshot(session, 16)).confirmedEnd)
        assertTrue(Native.sessionKeyEvent(session, Native.KEY_BACKSPACE, 0))
        assertEquals(0, requireNotNull(Native.sessionSnapshot(session, 16)).confirmedEnd)
    }

    @Test
    fun delimiterKeyFullMatrix() = withDeployedSession { session ->
        // 1) Leading delimiter ignored when empty
        assertTrue(Native.sessionSelectSchema(session, "hakka"))
        assertFalse(Native.sessionPushTokens(session, arrayOf("'")))
        assertFalse(requireNotNull(Native.sessionSnapshot(session, 8)).isComposing)

        // 2) Duplicate consecutive delimiters deduplicated to single "'"
        assertTrue(Native.sessionPushTokens(session, arrayOf("ng")))
        assertTrue(Native.sessionPushTokens(session, arrayOf("a", "b", "c")))
        assertTrue(Native.sessionPushTokens(session, arrayOf("'")))
        assertTrue(Native.sessionPushTokens(session, arrayOf("'")))
        var snap = requireNotNull(Native.sessionSnapshot(session, 16))
        assertEquals(1, snap.rawInput.count { it == '\'' })

        // 3) nga'i (ng + abc + ' + ghi) keeps delimiter in rawInput and splits preedit
        assertTrue(Native.sessionPushTokens(session, arrayOf("g", "h", "i")))
        snap = requireNotNull(Native.sessionSnapshot(session, 32))
        assertTrue("Expected delimiter in rawInput '${snap.rawInput}'", snap.rawInput.contains("'"))
        assertTrue(
            "Expected split preedit across delimiter, got '${snap.preedit}'",
            snap.preedit.contains(" ") || snap.preedit.contains("'"),
        )
        assertFalse("Unexpected double space in '${snap.preedit}'", snap.preedit.contains("  "))

        // 4) Confirm =ngai (3) -> push "'" -> push ghi -> BS1 deletes ghi -> BS2 deletes "'" -> BS3 unconfirms =ngai
        Native.sessionReset(session)
        assertTrue(Native.sessionPushTokens(session, arrayOf("ng")))
        assertTrue(Native.sessionPushTokens(session, arrayOf("a", "b", "c")))
        assertTrue(Native.sessionPushTokens(session, arrayOf("g", "h", "i")))
        assertTrue(Native.sessionConfirmSpan(session, "=ngai", 3))
        assertTrue(Native.sessionPushTokens(session, arrayOf("'")))
        assertTrue(Native.sessionPushTokens(session, arrayOf("g", "h", "i")))
        snap = requireNotNull(Native.sessionSnapshot(session, 32))
        assertEquals("ngag'g", snap.rawInput)
        assertTrue("Expected preedit starting with ngai, got '${snap.preedit}'", snap.preedit.startsWith("ngai"))
        assertEquals(3, snap.confirmedEnd)

        assertTrue(Native.sessionKeyEvent(session, Native.KEY_BACKSPACE, 0)) // delete ghi
        snap = requireNotNull(Native.sessionSnapshot(session, 16))
        assertEquals("ngag'", snap.rawInput)
        assertEquals("ngai'", snap.preedit)
        assertEquals(3, snap.confirmedEnd)

        assertTrue(Native.sessionKeyEvent(session, Native.KEY_BACKSPACE, 0)) // delete "'"
        snap = requireNotNull(Native.sessionSnapshot(session, 16))
        assertEquals("ngag", snap.rawInput)
        assertEquals(3, snap.confirmedEnd)

        assertTrue(Native.sessionKeyEvent(session, Native.KEY_BACKSPACE, 0)) // unconfirm =ngai
        snap = requireNotNull(Native.sessionSnapshot(session, 16))
        assertEquals("ngag", snap.rawInput)
        assertEquals(0, snap.confirmedEnd)

        // 5) Confirm across delimiter: ng+abc+ghi+'+def+abc -> =ngai (3) -> ~d (1) across "'"
        Native.sessionReset(session)
        for (g in listOf(
            arrayOf("ng"),
            arrayOf("a", "b", "c"),
            arrayOf("g", "h", "i"),
            arrayOf("'"),
            arrayOf("d", "e", "f"),
            arrayOf("a", "b", "c"),
        )) {
            assertTrue(Native.sessionPushTokens(session, g))
        }
        // Chronological replay check: confirm =ngai at len 3 then ~d at len 5
        Native.sessionReset(session)
        assertTrue(Native.sessionPushTokens(session, arrayOf("ng")))
        assertTrue(Native.sessionPushTokens(session, arrayOf("a", "b", "c")))
        assertTrue(Native.sessionPushTokens(session, arrayOf("g", "h", "i")))
        assertTrue(Native.sessionConfirmSpan(session, "=ngai", 3))
        assertTrue(Native.sessionPushTokens(session, arrayOf("'")))
        assertTrue(Native.sessionPushTokens(session, arrayOf("d", "e", "f")))
        assertTrue(Native.sessionConfirmSpan(session, "~d", 1))
        assertTrue(Native.sessionPushTokens(session, arrayOf("a", "b", "c")))
        snap = requireNotNull(Native.sessionSnapshot(session, 32))
        assertEquals(5, snap.confirmedEnd)
        assertTrue(Native.sessionKeyEvent(session, Native.KEY_BACKSPACE, 0)) // delete abc
        assertEquals(5, requireNotNull(Native.sessionSnapshot(session, 16)).confirmedEnd)
        assertTrue(Native.sessionKeyEvent(session, Native.KEY_BACKSPACE, 0)) // unconfirm ~d
        assertEquals(3, requireNotNull(Native.sessionSnapshot(session, 16)).confirmedEnd)
        assertTrue(Native.sessionKeyEvent(session, Native.KEY_BACKSPACE, 0)) // delete def
        assertEquals(3, requireNotNull(Native.sessionSnapshot(session, 16)).confirmedEnd)
        assertTrue(Native.sessionKeyEvent(session, Native.KEY_BACKSPACE, 0)) // delete "'"
        assertEquals("ngag", requireNotNull(Native.sessionSnapshot(session, 16)).rawInput)

        // 6) Mandarin 9-key: xi'an & fang'an (hkrime-core contract: "'" in rawInput, space-split in preedit)
        assertTrue(Native.sessionSelectSchema(session, "rime_ice"))
        for (g in encodeT9Atoms("xi'an")) assertTrue(Native.sessionPushTokens(session, g))
        snap = requireNotNull(Native.sessionSnapshot(session, 32))
        assertTrue("Expected delimiter in rawInput '${snap.rawInput}'", snap.rawInput.contains("'"))
        assertEquals("xi an", snap.preedit)
        assertTrue("Expected 西安 in ${snap.displayTexts.take(10)}", snap.displayTexts.contains("西安"))

        Native.sessionReset(session)
        for (g in encodeT9Atoms("fang'an")) assertTrue(Native.sessionPushTokens(session, g))
        snap = requireNotNull(Native.sessionSnapshot(session, 32))
        assertTrue("Expected delimiter in rawInput '${snap.rawInput}'", snap.rawInput.contains("'"))
        assertEquals("fang an", snap.preedit)
        assertTrue("Expected 方案 in ${snap.displayTexts.take(10)}", snap.displayTexts.contains("方案"))

        // Confirm =xi -> push "'" -> push abc+mno -> BS1..BS4 unwinds cleanly
        Native.sessionReset(session)
        assertTrue(Native.sessionPushTokens(session, arrayOf("w", "x", "y", "z")))
        assertTrue(Native.sessionPushTokens(session, arrayOf("g", "h", "i")))
        assertTrue(Native.sessionConfirmSpan(session, "=xi", 2))
        assertTrue(Native.sessionPushTokens(session, arrayOf("'")))
        assertTrue(Native.sessionPushTokens(session, arrayOf("a", "b", "c")))
        assertTrue(Native.sessionPushTokens(session, arrayOf("m", "n", "o")))
        assertTrue(Native.sessionKeyEvent(session, Native.KEY_BACKSPACE, 0)) // delete mno
        assertTrue(Native.sessionKeyEvent(session, Native.KEY_BACKSPACE, 0)) // delete abc
        assertEquals("wg'", requireNotNull(Native.sessionSnapshot(session, 16)).rawInput)
        assertEquals(2, requireNotNull(Native.sessionSnapshot(session, 16)).confirmedEnd)
        assertTrue(Native.sessionKeyEvent(session, Native.KEY_BACKSPACE, 0)) // delete "'"
        assertEquals("wg", requireNotNull(Native.sessionSnapshot(session, 16)).rawInput)
        assertTrue(Native.sessionKeyEvent(session, Native.KEY_BACKSPACE, 0)) // unconfirm =xi
        assertEquals(0, requireNotNull(Native.sessionSnapshot(session, 16)).confirmedEnd)
    }

    private class MultiPointerDispatcher(private val view: View) {
        private val active = LinkedHashMap<Int, Pair<Float, Float>>()
        private var downTime = 0L
        private var clock = SystemClock.uptimeMillis()

        private fun send(actionMasked: Int, actionIndex: Int) {
            val count = active.size
            val props = Array(count) { i ->
                MotionEvent.PointerProperties().apply {
                    id = active.keys.elementAt(i)
                    toolType = MotionEvent.TOOL_TYPE_FINGER
                }
            }
            val coords = Array(count) { i ->
                val (x, y) = active.values.elementAt(i)
                MotionEvent.PointerCoords().apply {
                    this.x = x
                    this.y = y
                    pressure = 1f
                    size = 1f
                }
            }
            val action = if (count == 1 && (actionMasked == MotionEvent.ACTION_DOWN || actionMasked == MotionEvent.ACTION_UP)) {
                actionMasked
            } else {
                actionMasked or (actionIndex shl MotionEvent.ACTION_POINTER_INDEX_SHIFT)
            }
            val ev = MotionEvent.obtain(
                downTime, clock, action, count, props, coords,
                0, 0, 1f, 1f, 0, 0, 0, 0,
            )
            try {
                view.onTouchEvent(ev)
            } finally {
                ev.recycle()
            }
            clock += 12L
        }

        fun down(id: Int, x: Float, y: Float) {
            if (active.isEmpty()) downTime = clock
            active[id] = x to y
            val idx = active.keys.indexOf(id)
            send(if (active.size == 1) MotionEvent.ACTION_DOWN else MotionEvent.ACTION_POINTER_DOWN, idx)
        }

        fun move(id: Int, x: Float, y: Float) {
            if (id !in active) return
            active[id] = x to y
            val idx = active.keys.indexOf(id)
            send(MotionEvent.ACTION_MOVE, idx)
        }

        fun up(id: Int) {
            val idx = active.keys.indexOf(id)
            if (idx < 0) return
            send(if (active.size == 1) MotionEvent.ACTION_UP else MotionEvent.ACTION_POINTER_UP, idx)
            active.remove(id)
        }
    }

    private fun keyTokenId(key: Key): String {
        val click = key.click
        return when {
            click != null && click.atoms.isNotEmpty() -> click.atoms.joinToString(",")
            click != null && click.select.isNotEmpty() -> click.select
            click != null && click.code != 0 -> "code:${click.code}"
            click != null && click.text.isNotEmpty() -> click.text
            else -> key.label.orEmpty()
        }
    }

    private fun findKeyCenter(kb: Keyboard, predicate: (Key) -> Boolean): Pair<Float, Float> {
        val key = kb.keys.firstOrNull(predicate)
            ?: error("Key not found in ${kb.keys.map { keyTokenId(it) }}")
        return (key.x + key.width / 2f) to (key.y + key.height / 2f)
    }

    @Test
    fun twoFingerRolloverOnRealKeyboardView() = withDeployedSession { session ->
        val inst = InstrumentationRegistry.getInstrumentation()
        val ctx = inst.targetContext
        val emitted = mutableListOf<String>()
        val emittedAtoms = mutableListOf<Array<String>>()

        inst.runOnMainSync {
            Config.get(ctx)
            val kv = KeyboardView(ctx)
            val kb12 = Keyboard(ctx, "hakka_12key")
            kv.keyboard = kb12
            kv.setOnKeyboardActionListener(object : KeyboardView.OnKeyboardActionListener {
                override fun onPress(primaryCode: Int) {}
                override fun onRelease(primaryCode: Int) {}
                override fun onEvent(event: Event?) {
                    event ?: return
                    if (event.atoms.isNotEmpty()) {
                        emitted.add(event.atoms.joinToString(","))
                        emittedAtoms.add(event.atoms)
                    } else if (event.select.isNotEmpty()) {
                        emitted.add(event.select)
                    } else if (event.text.isNotEmpty()) {
                        emitted.add(event.text)
                    } else {
                        emitted.add("code:${event.code}")
                    }
                }
                override fun onKey(primaryCode: Int, mask: Int) {}
                override fun onText(text: CharSequence?) {}
            })
            val wSpec = View.MeasureSpec.makeMeasureSpec(1080, View.MeasureSpec.EXACTLY)
            val hSpec = View.MeasureSpec.makeMeasureSpec(800, View.MeasureSpec.EXACTLY)
            kv.measure(wSpec, hSpec)
            kv.layout(0, 0, 1080, 800)

            val ng = findKeyCenter(kb12) { it.click?.atoms?.contentEquals(arrayOf("ng")) == true }
            val abc = findKeyCenter(kb12) { it.click?.atoms?.contentEquals(arrayOf("a", "b", "c")) == true }
            val ghi = findKeyCenter(kb12) { it.click?.atoms?.contentEquals(arrayOf("g", "h", "i")) == true }
            val def = findKeyCenter(kb12) { it.click?.atoms?.contentEquals(arrayOf("d", "e", "f")) == true }
            val delim = findKeyCenter(kb12) { it.click?.select == "english" || it.events.any { e -> e?.text == "'" } }

            // Case 3a: normal 2-finger rollover ng -> abc -> ghi
            emitted.clear()
            emittedAtoms.clear()
            val d1 = MultiPointerDispatcher(kv)
            d1.down(0, ng.first, ng.second)
            d1.down(1, abc.first, abc.second)
            d1.up(0)
            d1.down(2, ghi.first, ghi.second)
            d1.up(1)
            d1.up(2)
            assertEquals(listOf("ng", "a,b,c", "g,h,i"), emitted)
            Native.sessionSelectSchema(session, "hakka")
            Native.sessionReset(session)
            emittedAtoms.forEach { assertTrue(Native.sessionPushTokens(session, it)) }
            val snap3a = requireNotNull(Native.sessionSnapshot(session, 16))
            assertEquals("ngai", snap3a.preedit)
            assertTrue("Expected 吾 in ${snap3a.displayTexts}", snap3a.displayTexts.contains("吾"))

            // Case 3b: inverted lift 2-finger rollover + stale pointer move over def
            emitted.clear()
            val d2 = MultiPointerDispatcher(kv)
            d2.down(0, ng.first, ng.second)
            d2.down(1, abc.first, abc.second)
            d2.up(1) // second finger lifts BEFORE first!
            d2.move(0, def.first, def.second) // stale pointer slides over def
            d2.up(0)
            assertEquals(listOf("ng", "a,b,c"), emitted)

            // Case 3c: 2-finger rollover across delimiter key (Keyboard_en) with inverted lift
            emitted.clear()
            val d3 = MultiPointerDispatcher(kv)
            d3.down(0, ng.first, ng.second)
            d3.down(1, abc.first, abc.second)
            d3.up(0)
            d3.down(2, delim.first, delim.second)
            d3.up(2) // lifts before finger 1
            d3.up(1)
            assertEquals(3, emitted.size)
            assertEquals("ng", emitted[0])
            assertEquals("a,b,c", emitted[1])
            assertTrue(
                "Expected delimiter/EISU key event, got ${emitted[2]}",
                emitted[2] == "'" || emitted[2] == "english" || emitted[2] == "code:${android.view.KeyEvent.KEYCODE_EISU}",
            )

            // Case 3d: real hakka_400.tsv sentence "nga ji heu du jau zau soi liau" (22 keys) overlapping 2/3-finger rollover
            val corpusGroups = encodeHakka12Atoms("nga ji heu du jau zau soi liau")
            assertEquals(22, corpusGroups.size)
            emitted.clear()
            emittedAtoms.clear()
            val d4 = MultiPointerDispatcher(kv)
            val held = ArrayDeque<Int>()
            var nextId = 0
            for ((idx, grp) in corpusGroups.withIndex()) {
                val center = findKeyCenter(kb12) { it.click?.atoms?.contentEquals(grp) == true }
                val pid = nextId++
                d4.down(pid, center.first, center.second)
                held.addLast(pid)
                if (idx % 2 == 1 && held.size >= 2) {
                    // Inverted lift: lift newer finger before older finger
                    d4.up(held.removeLast())
                }
                while (held.size >= 2) {
                    d4.up(held.removeFirst())
                }
            }
            while (held.isNotEmpty()) d4.up(held.removeFirst())
            assertEquals(corpusGroups.map { it.joinToString(",") }, emitted)
            Native.sessionReset(session)
            emittedAtoms.forEach { assertTrue(Native.sessionPushTokens(session, it)) }
            val snap3d = requireNotNull(Native.sessionSnapshot(session, 32))
            assertTrue(snap3d.isComposing)
            assertTrue(snap3d.preedit.isNotEmpty())

            // Case 3e: real KeyboardView with pinyin_9key inverted-lift rollover for ni'hao
            val kb9 = Keyboard(ctx, "pinyin_9key")
            kv.keyboard = kb9
            kv.measure(wSpec, hSpec)
            kv.layout(0, 0, 1080, 800)
            val t9Seq = listOf(
                findKeyCenter(kb9) { it.click?.atoms?.contentEquals(arrayOf("m", "n", "o")) == true },
                findKeyCenter(kb9) { it.click?.atoms?.contentEquals(arrayOf("g", "h", "i")) == true },
                findKeyCenter(kb9) { it.click?.text == "@" || it.events.any { e -> e?.text == "'" } },
                findKeyCenter(kb9) { it.click?.atoms?.contentEquals(arrayOf("g", "h", "i")) == true },
                findKeyCenter(kb9) { it.click?.atoms?.contentEquals(arrayOf("a", "b", "c")) == true },
                findKeyCenter(kb9) { it.click?.atoms?.contentEquals(arrayOf("m", "n", "o")) == true },
            )
            emitted.clear()
            val d9 = MultiPointerDispatcher(kv)
            val held9 = ArrayDeque<Int>()
            var id9 = 0
            for ((idx, c) in t9Seq.withIndex()) {
                val pid = id9++
                d9.down(pid, c.first, c.second)
                held9.addLast(pid)
                if (idx % 2 == 1 && held9.size >= 2) d9.up(held9.removeLast())
                while (held9.size >= 2) d9.up(held9.removeFirst())
            }
            while (held9.isNotEmpty()) d9.up(held9.removeFirst())
            assertEquals(
                listOf("m,n,o", "g,h,i", "@", "g,h,i", "a,b,c", "m,n,o"),
                emitted.map { if (it == "'") "@" else it },
            )
        }
    }

    @Test
    fun realCorpusLongChainsAnd300StepUiStress() = withDeployedSession { session ->
        // Authentic sentences from hakka_400.tsv (no invented dialect text)
        val hakkaSentences = listOf(
            "gam ngam song zit hok ki ngai hok thip gin",
            "nga ja tin thiong cung thin sip ki nzit nzi",
            "ze thia lau nzin dit set gon jiu kon but",
            "ja nziong nga min pak liau",
            "cu gi hau ciong mut mai nziet biang qe",
            "ta mun but den nga dit",
        )
        assertTrue(Native.sessionSelectSchema(session, "hakka"))
        for (sentence in hakkaSentences) {
            Native.sessionReset(session)
            val tokens = encodeHakka12Atoms(sentence)
            var confirmedOnce = false
            for ((idx, atoms) in tokens.withIndex()) {
                assertTrue(Native.sessionPushTokens(session, atoms))
                if (!confirmedOnce && idx == 2) {
                    val sidebar = Native.sessionSidebarSyllables(session, 16)
                    if (sidebar.isNotEmpty()) {
                        val parts = sidebar[0].split('\t')
                        val prefix = if (parts[2] == "1") "~" else "="
                        val spanLen = parts[1].toInt()
                        if (spanLen > 0) {
                            Native.sessionConfirmSpan(session, "$prefix${parts[0]}", spanLen)
                            confirmedOnce = true
                        }
                    }
                }
                if (idx == 5) {
                    assertTrue(Native.sessionPushTokens(session, arrayOf("'")))
                    assertTrue(Native.sessionKeyEvent(session, Native.KEY_BACKSPACE, 0))
                }
            }
            val snap = requireNotNull(Native.sessionSnapshot(session, 32))
            assertTrue(snap.isComposing)
            assertTrue(snap.size > 0)
            assertFalse("Unexpected raw handle leak in '${snap.preedit}'", snap.preedit.any { it in 'A'..'L' })
            val ulEnd = snap.confirmedEnd.coerceAtMost(snap.preedit.length)
            val (spans, labels) = renderCompositionAndSidebar(snap.preedit, ulEnd, Native.sessionSidebarSyllables(session, 16))
            assertTrue(labels.isNotEmpty())
            for ((s, e) in spans) assertTrue(s in 0..e && e <= snap.preedit.length)
            // Backspace unwinds 3 times without crashing or leaving stale confirmed_end > preedit
            repeat(3) {
                assertTrue(Native.sessionKeyEvent(session, Native.KEY_BACKSPACE, 0))
                val bsSnap = requireNotNull(Native.sessionSnapshot(session, 16))
                assertTrue(bsSnap.isComposing)
            }
        }

        // Authentic Mandarin 9-key sentences from recorded user emulator logs
        val mandarinSentences = listOf(
            "wo shi zhong guo ren wo xiang",
            "zen me ke neng bu qu chao e",
        )
        assertTrue(Native.sessionSelectSchema(session, "rime_ice"))
        for (sentence in mandarinSentences) {
            Native.sessionReset(session)
            for (atoms in encodeT9Atoms(sentence)) {
                assertTrue(Native.sessionPushTokens(session, atoms))
            }
            val snap = requireNotNull(Native.sessionSnapshot(session, 32))
            assertTrue(snap.isComposing)
            assertTrue(snap.size > 0)
            val (_, labels) = renderCompositionAndSidebar(snap.preedit, 0, Native.sessionSidebarSyllables(session, 16))
            assertTrue(labels.isNotEmpty())
        }

        // 300-step randomized dual-schema stress loop (all 12/8 keys + delimiter + sidebar confirms + at-tail switches + backspace + partial/full picks)
        val rng = Random(20261227)
        var currentSchema = "hakka"
        assertTrue(Native.sessionSelectSchema(session, currentSchema))
        for (step in 0 until 300) {
            if (step % 50 == 0) {
                currentSchema = if (currentSchema == "hakka") "rime_ice" else "hakka"
                assertTrue(Native.sessionSelectSchema(session, currentSchema))
            }
            val keys = if (currentSchema == "hakka") hakka12Groups else t9Groups
            val snap = requireNotNull(Native.sessionSnapshot(session, 16))
            when (rng.nextInt(7)) {
                0, 1, 2 -> if (snap.rawInput.length < 18) {
                    Native.sessionPushTokens(session, keys[rng.nextInt(keys.size)])
                }
                3 -> if (snap.isComposing) {
                    Native.sessionPushTokens(session, arrayOf("'"))
                }
                4 -> if (snap.isComposing) {
                    val sidebar = Native.sessionSidebarSyllables(session, 16)
                    if (sidebar.isNotEmpty()) {
                        val parts = sidebar[rng.nextInt(sidebar.size)].split('\t')
                        if (parts.size >= 3) {
                            val prefix = if (parts[2] == "1") "~" else "="
                            val end = parts[1].toIntOrNull() ?: 0
                            val spanLen = if (end > snap.confirmedEnd) end - snap.confirmedEnd else 0
                            Native.sessionConfirmSpan(session, "$prefix${parts[0]}", spanLen)
                        }
                    }
                }
                5 -> if (snap.isComposing) {
                    Native.sessionKeyEvent(session, Native.KEY_BACKSPACE, 0)
                }
                6 -> if (snap.size > 0) {
                    Native.sessionSelectCandidate(session, rng.nextInt(snap.size.coerceAtMost(5)))
                }
            }
            val after = requireNotNull(Native.sessionSnapshot(session, 16))
            assertFalse("Raw handle leak at step $step: '${after.preedit}'", after.preedit.any { it in 'A'..'L' })
            if (after.isComposing && step % 3 == 0) {
                val sidebar = Native.sessionSidebarSyllables(session, 16)
                val (spans, _) = renderCompositionAndSidebar(
                    after.preedit,
                    after.confirmedEnd.coerceAtMost(after.preedit.length),
                    sidebar,
                )
                for ((s, e) in spans) assertTrue(s in 0..e && e <= after.preedit.length)
            }
        }
    }
}
