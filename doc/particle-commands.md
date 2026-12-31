# 粒子命令

[画圆](#在聊天栏画圆) · [写字](#写一行粒子文字) · [让图案变形](#原地形变) · [做拖尾](#自定义截面拖尾) · [绑定实体](#实体绑定与事件) · [清理效果](#按名字批量清理) · [查性能](#查看配方绘制状态)

## 在聊天栏画圆

先在单人世界开启命令。联机时需要游戏管理员权限。打开聊天栏，输入下面这行命令。

```text
/pdraw draw circle
```

低头看，脚下会出现一圈 48 颗粒子，半径 1.5 格。100 游戏刻后（约 5 秒）自动消失。

- **换位置**　默认圆心是 `at ~ ~ ~`。用 `/pdraw draw circle at ^ ^ ^4` 在视线前方 4 格画一个新圆。
- **提前删除**　点回显中的「删除此组…」，按回车执行填好的命令。
- **换形状**　在 `/pdraw draw ` 后按 Tab。直接输入 `/pdraw` 可以点选示例填入聊天栏。

要反复调整同一个圆，可以用 `as my_ring` 给它起名，再指定想改的参数。

```text
/pdraw draw circle as my_ring radius 2 look color red life 200
```

这次圆变成红色，半径为 2 格，显示约 10 秒。按聊天栏的 ↑ 取回上一条命令，把 `red` 改为 `aqua` 再执行，同名圆环会被替换。下面这条命令可以提前移除它。

```text
/pdraw particle delete group my_ring
```

## 写一行粒子文字

在聊天栏执行下面这条命令，前方会出现一行粒子组成的「HI」。文字像竖起的招牌一样，正面朝向你绘制时的位置。把引号里的内容换成你想写的文字即可。

```text
/pdraw draw text at ^ ^1.6 ^4 "HI"
```

## 命令绘制与数据包

下面的示例每行是一条命令。在聊天栏执行时加上开头的 `/`。从命令方块或函数执行时，`~ ~1 ~` 表示执行位置的上方一格。要以玩家为原点，可以用 `execute at @p run …`。完整语法和函数目录分别见[命令参考](command-v2-design.md)和[编写数据包](datapacks.md)。

```mcfunction
pdraw particle draw circle as ring at ~ ~1 ~ radius 3 count 96 look color aqua
pdraw particle delete group ring
```

`as` 命名组，重复执行会完整替换同名组。省略 `as` 时各次绘制独立，反馈与 `/pdraw particle group list` 会显示 `anon:…` 临时组名，复制这个名字即可清理单组。临时组在成员与待出生任务耗尽后自动回收。`at` 或 `from` 用原版坐标，支持 `~` 与 `^`。`group_pivot` 覆盖组轴心。`also` 将下一个图元加入同一组，每个图元可有自己的外观、寿命和错峰设置。

常用形状包括 `dot`、`field`、`line`、`beam`、`helix`、`circle`、`disc`、`triangle`、`hexagram`、`rect`、`sphere`、`cuboid`、`text`、`sin`、`expr` 和 `pointset`。查看[图元参数](command-v2-design.md#31-声明与几何)和[外观字段](command-v2-design.md#32-外观-look)。

`draw text` 和 `sample text` 由服务端 Java 进程按字体轮廓采样。多行文字用引号内的 `\n`，例如 `text "第一行\n第二行"`。若绘制中文等文字时提示缺少字形，请在服务端安装覆盖该文字的字体，并重启服务端，使 Java 的默认无衬线字体能找到相应字形。

### 逐粒子入场

`stagger` 设置图元内相邻粒子的出生间隔。`enter fade`、`enter grow` 和 `enter fade_grow` 分别让每颗粒子从出生起淡入、长大或同时播放两者。填入时长，单位为游戏刻，可追加 `ease <缓动>`。

```mcfunction
pdraw particle draw line as line from ~ ~1 ~ to ~4 ~1 ~ count 12 stagger 2 enter fade 8
```

直线上的粒子每隔两刻生成一颗，每颗用八刻淡入。用 `pdraw particle clear group line` 清理当前粒子并取消剩余入场。

### 编排命令

```mcfunction
pdraw particle draw circle as ring at ~ ~1 ~ radius 3 count 96 then spin 1 1 0 2
```

这条命令围绕倾斜轴旋转粒子组。`then` 中只有 `delay` 推进时间游标。查看[动作表](command-v2-design.md#33-动作与时间轴)、[已有组](command-v2-design.md#72-已有组)。

### 原地形变

`then morph slots` 在时间轴里把成员过渡到新的位置。槽位数写 `all` 时跟随组成员数，整组一起过渡；`count` 改成多少都不用同步改这里。默认槽位是世界坐标；加 `space local` 后槽位相对组轴心，换位置执行同一条命令时形状仍落在原地。

```mcfunction
pdraw particle draw text as hello at ~ ~2 ~ text "HELLO" size 2 count 4096 look style soft_dot size 0.08 then delay 20 then morph slots all "vec3(cos(u*2*PI)*3, sin(u*2*PI)*3, 0)" ticks 40 easing in_out_cubic loop 1 allocation angle space local
```

任意位置执行都会在文字中心排成圆环；不加 `space local` 时公式按绝对世界坐标解释。全部形变选项见[形变](command-v2-design.md#34-形变)。

### 文字变文字

`then morph target` 直接接一处点源：文字、图片、模型、已有组或命名点集。目标在形变开始时求值，不需要把目标坐标写成公式。

```mcfunction
pdraw particle draw text as hello at ~ ~2 ~ text "HELLO" size 2 count 512 look style soft_dot size 0.08 then delay 20 then morph target text "WORLD" size 2 ticks 40 easing in_out_cubic loop 1 space local
```

`space local` 让目标贴着当前组轴心，换位置执行同一条命令也能原地变形；`target group <组名>` 取另一组当前的位置快照。文字、图片与模型只改位置，需要逐槽位外观或 `dynamic` 时仍用 `slots`。

点集把采样结果存起来，多处复用：

```mcfunction
pdraw particle pointset define word_b text "WORLD" size 2 count 512
pdraw particle pointset transform word_b scale 1.5 rotate y 20 into word_b_tilt
pdraw particle pointset combine word_b_tilt merge word_b into word_b_pair
pdraw particle pointset filter word_b_pair "pos.x > 0" into word_b_right
pdraw particle pointset inspect word_b_right
```

点集存相对坐标，`at` 换到哪里都按消费方的位置落地；`pointset define` 的写法和形变目标相同，`group` 取该组相对自己轴心的形状。变换、合并、筛选与排序都会写成 `as` 指定的新点集，源点集不被修改；写成同名即原地更新。

同一个点集可以被三种消费者复用：

```mcfunction
pdraw particle draw pointset word_b_right at ~ ~2 ~ look color aqua
pdraw particle emitter word_ps sample pointset word_b_right life 20 rate 1
pdraw particle draw text as hello at ~ ~2 ~ text "HELLO" size 2 count 512 then morph target pointset word_b_right ticks 40 space local
```

删除用 `pointset delete <名称或模式>`。

线段查询按到闭线段的最短距离筛选点，包含半径边界和两个端点。两端重合时按球体筛选。坐标使用点集的局部空间。返回值为命中数量，并将从零开始的源点序号写入命令存储。保留原顺序和重合点，零命中会写入空列表。存储路径使用点号分隔的复合标签字段，点集保持原样。

```mcfunction
pdraw particle pointset query_segment chevron -2 0 0 2 0 0 radius 0.5 into storage demo:query hits
data get storage demo:query hits[0].index
```


### 自定义点集连续形变

把手写的三个点作为组的初始形状，然后让同一组粒子先排成竖线，20 刻后再变回原来的形状。

```mcfunction
pdraw particle pointset define chevron points 3 -1 0 0 0 1 0 1 0 0
pdraw particle group mark create at ~ ~2 ~
pdraw particle group mark append pointset chevron at ~ ~2 ~
pdraw particle group mark program then morph target points 3 0 0 0 0 1 0 0 2 0 space local ticks 20 then delay 20 then morph target pointset chevron space local ticks 20
```

两段各自分配落点。需要固定第几颗粒子去第几个点时，每段加 `allocation index`。

### 程序模板与组内控制流

重复出现的 `then` 动作可以存成带参数的程序模板，再用 `call` 展开；模板参数用 `{名称}` 占位，可出现在公式、文字、数字与点源名称里：

```mcfunction
pdraw particle program define wave with rx 5 then delay {rx} then morph target text "W" size 2 ticks 20
pdraw particle draw text as hello at ~ ~2 ~ text "HI" size 2 count 64 then call wave rx 8
pdraw particle program inspect wave
```

模板在服务端展开成线性指令，客户端不需要新协议。`then if <条件>` 按展开时的参数、成员数 `n` 与重复序号 `r` 选一支执行，`then repeat <次数> then … end` 最多 65,536 次：

```mcfunction
pdraw particle draw line as branch from ~ ~1 ~ to ~1 ~1 ~ count 8 then if n > 4 then repeat 2 then delay 2 end else then delay 4 end
```

控制流有界：展开后最多 65,536 条指令，`call` 最多嵌套 32 层；`dryrun` 会完整展开并校验但不创建组。模板按维度保存，用 `program list` 查看、`program delete <名称或模式>` 删除。

### 高清柔边圆点

`look texture particledrawing:builtin/soft_dot_hd` 使用 128×128 的内置柔边圆点，适合大尺寸光点和近景。整张贴图的粒子尺寸与 `look style soft_dot` 一致。

```mcfunction
pdraw particle draw dot at ~ ~2 ~ look texture particledrawing:builtin/soft_dot_hd size 1 life 80
```

### 复用原版粒子贴图

用 `look texture particle:minecraft:end_rod` 引用粒子贴图。`#N` 选固定帧，`@FPS` 设循环帧率。资源包只提供外观，运动由本模组控制。

在 `look texture ` 后按 Tab，可以看到内置贴图、服务端已注册的贴图，以及客户端当前启用的资源包提供的 `particle:` 粒子贴图和 `sheet:` 图集。也可以直接输入路径开头，例如 `end` 会提示 `particle:minecraft:end_rod`。在完整粒子名后输入 `#` 可列出有效帧号，输入 `@` 可选择常用帧率。切换资源包或按 F3+T 后会刷新本地候选。联机时，贴图能否显示取决于各玩家是否加载了对应资源。

### 预排动画图集

透明度按粒子当前帧实际采样的 UV 区域判定。立方体的 `uv_grid` 会检查各个面的裁剪区域。同一张图集可以同时包含透明和不透明的贴图，不透明区域仍可正常写入深度。

`look texture sheet:<命名空间>:<名称>` 从客户端资源包加载预排图集。将描述文件放在
`assets/<命名空间>/particle_sheets/<名称>.json`。例如下面的描述读取四列、两行的 320×180 贴图帧，
有效帧数为 8，按 30 fps 循环。PNG 按从左到右、从上到下排列，整图宽高都须是帧尺寸的整数倍。

```json
{"texture":"example:textures/particles/sequence.png","frame_width":320,"frame_height":180,"frames":8,"fps":30}
```

```mcfunction
pdraw particle draw dot at ~ ~2 ~ look texture sheet:example:sequence size_world 2 1.125 life 20
```

每张图集最多 256 帧和 16,777,216 像素。显示尺寸由 `size_world` 控制，可以在多个世界坐标放置。
每帧是粒子四边形的一张贴图，游戏深度会遮挡它。

图集可以引用客户端已有的原版方块贴图。例如在描述文件里使用 `minecraft:textures/block/cobblestone.png`，并将帧尺寸设为 16×16、帧数设为 1。搭配 `model particledrawing:builtin/cube` 时，立方体的每个面都显示完整的帧。

常规客户端发射器可以用 `look model particledrawing:builtin/cube uv_grid 5 5 5` 切分原模型的贴图。三个整数分别是立方体局部 X、Y、Z 的划分数，范围为 1 到 16。出生样本按 Z、Y、X 顺序递增，填完一组后从头取样。每颗粒子的六个面从相应位置取色，转动或移动也会携带原来的贴图。可与普通 `look uv` 叠加使用，网格继续划分该 UV 矩形。

一个图集也可以用 `textures` 数组依次引用 1 至 16 张等尺寸 PNG。加载时按顺序水平拼接，配合像素坐标 `look uv` 使用。同一图集中的不同纹理可共用实例批次。原有的 `texture` 仍用于单张图集，不可与数组同时声明。

## 发射器与模板

[带参数的模板](#带参数的模板) · [控制发射时间](#采样与发射窗口) · [画光带](#连续光带) · [做碰撞](#一面会回弹的粒子墙) · [贴花](#在液面投影贴花) · [GPU 弹道](#gpu-弹道)

下面五行依次演示启动、停发、爆发、清理和删除。想看粒子持续上升，先只运行第一行。

```mcfunction
pdraw particle emitter rising at ~ ~1 ~ move vec3(0,0.04,0) life 20 rate 1 start
pdraw particle stop rising
pdraw particle burst rising
pdraw particle clear emitter rising
pdraw particle delete emitter rising
```

| 操作 | 新粒子 | 已有粒子 | 配置 |
| --- | --- | --- | --- |
| `start` | 按配方发射 | 继续播放 | 保留 |
| `stop` | 停发根粒子 | 尾迹和事件继续 | 保留 |
| `burst` | 额外发射一轮 | 继续播放 | 保留 |
| `clear emitter` | 结束当前实例 | 清除 | 保留 |
| `delete emitter` | 停发 | 清除 | 删除 |

只声明 `emitter`、省略 `start` 和 `burst` 就能保存配方。重新完整声明同名配方，成功后会清除旧实例。各段可换顺序，例如 `emitter rising life 20 at ~ ~1 ~ start`。用 `dryrun` 检查语法和样本数。

### 自定义截面拖尾

单颗粒子向上运动，拉出扭转的 V 形带面。末端按路径长度裁到 6 格，粒子到期后带面再淡出 12 刻。

```mcfunction
pdraw particle emitter twist at ~ ~1 ~ sample count 1 move vec3(0,0.4,0) life 24 look size 0.32 glow additive trail 24 trail_profile open -1,0:0,1:1,0 trail_twist 180 trail_length 6 trail_head false trail_width 0.25 1 trail_color #22AAFF00 aqua trail_linger 12 burst
```

`closed` 会连接截面的首尾，适合三角管和星形管。要快速生成规则管，可直接设置 `trail_sides`。[拖尾参数](command-v2-design.md#32-外观-look)

`spawn` 默认写出生位置，`move` 默认写逐刻速度。用 `spawn set velocity …` 写出生速度，或用 `move set pos …` 直接控制逐刻位置。`let` 按声明顺序求值，公式中的 `u` 是采样参数，`t` 是运行毫秒，`age` 和 `life` 是刻数。带空格的公式用双引号括起。

配方公式用 `==` 或 `!=` 比较布尔值和数字时，`false` 按 `0` 比较，`true` 按 `1` 比较。例如 `filter "(pos.y > 0) != 0"` 只保留 Y 坐标大于零的候选点。

`both` 把同一公式用于出生和后续每刻。`both <公式>` 写位置，可继续接 `set <属性> <公式>`。静态 `look color` 可与 `both set color.a` 一起使用，给固定色的粒子做淡出。

```mcfunction
pdraw particle emitter drifting_line sample count 24 both "vec3(4*u,age*0.03,0)" set color.a "1-age/life" look color cyan life 40 rate all max all burst
```

### 用赋值块组织公式

在 `.mcfunction` 中用 `` 续行，把长公式分组。下面用 `let` 声明相位，`both` 设置环上的位置和随寿命变化的透明度。

```mcfunction
pdraw particle emitter fading_ring sample count 32 \
  let { angle = TAU * u; } \
  both { \
    pos = vec3(2 * cos(angle), 0, 2 * sin(angle)); \
    color.a = 1 - age / life; \
  } \
  look color cyan life 40 rate all max all burst
```

每个块可写多项 `目标 = 公式`，用分号分隔。只在出生写入的属性放进 `spawn { … }`，只在后续每刻写入的属性和粒子状态放进 `move { … }`。发射器变量的逐刻更新使用 `update { … }`。 [求值阶段与完整语法](command-v2-design.md#43-公式与求值阶段)

### 带参数的模板

定义时用 `param <名字> <缺省值>`，在公式等参数值里引用 `{名字}`。`use … as …` 后用 `arg <名字> <值>` 覆盖缺省值。下面实例沿用模板的采样数和位置公式，并把高度改为随年龄上升。

```mcfunction
pdraw particle template wave param height 1 sample count 24 both "vec3(4*u,{height},0)" life 40 rate all max all
pdraw particle use wave as blue_wave arg height "1 + age*0.03" look color blue burst
```

模板中的坐标和选择器在 `use` 时按当时的命令源解析。用 `without orbit`、`without look.trail` 等清除继承值。要在原有效果上修改参数，可用 `emitter edit <名字> …`。需要复用所有设置时可用 `template <名字> from emitter <发射器>` 保存快照。

旧数据包里的 `advanced emitter <名字> <操作>` 改为 `emitter <操作> <名字>`，`advanced group …` 改为 `group …`。列出发射器使用 `emitter list`。定义名与操作同名的发射器时，给名字加双引号。

一次性窗口的客户端发射器可以在启动时替换一组选中的粒子。比如在发射器声明末尾写 `start instanced replace group intact where "floor(seed.pos.y / 16) == 3"`。使用固定锚点和 `window 0 until 1 rate all max all`，客户端成功生成整批新粒子后会在同一个游戏刻移除原粒子。条件对原组的粒子求值。

对客户端发射器的现存粒子施加一次线段冲量时，可以使用

```
/pdraw particle emitter impulse group cottage_chips segment -2 0.5 4 -2 0.5 -4 radius 1.05 inner 0.08 speed 0.28 0.19 radial 0.086
```

线段使用各发射器的局部坐标，末端不计入。推力从内圈到外圈平滑衰减。两个 speed 数值是沿线基础速度和按粒子索引计算的随机增量，radial 是垂直于线段的外推系数。冲量累加到当前速度，后续由原配方的运动与阻尼继续推进。也可以将 group 及组名替换成一个发射器名。

### 采样与发射窗口

`sample count` 在 0 到 1 之间取参数，`sample range` 以指定步长取值，`sample grid` 以给定边界和步长取点。这三种采样按发射预算生成候选点，候选点总数可到 2,147,483,647。图片和 OBJ 可从工作目录的 `particleImages`、`particleMeshes` 读取，也可用 `resource` 引用数据包资源。图片、模型、文字等显式样本表最多 65,536 点。图片用 `pixel_spacing` 调整像素间距，独立的 `spacing` 控制按锚点移动距离发射。

`window 10 until 240` 在第 10 刻开始发射，第 240 刻停止。`window 10 for 1` 只在第 10 刻发射。`interval` 设按刻发射的间隔，`rate` 控制每次最多尝试的样本数。样本量大于 `max` 时满额等待空位。`burst` 遍历一轮采样，可以跨多刻。用 `rate all max all` 按采样数设置这两个值。

用点集驱动多股光带时，可先用 `pointset define <名> formula <点数> "<vec3 公式>"` 生成方向，再用 `sample pointset <名> repeat_each 16 strand 16` 给每个方向分配 16 个连续节点。粒子公式用 `seed.pos.x/y/z` 读取源方向，用 `mod(i, 16) / 15` 取得当前节点在带内的进度。

### 曲线采样

这条命令在锚点上方画出频率逐渐增加的波形。命令方块直接粘贴，聊天栏在开头加 `/`。

```mcfunction
pdraw particle emitter wave at ~ ~3 ~ sample curve "vec3((u-0.5)*16,2*sin(u*2*PI*(2+0.0005*t)),0)" adaptive max_gap 0.08 limit 2048 live duration 200 start
```

`u` 是从 0 到 1 的曲线参数，`t` 是发射器运行毫秒。默认在 `t=0` 采样一次；`live` 让每个在场的点按自己的 `u` 逐刻更新位置。用 `count 128` 可取固定数量的均匀参数点。自适应模式从最多 32 个初始区间开始，在区间内探测弯曲，优先细分估算距离最大且超过 `max_gap` 的区间。已有点始终保留原来的 `u`。

`limit` 限制整个效果累计采纳的采样点数。触顶时保留点并继续更新，残留间距可能大于 `max_gap`。初次采样触顶会反馈到命令输出，运行中触顶会记入日志。间距由有限探测估算，公式中极窄的弯曲仍可能落在探测点之间。

`duration 200` 从启动计时，所有点共用截止刻，包括后补的点。曲线点的寿命等于出生时距截止刻的剩余游戏刻。其他配置项见[命令参考](command-v2-design.md#42-锚点与采样)。

### 分组修改现存粒子

```mcfunction
pdraw particle emitter sparks sample count 32 with group scene with group warm move vec3(0,0.05,0) start
pdraw particle emitter motion group scene set velocity vec3(0,0.2,0) where "age > 10"
```

同一个发射器可加入多个分组。第二条只改变当时已经出生且满足条件的粒子。用 `motion group scene reset` 恢复发射器当前的运动公式，也可用 `remove_selected group scene where "age > 10"` 删除命中的粒子。详见[原地修改](command-v2-design.md#71-配方配置和原地修改)。

### 连续光带

`strand <每条样本数>` 按样本顺序把相邻点接成光带。总样本数
必须能被每条样本数整除，`strand 0` 恢复独立粒子。每条光带按相邻采样点逐帧更新位置、
宽度和颜色。纹理沿宽度采样中心截面，`style soft_dot` 提供柔边。滤掉或删除中间样本时，
光带在缺口处断开。

可用普通 `burst` 绘制光带。`look` 中的 `glow additive`、`glow normal` 和 `glow none` 分别表示全亮加法混合、全亮普通 Over 混合和接收方块光与天空光的 Over 混合。要投光再显式写 `light`。

显式指定 `burst instanced` 的 `emitter ... strand` 需要满足实例化条件，其中包括 `glow additive`。GPU 在渲染帧中插值端点、按相机方向展开带面，位置、颜色和状态公式仍每刻在 CPU 求值。[组合绘制](composed-drawing.md)里的 `render ribbon` 逐条自动选择模式，因此可以在同一个 `compose` 中混用三种 `glow`。

```mcfunction
pdraw particle emitter band at ~ ~2 ~ sample count 8 spawn vec3(u*3,0,0) strand 8 life 60 burst
```

`strand <每条样本数> edge_pairs` 让样本按左、右成对指定带面顶点。每条至少有两对。`strand all` 把全部样本组成一条带。贴图从第一对铺到最后一对，也可以给带面设置折射和泛光。下面用四个顶点创建一个折射面。

```mcfunction
pdraw particle emitter pane at ~ ~1 ~ sample count 4 spawn vec3(mod(i,2),floor(i/2),0) strand all edge_pairs look glow normal distortion 8 dispersion 0.4 life 80 burst
```

### 一面会回弹的粒子墙

面朝南（+Z），在前方留出 25 格空地。第一条命令用 400 列、250 行生成十万颗粒子。每颗粒子沿 Z 轴运动，偏离墙面时受到指向原位的力。

```mcfunction
pdraw particle emitter wave at ~ ~7 ~20 sample grid from -10 -6 0 to 9.95 6.45 0 step 0.05 spawn set scale 0.28 move set velocity.z "0.8*velocity.z-0.03*pos.z" look color aqua glow normal life -1 rate all max all window 0 until 1 start instanced
```

再执行下面的命令，墙面中间的粒子会沿 +Z 方向移开再回弹。可以在回弹途中重复执行。线段坐标相对各自的发射器锚点。平头柱包含起始面，不含末面。半径 1 格内全强，向外平滑减弱到 6 格处为零。`radial 0` 只沿 Z 轴施力。命令方块与函数文件可沿用这条命令。模组里调用 [`select().local().once(...)`](api-reference.md#区域作用)。

```mcfunction
pdraw particle emitter impulse wave segment 0 0 -2 0 0 2 radius 6 inner 1 speed 1.2 0.35 radial 0
```

还可以在墙面运动时给前五万颗粒子改色。第一条保存修改规则，第二条执行一次。再执行一次第二条就恢复原色。这样修改 RGB 分量后仍可批量绘制。

```mcfunction
pdraw particle emitter edit wave with change color.b "1 - color.b"
pdraw particle emitter apply wave where "i < 50000"
```

让前 100 颗粒子呼吸般缩放并改变红色分量。运动覆盖会替换原有公式，因此第一条也写入墙面的回弹速度。稍后执行第二条恢复原运动规则。没有再赋值的外观会保留最后一个值。

```mcfunction
pdraw particle emitter motion wave set velocity.z "0.8*velocity.z-0.03*pos.z" set scale "0.28+0.07*sin(time.s*2)" set color.r "0.5+0.4*cos(time.s*2)" where "i < 100"
pdraw particle emitter motion wave reset where "i < 100"
```

让前 100 颗半透明。每两行组成一次编辑，分开执行两组就能看到透明度恢复。其余粒子可以继续直写。

```mcfunction
pdraw particle emitter edit wave with change color.a "0.5"
pdraw particle emitter apply wave where "i < 100"

pdraw particle emitter edit wave with change color.a "1"
pdraw particle emitter apply wave where "i < 100"
```

`window 0 until 1` 只在第一刻发射。`life -1` 让粒子持续运动，结束时用 `/pdraw particle delete emitter wave` 清理。完整显示需要客户端至少还有十万个粒子空位，距离裁剪也会影响画面。旧渲染管线可先用更大的 `step` 减少采样点。参见[大批量实例绘制](known-issues.md#大批量实例绘制)。

### 查看配方绘制状态

独立安装模组后，在聊天栏输入 `/pdperf on`。再运行上面的粒子墙和半透明修改，输入 `/pdperf` 查看本机结果。这些客户端命令无需管理员权限。创建、修改和检查服务端发射器仍需相应权限。

| 命令 | 用途 |
| --- | --- |
| `/pdperf on` | 开始采集当前关卡。已经播放的来源从此刻开始记录 |
| `/pdperf` 或 `/pdperf show` | 查看前五个来源的绘制状态和最近一次变化 |
| `/pdperf show <ID>` | 按来源 UUID 或前缀筛选。用 Tab 补全，或用 `/pdraw particle emitter inspect wave` 查看发射器的活动实例 ID |
| `/pdperf history [ID]` | 查看最近八条变化，包含已经停止的来源 |
| `/pdperf off` | 停止采集并清空记录。退出世界或切换关卡后也会关闭 |

全墙可见且没有距离裁剪时，前 100 颗变成半透明后，应该看到 99,900 颗直写、100 颗桥接，实例提交共 100,000 颗。`alpha` 指向 `color.a`。需要透明度时可保留效果。把透明度改回 1 后，先完成插值，再出现 `rejoin`。

- **直写**直接使用配方的两端数据。**桥接**由单颗粒子对象处理外观，仍可合批提交。两者之和只统计该来源已经入场的成员，排除子发射、独立尾迹与 GPU 预留。
- **实例提交**来自客户端最近一次绘制，附采样刻。普通绘制、强制旧管线或还没采到当前状态时显示“未采集”。背向墙面时，`culled` 表示跳过了视锥外的直写页，`lod` 表示按距离筛选，两者都保留模拟。
- **模拟路数**包含主线程。即使只为一颗粒子设置持续运动覆盖，整组也会改用单路模拟，直写仍可继续。一次修改用 `apply`。需要持续覆盖时用 `motion`，结束后用 `motion reset` 恢复原运动。

### GPU 弹道

`burst gpu` 在 GPU 上计算固定锚点、有限寿命的弹道。下面让一颗粒子以固定速度向上发射，再按恒定加速度落下。

```mcfunction
pdraw particle emitter falling_dot at ~ ~2 ~ sample count 1 spawn set velocity vec3(0,0.1,0) move set acceleration.y -0.006 look glow additive life 32 burst gpu
```

逐刻表达式、热更新和连续带面可选 `burst instanced`。查看[执行模式](command-v2-design.md#44-运行参数与动作)。

### 服务端同步

`start synced` 和 `burst synced` 在服务端模拟，适合需要向玩家同步同一段世界输入与状态的效果。每个同步实例沿用同步配方的约束，每个同步源的 `rate` 和 `max` 最多 256，全服最多同时运行 8192 个同步源。

### 在液面投影贴花

在创造模式下悬停于水面上方一格，依次执行下面两条命令。第一条保存淡蓝色贴花，第二条从玩家头顶发射一颗粒子。粒子落在液面时会在接触处画出半径 0.4 格的光斑，落在岸上时不会生成贴花。

```mcfunction
pdraw particle emitter mark sample count 1 look style soft_dot color aqua glow additive life 16
pdraw particle emitter drop at ~ ~3 ~ sample count 1 spawn set velocity vec3(0,-0.38,0) life 30 collide both with on contact mark surface liquid decal 0.4 remove_parent stop_propagation burst
```

`collide both` 检测方块和液体，`surface liquid` 让这条规则只响应液体。`remove_parent` 移除雨滴。`stop_propagation` 让这次接触跳过后面的规则。如果还要叠加溅射，可以省略它。要区分水和岩浆，见[接触规则和材质匹配](command-v2-design.md#71-配方配置和原地修改)。

### 读取场景的粒子外观

`look depth_fade <0..16>` 按深度距离淡出。`look distortion <0..32>` 在支持的平台使用场景折射。`look soft <0..4>` 按附近方块表面淡出。各平台限制见 [已知限制](known-issues.md)。

普通排序路径按相机深度从后往前处理 `glow normal` 和 `glow none`。贴图、粒子 Alpha 与深度淡出共同决定片元覆盖率，低至 0.001 才剔除。全亮粒子的 `rgb()` 公式色与 `look color` 十六进制值使用相同的显示 RGB 数值，之后仍会受世界雾影响。

`look emission <0..8>` 控制 PD 泛光的强度。省略 `bloom` 与指定 `bloom auto` 等效。开启光影后，默认让光影包处理普通粒子的泛光。下面三颗粒子依次使用自动选择、光影包、PD 自带泛光。

```mcfunction
pdraw particle draw dot at ~-1 ~2 ~ look color aqua emission 1.6 bloom auto size 0.54 life 100
pdraw particle draw dot at ~ ~2 ~ look color aqua emission 1.6 bloom native size 0.54 life 100
pdraw particle draw dot at ~1 ~2 ~ look color aqua emission 1.6 bloom custom size 0.54 life 100
```

原生模式下，光晕范围和亮度取决于光影包，`emission` 数值不会乘到粒子颜色上。没有光影包时只绘制粒子本体。需要可调强度时选 `custom`。完整规则见[泛光方式](shader-compatibility.md#泛光方式)。

使用 PD 泛光时，不透明深度会挡住后方的发光源，半透明普通层按覆盖率衰减后方的发光。普通发光表面重叠时按 Over 混合，`glow additive` 则把可见发光量相加。

`look through_blocks` 让方块后方的粒子透过遮挡显示。`look through_blocks false` 恢复深度遮挡。开启时跳过 `soft` 与 `depth_fade`，配方碰撞仍按 `collide` 计算。

```mcfunction
pdraw particle draw dot at ~ ~2 ~ look through_blocks glow normal size 0.4 life 100
```

### 世界输入、碰撞和事件

`collide …` 设置碰撞类别及反弹、摩擦。`subemit …` 可配置死亡后释放的子粒子。`with environment …` 和 `with probe …` 为公式提供世界输入，`with on …` 可在出生、碰撞或死亡时运行子配方。查看[高级配置](command-v2-design.md#71-配方配置和原地修改)。

## 素材放在哪里

| 用途 | 文件位置 | 命令参数 |
| --- | --- | --- |
| 服务端读取图片像素生成点 | 数据包 `data/pd_demo/particle_images/mask.png`，或服务端工作目录 `particleImages/mask.png` | `sample image resource pd_demo:particle_images/mask.png` 或 `sample image file mask.png` |
| 服务端从 OBJ 表面取点 | 数据包 `data/pd_demo/particle_meshes/shape.obj`，或工作目录 `particleMeshes/shape.obj` | `sample mesh resource pd_demo:particle_meshes/shape.obj count 256` 或 `sample mesh file shape.obj count 256` |
| 渲染粒子的图片 | 客户端资源包、游戏已有粒子贴图，或 API 登记的 PNG | `look texture particle:minecraft:end_rod` 或[预排动画图集](#预排动画图集) |
| 直接播放已有分镜 | 游戏或服务端工作目录 `animations/<名称>.pdrawc` | `pdraw animation play <名称> [位置]` |

图片和模型的资源 ID 是 `data/<命名空间>/` 后的完整路径，含扩展名。文本与公式可直接写入函数。只需柔边点或条带时，用 `look style soft_dot` 或 `look style line`。关于客户端资源和服务器分发，见[贴图登记与下发](guide-particles.md#贴图登记与下发)。

## 力场

力场为同维度配方提供 `field.acceleration.x`、`field.acceleration.y`、`field.acceleration.z`。配方在 `move` 中显式读取这些加速度。下列两条命令创建向 +X 吹的风和受风影响的粒子。

```mcfunction
pdraw particle field wind "pd_demo:wind" 6 0.02 1,0,0
pdraw particle emitter pd_demo:wind_dots at ~ ~1 ~ sample count 8 move set acceleration.x field.acceleration.x look style soft_dot size 0.12 life 40 rate 8 burst
```

力场类型为 `wind`、`vortex`、`attract`、`turbulence`，参数为名称、影响半径（0.05..128 格）和强度（-4..4）。`wind`、`vortex` 另需逗号分隔的三轴方向。`attract` 正值吸引、负值排斥。创建时以命令位置为中心。可用 `pdraw particle field anchor "pd_demo:wind" fixed ~ ~1 ~` 改到指定坐标，或用 `anchor "pd_demo:wind" entity @s` 跟随实体。名称含冒号时，配置及改锚命令用双引号。用 `field list` 检查，用 `pdraw particle field remove pd_demo:wind` 清除。

## 按名字批量清理

`*` 匹配零个或多个字符，`?` 匹配一个字符。模式匹配整个名字并区分大小写，`.`、`:` 等字符按字面比较。一条命令只在指定类型、当前维度内操作。`unbind` 只操作执行命令的实体。带通配符的命令返回匹配数量，未匹配时返回 0。

| 命令 | 效果 |
| --- | --- |
| `/pdraw particle delete group anon:*` | 清理所有匿名组及其待出生任务 |
| `/pdraw particle clear group demo_?` | 清理匹配的粒子组，显式命名的组保留名字和初始轴心 |
| `/pdraw particle stop trail_*` | 停止匹配发射器的新粒子，已有粒子自然消散 |
| `/pdraw particle clear emitter trail_*` | 清除匹配发射器的实例和粒子，保留配方 |
| `/pdraw particle delete emitter trail_*` | 清除匹配发射器及其配方 |
| `/pdraw particle delete template demo_*` | 删除匹配模板 |
| `/pdraw particle unbind aura_*` | 解除当前执行实体上匹配的绑定 |
| `/pdraw particle field remove example:wind_*` | 删除匹配完整资源 ID 的力场 |

互相引用的发射器可在同一次删除中一起移除。若有未选中的发射器仍引用其中某个锚点，整次删除失败。`delete group *` 会删除当前维度中命令创建的所有组。

## 实体绑定与事件

用 `execute as <选择器>` 让实体执行 `pdraw particle bind <名称>`。每个实体维护自己的命名绑定。可以单独使用 `emit <模板>` 让发射器随实体移动，单独使用 `on <事件> burst <模板>` 在事件的位置爆发，或把两者写进同一个绑定。多个绑定可同时挂在一个实体上。

- `impact` 取投射物撞到实体或方块的碰撞点。 `death` 取生物死亡时的位置。其他模组可通过 API 提供自定义的命名空间事件。
- 事件默认只执行一次。加 `each` 可重复触发，加 `stop` 同时停掉**当前绑定**的持续发射。两者一起使用时写 `each stop`。
- 重复绑定同名配置会保留原配置。使用 `pdraw particle unbind <名称>` 解除绑定；已有粒子走完寿命。实体离开关卡也会自动解除绑定。

### 多箭矢拖尾与命中

这个例子用距离发射生成每支箭的拖尾，并在首次碰撞时爆发和停发。穿透箭的后续碰撞不会再次爆发。

先用聊天命令或脉冲命令方块执行以下三条，各执行一次。聊天栏命令需要加 `/`。发射器模板存在于当前维度的内存中，重启后需重新定义。两个模板都要用有限的粒子寿命，拖尾用 `spacing` 沿飞行距离取样，命中模板用 `burst` 的按刻发射参数。

```mcfunction
scoreboard objectives add pd_arrow_fx dummy
pdraw particle template arrow_trail sample count 1 look style soft_dot color aqua size 0.10 glow normal life 9 max 160 spacing 0.20
pdraw particle template arrow_impact sample count 16 spawn set velocity vec3(0.14*cos(2*PI*u),0.09,0.14*sin(2*PI*u)) move set acceleration.y -0.016 look style soft_dot color gold size 0.15 glow normal life 12 rate 16
```

让重复方块的箭头指向连锁方块。两个方块都设为无条件、始终活动。

| 顺序 | 方块 | 命令 |
| --- | --- | --- |
| 1 | 重复 | `execute as @e[type=minecraft:arrow,distance=..64,tag=!pd_arrow_fx_done,nbt={inGround:0b}] at @s store success score @s pd_arrow_fx run pdraw particle bind arrow_fx emit arrow_trail on impact burst arrow_impact stop` |
| 2 | 连锁 | `tag @e[type=minecraft:arrow,tag=!pd_arrow_fx_done,scores={pd_arrow_fx=1}] add pd_arrow_fx_done` |

记分板按每支箭保存绑定是否成功。第二块只给成功绑定的箭打标，减少重复扫描的工作。选择器覆盖附近所有普通箭，包括生物或发射器射出的箭。光灵箭可为 `minecraft:spectral_arrow` 加一组同样的方块。若只想处理地图脚本生成的箭，在第一块的选择器中追加自定义来源标签。对于脚本生成且可能同刻命中的投射物，生成后应立即执行绑定命令。每刻扫描只能捕获执行时仍存在且可选中的箭。

## 帮助

`/pdraw` 或 `/pdraw help quickstart` 打开第一次绘图教程。`/pdraw help` 打开目录，`/pdraw help cmd draw` 或 `/pdraw help cmd emitter` 打开单条命令说明，`/pdraw help examples` 打开示例。使用 Tab 查看当前位置支持的段和已有对象。`/pdraw particle field` 保留原来的程序化粒子场入口。

在参数后留一个空格，按 Tab 即可查看下一段。选择器内可继续补全，例如 `@e[ty`。`without look.` 会列出可清除的外观字段。`sample image file` 和 `sample mesh file` 补全服务端素材路径，`resource` 补全数据包中常用目录下的资源 ID，例如 `particle_images/` 和 `particle_meshes/`。有空格的素材路径需要双引号；粒子组等命名对象只接受字母、数字、下划线、点、冒号和连字符。

## 自由镜头 /pdraw camera

设置玩家镜头的位置、朝向和视场角。客户端逐渲染帧向目标插值。命令必须由玩家执行（数据包里用 `execute as @p run`）。

```mcfunction
# 位置 + 朝向：MC 玩家视角口径，0 为 +Z，90 为 -X；pitch 正为俯视
execute as @p run pdraw camera pos 0 152 22 0 5 70 12

# 位置 + 注视点：自动反算偏航/俯仰角
execute as @p run pdraw camera look 0 152 22 0 154 0 70 12

# 恢复玩家视角
execute as @p run pdraw camera stop
```

`pos`/`look` 的末尾两个可选参数是 FOV（1..179，默认 70）与平滑速率（0..60，默认 12，0 表示直接跳到目标）。
客户端同时覆盖镜头的位置、朝向和 FOV。

## 通用运行时

需要实例身份、成员增删、所有者、世界查询、事件、条件守卫、快照恢复等通用能力时见[原子运行时](atomic-runtime.md)。


## 组合绘制

用[组合绘制](composed-drawing.md)的局部坐标、重复组和路径附着来组织多条光带或刻度。可用 `draw curve` 按公式定义曲线，也可用 `draw path from … to …` 绘制导轨区段。

## 区块发射器

用[区块发射器](emitter-block.md)的 `init` 设置出生参数，用 `state` 和 `tick` 保存并更新每刻状态，用 `frame` 计算每帧位置、颜色和缩放。原有的平铺发射器语法也可以继续使用。
