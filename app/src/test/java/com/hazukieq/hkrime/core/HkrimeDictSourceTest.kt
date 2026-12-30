package com.hazukieq.hkrime.core

import org.junit.Assert.assertEquals
import org.junit.Test

/** 驗證 import_tables 解析及帶讀音詞條欄位解析。 */
class HkrimeDictSourceTest {

    @Test
    fun `bodyStart skips yaml header up to terminator`() {
        val lines = listOf("# c", "---", "name: hakka", "import_tables:", "  - a", "...", "一\tjit")
        assertEquals(6, HkrimeDictSource.bodyStart(lines))
        assertEquals("一\tjit", lines[HkrimeDictSource.bodyStart(lines)])
    }

    @Test
    fun `bodyStart is zero when no terminator`() {
        assertEquals(0, HkrimeDictSource.bodyStart(listOf("一\tjit", "乙\tjet")))
    }

    @Test
    fun `parseImports reads block list`() {
        val lines = listOf(
            "---",
            "name: hakka",
            "import_tables:   # 导入拓展词典",
            "    - hakka_places",
            "    - hakka_zon.dict.yaml",
            "...",
            "一\tjit",
        )
        assertEquals(listOf("hakka_places", "hakka_zon"), HkrimeDictSource.parseImports(lines))
    }

    @Test
    fun `parseImports reads inline list`() {
        val lines = listOf("---", "import_tables: [hakka_zon, hakka_cn_en]", "...", "一\tjit")
        assertEquals(listOf("hakka_zon", "hakka_cn_en"), HkrimeDictSource.parseImports(lines))
    }

    @Test
    fun `parseImports ignores body lines and comments`() {
        val lines = listOf("---", "# import_tables: [nope]", "...", "import_tables: [fake]", "詞\tci")
        assertEquals(emptyList<String>(), HkrimeDictSource.parseImports(lines))
    }

    @Test
    fun `parseImports dedupes`() {
        val lines = listOf("---", "import_tables:", "  - a", "  - a", "...")
        assertEquals(listOf("a"), HkrimeDictSource.parseImports(lines))
    }

    @Test fun `parseImports preserves relative dictionary directories`() {
        assertEquals(listOf("cn_dicts/rime_ice_words"), HkrimeDictSource.parseImports(listOf(
            "---", "import_tables: [cn_dicts/rime_ice_words.dict.yaml]", "...")))
        assertEquals("cn_dicts/words", HkrimeDictSource.normalizeName("./cn_dicts/words.tsv"))
        assertEquals("cn_dicts/rime_ice_words", HkrimeDictSource.normalizeName("./cn_dicts/rime_ice_words.dict.yaml"))
        assertEquals("", HkrimeDictSource.normalizeName("../outside"))
        assertEquals("", HkrimeDictSource.normalizeName("/outside"))
    }

    @Test fun `parseTomlSources reads inline and multi-line source declarations`() {
        val lines = listOf(
            "[schema]",
            "id = \"hakka\"",
            "[lexicon]",
            "sources = [",
            "  { file = \"hakka_chars.tsv\", tier = \"core\", mix = 0.50 },",
            "  { file = \"hakka_words.tsv\", tier = \"dialect\", mix = 0.32 },",
            "  { file = \"hakka_general.tsv\", tier = \"ext\", mix = 0.18 },",
            "]",
        )
        assertEquals(
            listOf("hakka_chars", "hakka_words", "hakka_general"),
            HkrimeDictSource.parseTomlSources(lines),
        )
    }
}
