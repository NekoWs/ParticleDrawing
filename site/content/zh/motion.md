# 组动作与时序

让一条线先出现，再围绕轴心旋转，最后淡出。给组命名后，就能在游戏中检查或追加动作。

## 用 then 排动作

每条动作从当前时间游标开始。只有 `then delay` 推进游标。下面在第 0 刻开始淡入，在第 10 刻开始旋转，在第 50 刻开始淡出并移除粒子。想让淡入和旋转重叠，就缩短第一个 `delay`。

```pdraw
/pdraw particle draw line as motion_demo from ~ ~2 ~ to ~3 ~2 ~ count 24 look color aqua style soft_dot size 0.13 then fade_in 10 then delay 10 then rotate 0 0 1 180 40 then delay 40 then fade_out 20
```

如果图元带 `stagger`，组的第 0 刻从最后一颗成员出生算起。每颗粒子的 `enter` 和 `life` 从它自己的出生刻算起。提前过期的粒子无法参与后续动作。

## 选转轴和轴心

`rotate 0 0 1 180 40` 围绕 Z 方向一次转 180 度，耗时 40 刻。持续转动用 `spin 0 0 1 2`，末尾的 `2` 是度/刻。用 `stop_continuous` 停止持续动作。默认轴心是首个图元的 `at` 或 `from`；要绕别处转，在组名后写 `group_pivot <坐标>`，或在动作链里用 `then pivot <坐标>`。

## 检查和追加动作

在淡出开始前试运行以下命令。`status` 用来检查组状态。追加命令的时间从当前播放时刻起算，两条追加动作之间也可插入 `then delay`。

```chat
/pdraw particle group motion_demo status
```

```chat
/pdraw particle group motion_demo program then recolor gold 10
```

## 收尾与重播

`fade_out` 淡出后移除粒子。用 `destroy_after` 可在指定等待后直接移除，用末尾的 `retire` 可在编排完成后回收。重新执行同名绘制会重建整段编排。要立即清空并保留命名组和初始轴心，使用 `clear group`。练习结束时直接删除组。

```chat
/pdraw particle delete group motion_demo
```
