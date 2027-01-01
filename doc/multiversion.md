# 多版本构建

Minecraft 1.20 系列提供 Forge、NeoForge 和 Fabric 目标。1.20.1 的 Forge 和 NeoForge 使用同一份 Forge 构建。
1.21 至 1.21.11 以及 26.2、26.3、26.4 继续提供 NeoForge 和 Fabric 目标。游戏、加载器和 Java 的对应关系见[快速开始](getting-started.md)。

**构建模组**　根目录运行 `gradlew build` 默认构建 NeoForge 26.3。其他目标参见[独立构建](#构建与运行)、[1.20 系列](#构建-120-系列)和 [Fabric](#fabric)。

**维护适配层**　先查[共享文件规则](#共享文件的替换与排除)和[适配步骤](#适配与迁移)，再做[客户端自检](#客户端自检)。修改实例绘制时核对[统一缓冲块的上限](#使用统一缓冲块的实例批次)。

## 代码边界

| 目录 | 职责 |
| --- | --- |
| `shared/core/` | 独立构建面向 Java 21，1.20 至 1.20.4 在宿主内编译为 Java 17，包含动画解析与验签、脚本求值、时钟、外观与曲线模型、发射器步进和采样、贴图选帧、数学类型 |
| `platforms/neoforge-common/src/` | 三个加载器共用的游戏 API、命令、载荷、运行时和渲染实现，另保留 NeoForge 事件接线 |
| `platforms/minecraft-1.20/src/` | 旧版顶点写入、粒子渲染、载荷路由、时钟与视距 |
| `platforms/forge/src/`、`platforms/forge/targets/<版本>/` | Forge 入口、加载器事件、网络接线与目标依赖 |
| `platforms/fabric/src/` | Fabric 入口、网络、配置和 Minecraft 接口适配 |
| `platforms/fabric/targets/<版本>/` | Fabric 目标依赖、Java 工具链、复用的游戏适配与版本差异 |
| `platforms/neoforge-<版本>/` | 版本依赖、模组清单、Mixin 配置和原生接口适配 |
| `platforms/neoforge-adapters/src/` | NeoForge 适配家族共用的事件和游戏接口接线 |
| `platforms/render-adapters/src/` | 跨加载器的可选渲染接口适配 |
| `gradle/neoforge-platform.gradle` | 源码组合、工具链、开发运行和发布 |

`verifyPlatformIndependence` 检查核心的源码、依赖、字节码引用和 Java 21 字节码上限。

## 共享文件的替换与排除

目标版本可以通过 `platforms/<目标>/target.properties` 把共享树里的个别文件换掉，两个属性语义不同：

| 属性 | 含义 | 约束 |
| --- | --- | --- |
| `shared_replacements` | 这一版要用自己的实现代替共享那份 | 目标目录里**必须**有同名文件，缺了会让构建直接失败 |
| `shared_exclusions` | 这一版完全不需要这个文件 | 共享那份不参与编译，目标目录里也不该有同名文件 |

分成两个属性是为了避免一种很难发现的事故：把「换掉」和「不要」混在一起时，
漏写或删掉目标文件不会报错，共享版本被排除、又没有替代品，类和测试就这么静默消失了。
构建期会校验 `shared_replacements` 指定的文件位于目标目录或它的适配层。

NeoForge 和 Fabric 在 `target.properties` 中通过 `minecraft_adapter` 复用现有游戏目标，通过 `source_overlays`
按优先级列出包含 `java/`、`kotlin/` 或 `resources/` 的适配目录。路径相对仓库根目录，目标自己的
`src/main/` 优先。`source_overlays` 不随 `minecraft_adapter` 继承：26.2 的设备批处理只由 26.2 目标选入，
1.21.9–1.21.11 复用 26.2 的通用适配，但继续走自己的 OpenGL 入口。
NeoForge 继承目标的共享文件排除可用 `allow_shared` 恢复。用 `source_exclusions` 从低优先级
目录排除不适用的文件，可使用以 `/**` 结尾的目录模式。CI、Maven Central、Modrinth 和 GitHub Release 会发现
`platforms/neoforge-*/target.properties` 中声明的目标。

1.21.1 目前排除了 `BatchedQuadParticleGroup` 与 `OrientedQuadRenderState`（那是 26.x 渲染管线的类），
以及依赖它们的两个几何测试。
游戏侧 API、锚点与网络同步、贴图加载、顶点提交留在平台层。各版本渲染桥使用核心算出的 UV 矩形，
发射器在解析锚点后用核心坐标步进。一次游戏构建将核心与平台源码归入同一个模组。

## 类型与原生服务

模组调用的类型映射和 Java/Kotlin 方法见 [API 调用环境](api-reference.md#调用环境)。数据包的版本字段见[`pack.mcmeta`](datapacks.md#从空目录建包)。

动画模型使用 `work.nekow.particledrawing.math.Vec3` 与 `ResourceId`。游戏入口接受 Minecraft 原生类型。
Kotlin 可用 `toCore()` 和 `toMinecraft()` 转换 `Vec3`，Java 可调用 `VectorInteropKt` 的同名静态方法。
直接构造核心模型的旧调用方在迁移到多版本构建时需重新编译。

OGG 解码通过 `ScriptWavePcm.OggReader` 服务接口接入，NeoForge 目标提供 STB 实现。WAV 由核心读取。
动画验签使用 Java 的 Ed25519，独立宿主还需提供与 Gson 2.10.1 API 兼容的运行时。

## 构建与运行

各目标共用 `-PpdSelfTest`。服务端启动后会检查粒子预算、动画、命令、光照和语言表等。Gradle 在启动前将当前构建目录的 `serverSelfTest/<任务名>.txt` 重置为 `RUNNING`，自检全部通过后才写入 `PASS`。即使 GameTest 正常退出，缺少本次通过标记也会使任务失败。CI 另查日志中的 `[PD-SELFTEST] PASS`。

服务端自检使用开发环境的类和资源。即使将 `build` 与自检放在同一条命令里，主 JAR 和源码 JAR
也会排除自检入口、用例和夹具。组合文字的 Unifont 字库在构建时转成二进制点阵，主 JAR 保留全部字形和许可，
源码 JAR 省去字库数据。核心测试逐字核对原始字宽和每行像素。

Windows 上的自动化验证使用 `tools/recording/gradle_job.py`。它关闭可复用的 Gradle 和 Kotlin daemon，将 Gradle、Minecraft 和其他子进程绑定到同一个 Windows Job。任务完成、异常、超时或启动器被结束时，系统会清理该任务的进程树。日志位于 `build/guarded-gradle/`，默认超时 30 分钟，可用 `--timeout <秒数>` 调整。

```powershell
python tools/recording/gradle_job.py -- -p shared/core build
python tools/recording/gradle_job.py -- -p platforms/neoforge-1.21.1 build runGameTestServer -PpdSelfTest
python tools/recording/gradle_job.py -- -p platforms/neoforge-26.2 build runGameTestServer -PpdSelfTest
python tools/recording/gradle_job.py -- -p platforms/neoforge-26.3 build runGameTestServer -PpdSelfTest
python tools/recording/gradle_job.py -- -p platforms/neoforge-26.4 build runGameTestServer -PpdSelfTest
```

`build` 执行回归测试与打包检查。`runServer -PpdSelfTest` 启动专服，完成共享自检后停止。
1.21.1 的 `runGameTestServer` 还会加载该目标下 `src/gameTest/` 的注解式射灯用例和结构模板。
客户端可用 `runClient`，专服可用 `runServer`。游戏目录为 `run/<目标>/<运行名>/`，动画、粒子图片和存档
放在相应目标的运行目录内。[CI 矩阵](../.github/workflows/build.yml)

## 构建 1.20 系列

使用 JDK 25 启动 Gradle。游戏和模组在 1.20 至 1.20.4 用 Java 17，在 1.20.5 和 1.20.6 用 Java 21。
部分旧 Forge 依赖还需要 JDK 8 运行构建工具。Gradle 可通过工具链解析，CI 预先安装这些 JDK。

```powershell
python tools/recording/gradle_job.py -- -p platforms/forge -PminecraftVersion=1.20.1 build
python tools/recording/gradle_job.py -- -p platforms/neoforge-1.20.4 build
python tools/recording/gradle_job.py -- -p platforms/fabric -PminecraftVersion=1.20.6 build
```

Forge、Fabric 输出在 `platforms/<加载器>/build/<游戏版本>/libs/`，独立 NeoForge 目标输出在
`platforms/neoforge-<游戏版本>/build/libs/`。默认安装主包。已有 Kotlin for Forge 4 时，按[安装说明](getting-started.md#安装)改用 `-kff.jar`。
Forge 1.20 至 1.20.4
由 `renameJar` 生成 SRG 主包，`-unobfuscated.jar` 是开发中间产物。1.20.6 使用官方名称。
`verifyForgeJar` 检查最终包的 Mixin 清单和重映射。三个加载器都会检查相机钩子和着色器所用的雾效函数签名。

1.20 系列的原版相机朝向局部 +Z。提交广告牌顶点前将相机旋转转换为 1.21 使用的局部 −Z 约定，保持四边形正面朝向和贴图左右方向。1.20 至 1.20.4 在姿态栈上叠加镜头滚转，1.20.5 和 1.20.6 在视图矩阵上叠加。动画数据和编辑器的角度约定保持不变。

1.20 系列绑定着色器时会重新应用 JSON 中的混合设置。PD 在注册实例、场景和加权透明着色器时保留各绘制批次设置的混合参数。普通加色粒子借用原版着色器，只在提交该批次时保留加法混合，提交结束或异常时恢复原设置。

- Forge 目标读取 `platforms/forge/targets/<版本>/target.properties`。1.20、1.20.1 使用旧版 SimpleChannel，
  1.20.2 起用 ChannelBuilder。1.20.5 缺少 Forge 目标。NeoForge 1.20.1 直接用上面的 Forge 命令构建。
  Forge 48 至 50 的 `NetworkRegistry.validateChannels` 按消息来源选择校验器。只允许远端服务端缺少 PD。
  `PlayChannelTest` 通过注册表检查两个方向的缺失和协议不匹配情况。
- `gradle/minecraft-1.20.gradle` 按版本组合共用适配层。1.20 和 1.20.1 从连接选项读取视距，1.20.3 起读取游戏刻速率，
  1.20.5 起用原版 StreamCodec。顶点缓冲、动态光照、实例批次和加权透明沿用 1.21.1 的计算与合成过程。
  1.21.2 起视锥裁剪接口返回整数，边缘相交和完全在内的包围盒都应保留。版本切换由 `TrailVisibilityTest` 和客户端自检共同验证。
- Forge 的全部 1.20 系列目标以及 NeoForge 1.20.2、1.20.3 用加载器握手。Fabric 1.20 至 1.20.4 用登录查询核对协议。
  这些目标在玩家进入后同步动画目录，正在播放的动画仍随播放包下发。NeoForge 1.20.4 起和 Fabric 1.20.5 起在配置阶段同步。
  超出单包限制的目录清单、程序和配方经过分片传输。SimpleChannel 的方向内编号按 `NetworkHandler` 注册顺序生成。

## Fabric

Fabric 构建使用 JDK 25 运行 Loom。1.20 至 1.20.4 使用 JDK 17，1.20.5 至 1.21.11 使用 JDK 21，26.x 使用 JDK 25。
`minecraftVersion` 缺省为 26.3，所有目标使用根 `gradle.properties` 的 `mod_version`。

`targets/<版本>/target.properties` 中的 `loader_version` 和 `fabric_api_version` 用于开发环境。
经联机验证的较低安装下限由 `min_loader_version` 和 `min_fabric_api_version` 指定，未指定时沿用开发版本。
1.20 系列使用 Loader 0.20.1 构建，最低支持 0.16.10。1.20.1 使用 Fabric API 0.92.13 构建，最低支持 0.92.2。
`verifyFabricJar` 会核对最终重映射 JAR 中的依赖声明。

```powershell
python tools/recording/gradle_job.py -- -p platforms/fabric '-PminecraftVersion=1.21.11' build
python tools/recording/gradle_job.py -- -p platforms/fabric '-PminecraftVersion=26.2' build
python tools/recording/gradle_job.py -- -p platforms/fabric '-PminecraftVersion=26.3' build
python tools/recording/gradle_job.py -- -p platforms/fabric '-PminecraftVersion=26.4' build
```

产物位于 `platforms/fabric/build/<Minecraft 版本>/libs/`。运行 `runClient` 或 `runServer` 时，游戏目录为
`run/fabric-<Minecraft 版本>/<运行名>/`。配置位于游戏目录内的
`config/particledrawing-client.properties` 和 `config/particledrawing-server.properties`。
存档可在 `serverconfig/particledrawing-server.properties` 覆盖服务端选项。
在同一工作区并行构建不同 Fabric 版本时，为各版本传入独立的 `--project-cache-dir`，隔离 Gradle 的任务输出记录。

Fabric 的 `runServer -PpdSelfTest` 运行与 NeoForge 共用的服务端契约自检，完成后停止服务器。
Fabric 联机使用相同的载荷定义和命令实现。安装了 ParticleDrawing 的 Fabric 服务器要求匹配的客户端构建。

新增 Fabric 版本时，在 `platforms/fabric/targets/<版本>/target.properties` 声明依赖和 Java 工具链，
并选择现有 Minecraft 源码适配。1.20 和 1.21 系列使用官方映射重映射，26.x 使用官方原生命名。CI 和 GitHub Release 自动读取这些目标。
`fabric_adapter` 按逗号列出 `platforms/fabric/src/` 下的适配层，靠前的同路径源码和资源优先。目标的 `src/main/`、`source_overlays` 依次优先于这些适配层。
用 `source_exclusions` 排除当前渲染接口用不到的旧宿主文件。命令、配置定义、网络编解码、运行时和自检由所有版本复用。
客户端用同一场景验证默认渲染和 Iris 下的动态光照、加权 OIT 与相机，另行验证专服。

| Minecraft | 渲染适配 |
| --- | --- |
| 1.20–1.20.6 | 复用旧顶点格式和 OpenGL 合成，按游戏版本匹配雾效与地形光照 |
| 1.21、1.21.1 | 使用原版粒子顶点提交和旧着色器注册 |
| 1.21.2–1.21.4 | 保留同一粒子几何与合成过程，按原版着色器管理器解析程序 |
| 1.21.5–1.21.8 | 接入 GPU 纹理和缓冲，使用共用的 OpenGL 粒子合成 |
| 1.21.9–1.21.11 | 从原版粒子渲染状态提取几何，复用同一 OpenGL 合成实现 |
| 26.2、26.3、26.4 | 使用原版渲染设备提交粒子与加权透明 |

## 使用统一缓冲块的实例批次

1.20.x、1.21.x 和 26.2 共用实例合批逻辑。CPU 仍按 128 颗一页保存实例和裁剪范围。材质、坐标原点和帧参数相同的相邻页，可以在提交时合并到设备支持的容量，最高 8192 颗。被裁掉的页会切断合并，需要排序索引的透明页仍逐页绘制。按深度重排成连续记录的透明实例可以合并，顺序保持不变。

每轮 GPU 弹道单独持有常驻缓冲。种子数量超过所选容量的一半时，PD 会把同一轮的种子合并上传。较小的发射仍用 128 颗的小页，避免每轮都预留完整的大缓冲块。

首次遇到可合并的页时，1.20.x 和 1.21.x 使用现有 OpenGL 程序的顶点和片元源码编译更大的实例数组。26.2 通过游戏的渲染管线传入数组容量。OpenGL 查询当前上下文的 `GL_MAX_UNIFORM_BLOCK_SIZE`，Vulkan 读取游戏选中设备的 `maxUniformBufferRange`。颜色格式、混合方式、网格和穿墙设置不同的管线分别验证和缓存，单条管线失败时可独立降档。资源重载更换着色器后重新检查。

排序表和帧参数仍占 544 字节。小批次和不支持合并的设备沿用原着色器。详见[容量和回退条件](known-issues.md#大批量实例绘制)。

## 客户端自检

使用独立测试目录和同版本的本机原版服务器。将下面的地址和目录换成测试环境实际值。Windows 上通过隐藏桌面启动。隐藏启动器只在子进程树设置 `PD_HIDDEN_DESKTOP=1`，测试客户端和后台录制也启用 `pd.backgroundCapture`。这些模式下游戏会跳过鼠标捕获。正常交互式启动不设置这些标记。

```powershell
python tools/recording/gradle_job.py -- runClient -PpdClientSelfTest=local "-PpdQuickConnect=127.0.0.1:25565" "-PpdRecordProfile=D:/test/pd-neo"
python tools/recording/gradle_job.py -- -p platforms/fabric -PminecraftVersion=26.3 runClient -PpdClientSelfTest=local "-PpdQuickConnect=127.0.0.1:25565" "-PpdRecordProfile=D:/test/pd-fabric"
```

- `local` 确认没有协商 PD 通道，并检查本地生成、运动、组程序、发射器、预算、贴图、配方、关键帧和动画回收。
- `dedicated` 使用同版本且安装了 PD 的专用服务器，确认已协商 PD 通道后运行同一组本地绘制测试。
- `sync` 和 `rejoin` 分两次连接同一台独立安装 PD 的专服，核对实际下发、重连补发和删除，步骤见下。
- `server` 使用集成服务端。将 `-PpdQuickConnect` 换成 `-PpdQuickPlay=<测试存档名>`，检查服务端下发和本机创建的同 ID 组互不干扰，验证液体接触、流动水投影和岸边裁剪。
- `transition` 连接原版测试服。看到 `READY FOR LEVEL CHANGE` 后，通过测试服控制台把玩家传送到另一个维度，检查旧句柄失效、待执行操作清理和新关卡绘制。
- `soak` 在同一关卡反复创建和销毁粒子组、实例及 GPU 粒子，核对每轮释放的容量，见[长跑设置](background-capture.md#循环回收与长跑)。
- NeoForge、Forge 和 1.20 系列 Fabric 的 `benchmark` 固定视角，依次测空场景、普通粒子、本地静态组、一组和四组旋转粒子。每组 1024 颗，预热 150 帧后记录 600 帧的帧间隔与渲染线程分配量。

通过时日志显示 `[PD-CLIENT-SELFTEST] PASS`，客户端自行关闭。断言失败或未生成通过标记时 Gradle 任务失败。测试入口和夹具仅在传入 `-PpdClientSelfTest` 时编入，打包前移除该参数。

### 专服重连

1. 使用全新的测试目录和空测试服，只允许一个测试玩家加入。将 `local` 换成 `sync`。看到 `READY FOR SYNC` 后，在专服控制台执行 `execute at @p run pdraw draw circle as pd_sync at ~ ~1 ~ radius 2 count 32 life -1`。客户端把收到的 32 个成员 UUID 记入测试目录的 `pd-sync-ids.txt`，通过后退出。
2. 保持专服运行，不再发绘制命令。保留客户端目录和玩家位置，将 `sync` 换成 `rejoin` 再启动。只有补发的 UUID 全部相同才会显示 `READY FOR DELETE`。此时在专服控制台执行 `pdraw particle delete group pd_sync`。客户端确认活跃数归零后通过。每轮换新目录，不复用旧记录。

如果第二次登录在 Forge 的 `FMLHANDSHAKE` 阶段超时，先检查服务端是否收到模组列表回复、是否有第二次 `joined the game`。用不装 PD 的 Forge 测试服连续运行两次 `local` 做对照。未进入游戏的连接不能验证补发。

## 适配与迁移

- `PlatformCompat` 封装发包、时钟、资源标识、实体查找、光图、区块标脏和权限的版本差异。
  若需整份替换共享文件，在目标配置的 `shared_replacements` 中列出对应路径。
- 1.21 和 1.21.1 使用 `VertexConsumer` 和 `ParticleRenderType` 渲染粒子。`Identifier` 与
  `BlockAndLightGetter` 映射到该版本的原生类型，编译后由 `drop_alias_facades` 清除别名生成的空类。
- 1.20、1.21 系列和 26.2 为 ParticleDrawing 普通半透明粒子提供加权 OIT，各目标共用颜色与透射率算法。
- 26.3 接入 Renderpearl 及原版 OIT。加色粒子分别提供深度范围、透射率和颜色累积管线。启用 Iris 光影包时，普通半透明粒子改在光影合成后执行加权 OIT。
  服务端配置在 `config/particledrawing-server.toml`，世界可用 `syncedconfig/` 下的同名文件覆盖。
  迁移旧世界时将 `serverconfig/particledrawing-server.toml` 移到该世界的 `syncedconfig/`。
  26.2 继续使用 `serverconfig/`。[NeoForge 26.3 迁移说明](https://docs.neoforged.net/primer/docs/26.3/)
- 共享播放使用相同游戏版本和加载器的构建。新增目标时分别验证仅客户端安装、双端渲染、Mixin 注入和专服加载。

各目标共用动画格式与网络载荷。当前协议为 71，代码动画网络编码为 16，和[动画文件版本](compatibility.md#联机与文件是两套版本)分开维护。客户端与服务端需一起更新。各加载器在握手、登录或配置阶段完成协议校验。本地绘制允许连接没有 ParticleDrawing 的服务器，客户端只向已协商的通道发包。
命令 v2 的发射器颜色公式使用 RGB 向量输出，客户端使用与服务端相同的配方求值语义。平台功能差异见[已知限制](known-issues.md)。

Iris 最终合成钩子由客户端 Mixin 插件按目标类和方法签名注册。缺少 Iris 或对应目标时跳过，读取目标字节码和注入过程中的错误仍由加载器报告。

重生行为已在 26.2/26.3 反编译源核对：两版 `ClientPacketListener.handleRespawn` 都只在维度变化时重建
`ClientLevel`，服务端 `PlayerRespawnEvent` 都在新玩家加入后触发、且不触发换维度事件。发布前建议在每个
目标手工冒烟：同维度死亡重生、跨维度重生、末地征服重生各一次，确认粒子/程序/相机预览按预期清理与恢复。

## 持续集成

`master` 推送和 PR 都会触发 **Build**。普通推送和 PR 跑快速检查。推送到 `master` 的最后一个提交标题包含 `[full-ci]` 时，改跑与发布前相同的只读全量验证，不签名、不发布。快速和全量分别只保留最新任务。仅推送一个只修改 `mod_version` 的提交时，普通分支任务跳过构建，由发布标签触发全量验证。

- 快速检查运行 CI 脚本测试、独立核心测试，以及三个加载器的编译和单元测试。Forge 选择 1.20.1、1.20.2、1.20.6，NeoForge 和 Fabric 各自覆盖 1.20 的代表目标、1.21.1、1.21.11、最新目标及提供 `SceneParticleGraphics.kt` 的游戏版本。共享渲染代码通过 `SceneTextureHandle` 引用纹理，26.2 和 26.3 使用 `AbstractTexture`，26.4 使用 `TextureHandle`。
- 两种检查都核对仓库文档链接、[公开 JVM 签名和未重编调用方](development/api-audit.md#稳定接口门禁)，从本轮暂存仓库取包编译 Java 和 Kotlin 教程。搜索重载可下载 `api-reference`。
- **Full build and release** 按游戏版本从新到旧构建每个加载器的全部目标，逐个执行服务端自检。另在 Fabric 26.3、Forge 1.20.1 检查内嵌包和调用链接，并在 NeoForge 暂存制品合并后检查 1.20.4 KFF 分类包及 26.3 独立、内嵌、双宿主专服。检查失败就停止发布。手动启动时将标签留空可只验证所选分支。
- 发布前先推送代码并确认 **Build** 通过，再提交版本号和对应标签。已推送的标签固定了源码，修复编译错误后需用新标签发布。

构建遇到 HTTP 429、部分 5xx、连接超时或 Fabric Loom 下载连接意外关闭等临时错误时，CI 最多重试两次。Gradle 仅报告找不到 Foojay 插件标记或 Fabric Loom 构建脚本依赖时，CI 会在同一任务内重新检查依赖元数据并重试。遇到编译错误或测试失败时直接报告失败。NeoForm 从 NeoForge 官方仓库解析。服务端自检通过且世界保存完成后，CI 会清理迟迟未退出的进程。GameTest 目标还须报告 GameTest 通过。

## 发布

### 候选版验收

1. 冻结稳定范围，审查[增量与弃用策略](compatibility.md)。核对 `Unreleased` 的迁移说明；发布脚本优先读标签内的同名版本段，否则使用该段。发布后整理归档，不在下一轮重复列入旧变化。
2. 核对矩阵、成品消费者及服务端日志。全量任务不能代替客户端。至少在登录握手和配置协商两代检查仅客户端、双端同步、断线重连与跨维度清理，记录实际加载器与后端。用固定机位复测普通、一组、四组和长跑，检查上传与降级路径。失败、缺测与已知限制分开记录。
3. 第一轮 RC 交给独立 Java、Kotlin 下游及整合包试用，分别核对独立安装、内嵌和升级。第二轮 RC 只修阻断问题，复查反馈和回归。记录下游项目、构建、结论和待处理问题；仓库自带消费者不能替代外部反馈。仍有数据损坏、崩溃、接口破坏或不可解释的性能回退时，不晋升正式版。
4. 取得发布确认后再更新版本和推送标签。发布后核对各渠道下载、主包摘要、依赖坐标和预发布标记。失败时保留旧版本和已发布标签，修复后发布新版本。

### 制品与渠道

每个目标生成 `particledrawing-<Minecraft版本>-<加载器>-<version>.jar`，主 JAR 内嵌核心。
1.20 至 1.20.4 的 Forge、NeoForge 主包及 NeoForge 1.21 至 1.21.3 将 Kotlin 标准库并入同一个 FML 模块。1.20 至 1.20.4 同时从主包生成 `-kff.jar`，只移除标准库并声明 Kotlin for Forge 4 依赖，打包检查比对其余文件。1.20.5 和 1.20.6 的发行包通过 Jar-in-Jar 提供标准库，与 Kotlin for Forge 5 按依赖坐标选取同一份库。NeoForge 1.21.4 至 1.21.11、26.2、26.3 和 26.4 也使用 Jar-in-Jar。
源码 JAR 包含同一次构建的核心与平台源码。

Maven 坐标为 `work.nekow:particledrawing-neoforge-<Minecraft版本>:<version>`，旧发行版使用
`work.nekow:particledrawing:<version>`。`verifyPackagedCore` 检查包内核心与宿主实现，
`verifyPublishedDependencies` 检查 POM 对独立核心的引用。

一个 `v<version>` 标签对应所有目标。GitHub Release 复用各平台通过构建和服务端自检的同批产物，汇集 Forge、NeoForge 与 Fabric 的主 JAR、源码 JAR、适用版本的 `-kff.jar` 和 `SHA256SUMS`。
Modrinth 校验 GitHub Release 的运行时 JAR 后，按加载器和游戏版本发布。存在 `-kff.jar` 时，作为同一版本的附加文件，默认下载主包。1.20.1 只发布一份 Forge 制品，同时标记 Forge 与 NeoForge。Maven Central 发布独立 NeoForge 目标。1.20.2 至 1.20.4 同时提供 `kff` 分类包。
推送标签后，构建、自检和三个渠道的发布都自动执行，结果记录在 **Full build and release**。
Maven 发布前通过 [Central Publisher API](https://central.sonatype.com/api-doc) 逐个核对坐标。只有明确返回未发布的坐标才会加入签名包。发布接口返回 HTTP 429 时，工作流默认等待 30 秒、60 秒后重试。若服务端要求等待更久，按 `Retry-After` 执行，超过 180 秒则停止本轮尝试。
工作流为 Central 部署预留 60 分钟。状态变化时立即记录进度，等待期间每 5 分钟记录一次。进入 `PUBLISHING` 后每 30 秒查询一次，截止时再检查一次。
若仅 `publish` 作业失败，在原标签运行中选择 **Re-run failed jobs** 即可复用仍在保留期内的构建产物。已保存的 Central 部署 ID 会用于恢复发布，已发布的 GitHub 文件会重新核对校验值，Modrinth 会跳过已有版本。
RC 在 GitHub 标为预发布，不设为最新正式版，在 Modrinth 归入 `beta`。恢复发布时若 GitHub 草稿、已有 Release 或对应的 Modrinth 版本类型与标签不符，脚本会停在该渠道，需先核对版本标记。
已有 GitHub Release 的标签可从 Actions 的 **Publish to Modrinth** 按加载器补发。
