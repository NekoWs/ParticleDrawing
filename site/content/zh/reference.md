# 命令速查

下面的入口都接在 `/pdraw` 后面。输入关键字后留一个空格，按 Tab 查看当前可用的参数和对象。

## 绘制和编排

| 命令 | 何时使用 |
| --- | --- |
| `draw <形状>` | [尝试形状](geometry.md)，默认寿命 100 刻 |
| `particle draw <形状>` | [完整声明](commands.md)，图元用 `also` 连接，动作从 `then` 开始 |
| `particle group <名> status` | 查看[组和动作](motion.md)进度 |
| `particle pointset define` | 保存点源，供[形变](morph.md)和重复绘制使用 |
| `particle compose` | 用[重复组、导轨和光带](compose.md)组织场景 |

```text
/pdraw draw <shape> [as <name>] [at <x> <y> <z>] [geometry] [look ...] [life <ticks>] [stagger <ticks>] [enter ...] [also ...] [then ...] [dryrun]
```

尖括号表示要填的值，方括号表示可选部分。`line`、`beam` 用 `from`、`to` 选端点。名称区分大小写，使用 1 到 64 个英文字母、数字、下划线、点、冒号或短横线。

## 常用参数和单位

| 参数 | 单位与含义 |
| --- | --- |
| `at`、`group_pivot` | 世界坐标，分别控制生成位置和旋转轴心 |
| `count`、`segments`、`density` | 样本数、分段或采样密度，取整数 |
| `look color`、`gradient` | 具名颜色、`#RRGGBB`、`#RRGGBBAA` 或渐变两端 |
| `look size`、`size_world` | 格，等比尺寸或宽高 |
| `life`、`delay`、`stagger` | 游戏刻，正常速度下 20 刻为 1 秒。绘图 `life -1` 持续到显式清理 |
| `rotate`、`spin` | 旋转角度用度，持续转速用度/刻。三角函数用弧度 |
| `time.s`、`time.ms` | [公式](formulas.md)中的秒与毫秒 |
| `velocity`、`acceleration` | 格/刻与格/刻² |

## 发射和清理

| 命令片段 | 用途 |
| --- | --- |
| `particle emitter <名>` | 创建[发射器](emitters.md)，在声明末尾加 `start` 或 `burst` 立即运行 |
| `particle template`、`particle use` | 保存和实例化[参数模板](recipes.md) |
| `particle start`、`particle burst` | 启动已有配置的持续发射或单轮爆发 |
| `particle stop <名>` | 停止新发射，让已有粒子自然结束 |
| `particle clear emitter <名>` | 立即清理所有实例，保留配置 |
| `particle clear group <名>` | 清空成员与排程，保留显式组名和初始轴心 |
| `particle delete` | 指定 `emitter`、`group` 或 `template` 和名称，删除该对象 |

对象按维度查找。先对一个名称执行清理。批量操作时 `*` 匹配任意长度，`?` 匹配一个字符，建议只匹配自己效果的前缀。

## 世界、镜头与帮助

| 入口 | 继续阅读 |
| --- | --- |
| `particle bind`、`particle field` | [实体事件和力场](bindings.md) |
| `runtime` | [实例、守卫与预算](runtime.md) |
| `texture`、`light` | [素材](assets.md)与[照明](lighting.md) |
| `animation`、`camera` | [时间轴文件](animation.md)与[自由镜头](camera.md) |
| `help`、`help examples` | 游戏内目录与示例 |

```chat
/pdraw help cmd draw
```

需要查完整的参数组合、错误条件和迁移规则时，见[命令参考原文](https://github.com/NekoWs/ParticleDrawing/blob/master/doc/command-v2-design.md)。
