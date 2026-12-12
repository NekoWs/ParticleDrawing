# Compositions

Combine points, curves, and ribbons in one command with a shared origin and appearance.

## Start with a ribbon

This command draws a continuous ribbon along a sine curve. Switch to `render points` for separate dots. Ribbons need at least two samples and connect adjacent samples within the same shape. Set a fixed width with an option such as `look { size 0.18; }`.

```pdraw
/pdraw particle compose wave at ~ ~1 ~ { draw curve vec3(sample.u*4,sin(math.tau*sample.u),0) render ribbon samples 32; life 80; }
```

## Repeat a shape

`repeat 3 as ring { ... }` provides the zero-based `ring.index`, the total `ring.count`, and normalized progress `ring.u`. Nested shapes inherit outer `let` values and `look` settings and can override individual appearance fields. Lower `max_gap` for denser sampling. The layout is calculated at time zero and reused in later frames. Ribbon copies share a sampling table, while point copies can subdivide independently.

```pdraw
/pdraw particle compose rings at ~ ~1 ~ { repeat 3 as ring { let r = 0.6*(ring.index+1); draw curve polar(r,math.tau*sample.u) render points max_gap 0.12; }; life 80; }
```

## Place shapes along a path

`path circle plane xz radius 2` defines a circular path. `along path` spaces its shapes evenly without repeating the start. `draw line radial` draws a tick mark along the radius. Adjust `count 16` to change the mark density. Use `draw path at (0.25) render points samples 1` to place a single point, or `draw path from (0.98) to (1.02) render ribbon samples 12` to draw an arc across the seam.

```mcfunction
pdraw particle compose track_demo at ~ ~1 ~ { path circle plane xz radius 2; along path count 16 as mark { draw line radial from -0.15 to 0.15 render ribbon samples 2; }; life 80; }
```

## Keep samples that match

This grid keeps points between 1 and 2 blocks from its local origin. The filter uses the initial geometry before offsets, rotations, or path placement. Kept points retain their original indices. To show or hide points during playback, use a dynamic `look { alpha = ...; }` formula.

```pdraw
/pdraw particle compose floor_ring at ~ ~0.2 ~ { draw grid from -2 0 -2 to 2 0 2 step 0.15 where (length(sample.pos)>=1 && length(sample.pos)<=2) render points; life 80; }
```

## Check counts and clean up

Append `dryrun` to see the retained sample count. The composition limit counts candidates before filtering. A larger grid step or fewer copies will reduce that count. Each `draw` creates a batch named after the composition, with suffixes such as `.2` and `.3` for later batches. Use `emitter inspect` to inspect a batch and `delete emitter` to remove it by name. [Composition reference (Chinese)](https://github.com/NekoWs/ParticleDrawing/blob/master/doc/composed-drawing.md).
