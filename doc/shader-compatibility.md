# 光影与渲染模组兼容性

想调光晕，先看[泛光方式](#泛光方式)。想搭配光影和性能模组，按版本查 [1.20 系列](#minecraft-120-系列)、[1.21 和 26.x 实测](#客户端实测)或 [Iris 与 Sodium 组合](#版本组合)。

| 画面或启动问题 | 先检查 |
| --- | --- |
| 加了 `emission`，光晕没有变大 | 用 `bloom custom` 验证 PD 光晕。`native` 的光晕由光影包决定 |
| 粒子很亮，周围方块却是暗的 | [对外照明](lighting.md)需要 `light`，`glow` 控制粒子自身亮度 |
| 水、玻璃或远处地形挡不住粒子 | 检查[场景深度](#渲染路径)和 [Distant Horizons](#distant-horizons-的远景遮挡) |
| NeoForge 26.2 切 Vulkan 后无法打开窗口 | 对照[错误码和窗口设置](known-issues.md#262-的-vulkan-启动窗口) |

## 泛光方式

`look color aqua emission 1.6` 与 `look color aqua emission 1.6 bloom auto` 等效。只有 `emission` 大于零才选择泛光路径。模式不改变粒子颜色、`glow` 全亮和照亮周围方块的 `light`。

| 方式 | 处理规则 |
| --- | --- |
| `auto` | 跟随客户端的 `compatibility.bloomMode`，默认也为 `auto`。检测到 Iris 或 Oculus 正在使用光影包时，普通粒子在光影合成前绘制。未启用光影包或效果需要合成后的场景时使用 PD 泛光。 |
| `native` | 不叠加 PD 泛光，交由光影包根据粒子本身的颜色和亮度处理。无光影包或包内关闭泛光时没有额外光晕。 |
| `custom` | 在 PD 独立通道使用 `emission` 指定的强度，即使开启光影包也保留该通道。 |

命令或 API 显式指定的 `native`、`custom` 优先。想改客户端默认值时，按加载器选一处修改。

- NeoForge 和 Forge　在客户端 TOML 的 `[compatibility]` 下设置 `bloomMode = "custom"`。
- Fabric　在 `particledrawing-client.properties` 写 `compatibility.bloomMode=custom`。

每帧只查询一次光影状态，切换光影包后已生成的粒子也会跟随变化。无法统一检测光影包是否开启了自身的泛光。

折射、逐像素深度淡出、穿墙、加色、指定透明排序和光带需要固定的合成顺序，默认继续使用 PD 泛光。强制 `native` 会保留这些效果，但光影包可能看不到相应片元。要由 PD 控制强度，选 `custom`，开启 `sceneMaterials` 和 `particleBloom`，关闭 `forceLegacyPipelines`。`particleBloom` 只控制 PD 泛光。

<details>
<summary>固定机位对照过哪些版本</summary>

在固定机位下对照 `look color aqua` 与 `look color aqua emission 1.6`。Minecraft 1.20.1 的 Fabric + Iris 1.7.6 和 Forge + Oculus 1.8.0 使用 Complementary Reimagined r5.3、r5.10.1，NeoForge 26.3 + Iris 1.12.3 使用 r5.10.1。默认设置下两条命令的光晕范围接近。无光影时，第二条命令会在粒子外侧产生 PD 光晕。

</details>

## 渲染路径

| 能力 | 与光影共用的部分 |
| --- | --- |
| 普通四边形、自定义贴图、UV、世界尺寸和朝向 | Fabric 跟随 Iris 实际选取的不透明与半透明阶段追加绘制组。需要与远景做遮挡时，不透明粒子先写入私有深度，再绘制透明粒子。 |
| 颜色与尺寸曲线、旋转、速度拉丝、`soft` 和贴图拖尾 | 客户端先计算当帧的外观和几何。`soft` 查询世界中的方块碰撞面来调整整颗粒子的透明度，拖尾按采样位置生成带纹理的条带。 |
| 半透明叠色、加法混合 | 启用加权 OIT 时，普通半透明粒子写入独立累积缓冲。两层粒子交换生成顺序后应得到相同颜色。加色使用单独的混合方式。 |
| 场景淡出、折射、穿墙 | 材质读取当前绘制阶段的场景颜色。默认使用 Iris 合成后的画面，鱼眼镜头使用镜头变形之前的场景。26.x 在调试覆盖层清空世界深度前保存粒子所需的深度。Distant Horizons 绘制了远景时，再把它的深度换算到游戏相机的投影。`through_blocks` 仅让指定粒子穿墙。 |
| PD 自带泛光 | 世界和不透明粒子的深度遮挡发光源。普通粒子按 Over 衰减后方发光，显式发光的加色粒子累加光量。半分辨率模糊后叠回粒子使用的颜色目标。普通光影在世界合成后叠加，鱼眼在镜头变形前叠加。 |
| CPU 实例、GPU 弹道 | 两者均保留各自的实例提交。普通、实例和 GPU 模式分别检查墙前可见、墙后遮挡与显式穿墙。 |
| 点光、射灯、实体光照 | Sodium 建区块网格时合并粒子灯。实体光照以已有光图为输入，提高方块光分量，保留天空光和其他光源提供的亮度。 |
| 自由镜头、动画镜头、截图和录制 | 镜头先确定游戏相机位置、旋转和视野。帧缓冲录制读取已合成的画面，本次固定相机对照使用该入口。 |
| 动画、编排、配方、命令和网络同步 | 这些入口产生粒子状态，经相同的客户端绘制路径显示。脚本求值、音频播放和服务端调度独立于光影包。 |

在 NeoForge 26.3 的无光影路径和 Iris 1.11.7 + Complementary Reimagined r5.7.1 下，用同一机位检查了粒子泛光、双边带面和色散。透明面后的线粒子在两条路径中都发生逐通道偏移。开发环境的 Iris 1.11.7 测试沿用发行版的渲染校验设置，避免 Iris 的中心深度采样触发开发版专用校验。

光影包的曝光、泛光和水面折射发生在世界合成阶段。水和玻璃的遮挡取决于光影包提供的深度。远景模组可以有自己的深度纹理和投影矩阵。[Iris 世界合成阶段](https://shaders.properties/current/reference/programs/final/) · [Distant Horizons 深度纹理](https://shaders.properties/current/reference/mod-support/distant_horizons/#depth-textures)

## Minecraft 1.20 系列

| 游戏与加载器 | 通过上述检查的组合 |
| --- | --- |
| Fabric 1.20 | Sodium 0.4.10 |
| Fabric 1.20.1 | 单独使用 Sodium 0.4.10、0.5.0 或 0.5.13，也可用 Sodium 0.5.13 与 Iris 1.7.6、Indium 1.0.36 同装 |
| Forge 1.20 | Rubidium 0.6.5 |
| Forge 1.20.1 | Rubidium 0.6.5、0.7.1，或 Embeddium 0.1.0、0.2.18、0.3.31 |
| NeoForge 1.20.1 | Rubidium 0.7.1，或 Embeddium 0.3.31 |
| Forge、NeoForge 1.20.1 | Embeddium 0.3.31 与 Oculus 1.8.0 同装 |
| Fabric 1.20.4、1.20.6 | Iris 1.7.2，分别使用 Sodium 0.5.8、0.5.11 |
| NeoForge 1.20.4、1.20.6 | 分别使用 Embeddium 0.3.25、0.3.20 |

Fabric 1.20.1 的 Iris 测试包需要提供 `gbuffers_terrain`。只写合成阶段时，装与不装 ParticleDrawing 都遇到过地形不显示。补上地形程序后，遮挡墙与粒子的深度关系正常。

<details>
<summary>1.20 的测试方法与顶点写入</summary>

用打包后的模组连接同版本专服，在固定机位下核对普通粒子、半透明叠层、加法混合、CPU 与 GPU 实例、方块遮挡、动态光、镜头滚转与清除。启用光影时使用最小测试包，检查活动渲染路径。不同光影的水面、曝光和抗锯齿还需单独验证。

验证混合时，在同一深度叠放半透明红、蓝粒子并交换创建顺序，两次叠色应保持一致。再把单颗普通粒子与同色、同透明度的 CPU 和 GPU 实例放在相同背景下，检查实例是否意外变为不透明。加法混合单独比较两次叠加后的亮度。

1.20 系列在原版粒子缓冲区中一次写入整个四边形。只对标准的 28 字节粒子顶点启用，空间不足、顶点格式不匹配、启用兼容回退或使用 Sodium、Embeddium、Rubidium、Iris、Oculus 等渲染模组时沿用逐顶点提交。1.21.1 可以把等宽高的普通粒子交给 Sodium 优化的 `renderRotatedQuad`。两代游戏的这部分开销需要分别测量。CPU 实例和 GPU 弹道沿用各自的提交路径。

</details>

## 客户端实测

### NeoForge 26.3 射灯

在 26.3.0.101 上，用同一间测试室分别检查了无光影、Iris 1.11.7 + Sodium 0.9.3-beta.1 搭配
Complementary Reimagined r5.7.1 和 Photon v1.2a。两款光影下都能看到双色光束、柱子投影、墙面和台阶光斑。
Photon 下还检查了前景横梁遮挡与两盏灯移动、交叠的过程。

启用常规 Iris 兼容路径时，射灯复用 PD 保存的深度和原版闪电着色器，在世界合成后绘制。
抗锯齿的亚像素抖动会使光斑与地形深度交替通过测试，斜看地板时尤其明显。
受光面按屏幕上的深度斜率向相机偏移，光束仍按原深度遮挡。两者共用一次顶点上传和一次渲染通道。
Sodium 方块光的锥边按地形采样间距过滤，避免灯扫过方块中心时亮度突变。遮挡仍只查一条中心射线。
这只验证了画面叠加和遮挡。光影包内部的曝光、泛光、反射及间接光仍由包本身决定。
配置与复现场景见[射灯设置](lighting.md#客户端配置与光影)。

#### 闪烁回归检查

使用 Photon v1.2a 的 High 预设和默认抗锯齿，分辨率 1152×648，保留双灯测试场景的固定机位，设置 `fov:0`、`gamma:0.35`。
先录约 2 秒静止画面，再单独录制完整往返扫光，录制前等待场景稳定。用 Python 3 和 PATH 中的 FFmpeg、ffprobe 检查视频。

```powershell
python tools/recording/check_spotlights.py static.mp4
python tools/recording/check_spotlights.py sweep.mp4 --sweep
```

脚本检查地面区域的相邻帧平均灰度差和柱顶两块 16×16 区域的突变。灰度范围为 0–255，阈值分别为 2 和 25。
本机 60 fps 扫光视频中，地面超阈值次数从 254/587 降至 0/588，柱顶最大变化从 50.6 降至 13.0。
这些阈值只适用于上述场景和设置。其他光影包或机位需要重新选区和校准。

### 各平台实测范围

表中结果只对应测试时的文件和设置。更换光影包、加载器或显卡驱动后，建议在相同机位对照一组墙前、墙后和显式穿墙的粒子。

| 游戏与加载器 | 检查内容 |
| --- | --- |
| Fabric 1.21.1、1.21.8、1.21.11 | Iris、Sodium 和 Complementary 下的深度淡出、折射、穿墙、CPU 实例和 GPU 弹道 |
| NeoForge 1.21.1 | 与 Create、Flywheel、AE2 一起运行 |
| NeoForge 26.2.0.79 | Iris 1.11.4、Sodium 0.9.2 下逐个启用 34 个光影包，通过近场粒子检查 |
| Fabric 26.3 | 用 `F3+G` 打开区块边界后检查遮挡、叠色和实例 |
| NeoForge 26.3 和 26.4、Fabric 26.4 | [按加载器查版本组合与限制](#版本组合) |

<details>
<summary>26.2 的 34 个光影包及具体下载文件</summary>

NeoForge 26.2 的正式客户端使用固定相机，比较同一房间产生粒子前后的帧缓冲。房间内有遮挡墙、半透明重叠区、贴图、实例、两种光源和场景材质。光影包按 Modrinth 的 Iris 下载榜选择，版本记录对应实际加载的文件。[Modrinth 光影包下载榜](https://modrinth.com/shaders?g=categories%3Airis&s=downloads)

| 光影包 | 通过近场遮挡、穿墙、透明叠色、加色、贴图和实例测试的版本 |
| --- | --- |
| Complementary Reimagined / Unbound | [Reimagined r5.10](https://modrinth.com/shader/complementary-reimagined/version/RKfUB9VC) · [Unbound r5.10](https://modrinth.com/shader/complementary-unbound/version/QJiYQisE) |
| BSL / Photon | [BSL 10.1.8](https://modrinth.com/shader/bsl-shaders/version/Y68yiql9) · [Photon 1.4](https://modrinth.com/shader/photon-shader/version/BnGklH5y) |
| Solas / Bliss | [Solas 3.9](https://modrinth.com/shader/solas-shader/version/IsqhVpb8) · [Bliss 2.1.2](https://modrinth.com/shader/bliss-shader/version/kC2Y8q1P) |
| MakeUp Ultra Fast / Rethinking Voxels | [MakeUp 9.6b](https://modrinth.com/shader/makeup-ultra-fast-shaders/version/lmC9ppNR) · [Rethinking Voxels r0.1-beta9](https://modrinth.com/shader/rethinking-voxels/version/cpD4esk9)，该发布页未标注 26.2。 |

2026-12-03 的样本取 Modrinth 带 Iris 标签的下载榜前 30 名，再补测 CurseForge 下载榜中的 Sildur's Vibrant、Sildur's Enhanced Default 和 Chocapic13，以及 Sildur's Basic。合计 34 个项目，覆盖当日 CurseForge 下载榜前 20 名。排名按累计下载量计算，不能据此推算玩家占比。[Modrinth 下载榜](https://modrinth.com/shaders?g=categories%3Airis&s=downloads) · [CurseForge 下载榜](https://www.curseforge.com/minecraft/search?class=shaders&page=1&pageSize=20&sortBy=total+downloads)

| Modrinth 名次 | 补测的具体发行文件 |
| --- | --- |
| 9–11 | [Mellow 3.5](https://modrinth.com/shader/mellow/version/DmXr7SxM) · [Super Duper Vanilla 1.3.9](https://modrinth.com/shader/super-duper-vanilla/version/Xi4wesfD) · [Insanity Shader 1.650](https://modrinth.com/shader/insanity-shader/version/TK0ZSsk0) |
| 12–14 | [AstraLex Shaders 93.0](https://modrinth.com/shader/astralex/version/qSbtQS2o) · [Miniature Shader 2.19](https://modrinth.com/shader/miniature-shader/version/LWmZ94RG) · [Pastel Shaders 1.200](https://modrinth.com/shader/pastel-shaders/version/w3Pxx3b4) |
| 15–17 | [Nostalgia Shader 5.1](https://modrinth.com/shader/nostalgia-shader/version/fzxeGgx7) · [Hysteria Shaders 1.2.1](https://modrinth.com/shader/hysteria-shaders/version/u7oNAXa5) · [Kappa Shader 5.3](https://modrinth.com/shader/kappa-shader/version/8p4viq8V) |
| 18–20 | [Potato Shaders 1.0d](https://modrinth.com/shader/potato-shaders/version/eFL8xOji) · [VanillAA 1.3](https://modrinth.com/shader/vanillaa/version/CgdY86YT) · [Spooklementary v2.0.4](https://modrinth.com/shader/spooklementary/version/rcr90eRP) |
| 21–23 | [I Like Vanilla v1.5.0b](https://modrinth.com/shader/i-like-vanilla/version/lrndU3YJ) · [Vanilla Plus Shader 3.3](https://modrinth.com/shader/vanilla-plus-shader/version/U3rhmRqW) · [Visual Vibrance 0.3.5a](https://modrinth.com/shader/visual-vibrance/version/zGC385Y8) |
| 24–26 | [Noble Shaders 1.9.9](https://modrinth.com/shader/noble/version/5g32dX2k) · [BSL Shaders - Classic 10.0](https://modrinth.com/shader/bsl-shaders-classic/version/a05qYRrG) · [Shrimple v0.12](https://modrinth.com/shader/shrimple/version/tAx0UOBX) |
| 27–29 | [Bloop Shaders 1.8.0-Alpha-3](https://modrinth.com/shader/bloop-shaders/version/WvrEQHFq) · [FastPBR 2.0](https://modrinth.com/shader/fastpbr/version/3MU1pMJY) · [E-LITE shaders (MakeUp edit) ELT515](https://modrinth.com/shader/lite-shaders/version/gfNItgXw) |
| 30 | [Body Camera 1.6.2](https://modrinth.com/shader/body-camera-shader/version/5iEu1h6y) |

Sildur's Vibrant 2.02 High、Enhanced Default 1.20 Fancy 和 Basic 2.7 Fancy 都通过遮挡与显式穿墙、透明叠层、加色、贴图和实例检查。[Vibrant](https://modrinth.com/shader/sildurs-vibrant-shaders/version/U71uLBqm) · [Enhanced Default](https://modrinth.com/shader/sildurs-enhanced-default-shaders/version/va1R00mK) · [Basic](https://modrinth.com/shader/sildurs-basic-shaders/version/fgt6eoLP)

另在没有 Iris 的 26.2 客户端分别使用原版渲染和只安装 Sodium。两组的墙后普通粒子采样区均为 0 个变化像素，显式穿墙为 676，透明重叠为 720，前景 CPU 实例与 GPU 弹道分别为 702 和 182。

</details>

<details>
<summary>超分辨率、深度缩放与抖动（iterationRP、Nostalgia、Kappa、Chocapic13）</summary>

iterationRP Alpha 0.8.31 的内置 FSR2 将手持物和场景深度写入纹理左下角的低分辨率区域，并在投影上加逐帧抖动。ParticleDrawing 从 Iris 读取当前帧的缩放和抖动，将深度映射到最终画面的坐标后绘制粒子。NeoForge 26.3 搭配 Iris 1.11.7，在 50% 渲染比例下验证了钻石剑与半透明、加色粒子交叠的边缘。带独立投影或输出裁切的自定义分辨率另有坐标变换。

光影包采用同样的左下角映射时，也可以从超分模组取得缩放和抖动。在同一测试实例中关闭包内 FSR2，改用 Super Resolution 0.9.3-alpha.1 的 FSR3，验证了剑的遮挡轮廓。这个版本组合在 ParticleDrawing 修复前后的两次测试中都把世界颜色渲染为黑色。[Super Resolution 0.9.3-alpha.1](https://modrinth.com/mod/superresolution/version/85N3oV5y)

Nostalgia 5.1 和 Kappa 5.3 默认把地形深度写在纹理左下角的 75% 宽高区域，Chocapic13 V9 High 默认使用 70%。ParticleDrawing 读取 Iris 当前维度实际启用的地形程序，把对应区域映射到自己的全尺寸深度附件。26.2 的 Nostalgia 墙后采样区漏出的 384 个洋红像素降至 0。Chocapic13 的三个透明采样区从 0 恢复到 680、720、792 个变化像素，墙后四组特征色均为 0。Chocapic13 另外实测了横向 57%、纵向 83% 和关闭内部分辨率缩放。Fabric 1.21.1 的 Nostalgia 中，墙后场景材质和实例漏出的 1,980 和 1,600 个像素也都降至 0，显式穿墙保留 1,936 个像素。[Nostalgia](https://modrinth.com/shader/nostalgia-shader/version/fzxeGgx7) · [Kappa](https://modrinth.com/shader/kappa-shader/version/8p4viq8V) · [Chocapic13 V9](https://www.curseforge.com/minecraft/shaders/chocapic13-shaders/files/3059792)

</details>

<details>
<summary>镜头变形、维度切换和窗口缩放（Body Camera）</summary>

Body Camera 1.6.2 会在最后一步改变画幅、晃动镜头并做鱼眼变形。ParticleDrawing 把粒子提交到该维度镜头实际采样的颜色纹理，再由光影包统一处理。主世界使用 `colortex0`，下界使用 `colortex4`。在 26.2 的 900 × 540 固定视图里，修复前左右黑边各出现 441 个洋红像素，修复后都为 0。Fabric 1.21.1 的另一组方块标记上，实例、加权透明和场景材质的粒子像素全部落入了各自的标记。[Body Camera 1.6.2](https://modrinth.com/shader/body-camera-shader/version/5iEu1h6y) · [Iris 最终绘制阶段](https://github.com/IrisShaders/Iris/blob/26.3/common/src/main/java/net/irisshaders/iris/pipeline/FinalPassRenderer.java)

同一 26.2 客户端从 Body Camera 切至 Mellow 3.5 再切回，随后把窗口从 900 × 540 放大到 1050 × 630 再恢复。粒子贴在两盏灯朝向镜头的一面。四个 Body Camera 取样时刻的两侧位置误差为 0.83–1.20 像素，粒子像素全部落在灯面内，左右黑边保持全黑。在 Mellow 下，原本被 4:3 画幅裁掉的两颗边缘粒子均重新可见。[Mellow 3.5](https://modrinth.com/shader/mellow/version/DmXr7SxM)

Fabric 1.21.1 的 Body Camera 在主世界和下界都验证了镜头对齐。1.21.5 和 1.21.8 中，实例、加权透明与场景材质的粒子像素也都落在各自的方块标记内。1.21.11 另用实墙开孔做了对照。在同一孔位中，CPU 实例覆盖率从 15.8% 提高到 96.5%，透明粒子从 15.6% 提高到 96.7%，未开孔的墙面保持遮挡，黑边漏出的 324 个粒子像素降至 0。

</details>

<details>
<summary>动态光源、地面投光和可视化选项</summary>

在 BSL 10.1.8、Complementary Reimagined r5.10 和 Photon 1.4 下，原先几乎没有明暗变化的地面都能看到灯光。以固定地面区域内任一 RGB 通道相差至少 10 的像素计数，BSL 从 0 变为 36,800，Reimagined 从 20 变为 28,636，Photon 从 11 变为 42,006。使用默认地形照明，关闭表面软光斑。另用 BSL 的条纹墙验证了贴墙淡出、背景折射与软边拖尾。[BSL](https://modrinth.com/shader/bsl-shaders/version/Y68yiql9) · [Reimagined](https://modrinth.com/shader/complementary-reimagined/version/RKfUB9VC) · [Photon](https://modrinth.com/shader/photon-shader/version/BnGklH5y)

单独开启 BSL 的两项 ParticleDrawing 可视化选项也做了对照。在有屋顶的房间里启用 `shaderLightPools` 后，修复前地板的变化像素为 0，修复后为 42,473，红色点光与青色射灯的光斑都在地板上。对着暗墙水平投射时，开启 `showSpotlightBeams` 的光锥在选定区域内产生 7,293 个变化像素，关闭后为 0。

NeoForge 26.2 同时加载 LambDynamicLights 4.12.4、Particle Core 0.3.3+fix1、Iris 1.11.4、Sodium 0.9.2 和 BSL 10.1.8。房间内放置了一盏掉落物灯笼，随后加入 ParticleDrawing 的两盏灯和粒子。固定相机下，墙后普通粒子、显式穿墙粒子、叠色、加色、实例、GPU 弹道和受光地面均通过画面对照。[LambDynamicLights](https://modrinth.com/mod/lambdynamiclights) · [Particle Core](https://modrinth.com/mod/particle-core)

</details>

<details>
<summary>Fabric 的深度、折射与区块边界检查</summary>

Fabric 1.21.1、1.21.8、1.21.11 使用 Iris、Sodium 和 Complementary 验证了深度淡出、折射、穿墙、CPU 实例和 GPU 弹道。1.21.1 分别加入 ImmediatelyFast 和 AsyncParticles 复测。移动实体锚点拖尾、贴图文字，以及带脚本派生拖尾的签名动画也通过了固定相机的画面对照。

Fabric 26.3 使用 Iris 1.11.7、Sodium 0.9.2、Complementary Reimagined r5.9.2。打开 F3+G 区块边界后，修复前后同一区域内，墙后半透明粒子的洋红像素从 1,800 减至 0，墙后深度淡出粒子从 870 减至 0。显式穿墙粒子的绿色像素保持 121，墙前的透明叠层、加色、CPU 实例和 GPU 弹道均可见。

</details>

<details>
<summary>与 Create、AsyncParticles、传送门、天气和实体模组同装</summary>

NeoForge 1.21.1 的同一客户端加载了 Create 6.0.10、内置 Flywheel 1.0.6、Iris & Oculus Flywheel Compat 2.4.0、Applied Energistics 2 19.2.20、ImmediatelyFast 1.6.15、EntityCulling 1.12.2、Distant Horizons 3.3.3，以及 Iris 1.8.12、Sodium 0.6.13 和 Complementary Reimagined r5.9.2。场景里有动力马达、齿轮和通电的 ME 控制器，验证了点光、射灯、透明叠色、加色、墙后遮挡、场景淡出、CPU 实例与自由镜头。Flywheel 日志记录的后端是 `flywheel:indirect`。[Create](https://modrinth.com/mod/create/version/UjX6dr61) · [AE2](https://modrinth.com/mod/ae2/version/7Ac6mXbf) · [ImmediatelyFast](https://github.com/RaphiMC/ImmediatelyFast) · [Flywheel 光影适配](https://modrinth.com/mod/iris-flw-compat/version/6ZQz5Ow2)

AsyncParticles 26.2.2.13 在一帧补跑多个游戏刻时会清空中间刻的待加队列。装有该模组时，ParticleDrawing 将仍存活的桥接粒子保留到粒子引擎实际消费队列时，再通过游戏的 `add` 提交。在 BSL 下将帧率限制为约 10 FPS，每个服务端刻发一颗，共 40 颗。修复前两组均显示 0 颗，修复后开启和关闭 AsyncParticles 自身的 GPU 加速均显示 40 颗。ParticleDrawing 的实例、GPU 弹道和灯光也在同一场景中检查。[AsyncParticles 的追帧处理](https://github.com/Harveykang/AsyncParticles/blob/26.2/common/src/main/java/fun/qu_an/minecraft/asyncparticles/client/core/particle/tick/AsyncTickBehavior.java)

| 追加实测的组合 | 同一世界中实际显示的内容 |
| --- | --- |
| NeoForge 1.21.1 · Mekanism 10.7.19.85、Immersive Engineering 12.4.2-194、Iris 1.8.12、Sodium 0.6.13 | 工作中的风车、创造能量立方、化学品储罐和红石警报器，与 ParticleDrawing 的粒子对照同屏。[Mekanism](https://modrinth.com/mod/mekanism/version/5KzzycBT) · [Immersive Engineering](https://modrinth.com/mod/immersiveengineering/version/uNRARSH2) |
| Fabric 1.21.1 · Immersive Portals 6.0.6、Iris 1.8.0、Sodium 0.6.0、BSL 8.4.01.2 | 在外层启用 ParticleDrawing 自由镜头并设置 49° 视野。门内镜头使用传送门变换，黄墙、门内外粒子和第二层门后的蓝粒子同屏可见。BSL 采用传送门作者建议的抗锯齿和运动模糊设置。另用相同存档复测了无光影递归门户。[Immersive Portals](https://modrinth.com/mod/immersiveportals/version/v6.0.6-mc1.21.1) · [作者的光影设置](https://qouteall.fun/immptl/wiki/Miscellaneous.html) · [BSL](https://modrinth.com/shader/bsl-shaders/version/oGcsNfpD) |
| Fabric 1.21.1 · Better Clouds 1.13.11、Iris 1.8.8、Sodium 0.6.13、Complementary Reimagined r5.9.2 | 可见体积云以及粒子的透明叠层和场景材质。另以 More Culling 1.0.11 和 Particle Rain 4.0.4 同装测试了多个朝向的物品展示框、雨粒和同场粒子。[Better Clouds](https://modrinth.com/mod/better-clouds/version/IURyim1H) · [More Culling](https://modrinth.com/mod/moreculling/version/zze1l7gB) · [Particle Rain](https://modrinth.com/mod/particle-rain/version/1kt3PbtY) |
| NeoForge 26.2 · Particle Rain 4.0.4、Visuality: Reforged 3.0.0、BSL 10.1.8 | 雨天击中实体后，客户端同一场景观测到 908 个雨粒及 Visuality 的活跃粒子。PD 的实墙遮挡、三种显式穿墙、CPU/GPU 前景和地面照明均可见预期结果。[Particle Rain](https://modrinth.com/mod/particle-rain/version/90rfJ3tH) · [Visuality: Reforged](https://modrinth.com/mod/visuality-forge/version/mouK8ZkV) |
| NeoForge 26.2 · Entity Model Features 3.3.15、Entity Texture Features 7.2.8、Fresh Animations 1.11.2、ItemPhysic 1.8.15、CreativeCore 2.14.16、BSL 10.1.8 | 加载 Fresh Animations 后的牛和躺在地面的掉落剑与粒子同屏，墙后遮挡、显式穿墙、透明叠层、实例和地面灯光通过画面对照。[EMF](https://modrinth.com/mod/entity-model-features/version/qR5A6Onk) · [ETF](https://modrinth.com/mod/entitytexturefeatures/version/zFAh2BQQ) · [Fresh Animations](https://modrinth.com/resourcepack/fresh-animations/version/xfE3qfr5) · [ItemPhysic](https://modrinth.com/mod/itemphysic/version/rAYq8vLf) |

</details>

## Distant Horizons 的远景遮挡

先确认远处的墙在画面里。若光影包没有绘制 DH 地形，PD 无法用这堵墙遮住粒子。实测中 Insanity 1.650 在远墙位置只显示天空。

PD 只把合并的深度写入自己的附件。验证时，墙后的普通粒子应被遮住，墙前和显式穿墙的粒子仍应可见。

<details>
<summary>远墙测试场景、像素变化与各版本结果</summary>

把原版视距设为 3 个区块，固定相机面对远处一堵 6 格厚的金墙。NeoForge 26.2 在同一存档中对比了三种画面。关闭 DH 时远墙消失，开启 DH 时远墙出现，单独把原版视距改为 8 时也能看到墙。修复前只有 DH 画出的墙会漏出墙后的普通粒子。修复后，在 DH 3.3.3 配 Iris、Sodium 和 Complementary Reimagined 的组合，以及 DH 单独配 Sodium 的组合中，墙后普通粒子的中心区域均由 81 个粉色像素降至 0。前景绿色、显式穿墙蓝色在相同大小的采样区域内均保持 81 个像素。[DH 公共渲染 API](https://distant-horizons-team.gitlab.io/distant-horizons/com/seibel/distanthorizons/api/interfaces/render/IDhApiRenderProxy.html)

深度合并只写 ParticleDrawing 自己的附件。Fabric 1.21.1 在启用和关闭 Iris 时都验证了不透明与半透明粒子的远景遮挡。26.3 分别在 Fabric 的 Iris 光影和 NeoForge 的原版改进透明度下通过远墙测试，CPU 实例、GPU 粒子与显式穿墙均保留。Fabric 的实机测试还覆盖了窗口缩放。Insanity 1.650 本身没有 DH 地形程序，同一金墙场景在该包下显示远空，普通粒子仍然可见。[Insanity 1.650](https://modrinth.com/shader/insanity-shader/version/TK0ZSsk0)

Fabric 26.4 在 OpenGL 下使用 Iris 1.12.3、Sodium 0.9.4、Distant Horizons 3.4.1 和 Complementary Reimagined r5.7.1 验证了远景遮挡。Iris 接管 DH 渲染时，ParticleDrawing 会在同一帧借用 Iris 的远景深度纹理。金墙挡住了墙后的粉色粒子，墙前的绿色粒子和显式穿墙的蓝色粒子仍可见。[Iris](https://modrinth.com/mod/iris/version/azsy2hvt) · [Sodium](https://modrinth.com/mod/sodium/version/Q5eO2uNw) · [Distant Horizons](https://www.curseforge.com/minecraft/mc-mods/distant-horizons/files/10154236)

</details>

## 版本组合

| 环境 | 实测结果与限制 |
| --- | --- |
| NeoForge 26.2 + DH 3.3.3 | Iris 1.11.2 缺接口。Iris 1.11.4 + Sodium 0.9.2 通过近场检查 |
| NeoForge 26.3.0.64-beta | Iris 1.11.7 配 Sodium 0.9.2 |
| NeoForge 26.3.0.101 | Iris 1.11.7 配 Sodium 0.9.3-beta.1。0.9.2 启动失败，0.9.3-beta.3 配旧 Iris 时 Photon 有黑格。正式版 0.9.3 需要 Iris 1.12.1 或更新版 |
| NeoForge 和 Fabric 26.4 | Sodium 0.9.4 在 OpenGL、Vulkan 下均通过粒子测试。Iris 1.12.3 的 26.4 文件只适用于 Fabric |

**26.4 的光影限制**　在 RX 7800 XT 上用 Vulkan 启用 Iris 和 Complementary，进世界前就崩溃，移除 PD 后仍失败。这组光影的远景遮挡测试使用 OpenGL。

<details>
<summary>下载链接、测试版本和上游问题记录</summary>

- NeoForge 26.2 使用 Distant Horizons 3.3.3 时，Iris 1.11.2 缺少 DH 调用的 `IrisApi.isReverseZDuringShaders()`。Iris 1.11.4、Sodium 0.9.2 的组合成功进入世界，通过了同一套近场粒子检查。[Distant Horizons 3.3.3](https://modrinth.com/mod/distanthorizons/version/3.3.3-26.2) · [Iris 1.11.4](https://modrinth.com/mod/iris/version/k55HdONq)

- **NeoForge 26.3.0.101** 可搭配 **Iris 1.11.7 和 Sodium 0.9.3-beta.1**。在正式客户端启用 Complementary Reimagined r5.10 后，实墙后普通、加权透明、CPU 实例和 GPU 粒子均被挡住。三个显式穿墙样本可见，墙前的透明重叠、加色、贴图和两种实例也可见。安装时需选 NeoForge 文件和准确的 Sodium 测试版号。[Iris 1.11.7](https://modrinth.com/mod/iris/version/Ag5S66CF) · [Sodium 0.9.3-beta.1](https://modrinth.com/mod/sodium/version/SS023RVV)
- 同一 26.3.0.101 组合实际开启了 12 款光影。上文下载榜前八款，以及 Nostalgia 5.1、Kappa 5.3、Chocapic13 V9 High，均通过实墙和前景的画面对照。另在 Body Camera 1.6.2 与 BSL 10.1.8 下复测了条纹墙。贴近墙面的粒子比远离墙面的样本淡，折射改变了背景条纹，软边贴图拖尾与签名动画也在同一场景播放。[BSL](https://modrinth.com/shader/bsl-shaders/version/Y68yiql9) · [Body Camera](https://modrinth.com/shader/body-camera-shader/version/5iEu1h6y) · [Chocapic13](https://www.curseforge.com/minecraft/shaders/chocapic13-shaders/files/3059792)
- **NeoForge 26.3.0.64-beta** 可搭配正式发布的 **Iris 1.11.7 和 Sodium 0.9.2**。ParticleDrawing 的 26.3 安装下限包含这个版本，开发和默认构建继续使用 26.3.0.101。打开区块边界时也验证了遮挡、显式穿墙、透明叠层、地面照明及 CPU/GPU 粒子。[NeoForge 26.3.0.64-beta](https://maven.neoforged.net/releases/net/neoforged/neoforge/26.3.0.64-beta/) · [Sodium 0.9.2](https://modrinth.com/mod/sodium/version/VHtnT9Q4)
- NeoForge 自 26.3.0.65-beta 起调整了 `LevelExtractor`。Sodium 0.9.2 在 26.3.0.101 上启动失败。0.9.3-beta.3 配旧 Iris 虽能进世界，在 Photon 的实墙上会出现黑色方格，粒子生成前就可见。正式 Sodium 0.9.3 要求 Iris 1.12.1 或以上。用官方 Iris 1.12.1 快照 build.6048 配正式 Sodium 0.9.3 在 26.3.0.101 实测 Photon 1.4，方格消失，近场粒子对照通过。该 Iris 文件为开发构建。[Sodium 挂点修复](https://github.com/CaffeineMC/sodium/pull/3948) · [上游方格问题](https://github.com/CaffeineMC/sodium/issues/3984) · [Iris 构建记录](https://github.com/IrisShaders/Iris/actions/runs/46768343343) · [Sodium 0.9.3](https://modrinth.com/mod/sodium/version/2R9btaY6)

- **Minecraft 26.4** 的 NeoForge 和 Fabric 客户端均通过了 Sodium 0.9.4 的 Vulkan 与 OpenGL 粒子绘制测试。NeoForge 另通过了 Distant Horizons 3.4.1 的 Vulkan 测试和与 Sodium 同装的 OpenGL 测试。Iris 1.12.3 的 26.4 文件只适用于 Fabric。在测试机 RX 7800 XT 上，启用 Complementary 的 Iris Vulkan 组合在进世界前崩溃，移除 ParticleDrawing 的对照也在启动阶段失败。[Sodium（NeoForge）](https://modrinth.com/mod/sodium/version/dlZOrj9H) · [Iris 26.4](https://modrinth.com/mod/iris/version/azsy2hvt)

</details>
