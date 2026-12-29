# 发光、泛光与照明

让粒子自身明亮、在画面上形成光晕，或把附近地面照亮。

## 全亮与泛光

`look glow normal` 让粒子自身全亮，`glow additive` 还会使用加法混合。用 `emission 0..8` 控制 PD 泛光强度。默认的 `bloom auto` 随客户端设置，在启用光影时优先让光影包处理普通粒子。

```pdraw
/pdraw particle draw dot at ~ ~2 ~ look glow normal emission 2 bloom custom color #50dfff size 0.4 life 100
```

上例用 `bloom custom` 固定使用 PD 泛光，可在暗处对照不同强度。`bloom native` 让光影包决定光晕，无光影时只显示粒子本体。客户端的 `[compatibility].bloomMode` 设置默认方式，`particleBloom` 控制 PD 的泛光通道。要照亮方块，给粒子设置 `light`。

## 照亮地面

在平坦暗处执行下面的函数。灯在原点上方三格，`light_only` 隐藏粒子，便于观察照明。删去 `spot` 可改为点光。用 `light_intensity 0.5` 降低亮度，或用 `light_curve 0:1,20:0` 随粒子年龄淡出。

```mcfunction
pdraw particle draw dot as lamps at ~ ~3 ~ look light 15 light_only color #ff5938 spot 35,20 light_dir 0 -90 light_range 12 light_falloff smooth life 100
```

## 调整射灯

`spot 35,20` 是外锥和内锥半角，单位为度。还可加第三项调锐度。内外锥相等得到硬边。半径用 `light_range`，最多 64 格。偏航 0 朝 +Z，`light_dir 0 -90` 朝下。用检查命令查看单人世界的光源与地形覆盖。

```chat
/pdraw light
```

## 光影和灯光预算

光影包忽略原版光图时，可启用 `shaderLightPools` 在地表绘制软光斑。地面过曝时，先将 `[dynamic_lights].lightBrightness` 从 1 调到约 0.7，再比较。同场灯过多时用 `maxDynamicLights` 与 `maxDynamicLightsPerCell` 控制总量与局部密度。启用 `showSpotlightBeams` 可显示光束，`maxShadowedParticleLights` 默认 0，仅为半径不超过 16 格的最近灯光分配方块阴影。

模组 API 可用 `LightShape.spot` 复用光源配置，用 `ParticleLights.snapshotInto(out)` 读取渲染所需的光源快照。[仓库照明文档（中文）](https://github.com/NekoWs/ParticleDrawing/blob/master/doc/lighting.md)
