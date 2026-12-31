# 模组 API 入门

在已有的模组工程里加入 ParticleDrawing，从服务端或客户端事件画出第一个圆环。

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

Fabric 将对应的 JAR 放进 `libs/`。Loom 的 1.20 和 1.21 系列使用 `modImplementation(files("libs/<Fabric JAR>"))`，26.x 使用 `implementation(files("libs/<Fabric JAR>"))`。在 `fabric.mod.json` 的 `depends` 中加入 `"particledrawing": "*"`。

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

## 让圆环上的粒子变大变小

把 `Draw.circle` 返回的组传给下面的函数。用 `SIZE` 保持环半径不变，换成 `DISTANCE` 只改变半径。旧 `pulse` 可直接改成三参数 `oscillate`，仍用三角波同时缩放两者。

```kotlin
import work.nekow.particledrawing.api.*

fun breathe(group: ParticleGroup) =
    group.oscillate(1.8f, 20, 3, OscillationChannel.SIZE, OscillationWave.SINE)
```

## 让运动中的粒子退场

下面的写法与 `group.shrinkAndRemove(6.ticks, Ease.IN_OUT)` 等价。粒子继续运动，尺寸和光强一起退到零。改用 `SIZE` 或 `LIGHT` 可以只收束一个通道，再移除整组。

```kotlin
import work.nekow.particledrawing.api.*

fun finish(group: ParticleGroup) = group.exit {
    fade(ExitChannels.SIZE_AND_LIGHT, 6.ticks, Ease.IN_OUT)
    removeWhenComplete()
}
```

## 在客户端画圆

从客户端主线程的回调传入当前关卡。`ClientParticles.of(level)` 返回同一套 `ParticleManager` API，可配合 `Draw`、粒子组、发射器和点源使用。效果只在本机显示，即使服务器未安装 ParticleDrawing 也能使用。更换关卡后重新取得管理器。

```kotlin
import net.minecraft.client.multiplayer.ClientLevel
import net.minecraft.world.phys.Vec3
import work.nekow.particledrawing.api.ClientParticles
import work.nekow.particledrawing.api.Draw
import work.nekow.particledrawing.api.ParticleGroup

fun drawLocalRing(level: ClientLevel, center: Vec3): ParticleGroup =
    Draw.circle(ClientParticles.of(level), center, radius = 1.5, count = 32, lifetime = 80)
```

Java 同样可以调用 `ClientParticles.of(level)` 并传给 `Draw.circle`。NeoForge 的纯客户端模组可将依赖声明中的 `side` 设为 `"CLIENT"`。Fabric 的纯客户端模组可将自身 `environment` 设为 `"client"`。

## 启动配方

下面的本机配方沿用发射块的自动选路。要让后进入视距的玩家收到当前状态，改在服务端调用 `ParticleSources.launch` 并传入 `SourceLaunch.synced()`。

```kotlin
import net.minecraft.world.level.Level
import work.nekow.particledrawing.api.*

fun play(level: Level, recipe: ParticleRecipe, anchor: RecipeAnchor): ClientSourceHandle =
    ClientSources.launch(level, recipe, anchor, SourceLaunch.automatic())
```

## 推开附近的粒子

传入同一关卡的来源句柄和世界坐标 `hit`。这次冲击只改变当前速度，后续运动仍由原配方计算。

```kotlin
import net.minecraft.world.level.Level
import work.nekow.particledrawing.api.*
import work.nekow.particledrawing.math.Vec3

fun push(level: Level, handles: List<ClientSourceHandle>, hit: Vec3) {
    val cloud = ClientSources.select(level, handles).world()
    cloud.once(ParticleRegion.sphere(hit, 4.0),
        RegionVector.outward(0.8), RegionWeight.smooth(0.6))
}
```

已有线段冲量 `spec` 可写成 `source.select().local().once(spec.asKick())`。`local()` 按每个来源的相对坐标计算。共享效果用 `ParticleSources.select(serverLevel, handles)`。区域作用支持标准和实例模式，GPU 弹道与服务端逐粒同步模式不支持。

## 让同一颗雨滴按落点播放效果

在开启方块和液体碰撞的配方中，把涟漪放在通用溅射规则前面。下面的 `ripple` 和 `splash` 都是子配方。

```kotlin
val water = RecipeEmission(
    ParticleEvent.CONTACT, ripple, surface = RecipeCollision.LIQUID,
    decalRadius = 0.75, removeParent = true, stopPropagation = true
).forMaterials(ResourceId.parse("minecraft:water"), ResourceId.parse("minecraft:flowing_water"))

val rain = base.copy(
    collision = RecipeCollision.SOLID_AND_LIQUID,
    emissions = water + RecipeEmission(ParticleEvent.CONTACT, splash, removeParent = true)
)
```

`removeParent` 只负责移除父粒子。`stopPropagation` 才会跳过同一次接触的后续规则。贴花默认可以落在方块和液体上，用 `surface` 限定类型。[完整示例及导入](https://github.com/NekoWs/ParticleDrawing/blob/master/doc/api-reference.md#在液面画涟漪)

竖向雨线贴图可用 `ParticleVisual().velocityStretch(VelocityStretch.Axis.Y, 0.6)`。默认沿 X 轴拉伸横向贴图。寿命曲线默认乘以出生透明度，`rain.withAbsoluteAlpha(curves)` 返回出生透明度为 1 的新配方，让曲线直接给出透明度。

## 内嵌库模式

Forge、NeoForge Jar-in-Jar 或 Fabric Loom `include` 加载内嵌构建时自动进入库模式。粒子 API、网络、渲染和运行时事件仍可用。聊天命令、客户端命令补全、动画目录自动同步和区块放置函数标签由独立加载的构建提供。服务端 API 播放仍按需发送动画数据。继续查看[粒子与组](groups.md)和[代码动画](effects.md)。
