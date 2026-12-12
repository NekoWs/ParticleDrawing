# Command reference

The entries below follow `/pdraw`. Type a space after a keyword and press Tab for available arguments and object names.

## Draw and animate

| Command | When to use it |
| --- | --- |
| `draw <shape>` | [Try a shape](geometry.md) with a default lifetime of 100 ticks |
| `particle draw <shape>` | [Declare the geometry](commands.md), combine shapes with `also` and add actions with `then` |
| `particle group <name> status` | Inspect [group and animation](motion.md) progress |
| `particle pointset define` | Save points for [morphs](morph.md) and repeated drawings |
| `particle compose` | Build [loops, paths and ribbons](compose.md) |

```text
/pdraw draw <shape> [as <name>] [at <x> <y> <z>] [geometry] [look ...] [life <ticks>] [stagger <ticks>] [enter ...] [also ...] [then ...] [dryrun]
```

Replace values in angle brackets. Square brackets mark optional parts. `line` and `beam` take endpoints with `from` and `to`. Names are case-sensitive and accept 1–64 ASCII letters, digits, underscores, dots, colons or hyphens.

## Common options and units

| Option | Units and meaning |
| --- | --- |
| `at`, `group_pivot` | World coordinates for the spawn origin and pivot respectively |
| `count`, `segments`, `density` | Integer sample count, subdivisions or density |
| `look color`, `gradient` | Named color, `#RRGGBB`, `#RRGGBBAA` or two gradient endpoints |
| `look size`, `size_world` | Uniform size or width and height in blocks |
| `life`, `delay`, `stagger` | Game ticks, normally 20 per second. A drawing with `life -1` persists until cleared |
| `rotate`, `spin` | Angle in degrees, continuous speed in degrees per tick. Trig functions take radians |
| `time.s`, `time.ms` | Seconds and milliseconds in [formulas](formulas.md) |
| `velocity`, `acceleration` | Blocks per tick and blocks per tick² |

## Emit and clean up

| Command | Purpose |
| --- | --- |
| `particle emitter <name>` | Declare an [emitter](emitters.md). Append `start` or `burst` to run it immediately |
| `particle template`, `particle use` | Save and instantiate [parameterized templates](recipes.md) |
| `particle start`, `particle burst` | Run an existing configuration continuously or for one pass |
| `particle stop <name>` | Stop emission and let live particles expire |
| `particle clear emitter <name>` | Remove all instances and keep the configuration |
| `particle clear group <name>` | Clear members and pending actions, retaining an explicit name and initial pivot |
| `particle delete` | Specify `emitter`, `group` or `template` and its name to remove the object |

Names resolve in the current dimension. Test cleanup on a single name first. For batch operations, `*` matches any number of characters and `?` matches one. Use a prefix unique to your effect.

## World, camera and help

| Entry | Read more |
| --- | --- |
| `particle bind`, `particle field` | [Entity events and force fields](bindings.md) |
| `runtime` | [Instances, guards and budgets](runtime.md) |
| `texture`, `light` | [Assets](assets.md) and [lighting](lighting.md) |
| `animation`, `camera` | [Timeline files](animation.md) and [free camera](camera.md) |
| `help`, `help examples` | In-game index and examples |

```chat
/pdraw help cmd draw
```

See the [full command specification in Chinese](https://github.com/NekoWs/ParticleDrawing/blob/master/doc/command-v2-design.md) for argument combinations, errors and migration rules.
