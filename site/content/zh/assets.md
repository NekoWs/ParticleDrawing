# 文字、图片和模型素材

用素材决定粒子出现在哪里，或决定每一颗显示什么。点源由服务端读取，渲染贴图由客户端读取。

## 直接绘制文字

`text` 将字形采样成点。改几何段的 `size` 调整字高，改 `count` 调整目标采样数，改 `look` 中的 `size` 调整粒子尺寸。下面的文字从 +Z 一侧阅读。需要将字形用作形变目标时参见[文字、点集与形变](morph.md)。

```chat
/pdraw particle draw text at ~ ~2 ~ text "HELLO" size 2 count 256 facing south look style soft_dot color gold size 0.08 glow normal life 100
```

## 从 PNG 和 OBJ 取样

把自备 PNG 放到数据包的 `data/pd_demo/particle_images/mask.png`，OBJ 放到 `data/pd_demo/particle_meshes/shape.obj`。执行 `/reload` 后，分别试下列发射命令。也可把文件放在服务端工作目录的 `particleImages/` 或 `particleMeshes/`，并将 `resource <资源 ID>` 换成 `file <文件名>`。

```mcfunction
pdraw particle emitter asset_mask at ~ ~2 ~ sample image resource pd_demo:particle_images/mask.png pixel_spacing 0.08 alpha 0.5 stride 2 look style soft_dot size 0.08 life 80 rate all max 2048 burst
pdraw particle emitter asset_mesh at ~ ~2 ~ sample mesh resource pd_demo:particle_meshes/shape.obj count 256 seed 3 look style soft_dot size 0.08 life 80 rate all burst
```

PNG 的 `alpha` 筛选像素，增大 `stride` 可降低密度，`pixel_spacing` 控制像素间隔。OBJ 从模型表面取点，`count` 控制采样数，保留同一 `seed` 可重复采样。预览完可在同一维度用 `/pdraw particle delete emitter asset_*` 清理这两个发射器。若找不到资源，先检查命名空间、扩展名，以及服务端是否已重载数据包。

## 复用游戏贴图

`look texture particle:minecraft:end_rod` 选择原版粒子贴图。对于多帧贴图，可在名称后加 `#0` 固定第 0 帧，或加 `@12` 以每秒 12 帧循环。联机使用自定义资源包时，每个观看者都需要启用对应的包。切换资源包后可按 F3+T 重载，再用 Tab 查看 `look texture` 候选。

```chat
/pdraw particle draw dot at ~ ~2 ~ look texture particle:minecraft:end_rod size 1 glow normal life 80
```

## 放置预排图集

在启用的客户端资源包创建 `assets/pd_demo/particle_sheets/stone.json`。这份最小描述直接引用原版贴图，因此无需额外 PNG。重载资源后运行下方命令。

```json
{"texture":"minecraft:textures/block/cobblestone.png","frame_width":16,"frame_height":16,"frames":1,"fps":1}
```

```chat
/pdraw particle draw dot at ~ ~2 ~ look texture sheet:pd_demo:stone size 1 glow normal life 100
```

制作多帧版本时，将 PNG 放入资源包，用 `texture` 引用完整资源路径，并按从左到右、从上到下排帧。图像宽高分别须能整除帧宽和帧高，`frames` 为实际帧数，`fps` 控制循环速度。用 `size_world <宽> <高>` 保持画面比例。
