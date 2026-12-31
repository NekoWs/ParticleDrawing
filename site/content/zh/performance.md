# 性能与渲染兼容

在同一个场景定位帧率、可见性、光影和粒子上限问题。

## 记录可比较的结果

固定相机、分辨率和效果，先测空场景，再以相同位置和时长重播效果。客户端 `[debug].debugLogFps` 每 5 秒记下帧时间和粒子数。若生成时卡一下，先减出生数量和采样密度；若效果全程掉帧，比较缩短寿命、缩小粒子、减少拖尾或光源之后的结果。测试后关闭调试日志。

## 控制粒子和几何规模

在客户端配置的 `rendering` 段，`maxRenderParticles` 限制客户端保留的粒子数。降低后可能会丢弃新粒子。`maxParticleGeometryQuads` 限制拖尾和模型每帧提交的四边形。`particleLodDistance` 控制满密度距离，0 关闭 LOD，大于设定距离后密度递减，超过四倍距离后隐藏。

Forge 和 NeoForge 使用客户端 TOML，Fabric 使用 `config/particledrawing-client.properties` 的点分键，例如 `rendering.particleLodDistance=48`。服务端另有 `maxParticlesPerDimension` 和 `maxParticlesPerPlayer` 上限。多人都缺少新粒子时，先和服务器日志及上限一起核对。

## 让十万颗粒子同时运动

面朝南（+Z），在前方留出 25 格空地。第一条命令生成一面 400 × 250 的粒子墙。第二条沿 Z 轴推开墙面中间的粒子，速度公式会让它们回到原位。可以重复第二条，观察运动中的粒子再次受力。

```chat
/pdraw particle emitter wave at ~ ~7 ~20 sample grid from -10 -6 0 to 9.95 6.45 0 step 0.05 spawn set scale 0.28 move set velocity.z "0.8*velocity.z-0.03*pos.z" look color aqua glow normal life -1 rate all max all window 0 until 1 start instanced
```

```chat
/pdraw particle emitter impulse wave segment 0 0 -2 0 0 2 radius 6 inner 1 speed 1.2 0.35 radial 0
```

线段坐标相对各自的发射器。半径 1 格内全强，向外逐渐减弱，在 6 格处降到零。

在墙面运动时还能给前五万颗粒子改色。先保存修改规则，再用 `apply` 执行。重复执行 `apply` 即可恢复原色。修改 RGB 分量后仍可批量绘制。

```chat
/pdraw particle emitter edit wave with change color.b "1 - color.b"
```

```chat
/pdraw particle emitter apply wave where "i < 50000"
```

发射只持续一刻，已有粒子会一直运动。用下面这条命令清理。

```chat
/pdraw particle delete emitter wave
```

各版本都能直接批量绘制这种一次生成、锚点固定、默认白贴图且全亮不透明的实例。每个来源至少需要 1024 颗。1.20.x、1.21.x 和 26.2 按显卡能力自动选择每批上限，从 128 颗到 8192 颗。大批次不可用时会自动回退，无需改命令。26.3 和 26.4 每批最多 8192 颗。先确认客户端有足够空位。要从较小规模开始，可把 `step 0.05` 改成 `step 0.2`。

## 排查 Vulkan 启动错误

26.2 至 26.4 都可使用 Vulkan。若 NeoForge 26.2 启动时出现 `GLFW error 65540` 并提到 `GLFW_NO_API`，请退出游戏，在该实例的 `config/fml.toml` 中设置 `earlyWindowControl = false`，关闭早期加载窗口后重启。也可以改用 OpenGL。

## 排查透明度和光影

先关闭光影包对照。启用 Iris 时保留 `shaderCompat`，并核对游戏、加载器、Iris、Sodium 的确切版本。普通半透明的叠色有变化时，比较 `weightedParticleTransparency`。NeoForge 26.3 的原版路径使用视频设置中的「改进的透明度」。水和玻璃的遮挡取决于对应管线写入的深度。

用 `forceLegacyPipelines` 对照旧路径，或单独切换 `sceneMaterials` 排查深度淡出与折射。对照完成后恢复开关。实测版本组合见[仓库兼容性记录（中文）](https://github.com/NekoWs/ParticleDrawing/blob/master/doc/shader-compatibility.md)。

## 分开测试光照和泛光

地面照明引起卡顿时，减小光源半径和数量，再对照 `terrainDynamicLights`。光晕影响帧时间时，单独切换 `particleBloom`。窄射灯和阴影边缘受地形采样密度限制，适度增大锥角后再看。[照明配置](lighting.md) · [其他排错方法](troubleshooting.md)
