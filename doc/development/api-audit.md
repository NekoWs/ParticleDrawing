# 接口边界与迁移审查

基线 `d03edae0b0e23188d8cc6cb4c9f5ce8cd3c72fe2`，联机协议 67。查用法请先看 [API 参考](../api-reference.md)。这里记录哪些调用必须保留语义，便于复查改动。

## 范围和计数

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

### 保留的短写

`helix`、`sineWave` 交给曲线放置，`hexagram` 由两次三角形绘制组成，保留双色、旋转、两段点序和 stagger。寿命末端 `fadeOut/shrinkTo` 由 `LifeCurveSugar` 合成乘数，保留各入口的校验时机。场中采样的加速度、单粒子 applyForce、motionWhere 程序覆盖、changeWhere 属性编辑和方块碰撞仍独立。读取世界会使 `RecipeRuntime.independentMotion` 为假，`RecipeInstances.restriction` 必须继续返回 DEPENDENCY。不能把局部区域作用伪装成世界输入。
