# Install and join a server

Match the Minecraft Java Edition version and loader shown in your launcher instance.

## Pick a file

| Minecraft | Java | Loader |
| --- | --- | --- |
| 1.20 | 17 | Forge or Fabric |
| 1.20.1 through 1.20.4 | 17 | Forge, NeoForge or Fabric |
| 1.20.5 | 21 | NeoForge or Fabric |
| 1.20.6 | 21 | Forge, NeoForge or Fabric |
| 1.21 through 1.21.11 | 21 | NeoForge or Fabric |
| 26.2, 26.3, 26.4 | 25 | NeoForge or Fabric |

Filter [Modrinth versions](https://modrinth.com/mod/particledrawing/versions) by game version and loader. On [GitHub Releases](https://github.com/NekoWs/ParticleDrawing/releases), choose the main JAR with both in its name. Skip files ending in `-sources.jar`. Those contain source code.

For 1.20.1, Forge and NeoForge share the JAR with `-forge-` in its name. From 1.20.2 onward, use a separate build for each loader.

The Forge and NeoForge builds for 1.20 through 1.20.4 bundle Kotlin. If you use Kotlin for Forge 4, choose version 4.10.0 or a later 4.x release and replace the main JAR with the `-kff.jar` variant. Keep one PD file per instance.

## Install in your instance

1. Close the game and open the instance’s game directory from the launcher.
2. Place the JAR in `mods/`. Move the previous version out when upgrading. On Fabric, add [Fabric API](https://modrinth.com/mod/fabric-api) for the same game version.
3. Launch that instance. Enter a single-player world with commands enabled and run the command below. When the tutorial appears, you’re ready to [draw a ring](start.md).

```chat
/pdraw
```

## Multiplayer

The server operator installs the same mod version in the server’s `mods/` directory, adds any loader dependencies and restarts the server. Each player does the same in their instance. Upgrade both sides together.

The server creates the effect and clients display it. Only the account running a drawing command needs the corresponding permission. Server operators can use [data pack functions](datapacks.md) to trigger preset effects for players.

## Client-only installation

You can join servers without ParticleDrawing installed. Client mods can use the [local API](api.md) to draw particles, start emitters and play animations visible only to the local player. World commands, data pack functions and automatic animation directory sync require server support. If the server has ParticleDrawing installed, clients still need a matching build.

## Check the installation

In a single-player world or on a server with ParticleDrawing installed, type `/pdraw ` with a space and press Tab. If you see no suggestions, check account permissions, the server’s `logs/latest.log` and whether you installed the standalone mod. An [API library](api.md) bundled with another mod may only provide drawing features.
