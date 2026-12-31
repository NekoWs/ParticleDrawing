# Performance and rendering compatibility

Use one repeatable scene to diagnose frame rate, visibility, shader pack behavior, and particle limits.

## Record comparable results

Fix the camera, resolution, and effect. Measure the empty scene first, then replay the effect at the same location and for the same duration. On the client, `[debug].debugLogFps` logs frame time and particle count every five seconds. For a hitch at spawn, reduce birth count and sampling density. For a sustained drop, compare shorter lifetimes, smaller particles, fewer trails, or fewer lights. Turn the log off after testing.

## Limit particles and geometry

Under `rendering` in the client config, `maxRenderParticles` caps the particles retained by the client. A lower cap can discard new particles. `maxParticleGeometryQuads` caps trail and model quads submitted per frame. `particleLodDistance` sets the full-density distance. Zero disables LOD. Density falls beyond the set distance and particles are hidden past four times that distance.

Forge and NeoForge use a client TOML file. Fabric uses dotted keys such as `rendering.particleLodDistance=48` in `config/particledrawing-client.properties`. The server separately limits `maxParticlesPerDimension` and `maxParticlesPerPlayer`. If multiple players miss new particles, check the server logs and caps.

## Move 100,000 particles together

Face south (+Z) with 25 blocks of clear space in front of you. The first command creates a wall of 400 × 250 particles. The second pushes its center along the Z axis. The velocity formula brings each particle back. Apply another impulse while the wall is moving to see the forces combine.

```chat
/pdraw particle emitter wave at ~ ~7 ~20 sample grid from -10 -6 0 to 9.95 6.45 0 step 0.05 spawn set scale 0.28 move set velocity.z "0.8*velocity.z-0.03*pos.z" look color aqua glow normal life -1 rate all max all window 0 until 1 start instanced
```

```chat
/pdraw particle emitter impulse wave segment 0 0 -2 0 0 2 radius 6 inner 1 speed 1.2 0.35 radial 0
```

The segment uses each emitter’s local coordinates. The kick has full strength within one block of its axis and fades to zero at six blocks.

To recolor the first 50,000 particles while they move, save a rule and then apply it. Run the `apply` command a second time to restore the original color. This RGB edit keeps the wall batched.

```chat
/pdraw particle emitter edit wave with change color.b "1 - color.b"
```

```chat
/pdraw particle emitter apply wave where "i < 50000"
```

The emitter runs for one tick. The particles live until you remove them.

```chat
/pdraw particle delete emitter wave
```

All supported versions can batch a single launch of at least 1,024 opaque, full-bright particles per source with a fixed anchor and the default white texture. On 1.20.x, 1.21.x, and 26.2, PD selects a batch limit of 128 to 8,192 particles based on your GPU. If larger batches fail, PD automatically retries with smaller ones. Your commands stay the same. Versions 26.3 and 26.4 draw up to 8,192. Check the available particle capacity first. To try a smaller wall, change `step 0.05` to `step 0.2`.

## Troubleshoot Vulkan startup

Versions 26.2 through 26.4 can use Vulkan. If NeoForge 26.2 stops at startup with `GLFW error 65540` mentioning `GLFW_NO_API`, close the game. Set `earlyWindowControl = false` in that instance’s `config/fml.toml` to disable the early loading window, then restart. You can also switch to OpenGL.

## Diagnose transparency and shaders

Compare with the shader pack disabled first. With Iris enabled, keep `shaderCompat` on and check the exact game, loader, Iris, and Sodium versions. If regular translucent particles blend differently, compare `weightedParticleTransparency`. On NeoForge 26.3, the vanilla path uses the Improved Transparency video setting. Occlusion by water or glass depends on the depth written by the rendering pipeline.

Use `forceLegacyPipelines` to compare the legacy path, or toggle only `sceneMaterials` when testing depth fade and distortion. Restore the settings after testing. See the [repository compatibility tests (Chinese)](https://github.com/NekoWs/ParticleDrawing/blob/master/doc/shader-compatibility.md) for tested versions.

## Test lighting and bloom independently

For terrain lighting slowdowns, reduce the radius and number of light sources, then compare with `terrainDynamicLights` toggled. To isolate halo cost, toggle `particleBloom` by itself. Narrow cones and shadow edges are limited by terrain sampling density. Try a wider cone and compare. [Lighting settings](lighting.md) · [More troubleshooting](troubleshooting.md)
