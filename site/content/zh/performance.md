# 性能与渲染兼容

在同一个场景定位帧率、可见性、光影和粒子上限问题。

## 记录可比较的结果

固定相机、分辨率和效果，先测空场景，再以相同位置和时长重播效果。客户端 `[debug].debugLogFps` 每 5 秒记下帧时间和粒子数。若生成时卡一下，先减出生数量和采样密度；若效果全程掉帧，比较缩短寿命、缩小粒子、减少拖尾或光源之后的结果。测试后关闭调试日志。

## 控制粒子和几何规模

在客户端配置的 `rendering` 段，`maxRenderParticles` 限制客户端保留的粒子数。降低后可能会丢弃新粒子。`maxParticleGeometryQuads` 限制拖尾和模型每帧提交的四边形。`particleLodDistance` 控制满密度距离，0 关闭 LOD，大于设定距离后密度递减，超过四倍距离后隐藏。

NeoForge 使用客户端 TOML，Fabric 使用 `config/particledrawing-client.properties` 的点分键，例如 `rendering.particleLodDistance=48`。服务端另有 `maxParticlesPerDimension` 和 `maxParticlesPerPlayer` 上限。多人都缺少新粒子时，先和服务器日志及上限一起核对。

## 排查透明度和光影

先关闭光影包对照。启用 Iris 时保留 `shaderCompat`，并核对游戏、加载器、Iris、Sodium 的确切版本。普通半透明的叠色有变化时，比较 `weightedParticleTransparency`。NeoForge 26.3 的原版路径使用视频设置中的「改进的透明度」。水和玻璃的遮挡取决于对应管线写入的深度。

用 `forceLegacyPipelines` 对照旧路径，或单独切换 `sceneMaterials` 排查深度淡出与折射。对照完成后恢复开关。实测版本组合见[仓库兼容性记录（中文）](https://github.com/NekoWs/ParticleDrawing/blob/master/doc/shader-compatibility.md)。

## 分开测试光照和泛光

地面照明引起卡顿时，减小光源半径和数量，再对照 `terrainDynamicLights`。光晕影响帧时间时，单独切换 `particleBloom`。窄射灯和阴影边缘受地形采样密度限制，适度增大锥角后再看。[照明配置](lighting.md) · [其他排错方法](troubleshooting.md)
