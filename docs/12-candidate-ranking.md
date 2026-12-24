# 候选排序规则

排序纯函数在 `core/panel/CandidateRanking.kt`（提供 `preferCompleteFirst`、`containsCjk`、`isWordLike`、`isSingleCjkChar`、`rankBar`、`fullBarOrder`、`groupCandidates`）；
推荐编排在 `core/panel/RecommendationLayer.kt`；核心解码与前缀装配在 `../../hkrime-core/src/decoder/`（`viterbi.cc`、`sentence_prefix.cc`、`candidate_assembler.cc`）；
客语 12 键左列展示折叠在 `core/twelvekey/HakkaDisplayFold.kt`；音节/字频与离线字典在 `core/twelvekey/TwelveKeyPreedit.kt`。

## 核心引擎排序与前缀装配（`hkrime-core`）

1. **统一评分空间（`ScoreBreakdown`）**：词典先验 `static_lp`、KenLM `lm_lp`、贝叶斯用户词库与 Bigram `user_delta`、通道惩罚 `channel_lp`、切分先验 `seg_prior` 与可选端侧神经精排 `neural_lp` 统一汇总排序。
2. **128-bit Viterbi 真实词边界追踪**：`BeamState` / `DecodedCandidate` 用 `word_boundary_lo` / `word_boundary_hi` 记录实际词边界，前缀采集严格要求 `HasWordBoundary(pos)`，彻底杜绝用字符串前缀把多字词拦腰截断（如 `重编 | 安装` 绝不拆出 `重编安`）。
3. **统一概率前缀效用函数 $U(p_i)$ 与 Top-1/Top-2 对称切分**：
   - 在扣除 `neural_lp` 后的同一 DP 空间内，综合纯度增益 $\Delta\bar{s}_i$、前向置信度悬崖、Beam 分叉后验质量 $B_i$、尾部劣化惩罚与松散单字碎片惩罚，且要求 $U(p_i) > 0$（宁缺毋滥）。
   - 当首页存在竞争力的 Top-2 整句且与 Top-1 前段分叉（如 `影自银铃` 与 `影之银铃`）时，对称提取 Top-2 的 1 个去重前缀（`影自`、`影之`）。
4. **置信度门控首页整句预算**：低置信度碎片拼接（均值 `< -22/syl`）严格封顶 2 条让位给干净前缀与首段字词；高置信度整句在后验门限内开放至多 3 条，保障 Top-5 召回。

## 固定候选条（Android 前端）

```text
前 64 条引擎候选，保留全局 index（由 hkrime-core + KenLM + UserLexicon HKUD v3 + 可选端侧神经精排排定）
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
| `UserLexicon`（`userdb/*.hkudb`，HKUD v3） | Bayesian Dirichlet-Multinomial 惰性指数衰减用户词频、造词与 Bigram 转移；单音节单字禁用被动 `DemoteSkipped` 降权以防 `是/时` 跳动，保留显式 `Shift+Delete` 删词 |
| `NeuralLmEngine`（`models/hkrime_bilingual_lm.bin`） | 可选端侧 INT8 GRU / 量化 Transformer + 128 槽持久化 Continuous Cache（`userdb/neural_cache.bin`） |
| `hakka_char_freq` / `hakka_char_rank` | 客语离线单字表兜底与首段补字通用字频 |

## 展开面板分组与推荐

- 左列由 `confirmGroups`（待确认码前缀完整音节 + 下一键首拼单元）与固定在首位的推荐组构成；客语 12 键展示层经 `foldGroupsForDisplay()` 折叠，保证本音节单字排在折入词之前，推荐组不折叠。
- 右列推荐由 `RecommendationLayer` 统一编排，单字上限 32 个且不改变候选条顺序。

细节见 [17](17-candidate-panel.md) 与 [21](21-recommendation-architecture.md)。修改后运行 `ctest`（`hkrime-core` 101 项）与 `./gradlew :app:testDebugUnitTest`（314 项）。
