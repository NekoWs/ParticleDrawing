# API 参考

按下表选对象，右栏给出停止或回收方法。第一次接入请先看[依赖与完整入口](getting-started.md#在模组中调用-api)，照着写效果可看[使用指南](guide.md)。

[本机与共享](#本地绘制与共享绘制) · [坐标类型](#调用环境) · [创建与控制](#创建与控制) · [外观与光照](#外观与光照) · [采样与发射](#采样与运行时生成) · [点集](#点源与点集) · [单位](#单位表达式与退场) · [动画](#动画与特效)

## 按目标选择入口

| 目标 | 创建 | 停止或清理 |
| --- | --- | --- |
| 一颗独立粒子 | `ParticleManager.of(level).create().position(pos).lifetime(40).spawn()` | `handle?.remove()` |
| 一个固定成员的形状或编排 | `Draw.circle(manager, center, 1.5, 32)` | `group.remove()` 或 `group.destroyAfter(80)` |
| 逐刻增删的粒子流 | `ParticleBatch(manager)` | `batch.clear()` |
| 沿移动物体等距生成尾迹 | `manager.emitter(Anchor.Fixed(origin)).spacing(0.25).life(12).spawn()` | `handle.stop()`，已生粒子按寿命结束 |
| 公式、采样、碰撞或同步 | `ParticleSources.start(level, recipe, anchor, burst = true)` | `source.stop()` 停发，`source.remove()` 立即移除 |
| 播放已签名的时间轴文件 | `Animation.loadFile(name).play(level, origin)` | `animation.stop()` 或 `Animation.stopAll(level)` |
| 播放已注册的时间轴效果 | `Effects.play(key, level, Anchor.Fixed(origin))` | `effect.stop()` |
| 跨重启恢复、成员增删和世界条件 | `ParticleRuntime.instantiate(level, spec, name)` | `handle.stop(remove = true)` |

## 调用环境

常用类型在 `work.nekow.particledrawing.api` 下。签名用 Kotlin 表示，等号后是默认值，`T?` 表示可空。Java 按所列顺序传入所有参数，或使用标明的重载。

| 类型或约定 | 用法 |
| --- | --- |
| `net.minecraft.server.level.ServerLevel` | 从服务端游戏事件、命令或物品逻辑取得，在服务端主线程创建、更新和移除 |
| `net.minecraft.client.multiplayer.ClientLevel` | 从客户端事件取得当前关卡，在客户端主线程创建、更新和移除。只在客户端入口引用此类型 |
| `net.minecraft.world.phys.Vec3` | 游戏世界坐标。用于 `Draw`、单粒子、组和 `Anchor` |
| `work.nekow.particledrawing.math.Vec3` | 核心坐标。用于 `RecipeAnchor`、`ParticleSeed`、`PointSet` 和动画数据模型 |
| `work.nekow.particledrawing.math.ResourceId` | 核心资源标识。用 `ResourceId("my_mod", "path")` 或 `ResourceId.parse("my_mod:path")` 创建 |
| Minecraft 原生资源标识 | `Effects` 的 key 使用对应游戏版本的原生类型。下表使用 Mojang 映射 |
| `work.nekow.particledrawing.platform.toCore` | Kotlin 的 `nativeVec.toCore()`。Java 可用 `VectorInteropKt.toCore(nativeVec)` |
| 单位 | 位置为格，常规寿命、时长和错峰为游戏刻，速度为格/刻，加速度为格/刻²。动画关键帧和配方公式的 `t` 用毫秒。配方每模拟刻为 50 公式毫秒；普通客户端配方目标频率最多 20 Hz，`synced` 配方随服务端模拟刻推进。角度按各调用的参数约定 |

| Minecraft | 原生类型（`net.minecraft.resources` 包） | Java 创建方式 |
| --- | --- | --- |
| 1.20 至 1.20.6 | `ResourceLocation` | `new ResourceLocation("my_mod", "path")` |
| 1.21 至 1.21.10 | `ResourceLocation` | `ResourceLocation.fromNamespaceAndPath("my_mod", "path")` |
| 1.21.11 和 26.x | `Identifier` | `Identifier.fromNamespaceAndPath("my_mod", "path")` |

Kotlin 调用构造器时省略 `new`。

## 本地绘制与共享绘制

选择入口时就确定了可见范围。客户端入口始终只对调用者可见，连接到装有 ParticleDrawing 的服务器也一样。单人游戏可以同时使用两种入口。管理器、组、粒子、发射器和配方句柄属于创建时的关卡，离开关卡后需要重新创建。

| 用途 | 客户端主线程，仅自己可见 | 服务端主线程，共享给玩家 |
| --- | --- | --- |
| 绘制管理器 | `ClientParticles.of(level)` 或 `ClientParticles.of(level, namespace, budget)` | `ParticleManager.of(level)` 或 `ParticleManager.of(level, namespace, budget)` |
| 形状、单粒子、批量、组编排、发射器 | 两端都使用 `Draw`、`ParticleHandle`、`ParticleBatch`、`ParticleGroup` 和 `manager.emitter(...)` | 同左，传入服务端管理器 |
| PNG | `ClientParticles.registerTexture(name, pngBytes): String?` 返回用于 `texture(...)` 的本地名字，失败返回 `null` | `ParticleManager.registerTexture(name, pngBytes): Boolean` 登记并同步 |
| 命名点集 / 力场 | `ClientPointSets` / `ClientForceFields` | `PointSets` / `ParticleForceFields` |
| 配方、发射块、组合 | `ClientSources.start`、`startInstanced`、`burstGpu`、`startBlock`、`startComposition`、`startReplacing`、`launch`、`select` | `ParticleSources`，另有由服务端模拟并补发的 `startSynced` |
| 实体事件 | `ClientEntityParticleEffects.bind`、`trigger`、`unbind` | `EntityParticleEffects` |
| 代码动画或文件 | `ClientEffects.play(animation, anchor, options)` | `animation.play(level, origin)` |
| 已注册的特效 | `ClientEffects.register(key, bytes)`、`play(key, anchor, options)`、`unregister(key)` | `Effects.register`、`Effects.play` |
| 关键帧与自由镜头 | `ClientKeyframes.play(asset, pos, yaw)`、`ClientParticleCameras.set` / `lookAt`，各用自己的 `stop()` 结束 | `ParticleKeyframes`、`ParticleCameras` |

两种管理器都返回 `ParticleManager`。跨端代码用 `manager.world: Level` 和 `manager.isLocal`，`manager.level: ServerLevel` 和 `getEngine()` 仅供服务端使用。传错关卡、跨端组合成员或混用组的预算命名空间会报错。两端独立记账，最终显示仍受同一客户端的渲染容量和图形能力限制。组程序上限为本地和服务端下发各 512 个。

`ClientSourceHandle` 支持 `update`、`anchor`、`variable`、`changeWhere`、`motionWhere`、`removeWhere`、`impulse`、`stop` 和 `remove`。本地实体绑定监听客户端能看到的生物死亡和投射物命中。若命中只在服务端判定，调用方可以在获知结果时调用 `ClientEntityParticleEffects.trigger(entity, ClientEntityParticleEffects.IMPACT, pos)`。未同步到客户端的实体、区块和服务端事件无法用作实时输入。

本地播放由 `ClientEffectHandle` 独立控制，支持锚点、参数、时钟、`onParamChanged` 和 `onFinished`。本地关键帧的 `play` 返回值表示是否提交了读取请求，`isActive()` 包含异步加载阶段。本地自由镜头优先，停止后恢复仍有效的远端镜头。程序化场景继续用 `ClientProceduralScenes`。世界持久化、命令、数据包函数和玩家间同步需要服务端支持。

## 创建与控制

| 类型 | 用途 |
| --- | --- |
| `ParticleManager` | 按维度创建粒子、粒子组和发射器，登记并同步贴图 |
| `ParticleHandle.Builder`、`ParticleHandle` | 设置出生规格和延迟，运行时控制单颗粒子 |
| `ParticleGroup` | 绑定轴心，录制组动画、公式、编队形变和退场 |
| `ParticleMorphSlot` | 最多支持 65,536 个静态槽位。为 `ParticleGroup.morphSlots` 指定世界坐标（`MorphOptions.space = LOCAL` 时为组锚点相对坐标）、yaw、pitch 和 size |
| `ParticleBatch` | 管理可逐刻增删的粒子集，批量移动、施力和清理 |
| `ParticleSpawnSpec`、`SpawnResult`、`SpawnRejection` | 描述出生属性与初始运动，读取 `spawnAllDetailed` 按输入下标返回的结果 |
| `Draw`、`ColorSource`、`Color` | 绘制预设或参数形状，指定 RGBA、渐变、彩虹或自定义颜色函数 |
| `Anchor`、`Frames`、`CoordinateFrame` | 描述固定、实体和可移动锚点及形状坐标基 |
| `PolygonSpec`、`Shape`、`ShapePart`、`PartSelector`、`Shapes` | 创建正多边形和命名部件，按部件选择成员 |

### 常用签名

| 调用 | 参数与返回值 |
| --- | --- |
| `ParticleManager.of(level: ServerLevel): ParticleManager` | Kotlin 与 Java 均可直接静态调用 |
| `ParticleManager.of(level: Level, namespace: String, budget: ParticleBudget)` | 传入服务端关卡和模组命名空间。同一维度的同名管理器共用额度，重复登记不同上限会抛出 `IllegalArgumentException`。关卡卸载后需重新获取 |
| `ParticleBudget(maxParticles: Int, maxEmitters: Int, maxEmitterParticles: Int)` | 依次限制常规粒子与绘制预订的总数、已登记发射器数、每个客户端上这些发射器生成的存活粒子总数。三项均可为零 |
| `ParticleBudget.conservative()` / `balanced()` / `high()` / `unlimited()` | [显式选择预算](budgets.md#选档位)，不修改全局上限 |
| `manager.budgetSnapshot()` | [查询当前占用](budgets.md#读取占用)，没指定命名空间时返回 `null`。不包含各客户端的发射存量 |
| `manager.create(): ParticleHandle.Builder` | 用 `position(Vec3)`、`color(Color)`、`scale(Float)`、`lifetime(Int)`、`visual(ParticleVisual)`、`delay(Int)` 配置出生。累计达到维度容量时，`spawn(): ParticleHandle?` 返回空值 |
| `handle.move(target: Vec3, durationTicks: Int, easing: EasingType)` | 移动单颗到绝对坐标。`moveInstant(target)` 立即到位。`position(): Vec3?` 读取仍可用的位置。`EasingType` 位于 `work.nekow.particledrawing.core.easing` |
| `handle.setVelocity(velocity: Vec3)` / `handle.applyForce(acceleration: Vec3, ticks: Int)` | 设置格/刻速度，或施加格/刻²的加速度。力的 `ticks = -1` 表示持续施力 |
| `manager.createGroup(pivot: Vec3): ParticleGroup` | 创建空组。用 `Draw` 的 `group` 参数加入图元。首个程序下发前确定成员 |
| `Draw.circle(manager, center, radius, count, axis, colorFn, scale, stagger, group, visual, lifeCurve, lifetime)` | Kotlin 的 `radius: Double`、`count: Int` 必填。`axis` 默认为 XZ，`stagger` 默认为 0，`lifetime` 默认为 `-1`。Java 可调用四参数静态重载，或传入全部参数 |
| `Draw.helix(manager, center, radius, height, turns, count)` | 绕世界 Y 轴绘制，`turns` 支持负数。均匀采样包含起点，最后一颗位于终点之前。返回粒子组，支持 `taper` 和通用绘制参数 |
| `Draw.sineWave(manager, center, width, amplitude, cycles, count, axis = Draw.Axis.XY)` | `width` 沿平面的第一坐标轴，`amplitude` 沿第二坐标轴。`count > 1` 时包含两端，单点取起点。返回粒子组，支持通用绘制参数 |
| `Draw.cuboidEdgePoints(center, width, height, depth, particlesPerEdge)` | 按底面、竖棱、顶面的顺序返回各棱上新增的世界坐标。三轴尺寸须为正，`particlesPerEdge` 至少为 2。角点只出现一次，跳过已经没有新点的棱 |
| `Draw.polyline(manager, points, visual, thickness, taper)` | 沿相邻顶点逐段复制外观，覆盖朝向和世界尺寸。跳过相邻重合点，按弧长采色和渐细，按有效段错峰。仍可直接指定贴图、加色和全亮 |
| `Draw.textPoints(text, frame, count, height)` | 在 `CoordinateFrame` 的局部 XY 平面排字，取当前世界坐标快照。地面文字可用向上的法线和指北的字顶方向 |
| `Draw.textPoints(text, center, right, count, height)` | 生成可传给 `Draw.points` 或 `group.morph` 的世界坐标。`right` 是读者右方的非零水平向量，按单位长度使用。省略方向的重载默认 `+X`，两个重载都支持指定 `Font` |
| `Draw.formulaPoints`、`Draw.arcPoints`、`Draw.sourcePoints` | 采用绘图命令使用的公式变量、弧线和点源采样规则，返回世界坐标 |
| `Draw.Placement`、`Draw.stylePlacements`、`Draw.validate`、`Draw.place` | 声明位置、外观、寿命、延迟和初始运动。可设置逐点错峰、分段延迟和颜色公式。用 `Draw.place(group, placements, actions)` 在成员就绪后开始编排 |
| `group.oscillate(peakRatio, halfPeriodTicks, cycles, channel, wave)` | [周期缩放](guide-groups.md#分开调整大小和间距)。峰值为倍率，半周期以刻计。省略循环次数或传负数时无限重复。Java 可用二至五参重载。旧 `pulse` 等价于 `BOTH` 和 `TRIANGLE`，仍用 `PULSE` 标签，其他组合走新增的 `OSCILLATE` |
| `group.program(replace, actions)` / `group.ticksUntilDrawReady()` | 等待延迟绘制成员后执行录制。替换要求已有程序尚未下发。用 `GroupProgramCondition` 求值分支公式 |
| `group.move(delta: Vec3, durationTicks: Int, easing: Ease)` | 按相对偏移移动整组。整刻时长的 `move`、`moveAlongOffset`、`movePath`、`rotate`、`recolor`、`scale`、`scaleBy`、`scaleTo` 都可直接传 `Ease` |
| `group.fadeIn(durationTicks: Int, easing: Ease)` / `group.fadeOut(durationTicks: Int, easing: Ease)` | 淡入或淡出。淡出后默认移除成员，可用 `group.fadeOut(ticks, false, Ease.IN)` 保留成员。`group.delay(ticks)` 推进组编排游标 |
| `group.setVariableInterpolated(name: String, value: String, ticks: Int, easing: Ease)` | 在指定刻数内将组变量缓动到目标公式的值 |
| `handle.lightIntensity(multiplier: Float, durationTicks: Int, easing: Ease)` | 将单颗粒子的对外光强乘数缓动到目标值 |
| `group.followEntity(uuid: UUID, offset: Vec3 = Vec3.ZERO, local: Boolean = false)` | 绑定实体轴心。`local = true` 时偏移随实体朝向旋转 |
| `group.destroyAfter(ticks: Int)` / `group.remove()` | 延迟移除或立即清理组。Java 都可直接调用 |
| `manager.spawnAll(specs: List<ParticleSpawnSpec>): List<ParticleHandle?>` | 每个输入下标都有一项，容量拒绝的项为空。需要原因时用 `spawnAllDetailed(specs): List<SpawnResult>` |
| `batch.add(handle)` / `batch.remove(handle)` / `batch.clear()` | 加入句柄、从批次移出已出生的粒子、销毁批次成员。移出待出生的成员会取消排程。批次控制各成员，适合不断补充的粒子流 |
| `ParticleManager.registerTexture(name: String, pngBytes: ByteArray): Boolean` | 登记并同步内嵌 PNG。相同名称沿用第一次登记。返回值表示登记是否成功，实际纹理由客户端解码 |

批量生成按输入顺序使用可用容量。容量内的寿命曲线无效时会抛出 `IllegalArgumentException`，本批不留下粒子或预算占用。超出容量的规格不再展开曲线，`spawnAllDetailed` 对应项返回 `CAPACITY`。

[按命名空间限制粒子](guide.md#按命名空间限制粒子) · [更多形状与尺寸参数](guide.md#绘制形状) · [动画组](guide-groups.md#编排式动画) · [批量生成](guide-particles.md#批量生成与粒子集)

## 外观与光照

| 类型 | 用途 |
| --- | --- |
| `ParticleVisual`、`ParticleStyle`、`ParticleTextures` | 设置尺寸、朝向、混合、贴图、换帧、速度拉丝、软化距离与丝带长度。`glowing` 只让片元免光照；向外投光用 `emitsLight` / `lightLevel`（默认 0），两者互不隐式联动 |
| `ParticleVisual.throughBlocks(Boolean)` | 开启后忽略场景深度和表面淡出。粒子生成、批量生成、发射器和配方均可设置，默认关闭 |
| `ParticleVisual.orderedAlpha(Boolean)` | 默认关闭。开启后该材质的普通 Alpha 四边形按视图深度从远到近混合，即使全局开启 OIT 也生效。加色优先，穿墙和场景材质仍遵守各自的深度规则。DSL 可写 `particleVisual { orderedAlpha = true }` |
| `ParticleTrailStyle` | 设置尾端与头部的宽度倍率、RGBA 和停留刻数。命令与配方使用 `ParticleVisual.trailStyle`，独立动画粒子与函数对象使用 `ParticleRenderOptions.trailStyle` |
| `ParticleTrailGeometry` | 通过 `ParticleTrailStyle.geometry` 指定截面、尾端累计扭转角、路径最大格数和是否隐藏粒子头部。长度 0 取完整的刻级历史 |
| `ParticleTrailProfile`、`ParticleTrailProfile.Point` | 有序的横截面顶点。开放截面沿顶点顺序连边，闭合截面再连接首尾。坐标以拖尾半宽为单位，纹理按轮廓弧长分配 |
| `particleVisual`、`ParticleAppearance`、`Light`、`Blend`、`Facing` | Kotlin DSL 和 Java Builder，分别描述全亮与对外照明 |
| `ParticleCurve`、`CurveKey`、`CurveChannel`、`ParticleLifeCurve` | 逐粒子的外观和光强寿命曲线 |
| `lifeCurve`、`LifeCurves` | 用 DSL 或 Java 入口创建关键帧和淡出包络 |
| `LightShape`、`LightFalloff` | `work.nekow.particledrawing.light` 中的点光、射灯和衰减配置 |
| `ParticleLights`、`LightSample` | 在客户端读取光源位置、亮度、形状和 RGB。用 `sampleLevel(pos)` 采样指定坐标，用 `status()` 获取光场版本和地形更新计数 |
| `ParticleForceFields`、`ParticleForceField` | 在维度内设置、改锚、读取或移除力场。配方通过 `field.acceleration` 读取合成加速度 |

`ParticleCurve.keys` 和 `ParticleLifeCurve.curves` 为只读快照，可供不同配方共享。Java 通过列表修改元素会抛出 `UnsupportedOperationException`。需要调整时，用修改后的关键帧列表新建曲线。

逐颗生成、批量规格和发射器都能用 `fadeOut(4)`、`shrinkTo(0.25f, 3)` 指定寿命末尾的变化。每种简写保留最后一次设置，按淡出、缩放顺序追加到显式曲线，同通道相乘，合计最多 8 条。持续时间应为正且不超过有限寿命。发射器设置时就检查时长和倍率，生成或更新时再核对寿命。逐颗和批量入口保留旧约定，非正时长关闭对应简写。

[光照用法](lighting.md) · [贴图用法](guide-particles.md#贴图登记与下发)

## 采样与运行时生成

| 类型 | 用途 |
| --- | --- |
| `ParticleEmitter`、`EmitterHandle` | 按距离或间隔沿锚点生成粒子，更新参数或停止生成 |
| `ParticleSampling`、`ParticleImageSampler`、`ParticleSeed` | 计数、范围、网格和图片样本 |
| `ParticleSampling.points(points: List<math.Vec3>, repeatEach: Int = 1)` | 按原序为每个坐标连续生成 `repeatEach` 个 `ParticleSeed`。展开后共 1 至 65,536 个样本。Java 可用一参或二参静态重载 |
| `ParticleTextSampler` | 从字符串的字形笔画生成指定数量的坐标；用 `Draw.textPoints` 直接取得世界坐标 |
| `ParticleRecipe`、`RecipeAnchor` | 用样本、公式、筛选、发射窗口（`emitFromTick` / `emitUntilTick`）和锚点声明出生与运动，配置方块或液体碰撞 |
| `SubEmit` | 在配方粒子自然到期或满足 `kill` 时沿球面方向发射一层子粒子 |
| `ParticleSources`、`ParticleSourceHandle` | 启动单轮或持续生成，修改现有实例并停止或移除 |
| `ClientSources.launch(level, recipe, anchor, plan)` / `ParticleSources.launch(level, recipe, anchor, plan)` | 使用 [SourceLaunch](#启动计划) 指定时机和执行模式。将 `launch` 换成 `checkLaunch` 只预检，返回解析出的 `ParticleRecipeMode` |
| `ParticleSources.startBlock(level, plan, anchor)` / `startComposition(level, plan, anchor)` | 从区块发射计划或组合批次计划启动配方，返回运行句柄。区块 `dryRun` 时返回空值 |
| `ParticleSources.startReplacing(level, recipe, anchor, targets, predicate)` | 启动实例化发射器，并按同一谓词替换目标实例中已出生的粒子 |
| `ClientSources.select(level, handles)` / `ParticleSources.select(level, handles)` / `handle.select()` | 同一关卡内按来源 ID 去重。选择 `world()` 或 `local()` 后调用 `once`、`bind` 或 `support`。见[区域作用](#区域作用) |
| `EntityParticleEffects.bind(entity, name, emission, events, emissionMode)` | 在服务端为实体登记命名绑定。持续发射和事件爆发可独立使用。重复登记同名绑定返回 `false` |
| `EntityParticleBurst(recipe, each, stopEmission, mode)` | 按事件位置爆发，选择执行模式、重复触发，以及是否停止同一绑定的持续发射 |
| `EntityParticleEffects.trigger(entity, event, position)` | 在服务端发出自定义事件，返回实际启动的爆发数。内置碰撞和死亡事件由模组派发 |
| `EntityParticleEffects.names(entity)` / `isBound(entity, name)` / `unbind(entity, name)` | 列出、查询或解除绑定。解除后现有粒子继续走完寿命 |
| `ParticleSources.startSynced(level, recipe, anchor, burst)` | 由服务端推进配方。进入视距的玩家收到现存粒子、子粒子和尾迹。返回同一种运行句柄 |
| `ParticleVisual.texture("sheet:namespace:name")` | 引用客户端资源包中按行预排的动画图集，用描述文件指定帧尺寸、帧数和帧率 |
| `ParticleRecipe.strandSamples` | 普通爆发每条光带的样本数。相邻样本共享柔边截面，颜色和尺寸沿段插值 |
| `ParticleRecipe.strandEdgePairs` | 普通配方可用相邻样本对定义带面边界。每个边界顶点可独立写位置、颜色和透明度，贴图 U 沿带长变化，可用换帧贴图让图案运动 |
| `ParticleBloomMode` | `ParticleSceneMaterial.bloom` 默认为 `AUTO`。指定 `NATIVE` 把泛光留给光影包，指定 `CUSTOM` 使用 PD 浮点泛光。强度由 `emission` 指定，取值为 0 到 8，零保持原有绘制方式。Java 可用第六个构造参数传入枚举。详见[泛光方式](shader-compatibility.md#泛光方式) |
| `ParticleSceneMaterial` | 可组合逐像素深度淡出、屏幕空间折射、RGB 色散、粒子色染色和泛光发光强度。用于 `ParticleVisual.sceneMaterial` 和 `ParticleRenderOptions.sceneMaterial`。场景色来自同一绘制阶段的世界快照 |
| `ParticleSources.startInstanced(level, recipe, anchor, burst)` / `burstGpu(level, recipe, anchor)` | 使用客户端配方和常驻实例数据绘制四边形、透明粒子与网格，或在 GPU 上推进四边形弹道 |

[曲线采样](particle-commands.md#曲线采样)可在发射器命令中使用。它沿用配方的出生、运动和外观处理，曲线声明由命令构建。

发射器命令的 `both` 将同一公式写入配方的 `birth` 和 `motion`。命令模板的参数与 `all` 采样数量在构建配方时解析。 [命令写法](particle-commands.md#发射器与模板)

### 启动计划

`start` 默认使用标准模式。`SourceLaunch.automatic()` 沿用发射块和组合的选路规则，场景材质和不适合实例化的光带用标准模式，其他配方尝试实例化。用 `checkLaunch` 检查配方、锚点、模式限制及当前容量。预检不预留容量，也不保证每个图层都能直接绘制。直接启动时只调用 `launch` 即可，启动前会做相同的检查。

| 计划 | 时机和模拟端 |
| --- | --- |
| `SourceLaunch.using(ParticleRecipeMode.INSTANCED)` | 按配方窗口发射，客户端推进。等价于 `startInstanced(level, recipe, anchor)` |
| `SourceLaunch.using(ParticleRecipeMode.GPU, SourceLaunch.Cadence.BURST)` | GPU 弹道仅支持一次爆发，等价于 `burstGpu` |
| `SourceLaunch.synced()` | 仅限服务端入口，由服务端推进并同步状态，等价于 `startSynced` |

三种工厂都接受 `SourceLaunch.Cadence.START`（默认）或 `BURST`，指定 GPU 时必须传 `BURST`。同一配方可复用不同计划。Java 中让服务端模拟一次爆发可写成：

```java
var plan = SourceLaunch.synced(SourceLaunch.Cadence.BURST);
var handle = ParticleSources.launch(level, recipe, anchor, plan);
```

`startBlock` 预演返回 `null`。`startComposition` 先在当前关卡解析点集并预检全部非空批次，预演或全部筛空返回空列表。提交中途失败时逆序移除本次已启动的来源。`startReplacing` 只接受固定锚点、窗口 `0 until 1` 且一次能生出全部样本的实例化配方。先校验全部目标和谓词，客户端等新成员都成功入场再移除匹配的旧粒子。

### 在液面画涟漪

假设 `rain` 是雨滴配方，`ripple` 和 `splash` 是两个子配方。先匹配水面，剩余接触再交给溅射规则。

```kotlin
import work.nekow.particledrawing.api.*
import work.nekow.particledrawing.animation.recipe.RecipeCollision
import work.nekow.particledrawing.math.ResourceId

fun rainContacts(rain: ParticleRecipe, ripple: ParticleRecipe, splash: ParticleRecipe): ParticleRecipe {
    val water = RecipeEmission(
        ParticleEvent.CONTACT, ripple, surface = RecipeCollision.LIQUID,
        decalRadius = 0.75, removeParent = true, stopPropagation = true
    ).forMaterials(ResourceId.parse("minecraft:water"), ResourceId.parse("minecraft:flowing_water"))
    return rain.copy(
        collision = RecipeCollision.SOLID_AND_LIQUID,
        emissions = water + RecipeEmission(ParticleEvent.CONTACT, splash, removeParent = true)
    )
}
```

- 父配方的 `collision` 决定检测哪些碰撞。`surface` 按实际命中类型筛选，接受 `SOLID`、`LIQUID` 或 `ENTITY`，省略时全部匹配。`material` 精确匹配注册名。要包含静止与流动岩浆，可用 `forMaterials` 同时传入 `minecraft:lava` 和 `minecraft:flowing_lava`。在 26.4，静止和流动共用 `minecraft:water` 或 `minecraft:lava`，上述多版本写法仍可用。
- 规则按声明顺序执行。`removeParent` 只决定是否移除父粒子。默认继续匹配，便于在同一次接触叠加多个效果。`stopPropagation = true` 命中后跳过当前接触剩下的规则，死亡事件仍独立执行。
- `decalRadius` 大于 0 时，贴花沿命中法线投影到方块或液体表面。旧配方如果只想给方块贴花，请加 `surface = RecipeCollision.SOLID`。实体不能贴花。液体投影使用客户端已加载的流体形状，避开含水方块的实体部分。单次投影最多生成 64 个面片，大面积平面投影会先合并连续的同高度区域。`wrapDecal` 开启包裹时，液面半径超过 4 格或候选包围盒超过 256 个会改用平面投影。

### 速度拉伸与透明度

开启速度对齐后，横向长条贴图默认沿局部 X 轴对齐并拉伸宽度。纵向长条可用 `ParticleVisual().velocityStretch(VelocityStretch.Axis.Y, 0.6)` 沿高度拉伸。构建器也支持同一重载。代码动画中的粒子和函数对象使用 `ParticleRenderOptions(alignVelocity = true, velocityAxis = VelocityStretch.Axis.Y)`。强度为 0 时只对齐方向。

寿命曲线默认乘以基础值。例如出生透明度和当前曲线值都是 0.5 时，结果为 0.25。用 `recipe.withAbsoluteAlpha(curves)` 可让曲线直接指定透明度。它返回新配方，将出生的 `color.a` 设为 1，替换传入的曲线通道，保留其他通道。`curves` 必须包含 `ALPHA`。显式的 `color.a` 优先于组合颜色中的 alpha，后续运动公式仍可改写基础透明度。

### 配方和发射器签名

| 调用 | 参数与返回值 |
| --- | --- |
| `ParticleSampling.count(count: Int): List<ParticleSeed>` | 1 至 65,536 个归一化采样，公式可用 `i`、`n`、`u`。`range(begin, end, step)` 和 `grid(min, max, step)` 可生成区间或网格 |
| `ParticleSampling.countSequence` / `rangeSequence` / `gridSequence` | 按索引生成样本，联机只发送采样参数。把返回值直接传给 `ParticleRecipe` 可使用大范围采样 |
| `ParticleRecipe(seeds, rate = 8, interval = 1, lifetime = 80, maxAlive = Int.MAX_VALUE, …)` | Kotlin 用命名参数设置 `birth`、`motion`、`lets`、`variables`、`state`、`where`、`kill` 等。`birth/motion/lets` 使用 `Map<String, String>`，`where/kill` 是独立表达式字符串，状态和变量用 `Map<String, Double>` |
| `ParticleRecipe.builder().samples(seeds).build()` | [Java 链式构造](guide.md#java-的配方爆发)。单项 `variable`、`let`、`birth`、`motion`、`state`、`emitterUpdate` 按声明顺序写入，同名覆盖；传入 `Map` 的重载（变量和中间量分别为 `variables`、`lets`）替换整张表。依赖求值顺序时使用单项方法或 `LinkedHashMap`。`build()` 校验失败抛出 `IllegalArgumentException` |
| `RecipeAnchor(position: CoreVec3, entity: UUID? = null, entityId: Int = -1, offset: CoreVec3 = ZERO, local: Boolean = false)` | 固定锚点只给位置。实体锚点使用 UUID，数字 ID 为客户端查找提示。游戏坐标可先 `toCore()` |
| `ParticleSources.start(level, recipe, anchor, burst: Boolean = false): ParticleSourceHandle` | 服务端声明并下发，由各接收客户端推进。仅自己可见时用 `ClientSources.start`。`burst = true` 消费一轮采样。Java 可用三参或四参静态重载 |
| `ParticleSources.startSynced(level, recipe, anchor, burst = false)` | 服务端推进并补发当前状态。它和 `startInstanced(level, recipe, anchor, burst = false)` 都有三参和四参 Java 静态重载 |
| `ParticleSources.burstGpu(level, recipe, anchor)` | 固定坐标、有限寿命的 GPU 弹道爆发 |
| `source.update(recipe)` / `source.variable(name, value)` / `source.anchor(anchor)` | 热更新声明、已声明变量或锚点。GPU 模式有更新限制。更改既有状态字段的名称集合会被拒绝 |
| `source.motionWhere(predicate, motion)` | 替换满足条件的现有粒子的逐刻公式。传空映射保留物理积分，传 `null` 恢复来源当前公式 |
| `source.changeWhere(predicate, changes)` / `source.removeWhere(predicate)` | 对匹配的当前粒子应用公式或移除 |
| `source.stop()` / `source.remove()` / `source.isActive()` | 停止新生、立即移除和检查句柄登记。已停发但还在扫尾时，句柄仍可有效 |

在客户端主线程用 `ClientSources.startInstanced(level, recipe, anchor)` 启动本机效果。十万点的规则采样可直接传 `ParticleSampling.countSequence(100_000)`，将 `rate` 和 `maxAlive` 设为 `100_000`，`emitUntilTick` 设为 `1`。显式的 `List<ParticleSeed>` 每份上限仍为 65,536，分批时每个来源有各自的 `i` 和 `n`。用 `source.variable(name, value)` 改变已声明的目标参数，用 `ClientSources.select(level, handles).local().once(kick)` 对多个来源施加同一次冲击。[实例绘制条件](known-issues.md#大批量实例绘制)

下面的 Kotlin 用例在 `level`（当前客户端关卡）中生成一面会回弹的粒子墙。`origin` 是世界坐标中心，`Vec3` 来自 `work.nekow.particledrawing.math`。示例只调用一次启动函数，运动由配方逐刻计算。

```kotlin
import net.minecraft.world.level.Level
import work.nekow.particledrawing.api.*
import work.nekow.particledrawing.math.Vec3

fun startWall(level: Level, origin: Vec3): ClientSourceHandle {
    val points = ParticleSampling.gridSequence(
        Vec3(-10.0, -6.0, 0.0), Vec3(9.95, 6.45, 0.0), 0.05
    )
    val recipe = ParticleRecipe(
        points, rate = points.size, maxAlive = points.size, lifetime = -1, emitUntilTick = 1,
        variables = mapOf("east" to 0.0),
        birth = mapOf("scale" to "0.28"),
        motion = mapOf(
            "velocity.x" to "velocity.x * 0.8 + 0.03 * (seed.pos.x + east - pos.x)",
            "velocity.z" to "0.8 * velocity.z - 0.03 * pos.z"
        ),
        visual = ParticleVisual().glowing(true)
    )
    return ClientSources.startInstanced(level, recipe, RecipeAnchor(origin))
}

fun hitWall(wall: ClientSourceHandle) {
    wall.select().local().once(
        ParticleRegion.cylinder(Vec3(0.0, 0.0, -5.0), Vec3(0.0, 0.0, 5.0), 6.0),
        RegionVector.axis(1.2, 0.35), RegionWeight.smooth(1.0)
    )
}
```

保存 `val wall = startWall(level, origin)`。在后续输入回调中调用 `hitWall(wall)` 打出冲击，再用 `wall.variable("east", 4.0)` 将目标向东平移四格。途中可改成 `wall.variable("east", -2.0)`，也可以设为 `0.0` 归位。这些操作保留当前速度。用 `wall.remove()` 清场，无限寿命的粒子在停发后仍会留在场中。

让整面墙逐刻变色并缩放时，在 `startWall` 的 `motion` 映射中追加 `"color.r" to "0.5 + 0.4 * cos(time.s * 2)"` 和 `"scale" to "0.28 + 0.07 * sin(time.s * 2)"` 即可。原有两条速度公式继续执行。全亮、不透明等[直写条件](known-issues.md#大批量实例绘制)满足时，GPU 仍按前后两刻插值。若只想让部分粒子变化，可用 `motionWhere`，它会替换所选成员的整套运动公式。清除覆盖后恢复来源的计算规则，不会倒带到选中前的状态。

要让正中一颗粒子暂时单独运动，可以调用 `wall.motionWhere("i == 48200", mapOf("pos.z" to "2 * sin(time.s)"))`。稍后用 `wall.motionWhere("i == 48200", null)` 恢复它的原运动公式。这里的 `i` 按此来源的原始采样顺序计数，第一颗的序号是 0。

让前 100 颗粒子半透明时调用 `wall.changeWhere("i < 100", mapOf("color.a" to "0.5"))`。若要恢复，稍后用同一条件把 `color.a` 设为 `"1"`。当其他外观条件也满足时，下一客户端刻这些成员就能重新直写。调用 `wall.removeWhere("i < 100")` 会只删除这 100 颗，其余成员仍用原来的 `i` 和 `n`。

独立安装时可用[客户端诊断](particle-commands.md#查看配方绘制状态)按来源 ID 检查实际绘制。`ClientSources` 创建的来源标为本地，服务端下发的配方标为网络。命令不改变来源的寿命、预算或运动。

### 区域作用

`world()` 让不同来源共用世界坐标。`local()` 按每个来源自己的坐标系解释位置和向量。世界速度只旋转，不加锚点平移。瞬时作用调用一次就结束。

```kotlin
val cloud = ClientSources.select(level, handles).world()
cloud.once(ParticleRegion.sphere(hit, 4.0), RegionVector.outward(0.8), RegionWeight.smooth(0.6))
```

给移动物体绑定碰撞盒。每刻只在主线程采集一次姿态，同一绑定的所有来源共用。物体停下时不必重建绑定。`pose` 使用 PD 的 `math.Vec3`，角度单位为度。

```java
var box = ParticleRegion.box(new Vec3(-0.3, 0, -0.3), new Vec3(0.3, 1.8, 0.3));
var solid = RegionField.builder(box, new RegionAction.KeepOutside(0.02, true))
    .breakDistance(5.0).build();
var scope = ClientSources.select(level, handles).world();
if (scope.support(solid) == RegionSupport.SUPPORTED) {
    RegionBinding barrier = scope.bind(solid, () -> new RegionPose(
        new Vec3(entity.getX(), entity.getY(), entity.getZ())));
    // 在实体离场时调用 barrier.close()
}
```

用同一条轨迹带动附近的粒子。下例的 `tracker` 是返回 `RegionPose` 的 `RegionTracker`，移动段在 18 刻内逐渐衰减。离轴比例从正变负，粒子先散开再向路径回卷。

```kotlin
val path = RegionHistory(18, minSpeed = 0.03, fullSpeed = 0.45)
val wind = RegionVector.pathVelocity(0.35) + RegionVector.fixed(Vec3(0.0, 0.04, 0.0)) +
    RegionVector.perpendicularOffset(0.12, -0.16)
val wake = RegionField(
    ParticleRegion.ellipsoid(Vec3.ZERO, Vec3(3.35, 4.295, 3.35)),
    RegionAction.Advect(wind, 0.1, RegionWeight.quadratic()), path, breakDistance = 5.0
)
val air = cloud.bind(wake, tracker)
```

| 操作 | 生效时机 |
| --- | --- |
| `where("i % 2 == 0")` | 冻结当时已存活的原始序号。每个客户端在安装绑定时独立取样，空选区不会在下一刻重选。未筛选的绑定包含后续新生粒子 |
| `once(kick)` | 已尝试过模拟的来源立即改速度，不移位置。首次尝试前按到达顺序排队，在首次正常推进后执行一次。暂停、越界、缺失锚点、空发射或首次推进异常都不延到下次。返回值只统计本机即时执行的部分 |
| `bind(field)` | 先运行配方，再叠加速度变化、积分、平流、约束，最后发布渲染端点。新生粒子只做约束，从下一刻起受加速度与平流影响。脚本直接写位置仍接受平流与约束 |
| `move(pose)` / `follow(tracker)` | 切换到手动位置或每刻跟随。超过断开距离即清空路径，从新位置开始检测 |
| `update(field)` | 整组预检通过才替换作用，保留选区，重新计算时限和历史 |
| `pause()` / `resume()` / `close()` | 暂停时冻结时限并清空轨迹。可重复关闭。停发保留存活粒子，移除最后一个来源或卸载关卡时自动释放 |
| `binding.stats` | 本机上刻的候选、命中、未解冲突和来源模拟纳秒，耗时包括配方。多绑定可能共享这段耗时。服务端仅分发声明，不回传粒子统计 |

先用 `support()` 或 `support(field)` 查询能力和拒绝原因。STANDARD 与 INSTANCED 共用模拟，符合原有条件的实例仍可直绘。GPU 和服务端逐粒同步的来源拒绝区域作用。硬约束拒绝柱、胶囊、方块或实体碰撞、逐帧位置覆盖、动态重采样与带状几何。无法确定片元范围时可显式选择 `includeVisualExtent = false`，只检查粒子中心。

`once` 返回本次调用的 `RegionStats`，持续作用读 `binding.stats`。本地一次调用的 `candidates` 是已开始模拟的来源中入选的成员数，持续作用按通过区域包围盒初筛的次数统计。一次调用的 `elapsedNanos` 计入选区求值，持续作用按参与来源的模拟时间计，同一来源有多个绑定时不能把各绑定用时相加。服务端只投递声明，没有客户端命中统计。

完整平面网格可以共享行列计算，包括静止网格和很短的运动公式。局部作用只为发生变化的成员保留独立运动状态。随机、跨轴依赖、读取世界、成员已交给调用方等情形不能用这条路径。是否共享行列与是否直绘是两项判断。

每个来源最多 16 项绑定，每项最多 4096 个来源。每个作用表最多 4096 项绑定，来源数乘轨迹刻数的合计不超过 65536，无历史按 1 计。客户端本地与共享分开计费，每表最多预留 4194304 个筛选序号。超限或不支持时会拒绝注册，原绑定保持有效。

共享 `where` 在分包前按所有目标可能同时存活的粒子数预检。服务端根据发射窗口、频率、寿命、爆发样本数及 `maxAlive` 预留空间，改动发射计划后也考虑旧粒子。持续发射且寿命无限时，请显式设置 `maxAlive`。不带谓词的作用不占用筛选序号。

#### 从线段冲量迁移

保留 `RecipeSegmentImpulse` 的构造、复制和解构。已有 `spec` 可直接写 `handle.select().local().once(spec.asKick())`。旧集合调用返回 Unit，旧句柄调用仍返回自身。新代码直接组合半开柱、轴向随机速度、离轴比例和空间权重。

```java
var axis = RegionVector.axis(speed, jitter).plus(RegionVector.perpendicularOffset(radial));
ParticleSources.select(level, sources).local().once(
    ParticleRegion.cylinder(start, end, outer), axis, RegionWeight.smooth(inner));
```

聊天和函数文件里的 [`impulse … segment`](particle-commands.md) 原样保留。旧组合仍用 `recipe_impulse`，每包最多 4096 个可见来源。新增 `recipe_region` 每包最多 1024 个，限服务端下发。后加入者只接收当时仍有效的绑定，从当前姿态开始，不重放瞬时作用或旧轨迹。跨端使用时服务端与客户端均需支持协议 71。旧冲击类型和四个旧调用入口保留二进制兼容，编译时提示迁移。

### 更多配方用法

完整的配方可直接从[可编译示例](guide-particles.md#配方生命周期)开始。字段、公式输入、单位和模式限制见 [发射器参考](command-v2-design.md#4-发射器)。Java 可复制[完整的配方构造示例](guide.md#java-的配方爆发)，或使用更短的 `ParticleEmitter` Builder。

配方中的公式、变量和状态表没有固定项数上限。向客户端发送配方时，每项按现有字段长度编码，整份配方受网络载荷大小限制。旧的 `ParticleRecipe.MAX_FIELDS` 常量已移除。

数据包的 `let`、`spawn`、`move` 和 `both` 赋值块使用同一套配方字段与公式规则。 [发射器赋值块](command-v2-design.md#43-公式与求值阶段)

命令 `sample pointset <名> repeat_each <次数>` 会为每个源点连续创建多个 `ParticleSeed`。 [点集采样](command-v2-design.md#42-锚点与采样)

## 点源与点集

| 类型 | 用途 |
| --- | --- |
| `PointSource` | 可被形变等消费者使用的点来源：`Formula` / `Text` / `Image` / `Mesh` / `GroupRef` / `NamedSet` / `Points`，也可自定义实现 |
| `PointSource.prepare(context, members)`、`PreparedPointSource.morphPoints(context, anchor, local)` | 准备阶段缓存采样点；真正使用时才取组/点集快照，并按 `world` / `local` 落锚点 |
| `PointSet` | `work.nekow.particledrawing.pointset` 中的不可变点集，每集最多 65,536 点：`transformed` / `concatenated` / `filteredByFormula` / `sortedBy` / `shuffled`，所有操作返回新对象 |
| `PointSet.indicesIn(region, pose)` | 用 `ParticleRegion` 的球、椭球、盒、平头柱或胶囊筛选原索引。表面不计入，柱体含起始面、不含结束面。`indicesNearSegment` 保留闭段和边界 |
| `ParticleRegion.bounds(pose)` / `sample(point, pose, index)` | 取得包围盒或命中距离、单位法线和离轴向量。姿态按缩放、Z/X/Y 旋转、平移的顺序应用。无命中返回 null |
| `RegionKick(region, vector, weight, pose)` | 一次性增加速度，单位格/刻。轴向随机使用粒子原始序号，`outward` 使用单位法线，`perpendicularOffset` 乘离轴距离。`weight.randomize(0.2, 39)` 对每颗稳定地乘 0.8 到 1.0 |
| `RegionField.builder(region, action)` | 可选 `duration(ticks)`、`history(path)` 和 `breakDistance(blocks)`。0 刻表示持续生效，默认超过 16 格断开。定时的加速度和平流可用 `fade(RegionFade.LINEAR)` 在作用期间淡出 |
| `RegionAction.Acceleration` / `Advect` | 加速度单位为格/刻²，平流在积分后追加位移，`transfer` 指定写回速度的比例。配方直接指定位置的轴跳过常规速度积分 |
| `RegionAction.KeepOutside` | 盒、球和椭球扫相对线段。默认含片元半对角线，`gap` 另加间隙。变尺寸取两帧外包尺寸，转动期间用包围球。冲突按绑定顺序迭代四轮，剩余冲突计入 `unresolved` |
| `RegionHistory` | 记录最近 1–64 刻移动段的中点。低于或等于 `minSpeed` 不再留样，`fullSpeed` 达到满强度，`maxSpeed` 限制速度样本。支持常量、线性、二次淡出及取最强、求和、限幅求和。等权时最新段优先 |
| `PointAxis`、`PointTransform` | 平移、绕轴旋转、缩放、镜像；旋转与缩放相对原点，按顺序应用 |
| `ParticleGroup.morph(source)` / `morph(pointSet)` | 直接以点源或核心点集为目标，槽位数按点集长度生成 |
| `PointSets` | 维度内命名点集库：`define` / `find` / `get` / `names` / `remove` / `discard`，只存相对坐标 |
| `SampleAsset` | 工作目录文件或资源包素材，图片/模型采样共用 |

[命令写法](command-v2-design.md#34-形变) · [点集用法](particle-commands.md#文字变文字)

## 单位、表达式与退场

组表达式通过 `ParticleGroup.defineEntity(handle, uuid)` 绑定实体，脚本读取 `entity.<handle>.pos` 或 `world.rain`。组与配方用 `pos.x`、`color.r` 和 `scale` 表示属性。 [旧名称迁移](formula-migration.md)

组程序写入基础外观后，粒子的寿命曲线仍会调制颜色、透明度和尺寸。

| 类型 | 用途 |
| --- | --- |
| `Time`、`Length`、`Angle`、`AngularSpeed`、`Velocity`、`Acceleration`、`Lifetime`、`Ease` | 带单位的参数、时间与缓动 |
| `Scalar`、`Vector`、`Direction`、`ExpressionFrame`、`ExpressionMember`、`ExpressionPosition` | Kotlin 类型化组表达式，描述时间、索引、坐标和输出属性 |
| `ParameterInfo`、`TypedExpression`、`Phase`、`PhaseParameter` | 表达式参数、固定与可更新运行阶段 |
| `Getters`、`GetterProps`、`EntityProp`、`WorldProp` | 组公式可读取的实体与世界属性。`Getters` 位于 `animation.script` |
| `vec3`、`Angles`、`Scalars`、`Expressions`、`ExpressionTextBuilder` | 向量和标量运算，以及 Java 表达式编写入口 |
| `ExitSpec`、`ParticleSizeExit`、`ExitState`、`Exits` | 组和批量都能用 `particleSize.to(value, over, easing)` 调整尺寸。默认保留成员，`removeWhenComplete()` 在完成后清理 |
| `group.exit { fade(ExitChannels.SIZE_AND_LIGHT, over, easing).removeWhenComplete() }` | 兼容旧 `shrinkAndRemove`。从当前宽高和有效对外光强缓动到零，继续跟随锚点并运行组动画。只收束尺寸或光强用 `SIZE` 或 `LIGHT`。正整数个粒子更新步后等最后的插值归零，按可见成员回报移除整组 |
| `ExitSpec.onComplete(action: Runnable)` | 正常完成或兜底回收时执行一次。要求移除时在移除后执行。重定向、手动移除和关卡卸载取消旧回调。空组可同步完成 |

## 动画与特效

### 程序化场景

`api.procedural` 的公开数据使用核心 `Vec3` 和 `ResourceId`，客户端入口从主线程调用。 [使用指南](procedural-scenes.md)

| 入口 | 用途 |
| --- | --- |
| `ClientProceduralScenes.play(clip, limits, quality, draw): ProceduralPlayResult` | 启动客户端本地场景，使用 `playback` 或读取拒绝原因 |
| `ClientProceduralScenes.capabilities()` / `registerMaterial(id, material, fallback)` | 查询后端能力，登记只读材质和已登记的回退键 |
| `ProceduralClip(effect, instance, origin, seed, durationTicks, startGameTick, cues)` | 场景身份、空间原点、随机种子和游戏时间，`cues` 默认为空 |
| `ProceduralFrame.local` / `layer` | 建立嵌套局部变换、声明样式和图层预算优先级 |
| `ProceduralLayerLimits(maxGridPoints, limits)` / `ProceduralCanvas.remainingBudget()` | 收紧单层额度，区分投影点上限与总点数，读取回调内的剩余额度 |
| `ProceduralCanvas.point` / `triangle` / `quad` / `line` / `surface` | 写入本帧几何，颜色为非预乘 ARGB |
| `ProceduralCanvas.ribbon` / `pathPoints` | 按变换后的世界弧长提交飘带和沿途方片 |
| `ProceduralPlayback.at` / `pause` / `resume` / `seek` / `speed` / `stop` | 注册一次性标记、控制播放进度和场景生命期 |
| `ProceduralPlayback.attach` / `follow` / `own` / `stats` | 登记表面绑定、接管本地动画或释放回调、读取逐层统计 |
| `ClientProceduralScenes.budgetStats(namespace)` / `ProceduralPlayback.memoryStats(layer)` | 查询最近完成视图的共享预算，或本层工作区峰值与保留顶点容量 |
| `ProceduralPlayback.updateLimits` / `updateQuality` / `ProceduralFrame.qualityScale` | 在播放中调整下一视图的额度和质量，并读取网格实际间距倍率 |
| `ClientParticleTerrain.snapshot(level, origin, yaw, reach, below, above)` | 在已加载区块捕获碰撞盒，返回可独立执行 `peak` 和 `floorAt` 的快照 |

### 时间轴动画与运行时

| 类型 | 用途 |
| --- | --- |
| `Animation` | 用 Kotlin DSL 或 Java Builder 构建动画，也可用 `fileNames()` / `loadFile(name)` 列出和读取签名文件。调用 `play(level, origin)` 向当前维度的玩家下发 |
| `Animation.variableNames(level)` / `updateVariableInLevel(level, name, value)` | 查询播放中动画的函数对象变量并下发有限数值。用 `Animation.stopAll(level)` 停止该维度的动画与锚定特效 |
| `Effects`、`EffectHandle`、`EffectOptions` | 服务端注册、播放、锚定、控制时间轴和修改参数 |
| `ClientEffects`、`ClientEffectHandle` | 客户端本地播放与控制 |
| `EffectHandle.setSpeed` / `ClientEffectHandle.setSpeed` | 传入与 `EffectOptions.speed` 相同的倍速。正常速度为 `1.0`，半速为 `0.5`。服务端控制需要 `Authority.SERVER` |
| `ParticleKeyframes` | `play(players, asset, pos, yaw)` 与 `stop(players)` 向指定玩家发送关键帧控制，资产从各客户端资源包读取 |
| `ParticleCameras` | 在服务端为指定玩家设置镜头坐标和方向（`set`）、朝向目标点（`lookAt`）或恢复视角（`stop`） |
| `ClientAnimations` | 在客户端预览动画摄像机、读取播放状态和重载动画及程序化贴图 |
| `ParticleAnimation`、`TrackPr`、`UvData` | `animation` 包中的动画模型、轨道分量和贴图取景规格 |
| `MorphOptions`、`MorphSpace` | `animation.morph` 包中的组形变配置。默认 `WORLD`，局部模式使用 `LOCAL` |
| `ParticleRuntime`、`RuntimeInstanceHandle`、`RuntimeGuards` | 运行时实例、定义、事件、守卫、持久化和预算，详见[原子运行时](atomic-runtime.md#8-api) |
| `ParticleRuntime.registerRecipe(id, recipe)` / `defineRecipe(definitionId, recipeId, tags)` | 把代码配方注册为模组资源，并用资源 ID 创建可供 API 和 `runtime instantiate` 共用的定义 |

[播放与构建动画](animation.md) · [核心与平台类型转换](multiversion.md#类型与原生服务)
