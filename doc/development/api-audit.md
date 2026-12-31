# 接口边界与迁移审查

当前边界见[兼容与升级](../compatibility.md)。查用法请先看 [API 参考](../api-reference.md)。本文后半部分保留历史审查记录，计数和协议号仅代表当时的快照。

## 稳定接口门禁

在 JDK 25 和 Python 3.11 以上的环境中，先按[独立消费者](../../tools/consumer-test/README.md)暂存 NeoForge 26.3 主包。在仓库根目录执行：

```powershell
python -B tools/recording/gradle_job.py -- -p tools/consumer-test "-PpdCiMavenRepository=$repo" check exportConsumerPaths
python -B tools/api-audit/gate.py
python -B tools/api-audit/reference.py build/api-gate/stable.tsv build/api-gate/reference.html
```

`gate.py` 从 Maven Central 读取固定版本，先校验与已发布主包一致的 SHA-256；离线可传 `--previous <旧主包路径>`，同样校验。旧包只作测试依赖，不入仓。旧调用方只编译一次，在旧包和暂存包上分别执行，日志中的调用方摘要应一致。历史包和新增签名一起组成基线。首个稳定版发布后，在单独的审查中把基线换成该正式包，核对两份独立来源的摘要，并只移除已进入新基线的增量。

- [范围和筛选](../../tools/api-audit/gate.py)保留公开类、字段、方法、构造器、Kotlin 默认参数桥和数据类派生方法。移除、收窄、改动静态位、封闭可继承成员和新增必须实现的抽象方法都会失败。新增稳定入口也要审查：用 `--update-baseline` 生成[增量](../../tools/api-audit/additions.tsv)，检查差异并和源码一起提交。不要通过删行或缩小范围掩盖破坏性改动。
- 签名不表示全部契约。还要人工复核继承关系、参数名、可空性、泛型、常量与内联函数、默认值、枚举序号及线程、生命周期和异常语义。完整示例按文档原文编译，专服验证部分入口，不能证明所有组合可用。
- 在 Actions 运行的 `api-reference` 制品中下载 HTML，可离线按类名和成员搜索 JVM 重载、对照核心与游戏向量类型。文档只展示一个目标的擦除签名，源码链接定位到构建提交；不替代 Kotlin 教程。
- [其他加载器消费者](../../tools/loader-consumers/README.md)另用 Fabric 26.3 和 Forge 1.20.1 成品检查内嵌及最终链接，不把 NeoForge 基线套在不同映射的包上。

## 范围和计数

历史审查基线 `d03edae0b0e23188d8cc6cb4c9f5ce8cd3c72fe2`，联机协议 67。

对基线 Git 跟踪的 809 个 Kotlin 和 96 个 Java 文件做语法树扫描。运行部分含 559 个 main 文件中的正式来源和各代源码覆盖层，共 666 个。另 239 个为 224 个测试及夹具、7 个服务端自检、3 个录制入口、5 个工具，按调用者查，不纳入发布 API。没有从文件名推断有无用户。

- 运行源码识别出 6,933 个 public 声明、31 个 protected、4,472 个 Kotlin internal。含 86 个类型别名、127 个扩展、629 个带默认值的声明、677 个 JVM 静态标记、151 个重载标记。子项可重叠。构造参数只单算生成属性的 `val/var`。按声明计重载，不重复统计继承项。
- `api/` 的 87 个文件有 2,306 个 public 声明、603 个 internal。公开支持范围还包括文档引用的点集、配方、运行时和动画数据等。命令注册器、引擎、桥接器、适配器、包和寄存器即使 JVM 可见，也不作为插件扩展点。
- 核心和本机 48 个目标主 JAR 共 73,886 个公开类、67,571 个公开或受保护的字段和 695,080 个方法或构造器。按属主、种类、成员名、描述符和静态位去重后 51,340 项。187,215 条记录有 internal 属主或成员元数据，83,025 条有 synthetic 标记。无元数据的桥按原 JVM 签名留档。旧缓存的构建时间不同，基线数字说明扫描覆盖面，不证明 48 个旧包都由同一个提交重建。
- 每条源码声明、每个 JVM 项均按下表分组，26 个运行族逐族查入口、相邻能力与风险。跨版本同名文件、编译器桥、默认方法和数据类派生方法继承所属族。没有逐个调用全部重载。Kotlin 私有局部类、Java 包内类、第三方内嵌依赖、测试方法不计入对外契约。

| 族 | 文件 | public | protected | internal | JVM 去重 | 判定与复核入口 |
| --- | ---: | ---: | ---: | ---: | ---: | --- |
| `animation/emitter` | 2 | 0 | 0 | 15 | 18 | 按距离/周期发射，保留余量和首帧规则。EmitterAdvanceTest |
| `animation/morph` | 4 | 133 | 0 | 2 | 256 | 槽位匹配、动态目标、局部和世界空间各有状态。MorphRuntime |
| `animation/program` | 3 | 176 | 1 | 17 | 445 | 脉冲进周期缩放，保留旧序号。ProgramReplayTest |
| `animation/recipe` | 26 | 220 | 0 | 464 | 5475 | 分离区域与速度，保留首刻队列和碰撞。RecipeRuntime |
| `animation/script` | 16 | 653 | 0 | 53 | 1497 | 解释器、标量、音频和 UV 保持编辑器语义。ScriptRuntimeConformanceTest |
| `api/procedural` | 9 | 268 | 0 | 148 | 2085 | 保留采样、网格、路径、预算和帧资源所有权。ProceduralFrameTest |
| `appearance` | 12 | 240 | 0 | 45 | 1335 | 光照、泛光、透明、贴图、拖尾分通道。ParticleVisualTest |
| `command` | 35 | 2 | 0 | 642 | 2084 | 兼容语法和错误游标，向同一执行入口委托。ParticleRecipeCommandsTest |
| `curve` | 4 | 97 | 0 | 2 | 195 | 合并末段曲线装配，不改叠乘。ParticleCurveTest |
| `field` | 3 | 30 | 0 | 5 | 304 | 保留供配方主动读取的世界场。ParticleForceField |
| `geometry` | 4 | 106 | 0 | 49 | 1210 | 共用完整外观和坐标基。DrawPlacementTest |
| `group` | 17 | 232 | 0 | 140 | 2526 | 拆开退出观察和删除，周期轨道按通道应用。GroupExitLifecycleTest |
| `light` | 37 | 193 | 0 | 77 | 664 | 保留光强、形状、遮挡和地形缓存。LightOcclusionTest |
| `owner` | 5 | 33 | 0 | 86 | 973 | 本机与共享的预算和权限独立。ParticleManager |
| `ownership` | 15 | 209 | 0 | 194 | 5038 | 保留生命周期、视距、批处理和缓存回收。ParticleStore |
| `particle` | 6 | 266 | 0 | 37 | 1518 | 统一单颗、批量和发射器的曲线装配。ParticleSpawnSpec |
| `platform` | 158 | 353 | 24 | 289 | 511 | 保留加载器接线、别名、配置、Mixin、诊断和兼容门。LoaderPlatform |
| `playback` | 46 | 704 | 0 | 296 | 7655 | 区分注册资源、动画、相机、关键帧和时钟。ProgramClockTest |
| `pointset` | 1 | 41 | 0 | 0 | 86 | 增加区域查询，保留闭段算法。PointSetTest |
| `render` | 128 | 323 | 6 | 1102 | 7725 | 批次容量、排序、材质、深度、OIT 和桥接不能互代。RecipeInstancesTest |
| `runtime` | 26 | 1265 | 0 | 205 | 3256 | 保留权威、事务、条件、预算、快照与事件。RuntimePersistenceTest |
| `sampling` | 10 | 195 | 0 | 77 | 769 | 复用采样结果和变换，保留像素、网格和覆盖的不同密度。ParticleImageSamplingTest |
| `simulation` | 12 | 0 | 0 | 180 | 1250 | 按范围求值后提交。RecipeMotionWorkersTest |
| `source` | 7 | 189 | 0 | 22 | 1183 | 合并启动预检，保留替换事务。ParticleRecipeExecution |
| `value` | 19 | 411 | 0 | 32 | 597 | 保留单位、表达式、颜色、向量和缓动。ReadableApiTest |
| `wire` | 61 | 594 | 0 | 293 | 2685 | 旧包保留原字节；新增能力另行协商。PlayPayloadsTest |

### 如何复核

在仓库根目录、JDK 25 和已构建的 Gradle 缓存下执行。扫描其他提交时将 [工具](../../tools/api-audit/scan.py) 与 [解析器](../../tools/api-audit/Inventory.kt) 放在同一目录，对相应工作树运行。可用 `--jars` 指定只存主包和核心包的目录。

```sh
git rev-parse HEAD
git ls-files '*.kt' '*.java'
python tools/api-audit/scan.py build/interface-inventory
git grep -nE 'literal\(|argument\(|takeChoice|payloadType|StreamCodec|AnimInstruction|RecipeInput|RuntimeOperation' -- '*.kt' '*.java'
git grep -nE 'pdraw |ClientSources|ParticleSources|ParticleGroup|Draw\.|ForceField|applyForce|shrinkAndRemove' -- doc site '*.mcfunction' '*.kt' '*.java'
git log --reverse --oneline -S 'RecipeSegmentImpulse' -- shared platforms doc site
git blame d03edae0 -- shared/core/src/main/kotlin/work/nekow/particledrawing/animation/recipe/RecipeSegmentImpulse.kt
```

`declarations.tsv` 从左到右为族、文件、行、源码可见性、全名、声明类型和特征。`descriptors.tsv` 为族、JAR、源文件、JVM 属主、类型、名字、描述符、访问位、属主及成员元数据可见性。成员栏为 `-` 表示元数据没有直接映射，不推断为公开 API。`families.tsv` 和 `artifacts.tsv` 给出总数。以后增减文件，分母应随目标提交变化。

### 二进制兼容性复验

先各自构建基线和待测提交。在两个工作树里运行同一版 `scan.py`，目录分别记为 `before`、`after`。两份清单须有同名、同版本的主包。比较器逐个 JAR 匹配类、字段和方法描述符，检查静态位、可见性、final、abstract 和接口标志。保留 `copy$default`、默认参数桥和重载。Kotlin internal、私有外层类和编译器生成的 `access$` 单列。版本号不一致时，先将副本按游戏和加载器改成相同文件名，再通过 `--jars` 指定目录。

```sh
python -B tools/api-audit/compare.py before after compatibility
```

`compatibility.tsv` 按包列出原条数、新条数、候选数、新增数、隐藏项变化和待复核数。退出码 1 表示有公开候选变化，逐条查看 `changes.tsv` 中的 `review`。签名相同仍需测试调用行为、序号和网络字节。

下面在两个 Gradle 项目导出类路径，旧端只编译一次 [Java](../../tools/api-audit/legacy/Before.java) 和 [Kotlin](../../tools/api-audit/legacy/Before.kt) 调用方。示例在新工作树根目录执行，`PD_BASELINE` 指向旧工作树，`JAVA_HOME` 指向 JDK 25。每次选择新的输出目录。

```powershell
$init = (Resolve-Path tools/api-audit/classpath.gradle).Path
$out = Join-Path $PWD 'build/abi-check'
$env:AUDIT_CP = Join-Path $out 'before.cp'
$old = Join-Path $env:PD_BASELINE 'platforms/neoforge-26.3'
python -B tools/recording/gradle_job.py -- -p $old -I $init exportApiTestPath
python -B tools/api-audit/legacy.py freeze $env:AUDIT_CP "$out/consumer.jar"
$env:AUDIT_CP = Join-Path $out 'after.cp'
python -B tools/recording/gradle_job.py -- -p platforms/neoforge-26.3 -I $init exportApiTestPath
python -B tools/api-audit/legacy.py check $env:AUDIT_CP "$out/consumer.jar"
```

两次打印的 SHA-256 应相同。`freeze` 在 JAR 旁保留编译目录，`check` 仅加载旧 JAR。普通 JVM 下运行构造、解构、复制，按真实方法描述符链接两端入口。实际发射、冲击、脉冲和退场还需要游戏世界。

## 从命令和数据反查

本节的计数对应基线，迁移后的网络变更见下文。

| 入口 | 校验、执行和状态 |
| --- | --- |
| `ParticleDrawCommands`、`ParticleCommandsV2.usages` | 33 处 Brigadier 字面量调用，加上 15 个表驱动动词。补全和执行经 `CommandInput`，`draw` 短写也经过 V2。别名如 glowing/glow、intensity/light_intensity 归同一外观参数。检查错误游标、预览和 dryrun，勿从 literal 数推算子命令数。 |
| `draw / compose / pointset` | `FigureDrawing`、`PointTargets`、`ParticleComposition`、`ParticleBlockReader` 解析，先解析命名点集再生成批次。重复点、坐标系、样本顺序由采样层处理。点集查询不修改成员。 |
| `emitter / template / use / start / burst / bind / unbind / stop / clear / delete` | `EmitterDeclaration`、`EmitterCommands`、`EntityBindingCommands` → 启动预检或现有源编辑 → 10 种 `RecipeOperation` 及独立冲击、状态包。停止发射不等同于清除。命令组按维度保存，实体绑定按事件触发。 |
| `group / program` | `ProgramCommands`、`GroupActions`、`ProgramTemplates` → `ParticleGroup` → 15 种指令、全量及追加包 → `ProgramReplay` 和客户端时间轴。晚入者按可见成员补挂，持续波形有独立停止点，动画完成和退场回报分别记账。 |
| 公式与块 | `RecipeInput` 48 项，另查 `FormulaMembers`、`CommandFormulaNames`、`ScriptParser` 和 `RecipeExpressions` 的变量、事件、探针、世界及邻域输入。声明先校验，快慢路径使用同一输入快照。帧表达式不推进模拟。 |
| 数据包与运行时 | `BlockPlacementFunctions`、`RuntimeCommands` → `RuntimeDefinitions`、`RuntimePlan`、`RuntimeTransactions` → `RuntimeEvents`、`RuntimeInstances`。定义与快照分别由 `RuntimeJson` 编解码。恢复策略、所有者、成员键和预算不能用一组客户端 UUID 代替。 |
| 动画、资源与调试 | `PdrawcReader`、`TrackPr`、`UvData` → `ClientAnimationPlayer` 与播放时钟。预烘焙轨道由资源包决定，不能混入磁盘动画同步。检查相机、灯光、帮助及 `ParticleRouteCommand` 的单独注册和权限。 |
| 联机 | `NetworkHandler.register` 基线游戏态下行 42、上行 3，配置态下行 3、上行 1。核对了上下文入队、可见性、离开/重进、广播与回报，不能把一次作用塞进重播列表。 |

**平台。** Fabric 22 个目标覆盖 1.20 至 1.20.6、1.21 至 1.21.11、26.2 至 26.4。Forge 六个目标覆盖 1.20 至 1.20.4 和 1.20.6。NeoForge 1.20.1 共用 Forge 主包，另有 1.20.2 至 1.20.6、1.21 全系列及 26.2 至 26.4 共 20 个独立目标。1.20 至 1.20.4 产物用 Java 17，之后用 21，26.x 用 25。旧登录通道、配置态协商、SimpleChannel 顺序、宿主向量和标识别名、映射后的 JVM 名称分开看。源码包、KFF 标准库变体不作为新接口族。

**消费者。** 本机只读检索包括 22 个仓库文档、65 个站点文件（含中英各 25 页）、1 个 gallery 入口、231 个测试/自检、3,058 个本地示例源码或文本及 2,630 个其他工程的源码文件。检索包名、旧拼法、类型别名、指令、同义方法、逐刻构造及内部寄存器访问。外部 1,169 个文件命中宽松关键词，其中包括同名函数，不能当作有效调用数。只追到具体类型和行为的例子作为证据。排除存档、账号、私密配置、二进制、视频、缓存、依赖目录和大于 4 MB 的本地文件。工作区外只看现有源码，无法覆盖反射、混淆后的插件或未公开整合包。检索不到调用也保留旧符号。

## 判断依据

### 确认需要拆开的选择

- **一次冲击。** `2d365055` 同时引入半开柱、按原索引取随机数、离轴比例和贴图分格。旧的 `RecipeSegmentImpulse` 把几何、作用和时间固定为一种组合。实际下游有四个 50,000 粒子源，点击走公开冲击，移动避让却直接读写寄存器和实例前后端点。目标是让柱形冲击、球形爆炸、移动障碍及路径扰动共用选择和模拟入口。回归看 `RecipeSegmentImpulseTest`、`RecipeMotionWorkersTest`、`RecipeEmptyTickTest`、旧包字节和首刻行为。
- **退场。** `ccb3c2c9` 的 `shrinkAndRemove` 冻结当前实际片元宽高和光强，晚可见者也参与完成回报。`c944f21c` 的 `particleSize.to` 是普通 resize，要观察指定成员的目标值。已有模组分别在火把组、像素批次中使用这两条路径。只把 resize 目标改为零会丢失外发光和部分可见性语义。退场应分别声明通道和完成动作，保留版本令牌、重定向、空组和掉线测试。
- **周期缩放。** `4ade0a4e` 的 Pulse 同时改变轴距和尺寸，负循环数无限，停止时保持末次采样。普通 scaleTo 不能等价替换。沿用组时钟、覆盖顺序、停止点和晚入重放，分离作用通道和波形。分别验证呼吸、只改尺寸及只改间距。
- **启动。** `5869306e` 的实例模式和 GPU 弹道，`531a597b` 的块、合成与替换，`d4c483c7` 的本地入口触及相同校验。实例如天气粒子按视觉档选择实例模式。保留普通 start，给计划显式的时机和执行方式。同步源属于服务端模拟，GPU 限 burst。替换须检查谓词并等新成员成功入场，不能当作停止旧源再启动。基线合成的服务端 `starts.map { it() }` 缺少客户端已有的部分失败回收。

### 表外发现

| 符号与证据 | 处置与回归 |
| --- | --- |
| `Draw.polyline`（`ab133693`）已有接受完整外观的内部路径，公开入口只能指定贴图、加色和全亮。命令和模组作者可用的外观不同。 | 暴露共享折线路径。激光束与半透明标线复用长度、相邻重合点跳过、渐细、错峰和颜色采样，外观逐段复制，保留短写与原 JVM 入口。 |
| `Draw.textPoints`（`ea54dd10`）把字形上方锁在世界 Y，`Frames.fixed` 已能表达斜面。 | 补坐标基入口，墙面文字和地面文字只改基向量。旧重载保留水平向量校验和字点顺序，不重新栅格化每个字点。 |
| `PointSet.indicesNearSegment`（`49fce5cd`）、`query_segment` 与区域筛选近似。 | 旧查询含端帽和边界，允许零半径，有极值缩放和精确边界复查。保留专用数值路径，新增区域查询复用作用几何。球选区和箱选区检查原索引顺序，闭段极值由 `PointSetTest` 守住。 |
| `ParticleUvGrid.cell`、`ParticleRecipe.validateParameters`（`2d365055`）把 UV 分格绑定立方体，六个四位量打包进单浮点。 | 暂缓扩展到任意模型。需要先定义逐面 UV 归属、帧动画和着色器取样契约，实测立方碎片与非立方网格的像素一致性。不能直接解除校验。 |
| `ParticleVisual.spotlight`、`lightDirection`、`lightFalloff`（`9757ee48`）已复制同一 `LightShape`。 | 保留快捷方式。点光与有向锥共用形状校验，光束方向和距离衰减各自独立。由 `LightShapeTest`、`LightMathTest`、`ParticleLightEmissionTest` 覆盖。 |
| `ParticleSceneMaterial`（`26a50a9d`、`f03ff44f`）、`ParticleBloomMode`。 | 折射需要颜色快照，泛光选路取决于光影环境。保留各通道和旧构造器。检查无光影、原生和自带泛光，见 `BloomRouteTest`、`ParticleVisualCodecTest`。 |
| `ParticleTrailProfile`（`66b975d3`）、`ProceduralPath.ribbon`（`ea7df738`）。 | 轨迹有历史、寿命与脱离，路径是可重复采样的空间曲线。开口带、闭合截面与路径渐显分别由 `ParticleTrailStyleTest`、`ProceduralFrameTest` 和 `TrailVisibilityTest` 覆盖。 |
| `ParticleKeyframes.play/stop` 与 `ClientKeyframes`（`531a597b`、`d4c483c7`）分别以接收者和本地槽为单位。 | 保留。等待资源和实际播放均占槽，取消应使旧异步结果失效。多轨实例化需先定义叠加和停止寻址，不能把单槽 stop 转为停止所有动画。 |
| `ParticleSampling.grid`、`CoverageRequest`（`223c8a3b`、`033de8db`）及 `RecipeEmission.forMaterials`。 | 网格按顺序产样，覆盖采样按间距与预算产样，表面接触按命中次序分发。保留种子元数据和规则短写。见 `RuntimeContractTest`、`RecipeContactTest`。 |

## 已完成的迁移

新增一族 `region`。几何查询、速度增量和持续作用共用形状定义。区域负责距离与方向，作用负责强度与时间，来源保留坐标系、预算和生命周期。下表的 8 个旧声明均保留原包、名称、参数和返回值，Kotlin 与 Java 重新编译时可见弃用警告。

| 旧声明 | 等价用法 | 边界 |
| --- | --- | --- |
| `RecipeSegmentImpulse` | 已有对象用 `spec.asKick()`。新对象用[半开柱组合](../api-reference.md#从线段冲量迁移) | 原构造器仍按旧范围检查，保留解构、复制和错误翻译。零长无效果，球爆单独选球。 |
| `ClientSources.impulse`、`ParticleSources.impulse` | 对应入口的 `select(level, sources).local().once(spec.asKick())` | 旧入口返回 Unit。新入口返回统计，目标按 ID 去重，整组通过检查才执行。 |
| `ClientSourceHandle.impulse`、`ParticleSourceHandle.impulse` | `source.select().local().once(spec.asKick())` | 旧方法返回原句柄。迁移链式调用时继续使用 `source`。 |
| `ParticleGroup.pulse` | `group.oscillate(ratio, halfPeriodTicks, cycles)` | 仍使用三角波同时改变轴距与尺寸，保留无限循环、停止点与重放。可由 IDE 自动替换。 |
| `AnimInstruction.Pulse` | 普通调用走 `oscillate`。直接构造周期轨道用 `Oscillate`，指定 `BOTH` 和 `TRIANGLE` | 原始指令以毫秒为单位，保留旧标签和编码。新指令检查参数，要求原字节时继续用旧标签。 |
| `ParticleGroup.shrinkAndRemove` | `group.exit { fade(ExitChannels.SIZE_AND_LIGHT, over, easing).removeWhenComplete() }` | 保留运动和可见成员的完成回报。[只改尺寸或光强](../guide-groups.md#保持运动并收束外观)使用同一套组退场。普通 `particleSize.to` 仍按成员目标尺寸结算。 |

### 共用实现后保留的入口

| 入口 | 调用边界与证据 |
| --- | --- |
| `start`、`startInstanced`、`burstGpu`、`startSynced` | 对应 [SourceLaunch 计划](../api-reference.md#启动计划)，普通入口仍按 STANDARD 启动。自动模式按材质与带状几何选路。GPU 只接收爆发，服务端模拟单独拥有同步状态。见 `SourceLaunchTest`、`SourceLaunchJavaTest`。 |
| `startBlock`、`startComposition`、`startReplacing` | 块和合成共用一次解析、全批预检、提交和逆序撤销。空图层不占名额，dryrun 不创建来源。替换保留谓词校验和新成员成功入场后再删旧成员的顺序。 |
| `hexagram`、`sineWave`、`helix` | 两个三角形和曲线采样各有稳定点序、方向与错峰语义。折线与文字在现有绘制入口补充完整外观或坐标基，见 `DrawPlaneTest` 和 `LocalDrawingSmokeTest`。 |
| `fadeOut`、`shrinkTo` | 单颗、批量、发射器和句柄都由 `LifeCurveSugar` 装配寿命末段，保留显式曲线的乘数、无限寿命报错和超长区间规则。见 `ParticleCurveTest`。 |

### 保留独立语义的接口

| 能力 | 生效时机和所有权 |
| --- | --- |
| `ParticleForceField`、`ParticleHandle.applyForce` | 前者是世界中可主动采样的加速度，后者持续改变单粒子的受力。配方读取 `field.acceleration` 需要世界输入，仍由 `RecipeInstances.restriction` 报 `DEPENDENCY`。 |
| `motionWhere`、`changeWhere`、`SourceRegion.where` | 分别替换运动程序、改写当刻属性和冻结选中成员的原始序号。未带筛选的持续作用覆盖后续出生，冻结选区不会每刻重新求值。 |
| `RecipeCollision` 与 `KeepOutside` | 方块、实体和液体接触由世界查询决定，还会触发子发射。移动区域按相对运动做连续约束。两套碰撞同时修改端点的组合提前拒绝。只叠加平流时，位移发生在方块查询前。 |

### 实现与回归位置

| 改动 | 提交 | 主检查 |
| --- | --- | --- |
| 清点与基线 | `12d253c3`、`dc0de278` | Kotlin/Java 声明、JVM 签名、独立 `SegmentReference` 及协议 67 字节 |
| 形状、速度与点集 | `386b8250` | 半开柱、闭段、球心、轴心、缩放、反向与边界。同一组球或盒参数可用于查询，也可作用于活粒子 |
| 轨迹、积分和约束 | `ac3d787c` | `RegionFieldTest`、`RecipeMotionWorkersTest` 检查出生、暂停、覆盖位置、碰撞先后、上一刻与本刻姿态、串并行端点 |
| 本地、共享、命令与旧包 | `e0aa45df`、`e996664b` | `RegionStoreTest`、`RegionPacketTest`、`SegmentWireCompatibilityTest`、`RuntimeSelfTest` |
| 末段曲线、启动与绘制 | `4a31f233`、`0f482e07`、`270f05d0` | 上表。启动计划不接管资源所有权，绘制不增加渲染后端 |
| 周期和退场 | `87568ac3`、`4cf225bb` | `ProgramReplayTest`、`AnimationProgramInstructionTest`、`GroupExitLifecycleTest`、`ParticleStepExitTest` 核对重定向、追加成员、完成令牌、回调和掉线 |
| 网格和验证工具 | `227de385`、`3f6fb487`、`4d70d580`、`8f71032b` | `GridMotionTest` 对比逐颗寄存器和实例传输，客户端回归核对直绘与实际提交，旧调用方独立编译 |

### 命令、函数与网络

[命令文档](../particle-commands.md) 的命名发射器和按组选择两种用法沿用原顺序。函数文件省略开头的斜线，聊天栏补上。下面的命令与 API 都在各来源的局部坐标中修改速度，内圈满强度，外圈平滑衰减。

```mcfunction
pdraw particle emitter impulse wave segment 0 0 -2 0 0 2 radius 6 inner 1 speed 1.2 0.35 radial 0
```

```kotlin
wave.select().local().once(
    ParticleRegion.cylinder(Vec3(0.0, 0.0, -2.0), Vec3(0.0, 0.0, 2.0), 6.0),
    RegionVector.axis(1.2, 0.35), RegionWeight.smooth(1.0)
)
```

`pulse` 命令和旧线段命令均不逐刻输出弃用信息。新的区域绑定、波形和单通道退场通过 Java/Kotlin 组合。数据包没有新增私有二进制文件，也不需要改动旧函数。

共享端和客户端使用协议 71。旧的局部半开柱组合继续下发 `recipe_impulse`，每包 1 至 4096 个可见 ID。其他作用走仅下行的 `recipe_region`，每包最多 1024 个 ID。后加入者只同步仍有效的来源、绑定姿态、暂停状态及有限时长的进度。历史路径和一次性冲击不补播。周期缩放在旧序号后追加 `OSCILLATE`，单通道退场另用 `particle_exit_channels`。旧包字节保持不等于允许不同协议端混连。

### 同期变化

基线后同步到 `c1db2e3d`。光照与空间采样改动在 `c2e67706`，固体、邻域与实体查询分别在 `ee7c454d`、`9e0256fb`、`731a1b4b`。这些索引只减少候选，沿用原来世界查询与命中语义，见 `SolidSweepBatchTest`、`ParticleNeighborsTest`、`EntitySearchBatchTest` 和 `IndexedWorldSamplingTest`。

`67b04167`、`c1db2e3d` 允许完整平面网格共享行列，局部修改仅拆分受影响的成员。区域作用沿用此机制，先筛行列，再检查命中点。已拆分的粒子按实际坐标参与，每次只处理一次。`133ff7f6` 为密集脱离成员分块积分和写出；参与共享的寄存器与代表逐位相同才重新归并。普通源不建立持续作用批。真实世界输入仍会导致实例化依赖检查失败。

## 实机迁移验证

- `f6a7a37d` 的 NeoForge 26.3 集成服使用基线编译的 Java/Kotlin 调用方 JAR，不重新编译，实际执行旧来源启动、冲击和组退场。独立服务端与客户端验证 4097 个来源的选区额度、旧包按 4096 加 1 分包、新包 1024 上限、暂停及晚加入和重进；一次性冲击不补发。这些运行早于 `133ff7f6` 的合并。
- 26.3 的下游迁移夹具使用公开 API 对四组各 50,000 颗执行移动避让、尾流和局部射线冲击。关闭交互时检测到 22 个中心穿透、79 个相对扫掠穿透；打开后连续 781 刻未检测到两类穿透。粒子 ID 保持，直绘始终为 200,000 颗，实际提交随视锥在 116,316 至 200,000 颗间变化。停下 6 刻后有风和无风的同 ID 样本相差平均 2.296 格，停下 92 刻后距初始位置的平均偏差为 0.0152 格。这是独立测试世界的结果，未改动下游工程，也不要求新旧软推轨迹逐位一致。

### 固定机位采样

以下是 `d95e4102` 和 `f6a7a37d` 之前的 26.3 开发客户端记录。JDK 25、RX 7800 XT、OpenGL；固定观察机位，每种场景四轮，每轮预热 20 刻、采样 48 刻。矩阵覆盖 0、10 万、20 万颗，静止/移动以及关闭作用、旧冲量、单次作用、持续场、硬约束和混合。表中摘录常规粒子与动态网格，用于区分帧耗时和每刻模拟耗时。

| 场景 | 帧 P50 / P95 / P99（毫秒） | 模拟 P50 / P95（毫秒/刻） | 分配（字节/帧） | 存活 / 直绘 / 提交 |
| --- | ---: | ---: | ---: | ---: |
| 常规粒子 | 0.321 / 2.510 / 3.869 | 0.073 / 0.237 | 78,847 | 1,000 / 0 / 不采集 |
| 20 万动态，关闭区域作用 | 0.398 / 2.670 / 8.603 | 0.433 / 0.550 | 79,101 | 200,000 / 200,000 / 200,000 |
| 20 万动态，混合作用 | 0.467 / 2.565 / 14.796 | 5.434 / 6.397 | 79,746 | 200,000 / 200,000 / 200,000 |

合并后的构建不沿用这组性能结论。与 `c1db2e3d` 的同机位对照中，20 万动态关闭作用的 P95 从 2.468 到 2.670 毫秒；不同机位的样本不用于比较。未对合并版本做完整交替复测，不能据此排除各环境的性能回归。复测入口见[后台验收与录制](../background-capture.md)。

### 合并后复验

独立核心 `build` 通过；NeoForge 1.21.1、26.2、26.3 的 `build` 和 `runGameTestServer -PpdSelfTest` 通过，每端 112 项运行时自检。1.21.1 的单元测试有 2 项跳过。

从已存的审查基线主包抽取同名的核心与上述三个 NeoForge 制品，对比合并后构建。旧包有 60,535 个按包计的签名，其中 39,673 个是公开候选；未发现候选签名需要复核，有 75 个隐藏项变化。其余加载器和版本的旧包只纳入基线清点，未逐个重建并做同名比对。

`GridMotionTest` 的 22 项检查通过，覆盖静止和短公式网格、局部作用、整墙重复受击、归并及失败时保留上一刻端点。用合并后的 26.3 主包加载原 Java/Kotlin JAR，不重编调用方，构造、解构、默认参数、静态和链式入口均可链接。随后在隐藏桌面运行 26.3 集成服，旧 JAR 实际调用、区域作用、实例直绘与客户端自检均通过。
