# hkrime 客家话输入法

![hkrime 方言整句联想与端侧精排](docs/images/hkrime-klm-neural-poster.png)

面向 Android 与 Linux 桌面（[hkrime-ibus](https://github.com/hazukieq/hkrime-ibus)）的开源客家话 / 多语言输入法，底层由零外部依赖的 C++17 核心引擎 [hkrime-core](https://github.com/hazukieq/hkrime-core) 驱动。

## 特性

- **开箱即用**：内置高峰客语（12 键 / 26 键 / 外接物理键盘）与雾凇拼音，支持音码、双拼、形码及自定义 `.toml` 方案与 `.tsv` 词库。
- **整句联想与端侧学习**：内置 KenLM 语法模型、可选端侧神经精排与本地用户词库自学习，离线运行，隐私数据不出设备。
- **内置手写与工具**：支持离线手写输入、繁简转换、Emoji / 颜文字联想、自定义短语、剪贴板与编辑面板。
- **外设物理键盘**：支持蓝牙 / 磁吸键盘，`Ctrl + Shift + /` 随时切换方案与候选窗样式。
- **主题与定制**：内置多套浅色 / 深色配色方案，支持 JSON 主题与可视化配置。

## 下载与使用

- **安装 APK**：前往 [GitHub Releases](https://github.com/hazukieq/hkrime/releases) 下载最新版本。
- **用户指南**：零基础加词、写方案与改配色请查看 [GitHub Wiki](https://github.com/hazukieq/Hkrime/wiki)（应用内同步内置离线版）。
- **Linux 桌面版**：参见 [hkrime-ibus](https://github.com/hazukieq/hkrime-ibus)。

## 构建

环境要求：JDK 17、Android SDK 33（在 `local.properties` 中配置 `sdk.dir`）。

```bash
./gradlew :app:assembleDebug
./gradlew :app:testDebugUnitTest
```

更多工程文档见 [docs/README.md](docs/README.md) 与 [DESIGN.md](DESIGN.md)。

## 生态与致谢

- **核心生态**：[hkrime-core](https://github.com/hazukieq/hkrime-core) · [hkrime-ibus](https://github.com/hazukieq/hkrime-ibus) · [Yulin-gaofeng-hakka](https://github.com/hazukieq/Yulin-gaofeng-hakka)
- **开源致谢**：基于 [Trime](https://github.com/osfans/trime) UI 演进；感谢 [KenLM](https://github.com/kpu/kenlm)、[toml++](https://github.com/marzer/tomlplusplus)、[雾凇拼音](https://github.com/iDvel/rime-ice) 与 [OpenCC](https://github.com/BYVoid/OpenCC)。完整学术与开源引用见 [CITATIONS.md](CITATIONS.md)。
- **著作权**：应用图标与高峰客语方案作者为 **叶月绘梨依**。

## 许可与隐私

- 开源协议：[LICENSE](LICENSE)
- 隐私说明：[PRIVACY.md](PRIVACY.md)
