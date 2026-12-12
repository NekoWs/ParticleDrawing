# 模组 API 入门

在已有的模组工程里加入 ParticleDrawing，从服务端事件画出第一个圆环。

## 添加 Gradle 依赖

NeoForge 使用 Maven Central。下例以 Minecraft 26.3 和 Kotlin DSL 为例，将 `<version>` 换成目标游戏版本的发布号。开发启动要把 `localRuntime` 接入运行时。以独立依赖发布时，用户也要安装对应构建。

```kotlin
repositories {
    mavenCentral()
}

dependencies {
    compileOnly("work.nekow:particledrawing-neoforge-26.3:<version>")
    localRuntime("work.nekow:particledrawing-neoforge-26.3:<version>")
}
```

在 `META-INF/neoforge.mods.toml` 中声明依赖，将 `my_mod` 换成自己的模组 ID。

```toml
[[dependencies.my_mod]]
modId = "particledrawing"
type = "required"
ordering = "AFTER"
side = "BOTH"
```

Fabric 将对应的 JAR 放进 `libs/`。Loom 的 1.21 系列使用 `modImplementation(files("libs/<Fabric JAR>"))`，26.x 使用 `implementation(files("libs/<Fabric JAR>"))`。在 `fabric.mod.json` 的 `depends` 中加入 `"particledrawing": "*"`。

## Kotlin 画圆

从已有的服务端命令、物品或游戏事件回调传入服务端世界和玩家附近的世界坐标。只调用一次，圆环存活 80 游戏刻。

```kotlin
import net.minecraft.server.level.ServerLevel
import net.minecraft.world.phys.Vec3
import work.nekow.particledrawing.api.Draw
import work.nekow.particledrawing.api.ParticleGroup
import work.nekow.particledrawing.api.ParticleManager

fun drawRing(level: ServerLevel, center: Vec3): ParticleGroup =
    Draw.circle(ParticleManager.of(level), center, radius = 1.5, count = 32, lifetime = 80)
```

## Java 画圆

Java 的四参数重载使用默认寿命，用 `destroyAfter(80)` 安排清理。若回调只提供 `Level`，先用 `instanceof ServerLevel` 筛选服务端世界，在主线程调用。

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

## 内嵌库模式

NeoForge Jar-in-Jar 或 Fabric Loom `include` 加载内嵌构建时自动进入库模式。粒子 API、网络、渲染和运行时事件仍可用。聊天命令、客户端命令补全、动画目录自动同步和区块放置函数标签由独立加载的构建提供。API 播放仍按需发送动画数据。继续查看[粒子与组](groups.md)和[代码动画](effects.md)。
