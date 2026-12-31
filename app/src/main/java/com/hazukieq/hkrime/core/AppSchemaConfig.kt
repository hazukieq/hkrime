package com.hazukieq.hkrime.core

import com.hazukieq.hkrime.data.AppPrefs
import com.hazukieq.hkrime.data.PeripheralConfigStore
import java.io.File

/**
 * Android App-side schema metadata & mobile layout resolver.
 *
 * Cleanly separates mobile-only UI/keyboard declarations (`keyboard/type`,
 * `keyboard/default`, `keyboard/compatible_types`, `table/rail_mode`, selected
 * schema persistence) from the pure decoding engine (`hkrime-core` `.toml`).
 */
internal object AppSchemaConfig {

    private const val PREF_SELECTED_SCHEMAS = "hkrime_selected_schemas_csv"

    fun resolveDataDirs(userDir: String = "", sharedDir: String = ""): List<String> {
        val dirs = ArrayList<String>(4)
        if (userDir.isNotEmpty()) dirs.add(userDir)
        if (sharedDir.isNotEmpty() && sharedDir != userDir) dirs.add(sharedDir)
        if (dirs.isEmpty()) {
            runCatching {
                val conf = AppPrefs.defaultInstance().conf
                if (conf.userDataDir.isNotEmpty()) dirs.add(conf.userDataDir)
                if (conf.sharedDataDir.isNotEmpty() && conf.sharedDataDir != conf.userDataDir) {
                    dirs.add(conf.sharedDataDir)
                }
            }
        }
        return dirs
    }

    fun loadSelectedSchemaIds(): List<String> =
        PeripheralConfigStore.load().enabledSchemas

    fun saveSelectedSchemaIds(ids: List<String>) {
        val clean = ids.map { it.trim() }.filter { it.isNotEmpty() }.distinct()
        PeripheralConfigStore.update { it.copy(enabledSchemas = clean) }
    }

    private fun readFile(dirs: List<String>, relPath: String): String? {
        val file = dirs.map { File(it, relPath) }.firstOrNull { it.isFile } ?: return null
        return runCatching { file.readText(Charsets.UTF_8) }.getOrNull()
    }

    private fun extractSection(toml: String, section: String): String {
        val header = "[$section]"
        val start = toml.indexOf(header)
        if (start < 0) return ""
        val bodyStart = start + header.length
        val next = Regex("""(?m)^\[[^\]]+\]""").find(toml, bodyStart)
        return if (next != null) toml.substring(bodyStart, next.range.first) else toml.substring(bodyStart)
    }

    private fun extractString(block: String, key: String): String? =
        Regex("""(?m)^\s*${Regex.escape(key)}\s*=\s*"([^"]*)"""").find(block)?.groupValues?.get(1)

    private fun extractBool(block: String, key: String): Boolean? =
        Regex("""(?m)^\s*${Regex.escape(key)}\s*=\s*(true|false)""")
            .find(block)?.groupValues?.get(1)?.toBooleanStrictOrNull()

    private fun extractStringList(block: String, key: String): List<String> {
        val raw = Regex("""(?m)^\s*${Regex.escape(key)}\s*=\s*\[([^\]]*)\]""")
            .find(block)?.groupValues?.get(1) ?: return emptyList()
        return Regex(""""([^"]*)"""").findAll(raw)
            .map { it.groupValues[1] }
            .filter { it.isNotEmpty() }
            .toList()
    }

    private fun toJsonArray(items: List<String>): String =
        items.joinToString(prefix = "[", postfix = "]") { "\"$it\"" }

    /** Returns true when `<schemaId>.toml` defines `[phonology].tones`. */
    fun schemaHasTones(schemaId: String, userDir: String = "", sharedDir: String = ""): Boolean {
        if (schemaId.isEmpty() || schemaId == ".default") return false
        val dirs = resolveDataDirs(userDir, sharedDir)
        val toml = readFile(dirs, "schemas/$schemaId.toml") ?: return false
        val ph = extractSection(toml, "phonology")
        return ph.isNotBlank() && extractStringList(ph, "tones").isNotEmpty()
    }

    /** Exports `[phonology]` from `<schemaId>.toml` as flat JSON for [com.hazukieq.hkrime.core.multikey.PhonologySpec]. */
    fun phonologySpecJson(schemaId: String, userDir: String = "", sharedDir: String = ""): String {
        if (schemaId.isEmpty() || schemaId == ".default") return ""
        val dirs = resolveDataDirs(userDir, sharedDir)
        val toml = readFile(dirs, "schemas/$schemaId.toml") ?: return ""
        val ph = extractSection(toml, "phonology")
        if (ph.isBlank()) return ""
        val multigraphs = extractStringList(ph, "multigraph_initials")
        val initialOnly = extractStringList(ph, "initial_only_tokens")
        val singles = extractStringList(ph, "single_initials")
        val zeroVowels = extractStringList(ph, "zero_vowels")
        val syllabic = extractStringList(ph, "syllabic_consonants")
        val suffixOnly = extractStringList(ph, "suffix_only")
        val abbrevMode = extractString(ph, "abbrev_mode") ?: "initial"
        val abbrevZero = extractBool(ph, "abbrev_include_zero_vowels") ?: false
        return buildString {
            append("{\"present\":true")
            append(",\"multigraphs\":").append(toJsonArray(multigraphs))
            append(",\"singles\":").append(toJsonArray(singles))
            append(",\"zeroVowels\":").append(toJsonArray(zeroVowels))
            append(",\"syllabicConsonants\":").append(toJsonArray(syllabic))
            append(",\"suffixOnly\":").append(toJsonArray(suffixOnly))
            append(",\"initialOnlyTokens\":").append(toJsonArray(initialOnly))
            append(",\"abbrevEnabled\":").append(abbrevMode != "none")
            append(",\"abbrevIncludeZeroVowels\":").append(abbrevZero)
            append(",\"toneMode\":\"none\",\"toneRepresentation\":\"suffix\"}")
        }
    }

    /**
     * Resolves schema metadata directly from native hkrime-core `<schemaId>.toml`.
     */
    fun getSchemaValue(
        schemaId: String?,
        key: String?,
        userDir: String = "",
        sharedDir: String = "",
    ): Any? {
        if (schemaId.isNullOrEmpty() || schemaId == ".default") return null
        val dirs = resolveDataDirs(userDir, sharedDir)
        val toml = readFile(dirs, "schemas/$schemaId.toml") ?: return null

        val schemaSec = extractSection(toml, "schema")
        val phSec = extractSection(toml, "phonology")
        val dpSec = extractSection(toml, "double_pinyin")
        val tblSec = extractSection(toml, "table")
        val trSec = extractSection(toml, "transliteration")
        val lexSec = extractSection(toml, "lexicon")

        val name = extractString(schemaSec, "name") ?: schemaId
        val version = extractString(schemaSec, "version")
        val authors = extractStringList(schemaSec, "author")
        val description = extractString(schemaSec, "description")
        val script = extractString(schemaSec, "script") ?: "hans"
        val paradigm = extractString(schemaSec, "paradigm") ?: "phonology"
        val declaredLayouts = extractStringList(schemaSec, "layouts")
        val kbDefault = extractString(schemaSec, "default_layout")
        val sentence = extractBool(lexSec, "sentence") ?: (paradigm != "table")
        val primaryDict = Regex("""file\s*=\s*"([^"]+)"""").find(lexSec)?.groupValues?.get(1)
            ?.substringAfterLast('/')
            ?.removeSuffix(".tsv")
            ?.takeIf { it.isNotEmpty() }
            ?: schemaId

        val kbType = declaredLayouts.firstOrNull() ?: when {
            schemaId == "hakka" -> "12key"
            paradigm == "table" && schemaId.contains("stroke") -> "stroke"
            paradigm == "table" -> "wubi"
            else -> "qwerty"
        }
        val compatTypes = declaredLayouts.ifEmpty {
            when {
                schemaId == "hakka" -> listOf("12key", "qwerty", "physic")
                schemaId == "rime_ice" -> listOf("qwerty", "9key", "physic")
                paradigm == "phonology" -> listOf(kbType, "qwerty", "physic").distinct()
                else -> listOf(kbType, "physic").distinct()
            }
        }
        val railMode = if (tblSec.isNotBlank()) extractString(tblSec, "rail_mode") else null

        val kbMap = hashMapOf<String, Any?>("type" to kbType, "compatible_types" to compatTypes)
        if (!kbDefault.isNullOrEmpty()) kbMap["default"] = kbDefault

        val schemaMap = hashMapOf<String, Any?>(
            "schema_id" to schemaId,
            "name" to name,
            "paradigm" to paradigm,
        )
        if (!version.isNullOrEmpty()) schemaMap["version"] = version
        if (authors.isNotEmpty()) schemaMap["author"] = authors
        if (!description.isNullOrEmpty()) schemaMap["description"] = description

        val grammarModels = extractStringList(lexSec, "grammar_models")
        val neuralModel = extractString(lexSec, "neural_model")
        val glossFile = extractString(lexSec, "gloss_file")
        val posConnection = extractString(lexSec, "pos_connection")
        val lexMap = hashMapOf<String, Any?>(
            "dictionary" to primaryDict,
            "script" to script,
            "sentence" to sentence,
            "grammar_models" to grammarModels,
        )
        if (!neuralModel.isNullOrEmpty()) lexMap["neural_model"] = neuralModel
        if (!glossFile.isNullOrEmpty()) lexMap["gloss_file"] = glossFile
        if (!posConnection.isNullOrEmpty()) lexMap["pos_connection"] = posConnection
        val root = hashMapOf<String, Any?>(
            "schema" to schemaMap,
            "keyboard" to kbMap,
            "lexicon" to lexMap,
        )
        if (phSec.isNotBlank()) {
            val phMap = hashMapOf<String, Any?>(
                "present" to true,
                "delimiter" to (extractString(phSec, "delimiter") ?: "'"),
                "initials" to hashMapOf<String, Any?>(
                    "multigraphs" to extractStringList(phSec, "multigraph_initials"),
                ),
                "finals" to hashMapOf<String, Any?>(
                    "codas" to extractStringList(phSec, "codas"),
                    "suffix_only" to extractStringList(phSec, "suffix_only"),
                ),
            )
            extractDisplayXlit(phSec)?.let { phMap["display_xlit"] = it }
            root["phonology"] = phMap
        }
        if (dpSec.isNotBlank()) {
            val dpMap = hashMapOf<String, Any?>("present" to true)
            extractString(dpSec, "base_phonology")?.let { dpMap["base_phonology"] = it }
            root["double_pinyin"] = dpMap
        }
        if (trSec.isNotBlank()) {
            val trMap = hashMapOf<String, Any?>("present" to true)
            extractString(trSec, "table")?.let { trMap["table"] = it }
            extractString(trSec, "cycle_table")?.let { trMap["cycle_table"] = it }
            root["transliteration"] = trMap
        }
        if (tblSec.isNotBlank()) {
            val tblMap = hashMapOf<String, Any?>(
                "present" to true,
                "alphabet" to (extractString(tblSec, "alphabet") ?: "abcdefghijklmnopqrstuvwxyz"),
                "delimiter" to (extractString(tblSec, "delimiter") ?: ""),
            )
            extractBool(tblSec, "auto_select")?.let { tblMap["auto_select"] = it }
            extractBool(tblSec, "auto_space")?.let { tblMap["auto_space"] = it }
            extractBool(tblSec, "case_follow")?.let { tblMap["case_follow"] = it }
            (extractBool(tblSec, "completion") ?: extractBool(tblSec, "enable_completion"))?.let {
                tblMap["enable_completion"] = it
                tblMap["completion"] = it
            }
            Regex("""(?m)^\s*max_code_length\s*=\s*(\d+)""").find(tblSec)?.groupValues?.get(1)
                ?.toIntOrNull()?.let { tblMap["max_code_length"] = it }
            if (!railMode.isNullOrEmpty()) tblMap["rail_mode"] = railMode
            extractDisplayXlit(tblSec)?.let { tblMap["display_xlit"] = it }
            root["table"] = tblMap
        }

        if (key.isNullOrEmpty()) return root
        var cur: Any? = root
        for (part in key.split('/')) {
            cur = (cur as? Map<*, *>)?.get(part) ?: return null
        }
        return cur
    }

    /** 解析 TOML `display_map = { "v" = "ü", ... }` 或 `{ h = "一", ... }` 為 `{from, to}` 映射。 */
    private fun extractDisplayXlit(section: String): Map<String, String>? {
        val body = Regex("""(?ms)^\s*display_map\s*=\s*\{(.*?)\}""")
            .find(section)?.groupValues?.get(1) ?: return null
        val fromSb = StringBuilder()
        val toSb = StringBuilder()
        val pairRegex = Regex("""(?:"([^"\\]+)"|'([^'\\]+)'|([A-Za-z0-9_]))\s*=\s*(?:"([^"\\]*)"|'([^'\\]*)')""")
        for (m in pairRegex.findAll(body)) {
            val k = m.groupValues[1].ifEmpty { m.groupValues[2] }.ifEmpty { m.groupValues[3] }
            val v = m.groupValues[4].ifEmpty { m.groupValues[5] }
            if (k.length == 1 && v.isNotEmpty()) {
                fromSb.append(k)
                toSb.append(v)
            }
        }
        if (fromSb.isEmpty() || toSb.isEmpty()) return null
        return hashMapOf("from" to fromSb.toString(), "to" to toSb.toString())
    }

    /** 讀取方案 `[schema].script`（默認 `"hans"`）。 */
    fun schemaScript(schemaId: String): String =
        (getSchemaValue(schemaId, "lexicon/script") as? String)?.trim()?.lowercase().orEmpty().ifEmpty { "hans" }

    /** 方案是否在 `[lexicon]` 中聲明了音標/釋義表（`gloss_file`，如 `english_us`）。 */
    fun schemaHasGloss(schemaId: String): Boolean =
        !(getSchemaValue(schemaId, "lexicon/gloss_file") as? String).isNullOrBlank()

    /**
     * 字母類詞表方案（`script = "latin"` 或 `table.case_follow = true`，如 `english_us`）
     * 未收錄詞按空格/回車應原樣上屏；形碼方案（五筆/筆畫）空碼則清空不亂出原碼。
     */
    fun schemaAllowsRawTableCommit(schemaId: String): Boolean {
        if (schemaScript(schemaId) == "latin") return true
        return getSchemaValue(schemaId, "table/case_follow") as? Boolean == true
    }

    /**
     * 數據驅動的「主方案 ↔ ASCII 英文」雙態按鍵標籤 `(primaryLabel, asciiLabel)`，
     * 嚴格按方案 `[schema].script` 與名稱推導，避免日語/英語/音標等方案仍顯示「中文/英文」。
     */
    fun schemaModeLabels(schemaId: String): Pair<String, String> {
        val script = schemaScript(schemaId)
        return when (script) {
            "hans", "hant", "zh" -> "中文" to "英文"
            "ja" -> "日文" to "英文"
            "latin" -> "EN" to "ABC"
            else -> {
                val name = (getSchemaValue(schemaId, "schema/name") as? String)?.trim().orEmpty()
                val short = if (name.length >= 2) name.substring(0, 2) else name.ifEmpty { "主" }
                short to "英文"
            }
        }
    }

    /** 物理鍵盤光標旁模式膠囊短標籤（1~3 字符）。 */
    fun schemaModeCapsuleLabel(schemaId: String, isAsciiMode: Boolean): String {
        val script = schemaScript(schemaId)
        return when (script) {
            "hans", "hant", "zh" -> if (isAsciiMode) "英" else "中"
            "ja" -> if (isAsciiMode) "英" else "日"
            "latin" -> if (isAsciiMode) "ABC" else "EN"
            else -> {
                if (isAsciiMode) "英" else {
                    val name = (getSchemaValue(schemaId, "schema/name") as? String)?.trim().orEmpty()
                    name.firstOrNull()?.toString() ?: "主"
                }
            }
        }
    }
}
