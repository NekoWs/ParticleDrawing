# 读懂绘图命令

把一条命令拆成四个问题。画什么？画在哪？长什么样？多久消失？

## 从一行开始

```pdraw
/pdraw draw circle as halo at ~ ~1 ~ radius 2 count 64 look color aqua life 200
```

| 片段 | 作用 |
| --- | --- |
| `draw circle as halo` | 画圆，给组取名 `halo` |
| `at ~ ~1 ~` | 以执行位置上方 1 格为圆心 |
| `radius 2 count 64` | 半径 2 格，圆周上放 64 颗粒子 |
| `look color aqua` | 设成青色，可继续添加[外观](appearance.md)字段 |
| `life 200` | 200 刻后消失，正常速度下约 10 秒 |

## 选对坐标

- **相对世界轴**　`~2 ~1 ~` 表示向东 2 格、向上 1 格、南北不变。省略 `at` 等价于 `at ~ ~ ~`。命令方块和函数用的是命令执行位置。
- **相对朝向**　`^ ^1 ^4` 表示沿本地上方 1 格、前方 4 格。抬头或低头也会改变落点。三个坐标都要用 `^`。
- **固定地点**　`0.0 72 0.0` 直接写世界坐标。绝对 X、Z 写整数时，原版会定位到方块中心。需要精确整数时保留小数点。

试着面向不同方向，重复执行这一条。`axis xy` 固定在世界的 XY 平面上，换角度看时可能只剩一条线。

```pdraw
/pdraw draw hexagram as halo at ^ ^1 ^4 radius 1.2 segments 16 axis xy look color gold life 120
```

## 重播和清理

同一维度内，重画 `as halo` 会替换原组。省略 `as` 则每次画出独立的一组。用 `/pdraw particle group list` 找到组名，包括自动生成的 `anon:…`。

```chat
/pdraw particle delete group halo
```

只想预查参数和数量时，在绘图命令末尾加上 `dryrun`。输入中遇到不确定的参数，先留一个空格再按 Tab。

## 什么时候写完整声明

`draw` 会补默认尺寸、全亮和 100 刻寿命。`particle draw` 要写全几何参数，默认无限寿命。试验时显式写 `life` 方便收尾。两种形式都能用 `also` 追加图元，用 `then` 给整组编排[动作](motion.md)。

```pdraw
/pdraw particle draw circle as duo at ~ ~1 ~ radius 2 count 64 look color aqua life 100 also circle at ~ ~1 ~ radius 1 count 32 look color gold life 100
```

每个 `also` 图元各自指定位置、外观和寿命。想把命令从聊天栏移到地图中，见[创建数据包](datapacks.md)。
