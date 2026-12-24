package com.hazukieq.hkrime.core.twelvekey

import com.hazukieq.hkrime.core.multikey.PreeditPresentation
import com.hazukieq.hkrime.core.panel.CandidateItem
import com.hazukieq.hkrime.core.panel.SyllableGroup
import com.hazukieq.hkrime.core.panel.TwelveKeySnapshot

import org.junit.Assert.*
import org.junit.BeforeClass
import org.junit.Test

class PreeditPresentationTest {
    companion object {
        @JvmStatic @BeforeClass fun load() { OfflineDictionary.load() }
    }
    private fun frame(code: String, text: String, reading: String, raw: String = code + "\u2038") =
        TwelveKeySnapshot(code, 0, code, emptyList(), null,
            barEntries = listOf(CandidateItem(text, reading, 0)), previewText = text, inlineText = text,
            rawPreedit = raw, contextKey = code)

    @Test fun panelOpeningDoesNotChangeDisplayedPreeditOrSelectedPrefix() {
        val bar = frame("i4", "哥", "go")
        assertTrue(PreeditPresentation.publish(bar, "太"))
        assertEquals("太go", PreeditPresentation.render("i4\u2038", "i4", "好", "hau"))
        assertFalse(PreeditPresentation.publish(bar.copy(groups = listOf(
            SyllableGroup("go", listOf("go"), bar.barItems))), "太"))
        assertEquals("太哥", PreeditPresentation.preview("i4\u2038", "i4"))
    }

    @Test fun stalePreferredCommentCannotRenderDifferentInputOrNativeSelection() {
        PreeditPresentation.publish(frame("9ai", "太", "tai"), "")
        assertEquals("go", PreeditPresentation.render("i4\u2038", "i4", "哥", "go"))
        // 即使原碼不變，原生選中前綴/分段已不同，也不能用舊首候選。
        assertEquals("太go", PreeditPresentation.render("太i4\u2038", "9ai", "哥", "go"))
    }

    @Test fun pendingSurvivesEmptyRawFrameButCancelClearsIt() {
        PreeditPresentation.invalidate("太")
        assertEquals("太", PreeditPresentation.render("\u2038", ""))
        assertEquals("太", PreeditPresentation.render(null, ""))
        PreeditPresentation.invalidate("")
        assertNull(PreeditPresentation.render(null, ""))
    }

    @Test fun preferredFrameIsPublishedAtomicallyAndInvalidatedBeforeNewKeys() {
        PreeditPresentation.publish(frame("i4", "哥", "go"), "太")
        PreeditPresentation.invalidate("太")
        assertEquals("太ho", PreeditPresentation.render("i4\u2038", "i4", "和", "ho"))
        assertTrue(PreeditPresentation.preview("8i\u2038", "8i").startsWith("太"))
    }

    @Test fun tokenBindingsAlignNgFinalWithoutCorruptingTrailingNzin() {
        val prev = com.hazukieq.hkrime.core.twelvekey.TwelveKeyPreedit.tokenBindingsSnapshot()
        try {
            // 模擬真實 12 鍵 token 綁定：C=[ng], A=[a,b,c], D=[g,h,i], B=[d,e,f], E=[z], F=[u,v], G=[m,n,o], H=[q,t], I=[nz]
            com.hazukieq.hkrime.core.twelvekey.TwelveKeyPreedit.updateTokenBindings(
                mapOf(
                    'A' to listOf("a", "b", "c"),
                    'B' to listOf("d", "e", "f"),
                    'C' to listOf("ng"),
                    'D' to listOf("g", "h", "i"),
                    'E' to listOf("z"),
                    'F' to listOf("u", "v"),
                    'G' to listOf("m", "n", "o"),
                    'H' to listOf("q", "t"),
                    'I' to listOf("nz"),
                ),
            )
            // zung 用 4 鍵 z+u+n+g（EFGD）輸入，尾音節 nzin 不得因 zung 對齊斷裂而退化成 nzim
            val code4KeyNg = "CADBEFGDDBHIDG"
            val rendered4 = com.hazukieq.hkrime.core.twelvekey.TwelveKeyPreedit.rewrite(
                preedit = "nga he zung get nzin\u2038",
                hint = "我系中国人",
                preferred = "nga he zung get nzin",
                rawInput = code4KeyNg,
            )
            assertEquals("nga he zung get nzin", rendered4)

            // 左列聲母鍵（nz/ng/th）只允許做聲母，嚴禁作韻尾：
            // 1) codeOf("zung") 必須是 4 鍵 EFGD（z+u+n+g），不能把 -ng 壓成聲母鍵 C
            assertEquals("EFGD", com.hazukieq.hkrime.core.twelvekey.TwelveKeyPreedit.codeOf("zung"))
            // 2) codeOf("ngong") 聲母 ng 用 C，韻尾 -ng 必須用 G+D（n+g）
            assertEquals("CGGD", com.hazukieq.hkrime.core.twelvekey.TwelveKeyPreedit.codeOf("ngong"))
            // 3) z+u+ng（EFC）不允許解碼成單音節 zung
            assertFalse(com.hazukieq.hkrime.core.twelvekey.TwelveKeyPreedit.exactSyllables("EFC").contains("zung"))
            assertTrue(com.hazukieq.hkrime.core.twelvekey.TwelveKeyPreedit.exactSyllables("EFGD").contains("zung"))
        } finally {
            com.hazukieq.hkrime.core.twelvekey.TwelveKeyPreedit.updateTokenBindings(prev)
        }
    }

    @Test fun undoPhoneticFromCachedSnapshotRendersRestoredPreeditDespiteStaleEngineRaw() {
        val prev = com.hazukieq.hkrime.core.twelvekey.TwelveKeyPreedit.tokenBindingsSnapshot()
        try {
            com.hazukieq.hkrime.core.twelvekey.TwelveKeyPreedit.updateTokenBindings(
                mapOf(
                    'A' to listOf("m", "n", "o"),
                    'B' to listOf("g", "h", "i"),
                    'C' to listOf("a", "b", "c"),
                    'D' to listOf("t", "u", "v"),
                ),
            )
            // 模擬 ni hau（ABBC D）先確認 m 變成 m giau，再按退格命中緩存快照 ni hau，
            // 但此時後台引擎尚未完成 flush，傳入的 raw / engineComment 仍為過期的 "m giau"。
            val cachedNiHau = frame(code = "ABBCD", text = "你好", reading = "ni hau", raw = "ni hau")
            assertTrue(PreeditPresentation.publish(cachedNiHau, ""))
            assertEquals(
                "ni hau",
                PreeditPresentation.render(
                    raw = "m giau",
                    input = "ABBCD",
                    engineText = "唔教",
                    engineComment = "m giau",
                ),
            )
            // 同理：未命中緩存時，撤銷確認（約束放寬）不得用舊約束子集 m giau 冒充放寬後的樂觀快照。
            val confirmedM = TwelveKeySnapshot(
                input = "ABBCD",
                consumedEnd = 0,
                remaining = "ABBCD",
                groups = emptyList(),
                fallback = null,
                barEntries = listOf(CandidateItem("唔教", "m giau", 0)),
                recommend = listOf(CandidateItem("唔教", "m giau", 0)),
                previewText = "唔教",
                inlineText = "唔教",
                rawPreedit = "m giau",
                contextKey = "ABBCD",
                phonetics = listOf(com.hazukieq.hkrime.core.multikey.PhoneticSelection("m", "A", false)),
            )
            assertNull(TwelveKeySnapshotBuilder.optimisticPhonetic(confirmedM, "ABBCD", emptyList()))
            assertNull(
                com.hazukieq.hkrime.core.multikey.MultiKeySnapshotBuilder.optimisticPhonetic(
                    confirmedM,
                    "ABBCD",
                    emptyList(),
                ),
            )
        } finally {
            PreeditPresentation.invalidate("")
            com.hazukieq.hkrime.core.twelvekey.TwelveKeyPreedit.updateTokenBindings(prev)
        }
    }

    @Test fun nineKeyUndoPhoneticRendersRestoredPreeditDespiteStaleEngineRaw() {
        val prevProfile = com.hazukieq.hkrime.core.multikey.MultiKeyProfile.active
        try {
            com.hazukieq.hkrime.core.multikey.MultiKeyProfile.active =
                com.hazukieq.hkrime.core.multikey.MultiKeyProfile.Mandarin9Key
            val cachedNiHao = frame(code = "64426", text = "你好", reading = "ni hao", raw = "ni hao")
            assertTrue(PreeditPresentation.publish(cachedNiHao, ""))
            assertEquals(
                "ni hao",
                PreeditPresentation.render(
                    raw = "mi gao",
                    input = "64426",
                    engineText = "米糕",
                    engineComment = "mi gao",
                ),
            )
        } finally {
            PreeditPresentation.invalidate("")
            com.hazukieq.hkrime.core.multikey.MultiKeyProfile.active = prevProfile
        }
    }

    @Test fun nineKeyRendersFullPreeditOnFreshFrameAndEmptyFirstKeyRaw() {
        val prevProfile = com.hazukieq.hkrime.core.multikey.MultiKeyProfile.active
        try {
            com.hazukieq.hkrime.core.multikey.MultiKeyProfile.active =
                com.hazukieq.hkrime.core.multikey.MultiKeyProfile.Mandarin9Key
            // 首鍵：mContext 尚未刷新（raw=""），已發布快照 rawPreedit="f" 必須正常渲染，不得返回 null
            val firstKey = frame(code = "3", text = "发", reading = "fa", raw = "f")
            assertTrue(PreeditPresentation.publish(firstKey, ""))
            assertEquals("f", PreeditPresentation.render(raw = "", input = "3"))

            // 第 4 鍵 fang/dang（3264）：即使傳入滯後一鍵的 raw="fan"，也必須以新鮮快照渲染出 "fang" 而非截成 "fan"
            val fourthKey = frame(code = "3264", text = "放", reading = "fang", raw = "fang")
            assertTrue(PreeditPresentation.publish(fourthKey, ""))
            assertEquals(
                "fang",
                PreeditPresentation.render(
                    raw = "fan",
                    input = "3264",
                    engineText = "反",
                    engineComment = "fan",
                ),
            )

            // 多音節 9 鍵（图片中）：不得滯後一鍵顯示 "tu pian yi mo"
            val multiSyl = frame(
                code = "88742694664",
                text = "图片中",
                reading = "tu pian zhong",
                raw = "tu pian zhong",
            )
            assertTrue(PreeditPresentation.publish(multiSyl, ""))
            assertEquals(
                "tu pian zhong",
                PreeditPresentation.render(
                    raw = "tu pian yi mo",
                    input = "88742694664",
                    engineText = "图片一模",
                    engineComment = "tu pian yi mo",
                ),
            )

            // 9 鍵分詞符 '：末尾分詞與詞中分詞都必須在 preedit 中保留 '
            val trailingDelim = frame(code = "64'", text = "你", reading = "ni", raw = "ni")
            assertTrue(PreeditPresentation.publish(trailingDelim, ""))
            assertEquals("ni'", PreeditPresentation.render(raw = "ni", input = "64'"))

            val midDelim = frame(code = "64'426", text = "你好", reading = "ni hao", raw = "ni hao")
            assertTrue(PreeditPresentation.publish(midDelim, ""))
            assertEquals("ni'hao", PreeditPresentation.render(raw = "ni hao", input = "64'426"))
        } finally {
            PreeditPresentation.invalidate("")
            com.hazukieq.hkrime.core.multikey.MultiKeyProfile.active = prevProfile
        }
    }
}
