# ParticleDrawing

[Homepage](https://nekows.github.io/ParticleDrawing/) | [English](https://github.com/NekoWs/ParticleDrawing/blob/master/README.md) | [简体中文](https://github.com/NekoWs/ParticleDrawing/blob/master/README.zh-CN.md)

[![Build](https://github.com/NekoWs/ParticleDrawing/actions/workflows/build.yml/badge.svg)](https://github.com/NekoWs/ParticleDrawing/actions/workflows/build.yml)
[![Maven Central](https://img.shields.io/maven-central/v/work.nekow/particledrawing-neoforge-26.3?label=Maven%20Central)](https://central.sonatype.com/artifact/work.nekow/particledrawing-neoforge-26.3)
[![Modrinth](https://img.shields.io/modrinth/dt/particledrawing?label=Modrinth&logo=modrinth)](https://modrinth.com/mod/particledrawing)
[![License](https://img.shields.io/badge/license-Apache--2.0-blue.svg)](https://github.com/NekoWs/ParticleDrawing/blob/master/LICENSE)

ParticleDrawing is a particle effects library for Minecraft on NeoForge, Forge and Fabric. Use `/pdraw` in chat, command
blocks, or data pack functions to draw shapes, animate particle groups, and run emitters. Mod
developers can build effects with the Kotlin and Java API. The mod also plays `.pdrawc` animations
exported from the ParticleDrawing editor.

The server sends group animations, lifetime curves, and client-side emitter configurations once.
Clients evaluate and render those effects locally. Bulk spawn, velocity, force, and
tracking updates are split into packets automatically.

Built-in soft dots and lines work without a custom resource pack, as do vanilla particle textures.
ParticleDrawing also supports custom PNG textures, per-particle UVs, independent width and height, fixed
orientation, additive blending, and dynamic lighting.

## Web tools

- Preview `/pdraw` commands and `.mcfunction` snippets in 3D with [ParticleViewer](https://nekows.github.io/ParticleViewer/).
- Edit particle animations on a timeline and export `.pdrawc` files for in-game playback with [ParticleEditor](https://nekows.github.io/ParticleEditor/).

## Installation

| Minecraft | Loaders | Java |
| --- | --- | --- |
| 1.20 | Forge, Fabric | 17 |
| 1.20.1–1.20.4 | Forge, NeoForge, Fabric | 17 |
| 1.20.5 | NeoForge, Fabric | 21 |
| 1.20.6 | Forge, NeoForge, Fabric | 21 |
| 1.21–1.21.11 | NeoForge, Fabric | 21 |
| 26.2 | NeoForge, Fabric | 25 |
| 26.3 | NeoForge, Fabric | 25 |
| 26.4 | NeoForge, Fabric | 25 |

For **Minecraft 1.20.1**, use the same `1.20.1-forge` JAR on Forge and NeoForge. Install it once.
For 1.20.2 and later, choose the JAR for your loader. See [tested builds and minimum versions](doc/getting-started.md).

On Forge and NeoForge 1.20–1.20.4, use the main JAR by default. If you already have **Kotlin for Forge 4.10 or later in the 4.x series**, choose the `-kff.jar` file instead. Install only one ParticleDrawing file. 1.20.5 and 1.20.6 use the main JAR with or without Kotlin for Forge 5.

1. Install a loader listed for your Minecraft version. Fabric also requires Fabric API.
2. Place the ParticleDrawing JAR for your Minecraft version and loader in `mods/`. A client mod can [draw local effects](doc/getting-started.md#仅在本机绘制) on a server without ParticleDrawing. Only you see them.
3. For shared effects, install the same build on the server and every client. A standalone installation in singleplayer or on the server provides `/pdraw`. Enable commands in singleplayer or use an account with game master permissions to draw.

Download from [Modrinth](https://modrinth.com/mod/particledrawing) or [GitHub Releases](https://github.com/NekoWs/ParticleDrawing/releases).

Loader coverage varies by game version. See [build commands and file names](doc/multiversion.md), [API stability and upgrades](doc/compatibility.md), the [changelog](CHANGELOG.md) and [support](SUPPORT.md).

## Commands

Paste this command into chat to draw a horizontal ring around your feet for five seconds. Both draw commands default to `at ~ ~ ~`, the command's execution position.

```text
/pdraw draw circle
```

Try `/pdraw draw circle radius 2 look color red life 200` for a larger red ring that lasts ten seconds. To run effects from functions, see the [data pack guide](https://github.com/NekoWs/ParticleDrawing/blob/master/doc/datapacks.md).

| Command | Description |
| --- | --- |
| `/pdraw draw …` | Draw a shape with default placement, dimensions and lifetime. Press Tab to choose a shape. |
| `/pdraw particle draw …` | Draw one or more shapes, name the group, and append `then` actions. |
| `/pdraw particle emitter …` | Set sampling, spawn and motion formulas, appearance, and emission timing. |
| `/pdraw particle template` / `use …` | Save an emitter declaration and instantiate it with overrides. |
| `/pdraw particle start` / `burst` / `stop …` | Start continuous emission, emit a single burst, or stop spawning. |
| `/pdraw particle clear` / `delete …` | Clear live instances, or remove the named emitter, group or template. |
| `/pdraw particle emitter edit <name> …` | Edit an existing emitter. |
| `/pdraw particle group <name> …` | Inspect a group, add shapes or choreograph it. |
| `/pdraw animation …` | List, play, stop, and inspect `.pdrawc` animations. |
| `/pdraw camera …` | Control a free camera for recordings and cinematics. |
| `/pdraw texture reload` | Hot-reload particle textures from disk. |
| `/pdraw particle field …` | Configure particle force fields. |

Combine these options to shape and animate an effect.

- `draw` accepts `dot`, `field`, `line`, `beam`, `helix`, `circle`, `disc`, `triangle`, `hexagram`,
  `rect`, `sphere`, `cuboid`, `text`, `sin`, `expr` and `pointset`.
- `stagger` and `enter fade|grow|fade_grow` animate each particle's entrance.
- `then move|spin|delay|recolor|fade_out|follow …` builds a group timeline.
- `look` controls color, size, texture, glow, blending and scene-aware effects.
- `emitter` accepts `sample`, `spawn`, `move`, `life`, `rate`, `window`, `collide`, `subemit`,
  `with environment`, `with probe` and `with on`.

Press Tab for available arguments, or run `/pdraw help cmd draw` or `/pdraw help cmd emitter`
for command-specific help. [Particle command syntax and examples](https://github.com/NekoWs/ParticleDrawing/blob/master/doc/particle-commands.md)

## API

See the [Kotlin and Java quickstart](https://github.com/NekoWs/ParticleDrawing/blob/master/doc/getting-started.md#在模组中调用-api) for complete methods with imports and the [API reference](https://github.com/NekoWs/ParticleDrawing/blob/master/doc/api-reference.md) for signatures and handle lifetimes.

Add Maven Central to your Gradle repositories and use the artifact for your Minecraft version.
The Kotlin DSL example targets Minecraft 26.3. Replace `<version>` with a published ParticleDrawing version.

```kotlin
// build.gradle.kts
dependencies {
    compileOnly("work.nekow:particledrawing-neoforge-26.3:<version>")
    localRuntime("work.nekow:particledrawing-neoforge-26.3:<version>")
}
```

```toml
# META-INF/neoforge.mods.toml
[[dependencies.${mod_id}]]
modId = "particledrawing"
type = "required"
ordering = "AFTER"
```

[Minecraft 1.21.1](https://central.sonatype.com/artifact/work.nekow/particledrawing-neoforge-1.21.1) ·
[Minecraft 26.2](https://central.sonatype.com/artifact/work.nekow/particledrawing-neoforge-26.2) ·
[Minecraft 26.3](https://central.sonatype.com/artifact/work.nekow/particledrawing-neoforge-26.3)

For a local ring, pass `ClientParticles.of(clientLevel)` to the same drawing code on the client thread. For a shared ring, use `ParticleManager.of(serverLevel)` on the server thread as shown below. The ring lasts 100 game ticks.

```kotlin
import net.minecraft.world.phys.Vec3
import work.nekow.particledrawing.api.Draw
import work.nekow.particledrawing.api.ParticleManager

val manager = ParticleManager.of(level)

Draw.circle(manager, Vec3(0.0, 70.0, 0.0), radius = 3.0, count = 80, lifetime = 100)
```

- `Draw` creates a `ParticleGroup` for shapes such as lines, curves, polylines, polygons, spheres,
  cuboids, and text made of particles.
- `ParticleBatch` manages particle streams whose members are added and removed over time.
- `ParticleManager.emitter(anchor)` creates runtime emitters that spawn by distance or time interval.
- `Effects` registers and plays named effects with movable anchors and playback controls.
- `Animation.create { … }` builds an animation in code using the same data model as `.pdrawc`.

To bundle ParticleDrawing in your mod, use the following Gradle dependency declaration.

```kotlin
jarJar(implementation("work.nekow:particledrawing-neoforge-26.3:<version>"))
```

Older releases use `work.nekow:particledrawing:<version>`. [Multi-version layout and migration](https://github.com/NekoWs/ParticleDrawing/blob/master/doc/multiversion.md)

## Editor playback

The editor saves projects as `.pdraw` and exports `.pdrawc` files for in-game playback. Animations can
include timeline tracks, camera tracks, OGG/WAV audio, and scripted function objects.

1. Export a `.pdrawc` file from ParticleEditor.
2. Put the file in `animations/` under the game directory or the dedicated server's working directory.
3. In chat, run `/pdraw animation play meteor` to play `meteor.pdrawc`.

Files are loaded on demand, so you can add or replace them while the game is running. Run
`/pdraw animation list` to list animations or `/pdraw animation stop` to stop them in the current dimension.

Use `/pdraw animation var <name> <value>` to update a script variable, `/pdraw animation debug` to check
playback status, or `/pdraw animation camera <name>` to preview a camera track in single-player.
From code, use `ServerAnimationManager` to play an animation,
update variables, or stop playback. [Animation playback](https://github.com/NekoWs/ParticleDrawing/blob/master/doc/animation.md)

## Documentation

- [Documentation index](https://github.com/NekoWs/ParticleDrawing/blob/master/doc/README.md)
- [Client-side procedural geometry and particles](doc/procedural-scenes.md)
- [Getting started](https://github.com/NekoWs/ParticleDrawing/blob/master/doc/getting-started.md)
- [Build a data pack](https://github.com/NekoWs/ParticleDrawing/blob/master/doc/datapacks.md)
- [Particle commands](https://github.com/NekoWs/ParticleDrawing/blob/master/doc/particle-commands.md)
- [Full command reference](https://github.com/NekoWs/ParticleDrawing/blob/master/doc/command-v2-design.md)
- [Composed drawing and guide paths](https://github.com/NekoWs/ParticleDrawing/blob/master/doc/composed-drawing.md)
- [Phased emitter blocks](https://github.com/NekoWs/ParticleDrawing/blob/master/doc/emitter-block.md)
- [API reference](https://github.com/NekoWs/ParticleDrawing/blob/master/doc/api-reference.md)
- [Kotlin and Java examples](https://github.com/NekoWs/ParticleDrawing/blob/master/doc/guide.md) · [Group animation](https://github.com/NekoWs/ParticleDrawing/blob/master/doc/guide-groups.md) · [Particles and emitters](https://github.com/NekoWs/ParticleDrawing/blob/master/doc/guide-particles.md)
- [Animation playback](https://github.com/NekoWs/ParticleDrawing/blob/master/doc/animation.md)
- [Multi-version layout](https://github.com/NekoWs/ParticleDrawing/blob/master/doc/multiversion.md)
- [Known issues](https://github.com/NekoWs/ParticleDrawing/blob/master/doc/known-issues.md)
- [Code health and redundancy audit](https://github.com/NekoWs/ParticleDrawing/blob/master/doc/code-health.md)

## Building from source

```bash
git clone https://github.com/NekoWs/ParticleDrawing.git
cd ParticleDrawing
./gradlew build          # compile and run the test suite
./gradlew runClient      # start a development client
./gradlew runServer      # start a development server
```

After cloning, you can record effects from an existing NeoForge instance with a version of ParticleDrawing that supports automated capture, without running Gradle. See the [recording guide](doc/background-capture.md).

For Minecraft 1.20.x, see the [loader build commands](doc/multiversion.md#构建-120-系列).
The root build targets Minecraft 26.3 and requires JDK 25. Use
`./gradlew -p platforms/neoforge-26.2 build` or `./gradlew -p platforms/neoforge-26.3 build` or `./gradlew -p platforms/neoforge-26.4 build`
to build a specific 26.x target. The Minecraft 1.21.1 target
(`./gradlew -p platforms/neoforge-1.21.1 build`) and the standalone core
(`./gradlew -p shared/core build`) target Java 21.

## Releasing

Pull requests and pushes to `master` normally test the shared core and
[representative versions](doc/multiversion.md) of Forge, NeoForge and Fabric.
A push containing only the version bump leaves the build to its release tag.

Set `mod_version` in `gradle.properties` and push the matching `v<mod_version>` tag on that commit.
**Full build and release** tests the shared core, builds and runs server self-tests for every loader target,
then publishes to GitHub Releases, Maven Central and Modrinth in one job. All NeoForge Maven coordinates
use a single signed bundle, and Modrinth receives the mod JARs after SHA-256 verification.

Use **Actions → Full build and release → Run workflow** with an empty tag to verify every target
on the selected ref. Enter an existing `v<version>` tag to publish or repair its GitHub Release only.
Reruns preserve release notes and matching assets and fill in missing files. A checksum mismatch on a
published asset stops the run.

To backfill Modrinth from an existing GitHub Release, open **Actions → Publish to Modrinth → Run workflow**.
Enter `v<version>` and select the loader. The workflow skips versions already listed on Modrinth.

Keep documentation and examples current when adding or changing a feature. See [documentation maintenance](https://github.com/NekoWs/ParticleDrawing/blob/master/doc/README.md#文档维护).

## License

Licensed under the [Apache License 2.0](https://github.com/NekoWs/ParticleDrawing/blob/master/LICENSE).
