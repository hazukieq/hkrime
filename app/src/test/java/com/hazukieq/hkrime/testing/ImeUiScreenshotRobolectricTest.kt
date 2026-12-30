package com.hazukieq.hkrime.testing

import android.app.Activity
import android.graphics.Color
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.LinearLayout
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.github.takahirom.roborazzi.captureRoboImage
import com.hazukieq.hkrime.data.Config
import com.hazukieq.hkrime.ime.keyboard.Keyboard
import com.hazukieq.hkrime.ime.keyboard.KeyboardView
import com.hazukieq.hkrime.ime.text.Candidate
import com.hazukieq.hkrime.ime.text.CandidateGroupAdapter
import com.hazukieq.hkrime.ime.text.CandidatePanelAdapter
import com.hazukieq.hkrime.ime.text.Composition
import com.hazukieq.hkrime.ime.text.TouchPreeditDisplayState
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config as RoboConfig
import org.robolectric.annotation.GraphicsMode

/**
 * L2 本地逐像素视觉截图回归套件（Roborazzi + Robolectric NATIVE 图形管线，零模拟器）。
 *
 * 录制黄金基线：
 *   JAVA_HOME=$HOME/openjdk/openjdk17 ./gradlew recordRoborazziDebug
 * 校验像素回归：
 *   JAVA_HOME=$HOME/openjdk/openjdk17 ./gradlew verifyRoborazziDebug
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@RoboConfig(sdk = [33], qualifiers = "w411dp-h891dp-xhdpi")
class ImeUiScreenshotRobolectricTest {

    @Before fun setup() {
        Config(RuntimeEnvironment.getApplication(), skipDeploy = true)
    }

    private fun hostAndCapture(view: View, widthPx: Int, heightPx: Int, fileName: String) {
        val activity = Robolectric.buildActivity(Activity::class.java).setup().get()
        val root = FrameLayout(activity).apply {
            setBackgroundColor(Color.WHITE)
            addView(view, FrameLayout.LayoutParams(widthPx, heightPx))
        }
        activity.setContentView(root, ViewGroup.LayoutParams(widthPx, heightPx))
        root.measure(
            View.MeasureSpec.makeMeasureSpec(widthPx, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(heightPx, View.MeasureSpec.EXACTLY),
        )
        root.layout(0, 0, widthPx, heightPx)
        view.captureRoboImage("src/test/snapshots/images/$fileName")
    }

    private fun captureKeyboard(layoutId: String, fileName: String) {
        val ctx = RuntimeEnvironment.getApplication()
        val kb = Keyboard(ctx, layoutId)
        val view = KeyboardView(ctx).apply {
            reset(ctx)
            setPadding(8, 8, 8, 8)
            keyboard = kb
        }
        val w = (kb.minWidth + 16).coerceAtLeast(720)
        val h = (kb.height + 16).coerceAtLeast(360)
        hostAndCapture(view, w, h, fileName)
    }

    @Test fun snapshotHakka12KeyKeyboard() {
        captureKeyboard("hakka_12key", "keyboard_hakka_12key.png")
    }

    @Test fun snapshotLetterQwertyKeyboard() {
        captureKeyboard("letter", "keyboard_letter_qwerty.png")
    }

    @Test fun snapshotPinyin9KeyKeyboard() {
        captureKeyboard("pinyin_9key", "keyboard_pinyin_9key.png")
    }

    @Test fun snapshotNumberKeyboard() {
        captureKeyboard("number", "keyboard_number.png")
    }

    @Test fun snapshotCandidateBarPopulated() {
        val ctx = RuntimeEnvironment.getApplication()
        val bar = Candidate(ctx).apply {
            reset(ctx)
            setCandidates(
                listOf(
                    Candidate.BarEntry("你好", "ni hao"),
                    Candidate.BarEntry("输入法", "shu ru fa"),
                    Candidate.BarEntry("中文", "zhong wen", openccModified = true),
                    Candidate.BarEntry("测试", null),
                    Candidate.BarEntry("键盘", null),
                    Candidate.BarEntry("候选词", null),
                ),
            )
        }
        hostAndCapture(bar, 822, 112, "candidate_bar_populated.png")
    }

    @Test fun snapshotCandidateBarEmptyToolbar() {
        val ctx = RuntimeEnvironment.getApplication()
        val bar = Candidate(ctx).apply {
            reset(ctx)
            setCandidates(emptyList())
        }
        hostAndCapture(bar, 822, 112, "candidate_bar_empty_toolbar.png")
    }

    @Test fun snapshotCompositionPreeditUnderline() {
        val ctx = RuntimeEnvironment.getApplication()
        val comp = Composition(ctx).apply {
            setBackgroundColor(Color.parseColor("#F5F7FA"))
            applyFixedMetrics(textSizePx = 36, letterSpacing = 0.04f, paddingH = 24, paddingV = 16)
            applyThemeStyle(Color.parseColor("#111827"), Color.parseColor("#1A73E8"), 0, 0, null)
            render(TouchPreeditDisplayState("ni hao shi jie", 0, 14, 0, 6))
        }
        hostAndCapture(comp, 640, 96, "composition_preedit_underline.png")
    }

    @Test fun snapshotExpandedPanelSidebarAndGrid() {
        val ctx = RuntimeEnvironment.getApplication()
        val panel = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            setBackgroundColor(Color.parseColor("#F8FAFC"))
        }
        val left = RecyclerView(ctx).apply {
            layoutManager = LinearLayoutManager(ctx)
            adapter = CandidateGroupAdapter(ctx, compact = true) {}.also {
                it.submit(
                    listOf(
                        CandidateGroupAdapter.GroupItem(0, "ni", true),
                        CandidateGroupAdapter.GroupItem(1, "n", false),
                        CandidateGroupAdapter.GroupItem(2, "hao", false),
                        CandidateGroupAdapter.GroupItem(3, "h", false),
                    ),
                )
            }
        }
        val right = RecyclerView(ctx).apply {
            layoutManager = LinearLayoutManager(ctx)
            adapter = CandidatePanelAdapter(ctx) {}.also {
                it.submit(
                    listOf(
                        CandidatePanelAdapter.Item("你", "ni", index = 0),
                        CandidatePanelAdapter.Item("你好", "ni hao", index = 1),
                        CandidatePanelAdapter.Item("输入法", "shu ru fa", index = 2, openccModified = true),
                        CandidatePanelAdapter.Item("全部", "", index = -1, isLoadAll = true),
                    ),
                )
            }
        }
        panel.addView(left, LinearLayout.LayoutParams(180, 420))
        panel.addView(right, LinearLayout.LayoutParams(642, 420))
        hostAndCapture(panel, 822, 420, "expanded_panel_sidebar_and_grid.png")
    }
}
