# 粒子命令参考

各 Minecraft 目标共用本页的粒子命令语法。在游戏里首次绘制可从[在聊天栏画圆](particle-commands.md#在聊天栏画圆)开始，制作函数请看[编写数据包](datapacks.md)。

## 1. 范围与命令入口

命令方块和数据包可以用一条命令定义并播放一个效果。发射器声明的各段可按需排列，并提供关键字补全。公式沿用现有脚本前端和配方求值器。完整声明默认覆盖同维度的同名定义，原地修改和追加编排有显式入口。

| 入口 | 用途 |
| --- | --- |
| `draw` | 快速绘图，支持形状的默认几何和有限寿命 |
| `particle draw` | 使用显式几何绘制一组图元，默认无限寿命，可附带编排 |
| `particle compose` | 用重复组、导轨和嵌套外观组织多条绘制语句。`max_gap` 曲线可读取副本变量，点绘制按副本细分，光带共享采样参数。光带支持 `glow additive`、`glow normal` 和 `glow none`，各条 `draw` 独立选择标准或实例化爆发，见[组合绘制](composed-drawing.md) |
| `particle emitter` | 定义发射器，可立即持续发射或爆发。需要分别编写出生、状态和画面时，使用[区块发射器](emitter-block.md) |
| `particle template` / `particle use` | 保存发射器模板、覆盖字段后实例化 |
| `particle start` / `particle burst` / `particle stop` | 控制已有发射器 |
| `particle clear` / `particle delete` | 分别清理实例与删除命名对象 |
| `particle emitter edit` | 原地更新配方及世界输入 |
| `particle group` | 管理已有组，以及追加图元、编排和形变 |
| `particle pointset` | 把采样结果存成命名点集，供形变等消费者复用 |
| `particle field` | 在维度内管理配方可查询的力场，支持可选的衰减指数和噪声种子。见[力场示例](#力场参数) |

命令均位于 `/pdraw` 下。单独执行 `/pdraw` 打开第一次绘图教程，`/pdraw help` 打开帮助目录。`particle field`、`camera`、`animation`、`texture`、`light` 继续使用原有入口。

旧版的 `particle batch`、`particle add` 及旧组操作、程序和分步发射器语法见第 9 节迁移表。各 Minecraft 目标共用命令语义和错误条件。公开 Kotlin/Java API 和编辑器文件格式沿用原契约。

## 2. 通用语法

- 表格和代码块中的 `<…>` 是参数，`[…]` 可选，`{…}` 可重复，`|` 表示择一。关键字使用小写。命名对象按大小写区分，名称匹配 `[A-Za-z0-9_.:-]{1,64}`。发射器、模板、组分别在当前维度查找。和命令关键字同名时可加双引号，例如 `emitter "list" life 40`。补全应返回可直接执行的名称。
- 数字使用有限十进制数。刻数和数量必须是整数，禁止自动取整。非退化尺寸、步长和成员上限按各段校验。角度为度，距离为世界格，速度为格/刻，加速度为格/刻²。
- `<坐标>` 使用原版 `Vec3Argument` 的绝对、`~` 和 `^` 语义，包括绝对坐标的居中规则。`<向量>` 是三个普通数字，用于偏移、速度和轴。选择器沿用原版单实体参数，在实际命令源上检查权限并解析，支持 `execute as … at …`。
- `<公式>` 作为独立参数时，无空白的公式可以裸写，包括括号和逗号。含空白的公式使用双引号，引号内支持 `\"`、`\\`、`\n` 和 `\t`。解析后的公式最多 2048 字符。字符串与资源引用同样支持双引号。文字中的 `\n` 转成换行，`|` 不再有特殊含义。
- 除明确可重复的段外，同一段、字段或别名写两次均报错。多值参数按规定个数消费。`look`、形变选项和高级段按各自表中的键消费参数，再交回外层解析器。未知键、缺少参数和尾随字符均返回带具体位置的错误。
- `dryrun` 只出现在支持它的命令末尾。聊天、命令方块和数据包仍受原版各入口的输入限制。长定义可放进 `.mcfunction`，v2 不另外改变原版限制。
- 聊天栏和命令方块会为 `compose` 与区块发射器内的关键字、函数、变量、数字和运算符分色。正在输入的公式也会按已识别的部分高亮。
- 权限沿用现有粒子管理命令。建议由 Brigadier 注册固定入口和权限，共享段解析器负责声明尾部的解析与补全。构造坐标和实体参数时复用原版参数读取与建议，包括选择器内原版支持的引号。

## 3. 一次性绘制

`/pdraw draw` 面向即时试画，默认全亮，文字朝向命令源，粒子在 100 刻后消失。`/pdraw particle draw` 面向命令方块和数据包中的完整声明，需要给出必填几何参数，文字默认朝南，粒子默认无限寿命。两种入口都可以在聊天栏、命令方块和函数中使用，所需权限相同。

两种入口的每个图元（包括 `also`）省略 `at` 时都等价于 `at ~ ~ ~`，取命令源的精确位置。玩家在聊天栏执行时取脚下位置，`execute positioned` 会改变这个位置。`group_pivot` 只指定轴心。要沿视线向前 4 格，显式写 `at ^ ^ ^4`。

### 快捷绘图 `/pdraw draw`

单独执行 `/pdraw draw` 打开入门帮助。选择形状后可以省略坐标和数字几何参数，或按第 3.1 节图元表的顺序指定要改的字段。

```text
/pdraw draw circle
/pdraw draw circle as ring at ~ ~1 ~ radius 2 look color aqua life 200
```

第一条命令生成匿名圆环。第二条把半径 2 格的青色圆环放在执行位置上方一格，命名为 `ring`，可用 `/pdraw particle delete group ring` 删除。

`line` 和 `beam` 用 `from` 和 `to` 指定端点。快捷绘图中，两端默认位于执行锚点水平前方 4 格、上方 1 格，起点向左 1.5 格，终点向右 1.5 格。

平面图元的 `axis` 按世界轴解释，`sin` 默认 `xy`，其他默认 `xz`。每个图元默认全亮、寿命 100 刻，用 `look glow none` 或 `life <刻>` 可分别覆盖。全亮控制粒子自身的亮度。

| 形状 | 省略几何参数时采用的值 |
| --- | --- |
| `dot` / `beam` | 单点 / 一条光束 |
| `field` / `line` | `count 1` / `count 24` |
| `circle` | `radius 1.5 count 48` |
| `disc` | `radius 1.5 perimeter 48 layers 6` |
| `sphere` | `radius 1.5 count 128` |
| `helix` | `radius 1 height 2 turns 2 count 64` |
| `triangle` / `hexagram` | `radius 1.5 segments 12` |
| `rect` | `width 2 height 2 density 10` |
| `cuboid` | `width 2 height 2 depth 2 density 5` |
| `sin` | `width 3 height 0.75 cycles 1 count 48` |
| `text` | `size 2 count 1024 facing source`。简写时用双引号包住文字，如 `/pdraw draw text "HI"`，也可使用完整的 `text <文字>` 字段 |
| `expr` / `curve` | `count 48`，需给出位置公式 |
| `path` | `radius 1.5 from 0 to 1 count 48` |
| `pointset` | 使用指定的命名点集，需给出点集名 |

每个 `also` 图元独立应用上表默认值。两种绘图入口共用组、外观、`then` 编排和末尾的 `dryrun` 校验。下面的完整声明列出 `/pdraw particle draw` 的必填参数。

### 3.1 声明与几何

```text
/pdraw particle draw <形状> [as <组名>] [group_pivot <坐标>] <几何>
  [<形状选项>] [look <外观字段>…] [life <刻>] [stagger <刻>] [enter <样式> <刻> [ease <缓动>]]
  {also <图元>} {then <动作>} [dryrun]

<图元> = <形状> <几何> [<形状选项>] [look <外观字段>…] [life <刻>] [stagger <刻>] [enter <样式> <刻> [ease <缓动>]]
```

语法块中的换行用于排版。`also` 图元各自使用自己的外观和寿命，按书写顺序合入同一组。`then` 作用于整组。`as` 指定可查找的组名，成功后覆盖旧组。省略 `as` 时每次执行独立绘制。省略 `group_pivot` 时以首个图元的 `at` 或 `from` 为轴心。首个图元是 `field at anchor` 时默认取命令源位置。`field at anchor` 总是在组轴心生成。

| 形状 | 几何 | 形状选项 |
| --- | --- | --- |
| `dot` | `[at <坐标>]` | — |
| `field` | `[at <坐标>] count <数量>` 或 `at anchor count <数量>` | `[velocity <向量>] [force <向量> [force_ticks <刻>]]` |
| `line` | `from <坐标> to <坐标> count <数量>` | `[taper [true/false]]` |
| `beam` | `from <坐标> to <坐标>` | `[thickness <数>] [taper [true/false]]` |
| `helix` | `[at <坐标>] radius <数> height <数> turns <数> count <数量>` | `[taper [true/false]]` |
| `circle` | `[at <坐标>] radius <数> count <数量>` | `[axis <平面>]` |
| `disc` | `[at <坐标>] radius <数> perimeter <数量> layers <数量>` | `[axis <平面>]` |
| `triangle` / `hexagram` | `[at <坐标>] radius <数> segments <数量>` | `[axis <平面>]` |
| `rect` | `[at <坐标>] width <数> height <数> density <数量>` | `[axis <平面>] [hollow [true/false]]` |
| `sphere` | `[at <坐标>] radius <数> count <数量>` | — |
| `cuboid` | `[at <坐标>] width <数> height <数> depth <数> density <数量>` | `[hollow [true/false] \| edges [edge_gap <刻>]]` |
| `text` | `[at <坐标>] text <文字> [size <字高>] [count <数量>]` | `[facing source\|north\|south\|east\|west]` |
| `sin` | `[at <坐标>] width <数> height <数> cycles <数> count <数量>` | `[axis <平面>]` |
| `expr` | `[at <坐标>] count <数量> <vec3 公式>` | — |
| `curve` | `[at <坐标>] count <数量> <vec3 公式>` | — |
| `path` | `[at <坐标>] radius <半径> from <起始圈数> to <终止圈数> count <数量>` | `[axis <平面>]` |
| `pointset` | `<名称> [at <坐标>]` | — |

`pointset` 读取[第 6 节](#6-控制命令与对象生命周期)定义的点集，点序原样保留，`at` 是点集相对坐标的落点。点集为空或超过 65,536 点时在准备阶段报错。

- 平面可选 `xy`、`xz`、`yz`。现有平面图元默认 `xz`，`sin` 默认 `xy`。`sin` 在第一个轴上绘制 `(u - 0.5) * width`，第二个轴上绘制 `sin(u * 2 * PI * cycles) * height`，`at` 是波形中心。`expr` 的结果是相对 `at` 的世界轴偏移。
- `sin`、`expr` 取 `i = 0..n-1`，`u = i/(n-1)`，单点时 `u = 0`。已有图元的点序、采样和默认几何选项沿用 `Draw`。
- `curve` 的位置公式可直接写 `vec3(...)`，也可用外层括号或双引号包住。`sample.index`、`sample.count`、`sample.u` 分别等于 `i`、`n`、`u`。`path` 按给定顺序对起止圈数采样，保留两端，允许反向和跨接缝。
- `rect` 和普通 `cuboid` 的网格从负方向边界开始铺点，最后一排可能超出正方向边界一个采样间距。需要端点精确落在方体边界上时可用 `cuboid edges`。
- 文字默认字高 2 格、目标点数 1024，实际成员数以字形采样结果为准。字面保持竖直，`facing` 指定从哪一侧阅读。快捷入口默认为 `source`，绘制时转向命令源所在位置；完整入口默认为 `south`（从 +Z 一侧阅读）。固定展示方向可选 `north`、`south`、`east` 或 `west`。
- `life` 默认 `-1`，与旧绘图命令一致。显式寿命接受 `-1` 或非负 32 位整数。`0` 在首次寿命检查时过期。`stagger` 默认 0，按各图元内部点序安排出生。`field` 和 `dot` 不支持非零 `stagger`。`force_ticks` 缺省 `-1`，显式值为 `-1` 或非负整数。
- `cuboid size` 用正数边长同时设置三轴。`cuboid edges` 要求三轴尺寸均为正。每条棱含端点均匀采样 `density` 个位置，共享角点只在第一次经过时生成。以底面最小 X/Z 角点为起点，依次画底边、同序竖边和顶边。第 `i` 颗粒子在 `i × stagger + e × edge_gap` 刻出生，`i` 是图元内从零开始的粒子序号，`e` 是从零开始计数的有新增粒子的棱序号。`edge_gap` 默认 0。仅设置 `edge_gap` 时每条棱的新增粒子同时出生。
- `enter` 从每颗粒子出生开始播放。`fade` 将透明度乘数从 0 缓动到 1，`grow` 改变尺寸乘数，`fade_grow` 同时改变两者。时长必须为正整数，默认使用 `ease_out_quad`，结束后乘数保持 1。预设与 `look` 自定义寿命曲线相乘，有限寿命到期时粒子照常销毁。
- 普通 `count` 为 `1..1000000`，文字采样的 `count` 为 1 至 65,536。普通绘制组最多 100 万个成员，带编排的组最多 65,536 个成员，均计入待出生的成员。分段、密度和层数仍按图元校验。创建结果要么足额，要么失败。`beam` 的 `look` 接受色源、`texture`、`additive`、`glow`、`through_blocks`、寿命曲线和场景材质字段（泛光、深度淡出和折射）。`thickness` 默认 0.1 格，`taper` 默认开启。两端太近、无法形成条带时报错。
- 所有命令绘制的组可接受后续 `group` 操作。显式命名组在成员自然过期后保留组名。匿名绘制登记为 `anon:<组 UUID>`，可列出、清理或删除，无成员和待出生任务时自动回收。覆盖或清理组时，旧成员、待出生任务、编排和形变草稿一起清理。

```text
/pdraw particle draw curve at ~ ~ ~ count 32 vec3(sample.u * 4, sin(TAU * sample.u), 0) life 60
/pdraw particle draw path at ~ ~ ~ radius 2 from 0.75 to 1.25 count 32 axis xy life 60
```

### 3.2 外观 `look`

`look` 后各字段可换序，至少写一个。接受下表中的全部字段。外观字段用现有的视觉、颜色、寿命曲线校验。渲染路径无法表达的组合报错。

| 字段 | 输入与语义 |
| --- | --- |
| `color` | `<颜色>` 或 `expr <vec3 公式>`。沿用现有具名颜色和 `#RRGGBB` / `#RRGGBBAA`，井号可省略 |
| `gradient` | `<起色> <终色>`，用于 `draw`，沿用原图元渐变。与 `color` 互斥 |
| `scale` | `<数>`，粒子倍率 |
| `style` / `texture` / `model` | `square/soft_dot/line`、贴图引用、模型资源 ID。内置网格为 `particledrawing:builtin/octahedron` 和 `particledrawing:builtin/cube`。`style` 提供默认贴图，显式 `texture` 覆盖它，例如 `texture particledrawing:builtin/soft_dot_hd` 选择高清柔边圆点。`model none` 清除模型 |
| `size` / `size_world` / `size_relative` | `size <边长>` 为世界等宽等高。`size_world <宽> <高>` 为世界尺寸。`size_relative <宽> <高>` 为相对尺寸。三者互斥 |
| `uv` | `<u> <v> <宽> <高>` |
| `spin` / `spin_space` | `<x> <y> <z>` 角度与 `world/local`，默认 `local`。`spin_space` 需要 `spin` |
| `glow` | `additive` 全亮并使用加法混合，`normal` 全亮并使用普通混合，`none` 关闭全亮并使用普通混合。同一 `look` 里的显式 `additive` 可独立覆盖混合方式，顺序不限。`glowing` 仍是别名。旧写法 `glow true`、`glow false` 和裸 `glow` 已弃用，仍只切换全亮。`glow` 只控制粒子自身亮度 |
| `additive` / `billboard` / `light_only` / `align_velocity` | `[true/false]`，只写键表示 `true` |
| `through_blocks` | `[true/false]`，默认 `false`，只写键表示 `true`。开启时忽略场景深度、`soft` 和 `depth_fade`，方块碰撞规则照常 |
| `light` / `light_intensity` | `<0..15>` 与 `<强度倍数>`。`light` 显式设置向外照明等级（默认 0 = 不投光）；`intensity` 是 `light_intensity` 的别名 |
| `spot` / `light_dir` / `light_range` / `light_falloff` | `<外角[,内角[,边缘]]>`、`<偏航> <俯仰>`、`<距离>`、`<衰减曲线>` |
| `alpha_curve` / `size_curve` / `red_curve` / `green_curve` / `blue_curve` / `light_curve` | 一个曲线参数，`刻:值[:缓动],刻:值[:缓动],…` |
| `soft` | `<0..4>` 格，软粒子采样半径，0 关闭 |
| `trail` / `trail_sides` / `trail_linger` | `<0..32>` 刻、`<0 或 3..12>` 边、`<0..200>` 脱离淡出刻数。边数 0 为面向镜头的丝带 |
| `trail_width` / `trail_color` | `<尾端倍率> <头部倍率>`、`<尾端颜色或 inherit> <头部颜色或 inherit>` |
| `trail_profile` | `open\|closed <x,y:x,y:…>`。用有序点指定截面，开放截面 2–16 点，闭合截面 3–16 点。坐标以拖尾半宽为单位，取值 −4 至 4。闭合时自动连回首点。自定义截面优先于 `trail_sides` |
| `trail_twist` | `<-3600..3600>` 度，沿轨迹从头部向尾端累计旋转。无显式截面且边数为 0 时，使用随轨迹定向的平带 |
| `trail_length` / `trail_head` | `<最大路径格数>`、`true\|false`。长度默认 0，直接采用刻级历史。头部默认可见，设为 `false` 可单独保留拖尾 |
| `stretch` / `depth_fade` / `distortion` | `<0..10>` 拉丝强度、`<0..16>` 深度淡出、`<0..32>` 场景折射（像素）。`stretch` 大于 0 且 `align_velocity` 省略时启用速度对齐 |
| `bloom` | `auto` 跟随客户端设置，默认检测光影包。`native` 由光影包决定泛光，`custom` 使用 PD 泛光。配合正值 `emission` 使用，先后顺序不限。见[示例](particle-commands.md#读取场景的粒子外观) |
| `dispersion` / `refraction_tint` / `emission` | 色散 `<0..1>`、折射染色比例 `<0..1>`、泛光发光强度 `<0..8>`。前两项随折射生效，发光可独立使用 |

`draw` 的公式以各图元的最终点序提供 `i/n/u`，只接受这些采样变量、常量和允许的公式函数。准备阶段固定本次绘制的随机输入与求值结果，提交直接使用结果。`emitter` 和 `use` 的颜色公式在出生阶段求值，输入与同阶段其他公式一致。每颗粒子只求值一次，RGB 三分量必须在 `0..1`，保留未显式覆盖的 alpha。发射器同时用 `spawn set color.r/g/b` 写相同分量时，报字段冲突。已解析的外观字段按别名归一后合并，尺寸和色源各自为一个合并单元。

固定成员组的 `then expression` 公式可用 `sample.index`、`sample.count`、`sample.u` 读成员信息，`time.ms`、`time.s` 读当前 expression 的时钟。它不是发射器时钟。该入口的裸内置读值 `i`、`n`、`t` 已废弃，当前仅为兼容保留，Release 时移除。`PI`、`E` 等数学常量不可赋值。

### 3.3 动作与时间轴

```text
delay <刻>
pivot <坐标>
follow <单实体> [offset <向量>] [local]
anchor fixed <坐标>
anchor entity <单实体> [offset <向量>] [local]
move <向量> <刻> [ease <缓动>]
move_offset <比例> <刻> [ease <缓动>]
move_path <刻> <x,y,z;x,y,z;…> [ease <缓动>]
rotate <轴向量> <角度> <刻> [ease <缓动>]
recolor <颜色> <刻> [ease <缓动>]
scale_by <倍率> <刻> [ease <缓动>]
scale_to <倍率> <刻> [ease <缓动>]
spin <轴向量> <度/刻>
pulse <峰值倍率> <半周期刻> [cycles <次数>]
fade_in <刻> [ease <缓动>]
fade_out <刻> [ease <缓动>]
fade_out_keep <刻> [ease <缓动>]
expression [local] <刻> <赋值块>
entity <句柄> <单实体>
variable set <变量> <数>
variable live <变量> <公式>
variable ease <变量> <公式> <刻> [ease <缓动>]
stop_continuous
destroy_after <刻>
retire [grace <宽限刻>]
morph slots <数量|all> <位置公式> {<形变选项>}
```

- `then` 按书写顺序记录，时间游标从 0 开始。只有 `delay` 推进游标，持续时长不会推进游标。同刻动作的顺序以声明为准，属性相互覆盖以及持续动作的停止沿用现有编排语义。
- `entity` 和 `variable set` 是初始绑定，在首个运行期动作和首次非零 `delay` 前声明，名称唯一。`variable live/ease` 复用已有热更新语义，要求已有运行期编排，且本条链中位于时间 0。已有组需要在更晚时刻执行热更新时，可由数据包定时执行一条追加命令。
- `pivot` 与 `anchor fixed` 等价。`follow` 与 `anchor entity` 等价，`local` 表示偏移随实体朝向旋转。`expression` 默认世界坐标，`local` 使用组锚点坐标。表达式和形变对几何写入的冲突沿用旧校验。
- 组表达式可用 `mix(a, b, t)` 或 `lerp(a, b, t)` 对标量、同维向量或 RGBA 颜色逐分量做线性插值。寿命曲线以组程序输出的颜色和尺寸为基准继续采样。
- `fade_in` 默认 `ease_out`，`fade_out` 和 `fade_out_keep` 默认 `ease_in`，其他可选缓动默认 `linear`。`pulse` 默认 `cycles -1`，表示持续，显式值接受 `-1` 或正整数。`retire` 默认 `grace 2`，仅作为链的末尾动作，沿用完成信号与宽限规则。
- 动作持续时长、延迟和宽限使用非负整数，`pulse` 半周期必须为正，旋转轴与转轴必须非零。组程序还须满足各动作自身的约束。累计游标、错峰延迟、动作结束和销毁时刻用宽整数预检，超出现有时间表示范围时拒绝。
- 错峰出生时，初始轴心和成员信息随生成生效，动作时间 0 在最后一颗成员就绪后开始。尚在播放的 `enter` 可以与组动作重叠。带动作的完整声明须保证各图元的有限寿命能覆盖时间 0。命令成功前完成动作校验，延时仅决定何时播放。组覆盖、清理或卸载后，旧任务通过组实例 ID 失效。

### 3.4 形变

`then morph slots` 为本次形变提供独立定义，紧跟目标槽位数与位置公式。形变选项可换序，每个键只出现一次。槽位数量、位置、各属性公式和各选项沿用现有 `MorphSlotFormulas` 与 `MorphOptions` 的校验和坐标语义。槽位数写数字时，粒子多于槽位的部分留在原地；写 `all` 时按组成员数取槽位，整组一起过渡，换图元数量不用同步改数字。`space` 决定坐标含义：默认 `world` 是绝对世界坐标；`local` 把槽位、控制点都当作相对组锚点的偏移，锚点移动时目标跟着平移，换位置执行命令不需要把 `at` 抄进公式。

```text
yaw <公式> | pitch <公式> | size <公式>
control1 <vec3 公式> | control2 <vec3 公式>
ticks <刻> | stagger <刻> | loop <次数>
max_speed <数> | max_accel <数> | converge <数>
path straight|quadratic|cubic
easing <形变缓动>
wobble none|bell|noise|vortex [strength <数>] [peaks <数>]
allocation nearest|index|angle
dynamic true|false | keep_velocity true|false | attributes true|false
space world|local
```

位置、控制点和字段公式从同一份形变定义准备。默认 `ticks 40`、`stagger 0`、`loop 0`、`max_speed 0`、`max_accel 0`、`converge 0.05`、`path straight`、`easing linear`、`wobble none`、`strength 0`、`peaks 1`、`allocation nearest`、`dynamic false`、`keep_velocity false`、`space world`。未给 `attributes` 时，存在 yaw、pitch 或 size 公式即启用属性写入。`loop -1` 表示无限往返。高级形变草稿在第 7 节说明。

形变目标也可以是现成的点源，而不是公式：

```text
then morph target <点源> {<形变选项>}
```

```text
<点源> =
    text <文字> [size <高度>] [count <数量>]
  | formula <数量|all> <vec3 公式>
  | points <数量> <x y z>…
  | image file|resource <路径> [pixel_spacing <数>] [alpha <数>] [stride <数>] [plane xy|xz|yz]
  | mesh file|resource <路径> [count <数量>] [seed <数>]
  | group <组名>
  | pointset <点集名>
```

`target formula` 与 `morph slots` 完全等价，`slots` 写法保留。其余点源：

- `text` 在服务端按字形采样，`size` 是文字高度（默认 2），`count` 省略时取组成员数；`image` 的点数由采样器决定；`mesh` 的 `count` 省略时取组成员数。
- `points` 按书写顺序读取指定数量的 XYZ 偏移，支持 1–65,536 点。`group` 取目标组成员的服务端世界坐标快照。`pointset` 读取命名点集。[点集命令](#6-控制命令与对象生命周期)
- `space world`（默认）把相对点源放到当前组锚点上，得到固定的世界位置。`space local` 保留相对偏移，锚点移动时目标跟着平移。对 `group` 的世界坐标快照，世界模式直接使用，局部模式先换算成相对锚点的偏移。
- 点源目标只改位置，不能写 `yaw`、`pitch`、`size` 或 `attributes`，也不支持 `dynamic`；需要逐槽位外观或动态公式时改用 `slots`。
- 目标点数少于成员时，多出的成员留在原地；多于成员时，多余目标不参与配对。`slots` 与点源目标共用同一套时长账本。
- 已有组可以用 `group <名称> program then morph … then delay <刻> then morph …` 连续切换多个点源。同一组粒子从切换时的位置开始下一段。同刻写多次时，最后一条生效。要等一段完成再切换，留出其过渡时间、错峰和往返时间，限速也可能延长过渡。

### 3.5 有界控制流与程序模板

`then` 除线性动作外还接受有界控制流与带参数的程序模板：

```text
then if <条件> then <动作>… [else then <动作>…] end
then repeat <次数> then <动作>… end
then call <模板> [<参数> <值>]…

/pdraw particle program define <名称> [with <参数> <缺省>…] then <动作>…
/pdraw particle program list|inspect <名称>|delete <名称或模式>
```

- `if` 条件在**服务端展开时**求值一次，可用程序参数、成员数 `n` 与 `repeat` 的序号 `r`，条件直接写到 `then` 前。未选中的分支仍做结构校验，语法错误在解析阶段就报出。客户端只收到展开后的线性指令，网络协议不变。
- `repeat` 次数 `1..65536`，展开后总指令数上限 65,536，`call` 嵌套上限 32 层，超出明确报错。`repeat` 体内可用 `{r}` 引用当前轮次（从 0 开始）。
- 顶层、分支和循环中的动作都以 `then` 开始，同一段动作可以直接移入分支、循环或程序模板。`else` 开始备选分支，每个 `end` 结束当前最内层的 `if` 或 `repeat`。
- 在 `then` 后输入空格，补全会提供 `call` 和带配对 `end` 的 `if`、`repeat` 示例。可以插入示例后再改条件、次数和动作，嵌套处也可使用。定义程序模板时，`then delay {ticks}` 这类数字占位符可能会让后续补全停在该参数处。
- `call` 的参数用 `{参数}` 文本替换，可出现在公式、文字、数字与点源名称里；数字参数在 `if` 条件里直接参与运算。每个程序模板最多有 128 个参数。每个展开后的组程序可声明最多 8,192 个实体绑定和 8,192 个初始变量。模板按维度保存在内存里，最多 100 万个，关卡卸载与停服时丢弃。
- `program define` 在定义时按缺省参数校验动作语法；实参不同导致的展开错误在绘制/追加时报告。`dryrun` 会完整走展开、采样与校验，但不会创建组。

```mcfunction
pdraw particle program define wave with rx 5 then delay {rx} then morph target text "W" size 2 ticks 20
pdraw particle draw text as ex_wave at ~ ~2 ~ text "HI" size 2 count 64 then call wave rx 8
pdraw particle draw line as ex_branch from ~ ~1 ~ to ~1 ~1 ~ count 8 then if n > 4 then repeat 2 then delay 2 end else then delay 4 end
```

### 3.6 绘制示例

```mcfunction
pdraw particle draw circle at ~ ~1 ~ radius 3 count 96 look color aqua size 0.15 glow normal
pdraw particle draw sin at ~ ~2 ~ width 16 height 2 cycles 1 count 200 look color #7fe0ff life 200
pdraw particle draw expr at ~ ~2 ~ count 16 "vec3(u*4, u*u, 0)"
pdraw particle draw text at ~ ~2 ~ text "HELLO" size 2 count 512 look color gold life 200
pdraw particle draw circle as ring at ~ ~1 ~ radius 2 count 24 then follow @p
pdraw particle draw dot at ~ ~1 ~ also dot at ~ ~2 ~
```

最后一行用 `also` 把不同高度的两个点加入同一组。

## 4. 发射器

### 4.1 声明语法

```text
/pdraw particle emitter <名字> <声明> [<动作>] [dryrun]

<声明> =
    [at <锚点>] [sample <采样>]
    {let <名字> <公式> | let <赋值块>}
    {update set <变量> <公式> | update <赋值块>} {spawn|move|both <输出或赋值块>}
    [filter <条件>] [kill <条件>] [orbit <vec3 公式>]
    [look <外观字段>…]
    [life <刻>] [rate <数量|all>] [interval <刻>] [max <数量|all>]
    [window <开始刻> [until <结束刻> | for <持续刻数>]] [spacing <格>]
    [sim_range <格> [preserve [true|false]]] [follow true|false]
    [collide <碰撞>] [subemit <子发射>]
    {with <高级配置>}

<动作> = start [standard|instanced|synced] | burst [standard|instanced|gpu|synced]
```

没有动作时只保存配置。同名成功覆盖会清理旧实例，即使新声明只保存配置。对已保存的定义单独启动和停止使用第 6 节的控制命令。`<声明>` 各段都可省略，可按任意顺序填写。同一字段只能设置一次，`let` 和重复的 `with probe/on` 仍按书写顺序应用。两个 `life` 同时出现时，把发射器的 `life` 写在 `subemit` 前。

### 4.2 锚点与采样

```text
at <坐标> [offset <向量>]
at <单实体> [offset <向量>] [local]
at emitter <名字>

sample count <数量>
sample range <起点> <终点> <步长>
sample grid from <向量> to <向量> step <数>
sample image file|resource <路径> [pixel_spacing <数>] [alpha <0..1>] [stride <数量>] [plane xy|xz|yz]
sample mesh file|resource <路径> [count <数量>] [seed <整数>]
sample text <文字> [count <数量>] [height <数>]
sample pointset <名称> [repeat_each <次数>]
sample curve <vec3 公式> [count <数量> | adaptive max_gap <格数> [limit <数量>]] [live] [duration <游戏刻>]
```

- `at` 省略时使用命令源的精确位置。显式坐标或选择器在执行定义时解析并绑定。固定锚点偏移使用世界轴。实体锚点绑定 UUID，`local` 使偏移和局部坐标随实体朝向变换，`offset` 省略时为零。
- `at emitter` 使用同维度目标发射器的锚点绑定，允许链接到只保存配置的对象。名称链接保持到以后解析，目标换锚点时更新依赖者。拒绝未知对象、自引用和环。目标锚点变化若与正在运行的依赖者模式冲突，整次修改失败。被引用的锚点须先解除引用才能删除。
- 省略 `sample` 使用 `count 1`。`count`、`range`、`grid` 仅保存采样参数，逐刻按 `rate` 尝试候选点，联机传输参数即可。候选点总数最多 2,147,483,647，`n` 是筛选前的候选点总数。`range` 的 `u` 是采样值，起点包含在内，终点在步长能到达时包含。步长为正，起点不大于终点。`grid` 的坐标是采样空间，各轴的下界不能大于上界，固定正步长作用于三个轴。其他采样的点序和属性沿用现有采样器，样本表最多 65,536 点。
- 文件从 `particleImages` 或 `particleMeshes` 读取，资源走当前服务端资源管理器。大小、路径、图片帧数和点数走现有读取上限。超限或读取失败会报错。图片默认 `pixel_spacing 0.05`、`alpha 0`、`stride 1`、`plane xy`。模型表面默认 `count 256`、`seed 0`。文字默认 `count 1024`、`height 2`。
- `sample pointset` 按原点序取样。`repeat_each <次数>` 将每个源点连续重复若干次，例如 `A, B` 按 3 次得到 `A, A, A, B, B, B`。默认 1 次，展开后最多 65,536 个样本，`i`、`n`、`rate all` 和 `max all` 按展开后的样本计算。展开后的样本属于发射器配方。
- `pixel_spacing` 是图像像素间距。外层 `spacing` 只控制按距离发射。资源名、选择器和公式内部的字符不会被解析成段关键字。

- `sample curve` 在锚点的局部空间求值，公式可用 `u`（0 到 1）、`t`（发射器毫秒）及脚本的常量与函数。固定采样默认 `count 128`，范围为 1 到 65,536；一个点时取 `u=0`，多个点包含两端。自适应 `limit` 默认 1600，范围为 2 到 65,536，同时受发射器 `max` 约束。
- 静态曲线在 `t=0` 采样一次。使用 `live` 时根据同一个时钟逐刻更新；原点的位移增量叠加到当前粒子位置，出生和运动公式仍按各自阶段求值。晚进入视野的客户端从发射器当前时刻开始。
- 曲线发射一次初始点集合，自适应动画只新生补出的点。整条曲线的 `duration` 默认 80 刻，替代普通发射节奏和逐颗 `life`；可与 `start` 或 CPU `burst` 配合使用。`window`、`spacing`、`strand` 和 GPU 模式不适用于曲线。

### 4.3 公式与求值阶段

```text
let <名字> <公式>
with variable <名字> <数值初值>
update set <变量> <公式>
spawn <vec3 公式>                        等同 spawn set pos …
spawn set <属性> <公式>
move <vec3 公式>                         等同 move set velocity …
move set <属性> <公式>
both <vec3 公式>                         同时设置出生与逐刻位置
both set <属性> <公式>
filter <条件>
kill <条件>
orbit <vec3 公式>
```

`let`、`update`、`spawn`、`move`、`both` 和 `with change` 可接赋值块。`emitter motion <名字>` 也可用赋值块指定已有粒子的运动覆盖。

```text
let { radius = 2; angle = TAU * u; }
both { pos = vec3(radius * cos(angle), 0, radius * sin(angle)); color.a = 1 - age/life; }
```

- 块内每项写 `<名字或属性> = <公式>`，以分号分隔，最后一项可省略分号。右侧直接写公式，允许空格、向量、条件表达式和 `/* 注释 */`。模板公式仍可引用 `{参数}`。
- `let` 块从上到下声明中间量。`update` 块的目标是发射器变量。`spawn`、`move`、`both` 块可写粒子属性及该阶段支持的自定义变量和状态。块内的写入沿用各阶段的输入快照与冲突检查。
- `template`、`use` 和 `emitter edit` 也使用这些声明段，可逐字段覆盖或用 `without` 清除继承的配置。块和单项写法可以混用。

- `spawn`、`move` 和 `both` 可分别写多次，也可在同一段连续写 `set <属性> <公式>`。`both` 的公式在出生和后续逐刻阶段分别求值，各自读取该阶段的输入。属性包括 `pos.x/y/z`、`velocity.x/y/z`、`acceleration.x/y/z`、`color.r/g/b/a`、`scale`、`glow`、`light`，以及 `pos`、`velocity`、`acceleration` 和 `color`。向量按一次求值并拆分分量。同阶段的重复写入和向量与对应标量重叠均报错，`both` 在两个阶段参与检查。
- 内置输入优先写成带前缀的字段，见下表。属性和世界输入仍只在原有求值阶段可用。`let` 按声明顺序求值，可以引用前面的 `let` 以及初始变量和状态。锚点公式只能引用发射器级输入及其可求值的 `let`。
- `with variable` 为每个发射器实例提供独立的数值初值。`update set` 只能写入已声明的变量，公式可读这些变量、`time.ms`、`time.s`、`time.deltaTicks` 及只依赖这些输入的 `let`。逐粒子的 `with state`、样本属性和世界查询属于粒子阶段。
- 每个模拟刻先执行一次 `update`，即使这一刻没有粒子出生。首刻的 `time.ms` 为 0，`time.deltaTicks` 固定为 1。多条更新都读该刻开始时的旧值，全部求值成功后统一提交。随后 `orbit`、`spawn`、`filter`、`kill`、`move` 读取更新后的值。暂停模拟时也暂停更新。普通发射器在客户端模拟，原版客户端的目标频率最多为 20 Hz，服务端 `/tick rate` 高于 20 不会加速这些公式；低于 20 时目标频率随之降低。`synced` 在服务端模拟并按实际服务端模拟刻推进。两种模式的公式毫秒均随模拟刻递增，与墙钟毫秒无固定对应关系。
- 出生顺序沿用 `RecipeRuntime`。先应用出生公式，再按结果求值 `filter` 与初次 `kill`，通过后入场。在后续刻先求值 `kill`，再求值 `move` 和现有积分、碰撞。一个阶段的输出读取同一份输入快照。`select` 是用于高级编辑的筛选，与出生 `filter` 独立。
- 缺省 `spawn`、`move` 保留样本的默认属性，缺省 `filter` 为真，`kill` 为假，`orbit` 无偏移。`look` 使用第 3.2 节的可用字段。静态颜色提供 RGB 和缺省 alpha，`spawn set color.a` 或 `both set color.a` 可以覆盖 alpha。`look` 的颜色与显式出生 RGB 分量互斥。静态 `look scale` 与出生 `scale` 公式互斥。

除已声明的变量、状态和 `let` 外，可读取以下字段。作为单个命令参数传入且包含空格的公式要用双引号包住。`then if` 直接读取到下一个分支关键字。下表中用斜线连接的写法表示多个独立字段，例如 `world.pos.x/y/z` 展开为 `world.pos.x`、`world.pos.y`、`world.pos.z`。

| 类别 | 可读字段 |
| --- | --- |
| 样本 | `sample.ordinal` 是从零开始的顺序编号，`sample.count` 是样本数，`sample.u` 是采样参数。平铺发射器已有的 `sample.index` 仍是种子的局部编号，不等同于 `sample.ordinal` |
| 时钟 | `time.ms` / `time.s` 是发射器运行的毫秒 / 秒；`time.deltaTicks` 是模拟步长（刻）。每个模拟刻对应 50 公式毫秒，要读累计整刻可用 `floor(time.ms / 50)` |
| 单粒子 | `particle.ageTicks` / `particle.lifeTicks` 是已生存 / 总寿命刻数，`particle.progress` 是寿命比例（无限寿命时为 0） |
| 相对坐标 | `pos.x/y/z` 为当前位置，`initial.pos.x/y/z` 为出生后的初始位置，`seed.pos.x/y/z` 为原始样本位置。需要世界坐标时用 `world.pos.x/y/z` |
| 当前外观和运动 | `velocity.x/y/z`、`acceleration.x/y/z`、`color.r/g/b/a`、`particle.scale`、`particle.glow`、`particle.light`。RGBA 各分量为 0..1，`light` 为 0..15，`scale` 非负 |
| 方块与介质 | `world.loaded`、`world.blockLight`、`world.skyLight`、`world.openSky`、`world.inSolid`、`world.inFluid`、`world.flow.x/y/z` |
| 实体、邻居与力场 | `nearestEntity.exists`、`nearestEntity.offset.x/y/z`。`neighbor.count`、`neighbor.offset.x/y/z`、`neighbor.velocity.x/y/z`。`field.acceleration.x/y/z` |
| 探测 | 首组为 `probe.hit`、`probe.matches`、`probe.distance`、`probe.normal.x/y/z`、`probe.pos.x/y/z`。第二组起用 `probe1.`、`probe2.` 等前缀 |
| 事件子配方 | `event.pos.x/y/z`、`event.normal.x/y/z`、`event.velocity.x/y/z`，分别是世界位置、接触法线和入射速度 |
| 几何采样 | `sample.normal.x/y/z`、`sample.uv.u/v`、`sample.hasUv`，以及 [样本元数据](atomic-runtime.md#5-公式里的采样元数据cp-17) |

**已废弃（将在 Release 移除）**：平铺发射器公式中的裸内置读值 `i`、`n`、`u`、`t`、`dt`、`age`、`life`、`progress`、`scale`、`glow`、`light` 只为兼容旧命令保留。新命令用上表的带前缀字段。同名局部变量独立于内置读值，不随兼容别名移除；`PI`、`E`、`TAU` 等固定常量仍不能重新定义。新公式可写 `math.pi`、`math.e` 等显式常量。仅废弃读取别名，不改变赋值目标；例如写入粒子缩放仍用 `scale = ...`。此变更不涉及旧 `.pdraw` 动画脚本。

常用函数包括 `sin/cos`、`sqrt`、`abs`、`min/max`、`clamp`、`smoothstep`、`rand`、`noise` 和 `vec3`。例如 `spawn polar(1,math.tau*sample.ordinal/sample.count)` 沿圆周采样，`move set velocity.y "0.03 + 0.01*sin(time.ms/200)"` 逐刻调整竖直速度。配方也可从 Kotlin/Java 构造。见 [配方示例](guide.md#配方生命周期)。

`polar(r, theta)` 和 `polar(r, theta, y)` 返回 `vec3(r*cos(theta), y, r*sin(theta))`，省略 `y` 时取 0。`spherical(r, theta, phi)` 返回 `vec3(r*cos(phi)*cos(theta), r*sin(phi), r*cos(phi)*sin(theta))`。`theta` 从 +X 朝 +Z 测量，`phi` 是从 XZ 平面朝 +Y 的仰角，两者均使用弧度。绘制、编排、发射器和公式点集都可使用这两个函数，也可加 `math.` 前缀。

以下函数在绘制、编排、块状与平铺发射器、组表达式、公式点集和形变中都可使用，也可加 `math.` 前缀。

| 函数 | 结果 |
| --- | --- |
| `hypot(x, y[, z])` | 两个或三个标量的平方和开根号。 |
| `length(v)` | `vec2`、`vec3` 或 `vec4` 的长度。 |
| `distance(a, b)` | 两个同维向量的欧氏距离。 |
| `rgb(r, g, b)` | 由三个显示 RGB 分量构成的 `vec3`。 |
| `hsv(h, s, v)` | 返回显示 RGB。色相以整圈为单位循环，`0`、`1/3`、`2/3` 分别对应红、绿、蓝。饱和度和明度限制在 `[0, 1]`。 |
| `mix(a, b, t)` | 对两个标量、同维向量或两个 RGBA 颜色逐分量做线性插值。 |
| `bezier(p0, p1, p2, t)`、`bezier(p0, p1, p2, p3, t)` | 由三个或四个控制点定义二次或三次贝塞尔曲线。控制点须全部为标量或同维向量。`t` 可超出 `[0, 1]`，此时曲线按原多项式外推。 |

按空间间距采样一条二次贝塞尔光带，并沿曲线循环色相。

```mcfunction
pdraw particle compose bezier_ribbon at ~ ~ ~ { draw curve bezier(vec3(0,0,0), vec3(1,2,0), vec3(2,0,0), sample.u) render ribbon max_gap 0.05 { look { color = hsv(sample.u,1,1); } }; life 40; }
```

声明 `with variable`、`with state` 和 `let` 时，同一配方内每个名称只能由其中一种声明使用。声明名须为裸标识符，可与裸内置读值或函数同名。固定常量不可声明，逐粒子状态名也不能占用粒子输出字段。校验失败会指出冲突名称和声明来源。公式语法错误会回显字段、解析器原因和行列号。 [排查函数失败](datapacks.md#排查函数失败)

### 4.4 运行参数与动作

| 段 | 值域与默认 |
| --- | --- |
| `strand` | 光带分组长度。0 使用独立粒子，非零值须为 2 至 1,048,576 且整除采样总数。支持 `burst`，以及带 `window 0 until 1`、足够容纳全部样本的 `rate/max`、关闭距离发射与模拟范围的 `start`。实例化光带须设置 `glow additive`，光照等级为 0 |
| `strand <samples> edge_pairs` | 普通模式使用成对的世界坐标样本。每带至少 4 个样本且为偶数。每对是同一截面的左、右顶点，UV 沿带长展开。可以使用场景材质 |
| `strand all [edge_pairs]` | 把整组样本组成一条带，沿用点数、模式和材质限制 |
| `life` | `-1` 或 `1..1000000`。默认 80。`-1` 的粒子仍可被公式、碰撞或显式清理移除 |
| `rate` | `1..1048576`。默认 8。是每次发射最多尝试的样本数 |
| `interval` | `1..1000000`。默认 1。按刻发射模式的间隔 |
| `max` | `1..2147483647`。默认取上界。满额时等待空位，保留采样游标 |
| `window` | 起点 `0..1000000`，终点须大于起点且不超过 1000000。含起点，终点不含。`window 8 for 1` 等同 `window 8 until 9`。默认从 0 开始，无终点 |
| `spacing` | `0` 或 `0.001..4096`。默认 0。为正时按距离发射，`interval` 仅在改回按刻发射后生效。沿用世界步进预算 |
| `sim_range` | `0..1000000`。默认 0，即不限制。`preserve` 默认 `false`，出范围后保留模拟由 `true` 启用 |
| `follow` | 默认 `false`。为 `true` 时已有粒子继续使用当前锚点的坐标系。实体锚点本身总是跟随所绑定的实体 |
| `collide` | `none/solid/liquid/both/entity/all`，默认 `none`。可跟 `[bounce <0..1>] [friction <0..1>] [half_size <0..64>] [steps <1..64>]`，默认依次为 0.35、0.55、0、1 |
| `subemit` | `off` 或 `count <1..4096> [life <1..1000000>] [speed <0..64>] [scale <0.001..64>]`。默认 `off`，启用时省略的值使用 `SubEmit` 默认值 |

`start` 持续遍历样本，`burst` 按当前节奏遍历一轮，可能跨多刻，受发射窗口和存活上限影响。`burst` 要求 `spacing` 和 `sim_range` 为 0。动作默认 `standard`。`gpu` 只用于 `burst`，继续使用现有的有限寿命、无实体锚点和弹道约束。三种特殊模式按下表选用。可以在执行前追加 `dryrun` 校验整条声明。

`rate all` 和 `max all` 分别把单次尝试数和存活容量设为采样总数。曲线用采样策略的点数上限。模板覆盖采样布局或重新读取资源样本时会重算，仍受各自的数值上限和发射限制。

常驻光带可用 `window 0 until 1 life -1 start instanced`。每位收到该来源的玩家只生成一轮样本，晚加入也能收到，直到来源被移除。

| 模式 | 适用范围与主要限制 |
| --- | --- |
| `synced` | 服务端计算粒子和事件，晚进入视距可收到已有状态。每个来源的 `rate`、`max` 均不超过 256，全服最多 8192 个活跃同步源 |
| `instanced` | 客户端模拟并复用实例绘制，支持四边形和网格。配方不能使用场景折射、深度淡出、仅光源模式或印记，子配方遵循同样限制。传统 `subemit` 不可用。实例光带须全亮加色 |
| `gpu` | 一次爆发、固定锚点、有限寿命，最多 65,536 个候选点。使用 `look glow additive` 的广告牌，不投光，无拖尾、网格和寿命曲线。运动段只支持常量 `ax/ay/az`，可另给出生速度。碰撞、事件、世界查询、逐刻状态和发射窗口需改用其他模式 |

`update` 支持 `standard`、`instanced` 和 `synced`。前两种由各客户端分别模拟，后者由服务端统一求值。

大批量的单次发射可用 `rate all max all window 0 until 1 start instanced`。窗口关闭后，变量和线段冲击仍可改变已有粒子的运动。普通行式命令省略模式时沿用 `standard`，发射块根据外观自动选择模式。参照[粒子墙示例](particle-commands.md#一面会回弹的粒子墙)和[实例绘制条件](known-issues.md#大批量实例绘制)。

客户端可用 `/pdperf on` 开始采集，再用 `/pdperf show [ID]` 或 `/pdperf history [ID]` 查看当前状态和选路记录。用 `/pdperf off` 结束。可选的 ID 是来源 UUID 或前缀。`/pdraw particle emitter inspect <名称>` 另列最多 12 个活动来源的短 ID。详见[查看配方绘制状态](particle-commands.md#查看配方绘制状态)。

各平台的显示限制见 [已知限制](known-issues.md)。

### 4.5 发射示例

```mcfunction
pdraw particle emitter rising at ~ ~1 ~ move vec3(0,0.04,0) life 20 rate 1 start
pdraw particle emitter wave at ~ ~1 ~ sample count 8 with variable phase 0 update set phase "phase + 0.1" spawn vec3(i*0.1,sin(phase),0) rate 8 life 20 start
pdraw particle emitter delayed at ~ ~1 ~ sample count 1 life 10 window 20 burst
pdraw particle emitter image at ~ ~2 ~ sample image file "example.png" stride 2 life 40 max 8192 burst
```

第一条命令持续向上发射粒子，用 `pdraw particle stop rising` 停止。第二条命令等 20 刻再发射一轮。图片用例读取游戏工作目录下的 `particleImages/example.png`，每隔一个像素采样。

## 5. 模板与覆盖

```text
/pdraw particle template <名字> {param <参数> <缺省值>} <声明> [dryrun]
/pdraw particle template <名字> from emitter <发射器> [dryrun]
/pdraw particle use <模板> as <名字> {arg <参数> <值>} {without <路径>} <声明> [<动作>] [dryrun]
```

模板是同维度的内存配置，存声明、参数和顺序。模板定义检查语法、可独立判定的默认值和公式，实体、名称链接及资源的实际解析发生在 `use`。模板的 `~`、`^`、省略的 `at` 和选择器都使用 `use` 的执行上下文。`from emitter` 保存当前配置的独立快照。已经绑定的固定坐标和实体保持原值，`at emitter` 保留名字链接。样本布局和公式配置可以复用，现有粒子、运行中的计时、状态变量的当前值和实例句柄不会复制。

模板最多声明 128 个 `param`。在数字、名称、文字和公式等参数值里用 `{参数}`，例如 `sample count {points}` 或 `both "vec3(u,{height},0)"`。带空白的缺省值或实参用双引号括起。占位符在参数值内部展开，替换一次，然后按所在字段校验。`at` 的原版坐标和选择器、命令关键字不接受这种占位符。未传实参时使用缺省值，未知参数和重复赋值报错。实体绑定使用缺省值。

`use` 先用 `arg` 展开模板，再应用 `without`，最后应用显式覆盖并校验完整结果。成功后按 `emitter` 的覆盖规则保存目标配置。模板变更仅影响以后执行的 `use`。

| 覆盖项 | 合并规则 |
| --- | --- |
| `at/sample/filter/kill/orbit/window/collide/subemit/sim_range` | 整段替换。段内省略的参数用新段默认值 |
| `with group` | 每次增加一个发射器分组。`without group.<名称>` 移除一组，`without group` 清空分组 |
| `look` | 字段级替换。别名归一化。颜色与渐变、世界与相对尺寸分别作为一项替换 |
| `life/rate/interval/max/spacing/follow` | 对应标量替换 |
| `let`、`with variable/state/change` | 按名称替换，保留旧项位置。新项按声明顺序追加 |
| `spawn/move/both` | 按输出字段替换，`both` 同时替换出生与逐刻公式。向量与对应分量的交叉写入须先清除 |
| `with environment/select` | 按子字段替换 |
| `with probe/on` | 按指令应用追加、设置或清除，保留声明顺序 |

`without` 接受上述段名和具名字段，例如 `without orbit`、`without let.radius`、`without spawn.pos`、`without both.color.a`、`without look.trail`、`without on`。整段清除恢复缺省行为，删除一项保留同段其他项。`without both` 清空两个阶段的输出。别名归一后校验路径，未知路径或重复清除报错，已缺省的合法路径可重复执行。合并后仍引用被删 `let` 或其他声明时，拒绝整个 `use`。

```mcfunction
pdraw particle template colored_dot at ~ ~1 ~ sample count 1 look color red life 20
pdraw particle use colored_dot as blue_dot look color blue burst
```

## 6. 控制命令与对象生命周期

```text
/pdraw particle bind <名称> [emit <模板> [mode standard|instanced]]
    {on <事件> burst <模板> [mode standard|instanced|gpu] [each] [stop]}
/pdraw particle unbind <名称或模式>
```

绑定作用于当前执行者实体，至少配置 `emit` 或一个 `on`。每个绑定下同一事件只能声明一次。默认单次触发，`each` 改为每次触发，`stop` 停止这个绑定的持续发射。同名绑定重复执行时保留现有运行状态，包括已消费的一次性事件。移除后可以重新绑定。内置支持 `impact` 和 `death`，也可写模组注册的事件 ID（例如 `example:signal`，由模组调用 API 发出）。

在绑定时解析模板，忽略模板的 `at`。持续发射固定使用实体锚点，事件爆发固定使用事件的世界坐标。所有配方须使用有限粒子寿命。实体离开关卡时停止发射，绑定不跨区块卸载或重启。服务端最多同时保留 100 万个绑定，每个最多 64 个事件。粒子实例沿用常规配方的容量限制。参见[命令方块搭建](particle-commands.md#多箭矢拖尾与命中)。

```text
/pdraw particle start <发射器> [standard|instanced|synced] [dryrun]
/pdraw particle burst <发射器> [standard|instanced|gpu|synced] [dryrun]
/pdraw particle stop <发射器名称或模式>
/pdraw particle clear emitter|group <名称或模式>
/pdraw particle delete emitter|group|template <名称或模式>
```

点集是只存点的命名对象，供形变、绘制与发射器采样共用；它按维度保存在内存里，关卡卸载和停服时丢弃，不写存档。

```text
/pdraw particle pointset define <名称> <点源>
/pdraw particle pointset copy <源> into <名称>
/pdraw particle pointset transform <源> <变换>… into <名称>
/pdraw particle pointset combine <源> merge|sequence <另一个> into <名称>
/pdraw particle pointset filter <源> <公式> into <名称>
/pdraw particle pointset sort <源> x|y|z|index into <名称>
/pdraw particle pointset shuffle <源> [seed <整数>] into <名称>
/pdraw particle pointset list
/pdraw particle pointset inspect <名称>
/pdraw particle pointset delete <名称或模式>
```

- `define` 与形变目标共用点源语法，支持逐点填写的 `points`、公式、文字、图片、模型、组和已有点集。`group` 取该组相对自己轴心的形状，`pointset` 复制现有点集。点集用相对坐标保存，可以在不同位置复用。数量省略时，`text` 取 1024 点、`mesh` 取 256 点，`formula` 和 `points` 须填写数量。
- `transform` 的变换按顺序应用：`translate <向量>`、`rotate x|y|z <角度>`、`scale <倍率>`、`mirror x|y|z`；旋转与缩放相对原点。
- `combine` 的 `merge` 与 `sequence` 都按顺序拼接，`sequence` 供光带/路径消费；`filter` 的公式可用 `x` / `y` / `z` / `i` / `n` / `u`，布尔 true 或非 0 保留；`sort` 影响 `allocation index` 的配对顺序，`shuffle` 用固定种子可复现。
- 点集操作用 `into <名称>` 标出结果写入的目标，目标与源同名时即原地更新。`draw … as <组名>` 和 `particle use <模板> as <名称>` 中的 `as` 用于给创建的组或发射器命名。为兼容已有数据包，点集操作也接受旧写法 `as <名称>`，补全只提供 `into`。
- `inspect` 显示来源、点数与 revision。最多 100 万个点集，每个最多 65,536 点，超出在准备阶段报错。
- 消费端共用同一份相对坐标与点序：`draw pointset <名称> at <坐标>` 直接铺成粒子，`emitter … sample pointset <名称>` 当出生样本，`then morph target pointset <名称>` 当形变目标。

程序模板（`program`）与 `then if/else`、`then repeat`、`then call` 见 3.5；模板和点集一样是维度内内存对象，随关卡卸载与停服清理。

| 操作 | 行为 |
| --- | --- |
| `start` | 从已有配置启动一个持续实例。已有持续实例仍在发射时显式失败。允许旧实例扫尾，同时追踪其句柄 |
| `burst` | 从已有配置新增一次爆发。同名的持续实例和其他爆发保留 |
| `stop` | 停止该名字下全部实例继续发射根粒子。已存活粒子、尾迹及其后续事件按原运行时推进 |
| `clear emitter` | 移除该名字的所有实例、粒子、尾迹和当前实例可能产生的后续出生，保留配置，之后可用 `start` 或 `burst` |
| `delete emitter` | 先校验锚点引用，再按 `clear emitter` 清理并删除配置 |
| `clear group` | 立即清理成员、程序、待出生任务和形变草稿。显式命名组保留名称和初始轴心，匿名组直接回收 |
| `delete group` | 按 `clear group` 清理，再删除组名 |
| `delete template` | 删除模板。已实例化的配置与实例保持独立 |

- 命名对象不存在时报错，已存在对象的 `stop` 和 `clear` 可安全重试。`clear`、`delete` 显式指定种类，允许不同种类同名。已经停止但包含无限寿命粒子的实例仍可按名字清理。
- `stop`、`clear`、`delete`、`unbind` 和 `field remove` 接受完整名称或通配模式。`*` 匹配任意长度，`?` 匹配单字符，区分大小写。模式返回匹配数量，零匹配返回 0。批量删除发射器一次校验全部外部锚点引用，同批引用可一起移除。
- 成功重建或删除后，旧 ID 的延迟任务和回调不得作用于同名新对象。关卡卸载和停服时清除本命令系统持有的模板、组、配置和挂起引用，不写入存档。
- 全服最多 100 万个活跃来源，其中最多 8192 个同步源。有限寿命实例停发后仍计入活跃容量，直到扫尾完成。无限寿命实例停发后保留其清理入口。替换来源时可以重新使用将被移除的旧实例名额。匿名组在成员到期后回收。

## 7. 高级命令

### 7.1 配方配置和原地修改

```text
/pdraw particle emitter list
/pdraw particle emitter inspect <名字>
/pdraw particle emitter edit <名字> {without <路径>} <声明> [dryrun]
/pdraw particle emitter apply <名字|group <分组>> [where <条件>]
/pdraw particle emitter remove_selected <名字|group <分组>> [where <条件>]
/pdraw particle emitter motion <名字|group <分组>> (set <属性> <公式> [set <属性> <公式> …] | <赋值块> | none | reset) [where <条件>]
```

`edit` 至少提供一个配置变更，覆盖规则与 `use` 一致。它保留实例 ID、已有粒子、当前发射进度和运行时状态。采样布局、状态字段集合等不支持热更新的改动，要在实例停止并完全回收后执行，或用完整声明重建。校验需覆盖目标配置及该名称下所有活跃实例。`apply` 使用配置中已保存的 `with change`，只改已有粒子。`remove_selected` 删除选中的已有粒子。省略 `where` 时使用已保存的 `with select`，默认 `true`。模式不支持运行期编辑时返回错误。

启动一次性发射窗口时，可以在 start 模式后追加 replace group 与 where 条件。客户端先完成整批出生，再移除组内满足条件的原粒子。替换源还在向客户端提供时，后来加入的玩家也会收到替换信息。替换已经完成的客户端不会恢复原粒子。

impulse 直接改变当前已出生粒子的速度。多个目标来源共用一次线段计算和网络批次，既有运动公式继续执行。完整语法见[发射器命令](particle-commands.md#发射器与模板)。


用 `edit <名字> update set <变量> <公式>` 替换更新公式，当前变量值继续累积。改动变量的初值会将该变量重置为新的初值。`without update.<变量>` 移除一条更新并恢复该变量的配置值，`without update` 移除所有更新。

`motion` 在模拟端收到操作时筛选已有粒子，从下一刻起替换其整套 `move` 公式。`none` 停用公式，保留当前速度、加速度和物理积分。`reset` 恢复发射器当前的 `move`。粒子的寿命、`kill` 和碰撞仍按发射器推进。覆盖公式使用选中时的变量值、`let` 和查询配置，以及执行时的粒子和世界状态。后续出生的粒子使用发射器的 `move`。`standard` 和 `instanced` 由各客户端筛选，`synced` 由服务端统一筛选。

`with group` 可写多次。`group <分组>` 操作该维度下所有加入此分组的发射器及其现存实例。分组随配置继承和编辑，编辑分组会立即改变这些实例的可选范围。`apply` 对每个发射器读取各自保存的 `with change`。发射器名为 `group` 时，可用双引号选择该发射器。`inspect` 会显示其所属分组。

`with` 段可以随完整声明提交，公式可以引用同一条命令所配置的变量、状态与探测。`edit` 也可使用这些段。

```text
with variable <名字> <数>
with state <名字> <数>
with select <条件>
with change <属性> <公式> | with change <赋值块>
with group <分组>

with environment entity_radius <0..1024>
with environment entity_type any|<实体类型>
with environment neighbor_radius <0.05..1024>

with probe add <探测参数>
with probe set <索引> <探测参数>
with probe remove <索引>
with probe clear
<探测参数> = <碰撞模式> (velocity | direction <向量>) <范围>
             [origin <向量>] [halfsize <格>] [material <资源 ID>]

with on birth <子配方>
with on death <子配方>
with on contact <子配方> [surface solid|liquid|entity] [material <资源 ID>]
                         [decal <半径> [wrap]] [repeat|remove_parent] [stop_propagation]
with on clear
```

- `apply` 与 `remove_selected` 的条件在粒子当前状态上求值。`with change` 和出生输出使用同一属性集合。已有实例的变量和状态保留各自的更新规则。改变状态初值用在新出生的粒子上，已有粒子继续使用自己的状态。
- 探测使用 `ParticleProbe` 的范围、材质及数量校验，碰撞模式不能用 `none`。每个配方最多 64 组，索引从 0 开始。`set` 只允许替换已有索引。`remove` 和 `clear` 后按剩余各组顺序重新编号，引用缺失探测字段的配方校验失败。旧版设置首组的用法在空列表用 `add`，已有首组用 `set 0`。
- 事件使用同维度已定义的子配方，在准备时冻结其采样和配方快照。每个配方最多 64 条事件规则，每个子配方最多 1024 个样本。子配方后续覆盖不影响已保存的事件定义。禁止自引用，子配方不得嵌套事件或子发射。碰撞事件默认单次触发，`repeat` 开启重复。`on clear` 清空原规则。

- `surface` 只筛选已检测到的接触，父配方需要开启对应碰撞。`decal` 在方块或液体表面投影贴花，不能配合 `surface entity`。在 26.3 及更早的目标上，同时覆盖静止和流动的水需要分别写 `surface liquid material minecraft:water` 和 `surface liquid material minecraft:flowing_water` 两条规则。在 26.4，两种状态都匹配 `minecraft:water`。
- `remove_parent` 移除父粒子，后面的规则仍可响应同一次接触。命中后只想播放当前效果时，在规则末尾追加 `stop_propagation`。死亡事件单独处理。

### 7.2 已有组

```text
/pdraw particle group list
/pdraw particle group clear_all
/pdraw particle group <组名> status
/pdraw particle group <组名> create at <坐标> [dryrun]
/pdraw particle group <组名> reset at <坐标> [dryrun]
/pdraw particle group <组名> append <图元> {also <图元>} [dryrun]
/pdraw particle group <组名> program [append|replace] then <动作> {then <动作>} [dryrun]
/pdraw particle group <组名> morph configure slots <数量|all> <位置公式> {<形变选项>} [dryrun]
/pdraw particle group <组名> morph configure target <点源> {<形变选项>} [dryrun]
/pdraw particle group <组名> morph start [dryrun]
/pdraw particle group <组名> morph inspect
/pdraw particle group <组名> morph reset
```

- `create` 仅创建空组，同名时报错。`reset` 覆盖成指定轴心的空组。`append` 仅允许尚未录制程序的组，保留轴心、已有成员及形变草稿。追加图元时必须显式指定 `at` 或线段的 `from` 和 `to`。已有组可通过第 6 节清理。`clear_all` 删除当前维度由命令创建的组及其状态。
- `program` 默认 `append`，要求已有成员或正在等待已登记的成员。首个下发前，连续编排共用预备游标。已有程序下发后，追加链从当前播放时刻开始，`delay` 为相对此次追加的偏移。`replace` 只允许替换尚未下发的编排，重置游标和未下发绑定。已下发的组要重做整段表演，使用同名 `draw` 重建。
- `morph configure` 保存完整形变草稿，`start` 以 `program append` 的时钟开始形变。`inspect` 查询草稿，`reset` 删除草稿。草稿和已经下发的形变各自独立。`then morph slots` 直接携带定义，可在同一条时间线中写多次。`target` 草稿里的文字、图片与模型在 `start` 时重新采样，`group` 与 `pointset` 也在这时才取快照；`inspect` 显示目标类型、点数与坐标系。

### 力场参数

`particle field` 的四种力场均支持在现有参数后依次追加 `falloff <指数>` 和 `seed <整数>`。指数范围为 0 至 8，默认 1。设为 0 时影响半径内保持相同强度，设为 2 时边缘衰减更快。噪声种子是有符号 32 位整数，省略时根据力场 ID 确定，只影响 `turbulence`。

```mcfunction
pdraw particle field wind "studio:breeze" 10 0.02 1,0,0 falloff 2
pdraw particle field turbulence "studio:eddy" 10 1 seed -29
```

这两个参数对应 `ParticleForceField.falloff` 和 `ParticleForceField.seed`。可通过 `ParticleForceFields.spec(level, id)` 读取当前配置。[力场与配方示例](particle-commands.md#力场)

## 8. 校验、提交与可观测结果

1. 解析成带参数位置的声明。先归一化别名，再检查重复项、各段内部的参数位置和互斥项。解析器、帮助和补全共用字段定义。补全处理不完整输入，只读取当前维度中与命令相关的配置和名称。
2. 在服务端主线程准备操作。复制旧配置或模板，解析引用与资产，校验依赖、模式、取值、容量和完整动作链。一次操作只读一份采样或分析结果。绘制在准备阶段确定点数、可验证的公式结果、待出生计划和编排容量。发射器编译公式并验证可判定的输出，随未来世界或粒子状态变化的计算继续在运行时求值。
3. `dryrun` 执行适用的准备逻辑并回显。模板定义仅校验它在保存时可判定的内容。绘制回显成员数，动作操作回显动作或模式，发射回显原始样本数、速率和存活上限。它不修改注册表、旧实例、随机流、任务队列，也不发出粒子数据。
4. 准备成功后，一次提交更新名字映射和运行对象。须先保证所需容量，包含待出生成员和本次可回收的旧容量。应用完整变更后按先移除旧 ID、再发布新 ID 的顺序下发。提交阶段不重新选择实体、重新读资源或执行可失败的业务校验。校验失败时，旧对象、已运行实例与依赖者保持原状态。客户端断线或未来公式出错使用现有运行时错误处理。
5. 对客户端迟到、错峰出生和重复执行，继续使用现有按实例 ID 的同步和回收机制。同名重建、清理和卸载使用实例 ID 识别已过期的计划。组动作受现有成员、待发指令和单包容量约束。指令按协议分包，单包最多 512 条。配方按已有样本、公式、环境、探测和事件限制校验。

错误返回 0，消息包含出错的字段、目标名字或参数位置。尾随 token 统一提示“不能在此处继续写 …，可按 Tab 查看可用项”；含空格的文本/公式提示使用双引号。列表命令空时返回 1 并明确说明“当前维度没有 …”，不再显示悬空的“已列出：”。`draw`、`group … append` 返回实际接收的成员数，`program` 返回接受的动作数，通配模式返回匹配的目标数。其他成功操作和 `dryrun` 返回 1。帮助、错误、补全提示与反馈文案同步维护 `zh_cn`、`en_us`。

## 9. 迁移规则

| 旧能力 | v2 写法或迁移约定 |
| --- | --- |
| `batch kind=emitter`、分步发射器配置 | `emitter`。原 batch 默认会启动，迁移时要显式写 `start`。`mode=config` 使用无动作声明 |
| `anchor=fixed/entity/emitter`、`anchor.*` | 对应 `at` 的坐标、选择器或发射器链接。`offset`、`local` 放进锚点段 |
| `sample.*`、分步 `image/mesh/text` | 集中到 `sample`。图片 `sample.spacing` 改为 `pixel_spacing` |
| `birth.*` / `motion.*` | `spawn set` / `move set`。单个 position / velocity 输出可用简写。逐刻位置、出生速度、加速度、颜色和透明度都能迁移 |
| `where/kill/orbit/let/variable/state` | `filter/kill/orbit/let`，变量与状态用 `with`。配置好世界输入后可在同一条命令中引用 |
| `interval/emit_from/emit_until/simulation_range/follow/collision_*` | `interval/window/sim_range/follow/collide`。子发射及全部碰撞参数保留 |
| `select/change/apply/remove_selected`、`environment/probe/on/decal` | 用 `with` 定义配置，`emitter edit/apply/remove_selected` 原地编辑或执行筛选 |
| `emitter <名字> start/burst/stop/remove/delete` | 第 6 节控制命令。原 `remove` 对应 `clear emitter`，原 `delete` 对应 `delete emitter` |
| `*_instanced/*_gpu/*_synced`、`dryrun=true` | 动作后跟对应模式，`gpu` 仅用于 `burst`。`dryrun` 移到末尾 |
| `emitter copy` | `template <模板> from emitter <源>` 后 `use <模板> as <目标>` |
| 发射器 `keep=true`、`unset` | `emitter edit <名字>` 和 `without`。需要复用配置时使用模板 |
| `batch kind=形状`、`particle add`、`group create/reset` | `draw`。同组组合图元用 `also`，跨多条命令建组用 `group … create/reset/append` |
| `particle.*/shape.*`、`appearance.*` | 图元选项、`life/stagger` 和 `look`。旧相对 `size` 改为 `size_relative`，原 `size_world` 保持世界单位 |
| `group list/clear/remove` | `group list/clear_all` 和 `delete group` |
| `program`、`batch kind=program` | 新定义内使用 `then`。已有组使用 `group … program append/replace`。多个 `program.<序号>` 先按原序号排序再迁移 |
| `morph.*`、`program morph` | `then morph slots` 或 `group … morph configure/start/inspect/reset` |
| `rainbow` | 改用 `color expr`。迁移带透明度的效果时用颜色公式配合独立 alpha 设置，发射器可用 `spawn set color.a`，图元可用恒定 `alpha_curve` |
| `particle batch help` / `help keys` | `/pdraw help` 的 v2 命令主题 |

旧 `batch` 的绝对坐标按精确数值读取。迁移到原版坐标参数时，如需保留整数 X/Z 的精确位置，写成小数，例如 `0.0 64 0.0`。相对坐标、偏移和方向向量沿各自原始语义迁移。

迁移以实际使用的参数和效果为准。帮助中的命令和运行时自测均检查。包含 `execute … run`、函数宏、辅助函数和 `schedule` 的入口也纳入检查。

## 10. 实施与验收

1. 在共享 NeoForge 命令层实现段解析、补全、错误位置和准备模型。用独立测试分派器挂载 v2，避免与旧 `emitter <名字> start` 的含义冲突。
2. 接通 `draw`、组事务和时间轴，覆盖多图元、错峰、形变及已有组编辑。随后接通发射器、模板、引用、不同执行模式和生命周期。现有公式、图元、采样和编排行为以现有实现为准，本设计明确改变的命令行为按本规范验收。
3. 完成高级命令后迁移所有示例、自测和帮助。帮助由命令定义生成目录、说明和补全。同步中英文文本，废弃的帮助链接和键一起清理。`doc/particle-commands.md` 作为 v2 用户入口，移除旧 `doc/batch-command.md` 并改掉链接。README、指南和未改语法的命令页更新相关交叉引用。
4. 在同一发布切换移除旧入口、挂载正式 v2 入口并迁移对应文档。旧实现可以作为提交前的对照测试。发布产物只注册 v2 粒子语法。若落地需要新增网络语义，先确认跨版本影响，按网络契约更新注册版本及编解码测试。

| 验收项 | 通过条件 |
| --- | --- |
| 文法与补全 | 本文和公开帮助的命令逐条由真实分派器解析。覆盖引号、资源 ID、选择器、三类坐标、整数 X/Z 居中、后续段、未知字段、重复别名和非法模式 |
| 绘制与编排 | 组合图元成员数、正弦端点、单点输入、颜色公式、错峰后时间 0、显式延迟、局部表达式和连续形变均符合定义。错峰中清理或覆盖后旧粒子不会再出现 |
| 生命周期与失败 | 同名组、模板、发射器互不干扰。覆盖失败、超容量、模式不兼容、坏资产、最后一段错误和 `dryrun` 不改变旧状态。循环覆盖、停发扫尾、永久粒子清理和引用环都可复现 |
| 模板与配方 | 在不同位置和执行者下使用同一模板，坐标与选择器结果符合定义。覆盖、清除、快照、锚点依赖、事件配置和热更新通过配置与运行结果断言 |
| 独立用例 | 棱线绘制验证角点去重和逐粒子入场。发射器用例验证锚点链接、延迟发射、热更新和清理。配方单测验证出生速度、逐刻位置、透明度、样本数和非默认间隔 |
| 多版本门禁 | 独立核心 `build`，以及 1.21.1、26.2、26.3 的 `build runGameTestServer -PpdSelfTest` 均通过，各运行日志出现 `[PD-SELFTEST] PASS`。渲染和客户端补全另用实际开发客户端验收 |

复用 `RuntimeSelfTest` 的真实命令分派器。`ParticleRecipeRuntimeTest` 和 `ParticleImageSamplingTest` 对样本和运行结果单独断言。
