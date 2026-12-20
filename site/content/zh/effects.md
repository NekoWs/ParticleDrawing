# 代码动画与特效

用代码生成关键帧，或将已导出的动画注册为可绑定锚点的特效。

## 创建关键帧动画

Kotlin 用 `Animation.create { … }`，Java 用 `Animation.builder().particle(…).track(…).build()`。粒子位置相对播放原点，轨道通过 ID 指定粒子，关键帧时间和粒子寿命用毫秒。下例让一个青色粒子在一秒内沿 X 移动 3 格。将代码放进已有的服务端回调，传入 `ServerLevel` 和原生 `Vec3` 原点。

```kotlin
import net.minecraft.server.level.ServerLevel
import net.minecraft.world.phys.Vec3
import work.nekow.particledrawing.animation.TrackPr
import work.nekow.particledrawing.api.Animation
import work.nekow.particledrawing.api.Color
import work.nekow.particledrawing.core.easing.EasingType

fun slide(level: ServerLevel, origin: Vec3): Animation =
    Animation.create {
        particle {
            id = "p0"
            color = Color.CYAN
            life = 1200
        }
        track {
            pr = TrackPr.POS_X
            ids = listOf("p0")
            keyframe(0, 0.0, EasingType.LINEAR)
            keyframe(1000, 3.0, EasingType.LINEAR)
        }
    }.play(level, origin)
```

对这次播放保留 `Animation` 对象，可用 `isActive()` 查询、`stop()` 停止。如果函数对象声明了 `radius` 变量，可以调用 `updateVariable("radius", "4")`。

## 注册并播放文件

`Effects.register(key, bytes)` 转交给 `EffectRegistry`，完整性校验失败时返回 `false`。用 `EffectRegistry.contains(key)` 检查登记。下例的 `Identifier` 适用于 26.x，1.21.1 使用 `ResourceLocation`。请先在服务端的动画目录安装 `magic_circle.pdrawc`。

```kotlin
import net.minecraft.resources.Identifier
import net.minecraft.server.level.ServerLevel
import net.minecraft.world.phys.Vec3
import work.nekow.particledrawing.animation.AnimationLoader
import work.nekow.particledrawing.api.Anchor
import work.nekow.particledrawing.api.Authority
import work.nekow.particledrawing.api.EffectHandle
import work.nekow.particledrawing.api.EffectOptions
import work.nekow.particledrawing.api.Effects

fun playCircle(level: ServerLevel, origin: Vec3): EffectHandle? {
    val bytes = AnimationLoader.load("magic_circle") ?: return null
    val key = Identifier.fromNamespaceAndPath("my_mod", "magic_circle")
    if (!Effects.register(key, bytes)) return null
    return Effects.play(key, level, Anchor.Fixed(origin), EffectOptions().authority(Authority.SERVER))
}
```

## 控制锚点与时间

`Anchor.Fixed(pos)` 固定原点，`Anchor.Entity(entityId, offset)` 跟随实体位置和朝向，`Anchor.Movable(pos, velocity)` 用于自定义投射物。用 `effect.updateAnchor(pos, velocity)` 更新可移动锚点。

创建时选择 `Authority.SERVER`，就可以用 `seek(ms)`、`pause()`、`resume()` 和 `setSpeed(multiplier)` 同步控制时间。用 `setParam("radius", 4.0)` 改动已声明的数值变量，用 `onFinished` 接收完成回调或用 `stop()` 提前结束。

## 客户端本地播放

客户端主线程可直接播放 `Animation.create` 构建的动画。保留构建代码中的 `Animation.create` 部分，使用下面的入口启动本地播放。

```kotlin
import net.minecraft.world.phys.Vec3
import work.nekow.particledrawing.api.Anchor
import work.nekow.particledrawing.api.Animation
import work.nekow.particledrawing.api.ClientEffectHandle
import work.nekow.particledrawing.api.ClientEffects
import work.nekow.particledrawing.api.EffectOptions

fun playLocal(animation: Animation, origin: Vec3): ClientEffectHandle? =
    ClientEffects.play(animation, Anchor.Fixed(origin), EffectOptions())
```

也可在客户端登记文件字节，然后调用 `ClientEffects.play(key, anchor, EffectOptions())`。缺少资产或解析失败时返回空值。播放句柄支持 `seek`、`pause`、`resume`、`setSpeed` 和 `stop`。效果仅在本机显示，无需服务端安装。
