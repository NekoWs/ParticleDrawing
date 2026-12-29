# 已知限制

## 仅客户端安装

未安装 ParticleDrawing 的服务器上，客户端模组可以[在本机绘制](getting-started.md#仅在本机绘制)。服务器不会提供 `/pdraw` 世界命令、命令方块和数据包中的 ParticleDrawing 操作、动画目录同步或共享实例。仅安装库本身不会自动生成效果，需要调用方在客户端执行绘制代码。

本地效果能读取当前客户端已加载的世界与实体。脱离追踪范围的实体、服务器私有数据和只在服务端发生的事件需要调用方提供替代输入。渲染后端、光影和平台限制与同版本的共享效果一致。

## Minecraft 1.20 系列

- 1.20.1 的 Forge 和 NeoForge 共用 Forge 包。1.20.2 起分别构建。1.20 没有 NeoForge 目标，1.20.5 没有 Forge 目标。NeoForge 1.20.3 和 1.20.5 使用对应的 Beta 构建。
- 1.20 至 1.20.4 的 Forge 和 NeoForge 主包与 Kotlin for Forge 4 同装会重复导出 `kotlin.*`。如果启动时提示 `ResolutionException` 并提到这两个模块，按[安装说明](getting-started.md#安装)换用 `-kff.jar`。
- Forge 的全部 1.20 系列目标、NeoForge 1.20.2 和 1.20.3、Fabric 1.20 至 1.20.4 都在玩家进入后同步磁盘动画目录。大目录可能在进服后继续写入本地缓存。服务端播放已有动画时仍直接下发播放数据。
- 数据包函数和标签使用复数目录。1.20、1.20.1 不支持宏和续行，1.20 至 1.20.2 不支持 `return run`。参照[各版本的函数写法](datapacks.md#从空目录建包)。
- 1.20.1 三种加载器在本机用 `--quickPlayMultiplayer` 快速连接测试专服时，都遇到过登录握手超时。NeoForge 47.1.106 不装任何模组也复现过。重新连接后可进入并同步动画。
- Forge 49.0.2（1.20.3）扫描内嵌依赖时，Mixin 0.8.5 可能打印 `MainAttributes.getNioAttributes` 的 `FileSystemNotFoundException`。PD 会在插件加载时初始化 MixinExtras。该组合已通过专服启动、客户端渲染和联机验证。
- Embeddium 0.3.31 检测到 PD 向区块顶点写入动态光照时，会记录 `Embeddium-MixinTaintDetector` 提示。该提示说明 Embeddium 的内部类被修改。如果画面异常，排查时请注明两个模组的版本，并在移除 PD 后复查。已验证的组合见[渲染兼容性](shader-compatibility.md#minecraft-120-系列)。

## Minecraft 1.21 系列

- 制作数据包和资源包时，按目标版本设置包元数据。格式编号见[编写数据包](datapacks.md#从空目录建包)。
- Minecraft 1.21.2、1.21.6、1.21.7 和 1.21.9 使用 NeoForge 为对应版本提供的 Beta 构建。版本号见[快速开始](getting-started.md)。
- Minecraft 1.21.9 缺少对应的 NeoForge Iris 构建。Iris 1.9.7 与 Sodium 0.7.3 的 1.21.10 构建无法在 NeoForge 21.9 上启动。[Iris 版本列表](https://modrinth.com/mod/iris/versions?g=1.21.9&l=neoforge)

## 顺序无关透明（OIT）

- `ParticleVisual.orderedAlpha(true)` 可单独把普通 Alpha 粒子送入按深度排序的场景批次。该批次与 OIT、水面、玻璃及其他模组的半透明几何分别合成，彼此之间没有统一排序。标记的实例粒子按四边形提交，排序会增加 CPU 开销。`forceLegacyPipelines` 调试回退会跳过自定义排序。
- 三个加载器的 1.20 系列、Fabric 及 NeoForge 的 1.21 系列和 26.2 通过客户端配置 `[compatibility].weightedParticleTransparency`（默认开）
  为 ParticleDrawing 的普通半透明粒子启用加权 OIT。场景深度仍遮挡粒子，重叠粒子的颜色按不透明度混合。
  这是合成近似，颜色可能与逐层排序略有差异。
- NeoForge 26.3 使用游戏视频设置中的「改进的透明度」。启用后，普通半透明和加色粒子参加原版 OIT。启用 Iris 光影包时，普通半透明粒子使用
  ParticleDrawing 的加权 OIT，由同一个客户端配置控制。
- 使用加权 OIT 时，水、玻璃及其他模组粒子使用各自的渲染路径。加色粒子做加法混合，场景材质、
  实例化和 GPU 粒子也沿用各自的合成路径。

## 只做完整性校验的签名

`.pdrawc` 的公钥随文件一起内嵌，播放前的“验签”只能发现传输损坏和随手改动，不能证明来源：
任何人都能生成自己的密钥对重新签名。涉及不可信文件/服务器的解析路径都另有独立的计数、长度与
索引上限，不依赖签名做安全边界。

## 动画时间轴

- 循环动画的播放周期至少为 100ms。播放头每游戏刻推进 50ms，周期若能整除 50ms，取余后播放头会始终回到起点。
- 函数对象每帧最多补跑 64 次脚本 `tick`。大幅跳转或极高倍速会跳过其余脚本调用，粒子寿命仍按完整经过时间推进。

## 动态光照

地形按网格的顶点采样光照、色调和可选的方块阴影，较窄的锥光和阴影边缘受网格分辨率限制。
Fabric 的 Indigo、Sodium，以及 NeoForge 1.21 系列和 26.2 的 Sodium 都按地形顶点采样。NeoForge 26.3 的 Sodium
适配将动态光并进方块光采样，地形色调按方块中心采样。方块自发光面沿用材质亮度，流体使用单独的渲染路径。
可选光束沿轴线在首次碰撞处收短。采用独立光照模型的光影包可通过
[动态光源快照](lighting.md#客户端配置与光影)读取光源。

## 音频声像

编辑器使用 Web Audio 的等功率声像。播放端用 OpenAL，立体声平衡需要 `AL_SOFT_source_panning`。
缺少扩展时，立体声会退回原有播放路径，声像调节可能听不出变化。Windows 下测试的 1.20 和 1.21 系列运行库均出现过这种情况，动画和声音仍可播放。

使用扩展时，中间声像的线性增益和对侧声道混合方式与编辑器不同，正中与最左、最右的结果一致。
单声道用 OpenAL 的位置声像。

## 光影包

光影包的实测版本、同装的大型模组和已知的加载器版本冲突见[光影与渲染模组兼容性](shader-compatibility.md)。

在 NeoForge 26.3.0.101 上，Iris 1.11.7 与 Sodium 0.9.3-beta.1 通过了进世界和粒子实测。使用
Sodium 0.9.3-beta.3 时，Photon 的地形会出现黑色方格。需要正式版 Sodium 0.9.2 时，可使用
NeoForge 26.3.0.64-beta 与 Iris 1.11.7。[Sodium 上游记录](https://github.com/CaffeineMC/sodium/issues/3984)

启用 Iris 光影包且保留 `[compatibility].shaderCompat`（默认开）时，ParticleDrawing 在 Iris
合成世界后绘制自定义粒子。加法混合、加权 OIT、`depth_fade`、`distortion`、CPU 实例化和
GPU 弹道继续使用各自的效果与执行模式。折射从光影包合成后的画面采样，场景深度负责遮挡与淡出。

普通光影包完成合成后提交粒子。场景材质读取这时的颜色和深度。声明了 `emission` 的粒子用独立浮点缓冲积累发光，再把模糊后的光晕叠回同一目标。鱼眼光影则先把粒子和光晕合进镜头阶段读取的纹理，再进行镜头变形。
可关闭 `[compatibility].particleBloom` 省去 PD 发光缓冲和模糊。光影包产生的泛光仍由包内设置控制。详见[泛光方式](shader-compatibility.md#泛光方式)。折射的各个颜色通道各自校验前景深度，同一批折射材质共用快照。快照包含此前绘制的普通粒子，光影模式下延后绘制的普通粒子也会先进入快照。
Body Camera 1.6.2 的粒子与场景共用最终镜头，鱼眼、晃动、调色和画幅裁剪同时作用于两者。
水和玻璃对粒子的遮挡取决于光影包写入的深度。光影包忽略原版光图时，地面可能看不到粒子照明；
可启用 `shaderLightPools`（默认关），用表面软光斑替换 ParticleDrawing 的地形顶点动态光。
光影包也可以通过[动态光源快照](lighting.md#客户端配置与光影)把粒子灯纳入自己的光照模型。

Nostalgia、Kappa 和 Chocapic13 在低内部分辨率下保留了裁剪后的世界深度，ParticleDrawing
按当前维度的地形程序恢复采样区域，粒子仍按窗口分辨率绘制。Immersive Portals 的内层视图由传送门
控制相机，外层视图可使用 ParticleDrawing 自由镜头。兼容的光影和对应选项见[传送门作者说明](https://qouteall.fun/immptl/wiki/Miscellaneous.html)。

`[debug].forceLegacyPipelines` 用于对照测试旧绘制路径。加色、场景材质和地形动态照明仍可
分别通过 `customAdditivePipeline`、`sceneMaterials` 和 `terrainDynamicLights` 单独控制。

## 接触贴花

贴花按客户端已加载的方块或流体形状投影。光影包额外生成的水波高度不参与碰撞。每次投影最多 64 个面片，平面液体投影优先合并相邻的同高度区域。液体包裹半径超过 4 格或候选包围盒超过 256 个时改用平面投影。

旧配方开启了混合碰撞并且只想在岸边贴花时，需要为接触规则指定 `surface = RecipeCollision.SOLID`。参见[按接触类型分配子效果](api-reference.md#在液面画涟漪)。

## 方块表面软化

`soft` 沿世界坐标六轴查询方块碰撞面，并按距离调整整颗粒子的透明度。
`depth_fade` 按每个片段到已写入深度的表面的距离淡出。见[场景材质](particle-commands.md#读取场景的粒子外观)。

`through_blocks` 使用世界合成后的绘制通道。启用调试项 `forceLegacyPipelines` 时，粒子按场景深度遮挡。

## 原子运行时

- 实例快照在单服务器存档内恢复；跨服务器/分布式持久化不在范围内。快照版本高于当前实现时整组拒绝加载。
- `bind merged` 的成员增删会重建实例级来源；要求增量绑定时用 `bind per_member`。`bind merged` 只有一份实例级来源，成员级 `fade` 会被忽略（命令仍接受参数）。
- 冻结 LOD 通过停止/恢复成员来源实现，恢复时会移除旧来源并重新出生粒子，不保证逐粒子位置连续；消退期内的成员会在新来源上重新写 `closing`。
- 指标中的粒子数是服务端计数近似值，standard 模式由客户端模拟的粒子不计入逐粒子统计。
- 覆盖采样的 `coverage`/`actualGap` 是估计值；精确最近邻测量不在范围内。
- 快照与定义的 JSON 解码严格：未知枚举、非法字段类型、非正版本号都会显式失败。
- `births_per_tick` 预算按“绑定/重建来源时的一次性投放”扣减；standard 模式逐颗出生在客户端完成，服务端没有逐颗扣减点。
- `Item` 所有者与 `GPU` 实例模式在运行时层返回 `unsupported`；定义引用目前支持命名发射器与命令回放，不解析锚点的发射器模板暂未接入。
- `member.present` 只对带方块 ID 的成员有效：区域来源与 `from block` 会记录方块 ID；实体/点集成员、API 直接构造的成员恒为 `1`。`block_break` 在方块移除前触发，事件驱动守卫在同一次事件里读到的仍是 `1`，要跟“变空气”请用周期守卫。
- `member_*` 输入只对成员级守卫有效；实例级守卫与事件过滤器在编译期拒绝引用，不会静默失效。
- `member.present` 每次读取消耗 `queries_per_tick` 预算，且只在条件真正引用该变量时才读世界；预算耗尽按未知（`1`）处理。
- 无限寿命来源 `stop` 后条目会保留给后续 `clear/delete` 发 `REMOVE`；该维度没有在线玩家时条目会自动回收。待清理的条目不占活跃来源名额。
- standard/instanced 来源的运行时可见性撤销发送 `STOP`（现有粒子走完寿命），重新允许后重发 `START`；`burst` 一次性来源不重放、也不支持 owner 可见性门控。
- 同维度重生不重发 standard 来源、不重复触发玩家事件；跨维度重生会补发 `player_leave`/`player_join`/`dimension_change`（NeoForge 的 `PlayerRespawnEvent` 不触发换维度事件）。
- 运行时事件驱动守卫使用事件发生的 tick 作为 grace/fade 起点；`block_break`/`block_place` 在方块状态变更前触发。
- 相机 FOV 在两端都按“有 SET 时 SET 绝对值、无 SET 时 OP 按绝对值”解释（与编辑器 `cameras.js` 预览一致）；其他相机分量统一 SET+OP。
- `ParticleSeed` 新增 5 个采样字段属于 alpha 阶段 ABI 变化：Java 构造器经 `@JvmOverloads` 保持兼容，但 Kotlin `copy`/默认参数调用需要重新编译；后续新采样元数据应改为嵌套对象以避免再次破坏签名。
- Tab 补全允许输入处于未完成状态。执行期错误会记录原因和可搜索的命令文本，可按回显中的错误 ID 查找服务端日志。尾随 token 会提示“不能在此处继续写 …”，并建议按 Tab 查看可用项；`emitter`/`use` 同时接受 `mode <模式>` 与裸模式，`bind` 的持续发射同时接受 `emit`/`start`。
- 客户端动画脚本/UV/音频错误不再 `println`，进入有界诊断环（`Diagnostics`），由客户端日志限频落地，并可在 `/pdraw animation debug` 查看最近 10 条；该命令在专用服务端会明确回“只能在客户端执行”。
- 延迟出生/`ParticleBatch.clear`/`ParticleGroup` 移除已会撤销排程或走 `cancelPending`；`ParticleGroup` 的延迟成员与程序已下发后的实体/静态变量变更有 API 级限制（见下）。命令组延迟动作失败会记录到 `group <name> status`，在线执行者会收到一次回显，日志按首次/每 5 秒限频。
- `ParticleGroup` 程序首次下发后再调用 `defineEntity` 会抛本地化误用异常；`setVariable` 已下发后走增量变量载荷，不再全量重发；`add` 新增成员同样会抛 `error.group.members_after_delivery`（当前协议没有“运行中加入成员”通道，全量 re-arm 会导致双重变换）。`retire`/`onAnimationComplete` 之后追加无限时长表达式会被拒绝。
