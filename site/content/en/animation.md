# Play animation files

Install an exported `.pdrawc` and use in-game commands to play, adjust, and diagnose it.

## Install and play

Export a signed `.pdrawc` such as `magic_circle.pdrawc` from [ParticleEditor](https://nekows.github.io/ParticleEditor/). Place it in `animations/` in the game instance or dedicated server working directory. With command permissions, use chat to check that the file appears and play it.

```chat
/pdraw animation list
```

```chat
/pdraw animation play magic_circle ~ ~1 ~
```

Omit the extension. The coordinates set the animation origin, here one block above the command source. Command blocks require an explicit position.

## Adjust playback

If a function object declares the numeric variable `radius`, use `/pdraw animation var radius 4` to update matching variables on active animations in the current dimension. In single-player, use `/pdraw animation camera <name>` to preview a camera defined in the animation, and `/pdraw animation camera stop` to restore your view.

```chat
/pdraw animation stop
```

This stops animations and anchored effects in the current dimension. For pausing, seeking, or changing speed on a specific playback, use an [effect handle in code](effects.md).

## Multiplayer sync and audio

Multiplayer playback through commands or automatic sync requires matching server and client builds. A client-only installation also supports playback through the [local API](effects.md) in your own mod. The server starts and synchronizes regular animations. Players who reconnect or return to a dimension can receive active animations at their current playback position. Prebaked `.pdg.gz` keyframes use a resource pack, so every receiving client needs the asset.

Animation WAV and OGG tracks play through OpenAL on the client. Stereo panning depends on `AL_SOFT_source_panning`, and balance changes may be inaudible without the extension. If only sound is missing, check device and game volume, then read the client log.

## Diagnose playback failures

If the file is absent from the list, check the active instance or server directory. If it appears but fails to play, re-export it and check format support. The reader supports v18–v23, with function objects and UV formulas requiring v22 or newer. The file includes its signing key’s public half for integrity checks.

```chat
/pdraw animation debug
```

Use this command in single-player to inspect playback and recent script, UV, or audio diagnostics. When connected to a dedicated server, check the client log. Make loops at least 100 milliseconds long to keep them from sticking on the first frame. See the [repository animation guide (Chinese)](https://github.com/NekoWs/ParticleDrawing/blob/master/doc/animation.md) for more timeline limits.
