# 原子运行时（`/pdraw runtime`）

只需要定时生成粒子，用[发射器](particle-commands.md#发射器与模板)。如果每个方块都要单独跟踪，方块消失时还要移除对应粒子，就用运行时管理这些成员。

从[方块表面示例](#9-为方块表面生成粒子)开始，或直接查[命令](#4-命令参考)、[存档恢复](#6-持久化)和 [Kotlin API](#8-api)。

## 1. 定位

以一片方块上的粒子为例。

| 对象 | 在这个例子中 | 修改时会怎样 |
| --- | --- | --- |
| 定义 | 一套可复用的配方绑定 | 修改产生新版本，运行中的实例仍用原绑定快照 |
| 实例 | 在一个维度里运行的一次效果 | UUID 不复用，改名只改变维度内的别名 |
| 成员 | 一个要独立跟踪的方块 | 用稳定的键识别，删除时只清理它自己的粒子 |
| 样本 | 方块表面的一个采样点 | 同一成员可以提供多个点，它们随成员一起移除 |

查询、事件和条件守卫只读取世界。比如移除成员会清掉它的粒子，方块本身不受影响。

<details>
<summary>展开看对象之间的关系</summary>

```text
定义(Definition) + 来源集合(MemberSource) -> 实例(Instance)
    -> keyed 成员(Member) -> 样本(Sample) -> 既有配方来源(ParticleSources)
所有者(OwnerRef) -> 锚点(AnchorSpec) -> 世界坐标帧(Frame)
世界查询 / 事件 / 条件守卫 -> 实例或成员退休
定义仓库 / 快照 / 对账 -> 单服重启与区块/维度生命周期恢复
每维度调度 / 预算 / LOD / 指标 / 可见性 -> 规模与运维
```

</details>

## 2. 能力与实现位置

<details>
<summary>维护运行时或排查实现时，展开查找对应的类和命令</summary>

核心逻辑在 `shared/core/.../runtime/`，游戏接线在 `platforms/neoforge-common/.../core/runtime/`。命令见 `command/runtime/RuntimeCommands.kt`，API 见 `api/ParticleRuntime.kt`。

| 能力 | 实现 | 命令/API |
| --- | --- | --- |
| CP-01 实例注册表 | `runtime/InstanceRegistry`、`core/runtime/RuntimeInstances` | `instance list/inspect/rename/stop/remove`、`ParticleRuntime.instances/instance`、`RuntimeInstanceHandle.details` |
| CP-02 所有者绑定 | `runtime/OwnerRef`、`BlockMatcher`、`OwnerPolicy` | `owner entity/block/region/custom`、`guard`/`policy` |
| CP-03 锚点提供者 | `runtime/AnchorSpec`、`Frame`、`RuntimeWorlds.resolveAnchor` | `at <坐标>`、`owner`、`instance.inspect` |
| CP-04 keyed 成员集 | `runtime/KeyedMemberSet`、`MemberRecord` | `instance members/member add/member remove` |
| CP-05 定义绑定器 | `runtime/InstantiateSpec`、`MemberSource`、`RuntimeSourceSets` | `instantiate ... from ...` |
| CP-06 世界查询 | `runtime/WorldQueryBackend`、`WorldQueryCache`、`RuntimeWorlds` | `world point/region`、`ParticleRuntime.queryPoint/queryRegion` |
| CP-07 事件通道 | `runtime/EventChannel`、`RuntimeEvents`、`RuntimeEventHooks` | `event subscribe/unsubscribe/list/emit`、`ParticleRuntime.subscribe/unsubscribe/subscriptions/emitWithReport` |
| CP-08 条件守卫 | `runtime/GuardSpec`、`GuardEvaluator`、`GuardBook` | `guard add/list/remove`、`ParticleRuntime`/`RuntimeGuards` |
| CP-09 定义仓库 | `runtime/DefinitionStore`、`RuntimeDefinitions` | `definition save/list/inspect/delete/reload`、`ParticleRuntime.saveDefinition/executeAndSaveDefinition/removeDefinition/reloadDefinitions` |
| CP-10 快照与重放 | `runtime/InstanceSnapshot`、`RuntimeJson`、`RuntimeInstances` | `snapshot save/list/restore`、`ParticleRuntime.saveSnapshot/snapshotNames/restoreSnapshot` |
| CP-11 对账器 | `runtime/Reconciler`、`RuntimeInstances.reconcile` | 自动：服务器启动、关卡/区块加载卸载、`definition reload` |
| CP-12 每维度调度 | `runtime/DimensionScheduler`、`RuntimeServer.tick` | 自动；不依赖主世界 |
| CP-13 事务与结果 | `runtime/TransactionBuilder`、`TransactionResult`、`RuntimeError` | 所有写命令返回结构化结果/错误码 |
| CP-14 预算与优先级 | `runtime/BudgetLedger` | `budget set/list/remove`、`ParticleRuntime.configureBudget/budgetStatus/removeBudget` |
| CP-15 LOD 策略 | `runtime/LodPolicy`、`LodTracker` | `lod <实例> full/reduced/frozen`、`lod off` |
| CP-16 指标 | `runtime/MetricsRegistry` | `metrics [global/dimension/instance]`、`ParticleRuntime.metrics` |
| CP-17 采样元数据 | `runtime/SampleMetadata`、`ParticleSeed.localIndex/face/boundary/area/member` | 公式输入 `sample_*`；`instance members` 显示样本数 |
| CP-18 覆盖采样器 | `runtime/CoverageSampler` | `sample coverage ...` |
| CP-19 作用域与可见性 | `runtime/RuntimeScope`、`VisibilityPolicy` | `visibility ...`；服务端同步前过滤 |
| CP-20 参数模式 | `runtime/ParamSchema`、`ParamSpec`/`ParamValue` | `instantiate ... param <名> <值>`、`definition inspect` |

</details>

## 3. 对象模型

```kotlin
InstanceRecord(id, name?, definition?, owner?, anchor, dimension, state, mode,
               createdTick, createdGameTime, members, tags, priority, policy, lastError, generation)
MemberRecord(key, params, tags, seed, state, generation, position?, frame?,
             sampleCount, sampleCountBound, binding?, lastError?)
OwnerRef = Entity(uuid, epoch) | Block(dimension, pos, matcher) | Region(dimension, low, high, matcher)
AnchorSpec = Fixed(pos) | Entity(uuid, offset, local) | OwnerAnchor(owner, offset, local) |
             PointSetAnchor(name, index) | MemberAnchor(offset, local)
Frame(origin, yaw, pitch, scale, velocity)
```

- **状态**：`starting → running → (stopping) → finished/failed`。进入 `finished/failed` 的实例从注册表移除，控制命令返回 `not_found`。
- **generation**：实例元数据每次更新递增；成员集合同理。异步任务可用 `KeyedMemberSet.isCurrent(key, generation)` 拒绝过期回调。
- **名字**：维度内别名。`instance rename` 后旧别名立即失效，ID 不受影响。

## 4. 命令参考

根命令要求游戏管理员权限。所有坐标参数接受原版 `~`/`^` 相对坐标。

### 4.1 实例与成员

```text
/pdraw runtime instance list [state <state>] [tag <tag>] [owner <owner 语法>] [limit <n>]
/pdraw runtime instance inspect <name|uuid>
/pdraw runtime instance rename <name|uuid> <new-name>
/pdraw runtime instance stop <name|uuid>          # 停止出生，现存成员走完寿命
/pdraw runtime instance remove <name|uuid>        # 立即移除全部成员与粒子
/pdraw runtime instance members <name> [pattern]
/pdraw runtime instance member add <name> <key> at <x> <y> <z> [param <k> <v>]...
/pdraw runtime instance member remove <name> <pattern>
```

### 4.2 定义

```text
/pdraw runtime definition save <id> [param <名> <类型> [default <值>] [min <n>] [max <n>]
                                            [required] [values <a,b,...>]]...
                                   [depends <定义 id>]...
                                   from emitter <命名发射器>
/pdraw runtime definition save <id> [param ...] [depends ...] command <一条创建命令>
/pdraw runtime definition list
/pdraw runtime definition inspect <id>
/pdraw runtime definition delete <id>
/pdraw runtime definition reload
```

- `<id>` 不带冒号时落在 `particledrawing` 命名空间。
- `from emitter`：定义引用当前维度的命名发射器配置，实例化时复制其配方。
- `param` 声明的参数模式（CP-20）在实例化时校验覆盖值并补默认值；非法覆盖让实例化整体失败并指出参数名。`depends` 声明定义依赖，删除仍被引用的定义会失败。
- `command`：先执行创建命令，命令返回非零值时才保存定义。返回 0 或抛出错误时保留原定义。服务器启动或重载时按依赖顺序回放，失败项会写入日志并计入回放失败数。
- 定义落盘到 `<存档>/data/particledrawing/definitions.json`；依赖缺失或成环整组拒绝加载。

### 4.3 实例化

```text
/pdraw runtime instantiate <definition> as <name> [选项...]

定义来源:
  from block <x> <y> <z>
  from region <from> to <to> [where <matcher>] [limit <n>] [key <pattern>]
  from pointset <名称> [key <pattern>]
  from entities [radius <n>] [type <id>] [limit <n>] [key <pattern>]
  （省略 from 时在命令源位置生成一个成员）

其他选项:
  at <x> <y> <z>                  # 实例锚点
  owner entity <选择器> | owner block <pos> [where ...] |
  owner region <from> to <to> [where ...] [limit <n>] | owner custom <id> <key>
  unit element|group|owner
  bind none|per_member|merged
  mode standard|instanced|synced
  sample recipe|point|surface
  footprint <r>      # 单颗粒子世界尺寸，默认 0.2
  max_gap <r>        # 覆盖目标允许的最大间隙
  boundary none|include|exclude
  faces exposed|all  # 默认只采外露面；all 连被遮挡的内侧面一起采，方块被挖开后相邻面仍有覆盖
  sample_limit <n>   # 每个成员样本上限，默认 4096，最大 65,536
  bind_limit <n>     # 本次实际发行的粒子来源上限，默认 1024，最大 65,536
  param <名> <数字>    # 实例级参数，进入成员参数与配方变量
  tag <tag>          # 可重复
  priority <n>
  policy retain|stop|remove|restart
  visibility all|dimension|range <距离>|team <队伍>
  lod full <d0> reduced <d1> frozen <d2>
  dryrun
```

- `bind per_member`：每个成员一份独立配方来源，删除成员只影响该成员。
- `bind merged`：全部成员样本合并进一个实例级来源；要求 `sample point|surface`。成员增删时整份来源重建，成员身份与参数保留。
- `sample recipe`：直接复用配方自带样本；`point`：每个成员一颗；`surface`：按方块碰撞面采样并写入法线/面/边界/面积元数据。
- 来源总量受全服 100 万个活跃来源约束；超出部分成员保持未绑定并记录 `limit` 错误，其余成员照常工作。

### 4.4 世界查询与覆盖采样

```text
/pdraw runtime world point <x> <y> <z>
/pdraw runtime world region <from> to <to> [where <matcher>] [limit <n>] [nearest]
/pdraw runtime sample coverage line <from> to <to> [选项]
/pdraw runtime sample coverage box <from> to <to> [选项]
/pdraw runtime sample coverage sphere <center> radius <r> [选项]
/pdraw runtime sample coverage disc <center> radius <r> [选项]
选项: footprint <r> [max_gap <r>] [boundary none|include|exclude] [limit <n>]
```

方块谓词 `<matcher>` 是封闭组合：`[not] id <a,b,...> [tag <t1,t2>] [property <k=v,...>]`。身份集合（ID 或标签，任一命中）与属性约束（全部满足）同时生效。

### 4.5 事件与守卫

```text
/pdraw runtime event subscribe <type> [where <expr>] [once] [priority <n>] [label <name>]
/pdraw runtime event subscribe custom key <namespace:event> [where <expr>] [once] [priority <n>] [label <name>]
/pdraw runtime event unsubscribe <label|uuid|pattern>
/pdraw runtime event list
/pdraw runtime event emit <namespace:event> [at <x> <y> <z>] [payload <k> <v>]...

/pdraw runtime guard add <instance> [member <pattern>] keep while <expr> [选项]
/pdraw runtime guard add <instance> [member <pattern>] retire when <expr> [选项]
选项: [cadence <ticks>] [on <event>] [grace <ticks>] [fade <ticks>] [once] [remove|stop] [on_error ignore|stop|remove|fail]
/pdraw runtime guard list <instance>
/pdraw runtime guard remove <instance> <guard-id|pattern>
```

事件类型：`block_break` / `block_place` / `chunk_load` / `chunk_unload` / `level_load` / `level_unload` / `entity_death` / `player_join` / `player_leave`；`custom` 必须带 key，只能由 API/命令 `event emit` 发出。

数据包通过 `data/particledrawing/tags/function/block_place.json` 登记放置函数。1.20 系列使用 `data/particledrawing/tags/functions/block_place.json`。

```json
{"values":["example:on_block_placed"]}
```

放置事件结束后，运行时检查事件中的方块仍在原位置，再以该格中心和所在维度执行标签里的函数。函数权限与 `#minecraft:tick` 一致，执行源没有实体，可以用 `execute if block ~ ~ ~ …` 筛选方块。同一刻同一位置只处理一次。 `/setblock` 和 `/fill` 不产生放置事件。

条件表达式复用脚本前端，只允许纯标量与内建数学函数，输入是封闭集合：

```text
owner.valid owner.present members instance.ageTicks instance.createdTicks world.gameTime
member.pos.x member.pos.y member.pos.z member.samples member.bound member.present
event.pos.x event.pos.y event.pos.z event.normal.x event.normal.y event.normal.z event.velocity.x event.velocity.y event.velocity.z
```

实例参数名也可直接作为变量使用。条件错误按 `on_error` 处理，并且同一守卫只记录一次日志。

守卫的 `grace` 和 `fade` 按本次服务器运行的游戏刻计时。加载旧存档时，事件仍携带世界累计刻数，
这段历史时间不会计入新触发的延迟。

**怎样跟踪方块消失**

在成员守卫中用 `retire when "member.present == 0" cadence 1`，每刻检查一次。

- `0` 表示记录了方块 ID 的成员所在位置已变成空气。
- `1` 表示还有方块，或者暂时无法判断。换成另一种非空气方块、区块未加载、`queries_per_tick` 预算耗尽都返回 `1`。
- 区域来源和 `from block` 会记录 ID。`unit group` 和 `unit owner` 只在组内方块 ID 全相同时保留它。直接用 API 构造的成员没有该 ID，恒为 `1`。

`block_break` 在移除方块前触发，当次事件里读到的仍是 `1`。要检查是否变成空气，请用周期守卫，或延后一刻再查。

**怎样让成员淡出**

1. 在发射器里声明 `with variable closing 0`，再在 `move` 公式中根据 `closing` 收缩或淡出。未声明时写入会被忽略，公式读取则会导致绑定失败。
2. 给 `member <pattern>` 守卫设置 `fade <ticks>`。宽限期 `grace` 后开始消退，`closing` 变为 `1`，到 `grace + fade` 时才移除成员。
3. 消退期间条件恢复，或执行 `guard remove`，会取消移除并把 `closing` 置回 `0`。LOD 解冻或关卡恢复后，正在消退的成员会向新来源重新写入 `closing`。

`bind merged` 只有一份实例级来源，接受 `fade` 参数但无法单独淡出成员。只有成员级守卫能读取 `member.pos.x/y/z`、`member.samples`、`member.bound` 和 `member.present`。实例级守卫和事件过滤器会在编译时拒绝这些输入。

### 4.6 可见性、LOD、预算、指标、快照

```text
/pdraw runtime visibility <instance> all|dimension|range <距离>|team <队伍>
/pdraw runtime lod <instance> full <d0> reduced <d1> frozen <d2> [hysteresis <r>]
/pdraw runtime lod <instance> off
/pdraw runtime budget set <global|dimension|owner|instance> <id> <resource> <amount> [priority <n>] [weight <r>]
/pdraw runtime budget list
/pdraw runtime budget remove <scope> <id>
/pdraw runtime metrics [global|dimension|instance <name>]
/pdraw runtime snapshot save [名字]
/pdraw runtime snapshot list
/pdraw runtime snapshot restore <名字>
```

- 资源类型：`particles` / `births_per_tick` / `queries_per_tick` / `network_bytes` / `draw_calls`。逐刻资源在 `beginTick` 清零；同优先级按权重分配配额，超限只返回剩余额度并标记降级。

预算执行点：`queries_per_tick` 在每个世界查询（点/区域）前扣减；`births_per_tick` 在每次绑定/重建成员来源时按样本数一次性扣减（standard 模式的逐颗出生在客户端完成，服务端不逐颗扣减，因此它是“绑定预算”）。配置在下一 tick 生效，同一 tick 内的变更会立即重算配额。
- 配置 LOD 后，玩家离开冻结距离或维度内无人时，带位置的实例暂停成员来源。玩家靠近或执行 `lod off` 时重新绑定，保留成员身份与参数。区块恢复或解冻时若额度不足、一个来源也没能绑定，后续游戏刻会重试。
- 服务端对 standard 和 synced 来源检查可见性。`range` 要求玩家与来源同维度且位置已知。玩家不再满足策略时，standard/instanced 来源停止发射，有限寿命的尾粒子自然消失，曲线和无限寿命来源直接移除。恢复可见时重新发 `START`。`burst` 只投递一次，不能和 owner 可见性门控组合。
- 显式 `stop` 仍保留已有尾粒子。只要还有接收者留在该维度，后续 `clear/delete` 仍能清理无限寿命粒子。最后一名接收者离开后，服务端可以回收这份停止记录。
- 玩家事件：`player_join` 在登录与每次进入维度（换维度、跨维度重生）时发出，`player_leave` 在离开旧维度/退出时发出；同维度重生不会重建客户端关卡，因此不重发 standard 来源、也不重复触发玩家事件。离开事件的位置为未知（不携带新维度坐标）。


## 5. 公式里的采样元数据（CP-17）

`ParticleSeed` 新增五个可选字段，随过滤/变换/形变保留，并作为配方公式输入：

| 字段 | 含义 |
| --- | --- |
| `localIndex` | 成员内局部序号，不随过滤重编号 |
| `face` | 方块六面（`Direction` 序号 0..5：下/上/北/南/西/东）或网格三角面编号 |
| `boundary` | 1 = 边，2 = 角，可叠加 |
| `area` | 采样元面积（方块表面为 footprint²；网格为“该三角面面积 / 该面样本数”） |
| `member` | 所属运行时成员编号 |

表面采样默认只采外露面；`sample surface ... faces all` 连被相邻方块遮挡的内侧面也采。相邻成员方块的共享平面只由先遇到的成员采样一次（同一实例绑定过程内去重），不会产生同位置重复粒子。每个成员达到 `perMemberLimit` 时会截断，并计入 `metrics` 的 `sample_truncated`、首次告警一次；需要完整覆盖时调大 `perMemberLimit` 或缩小区域。`sample.face` 在两种模式下都是方向序号（0..5），不是“第几个被采到的面”。


公式里可读：`sample.index`、`sample.face`、`sample.edge`、`sample.corner`、`sample.area`、`sample.member`、`sample.hasNormal`，以及原有的 `sample.normal.x/y/z`、`sample.hasUv`、`sample.uv.u/v`。

没有几何来源时字段为 `-1`/`0`，公式不会得到 NaN。采样元数据会随配方同步给客户端。

## 6. 持久化

| 文件 | 内容 | 时机 |
| --- | --- | --- |
| `<存档>/data/particledrawing/definitions.json` | 定义（含参数 schema、依赖、来源） | 定义变更后延迟写、停服写 |
| `<存档>/data/particledrawing/instances.json` | 运行实例快照（成员、参数、owner、锚点、绑定规格） | 每 600 tick 变更写、停服写 |
| `<存档>/data/particledrawing/snapshots/<名字>.json` | 命令手动保存的快照 | `snapshot save` |

- 两个文件都带格式版本；更高版本显式失败，不静默丢实例。
- 启动顺序：读定义 → 按依赖拓扑序回放 `COMMAND` 定义 → 读实例快照（未激活）→ 触发 `SERVER_START` 对账按 owner 有效性恢复。
- 快照不保存指向实体/粒子表的指针；恢复后成员重新绑定。

## 7. 调度与生命周期

- 服务端每 tick 按维度派发：`DimensionScheduler` → 该维度实例推进 → 周期守卫；周期守卫按维度独立到期，不会互相抢占。非主世界与主世界同路径，维度未加载时暂停，加载后对账恢复。
- 区块加载/卸载事件只入队，在下一 tick 处理：`ChunkEvent.Load` 可能早于区块达到 FULL，在事件里读世界会造成死锁。owner 状态未知（区块未加载）时对账保持实例现状，等后续区块加载再恢复，不会按“owner 失效”删除实例。
- 进入 `finished/failed` 的实例会立即从注册表/内存移除并释放来源，不再出现在 `instance list`，也不会被快照复活。
- 关卡卸载：该维度实例 `PAUSE`（保留内存，停出生），重载时 `RESUME`。
- 区块卸载/加载：只处理 owner 落在该区块的实例；`RETAIN` 政策不参与区块暂停。
- `stop` 与 `remove` 是不同语义：前者让现有粒子自然结束，后者立即清理。
- 守卫退休支持 grace；成员级守卫命中后按成员单独进入 grace，守卫本身保留以覆盖后续新增成员。守卫必须至少有 `cadence` 或 `on <事件>`，`custom` 事件不能驱动守卫。事件派发过程中新事件排队，处理器异常只记录到派发报告。事件驱动守卫用事件发生的 tick 作为 grace/fade 起点；方块破坏事件在方块被移除前触发，所以同一事件里读 `member.present` 仍是 `1`。
- 运行时 tick 的整体异常会被隔离并限频记录，不会中断同一 tick 的既有粒子/动画/发射器系统。

## 8. API

在服务端主线程调用。`ParticleRuntime`、`RuntimeInstanceHandle`、`RuntimeGuards` 和
`runtimeInstantiateSpec` 位于 `work.nekow.particledrawing.api`。位置参数用 `work.nekow.particledrawing.math.Vec3`，
查询规格、维度与方块标识则使用核心类型。下面为指定区域的石头表面建立来源。
先在同一维度用 `pdraw particle emitter pd_docs_surface …` 保存一个配方，见下节完整命令。

```kotlin
import net.minecraft.server.level.ServerLevel
import work.nekow.particledrawing.api.ParticleRuntime
import work.nekow.particledrawing.api.RuntimeGuards
import work.nekow.particledrawing.api.RuntimeInstanceHandle
import work.nekow.particledrawing.api.runtimeInstantiateSpec
import work.nekow.particledrawing.math.ResourceId
import work.nekow.particledrawing.runtime.BlockMatcher
import work.nekow.particledrawing.runtime.Pos3i

fun wrapStone(level: ServerLevel, dimension: ResourceId): RuntimeInstanceHandle {
    val definition = ParticleRuntime.defineEmitterRecipe(ResourceId("pd_demo", "stone_surface"), "pd_docs_surface")
    val source = ParticleRuntime.regionSource(
        dimension, Pos3i(-8, 60, -8), Pos3i(8, 70, 8),
        BlockMatcher.id(ResourceId.parse("minecraft:stone")),
    )
    val handle = ParticleRuntime.instantiate(level, runtimeInstantiateSpec(definition.id, source), "pd_demo_surface")
    handle.guard(RuntimeGuards.retireWhen(handle.id, "member.present == 0", cadenceTicks = 5, memberPattern = "*"))
    return handle
}
```

`dimension` 是与 `level` 对应的核心标识，例如主世界用 `ResourceId.parse("minecraft:overworld")`。
调用方负责选择已加载的区域与唯一实例名。`runtimeInstantiateSpec` 默认按成员绑定，采样暴露在外的面。
想包含被遮挡的内部面时设置 `faces = SampleFaces.ALL`，`SampleFaces` 位于 `work.nekow.particledrawing.runtime`。

| 操作 | 调用 |
| --- | --- |
| 添加、查询或删除成员 | `handle.addMember(key, position, params)` 返回是否成功，`handle.members()` 返回成员记录，`handle.removeMembers(pattern)` 返回匹配数量 |
| 查询实例和世界 | `ParticleRuntime.instance(level, name)`、`ParticleRuntime.queryPoint(level, position)`、`ParticleRuntime.instanceMetrics(handle.id)` |
| 订阅事件 | `val sub = ParticleRuntime.onEvent(level, setOf(WorldEventType.BLOCK_BREAK)) { event -> … }`，用 `sub.unsubscribe()` 解除，`WorldEventType` 在 `work.nekow.particledrawing.runtime` |
| 停发或移除 | `handle.stop()` 停发，`handle.stop(remove = true)` 立即移除。需要立即写存档时调用 `ParticleRuntime.save()` |
| 预检或创建实例 | `ParticleRuntime.tryInstantiate(level, spec, name, dryRun = true)` 返回校验结果和成员计数。实际创建时用 `dryRun = false`，成功结果包含实例句柄 |
| 查看实例或守卫 | `handle.details()` 返回绑定方式、来源数、可见性、LOD 档位和参数。用 `handle.guards()` 列出已有守卫，用 `handle.compileGuardCondition(text, scope)` 编译含实例参数的条件 |
| 管理定义 | `saveDefinition(definition)` 登记带参数、依赖和标签的定义。`executeAndSaveDefinition(source, definition)` 先以给定命令源执行，成功后保存。`reloadDefinitions(server)` 重读定义并返回重放失败数 |
| 订阅自定义事件 | `subscribe(EventFilter(customKeys = setOf(key)), handler = …)`。需要读取失败原因时用 `emitWithReport(level, key, position, payload)` |
| 保存与恢复命名快照 | `saveSnapshot(server, name)`、`snapshotNames()`、`restoreSnapshot(level, name)` |
| 查看或移除预算档案 | `budgetStatus()`、`removeBudget(scope, id)` |
| 构造方块来源或采样覆盖 | `blockSource(level, position)`、`sampleCoverage(request)` |

模组可在初始化时用 `ParticleRuntime.registerRecipe(recipeId, recipe)` 注册类型化 `ParticleRecipe`。注册表在进程内按资源 ID 保存校验后的配方快照，同一个 ID 只能注册一次。服务器启动前须注册存档恢复需要的配方，每次启动进程都要重新注册。

在服务端主线程用 `ParticleRuntime.defineRecipe(definitionId, recipeId)` 保存已注册配方的定义。存档只记录配方的资源 ID，命令可直接用 `pdraw runtime instantiate <definitionId> as <name> ...` 绑定该定义。需要参数或依赖时，可以将返回的定义补充字段后传给 `saveDefinition`。

Java 直接调用 `ParticleRuntime` 和 `RuntimeGuards` 的静态方法。用
`ParticleRuntimeKt.runtimeInstantiateSpec(definition.getId(), source)` 调用顶层工厂。给
`defineEmitterRecipe(id, emitterName, Set.of())` 显式传入标签集合。

### 命令错误上报

执行期校验失败会回显具体原因和错误 ID，并在服务端 `logs/latest.log` 留下命令文本。Minecraft 会抑制普通函数回显，排查时直接查服务端日志。`/pdraw runtime event emit` 会注明失败订阅数和首条原因。命令补全中的不完整输入由原版和补全解析器处理。 [排查函数失败](datapacks.md#排查函数失败)

## 9. 为方块表面生成粒子

在测试世界挑一个已加载的固体方块。假设其坐标为 `0 70 0`，逐条执行以下命令。放在
`.mcfunction` 时沿用一行一条的布局，聊天栏加 `/`。

```mcfunction
pdraw particle emitter pd_docs_surface sample count 1 look style soft_dot size 0.08 life 20 rate 4
pdraw runtime definition save pd_demo:stone_surface from emitter pd_docs_surface
pdraw runtime instantiate pd_demo:stone_surface as pd_demo_surface at 0 70 0 from block 0 70 0 bind per_member sample surface footprint 0.35
pdraw runtime guard add pd_demo_surface member "*" retire when "member.present == 0" cadence 1
pdraw runtime instance inspect pd_demo_surface
```

先用无动作的 `emitter` 保存配方。实例让方块的暴露面成为一个成员的采样点，移除该方块后，
周期守卫让成员退场。可用 `pdraw runtime instance members pd_demo_surface` 检查成员，
用 `pdraw runtime instance remove pd_demo_surface` 提前清理。
清理可复用配置时，再依次调用 `pdraw runtime definition delete pd_demo:stone_surface`
和 `pdraw particle delete emitter pd_docs_surface`。

`from emitter` 只保存对命名发射器的引用。若要跨重启恢复，给它增加一个负责重建配方的命令定义，
并通过 `depends` 声明顺序。例如先保存 `definition save pd_demo:surface_setup command pdraw particle emitter pd_docs_surface …`，
再保存 `definition save pd_demo:stone_surface depends pd_demo:surface_setup from emitter pd_docs_surface`。
重放会使用服务器命令源，需要固定维度和位置时，把 `execute in … positioned …` 写入保存的命令。
快照恢复的范围见 [持久化](#6-持久化)。

## 10. 限制与非目标

- `MERGED` 绑定在成员增删时会重建实例级来源；`PER_MEMBER` 才是增量绑定。合并模式的样本总数受单个配方 65,536 样本上限约束。
- 区块级对账只对 `BLOCK`/`REGION` owner 生效；`RETAIN` 政策不因区块卸载暂停。
- LOD 目前以“停止/恢复成员来源”实现冻结；恢复会重新出生粒子，不承诺逐粒子位置连续。
- 指标是服务端计数的近似值（standard 来源的客户端粒子不计入逐粒子统计）。
- 覆盖采样的 `coverage` 是按样本面积密度估算的值；`actualGap` 取生成间距（不逐点测量最近邻），截断时以 `truncated=true` 为准。
- JSON 编解码严格执行：未知枚举、非法数字类型、非正快照版本都拒绝加载；数字参数只接受 JSON 数字。
- `Item` owner 与 `GPU` 实例模式在运行时层显式返回 `unsupported`。定义只引用命名发射器（`from emitter`）或回放命令。模板的锚点需要命令源解析，暂不支持。
- 没有显式 `at` 时实例跟随 owner：实体 owner 每 tick 更新位置/朝向（`bind merged` 的来源锚点同步移动）；`from entities` 的成员位置是实例化时的快照，实体移动后需要重建实例才能刷新。
- `bind merged` 失败（样本超过 65,536、来源容量不足）会让实例化整体失败；`bind per_member` 允许部分成员未绑定，但会记录每个成员的 `limit` 错误，全部失败则实例化失败。
- 区域来源超过 `limit` 时显式失败（`error.runtime.region_truncated`），不静默少成员。

- 单服务器存档范围；不做跨服分布式持久化。

## 11. 验收

<details>
<summary>核心测试、服务端自检与覆盖范围</summary>

- 核心纯逻辑：`RuntimeCoreTest`、`RuntimeServicesTest`、`RuntimePersistenceTest`（`gradlew -p shared/core test`）。
- 服务端集成：`RuntimeSelfTest` 覆盖原子运行时的命令入口，三个目标都用 `-PpdSelfTest` 跑过：
  `gradlew runGameTestServer -PpdSelfTest`（26.3 默认）、
  `gradlew -p platforms/neoforge-1.21.1 runGameTestServer -PpdSelfTest`、
  `gradlew -p platforms/neoforge-26.2 runGameTestServer -PpdSelfTest`。
- 覆盖：世界点/区域查询、覆盖采样、定义+实例+成员、表面采样、可见性、LOD、条件守卫、事件订阅/派发/取消、预算扣减、指标、快照 save→restore 往返、自定义事件。

</details>
