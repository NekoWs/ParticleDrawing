# Draw your first ring

Try ParticleViewer here, then copy your command into Minecraft. No mod needed to preview.

## Change the radius and particle count

```ring
/pdraw draw circle radius 1.5 count 48 look color aqua size 0.1
```

Drag to orbit the ring or edit the command directly. Double the radius from 1.5 to 3 and watch the gaps grow. Raise the particle count to 96 to restore the original spacing.

## Try it in game

1. [Install ParticleDrawing](install.md) and join a single-player world or a server with ParticleDrawing and commands enabled. For client-only installations, use the [local API](api.md) from your own mod.
2. Stand on level ground. Paste the command above into chat and press Enter.
3. Look down. The aqua ring lasts 100 ticks, about five seconds at normal speed. Step outside it and the center stays where you stood.

No ring? Run `/pdraw` to check that the mod loaded, then see [Troubleshooting](troubleshooting.md).

## Make it spin

Raise the center by one block and spin the ring around a tilted axis. `life 160` extends the effect to about eight seconds. Change the final `2` to `-2` to reverse the spin.

```pdraw
/pdraw draw circle at ~ ~1 ~ radius 1.5 count 48 look gradient aqua gold life 160 then spin 1 1 0 2
```

## Choose your next step

- **Edit a command.** Learn to [position and name a drawing](commands.md), then [pick a shape](geometry.md).
- **Animate a scene.** [Time the motions](motion.md) and [morph particles into a new shape](morph.md).
- **Build a map.** Package commands in a [data pack](datapacks.md) and keep particles flowing with [emitters](emitters.md).
- **Develop a mod.** Create groups in [Kotlin or Java](api.md) or [play an animation file](animation.md).
- **Find an option.** Use the [command reference](reference.md) or search for a keyword.
