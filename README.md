# Dimensional Ripper

当前版本：**1.1.24-adaptive-rc1**（源码候选版，基于 NeoForge 1.21.1）

Dimensional Ripper 是一个面向 Minecraft **1.21.1 / NeoForge 21.1.x** 的服务端多线程优化模组。它把原版集中在主线程的维度 Tick、实体 AI、方块实体、区块环境、地形生成、区块编解码与发包等工作拆分到独立维度循环和细粒度工作线程中，在保持原版玩法与存档格式的前提下提升多核利用率。

> 本模组全部优化都发生在**服务端逻辑**，不修改客户端渲染、画面或资源。
> 当前为 RC 候选版本，请先备份存档并使用**独立存档副本**测试。

---

## 环境要求

- Minecraft **1.21.1**
- NeoForge **21.1.x**（开发基线 21.1.244）
- JDK **21**
- Gradle **8.10**（仓库自带 wrapper）

## 兼容性警告

> **不兼容警告**：本模组**不建议与任何其他多线程优化模组或跨维度交互类模组同时使用**。经实际测试，与这类模组共同加载可能发生冲突并导致崩溃。若需使用本模组，请单独加载，或移除其它多线程优化模组 / 跨维度交互模组。

---

## 快速开始

### 作为模组使用

1. 安装 NeoForge 21.1.x 服务端/客户端（Minecraft 1.21.1，JDK 21）。
2. 将构建产物 `build/libs/dimensionalripper-<版本>.jar` 放入 `mods/` 目录。
3. 启动服务器/客户端即可，**默认启用**维度并行与分片并行，无需额外配置。
4. 修改设置的指令需要权限等级 2（OP）。

> 不要同时放入 `-sources.jar`；它只用于查看源码。

### 从源码构建与运行

```bash
./gradlew build
# 产物：build/libs/dimensionalripper-<版本>.jar

# 开发环境启动客户端 / 服务端
./gradlew runClient
./gradlew runServer
```

- 本机需要能够访问 Mojang 元数据服务；如果使用系统代理，可在 `gradle.properties` 中取消代理 4 行注释（默认注释状态，直连可访问时保持注释）。
- `gradle.properties` 中的 `org.gradle.java.home` 可按本机 JDK 21 路径自行设置。
- 开发测试时可在 `build.gradle` 的 `runs.client.jvmArguments` / `runs.server.jvmArguments` 中追加下面的实验参数。

---

## 优化原理与实现方式

### 总体架构

```
主线程（协调者）
 ├─ 全局 TPS 采样 / 故障回退调度
 ├─ 跨维度传送队列（DimensionChangeQueue）
 ├─ 连接路由与玩家列表维护
 └─ 为每个 ServerLevel 调度独立循环
        │
        ▼
LevelTickLoop（每个维度一个常驻循环）
 ├─ 排空玩家包队列 → 抢占连接 gate → 世界 tick → 连接 tick
 ├─ 区块维护 / 卸载 / 发送 / 生成推进（带时间预算的切片）
 ├─ 阶段屏障：实体 → 方块实体 → 区块环境 三个并行阶段
 │     └─ FineGrainScheduler：WorkFence + PostExecuteQueue + ShardGate + ShardTuner
 ├─ 地形与区块生命周期管线（HolderMachine / TerrainScheduler / ChunkDriver / ...）
 └─ TPS / MSPT / 采样统计
```

核心设计目标：

1. **维度隔离**：每个维度独立推进，一个维度卡顿不阻塞其它维度。
2. **有界并行**：所有并行阶段都有明确的分片、屏障、超时与收口，不允许无界提交或跨拍悬挂。
3. **可观测**：TPS/MSPT、各阶段耗时、分片/掉拍、队列、发送、地形、追踪等均有计数与采样。
4. **可回退**：关键新路径都有实验开关或 `disable*` 回退参数，异常时降级到原版串行或旧路径。

### 1. 维度独立 Tick 与调度

- **独立循环**：每个 `ServerLevel` 由 `LevelTickLoop` 在共享调度线程池上按 50ms 固定节拍推进（`deadline += 50ms`，避免 Windows 唤醒延迟累积导致 TPS 漂移到 19.7）。
- **单链保证**：`scheduleLock` + `epoch` 票号 + 当前 tick 任务引用，保证同一维度永远不会出现两条并列 tick 链。
- **连接互斥**：玩家连接通过 `ConnectionRoute.gate` 与维度 worker 互斥；主线程与维度线程不会互相等待对方的连接锁。
- **线程伪装**：`DimThreadCore` / `ServerChunkCacheMixin` 在维度 worker 与子任务中临时伪装 `mainThread`，让原版同步读取路径可用，同时规避原版线程检查。
- **空闲退避与负载合并**：连续空闲时维护切片按 2ms→10ms→16ms 退避，并跳过重复的完整轮询；有队列任务、发送、生成或主线程等待时自动恢复。
- **时间预算**：维护切片、发送、生成推进、额外检查点都有单次和每 50ms 预算，防止单个维度长期占用调度线程。
- **玩家包让出**：每处理 32 个玩家包检查一次维度需求，有积压且预算允许时短暂让出包处理上下文，先推进区块工作再继续。

### 2. 实体并行

- **并行范围**：仅原版 `LivingEntity`（村民、动物、怪物等）进入并行；玩家、掉落物、箭、经验球等非生物实体与模组生物保持串行。
- **分片方式**：按 `entity.getId() & (groups - 1)` 分片；`ShardTuner` 根据历史耗时自适应分片数，`ShardGate` 做跨拍重入保护，阶段末等待全部已提交分片收口。
- **小批次自适应**（`EntityBatchPolicy` / `AdaptiveBatch`）：可并行实体 ≤32 直接由维度线程执行；>128 走原并行路径；33~128 在并行与直跑之间交替测量单位耗时并自适应选择，直跑出现慢批次时优先并行。
- **线程安全加固**：实体查找表、区块内实体表、section 容器换为并发结构；实体 section 分片读写锁；村民 AI 的 `Brain`、最近实体传感器、寻路、床位/工作点竞争、八卦消息等均有专门 Mixin；新增 `SensorSort` 优化传感器排序。
- **门与方块通知延后**：并行子任务中的生物开门（`DoorCommitMixin`）与 `ServerLevel.sendBlockUpdated`（`BlockNotificationMixin`）不再在工作线程直接改世界，而是通过 `PostExecuteQueue` 延后到所属维度线程执行，并校验门状态是否仍匹配，消除 `recursive call to sendBlockUpdated` 等并发冲突。
- **批量击杀保护**：`BulkKillGuard` / `KillCommandMixin` 对大批量击杀做保护与观测，避免一次性同步移除大量实体把主线程冻结数十秒。
- **碰撞优化**：实体间碰撞默认关闭（`nocollide`，省去 O(n²) 开销），碰撞查询本身并行执行。
- **跨维度传送**：实体换维度统一投递到 `DimensionChangeQueue`，由主线程/目标维度在正确线程执行。

### 3. 方块实体（机器）并行

- 原版方块实体按区块聚合为 `MachineBatch`：同区块内保持收集顺序，跨区块按机器数量分配到执行组，并用区块锁保护；阶段末统一收口。
- **保守串行黑名单**：漏斗、投掷器、发射器、雕刻书架、合成器、蜂巢等跨容器或共享世界级随机源的方块实体**有意串行**（见 `SerDesFilter.BLACKLIST`），黑名单内置不可通过命令修改。
- **第三方模组 TE** 默认串行，可用 `/dimensionalripper tewhitelist <注册名>` 临时放行；重启服务器自动清空。
- **POI 并发化**：村民找床/找工作点查询不再排队等待全局锁。

### 4. 区块环境并行

- 每个区块的随机刻（植物生长、水流、岩浆、红石脉冲等）与流体 tick 按区块坐标分片并行，使用线程本地随机源，X/Y/Z 独立抽样。
- 区块加载/卸载、`DistanceManager` ticket 管理、`LevelTicks` / `BinaryHeap` 计划刻、实体追踪均做了并发化或按维度加锁；距离更新与实体追踪共用所属维度的可重入锁。
- **爆炸**统一串行执行，防止并发写坏区块数据。

### 5. 地形生成与区块生命周期管线

这是相对早期版本新增的重型子系统，覆盖区块从“需求 → 生成 → 光照 → FULL → 编码 → 发送 → 卸载保存”的完整链路：

- **阶段与持有**：`HolderMachine` / `HolderLife` / `LayerMachine` / `HolderStagesMixin` 等接管区块生成需求、阶段占用、完成发布、引用计数、原型区块转换与发送依赖。
- **生成调度**：`TerrainScheduler`、`TerrainCompute`、`TerrainIO`、`TerrainPacing`、`ChunkDriver`、`DecodeLane` 把地形/特征/雕刻/IO 分阶段并行，并带队列、并发上限、限流与失败回退；地形阶段默认并行（`FEATURES` 特征阶段可通过 `-Ddimensionalripper.terrainComputeFeatures=true` 打开）。
- **光照**：`LightLayers` / `LightPulse` / `ThreadedLevelLightEngineInvoker` 支持光照双层推进与并行，忙时回退串行。
- **FULL 转换与卸载保存**：`FullChunkConversion` 将 FULL 转换下放到后台；`ChunkUnloadOffload` / `UnloadBudget` / `UnloadWrites` / `UnloadSet` 接管区块卸载与保存，支持独立 IO 绑定与预算。
- **区块编码与发包**：`ChunkWire` / `PacketBody` / `SectionPayload` / `BodyCodec` 支持后台区段编码与 NBT 快照；`SendPlan` / `SendWindow` / `WireOrder` 负责发送计划、窗口与顺序；`FullPacketMixin` 支持完整包体预编码（需实验开关）。
- **推进与唤醒**：`ProgressLane` 在维度线程拿到执行权后按预算推进 FULL 构建/待发送区块，并合并唤醒维度调度器，不新建线程。

### 6. 玩家包、实体追踪与预取

- **移动包优化**：`MoveGrid` / `GridView` / `TrackingBounds` / `MoveGridDirtyMixin` 优化大量玩家/假人移动时的追踪候选计算；不可用或剔除效果不足时自动回退原追踪视图。
- **追踪快照缓存**：`ViewMemo` / `TrackingViewMemoMixin` 缓存不可变视野几何查询（需 `experimentalViewMemo`）。
- **完整包体**：`FullPacketMixin` / `FullPacketSendMixin` 在连接实际进入网络编码路径后投递完整包体预编码；无消费确认时自动恢复原路径探测。
- **区块预取**：`ChunkPrefetcher` 根据玩家位置与朝向预取额外区块；同拍去重 + 过载时自动缩减预取深度（可用 `/dimensionalripper prefetch off` 关闭）。
- **传送门**：`PortalProcessor` 统一接管下界门、末地门与模组传送门（内置暮色森林适配，其它模组门走“目标区块未就绪则延后重试”兜底），未就绪时投递 ticket、清冷却并延后一 tick，禁止在维度 worker 同步搜索/生成远处区块。

### 7. 保存、停机与批量登录

- **保存收口**：保存前通过 `ServerManager.freeze` 暂停全部维度并等待当前 tick 收口，`SaveBatch` 并行保存各维度并由 `WorkFence` 等待全部写入完成，完成后 `thaw` 恢复。
- **停服安全**：`stopLoopsAndWaitIdle` 先终止下一次调度再等待当前 tick 结束；房主退出走 `IntegratedServerHaltMixin` 与 owner 停服收口，避免原版 `IntegratedServer.halt` 的 `executeBlocking` 跨线程死锁（历史“保存世界中”卡死问题）。
- **批量假人兼容**：`FakePlayerBatchMixin` 在 FakePlayerTester 批量登录前让主世界与目标维度在安全点交回控制权（上限 5 秒，超时拒绝整批），其它维度继续运行；可用 `-Ddimensionalripper.disableBatchCompat=true` 关闭。

### 8. 故障降级与安全边界

`FaultGuard` 采用三级保护：

1. **类型隔离**：子任务中某实体/方块实体类型抛异常后记入隔离集合，该类型后续走串行；
2. **单维度降级**：某维度连续 5 拍子任务失败则对该维度关闭细粒度并行；
3. **全局回退**：维度连续失败或屏障超时后，主线程在确认安全（等待区块/维度空闲）后关闭细粒度、停止全部维度循环并回到原版串行。

已知边界：

- 并行实体间跨区域远程交互、长距离传送、第三方模组任意写入/共享状态仍可能存在竞态；第三方 TE 默认串行即为降低此类风险。
- 大批量击杀/大批量实体同时死亡可能造成主线程长冻结（日志会记录 `Can't keep up`），建议分批处理。
- 并行开关切换（`fine on/off`、`fine sharded on/off`）要求主线程执行并等待维度空闲；超时会拒绝切换。
- 极端大量实体场景可能产生巨量客户端声音池告警（`Maximum sound pool size reached`），属于客户端音效通道限制。

---

## 指令

除 `status` 外均需权限等级 ≥2。

| 指令 | 说明 |
|---|---|
| `/dimensionalripper status` | 查看主线程与当前维度 TPS、工作 MSPT、细粒度/分片/禁碰撞开关、故障原因、掉拍分片累计、排队或执行中任务等 |
| `/dimensionalripper fine on\|off` | 开关维度内细粒度并行（实体 / 方块实体 / 区块环境）；先等待维度空闲再切换 |
| `/dimensionalripper fine sharded on\|off` | 开关分片并行（实体 / TE / 区块环境，默认开启） |
| `/dimensionalripper nocollide on\|off` | 开关实体间碰撞优化（默认开启） |
| `/dimensionalripper prefetch on\|off` | 开关额外区块预取 |
| `/dimensionalripper trackingcache on\|off` | 开关移动追踪快照缓存 |
| `/dimensionalripper perf [on\|off\|reset]` | 查看 / 开关 / 重置性能诊断（锁争用、分片调整、门请求、通知、队列、预取等） |
| `/dimensionalripper terrain` | 查看地形调度与阶段并行统计 |
| `/dimensionalripper terrain reset` | 重置地形调度与阶段并行统计 |
| `/dimensionalripper tewhitelist <注册名>` | 将第三方模组方块实体加入并行白名单（如 `stresskit:heavy_furnace`），重启自动清空 |
| `/dimensionalripper teunwhitelist <注册名>` | 从并行白名单移除 |
| `/drsample` | 采样 60 秒并在聊天中返回各维度对比图；报告写入服务端目录 `dimensionalripper/reports/tick-<时间戳>/` |

> 白名单说明：第三方模组 TE 默认串行；原版保守串行黑名单为内置硬编码，不支持命令增删。

---

## 实验与回退开关（JVM 参数）

以下参数需在启动 JVM 时传入（开发环境加到 `runs.*.jvmArguments`，正式服务端加到 `user_jvm_args.txt` 或启动脚本）：

### 实验功能（默认关闭，按需开启）

| 参数 | 说明 |
|---|---|
| `-Ddimensionalripper.experimentalHolderLife=true` | Holder 生命周期接管（区块需求/阶段占用/发布/引用计数/原型转换/保存与发送依赖），依赖 `experimentalHolderMachine` 语义，异常时回退 |
| `-Ddimensionalripper.experimentalFullPacket=true` | 连接进入网络编码路径后投递完整包体预编码 |
| `-Ddimensionalripper.experimentalMoveGrid=true` | 移动追踪候选网格优化；不可用或剔除不足时回退原追踪视图 |
| `-Ddimensionalripper.experimentalLightLayers=true` | 光照双层推进/并行 |
| `-Ddimensionalripper.experimentalFullPriority=true` | FULL 候选任务提前注册与提前执行机会（同一原子领取标记保证只执行一次） |
| `-Ddimensionalripper.experimentalViewMemo=true` | 追踪视野几何查询缓存（移动网格不再自动带视图缓存，需单独开启） |

> 实验参数需要重启生效；异常时去掉对应参数即可恢复。历史版本中的 `experimentalHolderMachine`、`experimentalChunkWire`、`experimentalLayerMachine` 等开关在新版本已由默认路径接管或由 `HolderLife` 联动。

### 常用回退与调节参数

| 参数 | 说明 |
|---|---|
| `-Ddimensionalripper.disableIdleBackoff=true` | 关闭空闲维护退避 |
| `-Ddimensionalripper.disableIdleCoalescing=true` | 关闭空闲负载合并（同时关闭退避） |
| `-Ddimensionalripper.disableAdaptiveProgress=true` | 关闭压力预算自适应 |
| `-Ddimensionalripper.disableAdaptiveEntities=true` | 关闭小批次实体自适应调度 |
| `-Ddimensionalripper.disableBatchCompat=true` | 关闭 FakePlayerTester 批量登录兼容 |
| `-Ddimensionalripper.disableTrackingCache=true` | 关闭移动追踪快照缓存 |
| `-Ddimensionalripper.disableChunkDriver=true` | 关闭区块驱动调度 |
| `-Ddimensionalripper.disableChunkMaintenance=true` | 关闭区块维护切片 |
| `-Ddimensionalripper.disableTerrainScheduler=true` | 关闭地形调度器 |
| `-Ddimensionalripper.disableTerrainCompute=true` | 关闭地形计算并行 |
| `-Ddimensionalripper.disableTerrainIO=true` | 关闭地形 IO 管线 |
| `-Ddimensionalripper.disableTerrainDecouple=true` | 关闭地形解耦 |
| `-Ddimensionalripper.disableDirectTerrain=true` | 关闭直接地形路径 |
| `-Ddimensionalripper.disableDecodeLane=true` | 关闭解码借用分流 |
| `-Ddimensionalripper.disableFullOffload=true` | 关闭 FULL 转换下放 |
| `-Ddimensionalripper.disableLightPulse=true` | 关闭光照主动推进 |
| `-Ddimensionalripper.disableSendPlan=true` | 关闭发送计划 |
| `-Ddimensionalripper.disableSendWindow=true` | 关闭发送窗口 |
| `-Ddimensionalripper.disableUnloadOffload=true` | 关闭卸载保存下放 |
| `-Ddimensionalripper.disableUnloadBudget=true` | 关闭卸载预算 |
| `-Ddimensionalripper.disableProgressLane=true` | 关闭低 TPS 区块推进与玩家包让出 |
| `-Ddimensionalripper.disablePlayerWake=true` | 关闭待发送区块唤醒维度调度 |
| `-Ddimensionalripper.disableStallProbe=true` | 关闭卡顿探测 |
| `-Ddimensionalripper.disableDependencyGroups=true` | 关闭生成依赖分组 |
| `-Ddimensionalripper.globalDistanceLock=true` | 使用全局距离锁（对照排查） |
| `-Ddimensionalripper.fifo=true` | 细粒度任务队列改为 FIFO（默认按维度轮转） |
| `-Ddimensionalripper.fixedShards=<n>` | 固定分片数（关闭自适应分片） |
| `-Ddimensionalripper.prefetch=true\|false` | 初始预取开关（也可用命令切换） |
| `-Ddimensionalripper.progressMicros=100..4000` | 进度检查点单次预算微秒数 |
| `-Ddimensionalripper.unlimitedTime=true` | 采样/测试用：关闭部分时间预算限制（仅调试） |
| `-Ddimensionalripper.terrainThreads=<n>` | 地形线程数 |
| `-Ddimensionalripper.terrainSchedulerThreads=<n>` | 地形调度线程数 |
| `-Ddimensionalripper.terrainComputeFeatures=true` | 启用特征阶段并行计算 |
| `-Ddimensionalripper.chunkDriverThreads=<n>` / `chunkDriverPollMs=<n>` | 区块驱动线程数与轮询间隔 |
| `-Ddimensionalripper.chunkMaintenanceNanos=<n>` | 区块维护切片时间预算（纳秒） |
| `-Ddimensionalripper.chunkBurst=<n>` | 单次区块处理突发上限 |
| `-Ddimensionalripper.fullConvertThreads=<n>` | FULL 转换线程数 |
| `-Ddimensionalripper.unloadThreads=<n>` | 卸载保存线程数 |
| `-Ddimensionalripper.bulkKillObserveOnly=true` | 批量击杀仅观测不干预 |
| `-Ddimensionalripper.fixedPrefetch=true` | 关闭预取自适应深度（保留同拍去重） |

---

## 采样与诊断

1. 以管理员身份执行 `/drsample`，等待 60 秒；
2. 服务端生成 `dimensionalripper/reports/tick-<时间戳>/details.txt` 及对比图；
3. 报告包含：各维度 TPS / 工作耗时分解、实体与方块实体阶段耗时、分片与等待、维护轮询/卸载/发送、区块生成调度、FULL 转换、光照、发送计划、移动追踪网格、预取、门请求与延后通知、实验管线（HolderLife / FullPacket / LightLayers / MoveGrid）等计数；
4. 测试建议：
   - 静止挂机 60 秒：验证空闲退避/合并后的维护与 MSPT；
   - 从相同起点向未生成地形移动 60 秒：对比生成与发送延迟；
   - 密集村民/动物、批量假人（FakePlayerTester）、维度往返、保存退出再进入；
   - 用 `-Ddimensionalripper.disableIdleCoalescing=true` 等开关做 A/B 对照。

---

## 目录结构

```
src/main/java/dev/modzuozhi/
├─ ModZuozhi.java             模组入口、配置与命令注册
├─ boot/TerrainPlugin.java    地形插件启动入口
├─ command/MasterCommand.java 全部命令实现
├─ core/
│  ├─ collection/             并发集合（实体表、区块集合、脏 section、卸载集合等）
│  ├─ filter/                 TE 并行过滤与白名单/黑名单
│  └─ dimthread/              调度核心（LevelTickLoop、FineGrainScheduler、ServerManager、
│                             EntityTickParallel、TerrainScheduler、ChunkDriver、ChunkWire、
│                             ProgressLane、PerfStats、FaultGuard 等）
└─ mixin/                     104 个注入点（服务端调度、区块、实体、村民 AI、网络、传送门等）

verification/                 隔离验证与基准（Java 替身 + Python 检查脚本）
```

---

## 设计说明

本模组的设计思想借鉴了 Folia、MCMT、Chlorophyll 等项目的多线程调度方案，但全部代码基于 NeoForge API 独立实现，不包含任何 GPL 代码。

## 许可证

[MIT License](LICENSE) © 2026 xxdd001

---

> **AI 生成声明**：本 README 说明文档由 AI 辅助生成，使用的 AI 为 DeepSeek-V4-Flash。
