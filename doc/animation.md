# 动画播放与构建

[播放文件](#播放动画文件) · [用代码播放](#kotlin-与-java-入口) · [代码构建动画](#代码构建动画) · [轨道属性](#trackpr)

## 播放动画文件

1. 从[编辑器](https://nekows.github.io/ParticleEditor/)导出 `.pdrawc`，放入游戏或服务端工作目录的 `animations/`。[开发环境目录](multiversion.md#构建与运行)
2. 用 `/pdraw animation list` 查名称，再用 `/pdraw animation play <名称>` 播放。命令方块还要指定位置。
3. 需要停止时，`/pdraw animation stop` 会停止当前维度的**所有动画和锚定特效**。只想停一个，请保存 [API 返回的播放对象](#kotlin-与-java-入口)。

| 命令 | 用途 |
| --- | --- |
| `/pdraw animation list` | 列出动画名称 |
| `/pdraw animation play <名称> [位置]` | 播放动画。命令方块需给出位置 |
| `/pdraw animation var <名称> <值>` | 更新当前维度播放中动画的同名函数对象变量 |
| `/pdraw animation stop` | 停止当前维度的动画与锚定特效 |
| `/pdraw animation camera <名称>` / `/pdraw animation camera stop` | 预览动画摄像机或退出预览。在单人游戏中使用 |
| `/pdraw animation debug` | 查看播放状态 |

播放器支持 **v18 至 v24**。带函数对象或 UV 公式的文件至少需要 **v22**。旧脚本先按[公式迁移](formula-migration.md)修改，再从工程重新导出。文件签名只校验完整性，不能证明作者身份。计数或解压大小超过上限会拒绝播放。

<details>
<summary>各文件版本与拖尾行为</summary>

| 文件版本 | 新增的数据 |
| --- | --- |
| v19 | 速度对齐、拉丝强度、方块表面淡出、丝带长度 |
| v20 | 管状拖尾截面 |
| v21 | 拖尾两端的宽度和颜色、粒子消失后尾迹的停留时间 |
| v22 | 当前播放器接受的函数对象和 UV 公式 |
| v23 | 场景材质和模型资源引用 |
| v24 | 普通粒子、函数对象的自定义拖尾截面、扭转、长度上限和隐藏头部。自定义截面覆盖规则管面，以拖尾半宽为坐标单位 |

编辑器可逐层设置。用代码生成时，在 `particle` 或 `function` 内配置 `renderOptions = ParticleRenderOptions(...)`。丝带和管状拖尾按游戏刻记录世界位置，跳转和回卷会重新记录。

启用拖尾后可在 `renderOptions` 中传入 `trailStyle = ParticleTrailStyle(lingerTicks = 12, tailWidth = 0.25f, headWidth = 1.5f)`。宽度倍率范围为 0–8，默认尾端 0、首端 1。两端颜色可分别覆盖 RGBA，省略时由粒子本色从透明过渡到当前透明度。停留时间为 0–200 刻，粒子消失后路径冻结，按播放时钟逐渐隐去。手动停止、跳转和循环回卷会清除这次播放的历史拖尾。

锚定特效暂停播放后，活体拖尾会保留已有采样，已脱离的尾迹也暂停淡出。恢复播放时沿原路径继续。播放选项中的 `loop` 可覆盖文件内的循环设置。

加载时还会检查轨道关键帧时刻是否单调不减，以及自定义缓动控制点的 x 是否在 0 到 1 之间。不符合约束时，播放器会拒绝文件并显示原因。

</details>

### Kotlin 与 Java 入口

直接播放服务器动画目录中的文件可调用 `Animation.loadFile("magic_circle").play(level, origin)`。保留返回的 `Animation` 可单独停止或更新变量。文件名可通过 `Animation.fileNames()` 查询。

`Animation.play(players, origin)` 与 `Effects.play(key, players, anchor)` 要求玩家集合非空且属于同一关卡。显式传入 `level` 时，每位玩家都必须在该关卡内。跨关卡调用会在发送前抛出 `IllegalArgumentException`。向多个维度播放时按关卡分别创建并保存句柄，停止时逐个调用 `stop()`。

服务端的特效结束和参数变更通知按登记顺序执行。某个监听器抛出 `Exception` 时记录事件、ID 和异常，继续通知其余监听器；完成通知只发一次。组动画完成和退场通知也会隔离回调异常。不要依赖抛异常取消播放或阻止回收。

服务端按文件名取得已签名的字节，注册到特效 key 后可在指定锚点播放。以下用 26.x 的
`Identifier`。在 1.21.1 将导入和类型名改为 `net.minecraft.resources.ResourceLocation`。

```kotlin
import net.minecraft.resources.Identifier
import net.minecraft.server.level.ServerLevel
import net.minecraft.world.phys.Vec3
import work.nekow.particledrawing.animation.AnimationLoader
import work.nekow.particledrawing.api.Anchor
import work.nekow.particledrawing.api.Authority
import work.nekow.particledrawing.api.EffectHandle
import work.nekow.particledrawing.api.EffectOptions
import work.nekow.particledrawing.api.Effects

fun playCircle(level: ServerLevel, origin: Vec3): EffectHandle? {
    val bytes = AnimationLoader.load("magic_circle") ?: return null
    val key = Identifier.fromNamespaceAndPath("my_mod", "magic_circle")
    if (!Effects.register(key, bytes)) return null
    return Effects.play(key, level, Anchor.Fixed(origin), EffectOptions().authority(Authority.SERVER))
}
```

| 操作 | 用法 |
| --- | --- |
| 同步播放控制 | `seek(ms)`、`pause()`、`resume()`、`setSpeed(multiplier)`。服务端句柄须在创建时设置 `Authority.SERVER`。两种句柄的 `setSpeed(2.0)` 都与 `EffectOptions().speed(2.0)` 一样，每刻推进 100 毫秒 |
| 变更参数 | `setParam(name, value: Double)` 或 `setVariable(name, value: String)`，使用动画内已声明的变量名 |
| 停止与回调 | `stop()` 主动停止。用 `onFinished { id -> … }` 监听结束，或用 `isActive()` 检查状态 |
| 移动锚点 | 创建时可选 `Anchor.Entity(entityId, offset)` 或 `Anchor.Movable(pos, velocity, orient)`，后者用 `updateAnchor(pos, velocity)` 更新 |
| 客户端本地播放 | 在客户端关卡调用 `ClientEffects.play(animation, anchor, EffectOptions())`，可直接播放 `Animation.create` 或 `Animation.loadFile` 的结果。也可先用 `ClientEffects.register(key, bytes)` 登记签名资源，再用 `ClientEffects.play(key, anchor, EffectOptions())` 播放。缺少资产或解析失败时返回空值 |

每次本地播放都返回独立的 `ClientEffectHandle`，时钟只在本机推进。用这个句柄停止或修改该次播放。远端的停止全部动画操作不会停止本地播放。`ClientEffects.unregister(key)` 释放本地登记的数据，已播放的实例继续运行。按名称查找时本地登记优先，同时兼容已有的 `Effects.register` 公共资源。

服务端特效自然结束或主动停止时，可以在 `onFinished` 中续播。关卡卸载也会触发此回调，此时在该关卡调用 `Animation.play` 或 `Effects.play` 会抛出 `IllegalStateException`。可在其他仍加载的关卡播放，或等原关卡重新加载。

每次播放都会保存一份选项。重用并修改同一个 `EffectOptions` 不会影响之前的播放。
重连或返回原维度后，仍在播放的服务端权威特效会恢复当前位置、暂停状态和倍速。
动画和特效会分别恢复该玩家收到过的有效变量值。等待资源期间调用 `stop()` 可取消该次播放。

有固定时长的循环特效按累计播放时刻计算圈数和圈内位置，连续播放超过 24 小时仍会推进。
无固定时长的动画使用长整型毫秒推进，运行超过约 24.86 天后，脚本时间、位置和逐帧插值仍会更新。
为兼容原有调用，播放器的 `currentMsValue` 查询值最多为 `Int.MAX_VALUE`。
错峰开始的函数对象在新一圈到达各自起点时才恢复首个 tick 的粒子，避免提前占用其他对象的发射额度。

Java 可直接调用 `AnimationLoader.load`、`Effects.register` 与 `Effects.play`。固定锚点用
`new Anchor.Fixed(origin)`，播放选项用 `new EffectOptions().authority(Authority.SERVER)`。
使用环境和参数签名见 [API 参考](api-reference.md)。

### 客户端预烘焙关键帧

已有 PDG1 二进制资产时，将 `example/glyph.pdg.gz` 放入每个客户端资源包的
`assets/my_mod/particle_keyframes/example/glyph.pdg.gz`。服务器用当前命令源的位置和偏航播放。

```mcfunction
pdraw animation keyframes play my_mod:example/glyph
pdraw animation keyframes stop
```

播放 ID 省略目录前缀与文件扩展名。命令将同一个资源 ID 发给当前维度的玩家，文件从各客户端的资源包读取，
缺失时查看客户端日志。

模组可调用 `ParticleKeyframes.play(level.players(), "my_mod:example/glyph", origin, yaw)` 和 `ParticleKeyframes.stop(level.players())`。自由镜头使用 `ParticleCameras.set` 或 `lookAt`，两者默认视野角为 70 度、平滑系数为 12。客户端代码可用 `ClientAnimations.previewCamera(name)` 预览当前动画的摄像机。

### 入场编排

`.pdrawc` 时间轴使用毫秒。粒子组的 `delay`、`stagger`、`lifetime` 和 `destroyAfter` 使用 game tick。

粒子和函数对象在 `st` 指定的时刻生成，循环时按各自起点重新入场。静态粒子的 `life` 缺省为 -1，表示
无限寿命；有限寿命在 `st + life` 到期，`timelineLength()` 会计入入场和有限寿命。

函数对象可以在 `process` 中给派生粒子设置 `p.life`（毫秒）。可见期同时受对象的 `st`、`duration`
和粒子寿命约束。`duration ≤ 0` 表示对象无时间上限。

客户端在游戏刻求值，渲染帧更新插值与脚本 `process`。函数对象派生粒子在出生帧继承 UV，
UV 公式随播放时钟更新。

### 音频

播放端使用 WAV 或 OGG 文件自身的采样率，由 OpenAL 适配输出设备。设备率不同且支持带限 sinc
重采样时，会为音频源选择该算法。[立体声声像差异](known-issues.md#音频声像)

## 代码构建动画

除了用 `Draw` 实时画形状或播放编辑器导出的文件，还可以用代码直接构建一个动画再下发播放。动画模型与
`.pdrawc` 播放同构：粒子、轨道、组、函数对象、摄像机、贴图都可声明，播放走同一套服务端权威进度与客户端
渲染链路。

### Kotlin DSL

```kotlin
import work.nekow.particledrawing.api.*
import work.nekow.particledrawing.animation.TrackPr
import work.nekow.particledrawing.core.easing.EasingType
import net.minecraft.world.phys.Vec3

val anim = Animation.create {
    loop = true

    particle {
        id = "p0"
        pos = Vec3(0.0, 10.0, 0.0)
        color = Color.CYAN
        scale = 1f
        life = -1
    }

    track {
        pr = TrackPr.POS_X
        ids = listOf("p0")
        keyframe(0, 0.0, EasingType.LINEAR)
        keyframe(1000, 5.0, EasingType.EASE_OUT)   // 关键帧时刻为毫秒
    }

    function {
        id = "fx0"
        center = Vec3(0.0, 10.0, 0.0)
        duration = 10000                           // 时长毫秒，0 表示无上限
        seed = 1
        variable("rad", 3.0)
        source = """
            func setup() {
              repeat(100) { this.spawn() }
            }
            func process() {
              for (const p of this.particles) {
                let th = p.index / this.particles.size() * 2 * PI
                p.pos = vec(cos(th) * rad, 0, sin(th) * rad)
              }
            }
        """.trimIndent()
    }
}

anim.play(level.players(), origin)
    .updateVariable("rad", "4")
    .isActive()
```

### Java Builder

```java
Animation anim = Animation.builder()
    .loop(true)
    .particle(p -> p.id("p0").pos(0, 10, 0).color(Color.CYAN).scale(1f).life(-1))
    .track(t -> t.pr(TrackPr.POS_X).ids("p0")
        .keyframe(0, 0.0, EasingType.LINEAR)
        .keyframe(1000, 5.0, EasingType.EASE_OUT))
    .function(f -> f.id("fx0").center(0, 10, 0).duration(10000).seed(1)
        .variable("rad", 3.0)
        .source("""
            func setup() {
              repeat(100) { this.spawn() }
            }
            func process() {
              for (const p of this.particles) {
                let th = p.index / this.particles.size() * 2 * PI;
                p.pos = vec(cos(th) * rad, 0, sin(th) * rad);
              }
            }
            """))
    .build();

anim.play(level.players(), origin).updateVariable("rad", "4");
```

### TrackPr

轨道的 `pr` 是类型安全的 `TrackPr` 枚举，与 `.pdrawc` 二进制里的分量序号一一对应。

| 属性 | 枚举常量 |
| --- | --- |
| 位置 | `POS_X` `POS_Y` `POS_Z` |
| 速度 | `VEL_X` `VEL_Y` `VEL_Z` |
| 颜色 | `COL_R` `COL_G` `COL_B` `COL_A` |
| 缩放 | `SCL_X` `SCL_Y` `SCL_Z` |
| 公转 | `ROT_X` `ROT_Y` `ROT_Z` |
| 自转 | `SPIN_X` `SPIN_Y` `SPIN_Z` |
| 公转中心 | `CENTER_X` `CENTER_Y` `CENTER_Z` |
| 摄像机 | `FOV` `TARGET_X` `TARGET_Y` `TARGET_Z` |
| 音频（属主 `a:<资产id>`） | `VOL` `SPEED` `PAN` `FADE_IN` `FADE_OUT` |

`TrackPr.FOV` 是标量分量，没有 `.x` / `.y` / `.z`。

独立粒子的 `vel` 和 `VEL_X/Y/Z` 以格/毫秒计，从动画时间 0 开始累计世界坐标位移。例如 X 速度 0.003 会在 1 秒内向 X 正方向移动 3 格。速度关键帧之间按直线积分，首帧前、末帧后保持端点速度；延迟出生只控制显示时刻。每轴优先取粒子自身的 SET，其次取所属组的 SET，再取基础速度，并叠加命中的 OP 轨。

### 链式操作

| 方法 | 说明 |
| --- | --- |
| `play(level, players, origin)` | 向指定玩家下发并开始播放，返回自身 |
| `play(players, origin)` | 从首个玩家推导 `ServerLevel` 的便捷重载 |
| `stop()` | 停止本次播放 |
| `updateVariable(name, value)` | 运行期更新函数对象变量，下一 tick 生效 |
| `isActive()` | 本次播放是否仍在进行 |

代码生成的动画走独立的结构化网络载荷，不验签、不生成文件。播放记录同样支持维度切换、重生与重连后的
自动重发，与其他玩家帧号保持一致。
