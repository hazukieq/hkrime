package com.hazukieq.hkrime.core.panel

import com.hazukieq.hkrime.core.multikey.MultiKeyProfile
import com.hazukieq.hkrime.core.multikey.MultiKeyTokenBindings
import com.hazukieq.hkrime.core.multikey.PhonologySpec
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * 管線邊界守護測試：
 * 確保非客語 12 鍵的通用層（`core/panel` 與 `core/multikey`）不會回流耦合 `core/twelvekey`。
 */
class PipelineBoundaryTest {

    private fun mainJavaDir(relative: String): File {
        val candidates = listOf(
            File("src/main/java/com/hazukieq/hkrime/$relative"),
            File("app/src/main/java/com/hazukieq/hkrime/$relative"),
        )
        return candidates.firstOrNull { it.isDirectory }
            ?: error("Source directory not found for $relative (cwd=${File(".").absolutePath})")
    }

    @Test
    fun corePanelMustNotDependOnTwelveKey() {
        val allowed = setOf("PanelNavigation.kt") // 僅 PanelMode.HAKKA_12KEY 顯式調用折疊
        val violations = ArrayList<String>()
        mainJavaDir("core/panel").listFiles { f -> f.extension == "kt" }?.forEach { file ->
            if (file.name in allowed) return@forEach
            val text = file.readText()
            if ("core.twelvekey" in text) {
                violations.add(file.name)
            }
        }
        assertTrue(
            "core/panel 不得反向依賴 core.twelvekey：$violations",
            violations.isEmpty(),
        )
    }

    @Test
    fun coreMultiKeyMustNotDependOnTwelveKey() {
        val allowed = setOf("MultiKeyProfile.kt") // 僅包含 Hakka12Key 單一橋接對象
        val violations = ArrayList<String>()
        mainJavaDir("core/multikey").listFiles { f -> f.extension == "kt" }?.forEach { file ->
            if (file.name in allowed) return@forEach
            val text = file.readText()
            if ("core.twelvekey" in text) {
                violations.add(file.name)
            }
        }
        assertTrue(
            "core/multikey（非客語 12 鍵控制器/構建器）不得依賴 core.twelvekey：$violations",
            violations.isEmpty(),
        )
    }

    @Test
    fun mandarin9KeyWorksPurelyThroughMultiKeyTokenBindings() {
        try {
            MultiKeyTokenBindings.update(
                mapOf(
                    'A' to listOf("a", "b", "c"),
                    'B' to listOf("d", "e", "f"),
                    'C' to listOf("g", "h", "i"),
                    'D' to listOf("j", "k", "l"),
                    'E' to listOf("m", "n", "o"),
                    'F' to listOf("p", "q", "r", "s"),
                    'G' to listOf("t", "u", "v"),
                    'H' to listOf("w", "x", "y", "z"),
                ),
            )
            assertEquals("EC", MultiKeyProfile.Mandarin9Key.codeOf("ni"))
            assertTrue("ni" in MultiKeyProfile.Mandarin9Key.exactSyllables("EC"))
            assertEquals(2, MultiKeyProfile.Mandarin9Key.resolveExactCodeLength("ni", "ECCG"))
        } finally {
            MultiKeyTokenBindings.update(emptyMap())
        }
    }

    @Test
    fun schemaDrivenProfileHandlesHakka12KeyMandarin9KeyAndCustomDialectWithoutHardcoding() {
        val prevSpec = PhonologySpec.active
        try {
            // 1. 客語 12 鍵：組合聲母原子隔離、零聲母不入簡拼、末鍵 z/j 可選、兒化 r 僅末位可選
            val hakkaSpec = PhonologySpec.fromJson(
                """
                {"present":true,"multigraphs":["th","nz","ng"],"initialOnlyTokens":["th","nz","ng"],
                 "singles":["b","c","d","f","g","h","j","k","l","m","n","p","q","s","t","v","z"],
                 "zeroVowels":["a","e","i","o","u"],"syllabicConsonants":["m","ng"],
                 "suffixOnly":["r"],"abbrevEnabled":true,"abbrevIncludeZeroVowels":false}
                """.trimIndent(),
            )
            PhonologySpec.updateActive(hakkaSpec)
            MultiKeyTokenBindings.update(
                mapOf(
                    'A' to listOf("a"),
                    'B' to listOf("i"),
                    'C' to listOf("ng", "u"),
                    'D' to listOf("g", "j", "z"),
                    'E' to listOf("nz", "r"),
                ),
            )
            val hakka12 = MultiKeyProfile.forSchemaDriven("12key")
            assertEquals("ng", hakka12.initialUnit("ngai"))
            assertEquals("nz", hakka12.initialUnit("nziam"))
            assertEquals("h", hakka12.initialUnit("hau"))
            assertEquals(listOf("g", "j", "z"), hakka12.keyInitialUnits('D', isLast = true))
            assertTrue(hakka12.keyInitialUnits('A', isLast = false).isEmpty())
            assertEquals(listOf("nz"), hakka12.keyInitialUnits('E', isLast = false))
            assertEquals(listOf("nz", "r"), hakka12.keyInitialUnits('E', isLast = true))
            assertFalse(hakka12.allowsAbbrevInitial('a'))
            assertTrue(hakka12.allowsAbbrevInitial('z'))
            assertEquals("CAB", hakka12.codeOf("ngai"))
            assertEquals(3, hakka12.resolveExactCodeLength("ngai", "CABD"))

            // 2. 普通話 9 鍵：zh/ch/sh 非原子按鍵故 initialUnit 回退首字母 z/c/s，零聲母 a/e/o 入簡拼
            val mandarinSpec = PhonologySpec.fromJson(
                """
                {"present":true,"multigraphs":["zh","ch","sh"],"initialOnlyTokens":[],
                 "singles":["b","p","m","f","d","t","n","l","g","k","h","j","q","x","r","z","c","s","y","w"],
                 "zeroVowels":["a","e","o"],"syllabicConsonants":["m","n","ng"],
                 "suffixOnly":[],"abbrevEnabled":true,"abbrevIncludeZeroVowels":true}
                """.trimIndent(),
            )
            PhonologySpec.updateActive(mandarinSpec)
            MultiKeyTokenBindings.update(
                mapOf(
                    'A' to listOf("a", "b", "c"),
                    'E' to listOf("m", "n", "o"),
                    'C' to listOf("g", "h", "i"),
                    'G' to listOf("t", "u", "v"),
                    'H' to listOf("w", "x", "y", "z"),
                ),
            )
            val man9 = MultiKeyProfile.forSchemaDriven("9key")
            assertEquals("z", man9.initialUnit("zhong"))
            assertEquals(listOf("a", "b", "c"), man9.keyInitialUnits('A', isLast = false))
            assertEquals(listOf("t"), man9.keyInitialUnits('G', isLast = false))
            assertTrue(man9.allowsAbbrevInitial('a'))
            assertFalse(man9.allowsAbbrevInitial('u'))
            assertEquals("EC", man9.codeOf("ni"))
            assertEquals(2, man9.resolveExactCodeLength("ni", "ECCG"))

            // 3. 自定義方言（如粵語 gw/kw 14 鍵）：零普通話 414 表依賴
            val yueSpec = PhonologySpec.fromJson(
                """
                {"present":true,"multigraphs":["gw","kw","ng"],"initialOnlyTokens":["gw","kw"],
                 "singles":["b","p","m","f","d","t","n","l","g","k","h","z","c","s","j","w"],
                 "zeroVowels":["a","e","i","o","u"],"syllabicConsonants":["m","ng"],
                 "suffixOnly":[],"abbrevEnabled":true,"abbrevIncludeZeroVowels":false}
                """.trimIndent(),
            )
            PhonologySpec.updateActive(yueSpec)
            MultiKeyTokenBindings.update(
                mapOf(
                    'A' to listOf("gw", "kw"),
                    'B' to listOf("o"),
                    'C' to listOf("ng", "n"),
                ),
            )
            val yue14 = MultiKeyProfile.forSchemaDriven("yue14")
            assertEquals("gw", yue14.initialUnit("gwong"))
            assertTrue(yue14.isKnownSyllable("gwong"))
            assertEquals("ABC", yue14.codeOf("gwong"))
            assertEquals(3, yue14.resolveExactCodeLength("gwong", "ABCA"))
        } finally {
            MultiKeyTokenBindings.update(emptyMap())
            PhonologySpec.updateActive(prevSpec)
        }
    }
}
