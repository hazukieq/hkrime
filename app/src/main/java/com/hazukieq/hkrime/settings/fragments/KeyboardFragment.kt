package com.hazukieq.hkrime.settings.fragments

import android.content.Intent
import android.content.SharedPreferences
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.view.Menu
import android.view.View
import androidx.core.view.forEach
import androidx.preference.PreferenceFragmentCompat
import com.hazukieq.hkrime.R
import com.hazukieq.hkrime.data.AppPrefs
import com.hazukieq.hkrime.ime.core.HkrimeService
import com.hazukieq.hkrime.ime.dialog.ModernListDialog
import com.hazukieq.hkrime.settings.tunePreferenceList

class KeyboardFragment :
    PreferenceFragmentCompat(),
    SharedPreferences.OnSharedPreferenceChangeListener {
    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)
        view.tunePreferenceList()
    }

    override fun onCreatePreferences(savedInstanceState: Bundle?, rootKey: String?) {
        addPreferencesFromResource(R.xml.keyboard_preference)
        setHasOptionsMenu(true)
    }

    @Deprecated("Deprecated in Java")
    override fun onPrepareOptionsMenu(menu: Menu) {
        menu.forEach { item -> item.isVisible = false }
        super.onPrepareOptionsMenu(menu)
    }

    override fun onSharedPreferenceChanged(sharedPreferences: SharedPreferences?, key: String?) {
        val service = HkrimeService.getServiceOrNull()
        val prefs = AppPrefs.defaultInstance()
        prefs.sync()
        when (key) {
            "keyboard__key_long_press_timeout",
            AppPrefs.Keyboard.SPACE_SCHEMA_LABEL,
            AppPrefs.Keyboard.IPA_KEYCAP_LABELS,
            -> {
                service?.resetKeyboard()
            }
            "keyboard__show_window" -> {
                val enabled = AppPrefs.defaultInstance().keyboard.popupWindowEnabled
                if (enabled) askOverlayPermissionIfNeeded()
                service?.resetCandidate()
            }
            "keyboard__inline_preedit" -> {
                service?.loadConfig()
            }
            AppPrefs.Keyboard.LEFT_RAIL_SYLLABLE_SORT -> {
                service?.invalidateSyllableSort()
            }
            AppPrefs.Looks.SHOW_CANDIDATE_COMMENT,
            AppPrefs.Looks.REWRITE_BADGE_ENABLED,
            AppPrefs.Looks.REWRITE_BADGE_STYLE,
            -> {
                service?.refreshCandidateAppearance()
            }
        }
    }

    /** 用戶開啟「顯示懸浮窗」但缺少懸浮窗權限時，就地說明並引導到系統設置頁（統一 Apple 卡片彈窗）。 */
    private fun askOverlayPermissionIfNeeded() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.M) return
        val ctx = context ?: return
        if (Settings.canDrawOverlays(ctx)) return
        var accepted = false
        val dialog = ModernListDialog.confirm(
            ctx,
            getString(R.string.keyboard__show_window_title),
            getString(R.string.alert_window_access_required),
        ) {
            accepted = true
            runCatching {
                startActivity(
                    Intent(
                        Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                        Uri.parse("package:${ctx.packageName}"),
                    ),
                )
            }
        }
        dialog.setOnDismissListener {
            if (!accepted && !Settings.canDrawOverlays(ctx)) {
                preferenceManager.sharedPreferences
                    ?.edit()
                    ?.putBoolean(AppPrefs.Keyboard.FLOATING_WINDOW_ENABLED, false)
                    ?.apply()
                findPreference<androidx.preference.SwitchPreferenceCompat>(
                    AppPrefs.Keyboard.FLOATING_WINDOW_ENABLED,
                )?.isChecked = false
            }
        }
        dialog.show()
    }

    override fun onResume() {
        super.onResume()
        preferenceScreen.sharedPreferences?.registerOnSharedPreferenceChangeListener(this)
    }

    override fun onPause() {
        super.onPause()
        preferenceScreen.sharedPreferences?.unregisterOnSharedPreferenceChangeListener(this)
    }
}
