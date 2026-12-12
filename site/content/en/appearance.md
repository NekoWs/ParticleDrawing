# Particle appearance

Start with a ring, adjust its color, silhouette, and fade, then give a moving particle a trail.

## Color, style, and size

Add `look` after the shape. Swap `aqua` for `#66CCFF80` (the last two digits set alpha), or replace the entire `gradient` clause with `color expr "hsv(u,1,1)"` to cycle through the hues in sample order.

```pdraw
/pdraw particle draw circle at ~ ~2 ~ radius 2 count 64 axis xy look gradient aqua gold style soft_dot size 0.14 glow normal life 100
```

Choose `square`, `soft_dot`, or `line` for `style`. `size` sets an equal width and height in blocks. Try `size_world 0.3 0.08` for a wider particle. Adjust `count` for point density and `size` for each point's dimensions.

## Brightness, blending, and alpha

`glow normal` makes each particle full-bright with normal alpha blending. Switch to `glow additive` to make overlaps brighter, as with sparks or points of light. Try `glow none` to use ambient lighting. To illuminate the surroundings, set `light` separately. See [Dynamic lighting](lighting.md).

## Change appearance over a lifetime

The line below appears point by point. Each particle fades in over its first 6 ticks, then fades out from age 16 through age 40. Curve times are relative to each particle's birth. Values multiply its current appearance, and easing belongs to the destination keyframe.

```pdraw
/pdraw particle draw line from ~ ~2 ~ to ~4 ~2 ~ count 16 look style soft_dot size 0.18 alpha_curve 0:0,6:1,16:1,40:0:ease_in_quad life 40 stagger 2
```

Replace `alpha_curve` with `size_curve` to apply the same timing to size. Use a finite `life` for quick previews. To remove a named group immediately, run `/pdraw particle delete group <name>`.

## Add a trail to motion

`trail 12` keeps 12 ticks of motion history. Set `trail_width` and `trail_color` from tail to head. Increase `trail_linger` to let the trail fade after the particle expires. If the trail is hard to see, check that the particle moves.

```pdraw
/pdraw particle emitter look_trail at ~ ~1 ~ sample count 1 move vec3(0,0.25,0) look style soft_dot size 0.24 glow normal trail 12 trail_width 0.2 1 trail_color #22AAFF00 aqua trail_linger 8 life 24 burst
```

Run the command again to replay it. When finished, remove the emitter with `/pdraw particle delete emitter look_trail`.
