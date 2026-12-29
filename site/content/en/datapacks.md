# Create a data pack

Turn a ring into a repeatable effect. The pack has two functions, one to play the effect and one to remove it.

## Create the files and folders

Create `pd_demo/` in the world's `datapacks/` folder. Single-player worlds are usually under `saves/<world>/`. On a dedicated server, look in the world folder named by `level-name` in `server.properties`. Save the files as UTF-8. Use the plural folder name `functions` on 1.20.x. The layout below uses `function` for 1.21 and later.

```text
pd_demo/
├── pack.mcmeta
└── data/
    └── pd_demo/
        └── function/
            └── ring/
                ├── start.mcfunction
                └── stop.mcfunction
```

## Match pack.mcmeta to Minecraft

Here is the complete file for Minecraft 26.3. For 1.21.9 and later, set both arrays to the value for your version. For 1.20 through 1.21.8, replace both array fields with a single integer `"pack_format"` field.

```json
{"pack":{"description":"ParticleDrawing ring","min_format":[121,0],"max_format":[121,0]}}
```

To try it first, download the ZIP for your version. Put it directly in the world's `datapacks/` folder, then skip to the reload step. Use either the ZIP or the unpacked folder to avoid loading the pack twice.

{{ring-packs}}

For multiplayer, install a ParticleDrawing build for your Minecraft version on both the client and the server. See [Installation](install.md).

## Write the play and cleanup functions

Save the first block to `start.mcfunction` and the second to `stop.mcfunction`. Function commands omit the leading slash. On 1.20 through 1.20.2, remove `return run ` at the start of each line so it begins with `pdraw`. From 1.20.3 onward, `return run` passes the result to the caller.

```mcfunction
return run pdraw particle draw circle as pd_demo:ring at ~ ~1 ~ radius 1.5 count 32 look color aqua style soft_dot size 0.12 glow normal life 80
```

```mcfunction
return run pdraw particle delete group pd_demo:ring
```

## Reload, replay, and check the result

With sufficient permissions, run `/reload` and check that the pack is enabled with `/datapack list enabled`. The play command draws a 32-point ring one block above your feet. It expires after about four seconds. Move and run it again to replace the old ring in that dimension. To remove it early, run the cleanup command in the dimension where you drew it.

```chat
/function pd_demo:ring/start
```

```chat
/function pd_demo:ring/stop
```

Run `/reload` again after editing a function. If a function fails to load, check `logs/latest.log` for its ID, line number, and parsing error. Use `execute as <player> at @s run function pd_demo:ring/start` to play at that player's position and dimension. For scheduled functions, set a fixed location with `execute in … positioned …`. On a dedicated server, load or scheduled functions that call `pdraw particle` need `function-permission-level` set to at least `2`. If you distribute a ZIP, put `pack.mcmeta` and `data/` at the archive root.
