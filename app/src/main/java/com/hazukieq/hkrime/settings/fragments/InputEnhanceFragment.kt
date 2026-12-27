package com.hazukieq.hkrime.settings.fragments

import android.content.SharedPreferences
import android.os.Bundle
import android.view.Menu
import android.view.View
import androidx.core.view.forEach
import androidx.preference.Preference
import androidx.preference.PreferenceFragmentCompat
import com.hazukieq.hkrime.R
import com.hazukieq.hkrime.core.Hkrime
import com.hazukieq.hkrime.data.AppPrefs
import com.hazukieq.hkrime.ime.core.HkrimeService
import com.hazukieq.hkrime.settings.components.CustomPhraseDialog
import com.hazukieq.hkrime.settings.components.CustomPhraseStore
import com.hazukieq.hkrime.settings.components.OnctCustomRule
import com.hazukieq.hkrime.settings.components.OnctCustomRulesDialog
import com.hazukieq.hkrime.settings.tunePreferenceList

/**
 * 轉換、聯想、自定義短語與模糊音糾錯設置頁（與鍵盤顯示/按鍵反饋解耦）。
 */
class InputEnhanceFragment :
    PreferenceFragmentCompat(),
    SharedPreferences.OnSharedPreferenceChangeListener {

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)
        view.tunePreferenceList()
    }

    override fun onCreatePreferences(savedInstanceState: Bundle?, rootKey: String?) {
        addPreferencesFromResource(R.xml.input_enhance_preference)
        setHasOptionsMenu(true)
    }

    @Deprecated("Deprecated in Java")
    override fun onPrepareOptionsMenu(menu: Menu) {
        menu.forEach { item -> item.isVisible = false }
        super.onPrepareOptionsMenu(menu)
    }

    override fun onSharedPreferenceChanged(sharedPreferences: SharedPreferences?, key: String?) {
        val service = HkrimeService.getServiceOrNull()
        AppPrefs.defaultInstance().sync()
        when (key) {
            AppPrefs.Keyboard.GLOBAL_TRADITIONAL,
            AppPrefs.Keyboard.GLOBAL_EMOJI,
            AppPrefs.Keyboard.GLOBAL_YWZ,
            AppPrefs.Keyboard.GLOBAL_CUSTOM_PHRASE,
            AppPrefs.Keyboard.GLOBAL_ENGLISH_MIX,
            AppPrefs.Keyboard.GLOBAL_AUTO_SPACE,
            AppPrefs.Keyboard.ONCT_FUZZY_M_N,
            AppPrefs.Keyboard.ONCT_FUZZY_P_T,
            AppPrefs.Keyboard.ONCT_FUZZY_N_NG,
            AppPrefs.Keyboard.ONCT_CORRECTIONS,
            AppPrefs.Keyboard.ONCT_CUSTOM_RULES,
            -> {
                Hkrime.syncGlobalSwitches()
                service?.resetCandidate()
                refreshOnctCustomRulesSummary()
            }
        }
    }

    private fun refreshOnctCustomRulesSummary() {
        val pref = findPreference<Preference>(AppPrefs.Keyboard.ONCT_CUSTOM_RULES) ?: return
        val next = OnctCustomRule.summarize(AppPrefs.defaultInstance().keyboard.onctCustomRules)
        if (pref.summary != next) pref.summary = next
    }

    private fun refreshCustomPhraseSummary() {
        val pref = findPreference<Preference>(AppPrefs.Keyboard.CUSTOM_PHRASE_MANAGE) ?: return
        val next = CustomPhraseStore.summarize()
        if (pref.summary != next) pref.summary = next
    }

    override fun onPreferenceTreeClick(preference: Preference): Boolean {
        return when (preference.key) {
            AppPrefs.Keyboard.ONCT_CUSTOM_RULES -> {
                OnctCustomRulesDialog(requireContext()) {
                    refreshOnctCustomRulesSummary()
                }.show()
                true
            }
            AppPrefs.Keyboard.CUSTOM_PHRASE_MANAGE -> {
                CustomPhraseDialog(requireContext()) {
                    refreshCustomPhraseSummary()
                }.show()
                true
            }
            else -> super.onPreferenceTreeClick(preference)
        }
    }

    override fun onResume() {
        super.onResume()
        refreshOnctCustomRulesSummary()
        refreshCustomPhraseSummary()
        preferenceScreen.sharedPreferences?.registerOnSharedPreferenceChangeListener(this)
    }

    override fun onPause() {
        super.onPause()
        preferenceScreen.sharedPreferences?.unregisterOnSharedPreferenceChangeListener(this)
    }
}
