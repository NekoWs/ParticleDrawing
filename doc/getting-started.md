# 快速开始

## 安装

### Minecraft 1.20 系列

按游戏版本选包。下表列出构建使用的 Forge 和 NeoForge 版本，以及各版本所需的最低 Fabric API。Fabric 还需安装 Fabric Loader 0.16.10 或更新版。

| Minecraft | Java | Forge | NeoForge | Fabric API |
| --- | --- | --- | --- | --- |
| 1.20 | 17 | 46.0.14 | — | 0.83.0+1.20 |
| 1.20.1 | 17 | 47.4.32 | 47.1.106，共用 Forge 包 | 0.92.2+1.20.1 |
| 1.20.2 | 17 | 48.1.0 | 20.2.93 | 0.91.6+1.20.2 |
| 1.20.3 | 17 | 49.0.2 | 20.3.8-beta | 0.91.1+1.20.3 |
| 1.20.4 | 17 | 49.2.13 | 20.4.253 | 0.97.3+1.20.4 |
| 1.20.5 | 21 | — | 20.5.21-beta | 0.97.8+1.20.5 |
| 1.20.6 | 21 | 50.2.17 | 20.6.144 | 0.100.8+1.20.6 |

- **1.20.1 的 Forge 和 NeoForge** 都安装 `particledrawing-1.20.1-forge-<版本>.jar`。只放一份。已验证 Forge 47.1.0、47.2.0、47.4.32 和 NeoForge 47.1.106。两端只装 PD 时，Forge 47.4.32 与 NeoForge 47.1.106 的客户端和专服可以互连。整合包还要看其他模组是否兼容。
- 从 [NeoForge 20.2](https://neoforged.net/news/20.2release/) 起，加载器的包名和接口已分开。请分别选 `-neoforge-` 或 `-forge-` 包。[Forge 版本列表](https://files.minecraftforge.net/net/minecraftforge/forge/index_1.20.6.html)没有 1.20.5。
- 1.20 至 1.20.4 的 Forge 和 NeoForge 主包自带 Kotlin。如果整合包已有 [Kotlin for Forge 4](https://modrinth.com/mod/kotlin-for-forge/versions?g=1.20.1&l=forge)，使用 4.10.0 及以上的 4.x 版本，并**用 `-kff.jar` 替换 PD 主包**。例如 1.20.1 选 `particledrawing-1.20.1-forge-<版本>-kff.jar`。两种包的效果、命令和协议相同，客户端和服务端可以各自选包。1.20.5、1.20.6 均使用主包，加载器与 Kotlin for Forge 5 协商标准库版本。
- Fabric 使用 `-fabric-` 包。1.20.1 已验证 Fabric API 0.92.2 和 0.92.13。
- 制作数据包时，1.20 系列用 `functions/` 和 `tags/functions/`，见[数据包目录与格式](datapacks.md#从空目录建包)。
- NeoForge 1.20.2 至 1.20.6 的 Maven artifact 为 `particledrawing-neoforge-<Minecraft 版本>`。1.20.1 用上面的共用包。

### Minecraft 1.21 系列和 26.x

| Minecraft | 最低 NeoForge | Java | Maven artifact |
| --- | --- | --- | --- |
| 1.21 | 21.0.167 | 21 | `particledrawing-neoforge-1.21` |
| 1.21.1 | 21.1.235 | 21 | `particledrawing-neoforge-1.21.1` |
| 1.21.2 | 21.2.1-beta | 21 | `particledrawing-neoforge-1.21.2` |
| 1.21.3 | 21.3.100 | 21 | `particledrawing-neoforge-1.21.3` |
| 1.21.4 | 21.4.161 | 21 | `particledrawing-neoforge-1.21.4` |
| 1.21.5 | 21.5.101 | 21 | `particledrawing-neoforge-1.21.5` |
| 1.21.6 | 21.6.20-beta | 21 | `particledrawing-neoforge-1.21.6` |
| 1.21.7 | 21.7.25-beta | 21 | `particledrawing-neoforge-1.21.7` |
| 1.21.8 | 21.8.57 | 21 | `particledrawing-neoforge-1.21.8` |
| 1.21.9 | 21.9.16-beta | 21 | `particledrawing-neoforge-1.21.9` |
| 1.21.10 | 21.10.64 | 21 | `particledrawing-neoforge-1.21.10` |
| 1.21.11 | 21.11.48 | 21 | `particledrawing-neoforge-1.21.11` |
| 26.2 | 26.2.0.59 | 25 | `particledrawing-neoforge-26.2` |
| 26.3 | 26.3.0.101 | 25 | `particledrawing-neoforge-26.3` |
| 26.4 | 26.4.0.0-beta | 25 | `particledrawing-neoforge-26.4` |

NeoForge 和 Fabric 均支持上表中的 1.21 系列和 26.x 版本。Fabric 需要安装对应版本的 Fabric API。

### 安装与联机

将对应游戏版本和加载器的 JAR 放入 `mods/`。两种用法共用同一份 JAR。

- 服务器没有 ParticleDrawing 时，只需在客户端安装。由客户端模组[调用 API 绘制](#仅在本机绘制)，效果只对自己可见。服务器上没有 ParticleDrawing 的世界命令、数据包函数或动画目录同步。
- 需要共享效果时，服务端和所有客户端安装匹配的构建。单人游戏随客户端一起运行集成服务端，保留原有命令和共享 API。

在独立安装了 ParticleDrawing 的单人世界或服务器中，输入 `/pdraw` 打开入门帮助。有命令权限时，在聊天栏输入下面这条命令就能以脚下为圆心画圆。

```text
/pdraw draw circle
```

下载入口见 [Modrinth](https://modrinth.com/mod/particledrawing) 或 [GitHub Releases](https://github.com/NekoWs/ParticleDrawing/releases)。

## 选择入口

| 想做的事 | 入口 |
| --- | --- |
| 用聊天命令给圆环改色、调整半径和寿命 | [在聊天栏画圆](particle-commands.md#在聊天栏画圆) |
| 用命令方块制作效果 | [命令绘制与数据包](particle-commands.md#命令绘制与数据包) |
| 用 `.mcfunction` 部署可重复调用的效果 | [从空目录编写数据包](datapacks.md) |
| 在模组中用 Kotlin 或 Java 调用 | [在模组中调用 API](#在模组中调用-api) |
| 播放编辑器导出的时间轴动画 | [播放动画文件](animation.md#播放动画文件) |

## 在模组中调用 API

在已有的 NeoForge 模组工程配置依赖。若自己的工程未自动配置 `localRuntime`，将它接入开发运行的运行时配置。坐标为 `work.nekow:<artifact>:<version>`。`<artifact>` 从上表选择，`<version>` 替换为该目标的已发布版本。下面的例子以 26.3 为目标。

```kotlin
// build.gradle.kts
repositories {
    mavenCentral()
}

dependencies {
    compileOnly("work.nekow:particledrawing-neoforge-26.3:<version>")
    localRuntime("work.nekow:particledrawing-neoforge-26.3:<version>")
}
```

```groovy
// build.gradle
repositories {
    mavenCentral()
}

dependencies {
    compileOnly 'work.nekow:particledrawing-neoforge-26.3:<version>'
    localRuntime 'work.nekow:particledrawing-neoforge-26.3:<version>'
}
```

`compileOnly` 提供编译时 API，`localRuntime` 给开发运行加载模组。采用独立依赖发布时，正式实例也要安装 ParticleDrawing。在 `src/main/resources/META-INF/neoforge.mods.toml` 中声明依赖。下例的 `my_mod` 换成自己的模组 ID。使用 Gradle 模板展开模组 ID 的项目也可写 `[[dependencies.${mod_id}]]`。

```toml
[[dependencies.my_mod]]
modId = "particledrawing"
type = "required"
ordering = "AFTER"
side = "BOTH"
```

上例适用于双端调用。仅在客户端使用时，把依赖的 `side` 改为 `"CLIENT"`，并将调用代码放在客户端入口。依赖字段说明见 [NeoForge 模组文件](https://docs.neoforged.net/docs/gettingstarted/modfiles/)。需内嵌模组时，使用项目的 NeoForge Jar-in-Jar 配置和匹配目标的同一坐标。发布坐标与历史版本见[多版本构建](multiversion.md#发布)。

NeoForge 1.20.2 至 1.20.4 的项目如果已加载 Kotlin for Forge 4，开发运行和内嵌依赖都应使用 `kff` 分类包。例如 `work.nekow:particledrawing-neoforge-1.20.4:<version>:kff`。Kotlin for Forge 的最低版本见[安装](#安装)。

在 Forge 上，开发环境选对应 Minecraft 版本的 Forge 包。1.20 至 1.20.4 的正式包使用 SRG 名称，依赖交给 ForgeGradle 做开发环境重映射。使用本仓库源码构建时，也可直接用同一版本的 `-unobfuscated.jar` 编译，发布和安装时按[安装](#安装)选择主包或 `-kff.jar`。
Forge 各目标以及 NeoForge 1.20.1 至 1.20.4 的依赖声明放在 `META-INF/mods.toml`。Forge 以及 1.20.1 至 1.20.3 的 NeoForge 把示例中的 `type = "required"` 换成 `mandatory = true`。NeoForge 1.20.5 起使用上面的 `neoforge.mods.toml`。

Fabric 模组使用对应版本的 Fabric JAR，在 Loom 中通过 `modImplementation(files("libs/<Fabric JAR>"))`
引入 1.20 和 1.21 系列构建。26.x 的 Loom 工程使用 `implementation(files("libs/<Fabric JAR>"))`。
在 `fabric.mod.json` 的 `depends` 中加入 `"particledrawing": "*"`。构建命令见 [Fabric 构建](multiversion.md#fabric)。

Forge、NeoForge Jar-in-Jar 和 Fabric Loom `include` 内嵌加载时自动进入库模式。库模式保留粒子 API、联机载荷、运行时事件和渲染。独立加载时启用 `/pdraw`、客户端命令补全、`#particledrawing:block_place` 数据包函数和动画目录自动同步。API 播放动画仍会随播放请求下发所需动画数据。

### 仅在本机绘制

在客户端模组的按键或游戏事件中，取得当前的 `Minecraft.getInstance().level`。确认关卡非空，在客户端主线程调用一次下面的函数。圆环会在 80 刻后消失。换维度或断线后丢弃旧句柄，进入新关卡再创建。

```kotlin
import net.minecraft.client.multiplayer.ClientLevel
import net.minecraft.world.phys.Vec3
import work.nekow.particledrawing.api.ClientParticles
import work.nekow.particledrawing.api.Draw
import work.nekow.particledrawing.api.ParticleGroup

fun localRing(level: ClientLevel, center: Vec3): ParticleGroup =
    Draw.circle(ClientParticles.of(level), center, 1.5, 32, lifetime = 80)
```

```java
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.world.phys.Vec3;
import work.nekow.particledrawing.api.ClientParticles;
import work.nekow.particledrawing.api.Draw;
import work.nekow.particledrawing.api.ParticleGroup;

public final class LocalEffect {
    public static ParticleGroup localRing(ClientLevel level, Vec3 center) {
        return Draw.circle(ClientParticles.of(level), center, 1.5, 32).destroyAfter(80);
    }
}
```

把访问 `Minecraft` 和 `ClientLevel` 的代码放在客户端入口。共用的绘制函数只接收 `ParticleManager`，由调用端选择可见范围。即使服务器装了 ParticleDrawing，`ClientParticles.of(level)` 也始终只在本机绘制。需要共享时，在服务端事件中使用下面的入口。

### Kotlin 的第一个圆环

从现有的服务端命令、游戏事件或物品逻辑传入 `ServerLevel` 和 Minecraft 原生 `Vec3`。在该事件的服务端主线程调用函数。圆环以传入坐标为中心，寿命 80 刻，可用返回的组句柄提前取消。

```kotlin
import net.minecraft.server.level.ServerLevel
import net.minecraft.world.phys.Vec3
import work.nekow.particledrawing.api.Draw
import work.nekow.particledrawing.api.ParticleGroup
import work.nekow.particledrawing.api.ParticleManager

fun drawRing(level: ServerLevel, center: Vec3): ParticleGroup =
    Draw.circle(ParticleManager.of(level), center, radius = 1.5, count = 32, lifetime = 80)
```

### Java 的第一个圆环

Java 使用普通静态方法和 Builder。短重载采用默认的无限寿命，本例安排组在 80 刻后删除。若事件只提供 `Level`，先用 `instanceof ServerLevel` 匹配服务端世界，再调用此函数。

```java
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.phys.Vec3;
import work.nekow.particledrawing.api.Draw;
import work.nekow.particledrawing.api.ParticleGroup;
import work.nekow.particledrawing.api.ParticleManager;

public final class RingEffect {
    public static ParticleGroup drawRing(ServerLevel level, Vec3 center) {
        ParticleGroup ring = Draw.circle(ParticleManager.of(level), center, 1.5, 32);
        ring.destroyAfter(80);
        return ring;
    }
}
```

ParticleDrawing 不需要额外初始化。将效果创建放在一次性触发逻辑中，保留返回的句柄来执行 `remove()` 或追加动作。每刻变动的位置可由同一个发射器句柄更新锚点。需要客户端本地播放时，从客户端入口调用 `ClientEffects`。继续见 [Kotlin 与 Java 使用指南](guide.md) 和 [API 参考](api-reference.md)。
