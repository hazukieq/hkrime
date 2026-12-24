package com.hazukieq.hkrime.data

import java.nio.file.Files
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PeripheralConfigStoreTest {

    @Test
    fun roundTripCanonicalConfigAndState() {
        val dir = Files.createTempDirectory("hkrime-cfg-test").toFile()
        try {
            val path = dir.absolutePath
            PeripheralConfigStore.invalidateCache()

            val updated = PeripheralConfigStore.update(path) {
                it.copy(
                    traditional = true,
                    emoji = false,
                    kaomoji = false,
                    fuzzyMn = true,
                    typoCorrections = true,
                    enabledSchemas = listOf("hakka", "cn_pinyin", "wubi"),
                    schemaOverrides = mapOf(
                        "hakka" to PeripheralConfigStore.SchemaOverride(grammar = false),
                        "wubi" to PeripheralConfigStore.SchemaOverride(
                            maxCodeLength = 4,
                            autoSelect = true,
                            completion = false,
                        ),
                    ),
                    colorScheme = "nord_frost",
                    colorMode = "dark",
                    horizontal = false,
                    pageSize = 7,
                    inlinePreedit = true,
                    preeditStyle = "preview",
                    commentMode = "off",
                )
            }
            assertEquals("nord_frost", updated.colorScheme)

            PeripheralConfigStore.invalidateCache()
            val loaded = PeripheralConfigStore.load(path)
            assertTrue(loaded.traditional)
            assertFalse(loaded.emoji)
            assertFalse(loaded.kaomoji)
            assertTrue(loaded.fuzzyMn)
            assertTrue(loaded.typoCorrections)
            assertEquals(listOf("hakka", "cn_pinyin", "wubi"), loaded.enabledSchemas)
            assertEquals(false, loaded.schemaOverrides["hakka"]?.grammar)
            assertEquals(4, loaded.schemaOverrides["wubi"]?.maxCodeLength)
            assertEquals(true, loaded.schemaOverrides["wubi"]?.autoSelect)
            assertEquals(false, loaded.schemaOverrides["wubi"]?.completion)
            assertEquals("nord_frost", loaded.colorScheme)
            assertEquals("dark", loaded.colorMode)
            assertFalse(loaded.horizontal)
            assertEquals(7, loaded.pageSize)
            assertTrue(loaded.inlinePreedit)
            assertEquals("preview", loaded.preeditStyle)
            assertEquals("off", loaded.commentMode)

            PeripheralConfigStore.saveActiveSchema("cn_pinyin", path)
            PeripheralConfigStore.invalidateCache()
            assertEquals("cn_pinyin", PeripheralConfigStore.loadActiveSchema(path))
        } finally {
            dir.deleteRecursively()
        }
    }
}
