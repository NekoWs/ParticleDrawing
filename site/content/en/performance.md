# Performance and rendering compatibility

Use one repeatable scene to diagnose frame rate, visibility, shader pack behavior, and particle limits.

## Record comparable results

Fix the camera, resolution, and effect. Measure the empty scene first, then replay the effect at the same location and for the same duration. On the client, `[debug].debugLogFps` logs frame time and particle count every five seconds. For a hitch at spawn, reduce birth count and sampling density. For a sustained drop, compare shorter lifetimes, smaller particles, fewer trails, or fewer lights. Turn the log off after testing.

## Limit particles and geometry

Under `rendering` in the client config, `maxRenderParticles` caps the particles retained by the client. A lower cap can discard new particles. `maxParticleGeometryQuads` caps trail and model quads submitted per frame. `particleLodDistance` sets the full-density distance. Zero disables LOD. Density falls beyond the set distance and particles are hidden past four times that distance.

NeoForge uses a client TOML file. Fabric uses dotted keys such as `rendering.particleLodDistance=48` in `config/particledrawing-client.properties`. The server separately limits `maxParticlesPerDimension` and `maxParticlesPerPlayer`. If multiple players miss new particles, check the server logs and caps.

## Diagnose transparency and shaders

Compare with the shader pack disabled first. With Iris enabled, keep `shaderCompat` on and check the exact game, loader, Iris, and Sodium versions. If regular translucent particles blend differently, compare `weightedParticleTransparency`. On NeoForge 26.3, the vanilla path uses the Improved Transparency video setting. Occlusion by water or glass depends on the depth written by the rendering pipeline.

Use `forceLegacyPipelines` to compare the legacy path, or toggle only `sceneMaterials` when testing depth fade and distortion. Restore the settings after testing. See the [repository compatibility tests (Chinese)](https://github.com/NekoWs/ParticleDrawing/blob/master/doc/shader-compatibility.md) for tested versions.

## Test lighting and bloom independently

For terrain lighting slowdowns, reduce the radius and number of light sources, then compare with `terrainDynamicLights` toggled. To isolate halo cost, toggle `particleBloom` by itself. Narrow cones and shadow edges are limited by terrain sampling density. Try a wider cone and compare. [Lighting settings](lighting.md) · [More troubleshooting](troubleshooting.md)
