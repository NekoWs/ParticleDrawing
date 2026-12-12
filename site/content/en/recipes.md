# Recipes

Separate birth, simulation, and rendering stages with blocks, and reuse flat emitter configurations with templates.

## Make a block emitter

This emitter records `start` when each particle is born, increments `height` each tick, and evaluates the orbit and opacity at render time. Run the command from a [data pack](datapacks.md) function. You can append `dryrun` to check it first.

```pdraw-function
pdraw particle emitter recipe_orbit at ~ ~1 ~ { emit burst count 48; life 60 ticks; init { let start = math.tau*sample.u; }; state { height = 0; }; tick { height = height + 0.015; }; frame { pos = polar(1,start+time.s,height); color.a = 1-particle.progress; }; look { style soft_dot; size 0.15; }; }
```

Replace `emit burst count 48` with `emit stream rate 4 max 80` for continuous emission. Run `/pdraw particle delete emitter recipe_orbit` to clean up.

## Choose where state belongs

The `init` block runs once at birth, and later blocks can read its `let` declarations. Store values that change between ticks in `state`. Every `tick` assignment reads the previous state, then the writes are committed together. `frame` reads the latest simulation result and can override position, color, or scale at render time. Use `time.s` for a shared rotation clock and `particle.progress` for individual fades. Blocks with frame formulas evaluate on clients.

## Make a template from a flat recipe

This template sets a default height of 1, which the playback command overrides to 2. Relative coordinates are resolved when you run `use`. It expands `arg` parameters, clears inherited fields with `without`, then applies explicit overrides. Template edits affect future configurations.

```pdraw-function
pdraw particle template recipe_dot param height 1 sample count 1 spawn vec3(0,{height},0) look color aqua life 40
pdraw particle use recipe_dot as recipe_high arg height 2 look color gold burst
```

## Edit a live configuration

Use `emitter inspect` to check the current configuration. `emitter edit` updates supported fields while preserving existing particles, progress, and state. To change sample layout or state fields, clear the emitter and rebuild it. To edit existing particles, save a `with change` assignment and run `emitter apply`. Add `where` to select a subset. `emitter remove_selected` uses the same selection to remove particles.

```mcfunction
pdraw particle emitter edit recipe_high with change color.a 0.4
pdraw particle emitter apply recipe_high where "particle.ageTicks < 30"
pdraw particle delete emitter recipe_high
pdraw particle delete template recipe_dot
```

See [Block emitters (Chinese)](https://github.com/NekoWs/ParticleDrawing/blob/master/doc/emitter-block.md) and [Emitter configuration](emitters.md).
