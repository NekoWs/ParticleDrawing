# Text, images, and models

Use assets to shape the particle layout or set what each particle displays. The server reads point sources and the client loads rendering textures.

## Draw text directly

`text` samples a glyph into points. Change the shape's `size` for text height, `count` for the target sampling density, and `size` inside `look` for the size of each particle. The text below reads from the +Z side. To use a glyph as a morph target, see [Text, point sets, and morphing](morph.md).

```chat
/pdraw particle draw text at ~ ~2 ~ text "HELLO" size 2 count 256 facing south look style soft_dot color gold size 0.08 glow normal life 100
```

## Sample a PNG or OBJ

Put your PNG at `data/pd_demo/particle_images/mask.png` and your OBJ at `data/pd_demo/particle_meshes/shape.obj` in the data pack. Run `/reload`, then try each emitter. For loose files, use `particleImages/` or `particleMeshes/` in the server's working directory and replace `resource <resource ID>` with `file <filename>`.

```mcfunction
pdraw particle emitter asset_mask at ~ ~2 ~ sample image resource pd_demo:particle_images/mask.png pixel_spacing 0.08 alpha 0.5 stride 2 look style soft_dot size 0.08 life 80 rate all max 2048 burst
pdraw particle emitter asset_mesh at ~ ~2 ~ sample mesh resource pd_demo:particle_meshes/shape.obj count 256 seed 3 look style soft_dot size 0.08 life 80 rate all burst
```

For PNGs, `alpha` filters pixels by opacity, a larger `stride` reduces density, and `pixel_spacing` sets the distance between pixels. OBJ sampling places points on the model surface. Set `count` to control the number, and keep the same `seed` for repeatable sampling. Run `/pdraw particle delete emitter asset_*` in the same dimension to remove both emitters. If a resource is missing, check its namespace and extension, then check that the server has reloaded the pack.

## Reuse a game texture

`look texture particle:minecraft:end_rod` uses a vanilla particle texture. For a multi-frame texture, append `#0` to hold its first frame or `@12` to loop at 12 frames per second. Every viewer needs the corresponding custom resource pack in multiplayer. After changing resource packs, press F3+T to reload and use Tab after `look texture` to browse suggestions.

```chat
/pdraw particle draw dot at ~ ~2 ~ look texture particle:minecraft:end_rod size 1 glow normal life 80
```

## Display a sprite sheet

Create `assets/pd_demo/particle_sheets/stone.json` in an enabled client resource pack. This minimal descriptor refers to a vanilla texture, so no additional PNG is needed. Reload resources and run the command below.

```json
{"texture":"minecraft:textures/block/cobblestone.png","frame_width":16,"frame_height":16,"frames":1,"fps":1}
```

```chat
/pdraw particle draw dot at ~ ~2 ~ look texture sheet:pd_demo:stone size 1 glow normal life 100
```

For multiple frames, add your PNG to the resource pack, reference the full resource path through `texture`, and lay out frames left to right, then top to bottom. The image dimensions must be exact multiples of the frame dimensions. `frames` is the number to play and `fps` controls loop speed. Use `size_world <width> <height>` to preserve the aspect ratio.
