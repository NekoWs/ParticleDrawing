# Animation and effects in code

Build a keyframed timeline in code or register an exported animation as an anchored effect.

## Build a keyframed animation

Use `Animation.create { … }` in Kotlin or `Animation.builder().particle(…).track(…).build()` in Java. Positions are relative to the playback origin. Tracks target particle IDs, and keyframe times and particle lifetimes are in milliseconds. This example moves a cyan particle three blocks along X in one second. Call it from an existing server callback with a `ServerLevel` and native `Vec3` origin.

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

Keep the returned `Animation` for this playback. Use `isActive()` to check its state and `stop()` to end it. If a function object declares a variable named `radius`, call `updateVariable("radius", "4")`.

## Register and play a file

`Effects.register(key, bytes)` delegates to `EffectRegistry` and returns `false` if the integrity check fails. Check registration with `EffectRegistry.contains(key)`. This example uses `Identifier` on 26.x. On 1.21.1, use `ResourceLocation`. Place `magic_circle.pdrawc` in the server animation directory first.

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

## Control anchors and timing

`Anchor.Fixed(pos)` fixes the origin. `Anchor.Entity(entityId, offset)` follows an entity’s position and orientation. `Anchor.Movable(pos, velocity)` suits custom projectiles. Call `effect.updateAnchor(pos, velocity)` to update a movable anchor.

Choose `Authority.SERVER` at creation to synchronize `seek(ms)`, `pause()`, `resume()`, and `setSpeed(multiplier)`. Use `setParam("radius", 4.0)` to change a declared numeric variable. Receive completion via `onFinished` or end playback early with `stop()`.

## Play locally on a client

Play an animation constructed with `Animation.create` directly on the client thread. Keep the `Animation.create` portion of the earlier example and use the following entry point to start local playback.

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

You can also register file bytes on the client, then call `ClientEffects.play(key, anchor, EffectOptions())`. It returns null if the asset is missing or cannot be parsed. The playback handle supports `seek`, `pause`, `resume`, `setSpeed`, and `stop`. Effects are visible only to the local player and require no server installation.
