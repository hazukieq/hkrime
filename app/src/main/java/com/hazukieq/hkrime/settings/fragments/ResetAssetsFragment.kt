package com.hazukieq.hkrime.settings.fragments

import android.content.Context
import android.content.res.ColorStateList
import android.content.res.Configuration
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.RippleDrawable
import android.os.Bundle
import android.util.TypedValue
import android.view.Gravity
import android.view.LayoutInflater
import android.view.Menu
import android.view.View
import android.view.ViewGroup
import android.widget.CheckBox
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import androidx.core.content.ContextCompat
import androidx.core.view.forEach
import androidx.fragment.app.Fragment
import androidx.lifecycle.lifecycleScope
import com.blankj.utilcode.util.ToastUtils
import com.hazukieq.hkrime.R
import com.hazukieq.hkrime.data.Config
import com.hazukieq.hkrime.ime.core.HkrimeService
import com.hazukieq.hkrime.util.HkrimeUtils
import com.hazukieq.hkrime.util.createLoadingDialog
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * 恢复默认配置详情页（与 HardwareKeyboardFragment 统一的卡片风格，替代旧版多选对话框）。
 */
class ResetAssetsFragment : Fragment() {

    private data class AssetMeta(
        val key: String,
        val title: String,
        val subtitle: String,
    )

    private var assetMetas: List<AssetMeta> = emptyList()
    private val checkBoxes = mutableListOf<CheckBox>()
    private var selectAllView: TextView? = null
    private var actionButton: TextView? = null
    private var isRestoring = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setHasOptionsMenu(true)
    }

    override fun onResume() {
        super.onResume()
        activity?.title = getString(R.string.conf__reset_title)
    }

    @Deprecated("Deprecated in Java")
    override fun onPrepareOptionsMenu(menu: Menu) {
        menu.forEach { item -> item.isVisible = false }
        super.onPrepareOptionsMenu(menu)
    }

    override fun onCreateView(
        inflater: LayoutInflater,
        container: ViewGroup?,
        savedInstanceState: Bundle?,
    ): View {
        val ctx = requireContext()
        val ink = ContextCompat.getColor(ctx, R.color.modern_ink)
        val ink2 = ContextCompat.getColor(ctx, R.color.modern_ink2)
        val hairline = ContextCompat.getColor(ctx, R.color.modern_hairline)
        val accent = ContextCompat.getColor(ctx, R.color.modern_accent)
        val night = (ctx.resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK) ==
            Configuration.UI_MODE_NIGHT_YES
        val rippleTint = if (night) 0x22FFFFFF else 0x12000000

        val rawAssets = (ctx.assets.list("hkrime") ?: emptyArray()).sorted()
        assetMetas = rawAssets.map { describeAsset(it) }
        checkBoxes.clear()

        val content = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(0, dp(ctx, 8), 0, dp(ctx, 32))
        }

        // ── 说明提示 ──
        content.addView(TextView(ctx).apply {
            text = "勾选需要恢复的内置资源，仅覆盖对应目录或文件，不影响个人用户词库（userdb）。"
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 13.5f)
            setTextColor(ink2)
            setLineSpacing(dp(ctx, 3).toFloat(), 1f)
            setPadding(dp(ctx, 20), dp(ctx, 6), dp(ctx, 20), dp(ctx, 8))
        })

        // ── 分组标题 + 全选按钮 ──
        val headerRow = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(ctx, 24), dp(ctx, 10), dp(ctx, 20), dp(ctx, 6))
            addView(TextView(ctx).apply {
                text = "内置资源"
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
                letterSpacing = 0.06f
                setTextColor(ink2)
            }, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
            val toggleAll = TextView(ctx).apply {
                text = "全选"
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 13.5f)
                setTextColor(accent)
                setPadding(dp(ctx, 8), dp(ctx, 4), dp(ctx, 4), dp(ctx, 4))
                setOnClickListener {
                    val allChecked = checkBoxes.isNotEmpty() && checkBoxes.all { it.isChecked }
                    val target = !allChecked
                    checkBoxes.forEach { it.isChecked = target }
                    refreshSelectionUi(accent, night)
                }
            }
            selectAllView = toggleAll
            addView(toggleAll)
        }
        content.addView(headerRow)

        // ── 资源卡片 ──
        val card = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            background = ContextCompat.getDrawable(ctx, R.drawable.pref_card_bg)
            clipToOutline = true
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
            ).apply {
                marginStart = dp(ctx, 14)
                marginEnd = dp(ctx, 14)
            }
        }

        assetMetas.forEachIndexed { idx, meta ->
            if (idx > 0) {
                card.addView(View(ctx).apply {
                    setBackgroundColor(hairline)
                    layoutParams = LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT,
                        1,
                    ).apply {
                        marginStart = dp(ctx, 16)
                    }
                })
            }
            val cb = CheckBox(ctx).apply {
                buttonTintList = ColorStateList.valueOf(accent)
                isClickable = false
                isFocusable = false
            }
            checkBoxes.add(cb)
            val row = LinearLayout(ctx).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                minimumHeight = dp(ctx, 58)
                setPadding(dp(ctx, 16), dp(ctx, 11), dp(ctx, 12), dp(ctx, 11))
                background = RippleDrawable(
                    ColorStateList.valueOf(rippleTint),
                    null,
                    ColorDrawable(Color.WHITE),
                )
                addView(LinearLayout(ctx).apply {
                    orientation = LinearLayout.VERTICAL
                    addView(TextView(ctx).apply {
                        text = meta.title
                        setTextSize(TypedValue.COMPLEX_UNIT_SP, 15.5f)
                        setTextColor(ink)
                    })
                    addView(TextView(ctx).apply {
                        text = meta.subtitle
                        setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f)
                        setTextColor(ink2)
                        setPadding(0, dp(ctx, 2), dp(ctx, 8), 0)
                    })
                }, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
                addView(cb)
                setOnClickListener {
                    if (isRestoring) return@setOnClickListener
                    cb.isChecked = !cb.isChecked
                    refreshSelectionUi(accent, night)
                }
            }
            card.addView(row)
        }
        content.addView(card)

        // ── 底部执行按钮 ──
        val btn = TextView(ctx).apply {
            gravity = Gravity.CENTER
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 15.5f)
            typeface = Typeface.DEFAULT_BOLD
            setPadding(dp(ctx, 16), dp(ctx, 13), dp(ctx, 16), dp(ctx, 13))
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
            ).apply {
                marginStart = dp(ctx, 16)
                marginEnd = dp(ctx, 16)
                topMargin = dp(ctx, 22)
            }
            setOnClickListener { performRestore(accent, night) }
        }
        actionButton = btn
        content.addView(btn)

        refreshSelectionUi(accent, night)

        return ScrollView(ctx).apply {
            overScrollMode = View.OVER_SCROLL_NEVER
            isVerticalScrollBarEnabled = false
            setBackgroundColor(ContextCompat.getColor(ctx, R.color.modern_bg))
            addView(content)
        }
    }

    private fun refreshSelectionUi(accent: Int, night: Boolean) {
        val selected = checkBoxes.count { it.isChecked }
        val allChecked = checkBoxes.isNotEmpty() && selected == checkBoxes.size
        selectAllView?.text = if (allChecked) "取消全选" else "全选"
        actionButton?.apply {
            isEnabled = selected > 0 && !isRestoring
            text = if (selected > 0) "恢复已选资源（$selected）" else "请选择要恢复的资源"
            val bgColor = if (isEnabled) accent else if (night) 0xFF2C2C2E.toInt() else 0xFFD8DCE3.toInt()
            val textColor = if (isEnabled) Color.WHITE else if (night) 0xFF8E8E93.toInt() else 0xFF8A8F99.toInt()
            val shape = GradientDrawable().apply {
                cornerRadius = dp(context, 12).toFloat()
                setColor(bgColor)
            }
            background = if (isEnabled) {
                RippleDrawable(ColorStateList.valueOf(0x33FFFFFF), shape, shape)
            } else {
                shape
            }
            setTextColor(textColor)
        }
    }

    private fun performRestore(accent: Int, night: Boolean) {
        if (isRestoring) return
        val selectedKeys = assetMetas.indices
            .filter { checkBoxes.getOrNull(it)?.isChecked == true }
            .map { assetMetas[it].key }
        if (selectedKeys.isEmpty()) return

        val ctx = context ?: return
        val appCtx = ctx.applicationContext
        isRestoring = true
        refreshSelectionUi(accent, night)
        val progress = createLoadingDialog(ctx, R.string.deploy_progress).also { it.show() }

        viewLifecycleOwner.lifecycleScope.launch {
            val allOk = withContext(Dispatchers.IO) {
                val cfg = Config.get(appCtx)
                var ok = true
                for (key in selectedKeys) {
                    if (!cfg.copyFileOrDir(key, true)) {
                        ok = false
                    }
                }
                if (ok) {
                    runCatching { HkrimeUtils.deploy(appCtx, full = true) }
                }
                ok
            }
            progress.dismiss()
            isRestoring = false
            if (allOk) {
                HkrimeService.getServiceOrNull()?.initKeyboard()
                checkBoxes.forEach { it.isChecked = false }
            }
            refreshSelectionUi(accent, night)
            ToastUtils.showShort(if (allOk) R.string.reset_success else R.string.reset_failure)
        }
    }

    private fun describeAsset(name: String): AssetMeta = when (name) {
        "schemas" -> AssetMeta(name, "输入方案", "schemas/ · 客语、拼音、双拼、形码方案定义")
        "dicts" -> AssetMeta(name, "词库文件", "dicts/ · 内置字词典、英文词库与短语模板")
        "models" -> AssetMeta(name, "语言与手写模型", "models/ · 语法、神经精排与手写模型")
        "conv" -> AssetMeta(name, "繁简转换表", "conv/ · 简繁双向映射表")
        "assoc" -> AssetMeta(name, "表情与颜文字联想", "assoc/ · Emoji 与颜文字词表")
        "scoring_profile.toml" -> AssetMeta(name, "评分与衰减配置", "scoring_profile.toml · 候选排序与衰减参数")
        "build" -> AssetMeta(name, "预编译缓存", "build/ · 词典索引缓存")
        else -> AssetMeta(name, name, "内置资源文件")
    }

    private fun dp(ctx: Context, value: Int): Int =
        TypedValue.applyDimension(
            TypedValue.COMPLEX_UNIT_DIP,
            value.toFloat(),
            ctx.resources.displayMetrics,
        ).toInt()
}
