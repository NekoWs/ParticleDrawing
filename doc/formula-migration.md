# 公式属性名称迁移

同一个属性在粒子组、配方和点集公式中使用相同词表；动画函数对象脚本从粒子句柄上访问，例如 `p.pos.x`。
可读字段由各入口提供，配方中的 `event.normal` 需要事件提供数据，组公式中的 `entity.target` 需要先绑定实体。

| 旧写法 | 新写法 |
| --- | --- |
| `x`、`y`、`z` | `pos.x`、`pos.y`、`pos.z` |
| `sx`、`sy`、`sz` | `seed.pos.x`、`seed.pos.y`、`seed.pos.z` |
| `[x,y,z] = [1,2,3]` | `pos = vec3(1,2,3)` |
| `r/g/b/a`、`sc` | `color.r/g/b/a`、`scale` |
| `vx/vy/vz`、`ax/ay/az` | `velocity.x/y/z`、`acceleration.x/y/z` |
| 配方 `spawn set position …` | `spawn set pos …` |
| `[x,y,z] = get_entity_pos(target)` | `pos = entity.target.pos` |
| `get_entity_x(target)`、`get_entity_vx(target)` | `entity.target.pos.x`、`entity.target.velocity.x` |
| `get_world_rain()`、`get_world_day_time()` | `world.rain`、`world.dayTime` |
| `world_x`、`event_ny`、`neighbor_vx` | `world.pos.x`、`event.normal.y`、`neighbor.velocity.x` |
| `sample_tex_u`、`probe_hit`、`member_present` | `sample.uv.u`、`probe.hit`、`member.present` |
| 动画脚本 `p.position`、`this.spawn({position: …})` | `p.pos`、`this.spawn({pos: …})` |

在命令里可以先用 `then entity target @e[type=minecraft:pig,sort=nearest,limit=1]` 绑定目标，再用
`then expression 60 "pos = entity.target.pos + vec3(0,1,0); color.r = 1 - world.rain"`。
Kotlin 和 Java 从 `ParticleGroup.defineEntity` 绑定同一个名称。

更新数据包命令并重载后再运行。动画从编辑器工程迁移，确认脚本和 UV 表达式中的粒子位置都改为 `pos`，再重新导出为
[`.pdrawc` v22 或更新格式](animation.md#播放动画文件)。轨道键沿用原格式，例如 `pos.x` 和 `col.r`。
