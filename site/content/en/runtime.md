# Atomic runtime

Give blocks or entities instances you can inspect and remove.

## Save a definition and create a member

Stand on a full block and run these commands from a [data pack function](datapacks.md). The instance creates a member for the block below you and samples its collision faces. Lower `footprint` for denser sampling.

```mcfunction
pdraw particle emitter runtime_surface sample count 1 look style soft_dot size 0.08 life 20 rate 4
pdraw runtime definition save pd_demo:runtime_surface from emitter runtime_surface
pdraw runtime instantiate pd_demo:runtime_surface as runtime_demo at ~ ~-1 ~ from block ~ ~-1 ~ bind per_member sample surface footprint 0.35
pdraw runtime instance inspect runtime_demo
```

Definitions are saved with the world. `from emitter` reads the current dimension's emitter configuration at instantiation. To recreate the configuration after restart, save a separate definition with `command <creation command>` and set the load order with `depends`. Members can also come from a region, point set, or nearby entities. `bind per_member` gives each member its own source. `bind merged` combines point or surface samples and rebuilds the source when membership changes.

## Tie a member to a block with a guard

This guard checks the block each tick and retires the member when the block becomes air. An unloaded chunk or a depleted query budget leaves the member in place. Periodic guards can read the state after a break has completed.

```chat
/pdraw runtime guard add runtime_demo member "*" retire when "member.present == 0" cadence 1
```

## Limit delivery and cost

Use `runtime visibility runtime_demo range 24` to limit delivery by distance within the dimension. Use `runtime lod runtime_demo full 16 reduced 24 frozen 32` to reduce work with distance. Thawing rebinds the source, which can respawn particles. Use `runtime metrics instance runtime_demo` to check costs, then set a `queries_per_tick` or `births_per_tick` budget. The latter is charged by sample count when a source is bound.

## Stop and remove the instance

`runtime instance stop runtime_demo` stops new births and lets particles expire. These commands remove the instance and its members immediately, then delete the definition and emitter configuration. Remove any dependent definitions before deleting this one.

```mcfunction
pdraw runtime instance remove runtime_demo
pdraw runtime definition delete pd_demo:runtime_surface
pdraw particle delete emitter runtime_surface
```

[Full runtime reference (Chinese)](https://github.com/NekoWs/ParticleDrawing/blob/master/doc/atomic-runtime.md).
