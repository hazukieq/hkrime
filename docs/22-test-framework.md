# 输入法测试体系与验收

## 测试分层

这里的层级描述执行环境。跨仓库 `gate.py --level` 的 L0–L3 仍表示触发时机和任务范围。两者独立。按 [Google 软件工程测试章节](https://abseil.io/resources/swe-book/html/ch11.html) 把断言放在能够观察结果的最小环境，并保留系统边界测试。

| 层 | 责任域与风险 | 实际判据 | 未覆盖的边界 |
|---|---|---|---|
| L0 原生与语料 | 核心、解码 | CTest 自学习审计、9 键与 12 键六种输入形式矩阵、完整跨度、Top-1/4/5/12/48、MRR、CER、音节推进及撤回 | 不测 Android 窗口和手势 |
| L1 JVM 契约 | 编辑器、状态机 | EditorInstance、CompositionSession、硬键盘数字槽位与 FakeInputConnection，分别检查文本、composing、重试、误提交、回退与焦点 | 返回键来源和撤销操作在契约层模拟，不代表物理键盘事件已经派发 |
| L2 JVM 视图 | 键盘、候选 | API 33 Robolectric、真实 View 测量、同一多指驱动、边界点击、滑动、长按、UnderlineSpan、列表重绑定和可见矩形 | 跳过部署和 Android JNI，弹窗只验证锚点计算 |
| L3 设备 | 移动端集成 | 真实 IME、JNI、宿主文本及 composing 终态，独立进程双编辑器再查提交次数、焦点与切换 | 模拟器不能证明真机性能、OEM 行为或 Release 签名与 ABI |

新功能先列出可观察失败，再选层。候选正确性用冻结数据，避免以自身输出生成答案。端到端保留一条连续旅程，依次检查退格、十二键候选条、面板确认、全键布局、切换方案。耗时与比例以实测为准。原有 JNI 压测与外部编辑器测试继续作为深度回归。

## 可复现入口

从 hkrime 目录执行。需要 JDK 17、SDK 33。首次运行 Robolectric 需要获取 Android 运行时依赖。仅在隔离测试设备执行设备用例，测试会写入应用学习数据、方案与系统 IME 设置。

```bash
export JAVA_HOME="$HOME/openjdk/openjdk17"
(cd ../hkrime-validation && python3 gate.py selftest matrix jvm)
./gradlew testDebugUnitTest --tests '*EditorCommitContractTest*'
./gradlew testDebugUnitTest --tests '*RobolectricTest*'
./gradlew atdApi33DebugAndroidTest -Pandroid.testoptions.manageddevices.emulator.gpu=swiftshader_indirect -Pandroid.testInstrumentationRunnerArguments.class=com.hazukieq.hkrime.ImeEndToEndSmokeTest
(cd ../hkrime-validation && python3 gate.py android)
```

ATD 需要 API 33 AOSP ATD 镜像。独立的 android 阶段还需要 hkrime-test AVD、inputprobe、Pillow、NDK，见 [跨端环境](../../hkrime-validation/GATES.md)。用指定的专用设备替代 ATD 时，先确认 adb 序列号和测试包。新安装要按工程流程授予文件访问并选中 IME，测试结束后复核默认 IME。测性能前先用真实按键建立非空候选，再运行 `python3 tools/perf-gate.py --serial SERIAL`。查同次日志的 n、count 与进程标识，空候选或缺失指标须单列。

## 定位和诊断

自绘按键用动作名或原子序列定位，例如 `key:BackSpace`、`key:d,e,f`。候选条用 `bar:word:文本`，工具栏用 `bar:符号`。左列限定 candidate_group_list 再查读音，右列查 `candidate:文本`。等待当前节点可见，布局切换后重新查找。

Debug 接收器要求发送者持有系统 DUMP 权限。以下命令只适用于测试设备。应用私有文件会覆盖上次快照，隐藏或私密输入状态返回空节点。不要上传文件、日志或语料。

```bash
adb -s "$SERIAL" shell am broadcast -a com.hazukieq.hkrime.DEBUG_DUMP_LAYOUT -p com.hazukieq.hkrime
adb -s "$SERIAL" shell run-as com.hazukieq.hkrime cat files/layout-dump.json
```

`nodes` 每项依次为控件 ID、语义名称、屏幕左上角 x/y、宽、高。矩形裁剪到可见区域。预编辑以 preeditShowing 和 preedit 记录，不读取宿主文档。菜单切换后丢弃旧坐标。Release 不含调试接收器、宿主 Activity 或测试驱动，正式无障碍节点保留。

## 验收与改进

参考 [ISO/IEC/IEEE 29119-2 的测试过程说明](https://www.iso.org/standard/79428.html) 和 [TMMi 模型](https://www.tmmi.org/tmmi-documents/)，采用下列项目内流程。未做正式符合性审核。

1. 变更作者记录受影响的风险编号、方案能力、资产版本及回归入口。维护者评审失败判据，冻结语料和阈值变更要保留理由及旧值。
2. 运行者留存每阶段命令、版本、输入摘要、日志、耗时、跳过和首次失败。对失败区分产品缺陷、测试缺陷、环境阻断。空测试、缺少必需套件、跳过以及异常退出均不能计为通过。
3. 责任域维护者提交最小复现和回归断言，复测原失败阶段，再检查同一组版本的跨端 L3。重试成功仍保留首败记录。按版本复盘重复故障、漏检、耗时和未覆盖风险。
4. 发布审核人核对 summary.json 的 planned、finished、assurance、repos 和 artifacts。选测成功仅适用于所选范围。完整自动化证据之外还须核对真实设备、生产 ABI、签名包、隐私及性能。未获得证据的项目列为待核查。
