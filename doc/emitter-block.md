# 区块发射器

想让每颗粒子在出生时随机选一个位置，再随着时间运动，可以把发射器分成几个区块。语法是 `/pdraw particle emitter <名字> at <坐标> { ... } [dryrun]`。已有的[行式命令](particle-commands.md#发射器与模板)仍可使用。

| 计算时机 | 放在哪里 |
| --- | --- |
| 出生时算一次 | `init` 计算初值。后续还要改的数值用 `state` 保存 |
| 每游戏刻累积 | `tick` 读取上一刻的值，统一提交更新 |
| 每帧显示 | `frame` 计算位置和外观，动态 `look` 设置颜色、透明度和尺寸 |

下面是函数文件的写法。1.20、1.20.1 或聊天栏不能用反斜杠续行，请先合成一行。长命令放入[数据包函数](datapacks.md)。

```mcfunction
pdraw particle emitter orbit_core at ~ ~7 ~ { \
  emit burst count 320; \
  life 128 ticks; \
  init { \
    let height = 2*rand01(1)-1; \
    let start_angle = 2*PI*rand01(2); \
    let radius = mix(0.65,1.55,rand01(3)); \
    let planar = radius*sqrt(1-height*height); \
    let brightness = mix(0.15,0.78,rand01(4)); \
    color = rgb(1,0.64,0.78); \
  }; \
  frame { \
    let angle = start_angle + 1.03*time.s; \
    pos = vec3(planar*cos(angle), radius*height, planar*sin(angle)); \
    color.a = brightness * smoothstep(0,0.6,time.s) * (1-smoothstep(5.6,6.35,time.s)); \
  }; \
  look { texture particledrawing:builtin/keyframe_glow; size 0.784; glow additive; }; \
}
```

## 选择发射方式与计算阶段

- `emit burst count N` 一次发射 N 个；`emit stream rate N max M` 持续发射，每刻最多 N 个，同时存活最多 M 个。区块发射器默认以实例化模式启动，默认存活 80 刻。同一行的赋值用分号分隔。
- `init { let name = ...; }` 的局部值只在每颗粒子诞生时求值一次，后续的 `state`、`tick`、`frame` 和动态 `look` 都能读取。也能用 `init` 设置初始位置、颜色和大小。局部值支持数字、向量等 PD 数学表达式结果。
- 想累积状态时，用 `state { energy = 0; }` 声明每颗粒子的可写数值，再用 `tick { energy = energy + 0.05; }` 每刻更新。多个写入一起提交，右侧都读更新前的值；`state` 中的初始表达式读到的是其他状态的默认值 0。每个区块内部的 `let` 按出现顺序可见。
- `frame { ... }` 从出生起按实际渲染时刻计算位置、颜色和缩放，读取最近一次 tick 完成后的状态，但不会写状态或推进模拟。它的 `let` 只在本块可见。可写字段是 `pos` / `pos.x/y/z`、`color` / `color.r/g/b/a`、`scale`。动态 `look` 可用 `color = rgb(...)`、`alpha = ...`、`scale = ...`。

## 外观、公式和限制

- 静态 `look` 可写 `bloom auto`、`bloom native` 或 `bloom custom` 选择泛光方式。数值参数包括 `emission`、`depth_fade`、`distortion`、`dispersion` 和 `refraction_tint`，范围见[普通外观](command-v2-design.md#32-外观-look)。启用泛光、深度淡出或折射时自动使用标准渲染。
- `init`、`tick` 或 `frame` 输出非有限位置时，粒子会在该帧隐藏并继续推进寿命。位置恢复有限后重新显示。颜色、Alpha 和缩放输出中的 NaN 归零，无穷值钳制到字段边界。
- `time.ms` 和 `time.s` 是自发射器启动后的毫秒和秒，流式发射的粒子共享这个时钟；`particle.ageTicks` 是每颗粒子已活的整刻数。`sample.index` 是从零递增的出生序号，`sample.u` 是种子上的归一化位置。`rand01(channel)` 为每颗粒子和每个通道返回稳定的 [0,1) 数，通道须是非负整数常量。
- **旧公式迁移**　读取内置输入的裸名（如 `age`、`t`、`i`）已废弃，计划在正式版移除。使用 `particle.ageTicks`、`time.ms`、`sample.index` 等显式字段。局部声明的同名变量不受影响。
- `frame` 输出和 `look` 中的颜色、透明度、尺寸公式都按帧计算。需要这种时序时可保留。固定值可放入 `init`，逐刻变化也可用[行式命令的 move](particle-commands.md#一面会回弹的粒子墙)。客户端诊断中的 `frame` 表示来源需要逐帧求值。
- `dryrun` 校验语法和配方而不真正发射。逐帧阶段在客户端求值，不能切换为 GPU 或 synced 模式；服务器和客户端都要使用支持新配方协议的版本。
- `emit burst count` 一次可发射最多 1,048,576 个样本。

## 在模组中使用

把包含大括号的区块内容传给 `ParticleEmitterBlock.parse(body)`。用 `plan.toRecipe()` 取得经过验证的配方，包含静态外观和各阶段公式。服务端可以调用 `ParticleSources.startBlock(level, plan, anchor)`，沿用命令的渲染模式选择。包含 `dryrun` 的区块验证后返回空值，其他区块返回 `ParticleSourceHandle`。
