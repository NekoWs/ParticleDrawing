# Particles, groups, and emitters

Choose a particle API based on whether members change or particles need to spawn continuously. The examples below use the server entry point. Client mods can get a local manager with [`ClientParticles.of(level)`](api.md) and reuse the same particle and group interfaces.

## Spawn one particle

Call `ParticleManager.of(level)` with a `ServerLevel`. Create and update particles on the server thread. Minecraft’s native `Vec3` represents world coordinates in blocks. `spawn()` returns null when the server reaches its capacity.

```kotlin
val dot = ParticleManager.of(level).create()
    .position(pos).lifetime(40).spawn()

dot?.move(target, 10, EasingType.LINEAR)
```

The `move` target is an absolute position. Lifetime, delay, and motion duration use game ticks. Velocity uses blocks per tick, and acceleration uses blocks per tick squared. Call `remove()` for early cleanup. After a dimension change, get a manager for the new `ServerLevel`.

## Spawn and clean up a batch

`manager.spawnAllDetailed(specs: List<ParticleSpawnSpec>)` returns a result per input index so you can identify capacity rejections. For changing membership, use `ParticleBatch(manager)`. Call `batch.spawnAllDetailed(specs)` to spawn and track particles, or `add(handle)` to track an existing particle. Use `remove(handle)` to untrack a live particle, or `clear()` to destroy the batch’s particles and cancel pending spawns.

## Animate fixed members

Create an empty group with `manager.createGroup(pivot)` and populate it with calls such as `Draw.circle(..., group = group)`. Finalize membership before the first program goes out. Use `group.move(delta, ticks, Ease.LINEAR)` for relative movement and `delay(ticks)` to advance the sequence cursor. End with `fadeOut`, `destroyAfter(ticks)`, or `remove()`. With `followEntity(uuid, offset, local = true)`, the pivot offset rotates with the entity. See [morphing](morph.md) to rearrange members into a new shape.

## Emit along a moving object

Keep one `EmitterHandle` and update its anchor after the object moves. Spacing is measured in blocks. For time-based emission, use `interval(ticks)` or `intervalMs(ms)`. Live particles finish their lifetimes after you stop the emitter.

```kotlin
val trail = manager.emitter(Anchor.Fixed(pos)).spacing(0.25).life(12).spawn()
trail.updateAnchor(Anchor.Fixed(nextPos))
// Cleanup when the source disappears
trail.stop()
```

Datapacks can use [emitter commands](emitters.md). See the [repository API reference (Chinese)](https://github.com/NekoWs/ParticleDrawing/blob/master/doc/api-reference.md) for all signatures.
