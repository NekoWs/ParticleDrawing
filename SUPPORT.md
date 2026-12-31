# 获取帮助

先查[使用文档](doc/README.md)和[已知限制](doc/known-issues.md)。升级后出现变化，请对照[变更记录](CHANGELOG.md)和[兼容性说明](doc/compatibility.md)。疑似漏洞请按[安全报告流程](SECURITY.md)联系维护者，不要公开细节。

## 支持范围

| 等级 | 适用范围 | 如何反馈 |
| --- | --- | --- |
| 正式支持 | 最新稳定版发布的 Minecraft 与加载器组合，按文档使用的命令、动画和公开 API | 提供最小复现，注明受影响的端和版本 |
| 尽力协助 | 预发布版、旧版、整合包、第三方渲染模组和光影组合 | 注明最后正常的版本，尽量补充当前官方构建或移除可选组件后的对照结果 |
| 不在支持范围 | 未发布的目标组合、自改分支独有的问题、依赖内部实现的扩展 | 在官方目标和公开接口上复现，或向相应项目反馈 |

下载以 [GitHub Releases](https://github.com/NekoWs/ParticleDrawing/releases) 的实际文件为准。成品包的下游模组接入检查以 NeoForge 26.3 为主，不能据此推断其他目标已做同等实测。旧版不保证回移修复。

## 按现象排查

| 现象 | 先做什么 |
| --- | --- |
| 启动失败或进服失败 | 按[安装说明](doc/getting-started.md#安装)核对游戏、加载器、Java 和依赖。只装一份匹配的主包或 `-kff.jar`。共享效果请核对两端的 ParticleDrawing 版本。 |
| 找不到 `/pdraw` | 单人世界要允许命令；联机要在服务端独立安装并有执行权限。仅客户端安装或由其他模组内嵌时，不提供世界命令。 |
| 数据包执行后没有效果 | 在允许命令的世界试 `/pdraw draw circle`。若脚下有圆环，检查[函数目录、执行位置和语法](doc/datapacks.md)。用回显中的错误 ID 或 `[PD-command]` 查服务端 `logs/latest.log`。 |
| 动画、音频或贴图异常 | 在客户端执行 `/pdraw animation debug`，记录报错和发生时刻。检查[动画文件](doc/animation.md)及资源包中的路径。 |
| 遮挡、亮度或帧率异常 | 固定机位、画质和粒子数，关闭光影后对照[渲染兼容性](doc/shader-compatibility.md)。用[配方诊断](doc/particle-commands.md#查看配方绘制状态)查回退原因，测帧率前执行 `/pdperf off`。 |

## 仍然有问题？

先[搜索已有问题](https://github.com/NekoWs/ParticleDrawing/issues)，再[选择反馈模板](https://github.com/NekoWs/ParticleDrawing/issues/new/choose)。请给出完整版本、安装方式、复现步骤、预期与实际结果。联机问题注明两端差异；提供能触发问题的最短命令、函数或调用代码即可。

公开日志前删去令牌、服务器地址、玩家信息和本机路径。只贴相关报错及前后文，不要上传整个游戏目录或存档。
