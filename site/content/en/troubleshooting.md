# Troubleshooting

Try a short command in an open area. It uses a built-in style and needs no extra textures, data packs or animation files.

```pdraw
/pdraw draw sphere at ^ ^1 ^4 radius 0.8 count 64 look color gold life 200
```

## Missing command or red arguments

- Servers without ParticleDrawing have no `/pdraw` world command. With a client-only installation, you can use the [local API](api.md) from your own mod.
- To use world commands, check [both installations](install.md), the standalone mod on the server and your permissions.
- If only part turns red, inspect the argument just before the error. Check missing values, repeated fields, quotes and order. Run `/pdraw help cmd draw` for drawing syntax.
- If chat cuts off the command, move it to a [function](datapacks.md). Use one line per command and omit the leading `/`.

## Command succeeds but nothing appears

Face the horizon on level ground and try the gold sphere above. If it appears, set `at ^ ^1 ^4` and `life 200` on your original drawing, then restore settings one at a time. A ring without `at` appears at your feet. Flat shapes can be nearly invisible edge-on. Check the command block’s execution position and dimension.

If only some players see the effect, check distance, client particle limits and resource packs. See [rendering compatibility](performance.md) for shader issues or [lighting](lighting.md) if bright particles leave the ground dark.

## Replaying stacks effects or particles keep spawning

Find the drawing with `/pdraw particle group list`. Use `as` with the same name on each replay. Calling `stop` on an emitter lets live particles finish. Use `clear emitter` for immediate cleanup. Return to the dimension where you created the object to delete it. See [cleanup commands](reference.md).

## File fails to load

- For missing glyphs, install a font covering the text on the server and restart. For images and meshes check the [namespace and directory](assets.md).
- If a function is missing, check `pack.mcmeta`, the singular `function/` directory and the first error after `/reload`.
- [Animation playback](animation.md) needs an exported `.pdrawc` file. A `.pdraw` file is an editor project.

For further help, include game, loader and mod versions, one command that reproduces the problem, the expected result and the relevant log lines in a [GitHub issue](https://github.com/NekoWs/ParticleDrawing/issues).
