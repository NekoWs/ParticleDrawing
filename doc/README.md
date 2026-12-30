# ParticleDrawing 文档

ParticleDrawing 是面向 NeoForge、Forge 和 Fabric 的粒子绘制、编排和动画播放模组。选择当前任务的入口，再按需查参数参考。

| 要完成的任务 | 从哪里开始 | 需要查参数时 |
| --- | --- | --- |
| 迁移旧公式和动画脚本 | [属性名称迁移](formula-migration.md) | [实体和世界属性](guide.md#实体和世界属性参考) |
| 安装或确认版本 | [快速开始](getting-started.md) | [版本与配置差异](known-issues.md) |
| 只在自己的客户端绘制 | [本地 Kotlin 和 Java 示例](getting-started.md#仅在本机绘制) | [本地绘制与共享绘制](api-reference.md#本地绘制与共享绘制) |
| 在聊天栏画出第一个图形 | [在聊天栏画圆](particle-commands.md#在聊天栏画圆) | [图元参数](command-v2-design.md#31-声明与几何) |
| 用重复组和导轨组织曲线、刻度与光带 | [组合绘制](composed-drawing.md) | [命令入口](command-v2-design.md#1-范围与命令入口) |
| 将出生参数、每刻状态和每帧外观分开 | [区块发射器](emitter-block.md) | [发射器命令和采样](particle-commands.md#采样与发射窗口) |
| 定位大批量粒子的性能变化 | [查看配方绘制状态](particle-commands.md#查看配方绘制状态) | [实例绘制条件](known-issues.md#大批量实例绘制) |
| 从空目录写可部署的数据包 | [编写 ParticleDrawing 数据包](datapacks.md) | [常见命令示例](particle-commands.md) · [完整命令参考](command-v2-design.md) |
| 在模组里调用 API | [Gradle、Kotlin 和 Java 的完整入口](getting-started.md#在模组中调用-api) | [API 签名、类型、默认值和返回值](api-reference.md) · [使用指南](guide.md) |
| 播放编辑器动画或用代码创建时间轴 | [动画播放与构建](animation.md) | [动画与特效类型](api-reference.md#动画与特效) |
| 用客户端代码画面片、方粒和飘带 | [程序化场景](procedural-scenes.md) | [API 参考](api-reference.md#程序化场景) |
| 做点光、射灯、地形或粒子光效 | [动态光照](lighting.md) | [命令外观字段](command-v2-design.md#32-外观-look) |
| 核对光影包和渲染模组组合 | [光影与渲染模组兼容性](shader-compatibility.md) | [光影配置](known-issues.md#光影包) |
| 让效果具备成员身份、守卫、持久化和预算 | [原子运行时](atomic-runtime.md) | [一组完整命令](atomic-runtime.md#9-为方块表面生成粒子) · [运行时 API](atomic-runtime.md#8-api) |
| 录制效果 | [后台截图与录像](background-capture.md) | [自由镜头命令](particle-commands.md#自由镜头-pdraw-camera) |
| 确认平台和效果边界 | [能力速览](particle-gaps.md) | [已知限制](known-issues.md) |
| 构建、适配或维护库 | [多版本构建](multiversion.md) | [文档维护](#文档维护) · [维护记录](code-health.md) |

写数据包时，在目标版本加载函数并检查返回值，再核对定位、同名重播和清理。写 API 调用时，先确定坐标使用 Minecraft 原生类型还是核心类型，再选择组、批次、发射器或动画句柄。语法和行为以对应的命令或 API 参考为准。

## 文档维护

新增能力或改动公开行为时，在同一个提交或 PR 更新对应的参考和示例。命令变更同步命令参考和游戏内帮助，API 变更同步 API 参考和使用指南，平台与发布变更同步多版本构建文档。新增文档页要补上索引入口，新增示例要通过实际使用入口验证。

修改 `/pdraw` 命令语法、候选、默认值、公式求值或执行语义时，在同一任务内同步 ParticleDrawing 和 ParticleViewer。纯编辑器交互可以只在 ParticleViewer 中调整。[ParticleViewer 仓库](https://github.com/NekoWs/ParticleViewer)

用同一组原始命令在 ParticleViewer 预览和 ParticleDrawing 命令入口验收。两端应接受或拒绝相同输入，并在相同原点、时间和资源条件下得到一致的可观察结果。按改动核对粒子数量和顺序、位置、外观、动画、寿命及错误。记录能复现对照结果的用例。发现差异或缺少验证时，在交付中明确记录，双端验收通过后再宣告一致。
