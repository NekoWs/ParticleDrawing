# Group motion and timing

Make a line appear, rotate around a pivot, and fade away. Name the group so you can inspect it or append actions in-game.

## Schedule actions with then

Each action begins at the current timeline cursor. Only `then delay` advances it. This example starts the fade-in at tick 0, the rotation at tick 10, and the fade-out and removal at tick 50. Shorten the first `delay` to overlap the fade-in and rotation.

```pdraw
/pdraw particle draw line as motion_demo from ~ ~2 ~ to ~3 ~2 ~ count 24 look color aqua style soft_dot size 0.13 then fade_in 10 then delay 10 then rotate 0 0 1 180 40 then delay 40 then fade_out 20
```

With `stagger` on a shape, group tick 0 starts after the last member spawns. Each particle's `enter` and `life` count from its own birth. Set lifetimes long enough for the actions you want each particle to play.

## Choose an axis and pivot

`rotate 0 0 1 180 40` turns 180 degrees around the Z axis over 40 ticks. Use `spin 0 0 1 2` for continuous rotation at 2 degrees per tick. Use `stop_continuous` to stop ongoing actions. The pivot defaults to the first shape's `at` or `from` position. To rotate around a different point, set `group_pivot <position>` after the group name or use `then pivot <position>` in the action chain.

## Inspect and append actions

Try these commands before the fade-out begins. `status` reports the group's state. An appended program starts from the current playback time, and `then delay` can offset its actions.

```chat
/pdraw particle group motion_demo status
```

```chat
/pdraw particle group motion_demo program then recolor gold 10
```

## Finish and replay

`fade_out` removes the particles when the fade ends. Use `destroy_after` for immediate removal after a timed wait, or finish the chain with `retire` to clean up after the program completes. Redraw with the same name to replay the whole sequence. Use `clear group` to empty the group while keeping its name and initial pivot. Delete the group when finished.

```chat
/pdraw particle delete group motion_demo
```
