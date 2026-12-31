# ParticleDrawing 文档

**第一次用？** [选好安装包](getting-started.md#安装)，进入允许命令的单人世界，在聊天栏输入 `/pdraw draw circle`。低头看，脚下会出现一圈粒子。接着试试[改半径、换颜色、删除圆环](particle-commands.md#在聊天栏画圆)。

想先看效果，可以在[在线文档](https://nekows.github.io/ParticleDrawing/docs/)里改参数、看预览、复制命令。下面是完整的中文说明和开发参考。

## 用命令做效果

- [命令示例](particle-commands.md)按效果找用法。查关键字、默认值和上限，用[命令参考](command-v2-design.md)。
- [编写数据包](datapacks.md)从空文件夹开始，讲解版本目录、函数执行位置和清理。
- [组合绘制](composed-drawing.md)用同一条曲线布置光带和刻度。[区块发射器](emitter-block.md)把出生、运动和逐帧外观分开写。
- [动画文件](animation.md)介绍如何播放编辑器导出的 `.pdrawc`。[原子运行时](atomic-runtime.md)适合需要响应世界事件、保存状态的效果。

## 在模组里调用

1. [配置依赖，画第一个圆](getting-started.md#在模组中调用-api)。仅自己可见的特效用[客户端入口](getting-started.md#仅在本机绘制)。
2. 选一组 Kotlin 或 Java 示例，学会[绘制形状](guide.md)、[编排粒子组动画](guide-groups.md)或[控制单粒子与发射器](guide-particles.md)。
3. 要核对参数、返回值或停止方式，查 [API 参考](api-reference.md#按目标选择入口)。查 JVM 重载可[生成或下载离线索引](development/api-audit.md#稳定接口门禁)。
4. 绘制面片、方粒和飘带时，查看[客户端程序化场景](procedural-scenes.md)。
5. 多个效果同时运行时，按模组[限制和查询粒子占用](budgets.md)。
6. 发布前查[接口稳定性与升级](compatibility.md)和[变更记录](../CHANGELOG.md)。遇到问题请看[支持范围与反馈方式](../SUPPORT.md)。

## 调试与录制

| 遇到的问题 | 去哪里查 |
| --- | --- |
| 粒子亮了，附近的方块却没亮 | [动态光照](lighting.md) · [光影包与泛光](shader-compatibility.md#泛光方式) |
| 换了加载器或光影包，画面变了 | [已知限制](known-issues.md) · [光影实测](shader-compatibility.md) |
| 粒子多时卡顿 | [用 `/pdperf` 找原因](particle-commands.md#查看配方绘制状态) · [实例计数与计时](background-capture.md#实例计数和分段计时) |
| 想固定机位录一段效果 | [自由镜头](particle-commands.md#自由镜头-pdraw-camera) · [后台截图与录像](background-capture.md) |
| 旧表达式里的属性不再可用 | [属性名迁移](formula-migration.md) · [实体和世界属性](guide-groups.md#实体和世界属性参考) |

## 文档维护

先查[能力范围](particle-gaps.md)、[多版本构建](multiversion.md)、[接口审查](development/api-audit.md)、[稳定版前的验证记录](development/stability-check.md)和[维护记录](code-health.md)。变更公开用法时，按[贡献说明](../.github/CONTRIBUTING.md)在同一提交或 PR 更新参考、示例和游戏内帮助。新增页面要从这里能找到，新增示例要在对应入口验证。

修改 `/pdraw` 语法、候选、默认值、公式或执行行为时，同步更新 [ParticleViewer](https://github.com/NekoWs/ParticleViewer)。纯编辑器交互可以只改 ParticleViewer。

用同一组原始命令、原点、时间和资源分别检查预览与游戏。核对输入是否被接受、粒子数量与顺序、位置、外观、动画、寿命和错误信息。记录可复现的用例，说明未验证或有差异的部分，两端通过后再标明一致。
