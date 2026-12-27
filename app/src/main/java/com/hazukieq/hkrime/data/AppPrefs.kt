package com.hazukieq.hkrime.data

import android.content.Context
import android.content.SharedPreferences
import android.os.Build
import androidx.core.os.UserManagerCompat
import androidx.preference.PreferenceManager
import com.hazukieq.hkrime.R
import com.hazukieq.hkrime.ime.enums.InlineModeType
import java.lang.ref.WeakReference

/**
 * Helper class for an organized access to the shared preferences.
 */
class AppPrefs(
    context: Context
) {
    var shared: SharedPreferences = if (!UserManagerCompat.isUserUnlocked(context) && Build.VERSION.SDK_INT >= Build.VERSION_CODES.N)
        context.createDeviceProtectedStorageContext().getSharedPreferences("shared_psfs", Context.MODE_PRIVATE)
    else
        PreferenceManager.getDefaultSharedPreferences(context)

    private val applicationContext: WeakReference<Context> = WeakReference(context.applicationContext)

    private val cacheBoolean: HashMap<String, Boolean> = hashMapOf()
    private val cacheInt: HashMap<String, Int> = hashMapOf()
    private val cacheString: HashMap<String, String> = hashMapOf()

    val general = General(this)
    val keyboard = Keyboard(this)
    val looks = Looks(this)
    val conf = Configuration(this)
    val other = Other(this)

    /**
     * Checks the cache if an entry for [key] exists, else calls [getPrefInternal] to retrieve the
     * value. The type is automatically derived from the given [default] value.
     * @return The value for [key] or [default].
     */
    private inline fun <reified T> getPref(key: String, default: T): T {
        return when {
            false is T -> {
                (cacheBoolean[key] ?: getPrefInternal(key, default)) as T
            }
            0 is T -> {
                (cacheInt[key] ?: getPrefInternal(key, default)) as T
            }
            "" is T -> {
                (cacheString[key] ?: getPrefInternal(key, default)) as T
            }
            else -> null as T
        }
    }

    /**
     * Fetches the value for [key] from the shared preferences, puts the value into the
     * corresponding cache and returns it.
     * @return The value for [key] or [default].
     */
    private inline fun <reified T> getPrefInternal(key: String, default: T): T {
        return when {
            false is T -> {
                val value = shared.getBoolean(key, default as Boolean)
                cacheBoolean[key] = value
                value as T
            }
            0 is T -> {
                val value = shared.getInt(key, default as Int)
                cacheInt[key] = value
                value as T
            }
            "" is T -> {
                val value = shared.getString(key, default as String) ?: (default as String)
                cacheString[key] = value
                value as T
            }
            else -> null as T
        }
    }

    /**
     * Sets the [value] for [key] in the shared preferences, puts the value into the corresponding
     * cache and returns it.
     */
    private inline fun <reified T> setPref(key: String, value: T) {
        when {
            false is T -> {
                shared.edit().putBoolean(key, value as Boolean).apply()
                cacheBoolean[key] = value as Boolean
            }
            0 is T -> {
                shared.edit().putInt(key, value as Int).apply()
                cacheInt[key] = value as Int
            }
            "" is T -> {
                shared.edit().putString(key, value as String).apply()
                cacheString[key] = value as String
            }
        }
    }

    companion object {
        private var defaultInstance: AppPrefs? = null

        @Synchronized
        fun initDefault(context: Context): AppPrefs {
            val instance = AppPrefs(context.applicationContext)
            defaultInstance = instance
            return instance
        }

        @JvmStatic
        fun defaultInstance(): AppPrefs {
            return defaultInstance
                ?: throw UninitializedPropertyAccessException(
                    """
                    Default preferences not initialized! Make sure to call initDefault()
                    before accessing the default preferences.
                    """.trimIndent()
                )
        }
    }

    /**
     * Tells the [PreferenceManager] to set the defined preferences to their default values, if
     * they have not been initialized yet.
     */
    fun initDefaultPreferences() {
        try {
            applicationContext.get()?.let { context ->
                PreferenceManager.setDefaultValues(context, R.xml.input_enhance_preference, true)
                PreferenceManager.setDefaultValues(context, R.xml.keyboard_preference, true)
                PreferenceManager.setDefaultValues(context, R.xml.looks_preference, true)
                PreferenceManager.setDefaultValues(context, R.xml.conf_preference, true)
            }
        } catch (e: Exception) {
            e.fillInStackTrace()
        }
    }

    /**
     * Syncs the system preference values and clears the cache.
     */
    fun sync() {
        cacheBoolean.clear()
        cacheInt.clear()
        cacheString.clear()
        PeripheralConfigStore.invalidateCache()
    }

    class General(private val prefs: AppPrefs) {
        companion object {
            const val LAST_VERSION_NAME = "general__last_version_name"
            const val LAST_ACTIVE_SCHEMA_ID = "general__last_active_schema_id"
            const val LAST_ACTIVE_KEYBOARD_TYPE = "general__last_active_keyboard_type"
            const val LAST_ACTIVE_LAYOUT_ID = "general__last_active_layout_id"
            const val LAST_ACTIVE_HW_SUPPORTED = "general__last_active_hw_supported"
        }
        var lastVersionName: String
            get() = prefs.getPref(LAST_VERSION_NAME, "")
            set(v) = prefs.setPref(LAST_VERSION_NAME, v)
        var lastActiveSchemaId: String
            get() = PeripheralConfigStore.loadActiveSchema().ifBlank {
                prefs.getPref(LAST_ACTIVE_SCHEMA_ID, "")
            }
            set(v) {
                val clean = v.trim()
                if (clean.isNotEmpty()) {
                    PeripheralConfigStore.saveActiveSchema(clean)
                    prefs.setPref(LAST_ACTIVE_SCHEMA_ID, clean)
                }
            }
        var lastActiveKeyboardType: String
            get() = prefs.getPref(LAST_ACTIVE_KEYBOARD_TYPE, "")
            set(v) = prefs.setPref(LAST_ACTIVE_KEYBOARD_TYPE, v)
        var lastActiveLayoutId: String
            get() = prefs.getPref(LAST_ACTIVE_LAYOUT_ID, "")
            set(v) = prefs.setPref(LAST_ACTIVE_LAYOUT_ID, v)
        var lastActiveHardwareSupported: Boolean
            get() = prefs.getPref(LAST_ACTIVE_HW_SUPPORTED, true)
            set(v) = prefs.setPref(LAST_ACTIVE_HW_SUPPORTED, v)
    }

    /**
     *  Wrapper class of keyboard preferences.
     */
    class Keyboard(private val prefs: AppPrefs) {
        companion object {
            const val INLINE_PREEDIT_MODE = "keyboard__inline_preedit"
            const val FLOATING_WINDOW_ENABLED = "keyboard__show_window"
            const val SPACE_SCHEMA_LABEL = "keyboard__space_schema_label"
            const val IPA_KEYCAP_LABELS = "keyboard__ipa_keycap_labels"
            const val LEFT_RAIL_SYLLABLE_SORT = "keyboard__left_rail_syllable_sort"
            const val NEURAL_RERANKER_ENABLED = "keyboard__neural_reranker"
            const val RECORD_SENTENCES_ENABLED = "keyboard__record_sentences"
            const val GLOBAL_TRADITIONAL = "keyboard__global_traditional"
            const val GLOBAL_EMOJI = "keyboard__global_emoji"
            const val GLOBAL_YWZ = "keyboard__global_ywz"
            const val GLOBAL_CUSTOM_PHRASE = "keyboard__global_custom_phrase"
            const val GLOBAL_ENGLISH_MIX = "keyboard__global_english_mix"
            const val GLOBAL_AUTO_SPACE = "keyboard__global_auto_space"
            const val MANUAL_PRIVATE_MODE = "keyboard__manual_private_mode"
            const val CUSTOM_PHRASE_MANAGE = "keyboard__custom_phrase_manage"
            const val ONCT_FUZZY_M_N = "keyboard__onct_fuzzy_m_n"
            const val ONCT_FUZZY_P_T = "keyboard__onct_fuzzy_p_t"
            const val ONCT_FUZZY_N_NG = "keyboard__onct_fuzzy_n_ng"
            const val ONCT_CORRECTIONS = "keyboard__onct_corrections"
            const val ONCT_CUSTOM_RULES = "keyboard__onct_custom_rules"
            const val HW_KEYBOARD_MODE = "keyboard__hw_keyboard_mode"
            const val HW_CANDIDATE_ORIENTATION = "keyboard__hw_candidate_orientation"
            const val HW_CANDIDATE_COUNT = "keyboard__hw_candidate_count"
            const val HW_CANDIDATE_COMMENT_MODE = "keyboard__hw_candidate_comment_mode"
            const val HW_INLINE_PREEDIT = "keyboard__hw_inline_preedit"


            const val SOUND_ENABLED = "keyboard__key_sound"
            const val SOUND_VOLUME = "keyboard__key_sound_volume"

            const val VIBRATION_ENABLED = "keyboard__key_vibration"

            const val LONG_PRESS_TIMEOUT = "keyboard__key_long_press_timeout"
        }
        var inlinePreedit: InlineModeType
            get() = InlineModeType.fromString(prefs.getPref(INLINE_PREEDIT_MODE, "none"))
            set(v) = prefs.setPref(INLINE_PREEDIT_MODE, v)
        var spaceSchemaLabelEnabled: Boolean
            get() = prefs.getPref(SPACE_SCHEMA_LABEL, true)
            set(v) = prefs.setPref(SPACE_SCHEMA_LABEL, v)
        var ipaKeycapLabelsEnabled: Boolean
            get() = prefs.getPref(IPA_KEYCAP_LABELS, false)
            set(v) = prefs.setPref(IPA_KEYCAP_LABELS, v)
        var leftRailSyllableSort: String
            get() = prefs.getPref(LEFT_RAIL_SYLLABLE_SORT, "weight")
            set(v) = prefs.setPref(LEFT_RAIL_SYLLABLE_SORT, v)
        var neuralRerankerEnabled: Boolean
            get() = PeripheralConfigStore.load().neuralLm
            set(v) {
                PeripheralConfigStore.update { it.copy(neuralLm = v) }
            }

        fun isSchemaGrammarEnabled(schemaId: String?): Boolean {
            val cfg = PeripheralConfigStore.load()
            if (schemaId.isNullOrBlank()) return cfg.grammar
            return cfg.schemaOverrides[schemaId]?.grammar ?: cfg.grammar
        }

        fun setSchemaGrammarEnabled(schemaId: String, enabled: Boolean) {
            if (schemaId.isBlank()) return
            PeripheralConfigStore.update { cfg ->
                val nextMap = LinkedHashMap(cfg.schemaOverrides)
                val cur = nextMap[schemaId] ?: PeripheralConfigStore.SchemaOverride()
                nextMap[schemaId] = cur.copy(grammar = enabled)
                cfg.copy(schemaOverrides = nextMap)
            }
        }

        fun isSchemaNeuralMandarinEnabled(schemaId: String?): Boolean =
            if (schemaId.isNullOrBlank()) false else prefs.getPref("schema__neural_mandarin__$schemaId", false)

        fun setSchemaNeuralMandarinEnabled(schemaId: String, enabled: Boolean) {
            if (schemaId.isNotBlank()) prefs.setPref("schema__neural_mandarin__$schemaId", enabled)
        }
        val recordSentencesEnabled: Boolean
            get() = prefs.getPref(RECORD_SENTENCES_ENABLED, true)
        var globalTraditionalOutput: Boolean
            get() = PeripheralConfigStore.load().traditional
            set(v) {
                PeripheralConfigStore.update { it.copy(traditional = v) }
            }
        var globalEmojiEnabled: Boolean
            get() = PeripheralConfigStore.load().emoji
            set(v) {
                PeripheralConfigStore.update { it.copy(emoji = v) }
            }
        var globalYwzEnabled: Boolean
            get() = PeripheralConfigStore.load().kaomoji
            set(v) {
                PeripheralConfigStore.update { it.copy(kaomoji = v) }
            }
        var globalCustomPhraseEnabled: Boolean
            get() = PeripheralConfigStore.load().customPhrase
            set(v) {
                PeripheralConfigStore.update { it.copy(customPhrase = v) }
            }
        var globalEnglishMixEnabled: Boolean
            get() = PeripheralConfigStore.load().englishMix
            set(v) {
                PeripheralConfigStore.update { it.copy(englishMix = v) }
            }
        var globalAutoSpaceEnabled: Boolean
            get() = PeripheralConfigStore.load().autoSpace
            set(v) {
                PeripheralConfigStore.update { it.copy(autoSpace = v) }
            }
        var manualPrivateMode: Boolean
            get() = prefs.getPref(MANUAL_PRIVATE_MODE, false)
            set(v) = prefs.setPref(MANUAL_PRIVATE_MODE, v)
        var onctFuzzyMN: Boolean
            get() = PeripheralConfigStore.load().fuzzyMn
            set(v) {
                PeripheralConfigStore.update { it.copy(fuzzyMn = v) }
            }
        var onctFuzzyPT: Boolean
            get() = PeripheralConfigStore.load().fuzzyPt
            set(v) {
                PeripheralConfigStore.update { it.copy(fuzzyPt = v) }
            }
        var onctFuzzyNNg: Boolean
            get() = PeripheralConfigStore.load().fuzzyNng
            set(v) {
                PeripheralConfigStore.update { it.copy(fuzzyNng = v) }
            }
        var onctCorrections: Boolean
            get() = PeripheralConfigStore.load().typoCorrections
            set(v) {
                PeripheralConfigStore.update { it.copy(typoCorrections = v) }
            }
        var onctCustomRules: String
            get() = prefs.getPref(ONCT_CUSTOM_RULES, "")
            set(v) = prefs.setPref(ONCT_CUSTOM_RULES, v)
        var hwKeyboardMode: Boolean
            get() = prefs.getPref(HW_KEYBOARD_MODE, true)
            set(v) = prefs.setPref(HW_KEYBOARD_MODE, v)
        var hwCandidateOrientation: String
            get() = if (PeripheralConfigStore.load().horizontal) "horizontal" else "vertical"
            set(v) {
                PeripheralConfigStore.update { it.copy(horizontal = (v != "vertical")) }
            }
        var hwCandidateCount: Int
            get() = PeripheralConfigStore.load().pageSize.coerceIn(3, 9)
            set(v) {
                PeripheralConfigStore.update { it.copy(pageSize = v.coerceIn(3, 9)) }
            }
        var hwCandidateCommentMode: String
            get() = PeripheralConfigStore.load().commentMode
            set(v) {
                val mode = if (v in setOf("auto", "off", "show")) v else "auto"
                PeripheralConfigStore.update { it.copy(commentMode = mode) }
            }
        var hwInlinePreedit: InlineModeType
            get() {
                val cfg = PeripheralConfigStore.load()
                if (!cfg.inlinePreedit) return InlineModeType.INLINE_NONE
                return InlineModeType.fromString(cfg.preeditStyle)
            }
            set(v) {
                hwInlinePreeditRaw = when (v) {
                    InlineModeType.INLINE_NONE -> "none"
                    InlineModeType.INLINE_COMPOSITION -> "composition"
                    else -> "preview"
                }
            }
        var hwInlinePreeditRaw: String
            get() {
                val cfg = PeripheralConfigStore.load()
                return if (!cfg.inlinePreedit) "none" else cfg.preeditStyle
            }
            set(v) {
                PeripheralConfigStore.update { cfg ->
                    when (v) {
                        "none" -> cfg.copy(inlinePreedit = false)
                        "composition" -> cfg.copy(inlinePreedit = true, preeditStyle = "composition")
                        else -> cfg.copy(inlinePreedit = true, preeditStyle = "preview")
                    }
                }
            }
        var popupWindowEnabled: Boolean = false
            get() = prefs.getPref(FLOATING_WINDOW_ENABLED, true)
            private set

        var soundEnabled: Boolean = false
            get() = prefs.getPref(SOUND_ENABLED, false)
            private set
        var soundVolume: Int = -1
            get() = prefs.getPref(SOUND_VOLUME, -1)
            private set
        var vibrationEnabled: Boolean = false
            get() = prefs.getPref(VIBRATION_ENABLED, false)
            private set
        var longPressTimeout: Int = 300
            get() = prefs.getPref(LONG_PRESS_TIMEOUT, 300)
            private set
    }

    /**
     *  Wrapper class of keyboard appearance preferences.
     */
    class Looks(private val prefs: AppPrefs) {
        companion object {
            const val SELECTED_THEME = "looks__selected_theme"
            const val SELECTED_COLOR = "looks__selected_color_scheme"
            const val SELECTED_KEYBOARD_LAYOUT_PREFIX = "looks__keyboard_layout__"
            const val SYMBOL_TAB_ORDER = "looks__symbol_tab_order"
            const val SYMBOL_TAB_HIDDEN = "looks__symbol_tab_hidden"
            const val AUTO_DARK = "looks__auto_dark"
            const val SHOW_CANDIDATE_COMMENT = "looks__show_candidate_comment"
            const val REWRITE_BADGE_ENABLED = "looks__rewrite_badge_enabled"
            const val REWRITE_BADGE_STYLE = "looks__rewrite_badge_style"
        }
        var selectedTheme: String
            get() = prefs.getPref(SELECTED_THEME, "hakka.trime")
            set(v) = prefs.setPref(SELECTED_THEME, v)
        var selectedColor: String
            get() = PeripheralConfigStore.load().colorScheme
            set(v) {
                val clean = v.trim().ifEmpty { "default" }
                PeripheralConfigStore.update { it.copy(colorScheme = clean) }
                prefs.setPref(SELECTED_COLOR, clean)
            }
        fun selectedKeyboardLayout(schemaId: String?): String {
            if (schemaId.isNullOrBlank()) return ""
            return prefs.getPref(SELECTED_KEYBOARD_LAYOUT_PREFIX + schemaId, "")
        }
        fun setSelectedKeyboardLayout(schemaId: String?, layoutId: String?) {
            if (schemaId.isNullOrBlank()) return
            prefs.setPref(SELECTED_KEYBOARD_LAYOUT_PREFIX + schemaId, layoutId?.trim().orEmpty())
        }
        var symbolTabOrder: List<String>
            get() = prefs.getPref(SYMBOL_TAB_ORDER, "")
                .split(',')
                .map { it.trim() }
                .filter { it.isNotEmpty() }
            set(v) = prefs.setPref(SYMBOL_TAB_ORDER, v.joinToString(","))
        var symbolTabHidden: Set<String>
            get() = prefs.getPref(SYMBOL_TAB_HIDDEN, "")
                .split(',')
                .map { it.trim() }
                .filter { it.isNotEmpty() }
                .toSet()
            set(v) = prefs.setPref(SYMBOL_TAB_HIDDEN, v.joinToString(","))
        var autoDark: Boolean = false
            get() = prefs.getPref(AUTO_DARK, false)
            private set
        var showCandidateComment: Boolean
            get() = prefs.getPref(SHOW_CANDIDATE_COMMENT, true)
            set(v) = prefs.setPref(SHOW_CANDIDATE_COMMENT, v)
        var rewriteBadgeEnabled: Boolean
            get() = prefs.getPref(REWRITE_BADGE_ENABLED, true)
            set(v) = prefs.setPref(REWRITE_BADGE_ENABLED, v)
        var rewriteBadgeStyle: String
            get() = prefs.getPref(REWRITE_BADGE_STYLE, "dot")
            set(v) = prefs.setPref(REWRITE_BADGE_STYLE, v)
    }

    /**
     *  Wrapper class of configuration settings.
     */
    class Configuration(private val prefs: AppPrefs) {
        companion object {
            const val SHARED_DATA_DIR = "conf__shared_data_dir"
            const val USER_DATA_DIR = "conf__user_data_dir"
            const val SYNC_DIR = "conf__sync_dir"

            /**
             * 默認數據目錄名。
             */
            const val DEFAULT_DIR_NAME = "hkrime"
        }

        /**
         * 將以 /rime 結尾的配置路徑轉成同父目錄下的 /hkrime，並寫回偏好。
         */
        private fun migrateLegacyDefaultDir(raw: String): String {
            if (!raw.endsWith("/rime")) return raw
            return raw.substringBeforeLast("/rime") + "/" + DEFAULT_DIR_NAME
        }

        private fun dirPref(key: String, default_: String): String {
            val raw = prefs.getPref(key, default_)
            val migrated = migrateLegacyDefaultDir(raw)
            if (migrated != raw) prefs.setPref(key, migrated)
            return migrated
        }

        /**
         * shared 與 user 默認都在 /sdcard/hkrime，供部署及用戶直接維護配置。
         */
        var sharedDataDir: String
            get() = dirPref(SHARED_DATA_DIR, "/sdcard/$DEFAULT_DIR_NAME")
            set(v) = prefs.setPref(SHARED_DATA_DIR, v)
        var syncDir: String
            get() = PeripheralConfigStore.load().syncDir.takeIf { it.isNotBlank() }
                ?: prefs.getPref(SYNC_DIR, "/sdcard/$DEFAULT_DIR_NAME/sync")
            set(v) {
                val clean = v.trim()
                prefs.setPref(SYNC_DIR, clean)
                PeripheralConfigStore.update { it.copy(syncDir = clean) }
            }
        /**
         * 用戶目錄可配置，默認與 shared 相同。
         */
        var userDataDir: String
            get() = dirPref(USER_DATA_DIR, "/sdcard/$DEFAULT_DIR_NAME")
            set(v) = prefs.setPref(USER_DATA_DIR, v)
    }

    /**
     *  Wrapper class of configuration settings.
     */
    class Other(private val prefs: AppPrefs) {
        companion object {
            const val UI_MODE = "other__ui_mode"
            const val DESTROY_ON_QUIT = "other__destroy_on_quit"
            const val OPENCC_ENABLED = "other__opencc_enabled"
        }
        var uiMode: String
            get() = PeripheralConfigStore.load().colorMode
            set(v) {
                val mode = if (v in setOf("auto", "light", "dark")) v else "auto"
                PeripheralConfigStore.update { it.copy(colorMode = mode) }
                prefs.setPref(UI_MODE, mode)
            }
        var destroyOnQuit: Boolean = false
            get() = prefs.getPref(DESTROY_ON_QUIT, false)
            private set
        var openccEnabled: Boolean
            get() = prefs.getPref(OPENCC_ENABLED, false)
            set(v) = prefs.setPref(OPENCC_ENABLED, v)
    }
}
