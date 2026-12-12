# Shapes and sampling

Pick an outline, then choose how to distribute the particles. Raise `count` to close gaps in a ring or `look size` to make each point larger.

## Flat shapes

Use `axis xz` for a horizontal plane and `xy` or `yz` for a vertical one. Flat shapes default to XZ, except for the sine wave, which uses XY.

```pdraw
/pdraw draw path at ~ ~1 ~ radius 2 from 0 to 0.75 count 48 axis xy look gradient gold aqua
```

`path` measures endpoints in turns. Change `0.75` to `0.5` for a semicircle. Quick draw supplies the defaults below.

| Shape | Default geometry |
| --- | --- |
| `circle` | `radius 1.5 count 48` |
| `disc` | `radius 1.5 perimeter 48 layers 6` |
| `triangle`, `hexagram` | `radius 1.5 segments 12` |
| `rect` | `width 2 height 2 density 10`. Add `hollow` for an outline |
| `sin` | `width 3 height 0.75 cycles 1 count 48` |
| `path` | `radius 1.5 from 0 to 1 count 48` |

## Points, lines and solids

```pdraw
/pdraw draw cuboid at ~ ~2 ~ width 2 height 2 depth 2 density 8 edges look color aqua life 160 then spin 1 1 0 1
```

The wireframe shares one point at each corner. Remove `edges` to fill the volume. Before raising the sampling density of a solid, append `dryrun` to check the total.

| Shape | Controls |
| --- | --- |
| `dot`, `field` | One point or `count` particles at one position. A field also accepts initial `velocity` |
| `line`, `beam` | Set endpoints with `from ~ ~1 ~ to ~3 ~1 ~`. Lines default to 24 points. Adjust beam width with `thickness` |
| `sphere` | `radius 1.5 count 128` |
| `helix` | `radius 1 height 2 turns 2 count 64` |
| `cuboid` | `width 2 height 2 depth 2 density 5`. Set all sides with `size` |

## Formulas and assets

`curve` and `expr` calculate positions relative to `at`, sampling 48 points by default. Here `sample.u` goes from 0 to 1, covering four blocks left to right and completing two waves.

```pdraw
/pdraw draw curve at ~ ~2 ~ count 80 "vec3(4*sample.u-2,sin(2*TAU*sample.u),0)" look gradient aqua gold
```

- Sample letters with `text "HI"`. The default height is two blocks with a target of 1,024 points. [Text and images](assets.md)
- Reference stored points in their original order with `pointset`. [Point sets and morphs](morph.md)
- For uneven spacing along a curve, try `max_gap` in [composed drawings](compose.md).
