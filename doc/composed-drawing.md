# 组合绘制

`/pdraw particle compose <名称> at <坐标> { ... } [dryrun]` 把重复排布、形状和外观分开。每条 `draw` 仍是一批粒子，不会为每个环或每根刻度创建单独的发射器。

[先画一个环](#同一个环的光带刻度和游星) · [只保留部分采样点](#条件采样) · [控制间距与外观](#刻度光带和公式) · [从模组启动](#在模组中使用)

多行 `.mcfunction` 示例使用行末反斜杠续行。1.20 和 1.20.1 请去掉续行符，把同一条命令合成一行。

## 同一个环的光带、刻度和游星

下例的光带、刻度与游星共用外层旋转。`path` 声明导轨。换刻度数只改 `count 32`。删掉 `offset` 就变回直线。改成 `draw curve vec3(...)` 可以重新定义短线形状，排布和旋转不变。

```mcfunction
pdraw particle compose orbit_marks at ~ ~7 ~ { \
  repeat 2 as ring { \
    let radius = 2.3 + 0.62 * ring.index; \
    transform rotate_x(0.3 + 0.4 * ring.index), then rotate_y(0.4 * time.s); \
    path circle plane xz radius (radius); \
    draw circle plane xz radius (radius) render ribbon samples 81 seam duplicate; \
    along path count 32 as mark { \
      let tip = mark.index % 4 == 0 ? 0.23 : 0.09; \
      draw line radial from -0.16 to (tip) \
        offset local.tangent (0.03 * sin(4 * time.s + mark.index) * sample.u) \
        render ribbon samples 5; \
      look { color = rgb(0.26, 0.88, 1); size 0.20 } \
    } \
    let head = 0.2 * time.s; \
    draw path at (head) render points samples 1 { \
      look { color = rgb(1, 0.82, 0.43); size 0.32; glow additive; emission 2 } \
    } \
    draw path from (head) to (head - 0.18) render ribbon samples 19 { \
      look { color = rgb(1, 0.82, 0.43); alpha = 1 - sample.u; size 0.20 } \
    } \
  } \
  life 128 \
}
```

## 条件采样

`draw grid` 按固定间距取样；`where (<条件>)` 只保留满足条件的候选点。下面填出内半径 2 格、外半径 4 格的平面圆环：

```text
/pdraw particle compose ring_floor at ~ ~0.1 ~ { draw grid from -4 0 -4 to 4 0 4 step 0.2 where (length(sample.pos) >= 2 && length(sample.pos) <= 4) render points }
```

- 网格各轴共享正步长，端点能踩到时包含，不足一步时不补点。上下界相同时保留该轴的一层。与发射器的 `sample grid` 一致，X 最先变化，其次 Y，最后 Z。网格自带样本数，不额外写 `samples`。
- `where` 适用于任意点渲染图元，也可以省略；网格和条件采样都不支持光带，避免把不相邻的点连起来。
- `sample.pos` 是条件里的局部候选位置，也可读 `sample.pos.x/y/z`。它取图元的初始几何，不含 `offset`、`transform`、`along path` 摆放和命令坐标。若图元本身按时间变形，按时间零点的位置筛；筛完以后剩下的点仍照常动画。
- 逻辑结果为真或数值非零时保留该点。条件可以用外层和本条 `draw` 的静态 `let`，但不能直接或间接读取时钟、世界或粒子运行状态。条件只在生成时求一次；播放中需要显隐用 `look.alpha`，按每批出生状态重新筛选用发射器的 `filter`。
- 保留点原来的 `sample.index`、`sample.ordinal`、`sample.count` 和 `sample.u`，也保持重复副本的原有索引。候选点计入组合上限，没通过的点不创建实例；`dryrun` 显示实际保留数量。允许没有任何点通过。联机传网格参数和预计算掩码，客户端不用重扫网格；对生成的批次执行 `burst` 时也复用已筛好的样本。

## 刻度、光带和公式

组合块的 `draw` 支持 [`particle draw`](command-v2-design.md#31-声明与几何) 中的常见图元以及组合块专用的网格。普通 `line` 和 `beam` 用 `from x y z to x y z` 指定局部端点。其他普通图元可用 `at x y z` 指定局部位置。`render` 的 `samples` 决定每个副本的采样数，`life` 和 `look` 写在组合块中。`curve` 和 `expr` 可直接写 `vec3(...)` 或保留外层括号。

曲线可用 `max_gap` 代替 `samples`，按估算的三维弧长细分参数区间。曲线快变的区段会增加采样点，输出仍按参数从 0 到 1 排序，首尾都保留。

```mcfunction
pdraw particle compose adaptive_wave at ~ ~ ~ { draw curve polar(1, TAU * sample.u * sample.u, time.s) render points max_gap 0.08; life 80; }
```

`render points` 和 `render ribbon` 都支持 `max_gap`。采样布局在第 0 刻根据局部曲线确定，后续动画沿用此布局。用于曲线位置的公式及其 `let` 可引用 `sample.u`、时钟，以及外层 `repeat` 和 `along path` 的副本 `index`、`count`、`u`。采样阶段禁止 `random`、`rand`、`rand01`、`sample.index`、`sample.ordinal` 和 `sample.count`。

曲线依赖副本变量时，`render points max_gap` 单独细分每个副本。例如下面的同心圆，外圈每圈可获得比内圈更多的点。`sample.index`、`sample.ordinal` 和 `sample.count` 都按当前副本计算，`i` 是整条绘制在 `where` 筛选前的扁平序号。

```mcfunction
pdraw particle compose rings at ~ ~ ~ { repeat 20 as ring { let r = 0.2 * (ring.index + 1); draw curve polar(r, TAU * sample.u, 0.3 * sin(r - 2 * time.s)) render points max_gap 0.15; }; life 80; }
```

`render ribbon max_gap` 在任一副本需要细分的区间同步细分，所有丝带共用一张参数表，每条丝带都有相同的顶点数。曲线不读取副本变量时也只计算一张表。偏移、变换和 `where` 筛选都使用既定的采样布局。`compose` 在筛选前最多可展开 1,048,576 个采样点。丝带和不依赖副本变量的自适应绘制仍沿用每条绘制 65,536 点的上限。公式极窄的弯曲可能落在有限的探测点之间。

副本采样表随粒子声明同步。联机时服务端和客户端需使用[同一协议版本](multiversion.md)。

用 `bezier` 可直接按控制点定义曲线，`hsv(sample.u, 1, 1)` 可让颜色沿曲线循环一圈。见[贝塞尔光带示例](command-v2-design.md#43-公式与求值阶段)。

例如，`draw cuboid size 2 render points samples 8` 和 `draw sphere radius 2 render points samples 8` 各输出 8 颗粒子。组合图元省略独立绘制命令中的 `count`。块内写 `glow` 时需指定模式，如 `look { glow normal }`。

组合图元 `draw text` 按内置 GNU Unifont 点阵采样。ParticleViewer 和 ParticleDrawing 使用同一份字形数据，因此本机安装的字体不会改变点坐标或顺序。字符按 Unicode 码点排布，缺字使用替代符，不执行复杂字形连写。可用 `facing north|south|east|west` 指定阅读方向，默认为 `south`。

```text
/pdraw particle compose wave at ~ ~ ~ { draw curve vec3(sample.u * 4, sin(TAU * sample.u), 0) render ribbon samples 32 }
```

以下组合让波形继承根部 `glow normal`，同时为下方直线指定 `glow additive`。

```text
/pdraw particle compose mixed_wave at ~ ~ ~ { look { glow normal; size 0.18; } draw curve vec3(sample.u * 4, sin(TAU * sample.u), 0) render ribbon samples 32 { look { alpha = 0.5; } } draw line from 0 -1 0 to 4 -1 0 render ribbon samples 2 { look { glow additive; } } burst instanced; }
```

- `repeat <数量> as <名> { ... }` 提供零起点的 `.index`、`.count` 和 `.u = index / max(1, count - 1)`。`along path count <数量> as <名> [phase (<表达式>)] { ... }` 在圆周均匀放置子形状，`.u = index / count`，不重复第一个位置。`phase` 给所有附着位置增加圈数，可用当前 `.u`、父层变量和时间，不改变 `.u` 本身。
- `path circle [plane xy|xz|yz] radius <半径>` 声明导轨，默认平面是 `xz`。第一版导轨只支持圆；任意曲线可用作 `draw curve` 的形状，暂不能用作导轨。
- `draw path at (<圈数>) render points samples 1` 在最近的 `path` 上放一个点。用 `draw path from (<起点>) to (<终点>) render ribbon samples <数量>` 画有方向的一段；不会自动取短弧，`from (0.98) to (1.02)` 穿过接缝，`to (0.80)` 则反向。该批的 `sample.u` 从起点的 0 到终点的 1，`path.u` 保留没折回 0～1 的圈数。可加 `offset local.radial/normal/tangent`，也可以在末尾的 `{ look { ... } }` 单独调整这个点或这条带的外观；未指定的字段保持继承。
- `sample.index`、`sample.u` 和 `sample.count` 每条形状单独计算。`render points samples <数量>` 不连线；`render ribbon samples <数量>` 需要至少 2 点，只连接本形状相邻点。圆默认保留首尾重合的采样点，可写 `seam duplicate` 明示。
- `offset local.x/y/z (...)` 沿当前作用域的坐标轴叠加位移。圆和 `draw path` 还可用 `local.radial/normal/tangent` 沿形状的径向、法向和前进切向偏移。置于 `along path` 内的图元连同局部偏移一起放到导轨上。先生成并偏移形状，再应用块的旋转和路径放置。同一 `transform` 内按书写顺序转动，角度用弧度。
- 一块内的 `let` 按声明次序求值；下层可读取上层值。`look` 的 `let` 只在该外观块内使用。外观按字段继承，子层可只改 `alpha`、`color` 或 `scale`；`style` 与 `texture` 二选一。`color = rgb(...)` 可用 `mix(起色, 终色, 进度)` 混色。`time.ms` 和 `time.s` 是发射器时钟的毫秒和秒。 常用裸名如 `i`、`pos` 可作为局部变量，不影响 `sample.index` 等内置字段。数学常量可写 `math.pi` 等；`PI`、`E`、`TAU` 等固定常量名不能重新声明。
- 点与光带都可以用 `look { emission 2; bloom custom }` 指定 PD 泛光。子层可设 `bloom auto` 跟随客户端，或设 `bloom native` 把泛光留给光影包。场景材质字段与[普通外观](command-v2-design.md#32-外观-look)一致，支持 `emission`（0–8）、`depth_fade`（0–16）、`distortion`（0–32）、`dispersion` 和 `refraction_tint`（均为 0–1）。泛光独立于 `glow`，色散和染色随折射生效。子层可用 0 覆盖继承的值。启用了泛光、深度淡出或折射的批次使用标准渲染。
- 光带继承外层 `look` 的 `glow` 和 `additive`，未指定时使用 `glow additive`。子层写 `glow` 可切换亮度和混合模式，`additive false` 可以只关闭加法混合。`glow normal` 是全亮的普通 Over 混合，`glow none` 使用同一种混合并接收方块光和天空光。普通条带的相邻段共用折角，遇到非有限位置或 `alpha <= 0.001` 的采样点时断开。
- `life` 默认 80 刻，`burst instanced` 可省略。每条 `draw` 独立选择发射模式。符合实例化条件的加法光带用实例化爆发，普通光带用标准爆发，即使组合写了 `burst instanced` 也是如此。普通半透明条带与其它半透明粒子按相机深度从远到近合成。一次组合最多 1,048,576 个采样点，按所有 `draw` 的采样数乘各自的重复次数后求和。发射器按 `draw` 的书写顺序命名：组合名、组合名加 `.2`、`.3` 等，可用 `emitter inspect` 查看。
- 在 `.mcfunction` 中使用上例的行尾反斜杠；`let` 和外观公式赋值保留分号，游戏合并换行后仍能区分下一句。聊天栏用单行版本并加前导 `/`。末尾加 `dryrun` 检查配方，不放置粒子。
- `let` 和组合语句没有固定条数上限。大型组合可放入 `.mcfunction`。单条公式仍受表达式长度限制，联机配方受传输大小限制。`color` 与 `alpha` 的公式结果会限制到 0–1，与 ParticleViewer 预览一致。

公式保留 `pow`、`sqrt` 和 `acos` 等数学函数的原有结果。粒子位置出现非有限值时，仅在该帧隐藏该粒子，有限位置恢复后继续显示。颜色、Alpha 和缩放输出中的 NaN 归零，正负无穷值钳制到字段边界。静态 `emission` 参数范围为 0 至 8。

## 在模组中使用

把包含大括号的区块传给 `ParticleComposition.parse(body)`，然后调用 `ParticleSources.startComposition(level, plan, anchor)`。它从关卡中读取引用的点集，在启动前校验所有批次，并按绘制顺序返回运行句柄。包含 `dryrun` 的区块只校验，返回空列表。需要单独处理某一绘制批次时，可以用 `batch.resolveSeeds(resolvePointSet)` 解析采样，再用 `batch.toRecipe(plan.lifetime, seeds)` 生成配方。空选择返回空值。

`Draw.formulaPoints`、`Draw.arcPoints` 和 `Draw.sourcePoints` 提供普通绘图命令使用的点坐标。需要给每个点单独设置颜色、出生延迟或初始运动时，构造 `Draw.Placement` 并用 `Draw.place` 一次提交。可以同时给 `Draw.place` 传入组程序。它会先校验粒子的寿命，再等延迟生成的成员就绪后运行程序。已有绘制也可以通过 `ParticleGroup.program` 排入组程序。
