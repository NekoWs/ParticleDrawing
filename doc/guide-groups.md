# 粒子组动画

[绘图指南](guide.md#绘制形状)里的 `Draw` 方法会返回粒子组。保留这个组，就能让同一批粒子升起、旋转、变成另一个图案，最后一起消失。要逐刻增删成员，用 [`ParticleBatch`](guide-particles.md#批量生成与粒子集)。

[旋转轴心](#轴心) · [停止与回收](#生命周期与完成信号) · [形变](#字幕与形状切换) · [公式输入](#实体和世界属性参考) · [组合示例](#组合示例)

## 编排式动画

组内的动作共用一个时间游标。连续调用 `fadeIn(10)` 和 `spin(...)`，两者都会从第 0 刻开始。`delay(100)` 把游标推到第 100 刻，此后相邻的 `stopContinuous()` 和 `fadeOut(20)` 都从这一刻开始。多次 `delay` 的时长会累加。

### 轴心

先用 `setPivot(...)` 设固定轴心，或用 `followEntity(...)` 跟随实体。之后的 `rotate`、`spin`、`scale` 和 `oscillate` 都沿用这个轴心，直到下一次绑定。

```kotlin
group.setPivot(center)                                        // 轴心 = 固定坐标
group.followEntity(owner.uuid, offset = Vec3(0.0, 1.2, 0.0))  // 轴心 = 实体，客户端本地解析
group.spin(Vec3(0, 1, 0), Math.PI / 40)                       // 绕当前轴心转
```

轴心绑定到实体后是活的：组随实体移动，`local = true` 时连朝向一起，组内粒子保持相对轴心的偏移。
`.spin(...)` 写在 `followEntity` 之前时，那一段只绕绑定前的固定点转。

### 可移动轴心

黑洞中心、重力场中心、跟随投射物的法阵这类位置每 tick 变化、又不是实体的轴心，用 `anchor(...)` 绑定
一次，之后逐 tick 更新：

```kotlin
group.anchor(Anchor.Movable(center, velocity))   // 绑定一次，位置与朝向模式
group.updateAnchor(before, now)                  // 相邻两个服务端样本，客户端按 partialTick 插值
```

- 与 `setPivot` 的区别：固定轴心每 tick 挪一次要发一条绑定指令，帧间还会硬跳；`updateAnchor` 只发位置，
  相位与 `track` 粒子一致。
- 朝向：`Anchor.Movable` 的 `Orient.VELOCITY` 让整组随运动方向转向，`Orient.WORLD` 只跟位置。
- 边界：单条样本跳超 8 格（瞬移）或断流超过 3 tick，都按跳变处理，不会在两点之间扫出假轨迹；
  关卡暂停时位置保持，恢复后按新样本继续。
- 实体锚点用 `followEntity`，客户端本地解析，连位置包都不用发。

### 一次性变换

```kotlin
group.move(Vec3(0.0, 2.0, 0.0), durationTicks = 30, easing = Ease.OUT)
group.rotate(Vec3(0, 1, 0), radians = Math.PI, durationTicks = 40)   // 绕当前轴心
group.recolor(Color.BLUE, durationTicks = 20)
group.scale(ratio = 2f, durationTicks = 15)        // 在当前倍率之上乘 2，半径与视觉大小同步
group.scaleBy(0.5f, durationTicks = 10)            // scale 的显式名字
group.scaleTo(1.0f, durationTicks = 8)             // 缓动到绝对 1 倍
group.moveAlongOffset(scale = 0.6f, durationTicks = 20)   // 逐成员沿各自相对轴心的方向外移
```

`moveAlongOffset` 是逐成员各自方向的平移（位移 = `scale × |偏移|`，方向取当前偏移，跟着自转一起转），
用于「球面碎片各自沿法线炸开」这类整组一个包就能表达的效果。

缩放的起点是执行那一刻的合成倍率，不是恒定的 1：

- `scaleBy(r)`：终点 = 起点 × r，`scaleBy(0.01f).scaleBy(100f)` 会回到 1 倍。
- `scaleTo(t)`：终点 = t，从任意倍率退场都不会先跳回 1。
- 运行中追加一条缩放，以那一帧的倍率为起点，已有倍率、脉冲与旋转都不被重置。
- `scaleTo(0f, ...)` 表示完全收起，客户端不绘制。固定结构想从零尺寸长开，先 `scaleTo(0f, 0)` 铺成员，
  再 `scaleTo(1f, 6)`。
- `durationTicks = 0` 表示瞬时跳变；`move` / `movePath` 只改渲染位置，不动轴心绑定。
- `stopContinuous` 同样受 `delay` 游标控制，`.spin(...).delay(100).stopContinuous()` 就是转 100 tick 后停。

### 旋转可叠加

多条 `rotate` / `spin` 的角度是累加的，后一条不覆盖前一条的相位：

```kotlin
group.spin(axis, radiansPerTick = 0.02)                          // 一直转
group.rotate(axis, radians = Math.PI / 2, durationTicks = 0)     // 补 90°，不打断自转
```

### 增量追加

程序下发之后录制的指令，其时刻按录制那一刻换算：同一 tick 内连续录制算一次会话，会话里的 `delay`
依次累加；跨 tick 追加则重新起算。长寿组因此可以在运行期继续追加动画：

```kotlin
val g = manager.createGroup(pos)      // 建组、铺成员、录一段出场动画
g.delay(1).fadeOut(durationTicks = 5) // 100 tick 后：1 tick 后开始、5 tick 淡完
```

`fadeOut(removeAfter = true)` 的销毁时刻与客户端用同一套换算，都从当下起算。程序首次下发后，组的成员清单固定。需要持续增删成员时使用 `ParticleBatch`，需要完整改组时重新创建形状。

程序累计运行超过 2³² 毫秒（约 49.71 天）后，追加、延迟执行和迟到补发仍按原时间线计算。
协议保留原有包和字段。起点的高 32 位变化时，服务端用一条带专用标记的零速自转传递高位。
旧客户端可以解码，但要准确播放超出原范围的动作，服务端和客户端都需要更新。
命令只对本次编排的延迟和时长检查范围，先前已运行的时间不占本次额度。

长时间运行的组会自动合并已完成的位移、缩放和旋转，并清理已被覆盖的动作。
在线玩家仍按原顺序接收增量，重新进入视距时会收到精简后的重放指令。被覆盖的长动作仍计入完成时间。
尚未执行的预约和无法合并的持续动作仍会占用资源。例如，按不同轴交替追加自转会保留旋转顺序。
要替换持续运动，可以先用 `stopContinuous()` 停下此前的自转和脉冲，再添加新的动作。
若只需逐刻调整公式参数，建议用固定的变量名调用 `setVariableLive` 或 `setVariableInterpolated`。
同一组初始声明和运行期新增的变量名合计最多 8192 个，重复更新同名变量不增加计数。

### 生命周期与完成信号

```kotlin
group.fadeIn(durationTicks = 15)                 // 透明度 0 → 当前值
group.fadeOut(durationTicks = 20)                // 透明度 → 0 并销毁整组
group.destroyAfter(ticks = 200)                  // 按服务端时钟定时销毁
group.scaleTo(0f, durationTicks = 8).retire()    // 退场到零后由客户端完成信号销毁
group.onAnimationComplete { /* 账本走完时回调 */ }
```

`destroyAfter` 按服务端时钟估时，客户端因网络延迟或时钟锚点晚一点收尾时会切掉还在收尾的画面。
`retire(graceTicks = 2)` 改为等客户端的完成信号（`ProgramCompletePayload`），销毁时刻与视觉真正到零
对齐；客户端不在场或一直不上报时按账本末端 +1 秒兜底销毁。

完成账本是有限时长指令的终点、变量缓动的终点与表达式自身有限时长的并集：

- `setVariableInterpolated` 是一笔「N tick 后到点」的账，最后一次有效缓动跑完即算完成；
- 重定向替换同名旧终点，所以「每 tick 重设新目标」期间不会提前触发上一次的回调；
- 表达式接管位置等几何变换，锚点和透明度指令仍执行。可用表达式的时长或变量缓动登记终点。
- 没有终点的东西不参与：`spin`、无限 `oscillate`、`setVariableLive`；
- 账本为空时 `onAnimationComplete` 与 `retire` 都不触发。

缓动到点与上报之间留一刻给渲染插值。服务端只接受当前维度内已收到组程序的玩家在账本到点后的回报。
追加指令或重定向缓动会替换旧的兜底任务，旧终点的回报不能提前结束延长后的动画。

位置、尺寸、颜色和透明度按渲染帧插值。首帧接管和显式瞬移直接应用新的位置与外观。

### 保持运动并收束外观

绕实体运动的光点要一起缩小、熄灭时，使用双通道退场。旧调用 `group.shrinkAndRemove(6.ticks, Ease.IN_OUT)` 与下面的写法等价。

```kotlin
group.exit {
    fade(ExitChannels.SIZE_AND_LIGHT, 6.ticks, Ease.IN_OUT)
    removeWhenComplete()
}
```

只缩小粒子用 `SIZE`，只调暗照明用 `LIGHT`。未选的通道继续播放原动画，整组在所选通道完成后移除。Java 也能指定通道：

```java
ExitSpec exit = Exits.group(group).fade(ExitChannels.LIGHT, Time.ticks(6), Ease.LINEAR);
Exits.apply(exit.removeWhenComplete().onComplete(callback));
```

每个客户端从成员当前显示的宽高和实际对外光强开始退场。实体跟随和环绕继续运行，即使表达式每刻写入
`scale`，退场仍有自己的进度。一次粒子更新只推进一步，世界时间校正不会跳过中间值，恢复更新后从暂停处继续。
客户端回报可见成员归零后，服务端移除整组。没有观察者时服务端会兜底回收。
退场期间再次调用 `group.exit { fade(...).removeWhenComplete() }` 可从当前值调整时长。`group.remove()` 立即清理。重定向或主动移除会撤销原来的完成回调。

`fade` 只用于整组，必须明确调用 `removeWhenComplete()`。要保留成员，或对 `ParticleBatch` 操作，用 `particleSize.to` 调整基础尺寸。它按普通尺寸缓动的终点回报，不能与同组正在进行的 `fade` 混用。

### 持续运动

```kotlin
// 无限匀速旋转（绕当前轴心），用 stopContinuous() 停止
group.spin(axis = Vec3(0, 1, 0), radiansPerTick = Math.PI / 40)

// 折线路径：从当前位置出发依次经过各点，easing 作用于全程进度
group.movePath(
    points = listOf(Vec3(0.0, 3.0, 0.0), Vec3(8.0, 3.0, 0.0), Vec3(8.0, 0.0, -8.0)),
    durationTicks = 120,
    easing = EasingType.EASE_IN_OUT,
)

// 呼吸脉冲：1 倍与目标倍率之间往复，cycles = -1 为无限
group.oscillate(peakRatio = 1.8f, halfPeriodTicks = 20, cycles = 3)
```

### 分开调整大小和间距

`oscillate` 默认用三角波同时缩放片元和到轴心的距离，与旧 `pulse` 相同。每半周期从 1 变到峰值或从峰值回到 1。下面先让粒子本身缓慢变大变小，再让它们以不同频率向轴心靠拢。

```kotlin
group.oscillate(1.8f, 20, 3, OscillationChannel.SIZE, OscillationWave.SINE)
     .oscillate(0.7f, 12, channel = OscillationChannel.DISTANCE)
```

每个通道由最后一条已开始的指令控制。有限循环结束后倍率回到 1，`stopContinuous()` 冻结当前倍率。波形可选 `TRIANGLE`、`SINE`、`SMOOTH`。命令中的 `pulse 1.8 20 cycles 3` 仍同时控制两个通道。

### 实体通道与公式

编排动画以客户端自驱程序执行：链式调用录制为指令流一次性下发，客户端按服务端时钟锚点本地求值并直写
渲染。程序仅投递给追踪组成员的玩家，成员序号 `i/n` 以完整组为准。
迟到或重新进入视距的玩家沿原始程序时间轴继续播放。

```kotlin
// 把实体以名字写进程序注册表，公式里即可被动取值
group.defineEntity(handle = "e", uuid = entity.uuid)
     .followEntity(entity.uuid, offset = Vec3(0.0, 1.0, 0.0))

// 表达式指令：每粒子每 tick 求值一段公式（纯标量走字节码快路径）
group.expression("""
    th = i / n * 2 * PI;
    pos = entity.e.pos + vec3(
        cos(th) * 2,
        1 + world.rain * sin(t * 0.1),
        sin(th) * 2
    )
""")
```

组公式和动画脚本共用表达式语法。组公式可以写整个 `pos`、`color`，也可只写 `pos.x`、`color.r` 或 `scale`。
`i/n/t` 分别是成员序号、成员总数和该组的运行毫秒。对已绑定实体和当前世界的属性访问只读，客户端只采样公式实际引用的属性。

### 字幕与形状切换

`Draw.textPoints(text, center, count, height)` 按笔画生成恰好 `count` 个世界坐标，直接用作形变目标。
`height` 以格为单位，宽度随字形比例变化，支持换行。默认使用运行该代码的机器上的无衬线粗体。
缺少中文等字形时会明确报出字符码，可在最后一个参数传入字体，服务端也可以从模组资源用
`Font.createFont(Font.TRUETYPE_FONT, stream)` 读取 TTF 或 OpenType 字体。客户端接收坐标即可绘制。

```kotlin
val points = Draw.textPoints("变换形状", center, count = 602, height = 2.4)
group.morph(points)
```

Java 可调用 `Draw.textPoints("变换形状", center, 602, 2.4)`，也可传入第五个 `Font` 参数。

`ParticleGroup.morph(points, options)` 默认接收 `List<Vec3>` 世界坐标，可直接使用文字、图片或模型的采样点。
单次可传 1–65,536 个目标，粒子与目标等量时，每个目标恰好分到一颗。多余的粒子停在当前点。
默认的 `NEAREST` 分配在小规模上是精确最近邻，上千/上万目标时自动改用空间网格找近邻，
准备一次通常只要几十毫秒；到位后粒子不再逐 tick 空转，万级规模的持续开销仍在亚毫秒级。
`MorphOptions(space = MorphSpace.LOCAL)` 把槽位改成相对组锚点的偏移：同一份文字或形状可以原地落成，
组移动时目标跟着平移，不必把锚点坐标写进坐标里。
给每个落点配置外观时，使用 `morphSlots(List<ParticleMorphSlot>, MorphOptions)`，Java 和 Kotlin 均可调用。
`yaw` 和 `pitch` 以度为单位，分别绕 Y 轴和 X 轴走最短角差。面向摄像机的粒子相对相机旋转，固定朝向的粒子以世界 +Z 为基准。
`size` 使用 `ParticleSpawnSpec.scale` 的单位，等比缩放粒子。省略的属性沿用当前值。

公式重载通过 `MorphOptions(writeAttributes = true)` 配合 `yaw`、`pitch`、`size` 公式使用；省略槽位数用
`group.morph(position, options)`（或命令里的 `slots all`），槽位按当前成员数生成，整组一起过渡。
需要更复杂的点来源时，把采样结果包成 `PointSource`（`Text` / `Image` / `Mesh` / `GroupRef` / `NamedSet`）
或用 `PointSet` 先做变换、拼接、筛选，再交给 `group.morph(source)` / `group.morph(pointSet)`；
命名点集可用 `PointSets.define` 登记后重复消费。命令层写法见[命令参考](command-v2-design.md#34-形变)。
同一个组可链式调用 `group.morph(first, options).delay(20).morph(second, options)`。第二段从切换时的实际位置开始，`delay` 决定切换时刻。
需要每刻更新目标时，可同时启用 `dynamicSlots`。
组表达式会接管位置，使用形变的成员应放在专用粒子组里。
组表达式可以用 `mix(a, b, t)` 混合两个颜色，粒子寿命曲线再对输出颜色和尺寸应用乘数。

### 脚本层形变

脚本可通过 `morph(slots, options)` 让本层存活粒子移动到槽位。先生成粒子，再在 `setup` 或换目标时调用一次：

```js
func setup() {
  this.spawn({ pos: [-2, 0, 0] })
  this.spawn({ pos: [2, 0, 0] })
  morph([vec3(0, 2, -1), vec3(0, 2, 1)], { ticks: 20, easing: "in_out_quad" })
}
```

20 刻为 1 秒。形变按动画时钟推进，渲染帧在整刻之间取样。后续调用从当时的位置重新分配；途中可以通过
`allocation`、`stagger`、`max_speed` 与 `wobble` 组合分配、错峰、限速与扰动。

### 实体和世界属性参考

例子中的 `e` 由 `group.defineEntity("e", uuid)` 注册。命令使用 `then entity e <单实体>`。实体缺失时，
`entity.e.exists` 及其余实体属性均为 0，各向量分量也为 0。

| 属性 | 含义 |
| --- | --- |
| `entity.e.pos`、`entity.e.pos.x/y/z` | 世界位置，支持整向量或单分量 |
| `entity.e.direction`、`entity.e.velocity` | 单位视线方向及速度，均可取 `.x/y/z`；速度为格/刻，首刻为 0 |
| `entity.e.yaw`、`entity.e.pitch` | 朝向角，单位为度 |
| `entity.e.hp`、`entity.e.maxHp` | 生命值，仅生物提供 |
| `entity.e.ground`、`sneaking`、`onFire`、`swimming`、`sprinting` | 实体状态，0 或 1；后四项也带 `entity.e.` 前缀 |
| `world.dayTime`、`world.gameTime` | 主世界当日刻与总刻 |
| `world.rain`、`world.thunder` | 降雨及雷暴强度，0 到 1 |
| `world.moonPhase` | 月相序号，0 到 7 |

从旧公式迁移可参照 [属性名称迁移表](formula-migration.md)。

`expression` 一旦出现即进入表达式模式，接管位置、颜色与缩放的最终解释权，`fadeIn` / `fadeOut` 因子仍
叠加在其 alpha 上。协议里只有数据，不向客户端发送代码字节。表达式模式下糖指令一条都不执行。

### 变量热更

```kotlin
group.setVariableLive("speed", "2")                          // 直接给常量
group.setVariableLive("rad", "speed * 2")                    // 标量公式，可引用其它程序变量
group.setVariableInterpolated("bx", "targetX", ticks = 10, easing = Ease.IN_OUT)
```

`setVariableLive` 的公式走程序变量作用域，不注入 `t/i/n`，不能引用时间与序号；它会取消同名变量正在进行
的缓动。`setVariableInterpolated` 与它共用求值环境，收到那一刻算出目标值，但不瞬移，客户端从当前值缓动
过去，`easing` 可选，`ticks = 0` 等于立即赋值。变量常被当作空间端点使用（光束末端、场中心），立即赋值
会让整段几何跳一下，需要连续就用它。这条缓动同时进完成账本。

玩家第一次看见组成员、重新连接或回到原维度时，会收到完整程序、最近一次移动轴心样本和每个变量最后一次热更。
尚未结束的缓动按剩余时长继续。数值起点和目标都已知时，服务端会计算当前值作为补发起点。
非线性缓动会从补发起点重新应用缓动曲线。依赖实体或其他变量的公式按最后写入顺序在接收时重新求值，
不会复现玩家离开期间每一次赋值的历史。

### 组合示例

```kotlin
Draw.circle(manager, center, radius = 3.0, count = 200)
    .fadeIn(10)                                    // t=0    渐显
    .scale(2f, durationTicks = 15)                 // t=0    放大到 2 倍
    .spin(Vec3(0, 1, 0), Math.PI / 40)             // t=0    开始无限旋转
    .delay(100)                                    // 游标推到 100
    .stopContinuous()                              // t=100  停转
    .fadeOut(20)                                   // t=100  渐隐并销毁
```

```kotlin
// 魔法阵：圆与六芒星共用一个组
val circle = manager.createGroup(center)
Draw.circle(m, center, 3.0, count = 90, colorFn = ColorSource.of(Color.BLUE), group = circle)
Draw.hexagram(m, center, 3.0,
    colorFn1 = ColorSource.of(Color.WHITE),
    colorFn2 = ColorSource.of(Color.LIGHT_GRAY), group = circle)

circle.fadeIn(20)
    .spin(Vec3(0, 1, 0), Math.PI / 60)
    .delay(60)
    .move(Vec3(0.0, 4.0, 0.0), 40, Ease.IN_OUT)
    .oscillate(1.3f, halfPeriodTicks = 12, cycles = 2)
    .delay(30)
    .stopContinuous()
    .fadeOut(25)
```

已经创建的粒子也可以 `group.add(handle)`：PD 会把 `ParticleData.groupId` 从无组/旧组改到新组，延迟
生成还没落地的成员则预挂组，出生时直接带组；程序已下发时按当前完整成员和历史指令重发全量，不要求
改用 `Builder.group`。既有粒子从旧组改挂时，新程序接管后旧程序不再写这颗粒子。

发射器的几何和外观可以提取为带参数的模板。用 `param` 声明缺省值，在 `use` 中用 `arg` 覆盖，再用 `both` 让同一公式控制出生和后续每刻。 [发射器模板](particle-commands.md#带参数的模板)

### 命令里的程序模板

在模组中，直接复用 `ParticleGroup` 方法和 `PointSource`。命令方块和函数可以用 `pdraw particle program define … then …` 保存动作，用 `then call <模板> <参数> <值>` 调用。服务端展开模板、有界的 `then if/else` 和 `then repeat`，再向客户端下发动作。

[模板示例](particle-commands.md#程序模板与组内控制流) · [展开规则和上限](command-v2-design.md#35-有界控制流与程序模板) · [返回绘图指南](guide.md)
