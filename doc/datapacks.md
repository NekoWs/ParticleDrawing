# 编写 ParticleDrawing 数据包

数据包把 `/pdraw` 和原版命令组织成可重复调用的函数。服务器和客户端都要安装与 Minecraft 版本匹配的 ParticleDrawing。安装方式见[快速开始](getting-started.md)。

## 从空目录建包

启动函数在执行点上方画一个青色圆环，持续 80 游戏刻。重播会替换旧环，停止函数可以提前删除它。

建目录前先看游戏版本。函数 ID 始终是 `pd_demo:ring/start` 和 `pd_demo:ring/stop`。

| Minecraft | 函数目录和加载标签 | 函数内的命令 | `pack.mcmeta` 字段 |
| --- | --- | --- | --- |
| 1.20 至 1.20.2 | `functions/`、`tags/functions/` | 直接写 `pdraw …` | `pack_format` |
| 1.20.3 至 1.20.6 | `functions/`、`tags/functions/` | 可用 `return run pdraw …` | `pack_format` |
| 1.21 至 1.21.8 | `function/`、`tags/function/` | 可用 `return run pdraw …` | `pack_format` |
| 1.21.9 及之后 | `function/`、`tags/function/` | 可用 `return run pdraw …` | `min_format`、`max_format` |

下面以 1.21 起的目录为例。

```text
pd_demo/
├── pack.mcmeta
└── data/
    └── pd_demo/
        └── function/
            └── ring/
                ├── start.mcfunction
                └── stop.mcfunction
```

将 `pd_demo` 文件夹放进世界的 `datapacks/`。单人存档通常在 `saves/<世界名>/datapacks/`，独立服务器使用其 `level-name` 对应的世界目录。打包成 ZIP 时让 `pack.mcmeta` 和 `data/` 直接位于压缩包根目录。文件保存为 UTF-8。

例如在 1.20.1，启动文件放在 `data/pd_demo/functions/ring/start.mcfunction`，加载标签放在 `data/minecraft/tags/functions/load.json`。

### 填写 `pack.mcmeta`

**Minecraft 26.4**

```json
{"pack":{"description":"ParticleDrawing ring","min_format":[129,0],"max_format":[129,0]}}
```

**Minecraft 26.3**

```json
{"pack":{"description":"ParticleDrawing ring","min_format":[121,0],"max_format":[121,0]}}
```

**Minecraft 26.2**

```json
{"pack":{"description":"ParticleDrawing ring","min_format":[107,1],"max_format":[107,1]}}
```

**Minecraft 1.20 至 1.21.8**，这里用 1.21 的 `48` 举例。

```json
{"pack":{"description":"ParticleDrawing ring","pack_format":48}}
```

按下面的版本表填写 `pack_format`。从 1.21.9 起，使用上面 26.x 示例的 `min_format` 和 `max_format`，两处都填写目标版本的数组。

| Minecraft | 数据包格式 | 资源包格式 |
| --- | --- | --- |
| 1.20、1.20.1 | `15` | `15` |
| 1.20.2 | `18` | `18` |
| 1.20.3、1.20.4 | `26` | `22` |
| 1.20.5、1.20.6 | `41` | `32` |
| 1.21、1.21.1 | `48` | `34` |
| 1.21.2、1.21.3 | `57` | `42` |
| 1.21.4 | `61` | `46` |
| 1.21.5 | `71` | `55` |
| 1.21.6 | `80` | `63` |
| 1.21.7、1.21.8 | `81` | `64` |
| 1.21.9、1.21.10 | `[88,0]` | `[69,0]` |
| 1.21.11 | `[94,1]` | `[75,0]` |
| 26.2 | `[107,1]` | `[88,0]` |
| 26.3 | `[121,0]` | `[97,1]` |
| 26.4 | `[129,0]` | `[104,0]` |

<details>
<summary>如何核对格式编号</summary>

在对应版本游戏 JAR 的 `version.json` 中查看 `pack_version.data` 和 `pack_version.resource`。参阅 [Minecraft 26.4](https://www.minecraft.net/en-us/article/minecraft-java-edition-26-4)、[Minecraft 26.3](https://www.minecraft.net/en-us/article/minecraft-java-edition-26-3)、[Minecraft 26.2](https://www.minecraft.net/en-us/article/minecraft-java-edition-26-2)、[Minecraft 1.21](https://www.minecraft.net/en-us/article/minecraft-java-edition-1-21) 和 [新版包元数据说明](https://www.minecraft.net/en-us/article/minecraft-java-edition-1-21-9)。

</details>

### 编写启动和停止函数

**`data/pd_demo/function/ring/start.mcfunction`**

```mcfunction
return run pdraw particle draw circle as pd_demo:ring at ~ ~1 ~ radius 1.5 count 32 look color aqua style soft_dot size 0.12 life 80
```

**`data/pd_demo/function/ring/stop.mcfunction`**

```mcfunction
return run pdraw particle delete group pd_demo:ring
```

函数内省略开头的 `/`，注释另起一行并以 `#` 开头。按版本选择写法。

- **1.20 至 1.20.2** 去掉上面两行开头的 `return run `，直接以 `pdraw` 开头。需要记录粒子数量时，在函数内直接对 `pdraw` 使用 `execute store result`，见下例。
- 从 [1.20.2](https://www.minecraft.net/en-us/article/minecraft-java-edition-1-20-2) 起可用行末反斜杠 `\` 续行和函数宏。1.20、1.20.1 的每条命令要写在一行内。
- 从 [1.20.3](https://www.minecraft.net/en-us/article/minecraft-java-edition-1-20-3) 起使用上面的 `return run`，结束函数并把命令结果交给调用者。

## 加载和验收

在可执行管理命令的聊天栏运行下列命令。专用服务器控制台省略开头的 `/`。服务器的 `function-permission-level` 至少为 `2`，使加载函数和计划执行的函数有权限调用 `pdraw particle`。修改服务器属性后重启服务器。

```text
/reload
/datapack list enabled
/function pd_demo:ring/start
/pdraw particle group pd_demo:ring status
/function pd_demo:ring/stop
```

`/datapack list enabled` 应包含该包。启动后，执行点上方一格应出现由 32 颗粒子组成的圆环。在 80 刻内执行停止函数，圆环和组名应立即移除。两条 `pdraw` 命令的结果分别为 32 和 1。组不存在时再次删除会返回 0。需要可重复执行的清空入口时，可对专属前缀使用通配模式并按匹配数量处理返回值。改完文件后执行 `/reload`。函数识别失败时，查看 `logs/latest.log` 中的函数 ID、行号及命令错误。

验证语法、容量和采样时，直接执行 `pdraw particle draw … dryrun`，省略函数里的 `return run`。校验成功返回 1 并回显预计数量。要把实际粒子数记入记分板，先创建目标 `/scoreboard objectives add pd_demo_test dummy`。

**1.20 至 1.20.2** 将启动函数内容换成下面一行，执行 `/function pd_demo:ring/start` 后用 `/scoreboard players get #ring pd_demo_test` 读取结果。

```mcfunction
execute store result score #ring pd_demo_test run pdraw particle draw circle as pd_demo:ring at ~ ~1 ~ radius 1.5 count 32 look color aqua style soft_dot size 0.12 life 80
```

**1.20.3 及以上** 保留启动函数里的 `return run`，在聊天栏执行下面两行。

```text
/execute store result score #ring pd_demo_test run function pd_demo:ring/start
/scoreboard players get #ring pd_demo_test
```

## 排查函数失败

1. `/reload` 后找不到函数时，先查服务端 `logs/latest.log`。Minecraft 会记录加载失败的函数 ID、行号和解析错误。
2. 函数可运行但结果为 `0` 时，按执行时间在同一份日志搜索 `[PD-command]`，或用回显里的错误 ID 查找。日志会给出拒绝原因和实际执行的命令文本。相同命令和原因在 5 秒内重复时，共用一条日志和同一个 ID。
3. 从日志复制出错的 `pdraw` 行，在原来的维度和执行位置单独重跑。适用时在末尾加 `dryrun`，先校验配置。函数已运行但没有效果时，命名组可用 `/pdraw particle group <组名> status` 查延迟动作错误。客户端实时公式出错时，在客户端日志查 `[PD-diag:program.`。

例如，用下面这行复现配方命名冲突。错误会指出 `gain` 同时由 `variable` 和 `state` 声明。把其中一项改名，并同步改掉引用它的公式。

```text
/pdraw particle emitter debug_example with variable gain 1 with state gain 0 dryrun
```

1.20.3 起，从聊天栏可用 `/execute store result score #effect <目标> run function <函数 ID>` 读取结果。函数内用 `return run` 传递底层结果。通配操作零匹配也会返回 `0`，有无错误可结合日志和命令回显区分。

## 执行上下文

| 目标 | 调用方式 |
| --- | --- |
| 在玩家当前位置与朝向执行 | `/execute as <玩家选择器> at @s run function pd_demo:ring/start` |
| 在固定地点执行 | `/execute in minecraft:overworld positioned 0.5 70 0.5 run function pd_demo:ring/start` |
| 以实体身份绑定效果 | `execute as <单实体或实体选择器> at @s run pdraw particle bind …` |

`as` 设置 `@s`，`at` 同时设置位置、朝向和维度。`~` 相对当前位置，`^` 相对朝向。命令的绝对位置沿用 Minecraft 的坐标解析规则。清理也要在创建对象的维度执行。

`schedule function pd_demo:ring/start 20t` 到时使用服务器的命令上下文。要复现固定位置，在计划调用的函数里写 `execute in … positioned …`。要跟随特定玩家或实体，在调用时重新选中目标并用 `at @s`。希望同一批粒子按时间做动作时，可在绘制命令的 `then` 链里写 `delay`。

## 复用与管理

- 多步效果可拆成 `start`、`stop` 和子函数。函数 ID 使用 `命名空间:路径`，粒子组、发射器和模板分别使用带项目专属前缀的运行时名称。命名对象按维度查找，同维度用同一个名字重播会覆盖。需要同维度并发时，为命名对象分配不同的名称，或用无 `as` 的匿名组做一次性绘制。
- 1.20.2 起，在 `.mcfunction` 中用行末的空格和反斜杠 `\` 续写长命令。把中间量放进 `let { … }`，把出生和逐刻共用的公式放进 `both { … }`，每行写一项赋值。块内可用 `/* … */` 注释。 [发射器赋值块](particle-commands.md#用赋值块组织公式)
- 多个发射器共用几何或寿命包络时，把声明提取成带 `param` 的发射器模板，并在各实例的 `use` 中填写 `arg`。跨原版命令与模组命令传参时，1.20.2 起可以使用 Minecraft 的函数宏 `$` 行和 `$(参数)`。 [发射器模板](particle-commands.md#带参数的模板)
- 要在加载时登记模板，把初始化函数注册到 `data/minecraft/tags/function/load.json`，内容形如 `{"values":["pd_demo:setup"]}`。加载函数在服务器启动和 `/reload` 时运行。需要多维度各自使用的模板，在初始化时分别 `execute in`，或在该维度的启动函数先登记。
- 要在实体放置方块时触发函数，注册到 `data/particledrawing/tags/function/block_place.json`。执行位置是放置格中心。 [放置函数](atomic-runtime.md#45-事件与守卫)
- `data/minecraft/tags/function/tick.json` 可以登记逐刻扫描或控制函数。每刻重放完整声明会不断替换同名效果，持续效果可用一次 `start`、实体绑定或游戏事件驱动。计划调用可用 `schedule clear <函数 ID>` 撤销。
- `stop <发射器>` 停止发射，使现有粒子按寿命退场。`clear emitter <名称>` 立即清理粒子但保留配置。`delete emitter <名称>` 连配置一起删除。`delete group <名称>` 清除粒子、编排和待出生任务。关卡卸载或停服会清理关卡内命名对象。需要存档恢复的效果可使用[原子运行时](atomic-runtime.md#6-持久化)。
- 采样素材由服务端读取。例如 `data/pd_demo/particle_images/mask.png` 用 `sample image resource pd_demo:particle_images/mask.png`，OBJ 放在 `data/pd_demo/particle_meshes/`。渲染贴图走客户端资源包，或使用 `style soft_dot` 等内置外观。资源路径和贴图写法见[粒子命令](particle-commands.md#素材放在哪里)。

## 继续查阅

- 按功能找命令和短示例。 [粒子命令](particle-commands.md)
- 查完整语法、可选段、默认值、返回值和旧语法迁移。 [命令参考](command-v2-design.md)
- 用 Kotlin 或 Java 实现同类效果。 [API 接入](getting-started.md#在模组中调用-api) · [API 参考](api-reference.md)
