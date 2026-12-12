# 形状与采样

先选轮廓，再决定怎么分配粒子。要让圆环更密就加大 `count`，想让每个点更粗就加大 `look size`。

## 平面形状

`axis xz` 平铺，`xy` 或 `yz` 竖放。平面图形默认用 XZ，正弦曲线默认用 XY。

```pdraw
/pdraw draw path at ~ ~1 ~ radius 2 from 0 to 0.75 count 48 axis xy look gradient gold aqua
```

`path` 的起止值按圈计算。把 `0.75` 换成 `0.5` 就能得到半圆。下表列出快捷绘图会补上的参数。

| 指令中的形状名 | 默认几何 |
| --- | --- |
| `circle` 圆环 | `radius 1.5 count 48` |
| `disc` 圆盘 | `radius 1.5 perimeter 48 layers 6` |
| `triangle` 三角形、`hexagram` 六芒星 | `radius 1.5 segments 12` |
| `rect` 矩形 | `width 2 height 2 density 10`，加 `hollow` 只画边 |
| `sin` 正弦线 | `width 3 height 0.75 cycles 1 count 48` |
| `path` 圆弧 | `radius 1.5 from 0 to 1 count 48` |

## 点、线和立体形状

```pdraw
/pdraw draw cuboid at ~ ~2 ~ width 2 height 2 depth 2 density 8 edges look color aqua life 160 then spin 1 1 0 1
```

方框只画棱，共享的顶点只生成一次。去掉 `edges` 看实心布局。增大三维采样密度前，先加 `dryrun` 检查总数。

| 形状 | 怎么控制 |
| --- | --- |
| `dot`、`field` | 单点，或在同一位置生成 `count` 颗粒子，后者可设初速 `velocity` |
| `line`、`beam` | `from ~ ~1 ~ to ~3 ~1 ~` 指定两端。线默认 24 点，光束用 `thickness` 调宽 |
| `sphere` | `radius 1.5 count 128` |
| `helix` | `radius 1 height 2 turns 2 count 64` |
| `cuboid` | `width 2 height 2 depth 2 density 5`，也可用 `size` 统一边长 |

## 公式和素材

`curve` 和 `expr` 按进度计算相对 `at` 的位置，默认 48 点。这里的 `sample.u` 从 0 增到 1，让线从左到右跨过 4 格，同时上下起伏两次。

```pdraw
/pdraw draw curve at ~ ~2 ~ count 80 "vec3(4*sample.u-2,sin(2*TAU*sample.u),0)" look gradient aqua gold
```

- 用 `text "HI"` 采样文字。默认字高 2 格，目标 1024 点。[文字和图片](assets.md)
- 用 `pointset` 引用已保存的点集，按原顺序取点。[点集与形变](morph.md)
- 曲线上点距忽密忽疏时，试试[组合绘制](compose.md)中的 `max_gap`。
