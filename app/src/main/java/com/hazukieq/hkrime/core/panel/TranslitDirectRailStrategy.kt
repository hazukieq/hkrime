package com.hazukieq.hkrime.core.panel

/**
 * 轉寫直出方案（`[transliteration]`，如日語 26 鍵羅馬音 / 12 鍵 Flick）形態 A 展開面板左欄策略：
 * - 全部：完整流式網格（整句 → 前綴文節 → 同音詞 → 假名兜底）
 * - ひらがな / カタカナ / 英数：按字種純過濾展示，零硬編碼引擎打分
 */
internal object TranslitDirectRailStrategy : DirectRailStrategy {

    override fun buildGroups(ctx: DirectRailContext): List<SyllableGroup> {
        val items = ctx.displayFlat
        if (items.isEmpty()) return emptyList()

        val groups = ArrayList<SyllableGroup>(4)
        groups.add(
            SyllableGroup(
                reading = "全部",
                syllables = emptyList(),
                items = items,
                segment = 0,
            ),
        )

        val hiragana = items.filter { isPureHiragana(it.text) }
        if (hiragana.isNotEmpty()) {
            groups.add(
                SyllableGroup(
                    reading = "平仮名",
                    syllables = listOf("平仮名"),
                    items = hiragana,
                    segment = 0,
                ),
            )
        }

        val katakana = items.filter { isPureKatakana(it.text) }
        if (katakana.isNotEmpty()) {
            groups.add(
                SyllableGroup(
                    reading = "片仮名",
                    syllables = listOf("片仮名"),
                    items = katakana,
                    segment = 0,
                ),
            )
        }

        val latin = items.filter { isPureAscii(it.text) }
        if (latin.isNotEmpty()) {
            groups.add(
                SyllableGroup(
                    reading = "英数",
                    syllables = listOf("英数"),
                    items = latin,
                    segment = 0,
                ),
            )
        }
        return groups
    }

    private fun isPureHiragana(text: String): Boolean =
        text.isNotEmpty() && text.all { ch -> ch in '\u3041'..'\u3096' || ch == 'ー' }

    private fun isPureKatakana(text: String): Boolean =
        text.isNotEmpty() && text.all { ch -> ch in '\u30A1'..'\u30F6' || ch == 'ー' }

    private fun isPureAscii(text: String): Boolean =
        text.isNotEmpty() && text.all { ch -> ch.code in 0x21..0x7E }
}
