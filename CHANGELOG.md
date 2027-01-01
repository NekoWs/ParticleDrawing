# 变更记录

这里记录影响使用者的变化和迁移方法。已发布版本、日期和下载见 [GitHub Releases](https://github.com/NekoWs/ParticleDrawing/releases)。

## Unreleased

首个 RC 供模组和整合包试用。欢迎反馈独立安装、内嵌、升级和回退结果，见[反馈方式](SUPPORT.md)。以下为上一个 Beta 以来的变更。

### 新增

- 可为命名空间[选择预算档位和查询占用](doc/budgets.md)。未指定命名空间的管理器仍按原全局规则运行。
- Java 可用 `ParticleRecipe.builder().samples(seeds).build()` 创建配方。`build()` 校验参数和公式并返回独立快照，复用构建器不会改动已有配方。见 [Java 配方示例](doc/guide.md#java-的配方爆发)。

### 行为变化与迁移

- `Animation.play` 和 `Effects.play` 在发送前拒绝跨关卡的玩家集合，抛出 `IllegalArgumentException`。从玩家推导关卡时集合不能为空；显式传入关卡时，每位玩家都要在该关卡内。向多个世界播放时，按关卡分组，分别[创建、保存和停止播放句柄](doc/animation.md)。
- 服务端特效结束、参数变更、组动画完成和退场回调中的 `Exception` 会被记录，不再打断后续通知或清理。需要提前结束时请显式调用停止或移除接口，不要靠抛异常控制播放。
- 客户端和服务端统一使用配方快照。更新运行中的效果时，用 `source.update(recipe)` 替换配方，或用 `source.variable(name, value)` 调整已声明的变量，不要直接改传入的集合或外观对象。见[更新限制](doc/api-reference.md)。
- `ParticleCurve.keys` 和 `ParticleLifeCurve.curves` 为只读列表。Java 调用方如需调整曲线，请复制关键帧并创建新曲线。
- 关卡卸载触发的 `onFinished` 回调不能在该关卡中重启动画或特效。请在目标关卡加载后再播放。正常结束或主动停止时仍可续播。

### 修复

- 无效的粒子选区编辑不会再留下部分修改。
- 发射器变量初值在 `+0.0` 和 `-0.0` 之间切换时，能正确应用符号变化。
- 批量生成因寿命曲线无效而失败时，已处理的粒子不再残留或占用预算。两端对超出容量的条目均返回容量拒绝。
- Forge 1.20.1 客户端提前初始化登录协议表，降低快速直连时握手超时的风险。[复测范围](doc/known-issues.md#minecraft-120-系列)

### 性能

- 减少网格粒子局部选取、改色、连续受击和静止时的计算与同步，降低稀疏粒子群的邻域查询和跨格反弹的固体碰撞开销。
- 减少大量粒子仅移动时的实例打包工作。Minecraft 26.3 和 26.4 的直绘配方粒子每条纹素缓冲记录由 128 字节缩至 64 字节，[其他实例和每批容量不变](doc/known-issues.md#大批量实例绘制)。
