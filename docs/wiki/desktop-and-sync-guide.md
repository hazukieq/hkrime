# 桌面端与跨设备同步指南

本指南说明 Linux（`hkrime-ibus`）、Windows 10/11（`hkrime-win`）桌面端与 Android 之间的跨设备同步、自定义配置目录、多方案共用词库、公开模型源与常见问题排查。

---

## 一、内置方案与多方案共用词库

三端统一打包来自 [hazukieq/hkrime-builtin-schemas](https://github.com/hazukieq/hkrime-builtin-schemas) 的 **全部 10 套公开方案**：

- 音码与双拼：`hakka`（高峰客语）、`hakka_tone`（高峰客语·带调）、`rime_ice`（雾凇拼音）、`double_pinyin_flypy`（小鹤双拼）
- 形码与音标：`wubi86`（五笔 86）、`stroke`（五笔画）、`radical_pinyin`（部件拆字）、`ipa_yunlong`（雲龍國際音標）
- 外语方案：
  - `english_us`（美式英语，内置 5.3 万词频排序词库与 5 万条中国现行标准 IPA 音标/词性释义，支持前缀补全、智能自动空格、大小写跟随与半角标点直出；三端均支持候选 IPA 音标展示，桌面端 IBus / Windows 并在底栏实时显示词性释义）
  - `japanese`（日本語 26 键罗马音方案，基于 `[transliteration]` 通用 3 列 FST 转写表 + 121.6 万条带 POS 词性的 Google Mozc OSS 词典 + 12.4 MB `ja_conn.hkconn` 词性连接矩阵，支持完整文节连句、促音/拨音/长音 `- → ー`、外来语二合字母 `dhi/thi/fa/va`、日文全角标点 `、。「」『』・ー〜` 及平/片假名/英数转换；外语方案不启用中文手写板）

**共用词典与用户词库机制**（`[lexicon].dict_name` / `user_dict_name`）：
- `hakka` 与 `hakka_tone` 共用同一份用户词库（`userdb/hakka.hkudb`）。
- `rime_ice` 与 `double_pinyin_flypy` 共用同一份编译词典（`build/rime_ice.hkdict`）与用户词库（`userdb/rime_ice.hkudb`）。

在任一关联方案中学习的新词与词频，切换至同组另一方案时自动生效，无需重复学习。

---

## 二、公开离线模型源（`hazukieq/hkrime-model`）

全部公开模型统一托管于 [hazukieq/hkrime-model](https://github.com/hazukieq/hkrime-model/releases)，由桌面端设置引导页按需下载并校验 SHA-256（不随前端安装包分发）：

| 文件 | 用途 | 约体积 |
|---|---|---|
| `zh-hans.klm` | 通用汉语 5-gram KenLM 统计语法模型（全部音码方案共用） | 18.2 MB |
| `zh-hans_tlm.bin` | 通用汉语端侧轻量 Transformer 精排模型 | 7.6 MB |
| `hkhw.bin` | 离线手写识别模型 | 6.1 MB |

所有解码、词频学习与手写识别均在本地离线运行，零云端上报。

---

## 三、跨设备无损同步（Android / Linux / Windows）

`hkrime-core` 内置统一的跨设备目录同步接口（`hk_engine_sync_dir`），通过 Syncthing、Nextcloud、OneDrive、iCloud/WebDAV 本地挂载文件夹或 U 盘即可在多台设备间无损合并个人词库。

### 1. 同步原理

- 每台设备在共享同步目录下拥有独立的设备子目录 `<同步目录>/<device_id>/`（如 `android-Pixel`、`linux-workstation`、`win-desktop`），**互不覆盖、无云盘冲突副本**。
- 触发同步时，引擎会：
  1. 扫描所有其他设备的子目录，按条目与二元文法（bigram）的最新状态/最大计数**幂等无损合并** `*.hkudb`（**HKUD v5** 二进制格式跨平台完全一致，内置独立抑制表与有界 LRU；旧版 v1–v4 用户词库可使用 `tools/migrate_hkudb_v5.py` 一键无缝升级并自动备份）；
  2. 合并 `custom_phrase.tsv` 自定义短语与更新时间戳较新的 `themes/*.json` 自定义主题；
  3. 将合并后的本机完整快照原子写回本设备子目录 `<同步目录>/<本机 device_id>/`。
- **空白新设备迁移**：只需在新设备上将同步目录指向同一共享文件夹并点击一次「立即同步」，即可把旧设备的全部学习词库、自定义短语与主题无缝导入新设备并继续累积。

### 2. 三端配置方式

| 平台 | 默认用户配置目录 | 同步设置入口 | 触发同步 |
|---|---|---|---|
| **Android** | `/sdcard/hkrime` | 设置 → 配置 → **跨设备同步目录**（默认 `/sdcard/hkrime/sync`） | 设置 → 配置 → **同步用户数据** |
| **Linux (`hkrime-ibus`)** | `~/.config/ibus/hkrime`（支持更换） | `hkrime-setup` → 常规 → **目录与跨设备同步** | 设置页 **立即同步** 或顶栏托盘 **同步词库** |
| **Windows (`hkrime-win`)** | `%APPDATA%\hkrime`（支持更换） | `HkrimeSettings` → 常规 → **目录与跨设备同步** | 设置页 **立即同步** 或托盘右键 **同步词库** |

> [!TIP]
> 同步目录**不能**与本机用户配置目录设为同一个目录，请选择独立的共享文件夹（如 `~/Sync/hkrime` 或 `D:\OneDrive\hkrime-sync`）。

---

## 四、桌面端快捷键、托盘与自定义目录

### 1. 快捷键速查

| 功能 | Linux (`hkrime-ibus`) | Windows (`hkrime-win`) |
|---|---|---|
| 中 / 英文切换 | 单击 `Shift` | 单击 `Shift` |
| 快捷设置菜单（方案 / 开关 / 主题 / 说明） | `Ctrl+Alt+/` 或 `F4` | `Ctrl+Shift+/`、`F4` 或 `Ctrl+\`` |
| 候选选词与翻页 | 横排 `←→` 选词、`↑↓ / - = / , .` 翻页；竖排 `↑↓` 选词、`←→ / - =` 翻页（若当前方案将 `-` 用作编码键如日语延长音 `ー`，自动放行不拦截翻页） | 同左 |
| 手写板 / 符号表情 / 剪切板历史 | `Ctrl+Alt+;`（或 `Ctrl+Alt+H`）· `Ctrl+Alt+,` · `Ctrl+Alt+.` | `Ctrl+Shift+;` · `Ctrl+Shift+,` · `Ctrl+Shift+.` |

- **快捷菜单开关**：可在「常规 → 输入辅助 → 快捷菜单」中关闭悬浮菜单热键，避免与编辑器快捷键冲突。
- **中英混输开关**：可在「常规 → 输入辅助 → 中英混输」中关闭英文候选，仅保留中文输出。
- **底栏异步插件与 `Extended` 动态候选插入（Linux `hkrime-ibus` / Windows `hkrime-win`，RFC-0003）**：
  - 支持通过用户目录 `footer_tools.toml` 声明式配置本地工具白名单（如 `ip` / `uname` / `mem` / `bat`），编码态输入触发词后按 `Tab`（或 `F2`）异步查询并直接将结果插入当前候选页（按 `1–9` 或 `Space` 即时上屏，翻页自动重置，零阻塞打字）。
- **实验性端侧长句联想（Linux `hkrime-ibus` / Windows `hkrime-win`）**：
  - 在「常规 → 输入辅助 → 长句联想」与 `F4 → [开关]` 中提供严格三态互斥：`关闭`（默认）/ `Tab 触发`（未上屏编码态中文候选按 `Tab` 动态插入 `[联想]` 补全）/ `自动弹窗`（上屏后自动弹出长句联想窗）。该特性目前仅限桌面端实验，Android 端暂不启用。
- **数据驱动的方案详情与后台热部署**：Linux `hkrime-setup` 与 Windows `HkrimeSettings` 均按方案元数据自动展示适用的模糊音开关、`custom_fuzzy_rules` 自定义规则、语法模型（KenLM / `.hkconn`）与词典注音选项；在快捷菜单切换至首次启用的新方案（如日语）时，若 `.hkdict` 尚未编译，服务端会自动在后台异步部署且零阻塞卡顿。
- **设置窗口页面记忆**：Linux `hkrime-setup` 与 Windows `HkrimeSettings` 均会自动记忆上次停留的页面（`setup_state.json`），再次打开直接回到上次位置。

### 2. 系统托盘操作

- **快捷切换方案**：点击系统托盘 HKRIME 图标 → **「切换方案」**，可直接单选切换全部已启用方案。
- **持久化开关**：在 Linux 顶栏托盘切换简/繁或 Emoji 状态会自动写入 `config.toml`，不会在切焦点或重启后被重置。

### 3. 更换用户配置目录

- **Linux**：在 `hkrime-setup` →「常规 → 目录与跨设备同步 → 用户配置目录」中点击 **更换目录**（指针保存于 `~/.config/ibus/hkrime-dir.conf`）；若目标目录为空会自动无损复制当前配置，并可随时一键 **恢复默认**。
- **Windows**：在 `HkrimeSettings` →「常规 → 目录与跨设备同步 → 用户配置目录」中点击 **更换目录**（指针保存于注册表 `HKCU\Software\HKRIME\UserDataDir`），同样支持安全迁移与一键 **恢复默认**。

---

## 五、常见问题排查

| 现象 | 原因 | 解决办法 |
|---|---|---|
| 按空格上屏偶发滞后、粘滞或连击 | 使用 **2.4GHz 无线键盘** 且接收器邻近 **USB 3.0 线缆/接口**（如手机数据线、高速拓展坞）时，USB 3.0 射频干扰会导致无线键盘丢松键包 | 换用有线连接，或使用 USB 2.0 延长线将 2.4GHz 接收器远离 USB 3.0 线缆与端口 |
| Linux 候选窗主题、选中字色或页码样式未生效 | 安装或更新 GNOME Shell 扩展 `hkrime-theme@hazukieq` 后，Wayland 会话会将已加载的 `extension.js` 缓存在内存中 | 在 Wayland 下注销并重新登录一次桌面会话即可加载新版扩展（已修复选中候选词变黑加粗问题，统一常规字重 `400` + 白色前景）；可通过 `gnome-extensions info hkrime-theme@hazukieq` 检查状态 |
| Windows 托盘图标在资源管理器重启后消失 | 仅旧版未监听 `TaskbarCreated` | 升级至 `v1.6.1+`（已自动监听 `TaskbarCreated` 并在启动未就绪时定时重试） |
| 桌面端需要查看运行日志 | — | Linux：`~/.config/ibus/hkrime/logs/ibus-YYYYMMDD.log`；Windows：`%APPDATA%\hkrime\logs\` |
