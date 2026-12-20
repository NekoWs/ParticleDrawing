# 快速开始

## 安装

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

NeoForge 和 Fabric 均支持表中的 Minecraft 版本。Fabric 需要安装对应版本的 Fabric API。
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

Fabric 模组使用对应版本的 Fabric JAR，在 Loom 中通过 `modImplementation(files("libs/<Fabric JAR>"))`
引入 1.21 系列构建。26.x 的 Loom 工程使用 `implementation(files("libs/<Fabric JAR>"))`。
在 `fabric.mod.json` 的 `depends` 中加入 `"particledrawing": "*"`。构建命令见 [Fabric 构建](multiversion.md#fabric)。

NeoForge Jar-in-Jar 和 Fabric Loom `include` 内嵌加载时自动进入库模式。库模式保留粒子 API、联机载荷、运行时事件和渲染。独立加载时启用 `/pdraw`、客户端命令补全、`#particledrawing:block_place` 数据包函数和动画目录自动同步。API 播放动画仍会随播放请求下发所需动画数据。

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
