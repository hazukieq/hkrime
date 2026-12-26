# JNI 库与符号契约

## 当前库

| 项 | 值 |
|---|---|
| App 库（arm64-v8a） | `app/libs/arm64-v8a/libhkrime_jni.so` |
| App 库（x86_64） | `app/libs/x86_64/libhkrime_jni.so` |
| 构建入口 | `../hkrime-jni/script/build.sh --abi all`，默认 Release |
| 核心引擎 | `../hkrime-core`（零外部依赖纯 C++17，内置 TOML 解析、mmap `.hkdict`、Viterbi + KenLM + INT8 GRU 神经精排、`*.hkudb` 用户词库、运行时模糊音/纠错、原生繁简与联想；彻底移除旧版 `librime` / Boost / OpenCC / LevelDB / yaml-cpp / glog） |
| 大小 | `arm64-v8a`: **2,448,376 B**；`x86_64`: **2,624,312 B** |
| SHA-256（arm64-v8a） | `ef353b62ff6c890f1e53115feef5fe15f922e44e3640709c03f92c15a886a704` |
| SHA-256（x86_64） | `5d937b915b3783ddb6459526922ce885ea44f4aa808b823a2e9c3b0afd379aa1` |
| JNI 契约 | 源码声明 **36**，导出 **36**，缺失/额外/`Java_com_osfans_trime_` 残留均为 **0** |
| ELF LOAD 对齐 | 三个 LOAD 段均为 `0x4000`（16 KB），由 `-Wl,-z,max-page-size=16384` 生成 |

当前 ELF LOAD 对齐与 APK 的 `zipalign -c -P 16 4` 检查均已通过。
APK 的 zipalign 检查与 ELF 的 LOAD 对齐是不同检查，Release 发版时须对实际产物同时核验。

## 接口与原子快照协议

Kotlin JNI 声明位于 `core/nativeengine/HkCoreNative.kt`，适配器为 `core/nativeengine/HkCoreEngineAdapter.kt`，对外门面为 `core/Hkrime.kt`；Native 导出符号统一使用 `Java_com_hazukieq_hkrime_core_nativeengine_HkCoreNative_*` 命名。

当前共 36 个 JNI 导出。共享词典构建与按需打开接口属于核心 C API，本轮不增加 Android JNI 导出。Android 保持原部署入口，复用核心的词典构建、索引和 KenLM 共享优化。

1. **引擎与诊断（7 个）**　`engineCreate`、`engineDestroy`、`engineDeploy`、`engineFlush`、`engineListSchemas`、`engineSyncDir`、`setLogLevel`
2. **会话与输入（12 个）**　`sessionCreate`、`sessionDestroy`、`sessionSelectSchema`、`sessionKeyEvent`、`sessionPushTokens`、`sessionConfirmSpan`、`sessionLockPrefixSyllables`、`sessionSelectCandidate`、`sessionReset`、`sessionEditorBoundary`、`sessionSetFlags`、`sessionGetFlags`
3. **查询、配置与学习（14 个）**　`sessionSnapshot`、`sessionSupportsSentences`、`sessionQuerySyllableChars`、`sessionSidebarSyllables`、`sessionQueryTextReading`、`sessionScoreText`、`sessionRecordCommit`、`sessionLearnPhrase`、`sessionRecordCorrection`、`sessionSetTableOptions`、`sessionSetFuzzyRules`、`sessionSetToneTrigger`、`sessionSetToneDisplayMode`、`sessionIsAwaitingTone`
4. **手写（3 个）**　`hwOpen`、`hwRecognize`、`hwClose`

`sessionSnapshot(sessionPtr, maxCandidates)` 单次 JNI 往返即返回完整 `HkSnapshotData`（SoA 结构体）：
- 会话元信息：`schemaId`、`schemaName`、`isComposing`、`isAsciiMode`、`rawInput`、`preedit`、`caretPos`、`confirmedEnd`、`commitText`、`hasMore`
- 平铺候选列：`displayTexts[]`、`rawTexts[]`、`readings[]`、`comments[]`、`consumedEnds[]`、`kinds[]`

字符串转换统一经 `hkrime-jni/jni/jni_utf8.h`（UTF-16 编解码），规避 JNI Modified-UTF8 对 4 字节 Emoji 与 CJK 扩展区汉字的编码损坏。所有调用方必须持有 `Hkrime.ENGINE_LOCK`。

## 检查

在 `hkrime/` 执行：

```bash
stat -c '%n: %s bytes' app/libs/arm64-v8a/libhkrime_jni.so app/libs/x86_64/libhkrime_jni.so
sha256sum app/libs/arm64-v8a/libhkrime_jni.so app/libs/x86_64/libhkrime_jni.so
readelf -lW app/libs/arm64-v8a/libhkrime_jni.so | grep LOAD
nm -D --defined-only app/libs/arm64-v8a/libhkrime_jni.so | grep Java_com_hazukieq_hkrime | wc -l
```

`../hkrime-jni/script/build.sh` 在每次 Release 构建后会自动校验 36/36 符号数与 16 KB ELF LOAD 对齐。只改 App/主题时不重编 `.so`。构建步骤见 [11](11-native-build-performance.md)。
