# Full brightness, bloom, and lighting

Make particles bright, give them an on-screen halo, or light up nearby terrain.

## Full brightness and bloom

`look glow normal` renders the particle at full brightness. `glow additive` also uses additive blending. Set `emission` from 0 to 8 for PD bloom. The default `bloom auto` follows the client setting and lets an active shader pack handle ordinary particles when possible.

```pdraw
/pdraw particle draw dot at ~ ~2 ~ look glow normal emission 2 bloom custom color #50dfff size 0.4 life 100
```

The example uses `bloom custom` for PD bloom. Compare its intensity in a dark area. Use `bloom native` to leave the halo to a shader pack. Without one, only the particle itself appears. Set the client default with `[compatibility].bloomMode`. The `particleBloom` switch controls PD bloom. To illuminate blocks, set `light` on the particle.

## Illuminate the ground

Run the following function in a dark, flat area. The lamp sits three blocks above the origin, and `light_only` hides the particle so you can see the lighting clearly. Remove `spot` for a point light. Add `light_intensity 0.5` to dim it, or `light_curve 0:1,20:0` to fade it with particle age.

```mcfunction
pdraw particle draw dot as lamps at ~ ~3 ~ look light 15 light_only color #ff5938 spot 35,20 light_dir 0 -90 light_range 12 light_falloff smooth life 100
```

## Aim a spotlight

`spot 35,20` sets the outer and inner half-angles in degrees. Add a third value for edge sharpness. Equal half-angles give a hard edge. Set the radius with `light_range`, up to 64 blocks. Yaw 0 points along +Z, and `light_dir 0 -90` aims down. Use the diagnostic command to inspect lights and terrain coverage in single-player.

```chat
/pdraw light
```

## Shader packs and light budgets

If a shader pack ignores the vanilla lightmap, enable `shaderLightPools` for soft patches on nearby surfaces. If the ground is overexposed, try lowering `[dynamic_lights].lightBrightness` from 1 to about 0.7 and compare. Use `maxDynamicLights` and `maxDynamicLightsPerCell` to limit total and local light density. Enable `showSpotlightBeams` to see the beams. `maxShadowedParticleLights` defaults to 0 and budgets block shadows for nearby lights with a radius of at most 16 blocks.

Mod developers can reuse a light profile with `LightShape.spot` or read the current render lights with `ParticleLights.snapshotInto(out)`. [Repository lighting guide (Chinese)](https://github.com/NekoWs/ParticleDrawing/blob/master/doc/lighting.md)
