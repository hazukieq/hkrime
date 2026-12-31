# JNI 库与符号契约

## 当前库

| 项 | 值 |
|---|---|
| App 库（arm64-v8a） | `app/libs/arm64-v8a/libhkrime_jni.so` |
| App 库（x86_64） | `app/libs/x86_64/libhkrime_jni.so` |
| 构建入口 | `../hkrime-jni/script/build.sh --abi all`，默认 Release |
| 核心引擎 | `../hkrime-core`（零外部依赖纯 C++17，内置 TOML 解析、mmap `.hkdict`、Viterbi + KenLM + INT8 GRU 神经精排、`*.hkudb` 用户词库、运行时模糊音/纠错、原生繁简与联想；彻底移除旧版 `librime` / Boost / OpenCC / LevelDB / yaml-cpp / glog） |
| 大小 | `arm64-v8a`: **2,661,344 B**；`x86_64`: **2,868,040 B** |
| SHA-256（arm64-v8a） | `a8195b76be601c7e6fd14366857b4e4e1467fb0a0c4264191067ff3a771156f8` |
| SHA-256（x86_64） | `5bb22a04a122a652b29e1ec6e4d7828c97eb74d170af5931eca496f702f2576c` |
| JNI 契约 | 源码声明 **52**，导出 **52**，缺失/额外/`Java_com_osfans_trime_` 残留均为 **0** |
| ELF LOAD 对齐 | 三个 LOAD 段均为 `0x4000`（16 KB），由 `-Wl,-z,max-page-size=16384` 生成 |

当前 ELF LOAD 对齐与 APK 的 `zipalign -c -P 16 4` 检查均已通过。
APK 的 zipalign 检查与 ELF 的 LOAD 对齐是不同检查，Release 发版时须对实际产物同时核验。

## 接口与原子快照协议

Kotlin JNI 声明位于 `core/nativeengine/HkCoreNative.kt`（与 `../hkrime-jni/kotlin/HkCoreNative.kt` 保持 1:1 同步），适配器为 `core/nativeengine/HkCoreEngineAdapter.kt`，对外门面为 `core/Hkrime.kt`；Native 导出符号统一使用 `Java_com_hazukieq_hkrime_core_nativeengine_HkCoreNative_*` 命名。

当前共 52 个 JNI 导出（已接入 REC-0002 闲置方案驱逐、REC-0003 独立词典编译/只读预热/事务发布、候选动态 preedit 以及通用 `[transliteration]` 转写接口）：

1. **引擎、部署、回收与诊断（14 个）**　`engineCreate`、`engineDestroy`、`engineDeploy`、`prepareDictionaries`、`engineOpenPrepared`、`engineSetIdleEviction`、`engineTrimIdle`、`engineResourceStats`、`engineIsSchemaWarm`、`engineFlush`、`engineListSchemas`、`engineSyncDir`、`setLogLevel`、`prepareSchemaReadOnly`（连同 `preparedSchemaDestroy` 见下）
2. **会话与输入（16 个）**　`sessionCreate`、`sessionCreatePrepared`、`sessionDestroy`、`sessionSelectSchema`、`sessionSelectPrepared`、`sessionKeyEvent`、`sessionPushTokens`、`sessionPushUnit`、`sessionTransformLast`、`sessionConfirmSpan`、`sessionLockPrefixSyllables`、`sessionSelectCandidate`、`sessionReset`、`sessionEditorBoundary`、`sessionSetFlags`、`sessionGetFlags`
3. **只读预热生命周期（1 个）**　`preparedSchemaDestroy`（`prepareSchemaReadOnly` 见第 1 组）
4. **查询、配置与学习（18 个）**　`sessionSnapshot`、`sessionCandidatePreedit`、`sessionSupportsSentences`、`sessionQuerySyllableChars`、`sessionSidebarSyllables`、`sessionQueryTextReading`、`sessionScoreText`、`sessionRecordSelection`、`sessionLastTransaction`、`sessionUndoTransaction`、`sessionRecordCommit`、`sessionLearnPhrase`、`sessionRecordCorrection`、`sessionSetTableOptions`、`sessionSetFuzzyRules`、`sessionSetToneTrigger`、`sessionSetToneDisplayMode`、`sessionIsAwaitingTone`
5. **手写（3 个）**　`hwOpen`、`hwRecognize`、`hwClose`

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

`../hkrime-jni/script/build.sh` 在每次 Release 构建后会自动校验 52/52 符号数与 16 KB ELF LOAD 对齐。只改 App/主题时不重编 `.so`。构建步骤见 [11](11-native-build-performance.md)。
