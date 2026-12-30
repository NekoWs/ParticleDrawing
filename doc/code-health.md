# 代码健康与冗余审计记录

本页记录维护时确认的清理结果和行为约束。编写效果时查[命令参考](command-v2-design.md)和[API 参考](api-reference.md)。

## 1. 证据方法

- 用 `git grep -w <symbol> HEAD -- '*.kt' '*.java'` 复核引用。只有声明、没有调用点，且已排除事件、注册和反射入口时，才判定为死代码。
- 删除后检查 `shared/core` 和对应平台的构建与测试。用带 `-PpdSelfTest` 的 GameTest 验证实际命令分发。

<details>
<summary>已删除的符号和历史清理记录</summary>

- 删除过的项：`HelpChat.divider/HelpButton/buttonsRow/HelpClick.COPY`、`ParticleCommandsV2.checkSyntax`、`RuntimeCommands.TickContext.describe`、`RuntimeJson.meshUvToJson`、`RuntimeGuards.instancesWithGuards`、`ScriptRuntime` 的 9 个零引用私有助手、`ClientAnimationPlayer` 的 `groupSets/buildOwnerSets/groupSpinLocal/groupRotLocal`、`ParticleData.hasVelocity/setLifetime/lifeProgress/toSnapshot`、`ParticleCommandOptions.provided`、`VisualMath.EDITOR_UNIT_WIDTH`、96 个旧语言键（旧帮助/旧 recipe/group/morph 命令文案）。

</details>

- 通配匹配：`CommandNamePattern.matches` 已委托 `NameGlob.matches`，由 `CommandPatternTest` 对同组模式和名字做等价断言。
- 列表命令统一空态：空列表返回 1 并明确“当前维度没有 …”，避免悬空的“已列出：”。
- 命令的 `look` 段直接交给外观校验，旧 `key=value` 解析已移除。快路径和解释器共用配方粒子校验。

## 2. 有意保留的重复实现

| 位置 | 为什么保留 |
| --- | --- |
| `api/ParticleEmitter` 与 `ParticleRecipe` 两套发射器 | 前者是公开 API，`doc/guide.md`、`doc/lighting.md` 仍在使用；删除或内部替换属于产品/ABI 决策。新代码优先用配方来源。 |
| `ServerAnimationManager` 与 `ServerEffectManager` | 文件/模型动画与“动画+锚点+时钟”特效的载荷、客户端入口不同；合并需要协议迁移，收益不足以抵消风险。 |
| `AnimationScheduler` 与 runtime `DimensionScheduler` | 前者服务命令/API，后者带 runtime 预算与优先级；语义不同，强行合并会丢掉预算。 |
| `ParticleData.stepMotion` 与 `RenderParticle` 运动积分 | 服务端权威与客户端预测必须各有一份；用 `MotionAndAttachTest` 等测试约束一致性，而不是合并。 |
| `ParticleStyle.fromTextureId`、`Color.rInt/gInt/bInt/aInt` 等公开方法 | 面向 Kotlin/Java 使用方的公开面，内部零引用不代表外部零使用；alpha 阶段也不为“看起来干净”破坏 ABI。 |

## 3. 仍可继续优化但不阻塞发布

- 把 `ParticleSeed` 的采样元数据收进嵌套对象（下一个 ABI 窗口，注册器版本同步提升）。
- 旧语言键的剩余批次（`command.recipe.*`/`command.group.*`/`command.morph.*` 等）需先确认是否被外部资源包引用，再做删除。

## 4. 行为约束

- 延迟/异步失败不再只写日志：`/pdraw particle group <name> status` 可查最近错误，在线执行者会收到一次回显；错误日志按首次/每 5 秒限频。
- `ParticleGroup.add` 在程序首次下发后会抛本地化误用异常（无运行时加入成员协议；全量 re-arm 会双重变换）。
- 无限寿命来源 `stop` 后与活跃来源分开计额（active 1024 / stopped 256；synced 64 / 32），超限 FIFO 强制 `REMOVE`；`ParticleSourceHandle.isActive()` 仍表示条目已登记（停止但待清理也为 true，便于 `clear/delete` 和重启）。
- 相机 FOV 与编辑器预览一致：有 SET 用 SET，无 SET 时 OP 按绝对值；其他相机分量 SET+OP。
