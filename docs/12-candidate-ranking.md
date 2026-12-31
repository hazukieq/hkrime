# 候选排序规则

排序纯函数在 `core/panel/CandidateRanking.kt`（提供 `preferCompleteFirst`、`containsCjk`、`isWordLike`、`isSingleCjkChar`、`rankBar`、`fullBarOrder`、`groupCandidates`）；
推荐编排在 `core/panel/RecommendationLayer.kt`（纯薄适配层，零引擎打分）；核心解码与策略装配在 `../../hkrime-core/src/decoder/`（`decoding_policy.h`、`personalization.h`、`viterbi.cc`、`sentence_prefix.cc`、`candidate_assembler.cc`、`transliterator.cc`）；
客语 12 键左列展示折叠在 `core/twelvekey/HakkaDisplayFold.kt`；音节/字频与离线字典在 `core/twelvekey/TwelveKeyPreedit.kt`。

## 核心引擎排序与策略装配（`hkrime-core`）

1. **统一评分空间（`ScoreBreakdown`）与正交策略层（`decoding_policy.h`）**：词典先验 `static_lp`、KenLM `lm_lp`、单点贝叶斯个性化融合 `user_delta`（`personalization.h`）、通道惩罚 `channel_lp`、切分先验 `seg_prior` 与可选端侧神经精排 `neural_lp` 统一汇总排序。
   - **输入清晰度正交轴（`InputClarityState`）**：显式区分 `kDirectClear`（26 键/双拼/转写）、`kMultiKeyFuzzy`（非 26 键未确认态，严格限额简拼/混拼且全码整词优先）与 `kMultiKeyConfirmed`（音节推进确认态，有限窗口开放并保留高置信度后验门控）。
   - **组合与组句分层（`CompositionTier`）**：严格区分 `kShortCombination`（2–3 音节）、`kMediumCombination`（4 音节）、`kSentence`（5–8 音节）与 **`kUltraLongSentence`（≥ 9 音节，26 键与非 26 键统一仅保留 1 条最高置信度整句槽位 Slot = 1）**。
2. **128-bit Viterbi 真实词边界追踪**：`BeamState` / `DecodedCandidate` 用 `word_boundary_lo` / `word_boundary_hi` 记录实际词边界，前缀采集严格要求 `HasWordBoundary(pos)`，彻底杜绝用字符串前缀把多字词拦腰截断（如 `重编 | 安装` 绝不拆出 `重编安`）。
3. **统一概率前缀效用函数 $U(p_i)$ 与 Top-1/Top-2 对称切分**：
   - 在扣除 `neural_lp` 后的同一 DP 空间内，综合纯度增益 $\Delta\bar{s}_i$、前向置信度悬崖、Beam 分叉后验质量 $B_i$、尾部劣化惩罚与松散单字碎片惩罚，且要求 $U(p_i) > 0$（宁缺毋滥）。
   - 当首页存在竞争力的 Top-2 整句且与 Top-1 前段分叉（如 `影自银铃` 与 `影之银铃`）时，对称提取 Top-2 的 1 个去重前缀（`影自`、`影之`）。
4. **单点贝叶斯个性化融合（`ApplyPersonalizationFusion`）**：显式区分 `kStaticEntry`、`kGlobalComposition` 与 `kUserOovOnly`，确保带全局语言学支撑的用户句在长期衰减后单调收敛回全局基础分（绝不被误判为 OOV 倒扣）。

## 固定候选条（Android 前端）

```text
前 64 条引擎候选，保留全局 index（由 hkrime-core + KenLM + UserLexicon HKUD v5 + 可选端侧神经精排排定）
→ 绑定实际原码跨度；有完整匹配时，仅将其中排序最前的一项移到首位（preferCompleteFirst）
→ fullBarOrder 按文字去重并保序
→ 过滤空文字，截断至 BAR_ITEMS = 48（首屏 12）
→ 多音节码且条内缺单字时，在条尾补入最多 4 个第一待选段单字（withFirstSegmentChars）
```

首位优先取已证实覆盖全部剩余原码的候选；匹配候选内部仍按引擎顺序竞争。
使用绑定的 `InputCodeSpan.code/end` 判定，不从显示拼音、文字长度或音节数推断。
面板枚举全量时，候选条仍从相同 64 条窗口单独计算，保证开关面板不改变前 12 项与预览首选。
空格首选与 `previewText` 使用同一 `barEntries`。

## 学习与字频

用户造词、常用字词频率与上下文转移学习均归属 `hkrime-core` 与端侧神经模型：

| 来源 | 用途 |
|---|---|
| `UserLexicon`（`userdb/*.hkudb`，**HKUD v5**） | Bayesian Dirichlet-Multinomial 惰性指数衰减用户词频、造词与 Bigram 转移；独立 `SuppressionTable`（区分被动滞回降权 `kDemoted` 与显式删词 `kDeleted`）、有界 LRU（20,000 词条 / 20,000 Bigram / 4,096 抑制项）与整笔提交原子撤销事务；单字首击维持 `1x` + 零降权（`SL-01` 防误触），第 2 次及以上明确纠错触发 `2.0x` 提速与滞回降权（不兼容旧版 v1–v4，升级统一使用 `tools/migrate_hkudb_v5.py`） |
| `NeuralLmEngine`（`models/zh-hans_tlm.bin`） | 可选端侧 INT8 GRU / 量化 Transformer 只读精排，个人学习由 HKUD v5 管理，见 [23](23-personalization-architecture.md) |
| `hakka_char_freq` / `hakka_char_rank` | 客语离线单字表兜底与首段补字通用字频 |

## 展开面板分组与推荐

- 左列由 `confirmGroups`（待确认码前缀完整音节 + 下一键首拼单元）与固定在首位的推荐组构成；客语 12 键展示层经 `foldGroupsForDisplay()` 折叠，保证本音节单字排在折入词之前，推荐组不折叠。
- 通用转写方案（`[transliteration]`，如日语 26 键罗马音）采用形态 A 左栏（`全部 / 平仮名 / 片仮名 / 英数`）纯字种过滤。
- 右列推荐由 `RecommendationLayer` 统一编排，单字上限 32 个且不改变候选条顺序。

细节见 [17](17-candidate-panel.md) 与 [21](21-recommendation-architecture.md)。修改后运行 `ctest`（`hkrime-core` 157 项）与 `./gradlew :app:testDebugUnitTest`（305 项）。
