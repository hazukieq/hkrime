package com.hazukieq.hkrime.settings.fragments

import android.content.Context
import android.os.Bundle
import android.view.Gravity
import android.view.Menu
import android.view.View
import android.view.ViewGroup
import android.widget.LinearLayout
import androidx.appcompat.widget.SwitchCompat
import androidx.core.view.forEach
import androidx.preference.Preference
import androidx.preference.PreferenceCategory
import androidx.preference.PreferenceFragmentCompat
import androidx.preference.PreferenceViewHolder
import com.blankj.utilcode.util.ToastUtils
import com.hazukieq.hkrime.R
import com.hazukieq.hkrime.core.Hkrime
import com.hazukieq.hkrime.data.AppPrefs
import com.hazukieq.hkrime.data.Config
import com.hazukieq.hkrime.ime.core.HkrimeService
import com.hazukieq.hkrime.settings.tunePreferenceList
import com.hazukieq.hkrime.util.SchemaSpecValidator
import timber.log.Timber

/**
 * 二级页「输入方案」：按已启用 / 未启用分组展示全部已安装方案；
 * - 每一行右侧自带独立开关，直接一键启停方案，无需弹窗；
 * - 点击行主体进入三级页 [SchemaDetailFragment] 查看方案设计信息、使用说明或切换布局。
 */
class SchemasFragment : PreferenceFragmentCompat() {
    private var lastFingerprint: String = ""

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)
        view.tunePreferenceList()
    }

    override fun onCreatePreferences(savedInstanceState: Bundle?, rootKey: String?) {
        preferenceScreen = preferenceManager.createPreferenceScreen(requireContext())
        setHasOptionsMenu(true)
        rebuildListIfNeeded(force = true)
    }

    override fun onResume() {
        super.onResume()
        activity?.title = getString(R.string.pref_schemas)
        // 仅在方案启停/切换/布局实际变化时刷新，避免页面跳转返回时闪烁重绘。
        rebuildListIfNeeded(force = false)
    }

    fun refreshAfterDeploy() {
        if (!isAdded) return
        rebuildListIfNeeded(force = true)
    }

    @Deprecated("Deprecated in Java")
    override fun onPrepareOptionsMenu(menu: Menu) {
        menu.forEach { item -> item.isVisible = false }
        super.onPrepareOptionsMenu(menu)
    }

    private fun rebuildListIfNeeded(force: Boolean) {
        val ctx = context ?: return
        val screen = preferenceScreen ?: return

        runCatching { Hkrime.get(ctx, false) }
        val available = runCatching { Hkrime.get_available_schema_list() }.getOrElse {
            Timber.w(it, "SchemasFragment: get_available_schema_list failed")
            emptyList()
        }.sortedBy { it["schema_id"].orEmpty() }

        val selectedIds = runCatching {
            Hkrime.get_selected_schema_list().mapNotNull { it["schema_id"] }.toSet()
        }.getOrDefault(emptySet())
        val activeId = runCatching { Hkrime.getSchemaId().orEmpty() }.getOrDefault("")

        val looks = AppPrefs.defaultInstance().looks
        val fp = buildString {
            append(activeId).append('|')
            append(selectedIds.sorted().joinToString(",")).append('|')
            for (m in available) {
                val id = m["schema_id"].orEmpty()
                append(id).append('=').append(looks.selectedKeyboardLayout(id)).append(';')
            }
        }
        if (!force && fp == lastFingerprint && screen.preferenceCount > 0) {
            return
        }
        lastFingerprint = fp
        screen.removeAll()

        val config = runCatching { Config.get(ctx).also { it.reset() } }.getOrNull()

        if (available.isEmpty()) {
            screen.addPreference(Preference(ctx).apply {
                isIconSpaceReserved = false
                isSelectable = false
                title = getString(R.string.no_schemas)
            })
            return
        }

        val enabledList = available.filter { it["schema_id"] in selectedIds }
            .sortedByDescending { it["schema_id"] == activeId }
        val disabledList = available.filter { it["schema_id"] !in selectedIds }

        if (enabledList.isNotEmpty()) {
            val cat = PreferenceCategory(ctx).apply {
                isIconSpaceReserved = false
                title = "已启用方案"
            }
            screen.addPreference(cat)
            for (m in enabledList) {
                cat.addPreference(buildSchemaItem(ctx, config, m, enabled = true, isActive = m["schema_id"] == activeId))
            }
        }

        if (disabledList.isNotEmpty()) {
            val cat = PreferenceCategory(ctx).apply {
                isIconSpaceReserved = false
                title = "未启用方案"
            }
            screen.addPreference(cat)
            for (m in disabledList) {
                cat.addPreference(buildSchemaItem(ctx, config, m, enabled = false, isActive = false))
            }
        }
    }

    private fun toggleSchemaEnabled(ctx: Context, schemaId: String, wantEnable: Boolean): Boolean {
        val currentIds = runCatching {
            Hkrime.get_selected_schema_list().mapNotNull { it["schema_id"] }.toMutableList()
        }.getOrDefault(mutableListOf())

        if (wantEnable) {
            val userDir = runCatching { java.io.File(AppPrefs.defaultInstance().conf.userDataDir) }.getOrNull()
            val sharedDir = runCatching { java.io.File(AppPrefs.defaultInstance().conf.sharedDataDir) }.getOrNull()
            val check = SchemaSpecValidator.validateSchemaFiles(userDir, sharedDir, schemaId)
            if (!check.valid) {
                ToastUtils.showLong(check.formatMessage())
                return false
            }
            if (schemaId !in currentIds) {
                currentIds.add(schemaId)
            }
        } else {
            if (currentIds.size <= 1 && schemaId in currentIds) {
                ToastUtils.showShort("至少保留一个已启用方案")
                return false
            }
            currentIds.remove(schemaId)
        }

        val ok = runCatching { Hkrime.select_schemas(currentIds.toTypedArray()) }.getOrDefault(false)
        if (!ok) {
            ToastUtils.showShort("更新方案列表失败")
            return false
        }

        val activeId = runCatching { Hkrime.getSchemaId().orEmpty() }.getOrDefault("")
        if (!wantEnable && activeId == schemaId && currentIds.isNotEmpty()) {
            runCatching { Hkrime.selectSchemaAsync(currentIds.first()) }
        }
        runCatching { HkrimeService.getServiceOrNull()?.initKeyboard() }
            .onFailure { Timber.e(it, "SchemasFragment: initKeyboard after toggle failed") }

        rebuildListIfNeeded(force = true)
        return true
    }

    private fun buildSchemaItem(
        ctx: Context,
        config: Config?,
        schemaMap: Map<String?, String?>,
        enabled: Boolean,
        isActive: Boolean,
    ): Preference {
        val schemaId = schemaMap["schema_id"].orEmpty()
        val schemaName = schemaMap["name"].orEmpty().ifEmpty { schemaId }
        val kbType = runCatching { Hkrime.getSchemaKeyboardType(schemaId) }.getOrDefault("qwerty")
        val kbTypeLabel = formatKeyboardType(kbType)
        val layoutSummary = runCatching {
            val overrideId = AppPrefs.defaultInstance().looks.selectedKeyboardLayout(schemaId)
            if (overrideId.isEmpty()) {
                "布局：跟随主题"
            } else {
                val name = config?.getAvailableLayoutsForSchema(schemaId)
                    ?.firstOrNull { it.id == overrideId }?.name ?: overrideId
                "布局：$name"
            }
        }.getOrDefault("")

        val parts = ArrayList<String>(3)
        if (isActive) parts.add("当前使用")
        parts.add(kbTypeLabel)
        if (layoutSummary.isNotEmpty()) parts.add(layoutSummary)

        return SchemaSwitchPreference(
            context = ctx,
            checked = enabled,
            onToggle = { wantEnable -> toggleSchemaEnabled(ctx, schemaId, wantEnable) },
        ).apply {
            key = "schema_item__$schemaId"
            isIconSpaceReserved = false
            title = schemaName
            summary = parts.joinToString(" · ")
            fragment = SchemaDetailFragment::class.java.name
            extras.putString(SchemaDetailFragment.ARG_SCHEMA_ID, schemaId)
            extras.putString(SchemaDetailFragment.ARG_SCHEMA_NAME, schemaName)
            extras.putBoolean(SchemaDetailFragment.ARG_ENABLED, enabled)
        }
    }

    /**
     * Master-Switch 风格方案条目：点击行主体进入三级详情页，右侧独立开关一键启停方案。
     */
    private class SchemaSwitchPreference(
        context: Context,
        private var checked: Boolean,
        private val onToggle: (Boolean) -> Boolean,
    ) : Preference(context) {
        override fun onBindViewHolder(holder: PreferenceViewHolder) {
            super.onBindViewHolder(holder)
            val widgetFrame = holder.findViewById(android.R.id.widget_frame) as? ViewGroup ?: return
            widgetFrame.visibility = View.VISIBLE
            val existing = widgetFrame.findViewWithTag<SwitchCompat>("schema_inline_switch")
            val sw = existing ?: run {
                widgetFrame.removeAllViews()
                val dp = context.resources.displayMetrics.density
                val wrap = LinearLayout(context).apply {
                    orientation = LinearLayout.HORIZONTAL
                    gravity = Gravity.CENTER_VERTICAL
                    layoutParams = ViewGroup.LayoutParams(
                        ViewGroup.LayoutParams.WRAP_CONTENT,
                        ViewGroup.LayoutParams.WRAP_CONTENT,
                    )
                }
                val divider = View(context).apply {
                    setBackgroundColor(0x22808080)
                    layoutParams = LinearLayout.LayoutParams(
                        (1f * dp).toInt().coerceAtLeast(1),
                        (24f * dp).toInt(),
                    ).apply {
                        marginEnd = (12f * dp).toInt()
                    }
                }
                val toggle = SwitchCompat(context).apply {
                    tag = "schema_inline_switch"
                    isFocusable = false
                    isClickable = true
                }
                wrap.addView(divider)
                wrap.addView(toggle)
                widgetFrame.addView(wrap)
                toggle
            }
            sw.setOnCheckedChangeListener(null)
            sw.isChecked = checked
            sw.setOnCheckedChangeListener { buttonView, isChecked ->
                if (isChecked == checked) return@setOnCheckedChangeListener
                val accepted = onToggle(isChecked)
                if (accepted) {
                    checked = isChecked
                } else {
                    buttonView.setOnCheckedChangeListener(null)
                    buttonView.isChecked = checked
                }
            }
        }
    }

    companion object {
        internal fun formatKeyboardType(type: String): String = when (type.lowercase()) {
            "12key" -> "12 键音码"
            "9key" -> "9 键音码"
            "qwerty" -> "26 键全键盘"
            "wubi" -> "五笔键盘"
            "stroke" -> "笔画键盘"
            "bopomofo" -> "注音键盘"
            "physic", "physical" -> "外设物理键盘"
            else -> type
        }
    }
}
