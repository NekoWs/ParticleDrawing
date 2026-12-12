# 文字、点集与形变

把同一批粒子从一个布局移动到另一个。先试一组公式槽位，再把可复用的点集作为目标。

## 先把直线弯成圆环

拖动时间轴，从第 20 刻看到第 60 刻。把 `ticks 40` 改成 `ticks 10`，比较变形速度。

```pdraw
/pdraw draw line from ~-2 ~2 ~ to ~2 ~2 ~ count 64 look gradient aqua gold size 0.1 life 120 then delay 20 then morph slots all "vec3(2*cos(TAU*i/n),2*sin(TAU*i/n),0)" ticks 40 space local
```

## 把文字变成圆环

站在文字的南侧（+Z），运行下面这条命令。`size 2` 指字高，`look … size 0.08` 指单颗粒子的大小。文字停留 20 刻后开始变形，40 刻后应形成圆环。

```chat
/pdraw particle draw text as morph_demo at ~ ~2 ~ text "HI" size 2 count 128 facing south look style soft_dot size 0.08 glow normal life 160 then delay 20 then morph slots all "vec3(2*cos(TAU*u),2*sin(TAU*u),0)" ticks 40 space local
```

`slots all` 为每个组成员建立一个槽位。`u` 沿槽位顺序取 0 到 1，`space local` 让公式以组锚点为原点。若起点和终点重合造成一处偏亮，可把公式里的 `u` 改成 `i/n`。用 `allocation index` 按采样顺序配对，用默认的 `nearest` 就近分配。

## 定义并复用点集

把下面两行复制到一个[函数](datapacks.md)中。点集保存三个相对位置，绘制时由 `at` 指定落点。你也可以用 `pointset inspect` 查看点数。

```pdraw-function
pdraw particle pointset define morph_chevron points 3 -1 0 0 0 1 0 1 0 0
pdraw particle draw pointset as pointset_demo morph_chevron at ~ ~2 ~ look color gold style soft_dot size 0.2 glow normal life 120
```

## 把点集用作形变目标

绘制时就可安排点集形变。这个例子把竖线依次映射到三个槽位。也可以将 `pointset morph_chevron` 换成 `text "HI" size 2` 转为文字。目标点数少于成员时，多出的成员留在原地；目标点数较多时，只用配对到的点。

```chat
/pdraw particle draw line as morph_demo from ~ ~2 ~ to ~ ~4 ~ count 3 look color aqua size 0.2 glow normal life 120 then delay 20 then morph target pointset morph_chevron ticks 30 allocation index space local
```

## 连续形变和清理

要切到下一个目标，在链末尾加 `then delay` 和下一段 `then morph`。至少留出当前过渡需要的刻数，启用错峰、限速或往返时再多留一些。同名重播会覆盖原组。练习结束后可在同一维度删除两组和点集。

```mcfunction
pdraw particle delete group morph_demo
pdraw particle delete group pointset_demo
pdraw particle pointset delete morph_chevron
```
