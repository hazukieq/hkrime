package com.hazukieq.hkrime.data

import android.view.KeyEvent
import com.hazukieq.hkrime.core.Hkrime
import com.hazukieq.hkrime.core.HkrimeSchemaMeta
import com.hazukieq.hkrime.ime.text.TextInputManager
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Test

/**
 * 冷启动方案与键盘布局解析回归测试：
 * 验证全新安装/未初始化态绝不误落 `letter`（26 键），用户覆盖优先于陈旧持久化值，
 * 且引擎未就绪时 `HkrimeSchemaMeta` 不得向缓存写入 `qwerty` 毒化值。
 */
class ColdStartLayoutResolutionTest {

    @Test
    fun freshInstallResolvesHakkaAndHakka12KeyNeverLetter() {
        val sid = KeyboardLayoutResolver.resolveColdStartSchemaId(
            savedSchemaId = "",
            enabledSchemas = emptyList(),
            hasDefaultHakka = true,
        )
        assertEquals("hakka", sid)

        val schemaType = KeyboardLayoutResolver.inferSchemaType(sid, declaredType = null)
        assertEquals(KeyboardLayoutResolver.TYPE_12KEY, schemaType)

        val layout = KeyboardLayoutResolver.resolveDefaultLayout(
            schemaType = schemaType,
            schemaDefaultLayout = null,
            userSelectedLayout = "",
            themeDefaults = null,
            customKeyboards = null,
            compatibleTypes = listOf("12key", "qwerty"),
        )
        assertEquals("hakka_12key", layout)
    }

    @Test
    fun enabledSchemasAndPersistedSchemaFollowPriorityOrder() {
        assertEquals(
            "rime_ice",
            KeyboardLayoutResolver.resolveColdStartSchemaId(
                savedSchemaId = "",
                enabledSchemas = listOf("rime_ice", "hakka"),
                hasDefaultHakka = true,
            ),
        )
        assertEquals(
            "rime_ice",
            KeyboardLayoutResolver.resolveColdStartSchemaId(
                savedSchemaId = "rime_ice",
                enabledSchemas = listOf("hakka"),
                hasDefaultHakka = true,
            ),
        )
        assertEquals(
            "hakka",
            KeyboardLayoutResolver.resolveColdStartSchemaId(
                savedSchemaId = ".default",
                enabledSchemas = listOf("", ".default"),
                hasDefaultHakka = true,
            ),
        )
    }

    @Test
    fun coldStartLayoutPrefersUserOverrideOverStaleSavedLayout() {
        assertEquals(
            "hakka_12key",
            KeyboardLayoutResolver.resolveColdStartLayoutId(
                userSelectedLayout = "hakka_12key",
                savedLayoutId = "letter",
                fallbackResolved = "letter",
            ),
        )
        assertEquals(
            "pinyin_9key",
            KeyboardLayoutResolver.resolveColdStartLayoutId(
                userSelectedLayout = "",
                savedLayoutId = "pinyin_9key",
                fallbackResolved = "letter",
            ),
        )
        assertEquals(
            "hakka_12key",
            KeyboardLayoutResolver.resolveColdStartLayoutId(
                userSelectedLayout = "",
                savedLayoutId = "",
                fallbackResolved = "hakka_12key",
            ),
        )
    }

    @Test
    fun uninitializedSchemaMetaDoesNotPoisonCacheWithQwerty() {
        assertFalse(Hkrime.isInitialized())
        HkrimeSchemaMeta.clearCache()
        val first = HkrimeSchemaMeta.getSchemaKeyboardType("unreadable_custom_schema")
        assertEquals(KeyboardLayoutResolver.TYPE_QWERTY, first)
        val cacheField = HkrimeSchemaMeta::class.java.getDeclaredField("schemaKeyboardTypeCache")
        cacheField.isAccessible = true
        val cache = cacheField.get(HkrimeSchemaMeta) as Map<*, *>
        assertFalse(
            "schemaKeyboardTypeCache must not cache fallback qwerty before engine init",
            cache.containsKey("unreadable_custom_schema"),
        )
    }

    @Test
    fun peripheralStateTomlRoundTripAndMissingFileReturnsBlank() {
        val dir = java.nio.file.Files.createTempDirectory("hkrime-state-test").toFile()
        try {
            PeripheralConfigStore.invalidateCache()
            assertEquals("", PeripheralConfigStore.loadActiveSchema(dir.absolutePath))
            PeripheralConfigStore.saveActiveSchema("rime_ice", dir.absolutePath)
            assertEquals("rime_ice", PeripheralConfigStore.loadActiveSchema(dir.absolutePath))
            PeripheralConfigStore.invalidateCache()
            assertEquals("rime_ice", PeripheralConfigStore.loadActiveSchema(dir.absolutePath))
        } finally {
            dir.deleteRecursively()
            PeripheralConfigStore.invalidateCache()
        }
    }

    @Test
    fun nonSchemaRootTomlFilesAreNotMovedIntoSchemasDir() {
        assertNull(DataLayoutClassifier.layeredSubdirFor("config.toml", false))
        assertNull(DataLayoutClassifier.layeredSubdirFor("state.toml", false))
        assertNull(DataLayoutClassifier.layeredSubdirFor("scoring_profile.toml", false))
        assertEquals("schemas", DataLayoutClassifier.layeredSubdirFor("hakka.toml", false))
        assertEquals("schemas", DataLayoutClassifier.layeredSubdirFor("rime_ice.toml", false))
    }

    @Test
    fun unshiftedDirectCommitCharCoversDigitsAndMathSymbolsWithoutControlKeys() {
        for (i in 0..9) {
            assertEquals('0' + i, TextInputManager.unshiftedDirectCommitChar(KeyEvent.KEYCODE_0 + i))
            assertEquals('0' + i, TextInputManager.unshiftedDirectCommitChar(KeyEvent.KEYCODE_NUMPAD_0 + i))
        }
        assertEquals('.', TextInputManager.unshiftedDirectCommitChar(KeyEvent.KEYCODE_PERIOD))
        assertEquals('+', TextInputManager.unshiftedDirectCommitChar(KeyEvent.KEYCODE_PLUS))
        assertEquals('-', TextInputManager.unshiftedDirectCommitChar(KeyEvent.KEYCODE_MINUS))
        assertEquals('*', TextInputManager.unshiftedDirectCommitChar(KeyEvent.KEYCODE_STAR))
        assertEquals('/', TextInputManager.unshiftedDirectCommitChar(KeyEvent.KEYCODE_SLASH))
        assertEquals('=', TextInputManager.unshiftedDirectCommitChar(KeyEvent.KEYCODE_EQUALS))
        assertNull(TextInputManager.unshiftedDirectCommitChar(KeyEvent.KEYCODE_DEL))
        assertNull(TextInputManager.unshiftedDirectCommitChar(KeyEvent.KEYCODE_ENTER))
        assertNull(TextInputManager.unshiftedDirectCommitChar(KeyEvent.KEYCODE_SPACE))
        assertNull(TextInputManager.unshiftedDirectCommitChar(KeyEvent.KEYCODE_A))
    }
}
