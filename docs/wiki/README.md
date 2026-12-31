# hkrime 用户指南

本指南提供可直接套用的配置模板，帮助你完成加词、编写输入方案与词典、定制主题配色及设计键盘布局。

---

## 目录

| 指南 | 内容 |
|---|---|
| [方案与词典](schema-guide.md) | 添加词条、编写 `.toml` 方案与 `.tsv` 词库、词典分层权重、模型加载与完整参数一览表 |
| [主题与配色](theme-guide.md) | 调整键盘高度、圆角与字号，制作浅色/深色配色，自定义符号分类 |
| [键盘布局](keyboard-guide.md) | 使用可视化配置工坊导出 Kotlin DSL、配置侧边栏与多键音素集 |
| [桌面端与跨设备同步](desktop-and-sync-guide.md) | Linux / Windows 桌面端快捷键、托盘切换、公开模型源、自定义目录与三端无损同步 |

---

## 基础说明

### 1. 数据目录结构

数据默认位于 `/sdcard/hkrime`（Linux 桌面为 `~/.config/ibus/hkrime`，Windows 桌面为 `%APPDATA%\hkrime`，桌面端均支持在设置中更换目录），分为引擎数据与外观数据两类：

**引擎数据（修改后在设置中点击「部署」生效）**
- `schemas/*.toml`：输入方案（支持 `[phonology]`、`[double_pinyin]`、`[table]`、`[transliteration]`）
- `dicts/*.tsv`：纯文本词典（每行 `词条<Tab>读音/编码[<Tab>词频]`，或带词性 5 列 `词条<Tab>读音<Tab>词频<Tab>lid<Tab>rid`）
- `dicts/custom_phrase.tsv`：自定义短语（可在 **设置 → 转换与联想 → 管理自定义短语** 直接编辑）
- `translit/*.tsv`：通用 FST 转写表与循环/字种转换表（用于 `[transliteration]` 方案，如日语罗马音 `ja_romaji.tsv`）
- `conv/*.tsv` / `assoc/*.tsv`：繁简转换表与 Emoji / 颜文字联想表
- `models/*.klm` / `models/*.hkconn` / `models/zh-hans_tlm.bin` / `models/hkhw.bin`：KenLM 统计语法模型、词性连接矩阵（如日语 `ja_conn.hkconn`）、端侧 Transformer 精排模型与手写模型（公开模型统一由 [hazukieq/hkrime-model](https://github.com/hazukieq/hkrime-model) 分发）
- `userdb/*.hkudb`：个人词频、上下文与负反馈（支持三端跨设备目录同步，见 [桌面端与跨设备同步](desktop-and-sync-guide.md)）

**外观与符号数据（切配色或重启输入法生效，无需部署）**
- `theme.json` / `themes/*.json`：尺寸、圆角、字号与 `#RRGGBB` 语义色板
- `symbols/*.txt`：符号/表情/颜文字分类词库（新增 `.txt` 自动增加标签页）

> [!TIP]
> **外设物理键盘与桌面端**：连接蓝牙/磁吸键盘或使用 Linux `hkrime-ibus` / Windows `hkrime-win` 时，支持全部 26 键方案及声明 `physic` 的方案。按快捷键（Android/Windows `Ctrl + Shift + /`，Linux `Ctrl + Alt + /` 或 `F4`）可实时切换方案、神经底座、横/竖排候选窗与每页候选数（横排 `←/→` 选词、`↑/↓` 翻页；竖排 `↑/↓` 选词、`←/→` 翻页）；中文模式下按 `/`、`\`、`[`、`]`、`~` 会弹出歧义中文标点候选菜单，未在方案中使用的字母（如客语 `w/y/x`）会原样进入预编辑并支持 `Enter` 直接上屏。桌面端按日日志位于 `~/.config/ibus/hkrime/logs/ibus-YYYYMMDD.log`（Linux）或 `%APPDATA%\hkrime\logs\`（Windows）。

### 2. 编辑方式

- **可视化配置工坊（推荐）**：用电脑浏览器打开 `tools/config-studio/index.html`，填表实时预览并导出 `theme.json`、`KeyboardSpec` Kotlin DSL、`*.toml` 方案与 `*.tsv` 词典模板。
- **直接编辑**：用任意纯文本编辑器（UTF-8 编码）修改对应文件即可。修改前建议先复制一份备份。

### 3. 改完文件怎么让输入法生效

| 修改内容 | 生效方式 |
|---|---|
| 方案与词典（`schemas/*.toml`、`dicts/*.tsv`） | 打开 **hkrime 设置** 点击 **「部署」**，等待提示完成 |
| 自定义短语（`dicts/custom_phrase.tsv`） | 设置页保存后自动增量部署，手动改文件则点击 **「部署」** |
| 主题与配色（`theme.json`、`themes/*.json`） | 在快捷面板重新选择配色，或重启输入法 |
| 符号分类（`symbols/*.txt`） | 重新打开键盘符号面板 |

---

## TOML 与 TSV 格式规范

1. **TOML 字符串用英文双引号 `""`，列表用英文方括号 `[]`**
   - 正确：`name = "高峰客语"`、`layouts = ["12key", "qwerty", "physic"]`
   - 错误：`name = 高峰客语` 或 `name = “高峰客语”`
2. **TSV 词典列间用 Tab 分隔，音节间用英文空格分隔**
   - 正确：`客家话	hak ga fa	900`（第三列词频可省略）
3. **`#` 开头为注释**
   - `.toml` 与 `.tsv` 均会自动忽略 `#` 后的注释内容。
