# Bindings and interactions

Attach effects to entities and use events, force fields, and collisions to react to the scene.

## Bind an effect to an entity

Define trail and impact templates in the game, then run the binding command as an arrow. To bind arrows already flying nearby, run the third line before they hit. For arrows spawned by a map script, bind them immediately after spawning.

```mcfunction
pdraw particle template bind_trail sample count 1 look style soft_dot color aqua size 0.10 life 9 max 160 spacing 0.20
pdraw particle template bind_impact sample count 16 spawn set velocity polar(0.14,math.tau*sample.ordinal/sample.count,0.09) move set acceleration.y -0.016 look color gold life 12 rate 16
execute as @e[type=minecraft:arrow,distance=..64,nbt={inGround:0b}] at @s run pdraw particle bind bind_demo emit bind_trail on impact burst bind_impact stop
```

Templates need finite lifetimes. When the entity leaves the level, continuous emission stops and the binding is cleared. Binding the same name again on an entity preserves its current state.

## Choose an event

`impact` uses the point where a projectile hits an entity or block. `death` uses the position where a living entity dies. Each event fires once by default. Add `each` for repeated triggers and `stop` to stop continuous emission for that binding. A recipe's `with on contact <child recipe>` triggers a child effect on particle contact.

## Move particles with a force field

Create a wind field with a radius of 6 blocks, then read its X acceleration in the movement formula. `falloff 2` weakens the force more rapidly toward the edge. Use `vortex` for rotation, `attract` for attraction or repulsion, or `turbulence` for noise.

```pdraw-function
pdraw particle field wind "pd_demo:bind_wind" 6 0.02 1,0,0 falloff 2
pdraw particle emitter bind_dots at ~ ~1 ~ sample count 8 move set acceleration.x field.acceleration.x look style soft_dot size 0.12 life 40 rate 8 burst
```

## Handle collisions and multiplayer sync

Add `collide solid bounce 0.35 friction 0.55` to an emitter to bounce particles off solid blocks. If fast particles pass through a surface, increase `steps` and test again. Standard and instanced modes simulate on each client. Use `start synced` or `burst synced` for server-authoritative particle state and events. Set both `rate` and `max` to 256 or below per source.

## Unbind and clean up

Run these commands in the dimension where you made the effect. `unbind` acts on the executing entity and lets existing particles expire.

```mcfunction
execute as @e[type=minecraft:arrow,distance=..64] run pdraw particle unbind bind_demo
pdraw particle delete template bind_trail
pdraw particle delete template bind_impact
pdraw particle delete emitter bind_dots
pdraw particle field remove pd_demo:bind_wind
```

[Command block example for multiple arrows (Chinese)](https://github.com/NekoWs/ParticleDrawing/blob/master/doc/particle-commands.md#多箭矢拖尾与命中).
