# Formulas

Use formulas to place samples, animate them, and set their colors.

## Write a moving formula

This command places a ring of points in the XZ plane. Increase 2 to widen the ring, or increase 0.3 to make the vertical wave taller.

```pdraw
/pdraw particle compose formula_ring at ~ ~1 ~ { draw curve polar(2,math.tau*sample.u,0.3*sin(math.tau*sample.u+time.s)) render points samples 65; life 80; }
```

In a composition, `sample.u` runs from 0 to 1 along the current shape. Use `time.s` for seconds and `time.ms` for milliseconds. Define intermediate values with declarations such as `let radius = 2;` and reuse them in later statements and nested blocks. `math.pi` and `math.tau` are mathematical constants.

## Work with vectors and curves

Use `vec3(x,y,z)` for positions. `polar(r,theta,y)` lays out points around the Y axis, with the angle measured from +X toward +Z. In `spherical(r,theta,phi)`, `phi` is elevation from the XZ plane toward +Y. Both angles use radians.

Use `length(v)` for a vector's length, `distance(a,b)` for the distance between two points, and `hypot(x,y[,z])` for length from components. `mix(a,b,t)` interpolates scalars or equal-dimension vectors. Give `bezier` three control points for a quadratic curve or four for a cubic, then pass `sample.u` as the final argument. All control points must have the same type and dimensions.

## Color a curve

A hue change of 1 makes a full turn. `0`, `1/3`, and `2/3` give red, green, and blue. Replace `sample.u` with `sample.u+0.2*time.s` to scroll the hue over time. Use `rgb(r,g,b)` to set the color directly with components from 0 to 1.

```pdraw
/pdraw particle compose formula_hue at ~ ~1 ~ { draw curve bezier(vec3(0,0,0),vec3(1,2,0),vec3(2,0,0),sample.u) render ribbon max_gap 0.05 { look { color = hsv(sample.u,1,1); } }; life 80; }
```

## Choose the stage and inputs

An emitter's `spawn` sets birth properties and `move` updates them each tick. A block emitter's `frame` evaluates at render time. For a stream, use `particle.ageTicks` or `particle.progress` to fade each particle according to its own age. Each stage provides its own inputs. For example, `event.normal.y` needs a contact event to supply the normal. See [Recipes and stages](recipes.md).

When updating old formulas, migrate built-in reads from `t` to `time.ms`, `age` to `particle.ageTicks`, and the flat emitter's `i` to `sample.ordinal`. Replace `x`, `vx`, and `world_x` with `pos.x`, `velocity.x`, and `world.pos.x`. Animation particle handles use `p.pos`. Write size with `scale = …` and read a recipe particle's current scale with `particle.scale`. [Full migration table (Chinese)](https://github.com/NekoWs/ParticleDrawing/blob/master/doc/formula-migration.md).

## Check and clean up

Quote single formula arguments that contain spaces. Inside assignment blocks, write formulas directly and separate assignments with semicolons. Use `dryrun` to check syntax, then start the effect and inspect position and opacity. A non-finite position hides a composition particle for that frame. Both examples expire on their own. To remove them sooner, run `/pdraw particle delete emitter formula_*`.
