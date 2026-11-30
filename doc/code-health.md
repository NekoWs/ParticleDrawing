# 代码健康与冗余审计记录

本文件记录“先证据、后修改”的清理结果与**有意保留**的重复实现，避免后续再次把可用实现当死代码删除。

## 1. 证据方法

- 以 `git grep -w <symbol> HEAD -- '*.kt' '*.java'` 复核引用数：只有声明、没有调用点（且不是事件/注册/反射入口）才判定为死代码。
- 删除后必须通过：`shared/core` 472+ 测试、平台 380+ 测试、三目标 `runGameTestServer -PpdSelfTest`（61+ 项，真实命令分发）。
- 删除过的项：`HelpChat.divider/HelpButton/buttonsRow/HelpClick.COPY`、`ParticleCommandsV2.checkSyntax`、`RuntimeCommands.TickContext.describe`、`RuntimeJson.meshUvToJson`、`RuntimeGuards.instancesWithGuards`、`ScriptRuntime` 的 9 个零引用私有助手、`ClientAnimationPlayer` 的 `groupSets/buildOwnerSets/groupSpinLocal/groupRotLocal`、`ParticleData.hasVelocity/setLifetime/lifeProgress/toSnapshot`、`ParticleCommandOptions.provided`、`VisualMath.EDITOR_UNIT_WIDTH`、96 个旧语言键（旧帮助/旧 recipe/group/morph 命令文案）。
- 通配匹配：`CommandNamePattern.matches` 已委托 `NameGlob.matches`，由 `CommandPatternTest` 对同组模式和名字做等价断言。
- 列表命令统一空态：空列表返回 1 并明确“当前维度没有 …”，避免悬空的“已列出：”。

## 2. 有意保留的重复实现

| 位置 | 为什么保留 |
| --- | --- |
| `api/ParticleEmitter` 与 `ParticleRecipe` 两套发射器 | 前者是公开 API，`doc/guide.md`、`doc/lighting.md` 仍在使用；删除或内部替换属于产品/ABI 决策。新代码优先用配方来源。 |
| `ServerAnimationManager` 与 `ServerEffectManager` | 文件/模型动画与“动画+锚点+时钟”特效的载荷、客户端入口不同；合并需要协议迁移，收益不足以抵消风险。 |
| `AnimationScheduler` 与 runtime `DimensionScheduler` | 前者服务命令/API，后者带 runtime 预算与优先级；语义不同，强行合并会丢掉预算。 |
| `ParticleData.stepMotion` 与 `RenderParticle` 运动积分 | 服务端权威与客户端预测必须各有一份；用 `MotionAndAttachTest` 等测试约束一致性，而不是合并。 |
| `ParticleCommandOptionParser`（旧 `key=value` 解析） | 仍是 `CommandLook.options` 的内部中转，且被多个既有测试覆盖；彻底移除需要把 `look` 直接构造成 `ParticleVisual`，属于下一轮独立重构。 |
| `ParticleStyle.fromTextureId`、`Color.rInt/gInt/bInt/aInt` 等公开方法 | 面向 Kotlin/Java 使用方的公开面，内部零引用不代表外部零使用；alpha 阶段也不为“看起来干净”破坏 ABI。 |

## 3. 仍可继续优化但不阻塞发布

- 把 `CommandLook.parse` 直接产出 `ParticleVisual/ParticleLifeCurve`，删除 `legacy` 键映射与 `key=value` 往返。
- 把 `ParticleSeed` 的采样元数据收进嵌套对象（下一个 ABI 窗口，注册器版本同步提升）。
- 旧语言键的剩余批次（`command.recipe.*`/`command.group.*`/`command.morph.*` 等）需先确认是否被外部资源包引用，再做删除。

## 4. 行为约束

- 延迟/异步失败不再只写日志：`/pdraw particle advanced group <name> status` 可查最近错误，在线执行者会收到一次回显；错误日志按首次/每 5 秒限频。
- `ParticleGroup.add` 在程序首次下发后会抛本地化误用异常（无运行时加入成员协议；全量 re-arm 会双重变换）。
- 无限寿命来源 `stop` 后与活跃来源分开计额（active 1024 / stopped 256；synced 64 / 32），超限 FIFO 强制 `REMOVE`；`ParticleSourceHandle.isActive()` 仍表示条目已登记（停止但待清理也为 true，便于 `clear/delete` 和重启）。
- 相机 FOV 与编辑器预览一致：有 SET 用 SET，无 SET 时 OP 按绝对值；其他相机分量 SET+OP。
