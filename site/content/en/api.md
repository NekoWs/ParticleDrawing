# Mod API quickstart

Add ParticleDrawing to an existing mod, then draw a ring from a server or client event.

## Add a Gradle dependency

NeoForge uses Maven Central. This Kotlin DSL example targets Minecraft 26.3. Replace `<version>` with a release for your Minecraft version. Wire `localRuntime` into your development runtime. If you ship ParticleDrawing as a separate dependency, your users also need the matching build.

```kotlin
repositories {
    mavenCentral()
}

dependencies {
    compileOnly("work.nekow:particledrawing-neoforge-26.3:<version>")
    localRuntime("work.nekow:particledrawing-neoforge-26.3:<version>")
}
```

Declare the dependency in `META-INF/neoforge.mods.toml`. Replace `my_mod` with your mod ID.

```toml
[[dependencies.my_mod]]
modId = "particledrawing"
type = "required"
ordering = "AFTER"
side = "BOTH"
```

On Fabric, place the matching JAR in `libs/`. Use `modImplementation(files("libs/<Fabric JAR>"))` with Loom on 1.20.x and 1.21.x, or `implementation(files("libs/<Fabric JAR>"))` on 26.x. Add `"particledrawing": "*"` to `depends` in `fabric.mod.json`.

## Draw a ring in Kotlin

Pass a server world and a world position near the player from your existing server command, item, or event callback. Call the function once. The ring lasts 80 game ticks.

```kotlin
import net.minecraft.server.level.ServerLevel
import net.minecraft.world.phys.Vec3
import work.nekow.particledrawing.api.Draw
import work.nekow.particledrawing.api.ParticleGroup
import work.nekow.particledrawing.api.ParticleManager

fun drawRing(level: ServerLevel, center: Vec3): ParticleGroup =
    Draw.circle(ParticleManager.of(level), center, radius = 1.5, count = 32, lifetime = 80)
```

## Draw a ring in Java

Java’s four-argument overload uses the default lifetime. Schedule removal with `destroyAfter(80)`. If the callback provides only a `Level`, use `instanceof ServerLevel` and call the method on the server thread.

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

## Change particle size without moving the ring

Pass the group returned by `Draw.circle`. Use `DISTANCE` to change the radius instead. The three-argument `oscillate` call keeps the triangular wave and both channels of the old `pulse` call.

```kotlin
import work.nekow.particledrawing.api.*

fun breathe(group: ParticleGroup) =
    group.oscillate(1.8f, 20, 3, OscillationChannel.SIZE, OscillationWave.SINE)
```

## End a moving effect

The group keeps moving as its particles shrink and their light fades. This replaces `group.shrinkAndRemove(6.ticks, Ease.IN_OUT)`. Pick `SIZE` or `LIGHT` to fade just one channel before removing the group.

```kotlin
import work.nekow.particledrawing.api.*

fun finish(group: ParticleGroup) = group.exit {
    fade(ExitChannels.SIZE_AND_LIGHT, 6.ticks, Ease.IN_OUT)
    removeWhenComplete()
}
```

## Draw a ring locally

Pass the current level from a callback on the client thread. `ClientParticles.of(level)` exposes the same `ParticleManager` API for `Draw`, particle groups, emitters and point sources. Effects appear only on the local client, even on servers without ParticleDrawing. Get a new manager after changing levels.

```kotlin
import net.minecraft.client.multiplayer.ClientLevel
import net.minecraft.world.phys.Vec3
import work.nekow.particledrawing.api.ClientParticles
import work.nekow.particledrawing.api.Draw
import work.nekow.particledrawing.api.ParticleGroup

fun drawLocalRing(level: ClientLevel, center: Vec3): ParticleGroup =
    Draw.circle(ClientParticles.of(level), center, radius = 1.5, count = 32, lifetime = 80)
```

Java can also pass `ClientParticles.of(level)` to `Draw.circle`. Client-only NeoForge mods can set the dependency `side` to `"CLIENT"`. Client-only Fabric mods can set their own `environment` to `"client"`.

## Start a recipe

Use the same automatic selection as an emitter block. For a shared simulation that sends current state to new viewers, use `ParticleSources.launch` on the server with `SourceLaunch.synced()`.

```kotlin
import net.minecraft.world.level.Level
import work.nekow.particledrawing.api.*

fun play(level: Level, recipe: ParticleRecipe, anchor: RecipeAnchor): ClientSourceHandle =
    ClientSources.launch(level, recipe, anchor, SourceLaunch.automatic())
```

## Push nearby particles outward

Pass the source handles from one level and a world-space hit position. The kick changes velocity once. The recipe continues to control subsequent motion.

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

For an existing segment impulse `spec`, use `source.select().local().once(spec.asKick())`. The `local()` coordinates are relative to each source. For shared effects, start with `ParticleSources.select(serverLevel, handles)`. Regions support standard and instanced sources. GPU bursts and server-simulated sources reject them.

## Choose an effect at the point of contact

For raindrops that collide with both blocks and liquids, put the water ripple before the general splash. Both `ripple` and `splash` are child recipes.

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

`removeParent` removes the parent particle. Set `stopPropagation` to skip subsequent rules for the same contact. Decals can land on blocks and liquids by default. Use `surface` to select one. Import `RecipeCollision` from `work.nekow.particledrawing.animation.recipe` and `ResourceId` from `work.nekow.particledrawing.math`.

For a vertical rain texture, use `ParticleVisual().velocityStretch(VelocityStretch.Axis.Y, 0.6)`. Horizontal textures use the default X axis. Life curves multiply the birth alpha by default. `rain.withAbsoluteAlpha(curves)` returns a recipe with birth alpha set to 1 so the curve controls opacity directly.

## Embedded library mode

Forge and NeoForge Jar-in-Jar and Fabric Loom `include` automatically use library mode for embedded builds. The particle API, networking, rendering, and runtime events are available. A standalone installation supplies chat commands, client command completion, automatic animation directory sync, and the block placement function tag. Server API playback sends animation data on demand. Continue with [particles and groups](groups.md) and [animation in code](effects.md).
