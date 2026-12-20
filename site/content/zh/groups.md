# 粒子、组与发射器

按成员是否会变化、是否持续出生来选择粒子 API。以下示例使用服务端入口。客户端模组可通过 [`ClientParticles.of(level)`](api.md) 取得本地管理器，复用同一套粒子与组接口。

## 生成单颗粒子

`ParticleManager.of(level)` 需要 `ServerLevel`。从游戏事件在服务端主线程创建和更新，用 Minecraft 原生 `Vec3` 表示格单位世界坐标。达到服务端容量时 `spawn()` 返回空值。

```kotlin
val dot = ParticleManager.of(level).create()
    .position(pos).lifetime(40).spawn()

dot?.move(target, 10, EasingType.LINEAR)
```

`move` 的目标是绝对坐标。寿命、延迟与移动时长用游戏刻，速度用格/刻，加速度用格/刻²。用 `remove()` 提前移除。换维度后从新的 `ServerLevel` 获取管理器。

## 批量生成与清理

`manager.spawnAllDetailed(specs: List<ParticleSpawnSpec>)` 为每个输入下标返回一项结果，适合找出容量拒绝。成员随时间增删时用 `ParticleBatch(manager)`，用 `batch.spawnAllDetailed(specs)` 生成并收录粒子，或用 `add(handle)` 加入已有粒子。用 `remove(handle)` 将已出生粒子移出集合，用 `clear()` 销毁批次成员并取消尚未出生的排程。

## 编排固定成员

`manager.createGroup(pivot)` 创建空组，`Draw.circle(..., group = group)` 等绘图调用向组内添加成员。首次下发组程序前收齐成员。用 `group.move(delta, ticks, Ease.LINEAR)` 按偏移移动整组，用 `delay(ticks)` 推进动作时间轴。组退场用 `fadeOut`、`destroyAfter(ticks)` 或 `remove()`。用 `followEntity(uuid, offset, local = true)` 让轴心偏移随实体转向。需要把成员排成新图案时查看[形变](morph.md)。

## 沿移动物体发射

保留同一 `EmitterHandle`，在物体移动后更新锚点。间距单位是格。要让粒子按时间发射，可以改用 `interval(ticks)` 或 `intervalMs(ms)`。停止发射后，已出生的粒子继续走完寿命。

```kotlin
val trail = manager.emitter(Anchor.Fixed(pos)).spacing(0.25).life(12).spawn()
trail.updateAnchor(Anchor.Fixed(nextPos))
// Cleanup when the source disappears
trail.stop()
```

[发射器命令](emitters.md)也可用于数据包。完整签名见[仓库 API 参考（中文）](https://github.com/NekoWs/ParticleDrawing/blob/master/doc/api-reference.md)。
