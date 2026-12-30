# 客户端程序化场景

`ClientProceduralScenes` 让客户端代码用同一组几何画连续面片或方粒。回调在本地注册，几何和点坐标留在客户端。已有的施法事件或载荷可作为启动入口。

先检查 `capabilities().passes`。目前只有 **NeoForge 26.3 和 26.4** 提供程序化场景提交。其他目标的集合为空，`play` 返回 `UNSUPPORTED_BACKEND`，可以换用[普通粒子](guide.md)或跳过这一层。核心路径、曲面绑定和地形查询仍可单独使用。

[选择几何和采样](#画布与采样) · [附着和播放](#时间轴与附着) · [检查深度和预算](#深度能力和预算) · [地形查询](#已加载地形)

## 画布与采样

```kotlin
import work.nekow.particledrawing.api.procedural.*
import work.nekow.particledrawing.math.ResourceId
import work.nekow.particledrawing.math.Vec3
import kotlin.math.sin

fun playWave(origin: Vec3, castId: String, gameTick: Long, pixel: Boolean): ProceduralPlayResult {
    val clip = ProceduralClip(ResourceId.parse("example:wave"), castId, origin, 42L, 40, gameTick)
    val style = ProceduralStyle(grid = if (pixel) ProceduralGrid(0.25, 0.9) else null)
    return ClientProceduralScenes.play(clip) { frame ->
        frame.layer("wave", style) { canvas ->
            canvas.surface(16, 4,
                { u, v -> Vec3(8 * u, 0.3 * sin(u * 12 - frame.age * 0.2), 2 * v) },
                { _, _ -> 0xff81dfff.toInt() })
        }
    }
}
```

`frame.local(translation, yaw, pitch, scale, draw)` 使用父变换乘 `T · Ry · Rx · S`，角度为弧度。原点、几何和相机采用双精度，提交时减去相机位置再转浮点。点直径和线宽以格为单位，缩放改变中心路径和表面。颜色为非预乘 ARGB，四边形沿 AC 拆分，参数面两轴都在闭区间取样。

`ProceduralGridPlane.VIEW` 沿视线方向投影，`LOCAL_XZ` 使用变换后的局部 XZ 平面。每层每格选最近的表面样本，保留实际坐标深度。抖动由场景种子、图层和格点确定。`point` 在任何图层都可加入独立的相机朝向方片。

`ProceduralPath.polyline`、`curve` 和 `cubicBezier` 构建可复用弧长表。`canvas.ribbon` 和 `canvas.pathPoints` 按变换后的世界距离求值。显现、宽度、扭转与颜色使用归一化弧长。闭环只采样一次首点，飘带使用连续标架。采样受限时 `PathSampling.limited` 为真。

Java 可直接传入 SAM 回调。

```java
var result = ClientProceduralScenes.play(clip,
    frame -> frame.layer("marker", new ProceduralStyle(),
        canvas -> canvas.point(0, 0, 0, 0.2, 0xff81dfff)));
var scene = result.getPlayback();
```

## 时间轴与附着

客户端主线程启动和控制场景。同一个世界内，效果 ID 与施法 ID 确定一个活动实例。重复启动活动实例返回原句柄。起点使用客户端世界游戏刻，跨端对时时由调用方换算服务器开始刻。

`frame.age` 是带分数刻的时间。把一次性动作放在 `playback.at(cue) { tick -> ... }`。标记按逻辑刻推进，晚到和定位跳过历史标记，回退保留已消费记录。`pause` 冻结逻辑时间，`speed` 修改推进速率。`follow(ClientEffectHandle)` 接管本地动画句柄并同步暂停、定位和速率，一刻对应 50 毫秒。可以在标记中启动本地视觉动作，并通过 `own` 托管停止回调。服务端配方沿各自的播放协议运行。

`ProceduralBinding.surface` 保存稳定的 UV，`ProceduralBinding.mesh` 保存固定的面 ID 与重心坐标。pose 回调返回包含父级变换的世界坐标。`playback.attach` 登记绑定，`attachment.forEach(frame.age, ...)` 读取附着位置。`attachment.detach` 在逻辑刻释放，按相邻两刻位置计算继承速度，再叠加冲量。传送时传 `inherit = 0.0`。容量不足时其余样本继续附着，定位会清除自由碎片并恢复初始附着。

自然到期后的碎片可以走完寿命，`stop` 和关卡卸载会清理场景与它拥有的资源。帧与画布仅在回调内使用，提取应为只读计算。

场景回调先声明图层，画布回调随后按预算优先级执行。在声明图层时读取本帧时间和局部相机坐标，将这些值传给画布回调。

## 深度、能力和预算

| 通道 | 混合 | 默认写深度 |
| --- | --- | --- |
| `OPAQUE` | 覆盖 | 是 |
| `ALPHA` | 源 Alpha 混合，按图层从远到近 | 否 |
| `ADDITIVE` | 源 Alpha 加权叠加 | 否 |

三种通道都测试深度，在原版不透明阶段结束后按表中顺序提交。排序单位是程序化图层，原版透明物体在自己的阶段绘制。当前桥接使用顶点色和全亮。环境光、深度淡出、折射和独立泛光请求回退到基础颜色，并在图层统计和诊断中报告。`registerMaterial` 可预登记只读材质和回退键，`capabilities` 可查询后端能力。

`ProceduralLimits` 可收紧每实例的图层、点、三角形、候选格、顶点和内存上限。默认每实例 32 层、12,000 点、84,000 顶点，客户端另执行世界、命名空间及视图上限。图层可用 `BODY`、`OUTLINE`、`DETAIL` 声明预算优先级。`layer(id, style, priority, ProceduralLayerLimits(maxGridPoints = 800), draw)` 单独限制本层投影点，过密时整体增大网格间距。本层的直接点仍使用总点数额度。画布回调内可用 `remainingBudget()` 查询当前额度，排队的网格在回调结束后采样。

内存上限覆盖当前图层的工作区和等待上传的顶点数组。已结束图层的工作区可由后续图层复用。`playback.memoryStats(layer)` 分别给出估算的工作区峰值和保留的顶点数组容量。原有 `stats(layer).temporaryBytes` 给出本层构建时两者同时占用的估算峰值，包含顶点数组扩容时的重叠。实际顶点数据量由 `uploadBytes` 给出。

`ClientProceduralScenes.budgetStats()` 和 `budgetStats(namespace)` 返回最近完成视图的共享预算快照，`view` 标识该视图。第一视图完成前、全部场景停止后，以及最近视图没有该命名空间时返回空值。画布内查询本层实际可用额度时使用 `remainingBudget()`。

`ProceduralQuality` 可启用带滞回的距离分档或使用固定倍率。客户端逻辑刻可用 `playback.updateQuality` 和 `updateLimits` 调整下一次视图提取，播放进度连续。调用方可根据并发数调节质量，场次减少后恢复原档。`frame.qualityScale` 是网格实际使用的间距倍率，可一并用于路径间距、独立粒点密度和细分数量。

## 已加载地形

`ClientParticleTerrain.snapshot(level, origin, yaw, reach, below, above)` 在客户端主线程读取已加载区块，生成独立的碰撞盒快照。垂直范围为 `floor(origin.y) - below` 到 `floor(origin.y) + above`，并裁到维度高度。捕获包含相邻来源列，可处理突出来源方块一格的碰撞体。

`peak(radius)` 查询水平圆盘中的最高顶面。`floorAt(local, halfWidth, bottom, feather)` 将局部位置转到世界 XZ，按正方形足迹和外围羽化取顶面。返回高度相对原点。已知的空区域返回 `hasSurface=false`，未知或越界区域返回 `complete=false`。
