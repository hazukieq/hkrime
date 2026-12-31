package com.hazukieq.hkrime.data

import java.io.File
import java.util.TreeMap

/**
 * Frontend-owned canonical configuration store (`config.toml` + `state.toml`)
 * following `docs/peripheral-mode-spec.md`.
 *
 * Strictly decoupled from `hkrime-core`: this class lives purely in the Android
 * frontend and shares the exact same TOML schema with Windows (`hkrime-win`)
 * and Linux (`ibus-hkrime`).
 */
object PeripheralConfigStore {

    data class SchemaOverride(
        val grammar: Boolean? = null,
        val maxCodeLength: Int? = null,
        val autoSelect: Boolean? = null,
        val completion: Boolean? = null,
        val autoSpace: Boolean? = null,
        val fuzzyMn: Boolean? = null,
        val fuzzyPt: Boolean? = null,
        val fuzzyNng: Boolean? = null,
        val typoCorrections: Boolean? = null,
        val toneDisplayMode: String? = null,
        val toneTrigger: String? = null,
        val glossMode: String? = null,
    )

    data class ConfigData(
        // [input]
        val traditional: Boolean = false,
        val emoji: Boolean = true,
        val kaomoji: Boolean = true,
        val customPhrase: Boolean = true,
        val englishMix: Boolean = true,
        val autoSpace: Boolean = true,
        val showTone: Boolean = true,
        val toneDisplayMode: String = "",
        val toneTrigger: String = "",
        val grammar: Boolean = true,
        val neuralLm: Boolean = true,
        val fuzzyMn: Boolean = false,
        val fuzzyPt: Boolean = false,
        val fuzzyNng: Boolean = false,
        val typoCorrections: Boolean = false,
        // [schemas]
        val enabledSchemas: List<String> = emptyList(),
        val schemaOverrides: Map<String, SchemaOverride> = emptyMap(),
        // [peripheral]
        val colorScheme: String = "default",
        val colorMode: String = "auto",
        val horizontal: Boolean = true,
        val pageSize: Int = 5,
        val inlinePreedit: Boolean = true,
        val preeditStyle: String = "composition",
        val commentMode: String = "auto",
        // [sync]
        val syncDir: String = "",
        val syncDeviceId: String = "",
    )

    private val lock = Any()
    private var cachedDir: String = ""
    private var cachedConfigMtime: Long = -1L
    private var cachedConfig: ConfigData = ConfigData()
    private var cachedStateMtime: Long = -1L
    private var cachedActiveSchema: String = ""

    private fun resolveUserDir(): String =
        runCatching { AppPrefs.defaultInstance().conf.userDataDir }
            .getOrNull()
            ?.takeIf { it.isNotBlank() }
            ?: "/sdcard/hkrime"

    fun load(userDir: String = resolveUserDir()): ConfigData = synchronized(lock) {
        val file = File(userDir, "config.toml")
        val mtime = if (file.isFile) file.lastModified() else -1L
        if (cachedDir == userDir && cachedConfigMtime == mtime && mtime >= 0L) {
            return cachedConfig
        }
        val parsed = if (file.isFile) {
            runCatching { parseConfigToml(file.readText(Charsets.UTF_8)) }.getOrElse { ConfigData() }
        } else {
            ConfigData()
        }
        cachedDir = userDir
        cachedConfigMtime = mtime
        cachedConfig = parsed
        parsed
    }

    fun update(userDir: String = resolveUserDir(), transform: (ConfigData) -> ConfigData): ConfigData =
        synchronized(lock) {
            val current = load(userDir)
            val updated = transform(current)
            if (updated != current || !File(userDir, "config.toml").isFile) {
                saveLocked(userDir, updated)
            }
            updated
        }

    fun loadActiveSchema(userDir: String = resolveUserDir()): String = synchronized(lock) {
        val file = File(userDir, "state.toml")
        val mtime = if (file.isFile) file.lastModified() else -1L
        if (cachedDir == userDir && cachedStateMtime == mtime && mtime >= 0L) {
            return cachedActiveSchema
        }
        val active = if (file.isFile) {
            runCatching { parseStateToml(file.readText(Charsets.UTF_8)) }.getOrDefault("")
        } else {
            ""
        }
        cachedDir = userDir
        cachedStateMtime = mtime
        cachedActiveSchema = active
        active
    }

    fun saveActiveSchema(schemaId: String, userDir: String = resolveUserDir()) {
        synchronized(lock) {
            val clean = schemaId.trim()
            if (clean.isEmpty()) return
            val dir = File(userDir)
            runCatching {
                if (!dir.exists()) dir.mkdirs()
                val target = File(dir, "state.toml")
                val tmp = File(dir, "state.toml.tmp")
                tmp.writeText("active_schema = \"${escapeToml(clean)}\"\n", Charsets.UTF_8)
                if (!tmp.renameTo(target)) {
                    target.writeText("active_schema = \"${escapeToml(clean)}\"\n", Charsets.UTF_8)
                    tmp.delete()
                }
                cachedDir = userDir
                cachedActiveSchema = clean
                cachedStateMtime = target.lastModified()
            }
        }
    }

    fun invalidateCache() = synchronized(lock) {
        cachedConfigMtime = -1L
        cachedStateMtime = -1L
    }

    private fun saveLocked(userDir: String, cfg: ConfigData) {
        val dir = File(userDir)
        runCatching {
            if (!dir.exists()) dir.mkdirs()
            val target = File(dir, "config.toml")
            val tmp = File(dir, "config.toml.tmp")
            val text = serializeConfigToml(cfg)
            tmp.writeText(text, Charsets.UTF_8)
            if (!tmp.renameTo(target)) {
                target.writeText(text, Charsets.UTF_8)
                tmp.delete()
            }
            cachedDir = userDir
            cachedConfig = cfg
            cachedConfigMtime = target.lastModified()
        }
    }

    internal fun serializeConfigToml(cfg: ConfigData): String = buildString {
        appendLine("version = 1")
        appendLine()
        appendLine("[input]")
        appendLine("traditional = ${cfg.traditional}")
        appendLine("emoji = ${cfg.emoji}")
        appendLine("kaomoji = ${cfg.kaomoji}")
        appendLine("custom_phrase = ${cfg.customPhrase}")
        appendLine("english_mix = ${cfg.englishMix}")
        appendLine("auto_space = ${cfg.autoSpace}")
        appendLine("show_tone = ${cfg.showTone}")
        if (cfg.toneDisplayMode.isNotEmpty()) {
            appendLine("tone_display_mode = \"${escapeToml(cfg.toneDisplayMode)}\"")
        }
        if (cfg.toneTrigger.isNotEmpty()) {
            appendLine("tone_trigger = \"${escapeToml(cfg.toneTrigger)}\"")
        }
        appendLine("grammar = ${cfg.grammar}")
        appendLine("neural_lm = ${cfg.neuralLm}")
        appendLine("fuzzy_mn = ${cfg.fuzzyMn}")
        appendLine("fuzzy_pt = ${cfg.fuzzyPt}")
        appendLine("fuzzy_nng = ${cfg.fuzzyNng}")
        appendLine("typo_corrections = ${cfg.typoCorrections}")
        appendLine()
        appendLine("[schemas]")
        val schemasList = cfg.enabledSchemas.joinToString(", ") { "\"${escapeToml(it)}\"" }
        appendLine("enabled = [$schemasList]")
        val sortedOverrides = TreeMap(cfg.schemaOverrides)
        for ((id, ov) in sortedOverrides) {
            if (ov.grammar == null && ov.maxCodeLength == null &&
                ov.autoSelect == null && ov.completion == null &&
                ov.autoSpace == null && ov.fuzzyMn == null &&
                ov.fuzzyPt == null && ov.fuzzyNng == null &&
                ov.typoCorrections == null &&
                ov.toneDisplayMode == null && ov.toneTrigger == null &&
                ov.glossMode == null
            ) {
                continue
            }
            appendLine()
            appendLine("[schemas.overrides.${formatTomlKey(id)}]")
            ov.grammar?.let { appendLine("grammar = $it") }
            ov.maxCodeLength?.let { appendLine("max_code_length = $it") }
            ov.autoSelect?.let { appendLine("auto_select = $it") }
            ov.completion?.let { appendLine("completion = $it") }
            ov.autoSpace?.let { appendLine("auto_space = $it") }
            ov.fuzzyMn?.let { appendLine("fuzzy_mn = $it") }
            ov.fuzzyPt?.let { appendLine("fuzzy_pt = $it") }
            ov.fuzzyNng?.let { appendLine("fuzzy_nng = $it") }
            ov.typoCorrections?.let { appendLine("typo_corrections = $it") }
            ov.toneDisplayMode?.let { appendLine("tone_display_mode = \"${escapeToml(it)}\"") }
            ov.toneTrigger?.let { appendLine("tone_trigger = \"${escapeToml(it)}\"") }
            ov.glossMode?.let { appendLine("gloss_mode = \"${escapeToml(it)}\"") }
        }
        appendLine()
        appendLine("[peripheral]")
        appendLine("color_scheme = \"${escapeToml(cfg.colorScheme.ifBlank { "default" })}\"")
        val mode = when (cfg.colorMode) {
            "light", "dark", "auto" -> cfg.colorMode
            else -> "auto"
        }
        appendLine("color_mode = \"$mode\"")
        appendLine("horizontal = ${cfg.horizontal}")
        appendLine("page_size = ${cfg.pageSize.coerceIn(3, 9)}")
        appendLine("inline_preedit = ${cfg.inlinePreedit}")
        val preStyle = if (cfg.preeditStyle == "preview") "preview" else "composition"
        appendLine("preedit_style = \"$preStyle\"")
        val cmtMode = when (cfg.commentMode) {
            "off", "show", "auto" -> cfg.commentMode
            else -> "auto"
        }
        appendLine("comment_mode = \"$cmtMode\"")
        if (cfg.syncDir.isNotBlank() || cfg.syncDeviceId.isNotBlank()) {
            appendLine()
            appendLine("[sync]")
            if (cfg.syncDir.isNotBlank()) {
                appendLine("dir = \"${escapeToml(cfg.syncDir.trim())}\"")
            }
            if (cfg.syncDeviceId.isNotBlank()) {
                appendLine("device_id = \"${escapeToml(cfg.syncDeviceId.trim())}\"")
            }
        }
    }

    internal fun parseConfigToml(content: String): ConfigData {
        var traditional = false
        var emoji = true
        var kaomoji = true
        var customPhrase = true
        var englishMix = true
        var autoSpace = true
        var showTone = true
        var toneDisplayMode = ""
        var toneTrigger = ""
        var grammar = true
        var neuralLm = true
        var fuzzyMn = false
        var fuzzyPt = false
        var fuzzyNng = false
        var typoCorrections = false

        var enabledSchemas: List<String> = emptyList()
        val overrides = LinkedHashMap<String, SchemaOverride>()

        var colorScheme = "default"
        var colorMode = "auto"
        var horizontal = true
        var pageSize = 5
        var inlinePreedit = true
        var preeditStyle = "composition"
        var commentMode = "auto"
        var syncDir = ""
        var syncDeviceId = ""

        var section = ""
        for (rawLine in content.lineSequence()) {
            val line = stripComment(rawLine).trim()
            if (line.isEmpty()) continue
            if (line.startsWith("[") && line.endsWith("]")) {
                section = line.substring(1, line.length - 1).trim()
                continue
            }
            val eq = line.indexOf('=')
            if (eq <= 0) continue
            val key = unquoteKey(line.substring(0, eq).trim())
            val rawVal = line.substring(eq + 1).trim()

            when {
                section == "input" -> when (key) {
                    "traditional" -> parseBool(rawVal)?.let { traditional = it }
                    "emoji" -> parseBool(rawVal)?.let { emoji = it }
                    "kaomoji" -> parseBool(rawVal)?.let { kaomoji = it }
                    "custom_phrase" -> parseBool(rawVal)?.let { customPhrase = it }
                    "english_mix" -> parseBool(rawVal)?.let { englishMix = it }
                    "auto_space" -> parseBool(rawVal)?.let { autoSpace = it }
                    "show_tone" -> parseBool(rawVal)?.let { showTone = it }
                    "tone_display_mode" -> parseString(rawVal)?.let { toneDisplayMode = it.trim() }
                    "tone_trigger" -> parseString(rawVal)?.let { toneTrigger = it.trim() }
                    "grammar" -> parseBool(rawVal)?.let { grammar = it }
                    "neural_lm" -> parseBool(rawVal)?.let { neuralLm = it }
                    "fuzzy_mn" -> parseBool(rawVal)?.let { fuzzyMn = it }
                    "fuzzy_pt" -> parseBool(rawVal)?.let { fuzzyPt = it }
                    "fuzzy_nng" -> parseBool(rawVal)?.let { fuzzyNng = it }
                    "typo_corrections" -> parseBool(rawVal)?.let { typoCorrections = it }
                }
                section == "schemas" -> when (key) {
                    "enabled" -> enabledSchemas = parseStringArray(rawVal)
                }
                section.startsWith("schemas.overrides.") -> {
                    val sid = unquoteKey(section.removePrefix("schemas.overrides.").trim())
                    if (sid.isNotEmpty()) {
                        val cur = overrides[sid] ?: SchemaOverride()
                        val next = when (key) {
                            "grammar" -> parseBool(rawVal)?.let { cur.copy(grammar = it) } ?: cur
                            "max_code_length" -> rawVal.toIntOrNull()?.let { cur.copy(maxCodeLength = it) } ?: cur
                            "auto_select" -> parseBool(rawVal)?.let { cur.copy(autoSelect = it) } ?: cur
                            "completion" -> parseBool(rawVal)?.let { cur.copy(completion = it) } ?: cur
                            "auto_space" -> parseBool(rawVal)?.let { cur.copy(autoSpace = it) } ?: cur
                            "fuzzy_mn" -> parseBool(rawVal)?.let { cur.copy(fuzzyMn = it) } ?: cur
                            "fuzzy_pt" -> parseBool(rawVal)?.let { cur.copy(fuzzyPt = it) } ?: cur
                            "fuzzy_nng" -> parseBool(rawVal)?.let { cur.copy(fuzzyNng = it) } ?: cur
                            "typo_corrections" -> parseBool(rawVal)?.let { cur.copy(typoCorrections = it) } ?: cur
                            "tone_display_mode" -> parseString(rawVal)?.let { cur.copy(toneDisplayMode = it.trim()) } ?: cur
                            "tone_trigger" -> parseString(rawVal)?.let { cur.copy(toneTrigger = it.trim()) } ?: cur
                            "gloss_mode" -> parseString(rawVal)?.let { cur.copy(glossMode = it.trim()) } ?: cur
                            else -> cur
                        }
                        overrides[sid] = next
                    }
                }
                section == "peripheral" -> when (key) {
                    "color_scheme" -> parseString(rawVal)?.takeIf { it.isNotEmpty() }?.let { colorScheme = it }
                    "color_mode" -> parseString(rawVal)?.takeIf { it in setOf("auto", "light", "dark") }?.let { colorMode = it }
                    "horizontal" -> parseBool(rawVal)?.let { horizontal = it }
                    "page_size" -> rawVal.toIntOrNull()?.takeIf { it in 3..9 }?.let { pageSize = it }
                    "inline_preedit" -> parseBool(rawVal)?.let { inlinePreedit = it }
                    "preedit_style" -> parseString(rawVal)?.takeIf { it in setOf("composition", "preview") }?.let { preeditStyle = it }
                    "comment_mode" -> parseString(rawVal)?.takeIf { it in setOf("auto", "off", "show") }?.let { commentMode = it }
                }
                section == "sync" -> when (key) {
                    "dir" -> parseString(rawVal)?.let { syncDir = it.trim() }
                    "device_id" -> parseString(rawVal)?.let { syncDeviceId = it.trim() }
                }
            }
        }

        return ConfigData(
            traditional = traditional,
            emoji = emoji,
            kaomoji = kaomoji,
            customPhrase = customPhrase,
            englishMix = englishMix,
            autoSpace = autoSpace,
            showTone = showTone,
            toneDisplayMode = toneDisplayMode,
            toneTrigger = toneTrigger,
            grammar = grammar,
            neuralLm = neuralLm,
            fuzzyMn = fuzzyMn,
            fuzzyPt = fuzzyPt,
            fuzzyNng = fuzzyNng,
            typoCorrections = typoCorrections,
            enabledSchemas = enabledSchemas,
            schemaOverrides = overrides,
            colorScheme = colorScheme,
            colorMode = colorMode,
            horizontal = horizontal,
            pageSize = pageSize,
            inlinePreedit = inlinePreedit,
            preeditStyle = preeditStyle,
            commentMode = commentMode,
            syncDir = syncDir,
            syncDeviceId = syncDeviceId,
        )
    }

    internal fun parseStateToml(content: String): String {
        for (rawLine in content.lineSequence()) {
            val line = stripComment(rawLine).trim()
            if (line.isEmpty() || line.startsWith("[")) continue
            val eq = line.indexOf('=')
            if (eq <= 0) continue
            val key = unquoteKey(line.substring(0, eq).trim())
            if (key == "active_schema") {
                return parseString(line.substring(eq + 1).trim()).orEmpty()
            }
        }
        return ""
    }

    private fun stripComment(line: String): String {
        var inQuotes = false
        var escaped = false
        for (i in line.indices) {
            val c = line[i]
            if (inQuotes) {
                if (escaped) escaped = false
                else if (c == '\\') escaped = true
                else if (c == '"') inQuotes = false
            } else {
                if (c == '"') inQuotes = true
                else if (c == '#') return line.substring(0, i)
            }
        }
        return line
    }

    private fun parseBool(raw: String): Boolean? = when (raw) {
        "true" -> true
        "false" -> false
        else -> null
    }

    private fun parseString(raw: String): String? {
        if (raw.length < 2 || !raw.startsWith("\"") || !raw.endsWith("\"")) return null
        val sb = StringBuilder(raw.length - 2)
        var i = 1
        val end = raw.length - 1
        while (i < end) {
            val c = raw[i]
            if (c == '\\' && i + 1 < end) {
                when (val n = raw[i + 1]) {
                    '\\' -> sb.append('\\')
                    '"' -> sb.append('"')
                    'n' -> sb.append('\n')
                    'r' -> sb.append('\r')
                    't' -> sb.append('\t')
                    else -> sb.append(n)
                }
                i += 2
            } else {
                sb.append(c)
                i++
            }
        }
        return sb.toString()
    }

    private fun parseStringArray(raw: String): List<String> {
        if (!raw.startsWith("[") || !raw.endsWith("]")) return emptyList()
        val inner = raw.substring(1, raw.length - 1)
        val out = ArrayList<String>()
        var i = 0
        while (i < inner.length) {
            val start = inner.indexOf('"', i)
            if (start < 0) break
            var end = start + 1
            var escaped = false
            while (end < inner.length) {
                val c = inner[end]
                if (escaped) escaped = false
                else if (c == '\\') escaped = true
                else if (c == '"') break
                end++
            }
            if (end >= inner.length) break
            parseString(inner.substring(start, end + 1))?.takeIf { it.isNotEmpty() }?.let {
                if (it !in out) out.add(it)
            }
            i = end + 1
        }
        return out
    }

    private fun unquoteKey(raw: String): String =
        if (raw.length >= 2 && raw.startsWith("\"") && raw.endsWith("\"")) {
            parseString(raw) ?: raw
        } else {
            raw
        }

    private fun formatTomlKey(key: String): String =
        if (key.matches(Regex("^[A-Za-z0-9_-]+$"))) key else "\"${escapeToml(key)}\""

    private fun escapeToml(s: String): String = buildString(s.length + 4) {
        for (c in s) {
            when (c) {
                '\\' -> append("\\\\")
                '"' -> append("\\\"")
                '\n' -> append("\\n")
                '\r' -> append("\\r")
                '\t' -> append("\\t")
                else -> if (c.code >= 0x20) append(c)
            }
        }
    }
}
