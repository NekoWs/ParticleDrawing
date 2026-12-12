# Text, point sets, and morphing

Move the same particles between layouts. Start with formula slots, then use a reusable point set as the target.

## Bend a line into a ring

Scrub from tick 20 to tick 60. Change `ticks 40` to `ticks 10` and compare the transition speed.

```pdraw
/pdraw draw line from ~-2 ~2 ~ to ~2 ~2 ~ count 64 look gradient aqua gold size 0.1 life 120 then delay 20 then morph slots all "vec3(2*cos(TAU*i/n),2*sin(TAU*i/n),0)" ticks 40 space local
```

## Morph text into a ring

Stand on the south (+Z) side of the text and run this command. `size 2` sets the text height, and `look … size 0.08` sets each particle's size. The text holds for 20 ticks, then forms a ring over 40 ticks.

```chat
/pdraw particle draw text as morph_demo at ~ ~2 ~ text "HI" size 2 count 128 facing south look style soft_dot size 0.08 glow normal life 160 then delay 20 then morph slots all "vec3(2*cos(TAU*u),2*sin(TAU*u),0)" ticks 40 space local
```

`slots all` creates a slot for every group member. `u` goes from 0 to 1 in slot order, and `space local` makes the group anchor the origin. If the overlapping endpoints look brighter, change `u` to `i/n` in both places. Use `allocation index` to pair particles in sample order or keep the default `nearest` to assign them by proximity.

## Define and reuse a point set

Copy these lines into a [function](datapacks.md). The set stores three relative positions. When drawing it, use `at` to place the origin. Use `pointset inspect` to check the point count.

```pdraw-function
pdraw particle pointset define morph_chevron points 3 -1 0 0 0 1 0 1 0 0
pdraw particle draw pointset as pointset_demo morph_chevron at ~ ~2 ~ look color gold style soft_dot size 0.2 glow normal life 120
```

## Morph toward a point set

Schedule a morph when you draw the group. Here, the points on a vertical line move into the three slots in order. You can replace `pointset morph_chevron` with `text "HI" size 2` to morph into text. If there are fewer target points than members, unmatched members stay where they are. If there are more target points, the extra points go unused.

```chat
/pdraw particle draw line as morph_demo from ~ ~2 ~ to ~ ~4 ~ count 3 look color aqua size 0.2 glow normal life 120 then delay 20 then morph target pointset morph_chevron ticks 30 allocation index space local
```

## Chain morphs and clean up

To switch to another target, add `then delay` followed by another `then morph`. Allow at least enough ticks for the current transition. Staggering, speed limits, or round trips can require more time. Redrawing under the same name replaces the previous group. When finished, delete both groups and the point set in the same dimension.

```mcfunction
pdraw particle delete group morph_demo
pdraw particle delete group pointset_demo
pdraw particle pointset delete morph_chevron
```
