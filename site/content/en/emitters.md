# Emitters

Choose where to spawn with sampling, then set the pace and lifetime to control how many particles coexist.

## Save a configuration and start it

Run these lines in order, adding a slash to each one if using game chat. The first saves an emitter that sends soft dots upward, the second starts it, and the third shows its configuration. Increase `rate` for more attempts per emission, or increase `interval` for more time between emissions. `max` caps the number alive, so a full emitter waits for room.

```pdraw-function
pdraw particle emitter lift at ~ ~1 ~ sample count 1 move vec3(0,0.04,0) look style soft_dot life 20 rate 1 interval 3 max 12
pdraw particle start lift
pdraw particle emitter inspect lift
```

## Switch sample sources

`sample count` supplies a candidate count, `sample range` passes a sequence of values to formulas, and `sample grid` places points at regular intervals. Use `sample curve` with `count` or `adaptive max_gap` to sample a curve. Add `live` to update its shape over time. A curve uses its own `duration` for playback. Other sources include text, images, meshes, and named point sets. See [Assets](assets.md).

```pdraw
/pdraw particle emitter seed_ring at ~ ~1 ~ sample count 24 spawn polar(1,math.tau*sample.ordinal/sample.count) look style soft_dot life 40 rate all burst
```

## Set an emission window

`start` loops through the samples, while `burst` makes one pass, which can take several ticks. `window 20 for 1` emits on tick 20 only. The end boundary is exclusive. Use `rate all` and `max all` to fit the entire batch into that window. Each particle's lifetime starts at birth and is set by `life`.

## Inspect instance rendering

With the standalone mod, type `/pdperf on` in client chat. Run an emitter and type `/pdperf`. Get the short ID with `/pdraw particle emitter inspect lift` and use `/pdperf show <ID>` to select that source. Check recent changes with `/pdperf history` and turn diagnostics off with `/pdperf off`.

For a large batch of full-bright square particles, try `rate all max all window 0 until 1 start instanced`. Tick updates to `scale` and RGB can keep the direct path. If 100 members become translucent, only those 100 need separate sorting. When you turn away, `culled` means off-screen draws were skipped while simulation continued.

## Set the anchor and emission method

Omit `at` to use the command position. `at @s offset 0 1 0 local` uses a single entity's facing to compute the offset. Add `follow true` to move existing particles with the current anchor. For a trail, use distance-based emission with `spacing 0.2` and leave `follow` at its default of `false`. `at emitter <name>` reuses an anchor in the same dimension. Remove references to an anchor before deleting it.

## Project a decal onto water

Hover one block above water in creative mode and run both commands. The falling particle leaves a pale blue spot where it hits the surface.

```mcfunction
pdraw particle emitter mark sample count 1 look style soft_dot color aqua glow additive life 16
pdraw particle emitter drop at ~ ~3 ~ sample count 1 spawn set velocity vec3(0,-0.38,0) life 30 collide both with on contact mark surface liquid decal 0.4 remove_parent stop_propagation burst
```

`collide both` detects blocks and liquids. The `surface liquid` filter selects liquid hits. `remove_parent` removes the raindrop. Add `stop_propagation` to skip later rules for the same contact.

## Stop and remove an emitter

`/pdraw particle stop lift` prevents new births and lets the existing particles expire. Use `/pdraw particle clear emitter lift` to clear instances immediately and keep the configuration, or `/pdraw particle delete emitter lift` to remove both. Successfully replacing a configuration with a command of the same name clears its old instances.
