# 23 · 统一自学习与个性化架构规范（Google Architecture）

> **适用范围**：`hkrime-core` 核心引擎及全端（Android `hkrime`、Linux `hkrime-ibus`、Windows TSF）。  
> **历史基线提交**：`hkrime-core` `eda51bf`（159/159 CTest 通过，SL-01 ~ SL-21 全部落地）。

---

## 一、设计哲学：严格对齐 Google IME 架构

本项目参考 Google 输入法的公开设计，采用以下三项约束。下文的公式、系数和测试阈值由 hkrime 定义。

1. **全局语言模型严格只读（Read-Only Global Linguistic Layer）**
   - 静态词典（`HkDictReader`）、统计文法模型（`KenLmModel`）与端侧神经语言模型（`NeuralLmEngine` / TLM）均为**纯只读全局分布 $P_{\text{global}}(c)$**。
   - 引擎与会话层**严禁**向神经模型写入可变偏置（不再加载/生成 `neural_cache*.bin`，不再调用 `nlm->RecordCommit` / `nlm->RecordCorrection`），杜绝“永不衰减、Undo 无法回滚”的隐形幽灵偏置。
2. **个性化唯一真源（Single Source of Truth: `.hkudb` v5）**
   - 所有用户历史证据——正向词频、上下文 Bigram、负反馈降权/硬删除、原子撤回事务与隐私模式隔离——**100% 统一归口于 `UserLexicon`（`userdb/<schema>.hkudb`，HKUD v5 二进制格式）**。
3. **单点贝叶斯后验融合（Single-Point Bayesian Posterior Mixture）**
   - 全引擎**所有**候选生成与展示路径（全跨度整句、前缀词/前缀单字、句前缀、展开面板单字、形码/码表）均统一在 `hkrime-core/src/decoder/personalization.h` 完成概率后验融合，**严禁任何模块私自手写 Dirichlet / BigramBonus 旁路加分**。

---

## 二、端到端数据流与分层架构

```mermaid
flowchart TD
    A["按键流 (26键 / 双拼 / 多键 / 码表)"] --> B["SyllableGraph 音节切分与模糊展开"]
    B --> C["WordLattice 词图构建 (静态词典 + 用户词召回 + 临时 Beam 保护)"]
    C --> D["Viterbi Beam N-best 解码"]
    D --> E["重置临时 DP user_delta → 纯全局基线分"]
    E --> F["只读全局语言模型打分 (Dict + KenLM + Read-Only Neural LM)"]
    F --> G["单点贝叶斯后验融合 (personalization.h)"]
    U[("UserLexicon (.hkudb v5)\n正向词条 · Bigram · SuppressionTable")] --> G
    G --> H["CandidateAssembler 组装候选 (全跨度 + pos0_edges 分组融合)"]
    H --> I["前端展示 (Android / IBus / TSF 零打分纯呈现)"]
    I --> J{"用户交互反馈"}
    J -->|"选词上屏"| K["RecordCommit / RecordSelection (内存事务，Flush 持久化)"]
    J -->|"跳过首位选词"| L["DemoteSkipped (用户顶置单字冷却 / 多音节词滞回降权)"]
    J -->|"Shift+Delete / 长按删除"| M["DeleteCandidate (-12.0 硬抑制)"]
    J -->|"退格撤回 (Undo)"| N["UndoLastCommit (原子回滚主词/分词/Bigram/降权/上下文)"]
    K --> U
    L --> U
    M --> U
    N --> U
```

---

## 三、贝叶斯后验融合数学模型

核心原语位于 [personalization.h](../../hkrime-core/src/decoder/personalization.h)，包含两个同源入口：
- `ApplyPersonalizationFusion(std::vector<DecodedCandidate>&, const ScoringConfig&)`：用于 `viterbi.cc` 全跨度候选与 `candidate_assembler.cc` 的 `pos0_edges` 前缀分组。
- `ApplyBayesianPosteriorMixtureToMatches(std::vector<DictMatch>&, ...)`：用于 `input_session.cc` 展开面板单字列表（`QuerySyllableChars`）与码表候选（`Paradigm::kTable`）。

### 1. 混合后验公式

对同一竞争集合（相同输入跨度或相同读音）中的候选 $c$：

1. **只读全局后验**（仅在具备全局语言学支撑的候选上做 LogSumExp 归一化，纯 OOV 不污染归一化常数 $\log Z$）：
   $$S_{\text{global}}(c) = \text{static\_lp} + \text{lm\_lp} + \text{channel\_lp} + \text{seg\_prior} + \text{neural\_lp} + \lambda_{\text{usr}} \cdot \text{neg\_penalty}(c)$$
   $$\log P_{\text{global}}(c) = S_{\text{global}}(c) - \log Z$$

2. **个人历史后验**（仅对非简拼竞争胜出者生效，精确全码存在时简拼条目不获取后验质量）：
   $$u(c) = \max(0, \text{user\_eff}(c)) + \max(0, \text{bigram\_eff}(c)), \qquad U = \sum_i u(c_i)$$
   $$\log P_{\text{user}}(c) = \log u(c) - \log U$$

3. **Dirichlet-Bayesian 融合权重 $\alpha$ 与最终得分**：
   $$n_{\text{eff}} = \lambda_{\text{usr}} \cdot U, \qquad \alpha = \frac{n_{\text{eff}}}{n_{\text{eff}} + \kappa}$$
   $$P_{\text{final}}(c) = \begin{cases} \alpha \cdot P_{\text{user}}(c), & c \in \text{Pure OOV} \\ (1 - \alpha) \cdot P_{\text{global}}(c) + \alpha \cdot P_{\text{user}}(c), & \text{otherwise} \end{cases}$$
   $$S_{\text{final}}(c) = \log Z + \log P_{\text{final}}(c)$$

### 2. 分场景先验强度 $\kappa$（锚定 `cfg.alpha_dirichlet = 2.0`）

| 竞争主导候选类型 | $\kappa$ 取值 | 默认值 | 设计意图与收敛特性 |
|---|---|---|---|
| 同上下文 Bigram（`bigram_eff > 0`） | `0.60 × alpha` | `1.2` | 同前文下 1 次明确纠错即可快速召回，不污染其他上下文 |
| 非静态用户造词（无静态整词竞争） | `0.25 × alpha` | `0.5` | 相对动态拼句快速上浮，通常 2 次提交收敛至首位（`oov_commits_to_top1 = 2`） |
| 非静态用户造词（与静态整词竞争） | `0.90 × alpha` | `1.8` | 防止 1 次误选覆盖静态高频词，2~3 次稳定收敛 |
| 静态多音节词 / 码表词条 | `1.10 × alpha` | `2.2` | 严格满足 SL-01 单次防劫持，$\le 4$ 次稳定收敛 |
| 无上下文单字（`is_char` / `QuerySyllableChars`） | `1.80 × alpha` | `3.6` | 同音单字碰撞极高（30~80 字/音节）：1 次误点绝不劫持高位默认字，2 次有意选字顺畅上浮，被跳过 1~2 次即迅速让位 |

### 3. 单次误选保护

对非简拼静态竞争项取未受抑制的最高词频。若候选静态词频不超过该值的 1/100，无正向上下文证据，且有效词频仍在首次权重范围内（单字 ≤ 1，词条 ≤ 2），限制其个人证据。令 $g$ 为当前全局后验最高概率与该候选全局概率之差。当 $g>0$ 时使用

$$u'=\min(u,0.95\,\kappa g/\lambda_{usr})$$

以修正后的质量重新计算 $U$ 和混合权重。该限制为原首位保留 5% 的概率差。词频比在上下文打分前计算，概率差在打分后计算。前文改变时 KenLM 本身可能改变首选，因此冷启动比较要固定前文。重复纠错和同上下文 Bigram 仍按各自的学习规则处理。单字超出初始词图窗口时，按音节和文本查回静态概率，不能把窗口外的已收录字当作 OOV。

### 4. 融合边界

1. **冷启动零扰动**：当 $U = 0$ 时直接返回纯全局分 $+\ \lambda_{\text{usr}} \cdot \text{neg\_penalty}$，零浮点漂移。
2. **衰减回归**：所有个人正向证据同时趋于零时，有全局支撑的候选回到含负反馈的全局分。其他候选仍有证据时，无证据候选分数会因混合归一化降低，不能保证每个候选始终高于静态原分。
3. **纯 OOV 隔离**：存在全局竞争项时，具有用户证据的纯 OOV 候选仅使用用户概率。全部候选都缺少全局支撑时，保留回退分布。

---

## 四、单字与多音节词的差异化动力学

位于 [user_lexicon.cc](../../hkrime-core/src/dict/user_lexicon.cc) 与 [input_session.cc](../../hkrime-core/src/session/input_session.cc)：

| 维度 | 多音节词（人名/专有词/短语） | 单音节单字（高同音碰撞） |
|---|---|---|
| 衰减常数 $\tau$ | `tau_decay_commits = 300`（半衰期 ~208 次提交，长期词汇记忆） | `min(tau, 60)`（半衰期 ~42 次提交，短周期话题近因效应） |
| 有效计数上限 `dee` | 无硬上限（随提交累积与指数衰减自然平衡） | `kMaxSingleSyllableDee = 4.5`（读写/衰减/降权统一封顶，含历史遗留 `.hkudb`） |
| 跳过首位冷却（`DemoteSkipped`） | 立刻衰减 `dee × 0.35`，有效计数过低移入抑制表后累积 2-Skip Hysteresis（第 1 次跳过惩罚 `0.0`，第 2 次起 `-2.0 × (level - 1) × decay`） | **区分来源**：若首位是**用户顶置单字**（`EffectiveCount >= 0.5`），跳过改选**任意其他同音字**均立刻冷却 `dee × 0.35`；若首位是**静态默认字**，仅在所选字二次有意选词时触发，严守 SL-01 防劫持 |
| `SuppressionTable` 被动惩罚 | 第 2 次连续跳过起生效 | 被动跳过恒为 `0.0`（防止 #1/#2 同音字乒乓抖动）；显式 `DeleteCandidate` 恒为 `-12.0` 硬抑制 |
| 二次纠错加权（`entry_weight`） | 无上下文多字词 `2.0x`；有上下文优先给 Bigram `2x` | 单字首次 `1.0x`（守 SL-01）；二次有意选字（`EffectiveCount >= 0.5`）无论有无上下文均给 `2.0x`（受 `4.5` 上限封顶） |

---

## 五、全引擎 5 条候选路径零旁路收口总表

| # | 路径 | 所在文件 | 融合入口 | 先验 $\kappa$ | 约束说明 |
|---|---|---|---|---|---|
| 1 | 全跨度整句 / 整词 / 独立单字 | [viterbi.cc](../../hkrime-core/src/decoder/viterbi.cc) | `ApplyPersonalizationFusion` | 按主导候选自动匹配 | DP 结束后先清零临时 `user_delta`，再只读神经精排，最后单点融合 |
| 2 | 前缀词 & 前缀单字（`pos0_edges`） | [candidate_assembler.cc](../../hkrime-core/src/decoder/candidate_assembler.cc) | `ApplyPersonalizationFusion` | 按 `edge.end` 分组自动匹配 | 彻底删除旧 `we.user_delta + BigramBonus` 旁路，与全跨度完全同口径 |
| 3 | 长句逃逸槽位句前缀 | [viterbi.cc](../../hkrime-core/src/decoder/viterbi.cc) | 剥离临时 `user_delta` | 纯全局 + 负反馈 | 禁止 DP 临时 `we.user_delta + bg` 泄漏到前缀槽位 |
| 4 | 展开面板单字列表（`QuerySyllableChars`） | [input_session.cc](../../hkrime-core/src/session/input_session.cc) | `ApplyBayesianPosteriorMixtureToMatches` | `1.80 × alpha` | 面板补充同前文 Bigram。已发布快照中同读音单字保留引擎顺序，再追加窗口外单字。无有效快照时独立融合。 |
| 5 | 形码 / 码表方案（`Paradigm::kTable`） | [input_session.cc](../../hkrime-core/src/session/input_session.cc) | `ApplyBayesianPosteriorMixtureToMatches` | `1.10 × alpha` | 与音码静态词保持同一后验框架 |

> **关于 `word_lattice.cc` 中的 `we.user_delta`**：仅作为 Viterbi DP 内部防止高价值用户词被 Beam 剪枝淘汰的**临时存活提示**，可能影响保留的路径。整句、句前缀、混输 ASCII 前缀和直出候选均在输出前剥离临时加分。

---

## 六、持久化格式与原子事务（HKUD v5）

### 1. 二进制布局（`userdb/<schema>.hkudb`）

- **28 字节文件头**：小端依次为 `magic = "HKUD"` (u32)、`version = 5` (u32)、`tick` (u64)、`entries_count` (u32)、`bigram_count` (u32)、`suppression_count` (u32)。正向条目逐条写入，分组与总提交数在加载时重建。
- **三张独立表**：
  1. 正向读音分组表（`reading -> EntryNode{commits, dee, last_tick, text}`）
  2. 上下文 Bigram 表（`(prev_word, word) -> BigramNode{count, last_tick}`）
  3. 独立抑制表 `SuppressionTable`（`(reading, text) -> {kDemoted | kDeleted, level, last_tick}`）
- **完整性与原子落盘**：尾部附 CRC32 校验；写入通过 `AtomicFile`（临时文件 + `fsync` + 原子 `rename`）。旧版词库先备份，用工作区 `tools/migrate_hkudb_v5.py` 转换。

运行时限制活跃词条 20,000、Bigram 20,000、抑制记录 4,096。按有效权重、时间与抑制类型裁剪，容量上限指活跃记录数。跨设备合并先处理正向记录和抑制冲突，仍有显式删除记录的目标文本会清除本地入边并拒绝远端旧入边。二元表无读音维度，删除按目标文本生效。

### 2. 原子撤回与无痕隔离

每个提交事务有进程内唯一编号。共享词库仅保留最近一批可撤销操作。新事务替代旧事务后，旧会话的撤销请求返回失败。切换编辑器、方案或隐私状态使当前会话的旧编号失效。

Android 分段选择先在 `CompositionSession` 保存读音和跳过证据。编辑器返回成功后，单段可选原生候选，多段通过 `sessionRecordSelection` 按序写入并合并为一笔。原生直出从提交快照绑定编号，写入失败时尝试回滚。IME 撤销成功删除整笔文本后调用 `sessionUndoTransaction`。宿主独立修改文本或普通逐字删除不等价于整笔撤销。

- **原子撤回（`UndoLastCommit`）**：单次选词产生的全部变更（主词提交、分步选词的成分词、相邻 Bigram、子词自动提升、被跳过首位的 `DemoteSkipped` 及其 `SuppressionTable` 变更）打包在同一个 `pending_batch_` 事务中；3 秒宽限窗内显式撤回时整批原子回滚，并恢复 `preceding_text_` 与 `last_committed_word_`。
- **无痕模式（`HK_FLAG_PRIVATE_MODE`）**：开启后（含组字中途开启）对 `user_db` 严格只读跳过（不读个性化、不写提交、不写删除、不写撤回），确保零痕迹泄漏。

---

## 七、审计不变量与回归验证基线

以下场景由 `hkrime-core/tests/self_learning_audit_test.cc`（SL-01 ~ SL-21）与 `core_test.cc` 覆盖：

| 审计编号 | 验证不变量 |
|---|---|
| `SL-01` | 26 键与多键单次点击低频词/生僻字绝不劫持高位默认首位（`anti_hijack_rate = 0`） |
| `SL-02` / `SL-04` | 静态词 $\le 4$ 次、纯 OOV 词 2 次提交稳定收敛至首位（`oov_commits_to_top1 = 2`） |
| `SL-03` | 精确全码存在时简拼用户词永不劫持全码首位 |
| `SL-05` ~ `SL-07` / `SL-18` | 词条与 Bigram 指数衰减单调收敛，僵尸条目自动清理 |
| `SL-08` / `SL-15` / `SL-19` | 选词、分步选词、子词提升与跳过降权的整批原子撤回（`undo_recovery_rate = 1`） |
| `SL-09` / `SL-14` / `SL-16` | 显式删除 `-12.0` 硬抑制；多音节词 2-Skip Hysteresis；单字被动跳过不触发负惩罚乒乓 |
| `SL-10` | 无痕模式（含组字中途切换）零个性化曝光、零磁盘写入 |
| `SL-12` / `ModelLearningPolicy` | KenLM 与只读 Neural LM 共存零冲突，全局神经模型严格零 `neural_cache.bin` 生成 |
| `SL-20` | 高频连打单字（如「键」）在跳过改选其他同音字（如「见」「件」）后立刻冷却让位 |
| `SL-21` | 全跨度单字、展开面板 `QuerySyllableChars`、多音节前缀 `pos0_edges` 复用同一融合函数，已解码同读音单字优先复用快照顺序 |

**本轮新增回归**

- 核心覆盖高碰撞分布、窗口外单字、上下文单字、跨会话撤销、删除后合并、运行时容量和前端分段事务。Release 与 ASan/UBSan 各通过 165 项。三项旧 KenLM 用例需要额外提供历史 `hakka.klm`。
- Android `HkrimeDataTest.selectionTransactionAndRareFirstPick` 使用 APK 词库与评分配置核对上下文一致性、跨编辑器单次误选、事务编号与无痕隔离。

**当前验收入口**

在 hkrime-validation 执行 `python3 gate.py selftest matrix`。core 核对 28 项自学习审计，matrix 以隐私模式执行 9 键与 12 键的 24 组静态评测，共 12,696 条输入。两项均须通过。指标、语料来源与阈值见 hkrime-validation/GATES.md。
