# Preview in a browser

[ParticleViewer](https://nekows.github.io/ParticleViewer/) powers the previews and command editors in this guide. Choose **Preview** or edit a command to see it run.

## Inspect a helix

```pdraw
/pdraw draw helix at ~ ~1 ~ radius 1 height 3 turns 2 count 80 look gradient aqua gold size 0.12 life 160 then spin 0 1 0 2
```

Drag to orbit. Change `turns 2` to `turns 4`, then double `count` and compare the gaps. Click **ParticleViewer** to open your edits in the full editor. There you can zoom with the wheel or a pinch, pause and scrub between ticks 0 and 40.

## Take your edits back into the game

- Select a color to change hue or opacity. Inspect a formula to see its curve. The sparkle icon in the editor toolbar opens the example library.
- Paste one short command at a time into chat, including `/`. Drag a `.mcfunction` file into the preview for a longer sequence. Save it to a [data pack](datapacks.md) with one command per line and no leading `/`.
- Share links include the command in the URL. To share just the result, export an MP4 or a filmstrip from the preview toolbar.

## What to check in game

Check geometry, timing and color in the browser. Verify actual entity selectors, block collisions, lighting and permissions in the target world. Fonts and resource packs can also affect the result.

For a timeline with audio or cameras, use [ParticleEditor](https://nekows.github.io/ParticleEditor/) to export a [`.pdrawc` file](animation.md).
