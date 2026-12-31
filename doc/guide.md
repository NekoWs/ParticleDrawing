# Kotlin 与 Java 使用指南

先照[接入示例](getting-started.md#在模组中调用-api)画出一个圆。下文用 `m` 或 `manager` 表示创建粒子的管理器，`center`、`pos`、`a/b/c/d` 和 `start/end` 等世界坐标由调用方提供。除非另有说明，`Vec3` 指 `net.minecraft.world.phys.Vec3`。

| 想做什么 | 从这里看 |
| --- | --- |
| 画圆、曲线、文字，调整颜色 | [绘制形状](#绘制形状) · [渐变着色](#渐变着色) · [完整示例](#绘制示例) |
| 让整个图案一起移动、旋转、变形 | [粒子组动画](guide-groups.md) |
| 给一颗粒子换贴图，或让它跟随实体 | [单粒子与贴图](guide-particles.md#单粒子) |
| 持续生成尾迹，或在命中时爆发 | [发射器](guide-particles.md#运行时发射器) · [配方](guide-particles.md#配方生命周期) · [实体事件](guide-particles.md#将配方绑定到实体事件) |
| 用 Java 或 Kotlin 管理时长、尺寸和退场 | [单位与表达式](#单位表达式与退场) · [Java 示例](#java) |

查类型、签名和默认值用 [API 参考](api-reference.md)。另见[播放动画文件](animation.md)、[动态光照](lighting.md)和[在客户端绘制面片与飘带](procedural-scenes.md)。

## 本地绘制

在客户端主线程使用 `ClientParticles.of(clientLevel)`，在服务端主线程使用 `ParticleManager.of(serverLevel)`。把管理器传给同一个函数，即可在本机或共享世界绘制上升的圆环。

```kotlin
fun rise(manager: ParticleManager, center: Vec3): ParticleGroup =
    Draw.circle(manager, center, 1.0, 16)
        .move(0, 2, 0, 6)
        .retire()
```

本地的延迟生成、追加编排、退场和完成回调由客户端推进，暂停时随游戏暂停，不会向服务器发出完成回报。切换关卡后重新获取管理器。单人世界也遵循这套规则。只选择一次触发入口，以免同一事件在两端各画一遍。

本机配方用 `ClientSources.start(level, recipe, anchor)`，动画用 `ClientEffects.play(animation, Anchor.Fixed(center), EffectOptions())`。本机贴图通过 `ClientParticles.registerTexture(name, pngBytes)` 登记，返回值非空时传给 `texture(...)`。文件只保存在本机。详见[本地绘制与共享绘制](api-reference.md#本地绘制与共享绘制)。

## 按命名空间限制粒子

在对应主线程为自己的模组获取管理器。同一端、同一关卡和同一命名空间的调用共享三个上限。客户端使用 `ClientParticles.of(level, namespace, budget)`，与服务端同名的预算各自独立。

```kotlin
val limits = ParticleBudget(maxParticles = 1200, maxEmitters = 8, maxEmitterParticles = 400)
val fx = ParticleManager.of(level, "examplemod", limits)
val glass = particleVisual { orderedAlpha = true }
val ring = Draw.circle(fx, center, radius = 1.5, count = 48,
    colorFn = ColorSource.of(Color.WHITE.withAlpha(0.5f)), visual = glass)
val sparks = fx.emitter(Anchor.Fixed(center)).interval(1).life(12).maxAlive(24).spawn()

// 效果结束时
sparks.stop()
ring.exit { fade(ExitChannels.SIZE_AND_LIGHT, 6.ticks, Ease.IN_OUT).removeWhenComplete() }
```

Java 可用 `ParticleManager.of(level, "examplemod", new ParticleBudget(1200, 8, 400))`。
命名空间由 1 至 256 个小写英文字母、数字、下划线、点或连字符组成。关卡存续期间保持同一份限额。
组与成员必须属于同一命名空间，跨命名空间调用 `getGroup` 返回空值。

- 单颗、粒子组和批量生成共享 `maxParticles`。已满时 `spawn()` 返回空值，`spawnAllDetailed` 对应条目标为 `CAPACITY`。普通延迟出生到点检查，`Draw.place` 预订整批，可用 `Draw.availableCapacity(fx)` 预查。退场中的成员保留额度直到回收。
- `maxEmitters` 限制该管理器所属命名空间的发射器声明数。超额时返回的句柄 `isActive()` 为假。停止后可立即登记新发射器。
- 各客户端同时执行单台 `maxAlive` 和共享的 `maxEmitterParticles`。已停发的尾粒子直到自然回收才释放额度，满额期间跳过的出生不会积压。

这些上限与整合包的维度、每玩家和客户端渲染上限同时生效。它们不会改写全局配置或预留全局资源。
旧入口 `ParticleManager.of(level)` 沿用全局规则。配方、动画和 `ParticleRuntime.configureBudget` 管理的运行时资源分别按其自身规则计数。

## 场景材质与带面

需要让前层遮住后层时，可单独给材质设置 `ParticleVisual().orderedAlpha(true)`。只有选中的非加色粒子进入从远到近的排序批次。其他材质继续遵循客户端的透明度设置。排序范围和调试回退见[透明度限制](known-issues.md#顺序无关透明oit)。

`look distortion 12 dispersion 0.5 refraction_tint 0.25` 让背景沿贴图 RG 指定的方向偏移。A 控制覆盖率，粒子色可另作染色。可用 `depth_fade` 让材质与场景交界处淡出。
`look color aqua emission 1.6` 默认跟随光影环境。用 `bloom custom` 固定使用 PD 泛光，或用 `bloom native` 交给光影包。全亮仍用 `glow`，地形照明仍用点光与射灯。

```kotlin
val aqua = ParticleVisual().apply {
    sceneMaterial = ParticleSceneMaterial(emission = 1.6f, bloom = ParticleBloomMode.CUSTOM)
}
```

把 `aqua` 交给粒子构建器的 `visual(aqua)`。颜色由构建器的 `color(Color.CYAN)` 指定。详见[泛光方式](shader-compatibility.md#泛光方式)。

普通粒子配方支持 `strand 4 edge_pairs`。为四个样本依次提供左下、右下、左上、右上的位置，即可搭出一个具有连续 UV 的带面。增加样本对后，可以通过位置公式弯曲、转动带面或把两端收成尖角。每个顶点的颜色和透明度由它自己的采样与运动公式计算。

## 选择配方的执行方式

`ClientSources.start` 在本机按标准模式播放。想沿用发射块的自动选路，可以直接传计划。已知要用实例绘制时，将计划换为 `SourceLaunch.using(ParticleRecipeMode.INSTANCED)`。

```kotlin
val plan = SourceLaunch.automatic()
val handle = ClientSources.launch(level, recipe, anchor, plan)
```

共享效果用 `ParticleSources.launch`。需要服务端记录当前状态时传 `SourceLaunch.synced()`。详见[启动计划](api-reference.md#启动计划)。

## 绘制形状

已有点集可以先按区域选点。`points.indicesIn(ParticleRegion.sphere(center, 4.0))` 返回离中心不足 4 格的原索引。换成 `ParticleRegion.box(min, max)` 就能选一个长方体内的点。这里的向量用 `work.nekow.particledrawing.math.Vec3`。

同一形状可以搭配不同运动。例如给半径 4 格内的点一个向外的速度增量，或让粒子在这个范围内持续上升 20 刻。

```kotlin
val area = ParticleRegion.sphere(center, 4.0)
val burst = RegionKick(area, RegionVector.outward(0.8), RegionWeight.smooth(0.6))
val up = RegionAction.Acceleration(RegionVector.fixed(Vec3(0.0, 0.02, 0.0)))
val lift = RegionField.builder(area, up).duration(20).build()
val selected = ClientSources.select(level, handles).world()
selected.once(burst)
val binding = selected.bind(lift)
```

`handles` 来自同一客户端关卡。共享效果用 `ParticleSources.select(serverLevel, handles)`。坐标相对发射器时选 `local()`。可以提前调用 `binding.close()` 停止上升。更多示例见[移动碰撞盒和尾流](api-reference.md#区域作用)。


`Draw` 的绘制方法通常返回 `ParticleGroup`，可以继续编排。`Draw.polygon` 返回带命名部件的 `Shape`，`Draw.textPoints` 和 `Draw.cuboidEdgePoints` 返回采样坐标。

通用可选参数：

| 参数 | 类型 | 说明 |
| --- | --- | --- |
| `colorFn` | `ColorSource` | 沿形状参数 t ∈ [0,1] 着色，默认纯白 |
| `scale` | `Float` | 粒子大小，编辑器单位，默认 1 |
| `stagger` | `Int` | 逐粒子入场间隔（tick），第 i 个粒子延迟 i×N 出现，默认 0 |
| `group` | `ParticleGroup?` | 复用已有组而不是新建，默认 null |
| `visual` | `ParticleVisual` | 外观规格：贴图、柔边形状、各向异性、朝向、加色、免光照、光强乘数 |
| `taper` | `Boolean` | `line`、`curve` 和 `helix` 沿线从细到粗，默认 false。`polyline` 默认收细两端 |
| `lifeCurve` | `ParticleLifeCurve?` | 逐粒子寿命曲线，控制淡入和收放 |
| `lifetime` | `Int` | 逐粒子寿命，从各自出生开始计算，默认 `-1` 表示无限 |

```kotlin
val m = ParticleManager.of(level)

// 单颗粒子
Draw.dot(m, Vec3(0.0, 64.0, 0.0))

// 线段：start → end，count 颗粒子
Draw.line(m, start, end, count = 40,
    colorFn = ColorSource.gradient(Color.CYAN, Color.MAGENTA))

// 自由曲线：任意参数函数
Draw.curve(m, { t -> center.add(t * 10.0, kotlin.math.sin(t * Math.PI) * 3.0, 0.0) }, steps = 60)

// 绕 Y 轴转两圈
Draw.helix(m, center, radius = 1.5, height = 4.0, turns = 2.0, count = 64)

// 在 XY 平面画一周期正弦波
Draw.sineWave(m, center, width = 6.0, amplitude = 1.0, cycles = 1.0, count = 32)

// 圆周与圆盘（axis 选择所在平面）
Draw.circle(m, center, radius = 4.0, count = 80, axis = Draw.Axis.XZ)
Draw.disc(m, center, radius = 4.0, perimeterCount = 80, layers = 8)

// 三角形与六芒星（两个形状可分别着色）
Draw.triangle(m, center, radius = 3.0, segmentsPerEdge = 30)
Draw.hexagram(m, center, radius = 3.0, segmentsPerEdge = 40,
    colorFn1 = ColorSource.of(Color.RED),
    colorFn2 = ColorSource.of(Color.BLUE))

// 矩形网格（hollow = 只描边）与长方体
Draw.rect(m, center, width = 6.0, height = 4.0, hollow = true)
Draw.cuboid(m, center, width = 6.0, height = 6.0, depth = 6.0, hollow = true)

// 球体
Draw.sphere(m, center, radius = 3.0, count = 400)

// 折线：每段一颗沿线段躺好的贴图，一条调用画完一条丝
Draw.polyline(m, listOf(a, b, c, d), thickness = 0.12f, additive = true, glowing = true)
```

只绘制立方体棱线时，可将各棱的采样点拼成一组。文字也可以先按阅读方向采样，再用 `Draw.points` 绘制。

```kotlin
val edges = Draw.cuboidEdgePoints(center, 2.0, 2.0, 2.0, particlesPerEdge = 5)
Draw.points(m, center, edges.flatten(), stagger = 1)

val letters = Draw.textPoints("HI", center, Vec3(0.0, 0.0, -1.0), count = 128, height = 2.0)
Draw.points(m, center, letters)
```

把字铺到地面，让字顶朝北。第二个向量是平面法线，第三个向量给出字顶方向。

```kotlin
val floor = Frames.fixed(center, Vec3(0.0, 1.0, 0.0), Vec3(0.0, 0.0, -1.0))
Draw.points(m, center, Draw.textPoints("HI", floor, 128, 2.0))
```

### 贴图与柔边形状

程序化粒子的默认外观是纯白硬边方块。需要柔边圆点、丝线或辉光时通过 `visual` 或形状专用参数给外观：

```kotlin
import work.nekow.particledrawing.api.ParticleStyle
import work.nekow.particledrawing.api.ParticleVisual

// 柔边圆点：黑核、能量球、薄雾一类不能是方块的效果
Draw.sphere(m, center, 1.2, count = 120,
    visual = ParticleVisual().style(ParticleStyle.SOFT_DOT).additive(true).glowing(true))

// 柔边点阵排成一条丝
Draw.line(m, a, b, count = 24, scale = 0.4f,
    visual = ParticleVisual().style(ParticleStyle.SOFT_DOT), taper = true)

// 一条丝 = 一颗粒子（内置线段贴图，长轴自动对齐线段方向）
Draw.polyline(m, points, thickness = 0.1f, taper = true, additive = true, glowing = true)

// 每段沿用同一套外观，方向和尺寸由线段决定
val guide = ParticleVisual().throughBlocks(true).glowing(true)
Draw.polyline(m, points, guide, thickness = 0.1f, taper = false)

// 自己登记的贴图，尺寸按世界格给
Draw.polyline(m, points, thickness = 0.2f, texture = "mymod:bolt", additive = true)
Draw.circle(m, center, 3.0, 60, visual = ParticleVisual().texture("mymod:glass").uv(0f, 0f, 32f, 32f))
```

### 波浪入场

使用命令时可通过 `stagger` 和 `enter fade_grow` 配合完成逐颗入场，并用 `cuboid edges` 按棱线顺序绘制。详见[逐粒子入场](particle-commands.md#逐粒子入场)。

`stagger = N` 让第 i 个粒子延迟 i×N tick 出现：

```kotlin
// 200 个球面粒子每隔 2 tick 依次出现，约 7 秒展开
Draw.sphere(m, center, 5.0, count = 200, stagger = 2)
```

每颗粒子的入场参数不同时，可用 `Draw.Placement` 指定位置、寿命与初始运动。下面的组在第二颗粒子入组后开始淡入。

```kotlin
val group = m.createGroup(center)
val members = listOf(
    Draw.Placement(center, lifetime = 40),
    Draw.Placement(center.add(0.5, 0.0, 0.0), lifetime = 40, delay = 3),
)
Draw.place(group, members) { it.fadeIn(8, Ease.OUT) }
```

### 片元自己入场

形状末尾可以接一条逐粒子寿命曲线，让每颗粒子自己淡入或收放。直接缩组会把形状的间距与半径一起缩掉，
不是片元入场的效果：

```kotlin
Draw.sphere(m, center, 5.0, count = 200,
    lifeCurve = ParticleLifeCurve.of(
        ParticleCurve.alpha(CurveKey.at(0, 0f), CurveKey.at(10, 1f, EasingType.EASE_OUT)),
    ))
```

配合 `stagger` 就是逐颗冒出来。曲线随生成包一次下发，运行期没有逐帧带宽。
曲线按渲染帧的分数游戏年龄采样，1～2 tick 的短尾在高刷下也能走到中间值与零末端；
`CurveChannel.LIGHT` 是独立的光强通道，不会改颜色、透明度或尺寸。

## 渐变着色

`t ∈ [0,1]` 是形状参数：线段为起点到终点的进度，圆周为一圈的进度，球面为顶到底的进度。

```kotlin
// 固定颜色
ColorSource.of(Color.ORANGE)

// 双色插值
ColorSource.gradient(Color.YELLOW, Color.RED)

// 彩虹扫过
ColorSource.rainbow(alpha = 1f)

// 自定义 lambda
Draw.line(m, a, b, 50, colorFn = ColorSource { t -> if (t < 0.5) Color.BLUE else Color.WHITE })
```

## 编排式动画

用 [`ParticleGroup`](guide-groups.md) 控制成员固定的图形。相邻动作同时开始，`delay(n)` 让后面的动作推迟 n 刻。按要改变的部分选择示例。

- <a id="轴心"></a>[轴心](guide-groups.md#轴心) · <a id="可移动轴心"></a>[可移动轴心](guide-groups.md#可移动轴心)
- <a id="一次性变换"></a>[一次性变换](guide-groups.md#一次性变换) · <a id="旋转可叠加"></a>[旋转可叠加](guide-groups.md#旋转可叠加) · <a id="增量追加"></a>[增量追加](guide-groups.md#增量追加)
- <a id="生命周期与完成信号"></a>[生命周期与完成信号](guide-groups.md#生命周期与完成信号) · <a id="持续运动"></a>[持续运动](guide-groups.md#持续运动) · <a id="实体通道与公式"></a>[实体通道与公式](guide-groups.md#实体通道与公式)
- <a id="字幕与形状切换"></a>[字幕与形状切换](guide-groups.md#字幕与形状切换) · <a id="脚本层形变"></a>[脚本层形变](guide-groups.md#脚本层形变) · <a id="实体和世界属性参考"></a>[实体和世界属性参考](guide-groups.md#实体和世界属性参考)
- <a id="变量热更"></a>[变量热更](guide-groups.md#变量热更) · <a id="组合示例"></a>[组合示例](guide-groups.md#组合示例) · <a id="命令里的程序模板"></a>[命令里的程序模板](guide-groups.md#命令里的程序模板)

## 单粒子

用 [`manager.create()`](guide-particles.md#单粒子) 设置一颗粒子的属性。`spawn()` 可能返回 `null`，请先判断是否创建成功。

- <a id="外观"></a>[外观](guide-particles.md#外观) · <a id="贴图登记与下发"></a>[贴图登记与下发](guide-particles.md#贴图登记与下发) · <a id="原版与模组粒子贴图"></a>[原版与模组粒子贴图](guide-particles.md#原版与模组粒子贴图)
- <a id="寿命曲线"></a>[寿命曲线](guide-particles.md#寿命曲线) · <a id="首帧插值端点"></a>[首帧插值端点](guide-particles.md#首帧插值端点) · <a id="逐-tick-跟随与力驱动"></a>[逐 tick 跟随与力驱动](guide-particles.md#逐-tick-跟随与力驱动) · <a id="实体锚点"></a>[实体锚点](guide-particles.md#实体锚点)

## 批量生成与粒子集

[批量生成](guide-particles.md#批量生成与粒子集)适合一次爆发。需要不断增删成员时，用 `ParticleBatch` 保留仍在活动的句柄。

## 运行时发射器

[发射器](guide-particles.md#运行时发射器)沿锚点持续生成粒子。需要碰撞、条件和事件时，改用配方。

- <a id="发射预算"></a>[发射预算](guide-particles.md#发射预算) · <a id="配方生命周期"></a>[配方生命周期](guide-particles.md#配方生命周期) · <a id="将配方绑定到实体事件"></a>[将配方绑定到实体事件](guide-particles.md#将配方绑定到实体事件)

## 缓动

内置 14 种缓动，包括 `LINEAR`、`EASE_IN`、`EASE_OUT`、`EASE_IN_OUT` 及其 `*_QUAD`、`*_CUBIC`、`*_BOUNCE` 和 `*_ELASTIC` 变体。用 `EasingType.NONE` 可将前一关键帧的值保持到下一帧。下面是自定义三次贝塞尔曲线的写法。

```kotlin
val custom = EasingType.custom(0.68, -0.55, 0.265, 1.55)   // (x1, y1, x2, y2)
```

## 绘制示例

```kotlin
// 上升的螺旋烟雾环
fun smokeRing(m: ParticleManager, c: Vec3) {
    Draw.curve(m, { t ->
        val ang = t * Math.PI * 6
        Vec3(c.x + cos(ang) * 3.0, c.y + t * 8.0, c.z + sin(ang) * 3.0)
    }, steps = 150,
       colorFn = { t -> Color.ofHsb(0.55f, 0.2f, (1 - t).toFloat()) },
       scale = 0.3f, stagger = 3)
        .fadeIn(10)
        .destroyAfter(160)
}

// 双组并行：两条链式调用天然并行推进，不需要额外编排器
fun dance(m: ParticleManager, c: Vec3) {
    val inner = Draw.circle(m, c, 2.0, 50, colorFn = ColorSource.of(Color.CYAN))
    val outer = Draw.sphere(m, c, 4.0, 250, scale = 0.25f)

    inner.fadeIn(10).spin(Vec3(0, 1, 0), Math.PI / 30)
    outer.fadeIn(30).spin(Vec3(0, 1, 0), -Math.PI / 90)
         .oscillate(1.15f, halfPeriodTicks = 15)
}

// 扩散涟漪
fun ripples(m: ParticleManager, c: Vec3, waves: Int) {
    repeat(waves) { i ->
        Draw.circle(m, c, radius = 1.0 + i * 1.5, count = 50)
            .fadeIn(5)
            .delay(i * 15)          // 每道波错开 15 tick
            .fadeOut(20)
    }
}
```

## 单位、表达式与退场

Kotlin 使用扩展属性构造单位值，Java 使用同名静态工厂。

```kotlin
val wait = 6.ticks              // 300ms
val same = 300.milliseconds     // 6t
val width = 1.5.mcPixels        // 1.5/16 格
val turn = 90.degrees
val spin = 1.2.radiansPerSecond
val life = Lifetime.ticks(20)   // 或 Lifetime.infinite()
```

`AngularSpeed` 的表达式内部统一为弧度/毫秒：`1.radiansPerSecond * 1.seconds` 的常量与生成文本都等于
1 弧度，`Angle / Time` 也走同一口径。所有生成数字字面量都展开成普通十进制，极小频率和大坐标不会
变成 `E` 指数被求值器误读。

外观、曲线与退场：

```kotlin
val appearance = particleVisual {
    style = ParticleStyle.SQUARE
    worldSize(1.5.mcPixels, 1.mcPixels)
    fullBright = true                 // 片元免光照
    light = Light.none()              // 不向世界照明；Light.level(14) 才投光
    blend = Blend.ALPHA
}

val envelope = lifeCurve {
    scale {
        start(0.0)
        to(1.0, 1.5.ticks, Ease.OUT)
        hold(8.ticks)
        to(0.0, 12.ticks, Ease.IN_OUT)
    }
}

batch.exit {
    particleSize.to(0.0, 8.ticks, Ease.LINEAR)   // 逐成员收片元，不缩组
    preserveMotion()                             // 保留径向速度/位置
    removeWhenComplete()
}
```

`fullBright` 与 `light` 分开：`Light.level` 设置向外照明，`Light.none` 只保留全亮；
`ParticleVisual` 的 `emitsLight` 随生成包同步，旧 API 的 `glowing` 行为不变。
`particleSize.to` 的删除由客户端回报“每个成员的实际尺寸过渡已到端点”后触发；重复 `exit` 会递增版本，
旧回报按版本丢弃，离线/无同时追踪全部成员的玩家时按退场时长 + 兜底余量清理。

### 类型化表达式

组公式输出位置、颜色和缩放，速度或光照由 `ParticleRecipe` 的出生和运动公式设置。
位置应明确使用 `position.world` 或 `position.local`。组公式无法保留逐粒子的初始位置。
先在组上声明向量和方向参数，再用 DSL 构建组公式。

```kotlin
val origin = group.vectorParameter("origin", center).value
val direction = group.directionParameter("direction", forward).value

group.expression(duration = 5.ticks) {
    val progress = progress(5.ticks)
    val random = member.random01(seed = 1234L, salt = "spread")
    val angle = member.index * Angles.goldenAngle
    val width = sin(progress * 180.degrees) * lerp(0.08.blocks, 0.24.blocks, random)
    val distance = progress * lerp(0.25.blocks, 0.70.blocks, random)

    position.world(origin + direction * distance +
        vec3(cos(angle) * width, 0.5.blocks, sin(angle) * width))
    scale(smoothstep(0.0.toScalar(), 1.0.toScalar(), progress) * square(1.0.toScalar() - progress))
    color(Color.WHITE)
}.retire()
```

- 参数句柄用 `.set(Vec3)` / `.set(Vec3, over = 4.ticks, easing = Ease.IN_OUT)` 更新；
  `directionParameter` 自动归一化。
- `member.index` / `count` / `random01`、`progress`、`entity("holder")`、`world(WorldProp...)`
  都是类型入口；实体属性需要先 `group.defineEntity("holder", uuid)`。
- 必须显式调用 `position.world` 或 `position.local`。`position.local` 使用当前组锚点，支持固定、实体和可移动锚点；
  `position.preserve()` 仍会报错，不会偷偷补世界原点。
- 复用的随机值由 `i + seed + salt` 决定，暂停、回绕和重复求值不跳变；固定种子可复现。
- `group.buildExpression(...)` 返回 `TypedExpression`，`debugString()` 可查看生成文本、参数名与单位。
- 该入口覆盖组标量表达式的位置/颜色/缩放，另有 `pow`、`phase/start` 与 `local`；逐粒子速度、全亮和光照输出使用 `ParticleRecipe` 的 birth/motion。
  Java 可用 `Expressions.builder(duration)` 生成位置/缩放/颜色文本，或直接调用 `group.expression(code, ticks)`。

动态外观、阶段与共享局部值：

```kotlin
group.expression(duration = 8.ticks) {
    val cooldown = start(8.ticks)
    val presence = local("presence", 1.0.toScalar() - cooldown.progress)
    position.world(vec3(0.blocks, 1.0.blocks, 0.blocks))
    scale(pow(presence, 0.75))
    color(presence, presence, Scalar.of(0.5), Scalar.of(1.0))
}
```

`start(duration)` / `phase(duration, offset)` 都读同一组表达式时间 `t`，两个阶段可在同一配方里共享相位；
`local(name, value)` 会在生成文本开头赋值一次，后续复用变量名，调试导出会列出局部表达式。

需要“施法后才开始、可提前结束、可重入”的阶段用组原生句柄：

```kotlin
val cooldown = group.phaseParameter("cooldown")
group.expression(duration = 20.ticks) {
    val glow = 1.0.toScalar() - cooldown.progress
    position.world(vec3(0.blocks, 1.0.blocks, 0.blocks))
    scale(pow(glow, 0.75))
    color(glow, cooldown.completed, Scalar.of(0.5), Scalar.of(1.0))
}
cooldown.start(3.6.ticks)   // 施法触发；重复调用即重入
// 需要提前收束时：cooldown.complete() / finish()
// 回到未开始：cooldown.reset()
```

`phaseParameter` 的 `progress/started/completed/active/remaining` 仍只读组表达式时间 `t`；起点、时长和状态
作为程序变量热更，不增加逐 tick 服务端执行或独立播放器。阶段句柄应在 `expression` 之前创建，才能编译进
同一份表达式文本。

### 坐标基与命名部件

```kotlin
val shape = Draw.polygon(manager) {
    name = "saw"
    coordinateFrame = Frames.ground(holder, followPosition = true, followYaw = false)
    sides = 12
    radius = 1.2.blocks
    samplesPerEdge = 2
    initialAngle = 15.degrees
    angularSpeed = 1.1.radiansPerSecond
    appearance = appearance

    part("teeth", PartSelector { index, edge, _ -> edge == 0 && index % 2 == 0 },
        color = Color.ORANGE)
}

shape.group.spin(Vec3(0.0, 1.0, 0.0), 0.02)   // 继续用普通组编排
shape.part("teeth")?.resize(0.5f, 4, Ease.OUT)
```

`Frames.ground` 默认只跟位置、不跟 yaw；`followYaw = true` 才连朝向一起跟随，均由 PD 的
`followEntity` 完成，不需要每 tick 重建坐标基。`Frames.basis` 对零向量/平行 upHint 显式报错。
`Draw.polygon` 沿边线性采样：每条边含起点、不含下一条边起点，总点数固定为
`sides × samplesPerEdge`，所以边中点不会因为固定半径而鼓到圆周上。
部件选择器返回的句柄保存成功成员，容量拒绝仍计入 `requested` 而不会串到别的部件。

### 批量生成配对

`spawnAll` 不再截断第 257 条及以后；每颗规格可带出生速度和加速度，PD 在生成后用现有批量运动包
按成功项配对：

```kotlin
val specs = ... // ParticleSpawnSpec().velocity(...).acceleration(...)
val results = manager.spawnAllDetailed(specs)
for (r in results) {
    if (r.handle == null) log("index ${r.index} rejected: ${r.rejection}")
}
```

`SpawnResult.index` 始终是原始输入下标；容量拒绝是 `SpawnRejection.CAPACITY`，不会让后面的速度
错配到另一颗粒子上。

### Java

`Time` / `Length` / `Angle` / `AngularSpeed` / `Velocity` / `Acceleration` / `Lifetime` 都有静态工厂；
外观用 `ParticleAppearance.builder()`，曲线用 `LifeCurves`，形状用 `Shapes` / `Draw.polygon(manager, spec)`，
退场用 `Exits`：

```java
ParticleVisual v = ParticleAppearance.builder()
    .style(ParticleStyle.SQUARE)
    .worldSize(Length.mcPixels(1.5), Length.mcPixels(1.0))
    .fullBright(true)
    .light(Light.none())
    .build();

ParticleLifeCurve c = LifeCurves.sizeEnvelope(
    Time.ticks(12), Time.ticks(2), Time.ticks(3));

PolygonSpec p = Shapes.builder();
p.setSides(6);
p.setRadius(Length.blocks(1.0));
Shape s = Draw.polygon(manager, p);
```


#### Java 的配方爆发

`ParticleRecipe` 是 Kotlin 数据类，Java 构造时传入全部参数。此例用相同的出生位置和速度生成 32 点圆环。
Kotlin 与 Java 混合的项目也可以直接调用上文的 Kotlin 工厂。

```java
import java.util.List;
import java.util.Map;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.phys.Vec3;
import work.nekow.particledrawing.animation.recipe.ParticleEntityQuery;
import work.nekow.particledrawing.animation.recipe.RecipeCollision;
import work.nekow.particledrawing.api.ParticleRecipe;
import work.nekow.particledrawing.api.ParticleSampling;
import work.nekow.particledrawing.api.ParticleSourceHandle;
import work.nekow.particledrawing.api.ParticleSources;
import work.nekow.particledrawing.api.ParticleStyle;
import work.nekow.particledrawing.api.ParticleVisual;
import work.nekow.particledrawing.api.RecipeAnchor;
import work.nekow.particledrawing.platform.VectorInteropKt;

public final class RecipeRing {
    public static ParticleSourceHandle burst(ServerLevel level, Vec3 origin) {
        ParticleVisual visual = new ParticleVisual().style(ParticleStyle.SOFT_DOT).anisoWorld(0.12f, 0.12f);
        ParticleRecipe recipe = new ParticleRecipe(
            ParticleSampling.count(32), 32, 1, 30, 4096, false,       // samples, rate, interval, life, maxAlive, follow
            Map.of(), Map.of(), Map.of(),                             // variables, state, lets
            Map.of("position", "vec3(cos(2*PI*i/n),0,sin(2*PI*i/n))", "vy", "0.04"),
            Map.of(), "true", "false", visual, null, "",               // motion, where, kill, visual, lifeCurve, orbit
            RecipeCollision.NONE, 0.35, 0.55, null, List.of(),         // collision, bounce, friction, subEmit, emissions
            0.0, 0.0, 1, new ParticleEntityQuery(), 2.0, List.of(),     // spacing, collisionHalfSize, collisionSteps, entityQuery, neighborRadius, probes
            0.0, false, 0, -1, 0                                     // simulationRange, preserveSimulation, emitFromTick, emitUntilTick, strandSamples
        );
        RecipeAnchor anchor = new RecipeAnchor(
            VectorInteropKt.toCore(origin), null, -1, work.nekow.particledrawing.math.Vec3.ZERO, false
        );
        return ParticleSources.start(level, recipe, anchor, true);
    }
}
```
