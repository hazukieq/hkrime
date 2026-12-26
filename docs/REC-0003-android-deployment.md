# REC-0003 · Android 独立词典编译与方案按需激活

**状态**　待实施。基线为 App 051a42a、JNI 73364db、core bfa1e5b。闲置自动驱逐依赖 core d5b192b 的 REC-0002 提案。本文不改变现有 APK 行为。

## 1. 目标和实测依据

vivo V2520A 在全量部署后，8 个独立 hkdict 文件映射的 PSS 合计 204516 KiB，约 199.7 MiB。该设备的通用客语只共享 user_dict_name，自有词典必须保留。不能用内置方案的目标数替代设备实际目标数。方案切换、词频学习、撤回、隐私模式和多键确认应维持原有语义。

优先消除 IME 进程中的词典编译，再让未使用的方案只保留元数据。独立进程可隔离编译堆，但旧引擎、编译进程和新代资源仍可能同时存在。必须同时报告两个进程的 PSS、峰值与存活时间。

## 2. 当前调用链和风险

- [Hkrime.deployOffLock](../app/src/main/java/com/hazukieq/hkrime/core/Hkrime.kt#L326) 在后台创建独立句柄，但执行仍在 IME 所在进程。旧会话可在编译期间继续学习。入口的 flush 返回值未作为发布条件，单次提前刷盘不能覆盖中途新增的学习。
- [HkCoreEngineAdapter](../app/src/main/java/com/hazukieq/hkrime/core/nativeengine/HkCoreEngineAdapter.kt#L107) 的 deploy 和 createAndDeployDetached 都调用 engineDeploy。attachDeployedEngine 先销毁旧引擎再创建新会话。直接替换成懒加载会把读盘、建索引和首次激活失败带入锁内。同步 selectSchema 也需改造。
- [HkrimeApplication](../app/src/main/java/com/hazukieq/hkrime/HkrimeApplication.kt#L15) 在进程启动时初始化偏好及日志，Debug 下会重置诊断文件。编译进程必须提前分流，避免覆盖主进程诊断。检查合并后的 Manifest 和初始化 Provider。
- [HkrimeService.onTrimMemory](../app/src/main/java/com/hazukieq/hkrime/ime/core/HkrimeService.kt#L437) 目前清理界面快照与闲置键盘。后续要增加原生回收请求，不能直接在主线程释放大型资源。

## 3. 进程和接口边界

建议使用仅显式绑定的应用私有 Service，放在 [AndroidManifest.xml](../app/src/main/AndroidManifest.xml) 的 application 下。沿用用户配置的数据目录和应用权限。参见 [Android service 属性](https://developer.android.com/guide/topics/manifest/service-element) 和 [绑定服务生命周期](https://developer.android.com/develop/background-work/services/bound-services)。

```xml
<service
    android:name=".deploy.DictionaryBuildService"
    android:process=":dict_builder"
    android:exported="false" />
```

|位置|职责|
|---|---|
|IME 进程 DeployCoordinator|统一接收冷启动、设置、广播、同步后的部署请求。保存请求代号、规范目录、配置版本与当前已发布代次。独占用户库、学习缓存、Session 和 UI。|
|编译进程 DictionaryBuildService|通过 Messenger 或 AIDL 接收小型请求，单工作线程串行调用 hk_prepare_dictionaries。只写词典产物与构建清单，不创建输入会话、不加载个人模型、不写用户库。|
|JNI 桥|新增 prepareDictionaries(dataDir,userDir,force) 和 engineOpenPrepared(enginePtr,initialSchema)。前者返回构建状态，后者只在主进程使用。后续按驱逐接口增加 engineTrimIdle。同步 HkCoreNative.kt、hkrime_jni.cc、build.sh 的导出验收及契约文档。|
|Core|保持现有 hk_engine_deploy ABI。准备与激活分开，继承依赖只解析元数据，按目标指纹和索引策略共享。补充只读资源预热能力，避免在锁内首次打开大词典。|

跨进程仅传请求代号、数据目录标识、配置版本、强制标志及结构化结果。禁止传原生指针、明文输入、候选、模型或整份词典。主进程校验目录来源和返回代次。编译器使用单写锁；相同请求合并，构建期间出现更新则追加最新一次，不能丢掉强制重建意图。最后一个客户端解绑后释放任务和原生资源，单独测量缓存进程何时被回收，不假设解绑会立即归还全部内存。

## 4. 准备、激活和切换

1. **冷启动。** 在后台创建候选 Engine，通过 hk_engine_open_prepared 打开目录，用当前有效偏好选定目标，明确校验其首次激活。目录打开成功不代表词典存在。有效热启动不绑定编译服务。仅当产物缺失、指纹过期或损坏时提交构建。当前按目录构建的接口可以先用于全量准备，后续再加按依赖目标补建。冷启动未就绪时沿用 maintenancePending、按键保护和延迟通知。
2. **热重建。** 保持旧引擎接收输入。后台工具构建后，主进程在锁外用独立句柄读取新目录，不提前创建可写学习副本。每次用户切换方案、目录或隐私状态都更新请求版本。过时结果只释放，不覆盖当前选择。全程禁止主线程 join。
3. **预热。** 当前 Engine::Activate 同时绑定词典、模型和用户库。应先拆出只读预热步骤，按目标加载词典、索引、分词器与只读权重。后台不得并发调用正在输入的 Engine。只读资源通过独立准备对象移交，不能让两个引擎同时保存同一份学习文件。
4. **学习交接。** 等待无组合、无待提交文本、无同步和刷盘任务。用 ENGINE_LOCK 保护状态迁移，在后台串行执行最终刷盘，检查结果。刷盘后禁止旧会话继续写入，直到新会话接管或失败恢复。若仍允许输入，则必须比较学习版本，变更后重新交接。不能让最后一笔选择、撤销或自造词在重部署时消失。
5. **事务发布。** 先在临时状态创建目标 Session，恢复隐私、ASCII、声调、模糊规则、形码选项及学习门控，验证快照。锁内只复核代次、焦点、组合状态及指针并交换完整状态。成功才刷新方案元数据、键盘和候选，随后释放旧会话和引擎。失败销毁临时对象，原会话继续可用。避免先 destroy 再 createSession。
6. **普通切换。** 已激活目标直接切换。首次使用时后台预热，完成前保留原方案。成功后才清理原码及更新偏好。A→B→C 的迟到 B 回调不能覆盖 C。键盘隐藏和内存压力按 REC-0002 回收闲置项，受保护的会话、学习事务与当前组合不可驱逐。

## 5. 失败处理和交付顺序

|情形|处理和验证|
|---|---|
|编译进程退出、Binder 断开、超时|按请求代号收敛到一次失败，解绑并丢弃迟到回调。旧会话可输入。冷启动提供有界重试及诊断，不自动在 IME 进程重编。|
|磁盘满、文件损坏、编译中源数据变更|校验构建结果和指纹。当前 API 按单文件原子替换，整批回滚需新增独立输出目录和已提交代次清单，不能直接把临时 userDir 当作真实学习目录。|
|刷盘失败、焦点变化、隐私模式切换|中止或延期发布，保留旧代和未保存状态。禁止向新客户端发放旧提交。隐私模式不得写神经学习缓存或个人语料。|
|JNI 不匹配或回归|按完整版本回退 App 与两份库。分别设置进程编译、按需激活和自动驱逐开关，记录实际路径。禁止在新路径失败后静默走旧的全量入口。|

**交付顺序**　先补事务切换与失败注入，再接入独立编译和只读目录，随后完成异步预热和按需切换，最后联动闲置驱逐。每一步都要通过下一节的相应用例才启用默认开关。

## 6. 放行标准

- 有效热启动编译 0 次，IME 进程全路径构建 0 次。公开 8 套全量构建 6 个唯一目标，设备自定义方案按真实依赖图计数。初始只映射目标必需词典和模型，枚举设置列表不触发激活。损坏目标不能影响原有组合和会话。
- 同设备、同模型、同学习快照至少 5 次，测空目录、热启动、单词典变更、强制部署、切遍方案、回到首方案、空闲 65 秒和 10 次连续部署。记录两个进程同一时刻的 PSS 总和及各自高水位，区分干净文件页、匿名内存、SwapPss。报告首选可见延迟和按键 P50/P95/P99。内存口径见 [Android 进程内存说明](https://developer.android.com/topic/performance/memory-management)。
- 在编译中执行输入、撤销、同步、切焦点、切隐私、杀构建进程、模拟写失败，验证旧引擎可恢复，最终学习重启后可读。真实编辑器验证部分选词剩余码、拼音确认、DEL、候选条与展开首屏、单次提交。音码学习与形码用户词库分别验证。
- 按工作区依次执行完整 CTest、双 ABI Release JNI 构建、符号逐名核验、16 KiB 对齐、真实语料零跳过、x86_64 模拟器和 arm64 真机。保留旧版基线与失败路径证据，确认服务解绑后没有常驻构建任务。
