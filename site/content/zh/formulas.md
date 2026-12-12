# 公式

用公式给样本排位置、做运动和配色。

## 第一个动态公式

下面沿 XZ 平面排出一圈点。把 2 改大可扩大半径，调大 0.3 则增加竖直起伏。

```pdraw
/pdraw particle compose formula_ring at ~ ~1 ~ { draw curve polar(2,math.tau*sample.u,0.3*sin(math.tau*sample.u+time.s)) render points samples 65; life 80; }
```

在组合块中，`sample.u` 是当前形状上的 0–1 进度。`time.s` 以秒计，`time.ms` 以毫秒计。用 `let radius = 2;` 给中间量命名，后续语句和下层块可引用它。`math.pi` 和 `math.tau` 是数学常量。

## 向量和曲线

位置用 `vec3(x,y,z)`。`polar(r,theta,y)` 绕 +Y 轴排点，从 +X 朝 +Z 测量角度。`spherical(r,theta,phi)` 中的 `phi` 是从 XZ 平面朝 +Y 的仰角，两个角均用弧度。

`length(v)` 量向量长度，`distance(a,b)` 求两点距离，`hypot(x,y[,z])` 从分量求长度。`mix(a,b,t)` 可插值标量或同维向量。给 `bezier` 三个控制点画二次曲线，给四个画三次曲线，再把 `sample.u` 放到最后一个参数。控制点的类型和维数须一致。

## 给曲线配色

色相每增加 1 转完一圈，`0`、`1/3`、`2/3` 对应红、绿、蓝。把 `sample.u` 换成 `sample.u+0.2*time.s` 即可让色相随时间滚动。`rgb(r,g,b)` 可直接选色，颜色分量用 0–1。

```pdraw
/pdraw particle compose formula_hue at ~ ~1 ~ { draw curve bezier(vec3(0,0,0),vec3(1,2,0),vec3(2,0,0),sample.u) render ribbon max_gap 0.05 { look { color = hsv(sample.u,1,1); } }; life 80; }
```

## 选对阶段和读值

发射器的 `spawn` 设置出生属性，`move` 每刻更新属性，区块发射器的 `frame` 按渲染时刻求值。流式发射时，用 `particle.ageTicks` 或 `particle.progress` 让每颗粒子从自己的出生时刻起淡出。每个阶段的输入不同，例如 `event.normal.y` 需要接触事件提供法线。见[配方与阶段](recipes.md)。

更新旧公式时，把内置读值 `t` 改为 `time.ms`，`age` 改为 `particle.ageTicks`，平铺发射器中的 `i` 改为 `sample.ordinal`。旧的 `x`、`vx` 和 `world_x` 分别改为 `pos.x`、`velocity.x` 和 `world.pos.x`。动画粒子句柄用 `p.pos`。赋值仍用 `scale = …`，读取配方粒子的当前缩放用 `particle.scale`。见[完整迁移表（中文）](https://github.com/NekoWs/ParticleDrawing/blob/master/doc/formula-migration.md)。

## 检查和清理

传入含空格的单个公式参数时加双引号。赋值块直接写公式，按分号分隔。先用 `dryrun` 查语法，再启动并观察位置和透明度。位置算出非有限值时，组合粒子会在该帧隐藏。上面两组示例会自行到期，也可用 `/pdraw particle delete emitter formula_*` 清除。
