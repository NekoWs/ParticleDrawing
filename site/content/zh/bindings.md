# 绑定与交互

给实体挂效果，用事件、力场和碰撞让粒子响应场景。

## 绑定到实体

在游戏中先定义拖尾和命中模板，再以箭的身份执行绑定。附近已有飞行中的箭时，可在命中前运行第三行。地图脚本生成的箭可在出生后立即绑定。

```mcfunction
pdraw particle template bind_trail sample count 1 look style soft_dot color aqua size 0.10 life 9 max 160 spacing 0.20
pdraw particle template bind_impact sample count 16 spawn set velocity polar(0.14,math.tau*sample.ordinal/sample.count,0.09) move set acceleration.y -0.016 look color gold life 12 rate 16
execute as @e[type=minecraft:arrow,distance=..64,nbt={inGround:0b}] at @s run pdraw particle bind bind_demo emit bind_trail on impact burst bind_impact stop
```

模板须用有限寿命。实体离开关卡会停止持续发射并清理绑定。同一实体重复绑定同名效果会保留现有状态。

## 选择触发事件

`impact` 用投射物撞到实体或方块的位置，`death` 用生物的死亡位置。事件默认只触发一次，加 `each` 可逐次触发，加 `stop` 可同时停掉该绑定的持续发射。配方的 `with on contact <子配方名>` 可在粒子接触时生成子效果。

## 用力场驱动粒子

创建半径 6 格的风，再让运动公式读取 X 轴加速度。`falloff 2` 会使边缘衰减更快。还可用 `vortex` 旋转、`attract` 吸引或排斥、`turbulence` 扰动。

```pdraw-function
pdraw particle field wind "pd_demo:bind_wind" 6 0.02 1,0,0 falloff 2
pdraw particle emitter bind_dots at ~ ~1 ~ sample count 8 move set acceleration.x field.acceleration.x look style soft_dot size 0.12 life 40 rate 8 burst
```

## 碰撞与联机同步

给发射器加 `collide solid bounce 0.35 friction 0.55`，可在实心方块上反弹。快速粒子穿过表面时，提高 `steps` 后复测。普通和实例化模式在各客户端模拟。需要服务端统一粒子状态和事件时，用 `start synced` 或 `burst synced`，每个来源的 `rate` 与 `max` 均须不超过 256。

## 解除绑定和清理

在创建效果的维度运行以下命令。`unbind` 只操作执行实体，已出生的粒子照常到期。

```mcfunction
execute as @e[type=minecraft:arrow,distance=..64] run pdraw particle unbind bind_demo
pdraw particle delete template bind_trail
pdraw particle delete template bind_impact
pdraw particle delete emitter bind_dots
pdraw particle field remove pd_demo:bind_wind
```

见[多箭矢命令方块示例（中文）](https://github.com/NekoWs/ParticleDrawing/blob/master/doc/particle-commands.md#多箭矢拖尾与命中)。
