# 方案与词典编写指南

本指南介绍如何添加词条、编写 `schemas/<id>.toml` 输入方案与 `dicts/*.tsv` 词典，以及词典分层权重、语言模型加载与全部支持的参数说明。

---

## 一、文件分工

- **词典（`dicts/*.tsv`）**：纯文本词条表，每行记录 `词条<Tab>读音/编码[<Tab>词频]`。
- **方案（`schemas/*.toml`）**：声明方案元数据、键盘适配、音系/双拼/码表规则及词典与语言模型。
- **自定义短语（`dicts/custom_phrase.tsv`）**：固定短语或快捷编码，匹配时优先置顶。
- **语言模型（`models/*.klm`、`models/*.hkconn`、`models/zh-hans_tlm.bin`、`models/hkhw.bin`）**：可选的 KenLM 统计语法模型、词性连接矩阵（如日语 `ja_conn.hkconn`）、端侧轻量神经精排模型与离线手写模型（公开模型统一由 [hazukieq/hkrime-model](https://github.com/hazukieq/hkrime-model) 分发）。

---

## 二、添加词条

### 方法 A：添加常用短语 / 邮箱 / 固定句

打开 **设置 → 转换与联想 → 管理自定义短语** 直接增删改并自动生效；也可手动编辑 `/sdcard/hkrime/dicts/custom_phrase.tsv`（Linux 桌面为 `~/.config/ibus/hkrime/dicts/custom_phrase.tsv`，Windows 桌面为 `%APPDATA%\hkrime\dicts\custom_phrase.tsv`），每行按 `文字<Tab>编码<Tab>权重` 填写：

```text
我的邮箱@example.com	yx	100
高峰客家话	gfkh	100
```

权重越大越靠前，手动保存后点击 **「部署」** 生效。

### 方法 B：向词典批量加词

打开对应 `.tsv` 词典（如 `dicts/hakka_words.tsv` 或 `dicts/cn_dicts/words.tsv`），按 `词条<Tab>读音[<Tab>词频]` 追加：

```text
食朝	sit zau	500
转屋家	zon vuk ga	800
```

音节之间用英文空格分隔，词频列可省略。保存后点击 **「部署」**，引擎自动增量重建 `build/*.hkdict`。

> [!NOTE]
> 多音读法直接分行写入不同读音即可；日常手动拼出并选中的新词会自动记录到 `userdb/<id>.hkudb`。

---

## 三、方案结构与键盘适配

每个方案文件（`schemas/<id>.toml`）由 **3 个区块**构成：

```toml
[schema]        # 方案 ID、名称、底字简繁、范式（phonology / double_pinyin / table）与适配键盘
[phonology]     # 核心范式区块（[phonology] / [double_pinyin] / [table] / [transliteration] 四选一）
[lexicon]       # TSV 词典来源、用户词库、整句开关与模型配置
```

### 一语言一方案与物理键盘适配

在 `[schema]` 的 `layouts` 中列出方案支持的键盘类型，即可在同一方案内无缝切换：

```toml
[schema]
id = "hakka"
name = "高峰客语"
script = "hans"
paradigm = "phonology"
layouts = ["12key", "qwerty", "physic"]
# default_layout = "my_custom_12key"  # 可选：仅当同一 type 下有多个布局实现时填写
```

- **移动端触屏**：`layouts` 填键盘类型名（支持内置类型 `12key`、`9key`、`qwerty`、`wubi`、`stroke`、`bopomofo`、`english`，也支持任意自定义键盘布局在 `BuiltinKeyboards.typingCatalog` 中注册的自定义 `type`，如 `14key`）。首项即默认触屏布局，**通常无需填写 `default_layout`**；仅当同一 `type` 下注册了多个具体布局 ID 需要消除歧义时，才可选填 `default_layout` 指定默认布局 ID。
- **外设与桌面端（Linux IBus / Windows TSF）**：
  - 包含 `physic`、`qwerty`、`wubi`、`bopomofo`、`english` 任一项时，直接支持物理键盘；
  - 仅声明非 26 键（如 `9key`、`12key`、`number`）的音码方案，在桌面端会被强制禁用；
  - 仅声明非 26 键但属于 `table` 码表且键位为可打印 ASCII 字符（如笔画 `hspnz`）的方案，在桌面端标注为「勉强可用」并允许通过物理键映射输入。
- 模糊音与手误纠错直接在 **设置 → 语音与纠错** 中按需勾选，无需改写方案文件。

---

## 四、`[lexicon].sources` 词典分层与权重配比

`[lexicon].sources` 支持两种写法，可自由混用：

```toml
[lexicon]
sources = [
  "my_base.tsv",                                              # 简写：等价于 tier = "core"，使用默认 mix
  { file = "hakka_chars.tsv", tier = "core", mix = 0.50 },    # 完整对象：显式指定分层与混合权重
  { file = "hakka_words.tsv", tier = "dialect", mix = 0.32 },
  { file = "cn_dicts/words.tsv", tier = "ext", mix = 0.18 },
]
```

### 1. 路径查找规则

- `file` 为相对于 `dicts/` 目录的路径（支持子目录，如 `cn_dicts/words.tsv`）。
- 引擎按 **用户目录优先、共享目录兜底** 的顺序查找（Android 为 `/sdcard/hkrime/dicts/`，Linux 桌面为 `~/.config/ibus/hkrime/dicts/`，Windows 桌面为 `%APPDATA%\hkrime\dicts\`）。
- 找不到的词典文件会记录告警并跳过，不会导致整套部署中断；若所有来源均为空，则部署失败。

### 2. 三类分层（`tier`）与默认值

| `tier` 取值 | 适用词库 | 省略词频列时的默认词频 | 未指定 `mix` 时的默认权重 |
|---|---|---|---|
| `"core"` | 核心单字表、基础常用词表（默认） | `10` | `0.55` |
| `"dialect"` | 方言专有词、领域核心词表 | `10` | `0.30` |
| `"ext"` | 通用大词库、补充扩展词表 | `2` | `0.15` |

### 3. 多源概率融合原理（Linear Opinion Pool）

不同来源词典的词频量级往往相差很大（例如通用词库词频动辄百万，自建方言词表只有几百）。为避免大词库直接淹没小词库，编译 `.hkdict` 时执行两步归一化：

1. **单文件内部平滑归一化**：对每个词典文件 `s` 独立计算词条概率
   `P_s(词, 读音) = (词频 + 0.5) / (该文件总词频 + 0.5 × 该文件词条数)`。
2. **跨文件按 `mix` 加权融合**：将所有非空来源的 `mix` 按总和归一化为权重 `w_s`（因此 `mix` 只需填写相对比例，不强制总和严格等于 `1.0`），最终概率为 `P = Σ w_s × P_s`。
   - 同一词条 + 读音同时出现在多个词典文件时，概率以 `LogSumExp` 叠加，越被多库共同收录越靠前；
   - 同一词典文件内的重复行保留较高概率的一条。

> [!TIP]
> 调优建议：单字基础表通常放 `core`（`mix` 约 `0.45~0.55`），方言/专有词放 `dialect`（约 `0.30~0.35`），通用百科大词库放 `ext`（约 `0.15~0.25`）。

### 4. 音系过滤与指纹增量编译

- **音节合法性校验**：音码方案编译 `.hkdict` 时，会依据 `[phonology]` 的声母、韵母、韵尾与成音节辅音规则校验每一条词的读音，不符合方案音系的词条自动过滤。
- **零拷贝增量重建**：引擎对「音系配置 + `sources` 列表（含 `tier`/`mix`）+ 各 `.tsv` 文件内容」计算 64 位指纹并写入 `build/<id>.hkdict`。下次部署若指纹未变则直接 `mmap` 复用，改动任意词典或 `mix` 配比后自动增量重建。

---

## 五、语言模型与端侧神经精排加载

整句解码支持 **KenLM 统计语法模型** 与 **端侧 INT8 GRU 神经精排模型** 两层协同，均存放于数据目录下的 `models/`：

- **Android**：`/sdcard/hkrime/models/`
- **Linux 桌面（IBus）**：`~/.config/ibus/hkrime/models/`
- **Windows 桌面（TSF）**：`%APPDATA%\hkrime\models\`

### 1. KenLM 统计语法模型（`grammar_models`）

在 `[lexicon]` 中通过 `grammar_models` 声明 `.klm` 文件名列表：

```toml
[lexicon]
grammar_models = ["zh-hans.klm"]
neural_model = "zh-hans_tlm.bin"
neural_lang_id = 0
```

- **顺序含义**：最多同时挂载 2 个模型——**第 1 个为基础通用模型（base）**，**第 2 个为方言/领域模型（domain）**。单语方案只写 1 个即可（如 `["zh-hans.klm"]`）。
- **按需加载与自动降级**：模型使用 `LAZY mmap` 按需映射，启动快、内存占用低；若 `models/` 下未安装对应 `.klm` 文件，引擎自动跳过并降级为纯词典 + 用户词库解码，不影响正常打字。
- **双拼继承**：`[double_pinyin]` 方案若未单独设置 `grammar_models` 或 `neural_lang_id`，会自动继承 `base_phonology` 所指向音码方案的对应配置。
- **运行时开关**：可在设置中随时关闭「整句语法模型」，或对双模型方言方案开启「使用普通话底座」（临时停用第 2 个领域模型）。

### 2. 端侧神经精排模型（`neural_model`）

- **声明式按需加载**：在 `[lexicon]` 中通过 `neural_model = "zh-hans_tlm.bin"` 指定 `models/` 下的端侧精排模型文件名（公开模型来自 [hazukieq/hkrime-model](https://github.com/hazukieq/hkrime-model)）；文件不存在时零开销自动降级。
- **多语言分桶（`neural_lang_id`）**：在 `[lexicon]` 中用 `neural_lang_id` 选择全局模型的语言参数：
  - `0`（默认）：普通话 / 通用中文；
  - `1`：方言 / 客语；
  - 支持 `0~255` 整数。用户历史按 `user_dict_name` 隔离。
- **个性化与隐私隔离**：全局神经模型只读。开启用户词库后由 HKUD v5 记录学习。无痕输入跳过个人历史读写。

---

## 六、hkrime 方案规范全部参数一览表

以下表格覆盖引擎与前端解析的全部 TOML 参数（未列出的自定义键会被忽略）。

### 1. `[schema]` 基础元数据与键盘适配

| 参数 | 类型与默认值 | 说明 |
|---|---|---|
| `id` | `string`（**必填**） | 方案唯一标识，须与文件名 `schemas/<id>.toml` 一致 |
| `name` | `string`（默认 `id`） | 方案显示名称 |
| `version` | `string`（默认 `"1.0"`） | 方案版本号，展示在方案列表与详情页 |
| `author` | `string[]`（可选） | 作者列表，展示在方案详情页 |
| `description` | `string`（可选） | 方案简介，展示在方案详情页 |
| `script` | `"hans"` / `"hant"` / `"latin"` / `"ja"`（默认 `"hans"`） | 词库文字体系与标点规则标识（`hans`/`hant` 简繁汉字、`latin` 英文半角直出、`ja` 日文全角标点 `、。「」『』・ー〜`） |
| `paradigm` | `"phonology"` / `"double_pinyin"` / `"table"`（默认 `"phonology"`） | 解码范式：音码、双拼或形码码表 |
| `layouts` | `string[]`（可选） | 兼容键盘类型列表，首项为默认触屏布局；内置类型含 `12key`、`9key`、`qwerty`、`wubi`、`stroke`、`bopomofo`、`english`、`physic`，**也支持填入任意自定义键盘布局注册的 `type`**（如 `"14key"`） |
| `default_layout` | `string`（可选，通常省略） | 仅在**同一 `type` 下存在多个具体布局实现**时用于指定默认布局 ID（例如自定义了多个 `12key` 布局时填具体 ID）；单一布局直接靠 `layouts` 首项自动匹配即可 |

### 2. `[phonology]` 音码音系规则

仅当 `paradigm = "phonology"` 时配置，引擎会自动据此推导可输入字母表、切分音节并校验词典。

| 参数 | 类型与默认值 | 说明 |
|---|---|---|
| `multigraph_initials` | `string[]`（默认 `[]`） | 多字母组合声母（如 `["zh", "ch", "sh"]` 或 `["th", "nz", "ng"]`），切分与侧边栏保持整体不拆分 |
| `initial_only_tokens` | `string[]`（默认 `[]`） | 仅可作声母、不可单独成音节的组合单元（多键面板与简拼判定使用） |
| `single_initials` | `string[]`（默认 `[]`） | 单字母声母列表 |
| `zero_vowels` | `string[]`（默认 `[]`） | 允许零声母开头的元音字母列表（如 `["a", "e", "o"]`） |
| `vowels` | `string[]`（默认 `[]`） | 韵母/元音组成字母全集（用于校验词典音节合法性） |
| `syllabic_consonants` | `string[]`（默认 `[]`） | 可独立成音节的辅音（如客语 `["m", "ng"]`） |
| `codas` | `string[]`（默认 `[]`） | 合法韵尾列表（如 `["n", "ng"]` 或客语 `["m", "n", "ng", "p", "t", "k"]`） |
| `suffix_only` | `string[]`（默认 `[]`） | 仅允许出现在末尾的后缀音节（如儿化 `["r"]`），不参与首/中段简拼 |
| `delimiter` | `string`（默认 `"'"`） | 手动音节分隔符（取首字符） |
| `abbrev_mode` | `"initial"` / `"none"`（默认 `"initial"`） | 简拼模式：`"initial"` 开启声母简拼，`"none"` 仅允许全拼 |
| `abbrev_include_zero_vowels` | `bool`（引擎默认 `true`，建议显式填写） | 是否允许零声母元音单字母作为简拼（普通话通常 `true`，客语通常 `false`） |
| `ignore_unused_alpha` | `bool`（默认 `true`） | 编码中按键若不在音系字母表内（如客语里的 `w/x/y`），是否吸收忽略而非中断上屏 |
| `display_map` | 键值表（`"字母" = "显示串"`） | 预编辑与左栏音节展示映射（如普通话 `{ "v" = "ü" }`） |
| `tones` | `string[]`（默认 `[]`） | 可选原生声调标识列表（如 `["1", "2", "3", "4"]`）；非空即启用 `.hkdict v4` 标调存储、声调展示与 26 键引导筛调 |
| `tone_optional` | `bool`（默认 `true`） | 不敲声调时是否全声调召回（仍展示带调拼音）；设为 `false` 则强制输入声调 |
| `tone_default_trigger` | `string`（默认 `";"`） | 26 键引导筛调默认触发键（三端支持按方案覆盖为 `;` / `Tab` / `\` / `/`；连按两次直接输出原符号） |
| `tone_mark_mode` | `"diacritic"` / `"suffix"` / `"off"`（默认 `"suffix"`） | 声调展示样式：`"diacritic"` 元音变音符（`ā á ǎ à`，入声标前元音如 `āp`）、`"suffix"` 数字上标（`¹ ² ³ ⁴`）、`"off"` 关闭 |
| `tone_vowel_priority` | `string[]`（默认 `["a","o","e","i","u","v"]`） | `diacritic` 模式下元音标调优先级 |
| `tone_iu_ui_mark_last` | `bool`（默认 `true`） | `iu` / `ui` 复韵母是否按拼音规范标在后一个元音上 |
| `tone_syllabic_mark` | `"first"` / `"last"`（默认 `"first"`） | 成音节辅音（如 `mh` / `nh` / `ngh`）的标调位置 |
| `tone_diacritics` | 键值表（`"调号" = "组合符"`） | `diacritic` 模式各声调对应的 Unicode 组合变音符（如 `"1" = "\u0304"`、`"2" = "\u0301"`、`"3" = "\u030C"`、`"4" = "\u0300"`） |
| `tone_display` | 键值表（`"调号" = "上标串"`） | `suffix` 模式各声调的显示字符（如 `"1" = "¹"`、`"2" = "²"`、`"3" = "³"`、`"4" = "⁴"`） |

> **声调方案与三端交互约定**：
> - **一库两用**：`.tsv` 词典只需在读音末尾附带调号（如 `你\tni3\t50000`），词组词典可保持无调；引擎解码时精确带调词永远优先于无调回退词，不污染原有统计与用户学习权重。
> - **26 键引导筛调与多键展示**：26 键 / 物理键盘支持「音节 + 引导键 + 调号」（如 `nihau;3`）精准筛调；12 键 / 9 键等触屏多键布局不占用引导键，直接展示带调预编辑与候选注音。
> - **分方案设置与总开关优先级**：Android、Linux、Windows 均按方案独立保存声调显示样式与引导键，且受「候选拼音提示（Comment）总开关」约束——关闭候选提示时候选栏绝对不显示拼音，预编辑栏仍按配置显示声调。

### 3. `[double_pinyin]` 双拼规则

仅当 `paradigm = "double_pinyin"` 时配置，字母表自动设为 `a~z`（若映射表含 `;` 则自动加入 `;`）。

| 参数 | 类型与默认值 | 说明 |
|---|---|---|
| `base_phonology` | `string`（可选） | 复用指定音码方案的词典（`.hkdict`）、`grammar_models` 与 `neural_lang_id`（如 `"rime_ice"`） |
| `zero_initial_rule` | `"repeat_or_o"` / `"self"` / `"o"`（默认 `"repeat_or_o"`） | 零声母规则：`"self"` 首字母引导（小鹤/自然码）、`"o"` 固定 `o` 引导（微软/搜狗）、`"repeat_or_o"` 两者兼认 |
| `[double_pinyin.initials]` | 键值表（`"声母" = "键"`） | 多字母声母到单键的映射（如 `"zh" = "v"`、`"ch" = "i"`、`"sh" = "u"`） |
| `[double_pinyin.finals]` | 键值表（`"韵母" = "键"`） | 韵母到单键的映射（如 `"iu" = "q"`、`"ang" = "h"`、`"ing" = "k"`） |

### 4. `[table]` 码表 / 形码规则

仅当 `paradigm = "table"` 时配置。

| 参数 | 类型与默认值 | 说明 |
|---|---|---|
| `alphabet` | `string`（**必填**） | 允许输入的编码字符集（五笔为 `"abcdefghijklmnopqrstuvwxy"`，笔画为 `"hspnz"`） |
| `max_code_length` | `int`（默认 `0`） | 最大码长；`0` 表示不限，大于 `0` 时满码再击下一键自动顶屏 |
| `auto_select` | `bool`（默认 `false`） | 满码且仅唯一匹配时是否自动上屏（顶功） |
| `completion` | `bool`（默认 `true`） | 是否显示更长编码的补全候选 |
| `completion_by_weight` | `bool`（默认 `false`） | 补全候选是否优先按词频权重排序（适用于英文等前缀补全词典） |
| `auto_space` | `bool`（默认 `false`） | 选词后是否启用智能延迟自动空格（下一词自动补前导空格，遇标点自动取消；可在三端方案详情页独立开关） |
| `case_follow` | `bool`（默认 `false`） | 是否根据输入大小写自动转换候选词形态（首字母大写、全大写自动跟随，专有名词如 `GitHub` 自动保留原形态） |
| `ignore_unused_alpha` | `bool`（默认 `true`） | 不在 `alphabet` 中的小写字母是否吸收忽略（如五笔的 `z` 键） |
| `display_map` | 键值表（`"码" = "显示串"`） | 预编辑编码展示映射（如笔画 `{ "h" = "一", "s" = "丨", "p" = "丿", "n" = "丶", "z" = "乙" }`） |
| `rail_mode` | `"completion"` / `"component"` / `"auto"`（可选，Android） | 移动端展开面板左列导航模式：按补全后缀、按字根部首或自动推导 |

### 5. `[lexicon]` 词库与模型配置

| 参数 | 类型与默认值 | 说明 |
|---|---|---|
| `sources` | `(string \| { file, tier?, mix?, scale? })[]`（**必填**，复用 `dict_name`/`base_phonology` 时可省略） | `.tsv` 词典来源列表；可选 `scale`（`> 0.0`）对单个词典源做概率缩放 |
| `dict_name` | `string`（默认等于 `schema.id`） | 共用编译词典标识（生成/复用 `build/<dict_name>.hkdict`），例如 `double_pinyin_flypy` 设为 `"rime_ice"` |
| `gloss_file` | `string`（可选） | `dicts/` 下的三列 TSV 音标与词性释义词典（`word<Tab>/IPA/<Tab>词性与释义`，如 `english_us_gloss.tsv`）；三端均支持在候选栏展示 `/IPA/` 音标，桌面端（Linux IBus / Windows）还可在方案详情页切换 `音标+释义` / `仅音标` / `关闭` 并在底栏动态展示高亮词的词性与释义 |
| `pos_connection` | `string`（可选） | 词性连接矩阵文件路径（如 `"models/ja_conn.hkconn"`），与 5 列 POS TSV 词典（`词条\t读音\t词频\tlid\trid`）配合启用 `.hkdict v6` 零拷贝 `mmap` 形态学文节维特比连句 |
| `user_dict` | `bool`（音码/双拼默认 `true`，码表默认 `false`） | 是否启用个人动态词频与造词库（`userdb/<user_dict_name>.hkudb`） |
| `user_dict_name` | `string`（默认等于 `schema.id`；双拼设了 `base_phonology` 时自动继承） | 共用用户词库标识，使关联方案共享个人学习记录与词频 |
| `sentence` | `bool`（音码/双拼默认 `true`，码表默认 `false`） | 是否启用整句维特比解码（码表方案设为 `false`） |
| `grammar_models` | `string[]`（默认 `[]`） | `models/` 下的 KenLM `.klm` 文件名列表，最多 2 个：`[基础模型, 领域模型]` |
| `neural_model` | `string`（可选） | `models/` 下的端侧神经精排模型文件名（如 `"zh-hans_tlm.bin"`），缺省时跳过 |
| `neural_lang_id` | `int`（`0~255`，默认 `0`） | 端侧神经模型分桶 ID：`0` 普通话/通用，`1` 方言/客语 |

---

## 七、方案与词典模板

也可通过可视化配置工坊 `tools/config-studio/index.html` → **「输入方案 (TOML)」** 填表生成。

### 模板 1：音码 / 方言方案

参考 [hakka.toml](../../app/src/main/assets/rime/schemas/hakka.toml) 与 [rime_ice.toml](../../app/src/main/assets/rime/schemas/rime_ice.toml)：

```toml
[schema]
id = "my_hakka"
name = "我的客语"
version = "2.0.0"
author = ["你的名字"]
description = "自定义客语音码方案（支持 12 键与 26 键）"
script = "hans"
paradigm = "phonology"
layouts = ["12key", "qwerty", "physic"]
# default_layout = "my_custom_12key"  # 可选：仅当同一 type 下有多个布局实现时填写

[phonology]
multigraph_initials = ["th", "nz", "ng"]
initial_only_tokens = ["th", "nz", "ng"]
single_initials = ["b", "c", "d", "f", "g", "h", "j", "k", "l", "m", "n", "p", "q", "s", "t", "v", "z"]
zero_vowels = ["a", "e", "i", "o", "u"]
vowels = ["a", "e", "i", "o", "u"]
syllabic_consonants = ["m", "ng"]
codas = ["m", "n", "ng", "p", "t", "k"]
suffix_only = ["r"]
delimiter = "'"
abbrev_mode = "initial"
abbrev_include_zero_vowels = false
ignore_unused_alpha = true

[lexicon]
sources = [
  { file = "my_hakka_chars.tsv", tier = "core", mix = 0.50 },
  { file = "my_hakka_words.tsv", tier = "dialect", mix = 0.32 },
  { file = "my_hakka_general.tsv", tier = "ext", mix = 0.18 },
]
user_dict = true
sentence = true
grammar_models = ["zh-hans.klm"]
neural_model = "zh-hans_tlm.bin"
neural_lang_id = 0
```

### 模板 2：带声调音码方案（如带调客语 / 声调拼音）

```toml
[schema]
id = "hakka_tone"
name = "高峰客语·带调"
version = "1.0.0"
author = ["你的名字"]
description = "支持元音变音符与 26 键引导筛调的客语方案"
script = "hans"
paradigm = "phonology"
layouts = ["12key", "qwerty", "physic"]

[phonology]
multigraph_initials = ["th", "nz", "ng"]
initial_only_tokens = ["th", "nz", "ng"]
single_initials = ["b", "c", "d", "f", "g", "h", "j", "k", "l", "m", "n", "p", "q", "s", "t", "v", "z"]
zero_vowels = ["a", "e", "i", "o", "u"]
vowels = ["a", "e", "i", "o", "u"]
syllabic_consonants = ["m", "ng", "mh", "nh", "ngh"]
codas = ["m", "n", "ng", "p", "t", "k"]
suffix_only = ["r"]
delimiter = "'"
abbrev_mode = "initial"
abbrev_include_zero_vowels = false
ignore_unused_alpha = true
tones = ["1", "2", "3", "4"]
tone_optional = true
tone_default_trigger = ";"
tone_mark_mode = "diacritic"
tone_vowel_priority = ["a", "o", "e", "i", "u"]
tone_iu_ui_mark_last = true
tone_syllabic_mark = "first"
tone_diacritics = { "1" = "\u0304", "2" = "\u0301", "3" = "\u030C", "4" = "\u0300" }
tone_display = { "1" = "¹", "2" = "²", "3" = "³", "4" = "⁴" }

[lexicon]
sources = [
  { file = "hakka_tone_chars.tsv", tier = "core" },
  { file = "hakka_words.tsv", tier = "dialect" },
]
user_dict = true
sentence = true
```

### 模板 3：双拼方案（以小鹤双拼为例）

通过 `base_phonology` 直接复用已有音码词库与模型：

```toml
[schema]
id = "double_pinyin_flypy"
name = "小鹤双拼"
version = "2.0.0"
description = "小鹤双拼方案"
script = "hans"
paradigm = "double_pinyin"
layouts = ["qwerty", "physic"]

[double_pinyin]
base_phonology = "rime_ice"
zero_initial_rule = "self"

[double_pinyin.initials]
"zh" = "v"
"ch" = "i"
"sh" = "u"

[double_pinyin.finals]
"iu" = "q"
"ei" = "w"
"e" = "e"
"uan" = "r"
"ue" = "t"
"ve" = "t"
"un" = "y"
"u" = "u"
"i" = "i"
"uo" = "o"
"o" = "o"
"ie" = "p"
"a" = "a"
"ong" = "s"
"iong" = "s"
"ai" = "d"
"en" = "f"
"eng" = "g"
"ang" = "h"
"an" = "j"
"ing" = "k"
"uai" = "k"
"iang" = "l"
"uang" = "l"
"ou" = "z"
"ia" = "x"
"ua" = "x"
"ao" = "c"
"ui" = "v"
"v" = "v"
"in" = "b"
"iao" = "n"
"ian" = "m"

[lexicon]
sources = [
  { file = "cn_dicts/chars.tsv", tier = "core", mix = 0.52 },
  { file = "cn_dicts/words.tsv", tier = "ext", mix = 0.48 },
]
user_dict = true
sentence = true
grammar_models = ["zh-hans.klm"]
```

### 模板 3：形码 / 五笔 / 笔画方案

```toml
[schema]
id = "my_wubi"
name = "我的五笔"
version = "2.0.0"
description = "形码方案"
script = "hans"
paradigm = "table"
layouts = ["wubi", "physic"]             # 笔画方案填 ["stroke"]，可加 default_layout = "stroke_9key"

[table]
alphabet = "abcdefghijklmnopqrstuvwxy"   # 笔画填 "hspnz"
max_code_length = 4
auto_select = true
completion = true
ignore_unused_alpha = true
# display_map = { "h" = "一", "s" = "丨", "p" = "丿", "n" = "丶", "z" = "乙" }

[lexicon]
sources = [{ file = "my_wubi.tsv", tier = "core" }]
user_dict = true
sentence = false
```

### 模板 3b：通用转写方案（`[transliteration]`，如日语 26 键罗马音 `schemas/japanese.toml`）

```toml
[schema]
id = "japanese"
name = "日本語"
version = "1.0.0"
author = ["Google Mozc OSS"]
description = "日语 26 键罗马音假名汉字转换方案（基于 Mozc 开源词典与 POS 语法矩阵）"
script = "ja"
paradigm = "phonology"
layouts = ["qwerty", "physic"]

[transliteration]
table = "translit/ja_romaji.tsv"            # 3 列 FST 转写表：input<Tab>output[<Tab>next_pending]
cycle_table = "translit/ja_cycle.tsv"       # 可选 2 列循环转换表（浊音/半浊音/小假名）
fallback_convs = ["translit/ja_hira_to_kata.tsv"]  # 可选字种兜底转换表（平假名→片假名）

[lexicon]
sources = [
  { file = "ja_dicts/words.tsv", tier = "core" },  # 121.6 万条带 POS(lid/rid) 完整 Google Mozc OSS 词典
]
pos_connection = "models/ja_conn.hkconn"    # 12.4 MB 行列去重精确 int16 词性连接矩阵（mmap 零拷贝）
user_dict = true
sentence = true
```

> [!NOTE]
> - 引擎仅在声明 `[transliteration]` 时加载状态机转写器，并自动跳过汉语简拼索引与音系 Trie 构建，对汉语/客语等非转写方案严格零开销隔离（`nullptr` 直通）。
> - **Phase 2 形态学连句**：配置 `pos_connection = "models/ja_conn.hkconn"` 并使用 5 列 POS TSV 词典后，引擎基于 Mozc 精确 `lid/rid` 词性连接代价进行整句文节维特比切分（支持 `きょうはいいてんきですね → 今日はいい天気ですね` 等长文节连打）。
> - **Gboard / Mozc 对齐规则与日文标点**：`ja_romaji.tsv` 对齐标准罗马音规则（`tt → っ + t`、`nn / n+辅音 → ん`、`- → ー` 延长音不被翻页键拦截、外来语二合字母 `dhi → ディ` / `thi → ティ` / `fa fi fe fo` / `va vi vu ve vo` / `l` 或 `x` 小假名）；`script = "ja"` 自动映射常用日文全角标点 `、。「」『』・ー〜？！：；（）￥＜＞`。
> - 非汉语方案（`script != hans/hant/zh`）自动关闭内置中文手写布局入口，避免模型误匹配。

### 模板 4：TSV 词典文件（`dicts/my_hakka.tsv`）

```text
# 格式（标准 3 列）：词条<Tab>读音/编码[<Tab>词频]
你	ngi	1000
好	ho	1000
你好	ngi ho	1200
客家话	hak ga fa	900

# 可选 5 列 POS 形态学词典（配合 [lexicon].pos_connection 使用，生成 .hkdict v6）：
# 格式：词条<Tab>读音<Tab>词频<Tab>lid<Tab>rid
今日	きょう	5432	1851	1851
天気	てんき	4890	1851	1851
```

---

## 八、模糊音与按键纠错配置

模糊音与手误纠错属于**运行时用户偏好**（无需修改方案 `.toml` 文件，不重编 `.hkdict` 词典），由核心引擎 `CompileFuzzyRules()` 在会话层动态编译，并附带轻微信道惩罚（`-0.9` nats），确保精确拼写始终优先于模糊变体。

### 1. 数据驱动的内置开关（按方案独立生效）

在 Android **方案详情页**、Linux `hkrime-setup` 与 Windows `HkrimeSettings` 中，界面均会根据当前方案 `[phonology]` 声明的实际 `codas` 与 `multigraph_initials`（双拼自动继承 `base_phonology`）**自动展示适用项**；转写方案（如日语 `[transliteration]`）与形码方案不显示汉语模糊音开关。

| 配置键（`schemas.overrides.<id>`） | 适用条件（由 `[phonology]` 决定） | 对应底层规则 | 说明 |
|---|---|---|---|
| `fuzzy_mn` | `codas` 同时含 `m`、`n`（如客语） | `@m=n` | 合口鼻音韵尾 `-m` 与舌尖鼻音韵尾 `-n` 双向互通 |
| `fuzzy_pt` | `codas` 同时含 `p`、`t`（如客语） | `@p=t` | 双唇入声韵尾 `-p` 与舌尖入声韵尾 `-t` 双向互通 |
| `fuzzy_nng` | `codas` 同时含 `n`、`ng`（客语、普通话、双拼） | `@n=ng` | 前后鼻音韵尾 `-n` 与 `-ng` 双向互通 |
| `typo_corrections` | 仅 `[phonology]` 全拼/多键方案 | `@gn>ng`、`@na>an`、`@ni>in`（含 `m` 韵尾加 `@ma>am,@mi>im`；含 `th` 声母加 `~ht>th`） | 常见相邻按键倒序手误单向纠错 |

桌面端也可直接在 `~/.config/ibus/hkrime/config.toml`（Windows 为 `%APPDATA%\hkrime\config.toml`）中按方案覆盖：

```toml
[schemas.overrides.rime_ice]
fuzzy_nng = true
typo_corrections = true
custom_fuzzy_rules = "~zh=z, ~ch=c, ~sh=s"

[schemas.overrides.hakka]
fuzzy_mn = true
fuzzy_pt = false
fuzzy_nng = true
typo_corrections = true
custom_fuzzy_rules = "@t=k"
```

### 2. 自定义模糊音规则语法（跨平台通用）

> **三端统一写法**：Android、Linux 桌面（IBus）与 Windows 桌面（TSF）共用同一套 `hkrime-core` 规则引擎，规则语法**完全一致**，可在任意平台直接复制使用：
> - **Android**：**方案详情页 → 模糊音与纠错 → 自定义模糊音规则**
> - **Linux 桌面（IBus）**：**首选项 → 方案详情 → 模糊音与纠错 → 自定义模糊音规则**，或写入 `config.toml` 的 `custom_fuzzy_rules`
> - **Windows 桌面（TSF）**：**HkrimeSettings → 方案详情 → 模糊音与纠错 → 自定义模糊音规则**，或写入 `config.toml` 的 `custom_fuzzy_rules`

#### 一句话记住写法

每条规则只由 **「管哪一头」+「字母 A」+「方向」+「字母 B」** 4 部分组成，多条规则用逗号 `,`、分号 `;` 或空格隔开：

1. **管哪一头（前缀符号）**：
   - `~` = 管**开头（声母）**，例如 `zh` / `z`、`n` / `l`、`f` / `h`
   - `@` = 管**结尾（韵尾）**，例如 `-n` / `-ng`、`-m` / `-n`、`-t` / `-k`
2. **怎么生效（中间符号）**：
   - `=` = **双向互通**（打 A 能出 B，打 B 也能出 A，适合分不清的两个音）
   - `>` = **单向纠错**（只有打错成 A 时才帮纠正为 B，适合固定手误，不反向污染正常拼写）

#### 看示例秒懂

| 规则写法 | 含义 | 实际打字效果 |
|---|---|---|
| `~zh=z` | 开头 `zh` 和 `z` 双向互通 | 打 `zong` 也能出「中」，打 `zhong` 也能出「总」 |
| `~n=l` | 开头 `n` 和 `l` 双向互通 | 打 `lan` 也能出「男」，打 `nan` 也能出「蓝」 |
| `~f=h` | 开头 `f` 和 `h` 双向互通 | 打 `hu` 也能出「福」，打 `fu` 也能出「胡」 |
| `@n=ng` | 结尾 `n` 和 `ng` 双向互通 | 打 `jin` 也能出「京」，打 `jing` 也能出「今」 |
| `@t=k` | 结尾 `t` 和 `k` 双向互通（入声韵尾） | 打 `hak` 与 `hat` 互认 |
| `@gn>ng` | 结尾 `gn` 单向纠错为 `ng` | 手快把 `zong` 打成 `zogn` 照样出「中」；正常打 `zong` 不会反向变成 `zogn` |
| `~ht>th` | 开头 `ht` 单向纠错为 `th` | 手快把 `thai` 打成 `htai` 自动纠回 `thai` |

> [!TIP]
> 限制与建议：每侧限 `1–4` 个小写英文字母；自定义规则建议控制在 **6 条以内**，避免过多模糊分支稀释候选精度或增加延迟。

---

## 九、启用新方案

1. 将 `<id>.toml` 放入 `schemas/`，将 `.tsv` 词典放入 `dicts/`，如需模型将 `.klm` 放入 `models/`。
2. **Android**：打开 **hkrime 设置 → 输入方案**（或键盘快捷面板「管理方案」），勾选新方案并保存，等待自动校验与部署完成。
3. **Linux 桌面（IBus）**：打开 **首选项 → 方案** 勾选启用并点击 **「应用」**（配置统一保存于 `~/.config/ibus/hkrime/config.toml`）。

---

## 十、常见问题排查

| 现象 | 原因 | 解决办法 |
|---|---|---|
| 勾选提示「拒绝加载不合规方案」 | 缺少 `[schema]` / `[lexicon]`，或 `[phonology]` / `[double_pinyin]` / `[table]` / `[transliteration]` 未四选一 | 按第六节参数表核对，或用 `tools/config-studio/index.html` 校验导出 |
| 方案列表找不到新方案 | 文件名与 `[schema].id` 不一致，或后缀不是 `.toml` | 确认 `id = "abc"` 对应 `schemas/abc.toml` |
| 桌面端方案呈灰色无法启用 | `layouts` 仅含触屏非 26 键（如 `9key`/`12key`） | 若支持物理键盘输入，在 `layouts` 中补充 `"qwerty"` 或 `"physic"` |
| 打字无候选 | `[lexicon].sources` 路径错误、列间用了空格而非 Tab，或读音被 `[phonology]` 过滤 | 核对 `dicts/` 路径、Tab 分隔符及声韵母定义 |
| 通用词压过方言词 | `ext` 权重过高或未拆分 `tier` | 将方言词独立为 `tier = "dialect"` 并调高 `mix`（如 `0.32`）、调低 `ext` |
| 模型放进 `models/` 未生效 | 文件名与 `grammar_models` 不一致，或未触发部署 | 确认文件名精确匹配后点击 **「部署」**（桌面端重启 IBus） |
| 方案解析失败 | 漏写英文双引号、误用中文引号或括号未闭合 | 确认所有字符串均使用英文 `""` 且括号成对闭合 |
