# ParticleDrawing 文档

ParticleDrawing 是 NeoForge 的粒子绘制、编排和动画播放模组。选择当前任务的入口，再按需查参数参考。

| 要完成的任务 | 从哪里开始 | 需要查参数时 |
| --- | --- | --- |
| 迁移旧公式和动画脚本 | [属性名称迁移](formula-migration.md) | [实体和世界属性](guide.md#实体和世界属性参考) |
| 安装或确认版本 | [快速开始](getting-started.md) | [版本与配置差异](known-issues.md) |
| 在聊天栏画出第一个图形 | [在聊天栏画圆](particle-commands.md#在聊天栏画圆) | [图元参数](command-v2-design.md#31-声明与几何) |
| 从空目录写可部署的数据包 | [编写 ParticleDrawing 数据包](datapacks.md) | [常见命令示例](particle-commands.md) · [完整命令参考](command-v2-design.md) |
| 在 NeoForge 模组里调用 API | [Gradle、Kotlin 和 Java 的完整入口](getting-started.md#在模组中调用-api) | [API 签名、类型、默认值和返回值](api-reference.md) · [使用指南](guide.md) |
| 播放编辑器动画或用代码创建时间轴 | [动画播放与构建](animation.md) | [动画与特效类型](api-reference.md#动画与特效) |
| 做点光、射灯、地形或粒子光效 | [动态光照](lighting.md) | [命令外观字段](command-v2-design.md#32-外观-look) |
| 核对光影包和渲染模组组合 | [光影与渲染模组兼容性](shader-compatibility.md) | [光影配置](known-issues.md#光影包) |
| 让效果具备成员身份、守卫、持久化和预算 | [原子运行时](atomic-runtime.md) | [一组完整命令](atomic-runtime.md#9-为方块表面生成粒子) · [运行时 API](atomic-runtime.md#8-api) |
| 录制效果 | [后台截图与录像](background-capture.md) | [自由镜头命令](particle-commands.md#自由镜头-pdraw-camera) |
| 确认平台和效果边界 | [能力速览](particle-gaps.md) | [已知限制](known-issues.md) |
| 构建、适配或维护库 | [多版本构建](multiversion.md) | [维护记录](code-health.md) |

写数据包时，在目标版本加载函数并检查返回值，再核对定位、同名重播和清理。写 API 调用时，先确定坐标使用 Minecraft 原生类型还是核心类型，再选择组、批次、发射器或动画句柄。语法和行为以对应的命令或 API 参考为准。
