# Read a drawing command

A command answers four questions. What shape do you want? Where does it go? How does it look? When does it disappear?

## Start with one line

```pdraw
/pdraw draw circle as halo at ~ ~1 ~ radius 2 count 64 look color aqua life 200
```

| Part | Meaning |
| --- | --- |
| `draw circle as halo` | Draw a circle and name the group `halo` |
| `at ~ ~1 ~` | Center it one block above the command origin |
| `radius 2 count 64` | Place 64 particles around a circle of radius 2 |
| `look color aqua` | Color the particles aqua. Add more [appearance options](appearance.md) here |
| `life 200` | Expire after 200 ticks, about 10 seconds at normal speed |

## Choose a coordinate system

- **World offsets.** `~2 ~1 ~` means two blocks east, one up and no change north or south. Omitting `at` means `at ~ ~ ~`. Command blocks and functions use their execution position.
- **Local offsets.** `^ ^1 ^4` means one block up and four forward relative to the current facing. Looking up or down changes the result. Use `^` for all three coordinates.
- **Fixed position.** `0.0 72 0.0` is an absolute world position. Minecraft centers whole-number X and Z coordinates on blocks. Include the decimal point to use an exact integer.

Run the following command while facing different directions. The star stays parallel to the world XY plane, so from the side it can look like a line.

```pdraw
/pdraw draw hexagram as halo at ^ ^1 ^4 radius 1.2 segments 16 axis xy look color gold life 120
```

## Replay and clean up

In the same dimension, drawing with `as halo` again replaces that group. Omit `as` for independent copies. Use `/pdraw particle group list` to find group names, including generated `anon:…` names.

```chat
/pdraw particle delete group halo
```

Append `dryrun` to check arguments and counts before drawing. To explore the next options, type a space and press Tab.

## Switch to a full declaration

`draw` supplies default dimensions, full brightness and a 100-tick lifetime. `particle draw` takes explicit geometry and defaults to an unlimited lifetime. Set `life` while experimenting. Both forms accept `also` to add shapes and `then` to [animate the group](motion.md).

```pdraw
/pdraw particle draw circle as duo at ~ ~1 ~ radius 2 count 64 look color aqua life 100 also circle at ~ ~1 ~ radius 1 count 32 look color gold life 100
```

Each `also` shape has its own position, appearance and lifetime. To move these commands into a map, [create a data pack](datapacks.md).
