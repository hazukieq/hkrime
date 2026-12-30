package com.hazukieq.hkrime.core.multikey

/**
 * 多鍵模糊拼音方案的數據驅動配置（客語 12 鍵 / 普通話 9 鍵共享同一條多鍵管線）。
 *
 * 所有「逐段確認、左列推進、原碼跨度綁定、未選完防誤上屏、DEL 逐級撤銷、preedit 具象化」
 * 均為多鍵通用能力；各方案僅通過實現此接口聲明自己的按鍵映射、合法音節集與聲母規則。
 */
sealed interface MultiKeyProfile {
    /** 緩存鍵與診斷標識（如 `"12key"` / `"9key"`）。 */
    val id: String

    /** 合法碼位字符集（含分詞符 `'`）。 */
    val codeKeys: String

    /** 是否允許在過長無法切分編碼時按首鍵合成佔位詞（客語 12 鍵開啟，普通話 9 鍵關閉）。 */
    val allowLongCodeSynthesis: Boolean

    fun isCodeChar(c: Char): Boolean = c in codeKeys

    fun isCodeString(input: String): Boolean =
        input.isNotEmpty() && input.all { it in codeKeys || it == '\'' || it.isWhitespace() }

    /** 單個碼鍵對應的字母集合（如 12 鍵 `'5' → "kl"`；9 鍵 `'9' → "wxyz"`）。 */
    fun keyLetters(c: Char): String

    /** 單個音節轉回原碼串（如 12 鍵 `"hak" → "ia5"`；9 鍵 `"tai" → "824"`）。 */
    fun codeOf(syllable: String): String

    /** 音節的首拼單元（12 鍵含 `th/ng/nz` 組合聲母；9 鍵為首字母）。 */
    fun initialUnit(syllable: String): String

    /** 待確認碼首鍵可選的合法首拼單元列表（按字典序去重）。 */
    fun keyInitialUnits(codeChar: Char, isLast: Boolean): List<String>

    /** 是否為本方案合法的完整音節。 */
    fun isKnownSyllable(syllable: String): Boolean

    /** 與碼串精確匹配的完整音節列表。 */
    fun exactSyllables(code: String): List<String>

    /** 碼串前綴命中的全部合法完整音節（按消費碼長降序、音節字典序）。 */
    fun syllablesCompletingPrefix(pending: String): List<String>

    /** 指定首拼單元集合對應的全部合法音節。 */
    fun syllablesByInitials(initials: List<String>): List<String>

    /** 是否為僅允許出現在末段的兒化等後綴音節（僅 12 鍵 `r`）。 */
    fun isSuffixOnlySyllable(syllable: String): Boolean

    /** 兩個音節是否為合法的拼寫別名（如 12 鍵方言變體、9 鍵 `nv/nu`）。 */
    fun isSpellingAlias(a: String, b: String): Boolean

    /** 某首字母是否允許作為簡拼首字母（12 鍵排除 `aeiou`；9 鍵允許零聲母 `a/e/o`）。 */
    fun allowsAbbrevInitial(letter: Char): Boolean

    /** 整個剩餘碼串能否完整切分為若干合法音節。 */
    fun hasFullSyllable(code: String): Boolean

    /** 把原碼串切分為 `(首段碼, 該段匹配的音節列表)` 供精確確認與回退跨度計算。 */
    fun decodeSpans(code: String): List<Pair<String, String>>?

    /** 確定首段完整音節 [reading] 對應的碼長（不借用簡拼或失配邊界）。 */
    fun resolveExactCodeLength(reading: String, effectiveCode: String): Int?

    /** 將首候選讀音具象化到已輸入碼位上，不補未輸入音節或韻母。 */
    fun rewritePreedit(raw: String, firstText: String?, firstComment: String?, rawInput: String): String?

    /** 是否在非引擎字典單字兜底時校驗（restCode, reading）；僅客語 12 鍵覆寫。 */
    fun matchDictionarySplit(code: String, restCode: String, reading: String): Boolean = false

    /** 無候選兜底時把單個原碼鍵轉為代表字母。 */
    fun fallbackLetter(codeChar: Char): String

    /**
     * 普通話 9 鍵（T9）配置：基於標準 414 個漢語拼音音節表（與內置 `cn_dicts/8105.dict.yaml` 同源）。
     * 嚴格約束合法音節與合法首拼，絕不生成非法拼音。
     */
    object Mandarin9Key : MultiKeyProfile {
        override val id: String = "9key"
        override val codeKeys: String = "23456789'"
        override val allowLongCodeSynthesis: Boolean = false

        private val keyMap: Map<Char, String> = mapOf(
            '2' to "abc",
            '3' to "def",
            '4' to "ghi",
            '5' to "jkl",
            '6' to "mno",
            '7' to "pqrs",
            '8' to "tuv",
            '9' to "wxyz",
        )

        private val letterToKey: Map<Char, Char> = buildMap {
            keyMap.forEach { (k, letters) ->
                letters.forEach { ch -> put(ch, k) }
            }
        }

        private val syllables: Set<String> = (
            "a ai an ang ao ba bai ban bang bao bei ben beng bi bian biang biao bie bin bing bo bu " +
                "ca cai can cang cao ce cei cen ceng cha chai chan chang chao che chen cheng chi chong chou " +
                "chu chua chuai chuan chuang chui chun chuo ci cong cou cu cuan cui cun cuo " +
                "da dai dan dang dao de dei den deng di dia dian diao die ding diu dong dou du duan dui dun duo " +
                "e ei en eng er fa fan fang fei fen feng fiao fo fou fu " +
                "ga gai gan gang gao ge gei gen geng gong gou gu gua guai guan guang gui gun guo " +
                "ha hai han hang hao he hei hen heng hong hou hu hua huai huan huang hui hun huo " +
                "ji jia jian jiang jiao jie jin jing jiong jiu ju juan jue jun " +
                "ka kai kan kang kao ke kei ken keng kong kou ku kua kuai kuan kuang kui kun kuo " +
                "la lai lan lang lao le lei leng li lia lian liang liao lie lin ling liu lo long lou lu luan lun luo lv lve " +
                "ma mai man mang mao me mei men meng mi mian miao mie min ming miu mo mou mu " +
                "na nai nan nang nao ne nei nen neng ni nian niang niao nie nin ning niu nong nou nu nuan nuo nv nve " +
                "o ou pa pai pan pang pao pei pen peng pi pian piao pie pin ping po pou pu " +
                "qi qia qian qiang qiao qie qin qing qiong qiu qu quan que qun " +
                "ran rang rao re ren reng ri rong rou ru rua ruan rui run ruo " +
                "sa sai san sang sao se sen seng sha shai shan shang shao she shei shen sheng shi shou " +
                "shu shua shuai shuan shuang shui shun shuo si song sou su suan sui sun suo " +
                "ta tai tan tang tao te tei teng ti tian tiao tie ting tong tou tu tuan tui tun tuo " +
                "wa wai wan wang wei wen weng wo wu xi xia xian xiang xiao xie xin xing xiong xiu xu xuan xue xun " +
                "ya yan yang yao ye yi yin ying yo yong you yu yuan yue yun " +
                "za zai zan zang zao ze zei zen zeng zha zhai zhan zhang zhao zhe zhei zhen zheng zhi zhong zhou " +
                "zhu zhua zhuai zhuan zhuang zhui zhun zhuo zi zong zou zu zuan zui zun zuo"
            ).split(' ').toSet()

        private fun defaultCodeOf(syllable: String): String {
            if (syllable.isEmpty()) return ""
            val lower = syllable.lowercase()
            val sb = StringBuilder(lower.length)
            for (ch in lower) {
                val mapped = letterToKey[ch] ?: return ""
                sb.append(mapped)
            }
            return sb.toString()
        }

        private val codeToSyllables: Map<String, List<String>> = syllables
            .groupBy { defaultCodeOf(it) }
            .mapValues { (_, list) -> list.sorted() }

        private val initialToSyllables: Map<String, List<String>> = syllables
            .groupBy { it.first().toString() }
            .mapValues { (_, list) -> list.sorted() }

        private val initialUnitsByKey: Map<Char, List<String>> = keyMap.mapValues { (_, letters) ->
            letters.map { it.toString() }.filter { it in initialToSyllables }.sorted()
        }

        private class NineTrieNode {
            val children = arrayOfNulls<NineTrieNode>(26)
            var syllable: String? = null
        }

        private val trieRoot: NineTrieNode = NineTrieNode().apply {
            syllables.forEach { syll ->
                var cur = this
                for (i in 0 until syll.length) {
                    val ch = syll[i]
                    if (ch !in 'a'..'z') return@forEach
                    val idx = ch - 'a'
                    cur = cur.children[idx] ?: NineTrieNode().also { cur.children[idx] = it }
                }
                cur.syllable = syll
            }
        }

        private val maxSyllableLen: Int = syllables.maxOf { it.length }

        private val mandarinSyllableWeights: Map<String, Long> by lazy {
            val weights = HashMap<String, Long>(512)
            val file = com.hazukieq.hkrime.core.HkrimeDictSource.dictFile("cn_dicts/chars")
                ?: com.hazukieq.hkrime.core.AppSchemaConfig.resolveDataDirs()
                    .map { java.io.File(it, "dicts/cn_dicts/chars.tsv") }
                    .firstOrNull { it.isFile }
                ?: java.io.File("src/main/assets/hkrime/dicts/cn_dicts/chars.tsv").takeIf { it.isFile }
                ?: java.io.File("app/src/main/assets/hkrime/dicts/cn_dicts/chars.tsv").takeIf { it.isFile }
            val reader = file?.bufferedReader(Charsets.UTF_8) ?: runCatching {
                com.hazukieq.hkrime.ime.core.HkrimeService.getServiceOrNull()?.assets
                    ?.open("hkrime/dicts/cn_dicts/chars.tsv")
                    ?.bufferedReader(Charsets.UTF_8)
            }.getOrNull()
            reader?.use { r ->
                r.forEachLine { raw ->
                    if (raw.isEmpty() || raw[0] == '#') return@forEachLine
                    val t1 = raw.indexOf('\t')
                    if (t1 <= 0) return@forEachLine
                    val t2 = raw.indexOf('\t', t1 + 1)
                    val syl = (if (t2 > t1) raw.substring(t1 + 1, t2) else raw.substring(t1 + 1)).trim()
                    if (syl.isEmpty()) return@forEachLine
                    val w = if (t2 > t1) raw.substring(t2 + 1).trim().toLongOrNull() ?: 1L else 1L
                    weights[syl] = (weights[syl] ?: 0L) + w
                }
            }
            weights
        }

        private fun isCodeLetter(c: Char): Boolean =
            if (MultiKeyTokenBindings.isActive()) MultiKeyTokenBindings.isBoundHandle(c)
            else c in '2'..'9'

        override fun isCodeChar(c: Char): Boolean = c == '\'' || isCodeLetter(c)

        override fun isCodeString(input: String): Boolean =
            input.isNotEmpty() && input.all { isCodeChar(it) || it.isWhitespace() }

        override fun keyLetters(c: Char): String {
            if (MultiKeyTokenBindings.isActive()) {
                val bound = MultiKeyTokenBindings.snapshot()[c]
                if (!bound.isNullOrEmpty()) return bound.joinToString("")
            }
            return keyMap[c.lowercaseChar()].orEmpty()
        }

        override fun codeOf(syllable: String): String {
            if (syllable.isEmpty()) return ""
            val lower = syllable.lowercase()
            if (MultiKeyTokenBindings.isActive()) {
                return MultiKeyTokenBindings.encodeRaw(lower)
            }
            return defaultCodeOf(lower)
        }

        override fun initialUnit(syllable: String): String =
            syllable.firstOrNull()?.lowercaseChar()?.toString().orEmpty()

        override fun keyInitialUnits(codeChar: Char, isLast: Boolean): List<String> {
            if (MultiKeyTokenBindings.isActive()) {
                val tokens = MultiKeyTokenBindings.snapshot()[codeChar]
                if (!tokens.isNullOrEmpty()) {
                    return tokens.filter { it in initialToSyllables }.sorted()
                }
            }
            return initialUnitsByKey[codeChar].orEmpty()
        }

        override fun isKnownSyllable(syllable: String): Boolean = syllable.lowercase() in syllables

        private fun stepTrieNode(node: NineTrieNode, tok: String): NineTrieNode? {
            var cur = node
            for (i in 0 until tok.length) {
                val ch = tok[i]
                if (ch !in 'a'..'z') return null
                cur = cur.children[ch - 'a'] ?: return null
            }
            return cur
        }

        private fun exactSyllablesForClean(clean: String): List<String> {
            if (clean.isEmpty()) return emptyList()
            if (!MultiKeyTokenBindings.isActive()) return codeToSyllables[clean].orEmpty()
            val bindings = MultiKeyTokenBindings.snapshot()
            val out = ArrayList<String>(4)
            fun walk(stepIdx: Int, node: NineTrieNode) {
                if (stepIdx == clean.length) {
                    node.syllable?.let { out.add(it) }
                    return
                }
                val toks = bindings[clean[stepIdx]] ?: return
                for (tok in toks) {
                    val next = stepTrieNode(node, tok) ?: continue
                    walk(stepIdx + 1, next)
                }
            }
            walk(0, trieRoot)
            if (out.size > 1) out.sort()
            return out
        }

        override fun exactSyllables(code: String): List<String> =
            exactSyllablesForClean(code.filter { isCodeLetter(it) })

        override fun syllablesCompletingPrefix(pending: String): List<String> {
            val clean = pending.filter { isCodeLetter(it) }
            if (clean.isEmpty()) return emptyList()
            val bestKeyLen = HashMap<String, Int>()
            val maxLen = minOf(maxSyllableLen, clean.length)
            for (len in 1..maxLen) {
                val hits = exactSyllablesForClean(clean.substring(0, len))
                for (s in hits) {
                    bestKeyLen[s] = len
                }
            }
            if (bestKeyLen.isEmpty()) return emptyList()
            val comparator = if (currentSyllableSortMode() == "alpha") {
                compareByDescending<Map.Entry<String, Int>> { it.value }
                    .thenBy { it.key }
            } else {
                val weights = mandarinSyllableWeights
                compareByDescending<Map.Entry<String, Int>> { it.value }
                    .thenByDescending { weights[it.key] ?: 0L }
                    .thenBy { it.key }
            }
            return bestKeyLen.entries.sortedWith(comparator).map { it.key }
        }

        override fun syllablesByInitials(initials: List<String>): List<String> {
            if (initials.isEmpty()) return emptyList()
            val out = ArrayList<String>()
            for (unit in initials) {
                initialToSyllables[unit]?.let { out.addAll(it) }
            }
            return out
        }

        override fun isSuffixOnlySyllable(syllable: String): Boolean = false

        override fun isSpellingAlias(a: String, b: String): Boolean {
            if (a == b) return true
            val pair = if (a < b) a to b else b to a
            return pair == ("lu" to "lv") ||
                pair == ("lue" to "lve") ||
                pair == ("nu" to "nv") ||
                pair == ("nue" to "nve")
        }

        override fun allowsAbbrevInitial(letter: Char): Boolean = letter in 'a'..'z' && letter !in "iu"

        override fun hasFullSyllable(code: String): Boolean = decodeSpans(code) != null

        override fun decodeSpans(code: String): List<Pair<String, String>>? {
            val clean = code.filter { isCodeLetter(it) }
            if (clean.isEmpty()) return null
            val n = clean.length
            val dp = arrayOfNulls<Pair<Int, String>>(n + 1)
            dp[0] = 0 to ""
            for (i in 0 until n) {
                if (dp[i] == null) continue
                val maxLen = minOf(maxSyllableLen, n - i)
                for (len in maxLen downTo 1) {
                    val hits = exactSyllablesForClean(clean.substring(i, i + len))
                    if (hits.isEmpty()) continue
                    val next = i + len
                    if (dp[next] == null) {
                        dp[next] = i to hits.first()
                    }
                }
            }
            if (dp[n] == null) return null
            val result = ArrayList<Pair<String, String>>()
            var cur = n
            while (cur > 0) {
                val (prev, syll) = dp[cur] ?: return null
                result.add(clean.substring(prev, cur) to syll)
                cur = prev
            }
            result.reverse()
            return result
        }

        override fun resolveExactCodeLength(reading: String, effectiveCode: String): Int? {
            val lower = reading.lowercase()
            if (lower.isEmpty() || effectiveCode.isEmpty()) return null
            val clean = effectiveCode.filter { isCodeLetter(it) }
            if (clean.isEmpty()) return null

            val matchedCleanLen: Int = if (MultiKeyTokenBindings.isActive()) {
                // 直接沿 effectiveCode 實際句柄前向匹配 reading，避免不同鍵盤/句柄共享字母時反查句柄失配。
                val bindings = MultiKeyTokenBindings.snapshot()
                fun matchForward(codeIdx: Int, strPos: Int): Int? {
                    if (strPos == lower.length) return codeIdx
                    if (codeIdx >= clean.length) return null
                    val toks = bindings[clean[codeIdx]] ?: return null
                    for (tok in toks) {
                        if (tok.isNotEmpty() && lower.startsWith(tok, strPos)) {
                            matchForward(codeIdx + 1, strPos + tok.length)?.let { return it }
                        }
                    }
                    return null
                }
                matchForward(0, 0) ?: return null
            } else {
                val full = defaultCodeOf(lower)
                if (full.isEmpty() || !clean.startsWith(full)) return null
                full.length
            }

            // 映射回 effectiveCode 含分詞符的實際跨度
            var matched = 0
            for (i in effectiveCode.indices) {
                if (isCodeLetter(effectiveCode[i])) {
                    matched++
                    if (matched == matchedCleanLen) return i + 1
                }
            }
            return null
        }

        override fun rewritePreedit(
            raw: String,
            firstText: String?,
            firstComment: String?,
            rawInput: String,
        ): String? {
            val cleanRaw = raw.replace("\u2038", "")
            val separated = separateTrailingCodeChars(cleanRaw)
            val comment = firstComment?.trim().orEmpty()
            val base = if (comment.isEmpty()) {
                separated
            } else {
                PreeditPresentation.materializeSegmentedPreedit(separated, comment)
            }
            val decoded = decodeRemainingCodeChars(base)
            return com.hazukieq.hkrime.core.panel.PanelSnapshotCommon.restoreDelimiters(decoded, rawInput)
        }

        private fun isRawCodeChar(ch: Char): Boolean =
            if (MultiKeyTokenBindings.isActive()) MultiKeyTokenBindings.isBoundHandle(ch)
            else ch in '2'..'9'

        /**
         * 將緊貼在已解碼音節後的裸碼位（如 `deD`、`zengG`、`de9`）拆出空格，
         * 避免 `materializeSegmentedPreedit` 將尾碼併入前一音節或把數字/句柄貼在音節尾部。
         */
        private fun separateTrailingCodeChars(text: String): String {
            var needsSplit = false
            for (i in 1 until text.length) {
                val prev = text[i - 1]
                if (isRawCodeChar(text[i]) && !isRawCodeChar(prev) && prev != ' ' && prev != '\'') {
                    needsSplit = true
                    break
                }
            }
            if (!needsSplit) return text
            val out = StringBuilder(text.length + 4)
            for (i in text.indices) {
                val ch = text[i]
                if (i > 0 && isRawCodeChar(ch)) {
                    val prev = text[i - 1]
                    if (!isRawCodeChar(prev) && prev != ' ' && prev != '\'') {
                        out.append(' ')
                    }
                }
                out.append(ch)
            }
            return out.toString()
        }

        private fun decodeRemainingCodeChars(text: String): String {
            var hasCode = false
            for (i in text.indices) {
                if (isRawCodeChar(text[i])) {
                    hasCode = true
                    break
                }
            }
            if (!hasCode) return text
            val out = StringBuilder(text.length + 8)
            var i = 0
            while (i < text.length) {
                if (!isRawCodeChar(text[i])) {
                    out.append(text[i])
                    i++
                    continue
                }
                var j = i
                while (j < text.length && isRawCodeChar(text[j])) j++
                val handleRun = text.substring(i, j)
                if (i > 0 && text[i - 1] != ' ' && text[i - 1] != '\'') {
                    out.append(' ')
                }
                out.append(decodeNineKeyHandleRun(handleRun))
                i = j
            }
            return out.toString()
        }

        private fun decodeNineKeyHandleRun(run: String): String {
            val spans = decodeSpans(run)
            if (spans != null) return spans.joinToString(" ") { it.second }
            for (cut in run.length - 1 downTo 1) {
                val head = decodeSpans(run.substring(0, cut)) ?: continue
                val tailLetters = run.substring(cut).map { fallbackLetter(it) }.joinToString(" ")
                return head.joinToString(" ") { it.second } + " " + tailLetters
            }
            return run.map { fallbackLetter(it) }.joinToString(" ")
        }

        override fun fallbackLetter(codeChar: Char): String =
            keyLetters(codeChar).firstOrNull()?.toString() ?: codeChar.toString()
    }

    /**
     * 100% 純 Schema 驅動的統一多鍵配置（9 鍵 / 12 鍵 / 14～18 鍵任意音碼方案運行時唯一入口）：
     * - 鍵位映射完全來自運行時 [MultiKeyTokenBindings]（由鍵盤 `atoms` 經引擎註冊）；
     * - 語音學規則（`multigraphs`、`initialOnlyTokens`、`singles`、`zeroVowels`、`syllabicConsonants`、
     *   `suffixOnly`、`abbrevIncludeZeroVowels`）完全來自 [PhonologySpec]（由引擎 `getPhonologySpecJson()` 導出）；
     * - 零方言靜態詞表、零普通話 414 音節表、零硬編碼鍵數或字母集合。
     */
    class SchemaDriven(
        override val id: String,
        private val specProvider: () -> PhonologySpec = { PhonologySpec.active },
    ) : MultiKeyProfile {
        override val codeKeys: String = "'"
        override val allowLongCodeSynthesis: Boolean = false

        override fun isCodeChar(c: Char): Boolean = c == '\'' || MultiKeyTokenBindings.isBoundHandle(c)

        override fun isCodeString(input: String): Boolean =
            input.isNotEmpty() && input.all { isCodeChar(it) || it.isWhitespace() }

        override fun keyLetters(c: Char): String =
            MultiKeyTokenBindings.snapshot()[c]?.joinToString("").orEmpty()

        override fun codeOf(syllable: String): String {
            if (syllable.isEmpty()) return ""
            val spec = specProvider()
            return MultiKeyTokenBindings.encodeRaw(syllable.lowercase()) { tok ->
                spec.isInitialOnlyToken(tok)
            }
        }

        private fun isBoundMultiCharToken(tok: String): Boolean =
            MultiKeyTokenBindings.snapshot().values.any { list ->
                list.any { it.equals(tok, ignoreCase = true) }
            }

        override fun initialUnit(syllable: String): String {
            val lower = syllable.lowercase()
            if (lower.isEmpty()) return ""
            val spec = specProvider()
            if (spec.multigraphs.isNotEmpty()) {
                val atomicMultigraphs = spec.multigraphs
                    .filter { it.length > 1 && (it in spec.initialOnlyTokens || isBoundMultiCharToken(it)) }
                    .sortedByDescending { it.length }
                for (mg in atomicMultigraphs) {
                    if (lower.startsWith(mg)) return mg
                }
            }
            return lower.first().toString()
        }

        override fun keyInitialUnits(codeChar: Char, isLast: Boolean): List<String> {
            val tokens = MultiKeyTokenBindings.snapshot()[codeChar] ?: return emptyList()
            val spec = specProvider()
            if (!spec.present || (spec.singles.isEmpty() && spec.multigraphs.isEmpty())) {
                return tokens.map { it.lowercase() }.distinct().sorted()
            }
            return tokens.asSequence()
                .map { it.lowercase() }
                .filter { tok ->
                    tok in spec.multigraphs ||
                        tok in spec.singles ||
                        tok in spec.syllabicConsonants ||
                        (spec.abbrevIncludeZeroVowels && tok in spec.zeroVowels) ||
                        (isLast && tok in spec.suffixOnly)
                }
                .distinct()
                .sorted()
                .toList()
        }

        override fun isKnownSyllable(syllable: String): Boolean {
            val lower = syllable.lowercase()
            return lower.isNotEmpty() && lower.all { it in 'a'..'z' }
        }

        override fun exactSyllables(code: String): List<String> = emptyList()

        override fun syllablesCompletingPrefix(pending: String): List<String> = emptyList()

        override fun syllablesByInitials(initials: List<String>): List<String> = emptyList()

        override fun isSuffixOnlySyllable(syllable: String): Boolean =
            specProvider().isSuffixOnly(syllable.lowercase())

        override fun isSpellingAlias(a: String, b: String): Boolean =
            a.equals(b, ignoreCase = true)

        override fun allowsAbbrevInitial(letter: Char): Boolean {
            val lc = letter.lowercaseChar()
            if (lc !in 'a'..'z') return false
            val spec = specProvider()
            if (!spec.present || (spec.singles.isEmpty() && spec.zeroVowels.isEmpty())) return true
            val s = lc.toString()
            return s in spec.singles ||
                s in spec.syllabicConsonants ||
                (spec.abbrevIncludeZeroVowels && s in spec.zeroVowels)
        }

        override fun hasFullSyllable(code: String): Boolean = false

        override fun decodeSpans(code: String): List<Pair<String, String>>? = null

        override fun resolveExactCodeLength(reading: String, effectiveCode: String): Int? {
            val target = reading.lowercase()
            if (target.isEmpty() || effectiveCode.isEmpty()) return null
            val bindings = MultiKeyTokenBindings.snapshot()
            if (bindings.isEmpty()) return null
            val spec = specProvider()
            val clean = effectiveCode.filter { isCodeChar(it) && it != '\'' }
            if (clean.isEmpty()) return null

            fun matchForward(codeIdx: Int, strPos: Int): Int? {
                if (strPos == target.length) return codeIdx
                if (codeIdx >= clean.length) return null
                val toks = bindings[clean[codeIdx]] ?: return null
                val ordered = if (toks.size > 1) toks.sortedByDescending { it.length } else toks
                for (tok in ordered) {
                    if (tok.isEmpty()) continue
                    if (strPos > 0 && spec.isInitialOnlyToken(tok)) continue
                    if (target.startsWith(tok, strPos)) {
                        matchForward(codeIdx + 1, strPos + tok.length)?.let { return it }
                    }
                }
                return null
            }

            val matchedCleanLen = matchForward(0, 0) ?: return null
            if (matchedCleanLen <= 0) return null
            var matched = 0
            for (i in effectiveCode.indices) {
                val ch = effectiveCode[i]
                if (isCodeChar(ch) && ch != '\'') {
                    matched++
                    if (matched == matchedCleanLen) return i + 1
                }
            }
            return null
        }

        override fun rewritePreedit(
            raw: String,
            firstText: String?,
            firstComment: String?,
            rawInput: String,
        ): String? {
            val cleanRaw = raw.replace("\u2038", "")
            val comment = firstComment?.trim().orEmpty()
            val bindings = MultiKeyTokenBindings.snapshot()
            val base = if (comment.isNotEmpty() && !comment.startsWith("~") &&
                bindings.isNotEmpty() && cleanRaw.any { MultiKeyTokenBindings.isBoundHandle(it) }
            ) {
                materializeHandleSequence(cleanRaw, comment, bindings)
            } else {
                val separated = separateTrailingHandles(cleanRaw)
                if (comment.isEmpty()) {
                    separated
                } else {
                    PreeditPresentation.materializeSegmentedPreedit(separated, comment)
                }
            }
            val decoded = decodeRemainingHandles(base)
            if (rawInput.indexOf('\'') >= 0 && bindings.isNotEmpty()) {
                return restoreTokenDelimiters(decoded, rawInput, bindings)
            }
            return com.hazukieq.hkrime.core.panel.PanelSnapshotCommon.restoreDelimiters(decoded, rawInput)
        }

        /**
         * 按真實按鍵句柄（含 `ng/th/nz` 多字元聲母與簡拼尾音節）對齊 `rawInput` 中的顯式分詞符 `'`，
         * 避免按字元數對齊時因多字元聲母偏移導致分詞符丟失。
         */
        private fun restoreTokenDelimiters(
            decoded: String,
            rawInput: String,
            bindings: Map<Char, List<String>>,
        ): String {
            if (decoded.isEmpty() || rawInput.indexOf('\'') < 0) return decoded
            val clean = decoded.replace("\u2038", "")
            var split = clean.length
            while (split > 0 && clean[split - 1].code < 128) split--
            val prefix = clean.substring(0, split)
            val tail = clean.substring(split)
            val syllables = tail.split(Regex("[\\s']+")).filter { it.isNotEmpty() }
            if (syllables.isEmpty()) return decoded

            val spec = specProvider()
            val out = StringBuilder(tail.length + 4)
            var cursor = 0
            while (cursor < rawInput.length && (rawInput[cursor] == '\'' || rawInput[cursor].isWhitespace())) {
                cursor++
            }
            for (sIdx in syllables.indices) {
                val syl = syllables[sIdx]
                val sylLower = syl.lowercase()
                if (sIdx > 0) {
                    var hasQuote = false
                    while (cursor < rawInput.length && (rawInput[cursor] == '\'' || rawInput[cursor].isWhitespace())) {
                        if (rawInput[cursor] == '\'') hasQuote = true
                        cursor++
                    }
                    out.append(if (hasQuote) '\'' else ' ')
                }
                out.append(syl)
                if (cursor >= rawInput.length) continue
                var segEnd = cursor
                while (segEnd < rawInput.length && rawInput[segEnd] != '\'' && !rawInput[segEnd].isWhitespace()) {
                    segEnd++
                }
                var consumedEnd = -1
                fun matchPrefix(kIdx: Int, strPos: Int): Boolean {
                    if (strPos == sylLower.length) {
                        consumedEnd = kIdx
                        return true
                    }
                    if (kIdx == segEnd) return false
                    val toks = bindings[rawInput[kIdx]] ?: return false
                    val ordered = if (toks.size > 1) toks.sortedByDescending { it.length } else toks
                    for (tok in ordered) {
                        if (tok.isEmpty()) continue
                        if (strPos > 0 && spec.isInitialOnlyToken(tok)) continue
                        if (sylLower.startsWith(tok, strPos)) {
                            if (matchPrefix(kIdx + 1, strPos + tok.length)) return true
                        }
                    }
                    return false
                }
                if (matchPrefix(cursor, 0) && consumedEnd > cursor) {
                    cursor = consumedEnd
                } else if (cursor < segEnd) {
                    cursor++
                }
            }
            var trailingQuote = false
            while (cursor < rawInput.length && (rawInput[cursor] == '\'' || rawInput[cursor].isWhitespace())) {
                if (rawInput[cursor] == '\'') trailingQuote = true
                cursor++
            }
            if ((trailingQuote || rawInput.trimEnd { it.isWhitespace() }.endsWith('\'')) &&
                (out.isEmpty() || out.last() != '\'')
            ) {
                out.append('\'')
            }
            return prefix + out.toString()
        }

        private fun materializeHandleSequence(
            cleanRaw: String,
            comment: String,
            bindings: Map<Char, List<String>>,
        ): String {
            val syllables = comment.split(Regex("[\\s']+")).filter { it.isNotEmpty() }
            if (syllables.isEmpty()) return cleanRaw
            val spec = specProvider()
            val out = StringBuilder(cleanRaw.length + 8)
            var sIdx = 0
            var i = 0
            while (i < cleanRaw.length) {
                val ch = cleanRaw[i]
                if (!MultiKeyTokenBindings.isBoundHandle(ch)) {
                    out.append(ch)
                    i++
                    continue
                }
                var runEnd = i
                while (runEnd < cleanRaw.length && MultiKeyTokenBindings.isBoundHandle(cleanRaw[runEnd])) {
                    runEnd++
                }
                var pos = i
                while (pos < runEnd && sIdx < syllables.size) {
                    val syl = syllables[sIdx].lowercase()
                    var consumedEnd = -1
                    fun matchPrefix(kIdx: Int, strPos: Int): Boolean {
                        if (strPos == syl.length || kIdx == runEnd) {
                            consumedEnd = kIdx
                            return true
                        }
                        val toks = bindings[cleanRaw[kIdx]] ?: return false
                        val ordered = if (toks.size > 1) toks.sortedByDescending { it.length } else toks
                        for (tok in ordered) {
                            if (tok.isEmpty()) continue
                            if (strPos > 0 && spec.isInitialOnlyToken(tok)) continue
                            if (syl.startsWith(tok, strPos)) {
                                if (matchPrefix(kIdx + 1, strPos + tok.length)) return true
                            }
                        }
                        return false
                    }
                    val matchedLen = if (matchPrefix(pos, 0) && consumedEnd > pos) {
                        consumedEnd - pos
                    } else {
                        val abbrevAtoms = bindings[cleanRaw[pos]].orEmpty()
                        if (abbrevAtoms.any { it.isNotEmpty() && syl.startsWith(it) && (it.length > 1 || allowsAbbrevInitial(it[0])) }) {
                            1
                        } else {
                            0
                        }
                    }
                    if (matchedLen <= 0) break
                    if (out.isNotEmpty() && out.last() != ' ' && out.last() != '\'') out.append(' ')
                    val spanHandles = cleanRaw.substring(pos, pos + matchedLen)
                    out.append(PreeditPresentation.materializeSyllableForSpan(spanHandles, syl, this))
                    pos += matchedLen
                    sIdx++
                }
                if (pos < runEnd) {
                    if (out.isNotEmpty() && out.last() != ' ' && out.last() != '\'') out.append(' ')
                    out.append(cleanRaw, pos, runEnd)
                }
                i = runEnd
            }
            return out.toString()
        }

        private fun separateTrailingHandles(text: String): String {
            var needsSplit = false
            for (i in 1 until text.length) {
                val prev = text[i - 1]
                if (MultiKeyTokenBindings.isBoundHandle(text[i]) &&
                    !MultiKeyTokenBindings.isBoundHandle(prev) &&
                    prev != ' ' && prev != '\''
                ) {
                    needsSplit = true
                    break
                }
            }
            if (!needsSplit) return text
            val out = StringBuilder(text.length + 4)
            for (i in text.indices) {
                val ch = text[i]
                if (i > 0 && MultiKeyTokenBindings.isBoundHandle(ch)) {
                    val prev = text[i - 1]
                    if (!MultiKeyTokenBindings.isBoundHandle(prev) && prev != ' ' && prev != '\'') {
                        out.append(' ')
                    }
                }
                out.append(ch)
            }
            return out.toString()
        }

        private fun decodeRemainingHandles(text: String): String {
            if (text.none { MultiKeyTokenBindings.isBoundHandle(it) }) return text
            val out = StringBuilder(text.length + 8)
            var i = 0
            while (i < text.length) {
                val ch = text[i]
                if (!MultiKeyTokenBindings.isBoundHandle(ch)) {
                    out.append(ch)
                    i++
                    continue
                }
                if (i > 0 && text[i - 1] != ' ' && text[i - 1] != '\'' && out.isNotEmpty() && out.last() != ' ') {
                    out.append(' ')
                }
                val isLast = i == text.lastIndex
                val piece = keyInitialUnits(ch, isLast = isLast).firstOrNull() ?: fallbackLetter(ch)
                out.append(piece)
                i++
                if (i < text.length && MultiKeyTokenBindings.isBoundHandle(text[i])) {
                    out.append(' ')
                }
            }
            return out.toString()
        }

        override fun fallbackLetter(codeChar: Char): String =
            MultiKeyTokenBindings.fallbackLetter(codeChar)
    }

    /**
     * 數據驅動通用 N 鍵配置（供離線單測與帶 `atoms` 的自定義布局兼容保留；
     * 內部完全委託 [SchemaDriven]，不再依賴普通話 414 音節表）。
     */
    class Dynamic(
        override val id: String,
        val atomSets: List<List<String>>,
        private val multigraphInitials: List<String> = emptyList(),
    ) : MultiKeyProfile {
        private val delegate = SchemaDriven(id) {
            val activeSpec = PhonologySpec.active
            if (activeSpec.present) {
                activeSpec
            } else {
                val mgs = multigraphInitials.filter { it.length > 1 }.toSet()
                PhonologySpec(
                    present = mgs.isNotEmpty(),
                    multigraphs = mgs,
                    initialOnlyTokens = mgs,
                )
            }
        }

        override val codeKeys: String = delegate.codeKeys
        override val allowLongCodeSynthesis: Boolean = delegate.allowLongCodeSynthesis

        override fun isCodeChar(c: Char): Boolean = delegate.isCodeChar(c)
        override fun isCodeString(input: String): Boolean = delegate.isCodeString(input)
        override fun keyLetters(c: Char): String = delegate.keyLetters(c)
        override fun codeOf(syllable: String): String = delegate.codeOf(syllable)
        override fun initialUnit(syllable: String): String = delegate.initialUnit(syllable)
        override fun keyInitialUnits(codeChar: Char, isLast: Boolean): List<String> =
            delegate.keyInitialUnits(codeChar, isLast)
        override fun isKnownSyllable(syllable: String): Boolean = delegate.isKnownSyllable(syllable)
        override fun exactSyllables(code: String): List<String> = delegate.exactSyllables(code)
        override fun syllablesCompletingPrefix(pending: String): List<String> =
            delegate.syllablesCompletingPrefix(pending)
        override fun syllablesByInitials(initials: List<String>): List<String> =
            delegate.syllablesByInitials(initials)
        override fun isSuffixOnlySyllable(syllable: String): Boolean = delegate.isSuffixOnlySyllable(syllable)
        override fun isSpellingAlias(a: String, b: String): Boolean = delegate.isSpellingAlias(a, b)
        override fun allowsAbbrevInitial(letter: Char): Boolean = delegate.allowsAbbrevInitial(letter)
        override fun hasFullSyllable(code: String): Boolean = delegate.hasFullSyllable(code)
        override fun decodeSpans(code: String): List<Pair<String, String>>? = delegate.decodeSpans(code)
        override fun resolveExactCodeLength(reading: String, effectiveCode: String): Int? =
            delegate.resolveExactCodeLength(reading, effectiveCode)
        override fun rewritePreedit(
            raw: String,
            firstText: String?,
            firstComment: String?,
            rawInput: String,
        ): String? = delegate.rewritePreedit(raw, firstText, firstComment, rawInput)
        override fun fallbackLetter(codeChar: Char): String = delegate.fallbackLetter(codeChar)
    }

    companion object {
        /** 當前活躍的多鍵方案配置（由 TextInputManager 按鍵盤類型與 schema 自動切換）。 */
        @Volatile
        var active: MultiKeyProfile = SchemaDriven(id = "schema:12key")

        private val schemaDrivenCache = java.util.concurrent.ConcurrentHashMap<String, SchemaDriven>()
        private val dynamicCache = java.util.concurrent.ConcurrentHashMap<String, Dynamic>()

        @Volatile
        internal var syllableSortModeOverrideForTest: String? = null

        internal fun currentSyllableSortMode(): String =
            syllableSortModeOverrideForTest ?: runCatching {
                com.hazukieq.hkrime.data.AppPrefs.defaultInstance().keyboard.leftRailSyllableSort
            }.getOrDefault("weight")

        /** 獲取並緩存純 Schema 驅動的統一多鍵配置（9 鍵 / 12 鍵 / 任意 N 鍵共用）。 */
        fun forSchemaDriven(layoutId: String): SchemaDriven {
            val key = layoutId.ifBlank { "multikey" }
            return schemaDrivenCache.getOrPut(key) { SchemaDriven(id = "schema:$key") }
        }

        /** 根據主題 YAML 鍵盤按鍵的 `atoms` 列表構建並緩存動態 N 鍵配置（如 14 鍵 / 16 鍵 / 18 鍵）。 */
        fun forDynamicKeyboard(
            keyboardId: String,
            atomSets: List<List<String>>,
            multigraphInitials: List<String> = emptyList(),
        ): Dynamic {
            val cacheKey = keyboardId + "|" + atomSets.joinToString(";") { it.joinToString(",") } +
                "|" + multigraphInitials.joinToString(",")
            return dynamicCache.getOrPut(cacheKey) {
                Dynamic(
                    id = "dynamic:$keyboardId",
                    atomSets = atomSets,
                    multigraphInitials = multigraphInitials,
                )
            }
        }
    }
}
