# 组合绘制

把点、曲线和带面放进同一条命令，共用原点和外观。

## 从一条带开始

下面把正弦曲线画成连续带面。`render points` 可改成不相连的点。带面至少需要两个样本，只连接同一形状内的相邻样本。静态宽度由 `look { size 0.18; }` 一类设置控制。

```pdraw
/pdraw particle compose wave at ~ ~1 ~ { draw curve vec3(sample.u*4,sin(math.tau*sample.u),0) render ribbon samples 32; life 80; }
```

## 重复与作用域

`repeat 3 as ring { ... }` 提供从零开始的 `ring.index`、总数 `ring.count` 和归一进度 `ring.u`。外层 `let` 和 `look` 可以共用，内层可以单独调整颜色等字段。减小 `max_gap` 可加密采样，在时间零点决定的布局会沿用到后续帧。每层带面共用采样参数表，点模式可按副本各自细分。

```pdraw
/pdraw particle compose rings at ~ ~1 ~ { repeat 3 as ring { let r = 0.6*(ring.index+1); draw curve polar(r,math.tau*sample.u) render points max_gap 0.12; }; life 80; }
```

## 沿导轨排布

`path circle plane xz radius 2` 声明一条圆形导轨。`along path` 等距放置子图形且不重复起点。`draw line radial` 沿径向画刻度。换 `count 16` 可改变刻度密度。用 `draw path at (0.25) render points samples 1` 可单独放点，或用 `draw path from (0.98) to (1.02) render ribbon samples 12` 跨过闭合接缝画弧。

```mcfunction
pdraw particle compose track_demo at ~ ~1 ~ { path circle plane xz radius 2; along path count 16 as mark { draw line radial from -0.15 to 0.15 render ribbon samples 2; }; life 80; }
```

## 按条件保留样本

这个网格只保留距局部原点 1 到 2 格的点。过滤用初始几何，先于偏移、旋转和导轨摆放。保留点沿用筛选前的索引。播放中按条件显隐时，可用动态 `look { alpha = ...; }`。

```pdraw
/pdraw particle compose floor_ring at ~ ~0.2 ~ { draw grid from -2 0 -2 to 2 0 2 step 0.15 where (length(sample.pos)>=1 && length(sample.pos)<=2) render points; life 80; }
```

## 检查数量与清理

给命令加 `dryrun`，先看筛选后的样本数量。组合上限按筛选前的样本计，调大网格步长或减少副本更能减轻开销。每条 `draw` 生成一个批次，以组合名和 `.2`、`.3` 等后缀命名，可在游戏中用 `emitter inspect` 查看。用 `delete emitter` 按批次名清理。见[组合绘制参考（中文）](https://github.com/NekoWs/ParticleDrawing/blob/master/doc/composed-drawing.md)。
