# 粒子外观

从一个圆环开始，调整颜色、轮廓和入退场，再让移动粒子留下拖尾。

## 颜色、形状和大小

在图元后加 `look`。试着把 `aqua` 换成 `#66CCFF80`（末尾两位是透明度），或把整个 `gradient` 段换成 `color expr "hsv(u,1,1)"`，沿采样顺序铺一圈色相。

```pdraw
/pdraw particle draw circle at ~ ~2 ~ radius 2 count 64 axis xy look gradient aqua gold style soft_dot size 0.14 glow normal life 100
```

`style` 可选 `square`、`soft_dot` 或 `line`。`size` 用方块表示等宽等高，`size_world 0.3 0.08` 可把点拉宽。`count` 决定点密度，`size` 决定每个点有多大。两项可以分别调。

## 亮度、混合与透明度

`glow normal` 让粒子全亮，按普通透明度混合。把它换成 `glow additive`，重叠处会叠亮，适合光点和火花。想使用环境光照时试 `glow none`。需要照亮附近环境时另设 `light`，参见[动态光照](lighting.md)。

## 按寿命调整外观

下面的线由左到右逐点出现。每个点出生后在 6 刻内淡入，在第 16 到 40 刻淡出。曲线的刻数从每颗粒子出生时起算，值乘在当前外观上；缓动写在目标关键帧上。

```pdraw
/pdraw particle draw line from ~ ~2 ~ to ~4 ~2 ~ count 16 look style soft_dot size 0.18 alpha_curve 0:0,6:1,16:1,40:0:ease_in_quad life 40 stagger 2
```

把 `alpha_curve` 换成 `size_curve` 可以按同样节奏改变大小。临时预览保留有限 `life`；命名组需要立即收起时用 `/pdraw particle delete group <组名>`。

## 给运动加拖尾

`trail 12` 保留 12 刻的轨迹。`trail_width` 和 `trail_color` 均按尾端到头部填写。调高 `trail_linger` 可让拖尾在粒子消失后继续淡出。需要明显的尾迹时，先确认粒子确实在移动。

```pdraw
/pdraw particle emitter look_trail at ~ ~1 ~ sample count 1 move vec3(0,0.25,0) look style soft_dot size 0.24 glow normal trail 12 trail_width 0.2 1 trail_color #22AAFF00 aqua trail_linger 8 life 24 burst
```

重播时重新执行命令。练习结束用 `/pdraw particle delete emitter look_trail` 删除发射器。
