# ParticleDrawing

[模组首页](https://nekows.github.io/ParticleDrawing/) | [English](https://github.com/NekoWs/ParticleDrawing/blob/master/README.md) | [简体中文](https://github.com/NekoWs/ParticleDrawing/blob/master/README.zh-CN.md)

[![Build](https://github.com/NekoWs/ParticleDrawing/actions/workflows/build.yml/badge.svg)](https://github.com/NekoWs/ParticleDrawing/actions/workflows/build.yml)
[![Maven Central](https://img.shields.io/maven-central/v/work.nekow/particledrawing-neoforge-26.3?label=Maven%20Central)](https://central.sonatype.com/artifact/work.nekow/particledrawing-neoforge-26.3)
[![Modrinth](https://img.shields.io/modrinth/dt/particledrawing?label=Modrinth&logo=modrinth)](https://modrinth.com/mod/particledrawing)
[![License](https://img.shields.io/badge/license-Apache--2.0-blue.svg)](https://github.com/NekoWs/ParticleDrawing/blob/master/LICENSE)

ParticleDrawing 是一个支持 NeoForge、Forge 和 Fabric 的 Minecraft 粒子效果库。用 `/pdraw` 可以在聊天栏、命令方块
或数据包函数中绘制图形、编排粒子组动画和控制发射器。模组开发者可以用 Kotlin 或 Java API 构建效果。
游戏中也能播放 ParticleDrawing 编辑器导出的 `.pdrawc` 动画。

服务端只需下发一次粒子组动画、寿命曲线和客户端发射器的配置，后续由客户端计算和渲染。
批量生成、速度、受力和跟踪更新会自动分包。

内置柔边圆点、线条和原版粒子贴图可直接使用，无需自定义资源包。ParticleDrawing 还支持自定义 PNG 贴图、
逐粒子 UV、独立宽高、固定朝向、加法混合和动态光照。

## 网页工具

- 在浏览器中以 3D 预览 `/pdraw` 命令和 `.mcfunction` 片段，可打开 [ParticleViewer](https://nekows.github.io/ParticleViewer/)。
- 用时间轴编辑粒子动画并导出供游戏播放的 `.pdrawc` 文件，可打开 [ParticleEditor](https://nekows.github.io/ParticleEditor/)。

## 安装

| Minecraft | 加载器 | Java |
| --- | --- | --- |
| 1.20 | Forge、Fabric | 17 |
| 1.20.1–1.20.4 | Forge、NeoForge、Fabric | 17 |
| 1.20.5 | NeoForge、Fabric | 21 |
| 1.20.6 | Forge、NeoForge、Fabric | 21 |
| 1.21–1.21.11 | NeoForge、Fabric | 21 |
| 26.2 | NeoForge、Fabric | 25 |
| 26.3 | NeoForge、Fabric | 25 |
| 26.4 | NeoForge、Fabric | 25 |

**Minecraft 1.20.1** 的 Forge 与 NeoForge 共用文件名含 `1.20.1-forge` 的 JAR，只装一份。
从 1.20.2 起按加载器分别选包。具体依赖见[版本表](doc/getting-started.md)。

1.20 至 1.20.4 的 Forge 和 NeoForge 默认使用主包。整合包已安装 **Kotlin for Forge 4.10 及以上的 4.x 版本**时，改用 `-kff.jar`，两种包只装一个。1.20.5 和 1.20.6 无论是否安装 Kotlin for Forge 5 都用主包。

1. 安装表中与 Minecraft 版本对应的加载器。Fabric 还需要 Fabric API。
2. 将对应游戏版本和加载器的 ParticleDrawing JAR 放进 `mods/`。服务器未安装时，客户端模组仍能[通过 API 绘制本地效果](doc/getting-started.md#仅在本机绘制)，只有自己可见。
3. 需要多人共享效果时，服务端与所有客户端使用同一构建。在单人世界或独立安装了模组的服务器中，输入 `/pdraw` 打开入门页。绘制需要单人世界开启命令或服务器游戏管理员权限。

下载地址见 [Modrinth](https://modrinth.com/mod/particledrawing) 与 [GitHub Releases](https://github.com/NekoWs/ParticleDrawing/releases)。

各加载器支持的游戏版本不同，请按上表选包。另见[构建与文件名](doc/multiversion.md)、[兼容与升级](doc/compatibility.md)、[变更记录](CHANGELOG.md)和[获取帮助](SUPPORT.md)。

## 命令

把这条命令粘进聊天栏并回车，脚下会出现一个持续约 5 秒的水平圆环。两种绘图命令省略 `at` 时都使用执行位置（`~ ~ ~`）。

```text
/pdraw draw circle
```

要调整半径、颜色或寿命，见[在聊天栏画圆](https://github.com/NekoWs/ParticleDrawing/blob/master/doc/particle-commands.md#在聊天栏画圆)。要用函数启动和停止效果，见[数据包指南](https://github.com/NekoWs/ParticleDrawing/blob/master/doc/datapacks.md)。

| 命令 | 说明 |
| --- | --- |
| `/pdraw draw …` | 用默认位置、尺寸和寿命绘图，按 Tab 选择形状。 |
| `/pdraw particle draw …` | 绘制一个或多个图元，命名粒子组，并追加 `then` 动作。 |
| `/pdraw particle emitter …` | 设置采样方式、出生与运动公式、外观和发射时序。 |
| `/pdraw particle template` / `use …` | 保存发射器声明，并在实例化时覆盖参数。 |
| `/pdraw particle start` / `burst` / `stop …` | 启动持续发射、触发一轮发射，或停止生成新粒子。 |
| `/pdraw particle clear` / `delete …` | 清理运行中的实例，或删除命名的发射器、粒子组或模板。 |
| `/pdraw particle emitter edit <名称> …` | 原地编辑发射器。 |
| `/pdraw particle group <名称> …` | 检查粒子组、追加图元或编排动作。 |
| `/pdraw animation …` | 列出、播放或停止 `.pdrawc` 动画，也可查看播放状态。 |
| `/pdraw camera …` | 控制自由镜头，用于录制和运镜。 |
| `/pdraw texture reload` | 从磁盘热重载粒子贴图。 |
| `/pdraw particle field …` | 配置粒子力场。 |

以下参数可组合使用。

- `draw` 支持 `dot`、`field`、`line`、`beam`、`helix`、`circle`、`disc`、`triangle`、
  `hexagram`、`rect`、`sphere`、`cuboid`、`text`、`sin` 和 `expr`。
- `stagger` 和 `enter fade|grow|fade_grow` 控制逐粒子入场。
- `then move|spin|delay|recolor|fade_out|follow …` 组成粒子组时间轴。
- `look` 控制颜色、尺寸、贴图、发光、混合模式和场景相关效果。
- `emitter` 支持 `sample`、`spawn`、`move`、`life`、`rate`、`window`、`collide`、`subemit`、
  `with environment`、`with probe` 和 `with on`。

按 Tab 可查看当前位置可用的参数。运行 `/pdraw help cmd draw` 或 `/pdraw help cmd emitter`
可查看对应的命令帮助。[粒子命令语法与示例](https://github.com/NekoWs/ParticleDrawing/blob/master/doc/particle-commands.md)

## API

[快速开始](https://github.com/NekoWs/ParticleDrawing/blob/master/doc/getting-started.md#在模组中调用-api)提供带导入的 Kotlin 和 Java 入口。[API 参考](https://github.com/NekoWs/ParticleDrawing/blob/master/doc/api-reference.md)列出调用签名、类型和清理方式。

在 Gradle 中配置 Maven Central，并按 Minecraft 版本选择依赖坐标。下面是 Minecraft 26.3 的 Kotlin DSL 依赖示例。
请将 `<version>` 替换为该目标已发布的 ParticleDrawing 版本。

```kotlin
// build.gradle.kts
dependencies {
    compileOnly("work.nekow:particledrawing-neoforge-26.3:<version>")
    localRuntime("work.nekow:particledrawing-neoforge-26.3:<version>")
}
```

```toml
# META-INF/neoforge.mods.toml
[[dependencies.${mod_id}]]
modId = "particledrawing"
type = "required"
ordering = "AFTER"
```

[Minecraft 1.21.1](https://central.sonatype.com/artifact/work.nekow/particledrawing-neoforge-1.21.1) ·
[Minecraft 26.2](https://central.sonatype.com/artifact/work.nekow/particledrawing-neoforge-26.2) ·
[Minecraft 26.3](https://central.sonatype.com/artifact/work.nekow/particledrawing-neoforge-26.3)

在客户端主线程把 `ClientParticles.of(clientLevel)` 传给同一套绘制代码，圆环就只在本机显示。下面的示例在服务端主线程使用 `ParticleManager.of(serverLevel)` 绘制共享圆环，保留 100 个游戏刻。

```kotlin
import net.minecraft.world.phys.Vec3
import work.nekow.particledrawing.api.Draw
import work.nekow.particledrawing.api.ParticleManager

val manager = ParticleManager.of(level)

Draw.circle(manager, Vec3(0.0, 70.0, 0.0), radius = 3.0, count = 80, lifetime = 100)
```

- `Draw` 可绘制线段、曲线、折线、多边形、球体、长方体和点阵文字等，返回 `ParticleGroup`。
- `ParticleBatch` 用于管理成员会随时间增删的粒子流。
- `ParticleManager.emitter(anchor)` 可创建按移动距离或时间间隔发射的运行时发射器。
- `Effects` 可注册和播放命名特效，支持移动锚点和播放控制。
- `Animation.create { … }` 可直接在代码中构建动画，使用与 `.pdrawc` 相同的数据模型。

将 ParticleDrawing 打包进自己的模组时，可使用下列 Gradle 依赖声明。

```kotlin
jarJar(implementation("work.nekow:particledrawing-neoforge-26.3:<version>"))
```

旧发行版使用 `work.nekow:particledrawing:<version>`。[多版本布局与迁移指南](https://github.com/NekoWs/ParticleDrawing/blob/master/doc/multiversion.md)

## 播放编辑器动画

编辑器将项目保存为 `.pdraw`，并导出供游戏播放的 `.pdrawc`。动画可以包含时间轴轨道、摄像机轨道、
OGG/WAV 音频和带脚本的函数对象。

1. 从 ParticleEditor 导出 `.pdrawc` 文件。
2. 将文件放到游戏目录或专用服务端工作目录下的 `animations/`。
3. 在聊天栏运行 `/pdraw animation play meteor`，播放 `meteor.pdrawc`。

动画按需加载，可以在游戏运行时添加或替换文件。用 `/pdraw animation list` 列出动画，
用 `/pdraw animation stop` 停止当前维度的动画。

用 `/pdraw animation var <name> <value>` 更新脚本变量，用 `/pdraw animation debug` 查看播放状态，
或在单人游戏中用 `/pdraw animation camera <name>` 预览摄像机轨道。
代码中可用 `ServerAnimationManager` 播放动画、更新变量或停止播放。[动画播放](https://github.com/NekoWs/ParticleDrawing/blob/master/doc/animation.md)

## 文档

- [文档索引](https://github.com/NekoWs/ParticleDrawing/blob/master/doc/README.md)
- [客户端程序化场景](doc/procedural-scenes.md)
- [快速开始](https://github.com/NekoWs/ParticleDrawing/blob/master/doc/getting-started.md)
- [编写数据包](https://github.com/NekoWs/ParticleDrawing/blob/master/doc/datapacks.md)
- [粒子命令](https://github.com/NekoWs/ParticleDrawing/blob/master/doc/particle-commands.md)
- [完整命令参考](https://github.com/NekoWs/ParticleDrawing/blob/master/doc/command-v2-design.md)
- [组合绘制与导轨](https://github.com/NekoWs/ParticleDrawing/blob/master/doc/composed-drawing.md)
- [区块发射器](https://github.com/NekoWs/ParticleDrawing/blob/master/doc/emitter-block.md)
- [API 参考](https://github.com/NekoWs/ParticleDrawing/blob/master/doc/api-reference.md)
- [Kotlin 与 Java 示例](https://github.com/NekoWs/ParticleDrawing/blob/master/doc/guide.md) · [粒子组动画](https://github.com/NekoWs/ParticleDrawing/blob/master/doc/guide-groups.md) · [单粒子与发射器](https://github.com/NekoWs/ParticleDrawing/blob/master/doc/guide-particles.md)
- [动画播放](https://github.com/NekoWs/ParticleDrawing/blob/master/doc/animation.md)
- [多版本布局](https://github.com/NekoWs/ParticleDrawing/blob/master/doc/multiversion.md)
- [已知问题](https://github.com/NekoWs/ParticleDrawing/blob/master/doc/known-issues.md)

## 从源码构建

```bash
git clone https://github.com/NekoWs/ParticleDrawing.git
cd ParticleDrawing
./gradlew build          # 编译并运行测试
./gradlew runClient      # 启动开发客户端
./gradlew runServer      # 启动开发服务端
```

克隆仓库后，如果已有 NeoForge 实例安装了支持自动录制的 ParticleDrawing，可以直接用该实例录制效果，无需运行 Gradle。参见[录制文档](doc/background-capture.md)。

1.20 系列的三个加载器分别构建，见[构建命令](doc/multiversion.md#构建-120-系列)。
根目录默认构建 Minecraft 26.3 版，需要 JDK 25。可用 `./gradlew -p platforms/neoforge-26.2 build` 或
`./gradlew -p platforms/neoforge-26.3 build` 单独构建指定的 26.x 版本。Minecraft 1.21.1 目标
（`./gradlew -p platforms/neoforge-1.21.1 build`）和独立核心（`./gradlew -p shared/core build`）
均以 Java 21 为目标。

## 发布

PR 和 `master` 的普通推送会测试共享核心，以及 Forge、NeoForge 和 Fabric 的[代表版本](doc/multiversion.md)。
只改版本号的分支推送由对应发版标签运行构建。

更新 `gradle.properties` 中的 `mod_version`，并推送指向同一提交的 `v<mod_version>` 标签。
**Full build and release** 先测试共享核心，再按加载器构建所有目标并运行服务端自检，最后由一个任务依次发布到
GitHub Releases、Maven Central 和 Modrinth。所有 NeoForge Maven 坐标打入一次签名部署，Modrinth 上传前校验 JAR 的 SHA-256。

打开 **Actions → Full build and release → Run workflow**，留空标签可对选定 ref 运行全量验证，
输入已有 `v<version>` 标签可单独补发 GitHub Release。重跑保留发布说明与校验一致的附件，补传缺失文件，遇到已发布附件的校验冲突时停止。

从现有 GitHub Release 补发 Modrinth 时，打开 **Actions → Publish to Modrinth → Run workflow**，
填写标签并选择 loader。工作流会跳过已经发布的版本。

新增或改动能力时，同步更新文档和示例。参见[文档维护](https://github.com/NekoWs/ParticleDrawing/blob/master/doc/README.md#文档维护)。

## 许可证

采用 [Apache License 2.0](https://github.com/NekoWs/ParticleDrawing/blob/master/LICENSE)。
