# 单粒子、批次与发射器

从[绘图指南](guide.md#本地绘制)取得 `ParticleManager`。以下示例用 `manager` 或 `m` 表示这个管理器。

| 想控制什么 | 用法 |
| --- | --- |
| 一颗粒子的位置、大小和寿命 | [生成句柄](#单粒子) · [贴图](#贴图登记与下发) · [寿命曲线](#寿命曲线) · [跟随实体](#实体锚点) |
| 一次爆发或持续增删的成员 | [批量生成与粒子集](#批量生成与粒子集) |
| 一条跟着物体移动的尾迹 | [运行时发射器](#运行时发射器) · [发射预算](#发射预算) |
| 采样、碰撞与事件 | [配方生命周期](#配方生命周期) · [绑定到实体事件](#将配方绑定到实体事件) |

## 单粒子

用 `ParticleManager.create()` 设置属性，再调用 `spawn()`。如果当前维度的容量已满，`spawn()` 会返回 `null`。

```kotlin
val handle = manager.create()
    .position(x, y, z)
    .color(Color.ofHsb(0.6f, 0.9f, 0.9f))
    .scale(0.4f)
    .lifetime(-1)                  // -1 = 永存
    .offsetFromPivot(dx, dy, dz)   // 相对组轴心的偏移
    .spawn() ?: return             // 达到维度上限时为 null

handle.move(target, 20, EasingType.EASE_OUT)
handle.recolor(Color.WHITE, 10, EasingType.LINEAR)
handle.resize(2f, 10, EasingType.LINEAR)
handle.setVelocity(Vec3(0.0, 0.1, 0.0))
handle.moveInstant(pos)
handle.remove()
```

光源设置与缓动见[动态光照](lighting.md)。

延迟生成的句柄在出生前暂无权威位置，运行时更新从出生后生效。

### 外观

贴图、UV、各向异性、朝向和混合方式随 `spawn()` 下发。要替换这些规格，调用 `remove()` 后重新生成。
外观可通过 Builder 单独设置，也可传入 `ParticleVisual`。

速度拉丝、贴地软化和丝带共用粒子外观。可把同一个规格交给普通粒子、批量生成、发射器或 `ParticleRecipe`。

```kotlin
val cometAppearance = particleVisual {
    style(ParticleStyle.SOFT_DOT)
    worldSize(0.24.blocks, 0.1.blocks)
    velocityStretch(0.8)
    softFade(0.5.blocks)
    trail(16)
}
manager.create().position(p).visual(cometAppearance).lifetime(80).spawn()
```

`velocityStretch(0.8)` 把贴图的局部 X 轴对齐速度。若素材是竖向雨线，把这一行换成 `velocityStretch(VelocityStretch.Axis.Y, 0.8)`，再把 `worldSize` 的宽度设得比高度小。移动的粒子会保留最多 32 刻的尾迹。配置全量绘制距离 `particleLodDistance` 可减少远处实例的绘制量。

```kotlin
// 柔边圆点 + 免光照 + 加法混合
manager.create().position(p).scale(0.5f).lifetime(60)
    .style(ParticleStyle.SOFT_DOT)
    .glowing(true)
    .additive(true)
    .spawn()

// 一条丝线：长轴沿 a→b 躺好，长 3 格、粗 0.1 格
manager.create().position(mid).lifetime(40)
    .texture("mymod:bolt")
    .scaleWorld(3.0f, 0.1f)
    .alignTo(a, b)
    .additive(true)
    .spawn()

// 从图集里取一格（贴图像素坐标）并固定朝向
manager.create().position(p).texture("mymod:sheet")
    .uv(16f, 0f, 32f, 16f)
    .billboard(false)
    .spin(Math.PI / 3)             // 平面内 60°；三轴版本 spin(rx, ry, rz)
    .spawn()

// 逐粒子生成延迟：spawn 立刻返回句柄，粒子推迟 20 tick 出现
manager.create().position(p).delay(20).spawn()
```

尺寸口径：

| 入口 | 单位 | 换算 |
| --- | --- | --- |
| `scale(Float)`、`scale(w, h)` | 编辑器单位 | 渲染整宽 = 值 × 0.2 格 × 贴图尺寸系数 |
| `scaleWorld(w, h)` | 世界格 | 直接是整宽与整高，`Draw.polyline` 用的就是它 |

贴图尺寸系数 = 取景框最长边 / 16，`uv` 时的取景框就是那个子矩形。16px 贴图的系数为 1（内置形状都是
16px），32px 贴图会把尺寸放大到 2 倍，想精确控制世界尺寸就一律用 `scaleWorld`。

### 贴图登记与下发

```kotlin
ParticleManager.registerTexture("mymod:glow", pngBytes)   // 幂等，字节上限 1 MiB，名字上限 256 字符
```

登记成功后自动同步 PNG。客户端主线程完成 GPU 解码，在线玩家收到新贴图，晚加入的玩家收到已登记的贴图。
返回 `true` 表示登记已接受。客户端在贴图可用前用纯白方块和 16px 尺寸基准渲染，到达后按实际尺寸重算。

内置形状不必登记，`ParticleStyle.SOFT_DOT` / `LINE` 在两端各自生成同一份像素；需要提前确认可用时调
`ParticleManager.registerBuiltinTextures()`，它同样把生成排到客户端主线程，返回后不保证当帧已可用。两张内置贴图的可见尺寸比标称略小：

| 形状 | 可见比例 | 用途 |
| --- | --- | --- |
| `SOFT_DOT` | 直径约 0.75 × 尺寸 | 密铺成实心球体，间距不超过 0.3 × 直径就不会有方块感或空隙 |
| `LINE` | 粗细约 0.7 × 尺寸，两端各约 0.2 × 长度渐隐 | 一条丝 = 一颗粒子，相邻段接缝处略暗 |

`ParticleVisual` 是可变的链式对象，多颗粒子想共用一份外观再各改一点时用 `copy()`。

需要让墙后的粒子可见时，用 `ParticleVisual().throughBlocks(true)`，或在 `particleVisual { throughBlocks = true }` 中设置。该外观会忽略场景深度及表面淡出，碰撞规则照常计算。

通过 `ParticleTrailStyle` 设置两端颜色、宽度和独立淡出时间。下面让开放的 V 形截面随轨迹扭转，最多保留 6 格路径，并隐藏粒子头部。截面的两个坐标以拖尾半宽为单位。

```kotlin
val visual = ParticleVisual().apply {
    trailTicks = 24
    trailStyle = ParticleTrailStyle(
        lingerTicks = 12,
        tailWidth = 0.25f,
        headColor = Color.CYAN,
        geometry = ParticleTrailGeometry(
            profile = ParticleTrailProfile(
                listOf(
                    ParticleTrailProfile.Point(-1f, 0f),
                    ParticleTrailProfile.Point(0f, 1f),
                    ParticleTrailProfile.Point(1f, 0f),
                ),
                closed = false,
            ),
            twistDegrees = 180f,
            maxLength = 6f,
            hideHead = true,
        ),
    )
}
```

配方可通过 `ParticleSources.startInstanced` 批量绘制透明粒子和 `visual.model` 网格。绘制帧从相邻两刻的实例数据插值得到外观。

[查看配方绘制状态](particle-commands.md#查看配方绘制状态)可以区分本地来源和网络来源。批量改色和缩放时先检查直写数量。若模拟路数减少，再检查是否为部分成员持续覆盖了运动。

代码构建的动画也可在 `particle` 或 `function` 中设置 `renderOptions = ParticleRenderOptions(trailTicks = 24, trailStyle = visual.trailStyle)`。编辑器导出的动画支持两端宽度、颜色与停留刻数。[动画播放与构建](animation.md)

### 原版与模组粒子贴图

`particle:命名空间:粒子名称` 从客户端当前资源包的 `particles/<名称>.json` 中读取全部帧，
合成为 PD 的帧图集。有限寿命按 `floor(年龄/寿命 × (帧数-1))` 选帧，和原版的年龄选帧口径一致；无限寿命默认
每 60 tick 循环一次。时钟来自粒子的游戏年龄，暂停游戏会暂停换帧。

可选后缀：`particle:minecraft:end_rod#3` 固定使用第 4 帧（从 0 开始），
`particle:minecraft:end_rod@8` 则按 8 FPS 循环。显式帧率模式按经过时间选帧，寿命到点仍会销毁。
资源包替换与 F3+T 重载会自动更新贴图。
有贴图列表的其它模组粒子也使用同样的语法。
整张资源贴图按标准图标尺寸计算，资源包的像素密度不会改变粒子大小；显式给 `uv` 时仍按像素取子矩形。

这复用原版贴图序列与年龄选帧方式，不执行原版粒子工厂的随机漂移、颜色渐变或物理逻辑；颜色、尺寸、
发光和淡入淡出继续使用 PD 的参数与编排。`end_rod` 的明亮外观配合 `glowing` 即可；`glow` 默认不向世界投光，需要照明再显式写 `light`。
没有贴图列表、帧号越界或客户端缺资源时，会显示紫黑错误贴图并记录具体原因。

动态图集最多 256 帧、合计 16,777,216 像素，各帧需为相同尺寸。

```kotlin
val visual = ParticleVisual().particleTexture("minecraft:end_rod").anisoWorld(0.12f, 0.12f).glowing(true)
Draw.circle(manager, center, 2.0, 80, visual = visual)

// 同样适用于粒子构建器、发射器，以及可读外观 DSL
val textureName = ParticleTextures.of("minecraft:end_rod", 3)
val look = particleVisual { particleTexture("minecraft:end_rod"); fullBright = true }
```

### 寿命曲线

淡出与收缩曲线随生成包下发。曲线值是乘数，缺省为 1。时刻从粒子出生起按 game tick 计算。

```kotlin
// 拖尾颗粒：活 20 tick，最后 8 tick 淡出并缩到 0.2 倍
manager.create().position(p).scale(0.4f).lifetime(20)
    .style(ParticleStyle.SOFT_DOT)
    .fadeOut(8)                  // 也能给缓动：fadeOut(8, EasingType.EASE_IN_QUAD)
    .shrinkTo(0.2f, 8)
    .spawn()

// 逐通道给关键帧，段内用后一关键帧的缓动
manager.create().position(p).lifetime(40)
    .alphaCurve(CurveKey.at(0, 1f), CurveKey.at(24, 1f), CurveKey.at(40, 0f, EasingType.EASE_IN))
    .sizeCurve(CurveKey.at(0, 1f), CurveKey.at(40, 0.3f))
    .colorCurve(
        listOf(CurveKey.at(0, 1f), CurveKey.at(40, 0.2f)),   // 红
        listOf(CurveKey.at(0, 0.8f), CurveKey.at(40, 0.1f)), // 绿
        listOf(CurveKey.at(0, 0.6f), CurveKey.at(40, 0f)),   // 蓝
    )
    .spawn()
```

- 通道包括 `ALPHA`、`SCALE`、`RED`、`GREEN`、`BLUE`、`LIGHT`。同一通道的多条曲线相乘。
- `curve(channel, keys)` 是通用入口，`alphaCurve` / `sizeCurve` / `colorCurve` 是现成写法。
- `fadeOut` / `shrinkTo` 锚在寿命末尾，需要有限寿命，`lifetime(-1)` 与它同用会明确报错。
- 客户端按渲染帧刷新带曲线的粒子外观，只改颜色与缩放，不动位置。
- 曲线与 `track` 可以同时用：`track` 只接管位置，外观仍由曲线逐帧驱动。

### 首帧插值端点

`track` 的粒子由原版按 partialTick 在相邻两条权威位置之间插值，而 `spawn` 的粒子直接钉在当前位置，
「每 tick 采样、逐颗铺尾迹」会出现最多一整 tick 的错位。给上上一 tick 的位置，第一帧就从它扫到当前
位置，两边语义一致：

```kotlin
// 投射物每 tick 采样一次，尾迹颗粒带着上一 tick 的位置出生
manager.create().position(now).prevPosition(before)
    .scale(0.3f).lifetime(10).fadeOut(6).spawn()
```

不给 `prevPosition` 就是跳变出生。延迟生成没有上一 tick 可言，与 `prevPosition` 同用时后者不生效。

### 逐 tick 跟随与力驱动

`track` 直设位置，没有缓动。客户端每个 tick 消费一条，原版按 partialTick 在相邻两条之间插值；某个 tick
没收到新位置时端点原地保持，不会退回上一段起点。

```kotlin
handle.track(pos.x, pos.y, pos.z)
handle.position()      // 只读回服务端的权威位置，粒子不存在时返回 null
```

逐粒子每 tick 一个包在多粒子场景下太贵，用批量接口：

```kotlin
val ids = handles.map { it.id }
manager.trackAll(ids, positions)                      // 按顺序一一对应，长度不同按短的截断
manager.setVelocityAll(ids, velocities)
manager.applyForceAll(ids, accelerations, ticks = 1)   // 各自加速度，共用一个 ticks
```

需要沿一个力运动而不是逐 tick 报位置时用 `applyForce`：只在开始施力时下发一次，之后两端按同一规则逐
tick 积分。

```kotlin
handle.applyForce(Vec3(0.0, -0.05, 0.0))     // 无限施力，直到被下一次指令覆盖
handle.applyForce(accel, ticks = 20)         // 只施 20 tick，之后按惯性继续
handle.applyForce(Vec3.ZERO, ticks = 0)      // 清除力，速度保留
handle.setVelocity(Vec3.ZERO)                // 连速度一起停住
```

批量施力的 `ticks` 全组共用，默认 1（只施这一 tick）；要长效施力显式给 -1。

### 实体锚点

```kotlin
handle.attachTo(entity.id, Vec3(0.0, 0.9, 0.0))        // 世界空间偏移
handle.attachToLocal(entity.id, Vec3(0.0, 0.0, 0.6))   // 偏移随实体朝向
```

服务端只在挂载时下发一次，之后位置由客户端每 tick 本地解析。`move` / `moveInstant` / `track` /
`setVelocity` / `applyForce` 都接管位置并解除锚点；`applyForce` 与 `setVelocity` 叠加，力不覆盖已有速度。
服务端暂停（单人按 Esc）时客户端不再推进速度与力粒子，恢复后两端从同一状态继续。

| 入口 | 身份 | 偏移语义 | 粒度 |
| --- | --- | --- | --- |
| `ParticleHandle.attachTo(entity / uuid / entityId, offset)` | 实体（uuid 优先） | 世界空间，相对实体脚底 | 单粒子 |
| `ParticleHandle.attachToLocal(...)` | 同上 | 实体局部，随朝向 | 单粒子 |
| `ParticleGroup.followEntity(uuid, offset, local)` | 实体 UUID | 组轴心相对实体的偏移 | 整组 |
| `ParticleGroup.defineEntity(handle, uuid)` | 实体 UUID | 供公式 `entity.<handle>.<property>` 取值 | 表达式 |

两段偏移不要隐式相加：要「实体 + 轴心」两层，先用 `followEntity` 把轴心钉在实体上，再用粒子的
`offsetFromPivot(hx, hy, hz)` 表达相对轴心的位置。单粒子要贴实体就直接 `attachTo` / `attachToLocal`。

实体不在场（未加载、已消失、换维度）时位置保持不动，实体再出现即继续跟随；锚点不会替粒子决定寿命。

## 批量生成与粒子集

一次爆发或一段尾迹可以先写成一批 `ParticleSpawnSpec`。服务端按每位玩家的可见范围筛选，每包最多 256 条，超出的继续分包。

```kotlin
val specs = (0 until 12).map { i ->
    ParticleSpawnSpec.at(base.add(dir.scale(i * 0.15)))
        .scale(0.3f).lifetime(10)
        .color(200, 220, 255)
        .fadeOut(6)
        .visual(ParticleVisual().style(ParticleStyle.SOFT_DOT).additive(true))
}

manager.spawnAll(specs)       // 自动分包，按输入顺序返回句柄，容量不足的项为 null
val batch = ParticleBatch(manager)
batch.spawnAll(specs)         // 直接建一个粒子集
```

`ParticleSpawnSpec` 与 Builder 的字段一一对应。服务端按维度上限逐条判定，被拒绝的那些在返回值里是
`null` 或不计入成员数。

需要成员逐 tick 增删的粒子流（黑洞吸入、重力场下落、跟随实体的一圈粒子）用 `ParticleBatch`。它是程序化
路径，编排动画用 `ParticleGroup`。

```kotlin
val swarm = ParticleBatch(manager)

// 每 tick 补一个，被维度上限拒绝时立即返回，下次再补
swarm.ensureSize(60) { i ->
    manager.create().position(shellPoint(i)).color(purple).scale(0.3f)
        .lifetime(60).spawn()?.applyForce(centripetal(i))
}

// 按 PD 的权威位置与速度判断，不用自己维护 id 与状态表
swarm.removeIf { _, pos, _ -> pos.distanceTo(center) < 0.1 }
swarm.forEach { i, handle, pos, vel -> /* 每 tick 自己算位置也可以 */ }

swarm.trackAll(newPositions)                  // 一次包覆盖全组，成员顺序 = add 顺序
swarm.setVelocityAll(velocities)
swarm.applyForceAll(accelerations, ticks = 1)
swarm.trackEach { i, handle -> nextPos(i) }
swarm.clear()
```

成员在 PD 侧过期或被销毁后自动出列（`evictDead()`，其他操作里也会顺带做）。

## 运行时发射器

要让物体留下连续尾迹，服务端只需声明一次发射器。客户端在每个渲染帧插值锚点位置，再按间距或时间间隔生成粒子。这样既能在两个游戏刻之间补点，又省去了逐颗同步的开销。

```kotlin
val trail = manager.emitter(Anchor.Movable(pos, velocity))   // 也可以 Anchor.Fixed / Anchor.Entity
    .spacing(0.15)        // 按里程：每 0.15 格一颗
    .life(10)             // 每颗活 10 tick
    .scale(0.4f)
    .color(Color.WHITE)
    .style(ParticleStyle.SOFT_DOT)
    .fadeOut(8)
    .shrinkTo(0.2f, 8)
    .spawn()

// 投射物每 tick 挪一次锚点，只在变更时发包
trail.updateAnchor(Anchor.Movable(newPos, newVel))
trail.spacing(0.1)        // 密度按速度自适应
trail.interval(2)         // 或改成每 2 tick 一颗，intervalMs 可给到渲染帧粒度

trail.stop()              // 停止发射，已生成的粒子各自走完寿命
trail.isActive()
```

- 两种口径：`spacing(格)` 按锚点走过的里程发射，位置落在段内等距点上，与帧率无关；`interval(ticks)` 与
  `intervalMs(ms)` 按时间发射。
- 逐颗抖动：`jitter(格)` 让每颗垂直运动方向随机偏开（圆盘内均匀），`offsetAlong(格)` 整条前后挪。偏移由
  发射器 id 与第几颗的哈希算出，同一声明在任何客户端上第 N 颗的偏移相同。
- 锚点插值：客户端每渲染帧取锚点本帧位置，实体取 `getPosition(partialTick)`，可移动锚点按相邻两个服务端
  样本插值，与 `track` 粒子同相位。瞬移（单条样本跳超 8 格）与断流（超过 3 tick 没有样本）都按跳变处理，
  不会在两点之间扫出假轨迹；Esc 暂停时不推进。
- 外观与曲线：`color` / `scale` / `style` / `texture` / `uv` / `aniso` / `billboard` / `spin` / `alignTo` /
  `additive` / `glowing` / `lightLevel` / `lightIntensity` 与 Builder 同一套语义，曲线同理。
  `velocity(...)` 给每颗粒子一个出生速度，默认静止。
- 运行期改参数：`spawn()` 返回的句柄上重新调同名方法即可，变更走分档小包，已生成的粒子不受影响。锚点
  变更只发锚点段，密度变更只发口径段，其余整份参数替换。
- `maxAlive(n)` 限制单个发射器的存活粒子数，默认 2,147,483,647。距离发射每帧最多取 4096 个位置。
  客户端达到全局 `maxRenderParticles` 时会丢弃新粒子，日志每 10 秒汇总一次丢弃量。
- 发射器进入视距时，客户端从当前锚点开始生成。实体锚点按实体的世界坐标加偏移判断距离。离开视距后停止新发射，已有粒子继续走完寿命。重新进入时，尚存的粒子仍计入 `maxAlive` 和命名空间限额。
- 后进服或切维度的玩家只收到当前可见的发射器声明。若需要补发已经存在的粒子和尾迹，使用[服务端同步配方](#配方生命周期)。
- 拖尾长度按格给、寿命等于长度除以速度、总强度倍率这类游戏语义仍由调用方计算，发射器只提供机制。

### 发射预算

先用 [`/pdperf`](particle-commands.md#查看配方绘制状态) 查看各个来源的粒子数、批量绘制状态和回退原因。Forge 和 NeoForge 的客户端配置在 `config/particledrawing-client.toml`，Fabric 用 `config/particledrawing-client.properties`。降低粒子或灯光上限会改变画面，建议每次只调一项。

| 设置 | 默认值 | 调低时的影响 |
| --- | --- | --- |
| `maxRenderParticles` | 2,147,483,647 | 限制客户端可容纳的粒子总数。例如设为 12,000，超出时无法生成新粒子 |
| `maxDynamicLights` / `maxDynamicLightsPerCell` | 4096 / 256 | 分别限制全局和每个 16 × 16 × 16 区域的动态灯数。例如 128 / 4，部分灯可能消失 |
| `dynamicLightMaxDistance` | 64 | 缩短没有显式设置范围的光源的照明半径 |
| `enableDynamicLights` | true | 设为 `false` 会关闭动态投光 |
| `particleBatchSize` | 65,536 | 控制每刻轮转同步缓动的数量。值过小会拖慢缓动 |

**`particleBatchSize` 不控制显卡每批绘制多少颗。** [实例批次容量](known-issues.md#大批量实例绘制)由渲染后端和设备限制决定。

服务端的 `maxParticlesPerDimension`、`maxParticlesPerPlayer` 与客户端的 `maxRenderParticles`
在新配置中默认都是 2,147,483,647。已有配置继续使用已保存的值，可按需调高。

配合光影包时另有三处可单独关掉的兼容开关（`customAdditivePipeline`、`sceneMaterials`、`terrainDynamicLights`），
见[光影包](known-issues.md#光影包)。

日志出现「渲染粒子上限已满」时，先检查 `maxRenderParticles`。

要看帧间隔，在调试设置中启用 `debugLogFps`（默认关闭）。每 5 秒记录一次
`[PD-perf] fps=… avg=…ms worst=…ms | particles=… lights=…`。
单刻推进超过 50 ms 时还会记录 `[PD-perf] tick=…ms`，可据此排查逐刻求值。

### 配方生命周期

落雨时可让同一配方分别响应岸边和水面。将父配方的 `collision` 设为 `RecipeCollision.SOLID_AND_LIQUID`，接触规则用 `surface` 区分方块和液体。先写专用规则，命中后用 `stopPropagation = true` 跳过通用规则。用 `removeParent = true` 同时移除雨滴。见[涟漪配方](api-reference.md#在液面画涟漪)和[命令示例](particle-commands.md#在液面投影贴花)。

出生透明度会与寿命曲线相乘。如果曲线已经包含目标透明度，使用 `recipe.withAbsoluteAlpha(curves)` 返回的新配方，避免重复衰减。

`ParticleSources.start` 启动客户端模拟。需要让晚进服的玩家看到已经发生的碰撞和仍在播放的尾迹时，调用
`ParticleSources.startSynced(level, recipe, anchor)`。单轮播放传入 `burst = true`。服务端按同一套配方规则推进，
进入视距的客户端从当前状态开始显示。配方的 `rate` 和 `maxAlive` 均须不超过 64。
返回的句柄支持停止出生、更新变量与移除实例。详细限制见[服务端同步](particle-commands.md#服务端同步)。

大范围网格可把 `ParticleSampling.gridSequence(min, max, step)` 直接作为 `ParticleRecipe` 的 `seeds`。配方按 `rate` 取样并运行 `where`，联机只发送网格参数。`rangeSequence` 和 `countSequence` 采用同样的调度。

命令发射器的 [曲线采样](particle-commands.md#曲线采样)支持固定点数或按间距细分。动态模式保留已有点的参数，只在需要更密的区间加入新点。

在 `.mcfunction` 中，可用 `let { … }` 声明中间量，用 `both { … }` 为出生和逐刻阶段共用公式。 [用赋值块组织公式](particle-commands.md#用赋值块组织公式)

多股光带可用公式生成方向点集，再在 `sample pointset` 后用 `repeat_each` 设置每个方向的节点数。模组代码可用 `ParticleRecipe(seeds = ParticleSampling.points(points, repeatEach = 8))`，其中 `points` 是核心 `math.Vec3` 坐标列表。 [采样与发射窗口](particle-commands.md#采样与发射窗口)

用 `source.motionWhere("age > 10", mapOf("velocity.y" to "0.2"))` 替换当前选中粒子的后续运动公式，后续出生仍使用配方的 `motion`。传 `null` 恢复当前配方的运动公式。

下面的函数用 32 个样本一次发出圆周状的点。出生位置相对锚点，`velocity.y` 让粒子出生后向上漂移。
寿命单位为游戏刻。调用方可以保存返回的句柄，用 `remove()` 提前移除。

```kotlin
import net.minecraft.server.level.ServerLevel
import net.minecraft.world.phys.Vec3
import work.nekow.particledrawing.api.ParticleRecipe
import work.nekow.particledrawing.api.ParticleSampling
import work.nekow.particledrawing.api.ParticleSourceHandle
import work.nekow.particledrawing.api.ParticleSources
import work.nekow.particledrawing.api.ParticleStyle
import work.nekow.particledrawing.api.ParticleVisual
import work.nekow.particledrawing.api.RecipeAnchor
import work.nekow.particledrawing.platform.toCore

fun burstRing(level: ServerLevel, origin: Vec3): ParticleSourceHandle {
    val recipe = ParticleRecipe(
        seeds = ParticleSampling.count(32),
        rate = 32,
        lifetime = 30,
        birth = mapOf("pos" to "vec3(cos(2*PI*i/n),0,sin(2*PI*i/n))", "velocity.y" to "0.04"),
        visual = ParticleVisual().style(ParticleStyle.SOFT_DOT).anisoWorld(0.12f, 0.12f),
    )
    return ParticleSources.start(level, recipe, RecipeAnchor(origin.toCore()), burst = true)
}
```

持续配方设置 `simulationRange` 与 `preserveSimulation = true` 后，可在相机远离时暂停并保留粒子状态。
`startInstanced` 使用 CPU 模拟、GPU 插值和实例绘制。`start(..., burst = true)` 的配方可用 `strandSamples`
将相邻采样点连接为柔边光带。`burstGpu` 在 GPU 推进固定锚点的匀加速弹道。
模式要求见 [执行模式](command-v2-design.md#44-运行参数与动作)。

配方公式会尝试在启动时编译为寄存器指令。选择标量写法可减少逐粒子逐刻的解释开销。

| 写法 | 走哪条路 |
| --- | --- |
| 标量运算、比较、`&&` / `\|\|`、常用数学函数、`let` 标量中间量 | 热路径 |
| `position` / `velocity` / `acceleration` 直接写 `vec3(a,b,c)` 或 `[a,b,c]` | 热路径（自动拆成分量） |
| `let v = vec3(...)` 之后再取 `v.x`、矩阵、`.len()` 之类的方法调用 | 回退解释器 |

`where`、`kill` 和 `glow` 接受布尔表达式，比较与逻辑运算也可走标量路径。颜色等数值输出需要数值。直接写 `r = x > 0` 会退回解释器并报类型错误。

**环绕运动**　切向初速度只在出生时给一次。持续施加切向加速度会让粒子不断加速，很快离开视野。要让粒子绕中心旋转，逐刻只施加向心加速度。想让轨道收缩，再加阻尼或向内的速度分量。

### 将配方绑定到实体事件

在服务端线程调用 `EntityParticleEffects`。例如为一个生物登记死亡时的爆发，`recipe` 使用有限寿命。

```kotlin
EntityParticleEffects.bind(
    entity,
    "example_death",
    events = mapOf(EntityParticleEffects.DEATH to EntityParticleBurst(recipe)),
)
```

需要持续发射时传 `emission = recipe`，依附实体生成的位置使用实体锚点。内置 `IMPACT` 使用投射物实际碰撞点，`DEATH` 使用生物死亡位置。模组自己的事件可以用 `ResourceId("example", "signal")` 作映射键，并在事件发生时调用 `EntityParticleEffects.trigger(entity, event, position)`。命令模板可用同一个 `example:signal` 订阅它。

每个实体可拥有多个名字不同的绑定。默认每种事件只触发一次。要重复爆发则设置 `each = true`。设置 `stopEmission = true` 可在事件发生时停止同一绑定的持续发射。可用 `unbind(entity, name)` 解除绑定；实体退出关卡时也会清理。

[粒子组动画](guide-groups.md) · [API 签名和停止方法](api-reference.md#按目标选择入口) · [返回绘图指南](guide.md)
