# HKRIME 外设模式三端统一规范书

> **适用端**：Android 物理键盘外设模式（`hkrime`）、Windows 桌面端（`hkrime-win`）、Linux 桌面端（`ibus-hkrime`）。
> **行为锚点**：Android 外设模式（`HardwareKeyboardController` + `HardwareCandidateOverlay`）。
> **架构铁律**：`hkrime-core` 永远只做纯解码 / 语言模型 / 词库 / 手写引擎，**严禁**在引擎内解析用户配置文件或耦合任何 UI / 主题 / 候选窗概念。所有配置读写与交互策略全部归前端层，三端严格按本规范对齐，**不保留任何 Rime 历史兼容字段**。

---

## 1. 配置文件规范（前端独立管理）

### 1.1 目录位置

| 平台 | 用户配置目录 `<user_dir>` | 配置文件 | 运行状态文件 | 用户自定义主题目录 |
|---|---|---|---|---|
| Android | `<userDataDir>`（App 外部/内部数据目录） | `<user_dir>/config.toml` | `<user_dir>/state.toml` | `<user_dir>/themes/*.json`（及可选 `theme.json`） |
| Windows | `%APPDATA%\hkrime` | `<user_dir>\config.toml` | `<user_dir>\state.toml` | `<user_dir>\themes\*.json`（及可选 `theme.json`） |
| Linux | `${XDG_CONFIG_HOME:-~/.config}/ibus/hkrime` | `<user_dir>/config.toml` | `<user_dir>/state.toml` | `<user_dir>/themes/*.json`（及可选 `theme.json`） |

> **Android 边界说明**：Android 端仅触屏软键盘专属设置（按键高度、震动、音效、12 键/26 键触屏布局等）保留在 `SharedPreferences`；所有引擎运行时开关（`[input]`）、方案启用与覆盖（`[schemas]`）以及外设模式配置（`[peripheral]`）均直接读写 `<user_dir>/config.toml` 与 `state.toml`，保证三端配置文件可跨设备直接复用。

### 1.2 `config.toml` 唯一合法 Schema

```toml
version = 1

[input]
traditional = false         # 繁体输出（HK_FLAG_TRADITIONAL）
emoji = true                # Emoji 联想（HK_FLAG_EMOJI）
kaomoji = true              # 颜文字联想（HK_FLAG_KAOMOJI）
custom_phrase = true        # 自定义短语（HK_FLAG_CUSTOM_PHRASE）
grammar = true              # 句法 / KenLM（HK_FLAG_GRAMMAR）
neural_lm = true            # 神经语言模型与学习（HK_FLAG_NEURAL_LM | LEARNING | PERSONAL_CORPUS）
fuzzy_mn = false            # 模糊音 @m=n
fuzzy_pt = false            # 模糊音 @p=t
fuzzy_nng = false           # 模糊音 @n=ng
typo_corrections = false    # 常见误拼纠错（@gn>ng;@na>an;@ma>am;@ni>in;@mi>im;~ht>th）

[schemas]
enabled = ["hakka", "cn_pinyin"]

[schemas.overrides.hakka]
grammar = true              # 可选：覆盖 [input].grammar

[schemas.overrides.wubi]
max_code_length = 4         # 可选：码表最大码长（>0 生效）
auto_select = true          # 可选：顶字上屏
completion = true           # 可选：码表补全

[peripheral]
color_scheme = "default"    # 内置 8 套主题 id、"system" 或用户自定义主题 id
color_mode = "auto"         # "auto" | "light" | "dark"
horizontal = true           # true=横排候选窗，false=竖排候选窗
page_size = 5               # 每页候选数：3..9
inline_preedit = true       # 是否在目标输入框内联显示 preedit
preedit_style = "composition" # "composition"（拼音编码）| "preview"（首选词预览）
comment_mode = "auto"       # "auto"（超宽自动隐藏）| "off"（关闭）| "show"（始终显示）
```

### 1.3 `state.toml` 唯一合法 Schema

```toml
active_schema = "hakka"
```

- 切换方案仅原子写入 `state.toml`，避免高频覆盖 `config.toml`。
- 若 `active_schema` 不在 `[schemas].enabled` 中，自动回退到 `enabled` 首项（优先 `HK_DESKTOP_NATIVE` 方案）。

### 1.4 明确废弃并禁止出现的旧字段

三端代码均不得再读/写以下历史 Rime 遗留项：
- `[style]`、`[menu]`、`[hkrime]` 旧分节
- `ywz`（统一为 `kaomoji`）
- `show_comment`（统一为 `comment_mode`）
- `cursor_type`
- `enable_completion`（统一为 `completion`）
- `previously_selected_schema`（统一为 `active_schema`）
- `aqua`、`azure`、`ink`、`luna` 四个 Rime 旧色板

---

## 2. 主题色板与用户自定义主题规范

### 2.1 内置主题列表（8 套 + `system`）

| `id` | 显示名 | 浅色底色 `bar` | 浅色强调色 `accent` |
|---|---|---|---|
| `default` | 苹果浅色 | `#F6F7FA` | `#007AFF` |
| `dark` | 苹果深色 | `#232328` | `#0A84FF` |
| `classic` | 暖纸护眼 | `#F6F3EC` | `#2E7D64` |
| `sakura` | 樱花浅粉 | `#FEF7F9` | `#D85C84` |
| `matcha` | 抹茶青绿 | `#F4F9F4` | `#3D8B55` |
| `classic_blue` | 经典白蓝 | `#F8FAFD` | `#1A73E8` |
| `github` | GitHub | `#FFFFFF` | `#1F883D` |
| `md3` | MD3 主题色 | `#F6F8FC` | `#3B608F` |
| `system` | 跟随系统 | 随系统深浅色切换 | 随系统深浅色切换 |

### 2.2 用户自定义主题 JSON 规范（三端完全通用）

与 Android `ThemeJsonLoader` 完全一致，支持在 `<user_dir>/themes/<id>.json`（单方案或多方案）或 `<user_dir>/theme.json` 中定义自定义主题：

```json
{
  "id": "nord_frost",
  "name": "北欧霜蓝",
  "lightScheme": "",
  "darkScheme": "",
  "palette": {
    "canvas": "#ECEFF4",
    "bar": "#E5E9F0",
    "preedit": "#D8DEE9",
    "border": "#CBD5E1",
    "key": "#FFFFFF",
    "functional": "#D8DEE9",
    "accent": "#5E81AC",
    "accentInk": "#FFFFFF",
    "ink": "#2E3440",
    "secondaryInk": "#4C566A"
  }
}
```

- 也支持多方案文件格式：`{ "schemes": { "<id>": { "name": "...", "palette": { ... } } } }`。
- **桌面端 / 外设候选窗 Token 映射**：
  - `bg` ← `bar`（缺省回退 `canvas`）
  - `border` / `divider` ← `border`
  - `text` ← `ink`
  - `preedit` / `index_text` / `comment_text` ← `secondaryInk`
  - `accent` / `selected_bg` ← `accent`
  - `selected_text` ← `accentInk`
  - `tab_bg` / `hover_bg` ← `functional`（缺省由 `bg` 与 `ink` 混合推导）
- **深色模式自动派生**：当 `color_mode = "dark"`（或 `auto` 且系统为深色）且目标主题未声明 `darkScheme`、自身背景亮度 $\ge 0.4$ 时，前端按统一深色派生规则生成深色色板（深灰/微调底色 + 提亮强调色 + 浅灰主字色 `#F5F5F7`）。
- **实时载入要求**：
  - `config.toml` 的 `[peripheral].color_scheme` 可直接填自定义主题 `id`；若对应文件丢失或损坏，静默回退到 `default`。
  - 三端设置界面的「主题页」必须支持**实时扫描** `<user_dir>/themes/*.json`，动态显示色块预览卡片，点击后立即生效并热更新候选窗与所有工具面板，无需重启进程。

---

## 3. 候选窗几何与 `comment_mode` 策略

单位为逻辑像素（Android `dp` / Windows `dip` / Linux `px@1x`）：

| 参数 | 规范值 |
|---|---|
| 横排候选窗最大宽度 `MAX_HORIZ_CARD_W` | `560` |
| 横排单项文本最大宽度 `HORIZ_MAX_ITEM_TEXT_W` | `156`（超出尾部省略号 `…`） |
| 竖排候选窗最大宽度 `MAX_VERT_CARD_W` | `280` |
| 候选窗最小宽度 `MIN_CARD_W` | `128` |
| 候选词与注释间距 `COMMENT_GAP` | `8` |
| 默认每页候选数 `page_size` | `5`（合法范围 `3..9`） |
| 编码上限提示 | 超过引擎上限（48 键）时显示 `已达 48 键上限` |

### `comment_mode` 判定规则
1. `off`：永不显示候选注释（`comment`）。
2. `show`：只要引擎返回非空 `comment`，始终显示。
3. `auto`（默认）：
   - **单项判定**：`text_w + COMMENT_GAP + comment_w <= max_item_budget` 才允许显示该项注释；
   - **横排整页判定**：计算当页所有候选项带注释的总宽 `total_with_comments`，若超过 `MAX_HORIZ_CARD_W - 20`（即 `540`），则**整页统一隐藏注释**，保证同一页排版整齐不抖动。

---

## 4. 按键、翻页与编辑行为契约

| 操作 | 规范行为 |
|---|---|
| 单击 `Shift`（按下并松开，无其他键） | 切换中文 / ASCII 英文模式；切至英文时结束当前组合 |
| 数字键 `1..9` | 选中当前页第 `N` 项候选并上屏 |
| `Space` | 选中当前高亮候选并上屏 |
| `Enter` | 提交当前高亮候选 / 原始编码（由引擎 `hk_session_key_event` 决策） |
| `Esc` | 取消当前编码组合（或关闭已打开的面板） |
| 横排选词 / 翻页 | `←` / `→` 移动高亮（跨页自动翻页）；`↑` / `↓`、`-` / `=`、`[` / `]`、`PgUp` / `PgDn` 翻页 |
| 竖排选词 / 翻页 | `↑` / `↓` 移动高亮（跨页自动翻页）；`←` / `→`、`-` / `=`、`[` / `]`、`PgUp` / `PgDn` 翻页 |
| 删除用户词条 | `Shift+Delete` 或 `Ctrl+Delete` 删除当前高亮候选（调用 `hk_session_delete_candidate`） |
| 中文标点与无用字母（`w/y/x`） | 中文模式下全部交由 `hkrime-core` 统一处理（输出中文标点/标点候选；无用字母按方案规则透传/阻断），英文模式下全部直通 |

---

## 5. 快捷菜单契约

- **触发快捷键**：`Ctrl+Shift+/`（即 `Ctrl+Shift+?`）、`Ctrl+\``、`F4`。
- **统一 4 标签页**：
  1. **方案**：列出所有支持桌面外设模式的方案（当前方案置顶，其次已启用，其次未启用）；`Enter`/`1-9` 切换方案（若未启用则自动启用并部署），`Space` 启停方案（至少保留 1 个已启用方案）。
  2. **开关**：繁体输出、Emoji 联想、颜文字联想、候选窗排列（横排/竖排）、每页候选数（3..9 循环）、候选拼音提示（`auto` / `off` / `show` 循环）、输入框内显示（首选词 / 拼音 / 不显示 循环）。
  3. **主题**：列出内置 8 套主题 + 用户自定义主题，`Enter`/`1-9` 即时切换并保存至 `config.toml`。
  4. **说明**：快捷键与外设模式速查，末项可直达「设置」界面。
- **键盘导航**：`←` / `→`、`[` / `]`、`Tab` / `Shift+Tab` 切标签页；`↑` / `↓` 选行；`Enter` / `Space` / `1-9` 执行；`Esc` 关闭。
- **Linux IBus 呈现说明**：在 GNOME Shell / Wayland 下使用 `auxiliary_text` 渲染 4 标签栏与底部提示、`IBusLookupTable` 渲染列表项，保证光标跟随与按键交互三端 100% 一致。

---

## 6. 三大工具面板契约

| 面板 | 默认快捷键 | 核心功能 | 上屏与焦点契约 |
|---|---|---|---|
| **手写输入板** | `Ctrl+Shift+;` | 左侧米字格画布 + 右侧 3×3 候选格（带读音注释）+ 撤销一笔 / 重写 | 无焦点悬浮（`NOACTIVATE`），点击候选或按 `1-9` 即刻写入当前光标，支持连续书写 |
| **符号与表情** | `Ctrl+Shift+,` | 9 分类标签 + 自适应网格（短符号 7~8 列、中长 4 列、颜文字 3 列） | 无焦点悬浮，点击任意符号即刻上屏，窗口保持开启便于连续输入 |
| **剪切板历史** | `Ctrl+Shift+.` | 监听系统剪切板历史 + 置顶（`★`/`P`）+ 删除（`×`/`Del`）+ 持久化 TSV | 无焦点悬浮，点击条目即刻粘贴上屏 |

> **Linux 快捷键平台例外说明**：为避免与 Linux 终端（GNOME Terminal / Ptyxis / Kitty / VS Code 终端）及桌面快捷键冲突，`ibus-hkrime` 使用 `Ctrl+Alt+` 对应同键位：`Ctrl+Alt+,`（符号与表情）、`Ctrl+Alt+.`（剪切板历史）、`Ctrl+Alt+;` / `Ctrl+Alt+H`（手写输入板）、`Ctrl+Alt+/` / `F4`（快捷菜单）。
