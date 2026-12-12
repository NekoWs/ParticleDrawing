# Camera and recording

Set up a free-camera shot, frame the effect, and replay the same command or function for a recording.

## Frame the effect

Use F3 to check coordinates and choose an open area with room around the effect. This example centers the ring at `0.0 72 0.0` and places the camera 10 blocks south. Replace the coordinates in both commands with a location in your world, and stay nearby so the relevant chunks remain loaded.

```pdraw
/pdraw particle draw circle as camera_demo at 0.0 72 0.0 radius 2 count 64 axis xy look color aqua style soft_dot size 0.14 glow normal life 200
```

```chat
/pdraw camera look 0.0 72 10.0 0.0 72 0.0 55 0
```

## Adjust the position, angle, and framing

`camera look` takes a camera position followed by a target point. Use `camera pos` when you know the yaw and pitch. Yaw `0` faces +Z, yaw `90` faces −X, and positive pitch looks down. FOV ranges from `1..179` and defaults to `70`. Lower values narrow the shot. Smoothing ranges from `0..60` and defaults to `12`. Use `0` for a cut or a positive value for a smooth move.

```text
/pdraw camera look <x y z> <target_x target_y target_z> [FOV] [smoothing]
/pdraw camera pos <x y z> <yaw> <pitch> [FOV] [smoothing]
```

## Hold the shot and record

Check that the effect fits the frame at its largest, then press F1 to hide the HUD. Start recording with your usual screen recorder and rerun the draw command to replay the effect. On a server, another player can trigger the effect while you hold the shot. For a repeatable position, put the effect in a [data pack function](datapacks.md) and trigger it at a fixed location. A function can target the nearest player with `execute as @p run pdraw camera …`. Absolute coordinates make it easier to reuse a shot.

## Restore the player view

Release the camera after the take. If you hid the HUD with F1, press it again to restore it. Use `/pdraw particle delete group camera_demo` to remove the practice group.

```chat
/pdraw camera stop
```
