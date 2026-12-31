# 后台截图与录像

| 想做什么 | 使用入口 |
| --- | --- |
| 录一段数据包效果 | [从仓库录制](#一键录制) · [用现有启动器实例](#用启动器实例录制) |
| 固定机位比较画面 | [单帧截图](#单帧截图) · [胶片条](#胶片条) · [和光影一起验收](#用其他模组和-iris-验收) |
| 自己控制开始和停止 | [连续截帧与录像](#连续截帧与录像) · [正式客户端](#正式客户端后台录制) |
| 查粒子数和耗时 | [计数与计时](#实例计数和分段计时) · [十万实例回归](#十万实例回归) |
| 检查回收和性能变化 | [循环回收与长跑](#循环回收与长跑) · [对比绘制性能](#对比绘制性能) |

可以将已有数据包的启动入口写成单行 `function <命名空间>:<路径>` 作为录制场景。包和依赖的准备方法见[编写数据包](datapacks.md)，取景命令见[自由镜头](particle-commands.md#自由镜头-pdraw-camera)。

## 一键录制

在 Windows 下从仓库根目录运行。需要 Python 3.9 或更新版本、PATH 上的 FFmpeg 和 FFprobe，以及对应目标的 JDK（1.21.1 用 JDK 21，26.x 用 JDK 25）。通过 `git clone` 获取仓库后，如果本地游戏实例已安装支持自动录制的 ParticleDrawing，可以直接[用启动器实例录制](#用启动器实例录制)，无需运行 Gradle 构建。

```powershell
python -B tools/recording/record.py `
  --world 'run/neoforge-26.3/client/saves/PD Command v2 Smoke' `
  --setup path/to/setup.mcfunction `
  --scene path/to/scene.mcfunction --pack-video `
  --output local-examples/recordings/cube-entrance.mp4
```

`--world` 指向任意已保存的单人存档。工具在临时开发配置中打开副本，使用独立的 Windows 桌面，不显示游戏窗口，也不抓取鼠标。录制工具退出或被终止时，Windows 会回收该次录制启动的进程树。`--java-home` 可指定 JDK，依赖已缓存时可加 `--offline`。

`--setup` 可指定拍摄前执行的命令，用于布景和设定视角。`--scene` 可指定预录后执行的命令，用于触发动画。两者都按文件顺序以本地玩家为执行实体，每行一条命令，支持注释。cube 取景脚本适用于空旷测试存档。

默认分辨率为 1280×720，进入场景后等待 3 秒，再预录 0.5 秒并在触发后录 7 秒。`--width`、`--height`、`--warmup`、`--preroll`、`--seconds` 可分别调整。每个渲染帧都会录入，成片以可变帧率保留帧间时间。实际帧率取决于游戏渲染、显卡读回与磁盘吞吐，工具结束后会打印实测帧率。MP4 为无声视频，录制期间需要额外磁盘空间存放原始帧。用 `--help` 查看完整参数。

`--pack-video` 录制结束后自动编码 MP4。省略 `--output` 时，在 `local-examples/recordings/` 下生成带时间戳的视频。显式指定 `--output path.mp4` 也使用同一个打包流程。工具校验成片帧数并写入目标位置后，删除原始帧和编码用的临时 PNG。打包失败时会打印原始帧目录，可用 `--pack-video <采集目录>` 重试。

## 用启动器实例录制

先通过启动器运行一次 NeoForge 实例，让启动器准备好游戏库和资源。录制时用 `--instance` 指定实例目录，再指定场景脚本和 MP4 输出路径。

```powershell
python -B tools/recording/record.py --instance 'D:/Minecraft/instances/测试实例' `
  --scene path/to/scene.mcfunction `
  --output local-examples/recordings/effect.mp4
```

工具默认选用 `saves/` 下最近写入的存档。找不到包含 `level.dat` 的存档时立即报错。可以用 `--world` 指定已有存档，或加上 `--create-world` 显式创建临时平坦世界。两者互斥。`--create-world` 依赖启动器的版本元数据，使用 `--launch-args` 时请提供已有存档。

省略 `--output` 时，工具在仓库的 `local-examples/recordings/` 输出带时间戳的 PNG，使用 `--pack-video` 时则输出 MP4。每次运行都在隐藏桌面启动临时单人实例。游戏选项、模组、配置、资源包和光影包从原实例复制，游戏库和资源从启动器缓存读取。

- 支持 Prism/MultiMC 的组件布局、PCL/HMCL 的版本目录、官方启动器的配置档案、CurseForge 的共享 `Install` 目录，以及 Modrinth 的 `profiles` 与 `meta` 缓存。工具从已安装的版本或组件元数据组装 JVM、类路径与游戏参数，并查找对应版本的 Java。
- 分开存放的缓存可用 `--minecraft-root` 指定。版本无法唯一确定时，用 `--version-json` 指向已安装的版本 JSON。也可分别用 `--world`、`--java-home` 或 `--output` 覆盖默认选择。
- 实例内的 ParticleDrawing 若支持自动录制，工具直接使用它。需要补装时，工具查找同一 Minecraft 版本的本地构建，找不到就运行该目标的 Gradle `jar`。用 `--mod-jar` 可显式指定副本使用的 JAR。
- 指定 `--output path.mp4` 可录制视频。普通 PNG 在执行场景命令后等待 `--warmup` 再截图。默认沿用实例光影配置，也可用 `--shader-pack '包名.zip'` 选择光影包并等待 Iris 确认生效。

## 用其他模组和 Iris 验收

开发客户端可以直接指定依赖模组和光影 ZIP。每个额外的 JAR 使用一个 `--extra-mod`。例如在 26.3 下验收一个调用 PD 的模组时，可以运行下面的命令。

```powershell
python -B tools/recording/record.py --platform 26.3 `
  --world 'D:/Minecraft/saves/test' --setup path/to/rain.mcfunction `
  --extra-mod path/to/consumer.jar --extra-mod path/to/iris.jar --extra-mod path/to/sodium.jar `
  --shader-pack 'D:/Minecraft/shaderpacks/ComplementaryReimagined_r5.7.1.zip' `
  --diagnostics --output local-examples/recordings/rain-iris.png
```

使用 `--instance` 时填实例已有的光影包名，例如 `--shader-pack 'ComplementaryReimagined_r5.7.1.zip'`。已安装在实例中的模组无需重复传入。工具只从 `[[mods]]` 判断哪个 JAR 提供 PD，依赖表中声明 PD 的模组会保留。额外模组不能与副本中的文件同名，也不能另带一份 PD。

指定光影包时，录制端会等待 Iris 报告光影已启用，并在采集期间检查状态。能够读取实际包名时，名字不匹配会中止录制。旧版录制端或 Iris 无法提供包名时，日志会明确说明只确认了光影开关。26.3 的光影开发录制额外启用 `-PpdIrisCapture`，处理 Iris 的合成管线占位采样器、深度附件和未使用的顶点槽。常规构建不包含这段代码。

录制工具只在临时副本中关闭 NeoForge 的加载警告弹窗，日志仍记录警告，加载错误仍会中止。开启自动录制时，PD 等待玩家进入世界并收到周围区块后再运行布景命令。26.3 录制进程默认设置 `-Dmax.bg.threads=3`。通过 `--instance` 启动 26.3 时，工具还为游戏 JVM 设置 `-XX:ActiveProcessorCount=4`，降低 Windows 客户端启动时发生原生崩溃的概率。这会影响并行度，做性能对比时请保持参数一致。可用 `JAVA_TOOL_OPTIONS` 显式指定其他值。原实例、源存档和系统设置不变。

## 胶片条

```powershell
python -B tools/recording/record.py --instance 'D:/Minecraft/instances/测试实例' `
  --scene path/to/scene.mcfunction --seconds 3 --filmstrip 6 `
  --width 320 --height 180 --output local-examples/recordings/scene-strip.png
```

`--filmstrip` 沿用录像的预录和场景触发时序，默认取 6 帧，支持 2 到 64 帧。工具按实际帧时间均匀取样，保留首尾帧，再由 FFmpeg 拼成横向 PNG。`--width` 和 `--height` 控制每格的尺寸，省略 `--output` 时输出到 `local-examples/recordings/`。

## 单帧截图

`-PpdCaptureDir` 启用开发客户端的截图通道，同时关闭鼠标抓取。26.3 和 26.4 启动时也关闭 SDL 的窗口自动激活。
需要空闲时继续推进场景的验收存档，在开发客户端的 `options.txt` 中保留 `pauseOnLostFocus:false`。
常规构建不编译截图工具。

在仓库目录启动测试存档。

```powershell
$captureDir = (New-Item -ItemType Directory -Path 'local-examples/recordings/frames' -Force).FullName
.\gradlew.bat -p platforms/neoforge-26.3 jar runClient -PpdQuickPlay=pdspotlight "-PpdCaptureDir=$captureDir"
```

在第二个终端用临时文件提交截图请求。文件内容使用字母、数字、连字符或下划线，不能与已有截图同名。
客户端在下一帧完成后把 PNG 写入同一目录。

```powershell
$captureDir = (Resolve-Path -LiteralPath 'local-examples/recordings/frames').Path
$pending = Join-Path $captureDir 'capture.next'
[IO.File]::WriteAllText($pending, 'particle-demo')
Move-Item -LiteralPath $pending -Destination (Join-Path $captureDir 'capture.request')
```

只需保留自由鼠标时，可单独用 `-PpdBackgroundCapture` 启动开发客户端。

在 Windows 上，独立桌面仍与当前桌面共用鼠标限制区域。仓库的隐藏启动器只给子进程树设置 `PD_HIDDEN_DESKTOP=1`。安装本版本的 Forge、NeoForge 和 Fabric 客户端检测到该标记时都会阻止游戏抓取鼠标，包括作为内嵌库加载时。正常从游戏启动器进入游戏不设置这个标记。

## 连续截帧与录像

轮询默认每 250ms 一次，适合抽查单帧。要录一段连续动作，用 `-PpdCaptureIntervalMs` 调小轮询间隔，
再按顺序快速提交请求；客户端每帧最多处理一张，实际帧率受 PNG 编码和磁盘写入限制。

```powershell
$captureDir = (Resolve-Path -LiteralPath 'local-examples/recordings/frames').Path
.\gradlew.bat -p platforms/neoforge-26.3 runClient -PpdQuickPlay=pdlights "-PpdCaptureDir=$captureDir" -PpdCaptureIntervalMs=20
```

下面的循环在请求被取走时立刻提交下一张，文件按序号命名，方便之后用 ffmpeg 按日志时间戳合成视频。

```powershell
$captureDir = (Resolve-Path -LiteralPath 'local-examples/recordings/frames').Path
for ($i = 0; $i -lt 500; $i++) {
    $request = Join-Path $captureDir 'capture.request'
    if (-not (Test-Path $request)) {
        $next = Join-Path $captureDir 'capture.next'
        [IO.File]::WriteAllText($next, ('take{0:d4}' -f $i))
        Move-Item -LiteralPath $next -Destination $request
    }
    Start-Sleep -Milliseconds 10
}
```

`latest.log` 里每个 `PD framebuffer capture saved to ...` 带毫秒时间戳，可以据此生成每帧的显示时长，
用 ffmpeg 的 concat 分隔符按真实节奏回放，不会因为截帧抖动而变慢或变快。

## 实例计数和分段计时

在开发客户端设置 `PD_CAPTURE_DIR` 为新的空目录，启动前同时设置 `PD_CAPTURE_TIMING=1`、`PD_CAPTURE_STAGES=1`。在该目录创建 `capture.start` 开始采样，创建 `capture.stop` 结束。等 `frames.meta` 写完，确认 `format=timing`，再读取 `stages.names` 和 `stages.bin`。每帧按字段名顺序存放大端 64 位整数。计时字段的单位是纳秒，`allocated` 记录渲染线程的分配字节数。

- `instance_draws` 统计实际发出的实例绘制调用，`instance_texel_draws` 是其中使用纹理缓冲区的调用次数。`instance_count` 累加这些调用提交的实例数。多次绘制同一实例会重复计数，裁剪、容量限制和延迟入场都会影响它与存活数的对应关系。
- `instance_texel_bytes` 统计该帧新建或更新实例纹素缓冲时提交的输入字节数。复用已上传的页不重复计数。该值不含 UBO、帧参数和驱动内部传输。
- 在 1.20.x、1.21.x 和 26.2 上，查看客户端日志里的 `[PD-UBO]`。其中 `limit` 是单个统一缓冲块的字节上限，`capacity` 是当前程序选定的每批最大颗数。26.2 还会记录图形后端 `backend`，各管线可以独立降档。仅有小批次时可能没有选择大批次的记录。十万颗同材质、连续且全可见的实例，在 128、512、8192 三档分别需要 782、196、13 次提交。
- 在 26.x 上，先在启动日志里确认 `Using graphics backend` 的实际取值。26.3 和 26.4 的不透明四边形使用纹素缓冲，可对照 `instance_texel_draws`。若 NeoForge 26.2 在进入世界前报窗口冲突，见[启动窗口排查](known-issues.md#262-的-vulkan-启动窗口)。
- `core_tick`、`bridge_sync` 分别记录配方模拟和客户端表现同步的 CPU 侧耗时。一帧可能推进多个游戏刻，按相邻行的 `game_tick` 差值判断是否发生追赶。
- `instance_pack`、`staging_copy`、`buffer_upload`、`draw_submit` 分别计装页、临时复制、上传和提交的 CPU 侧耗时。后端没有相应阶段或复用缓存时可为零。GPU 执行时间需另测。

### 循环回收与长跑

以下自检只用于开发客户端，打包时移除 `-PpdClientSelfTest`。在独立测试目录准备同版本的 `saves/PDTest`，选空旷、无人推挤的位置，关闭失焦暂停和距离 LOD。自检会转动视角，重置原版粒子队列，结束时保存世界。请用存档副本，不要同时运行其他效果。

```powershell
$profileDir = (Resolve-Path 'run/neoforge-26.3/instance-test').Path
python -B tools/recording/gradle_job.py -- -p platforms/neoforge-26.3 runClient `
  -PpdClientSelfTest=soak "-PpdRecordProfile=$profileDir" -PpdQuickPlay=PDTest `
  -PpdClientSelfTestTimeoutSeconds=360
```

`soak` 在同一世界跑 10 轮，每轮 40 个引擎刻。先创建 20,003 颗实例，检查单颗移交、队列恢复和整批移除；再删除旋转组，等 GPU 粒子自然到期。每轮检查实例表、存活数、可用容量、组和待办任务。看 `[PD-SOAK]` 的轮次和空位，最后应有 `[PD-CLIENT-SELFTEST] PASS (soak)`。`heapUsedBytes` 是当时的 JVM 堆占用，受垃圾回收影响，不能据此判断显存是否释放。

长跑时先设 `$env:PD_SOAK_CYCLES = '60'`、`$env:PD_SOAK_HOLD_TICKS = '560'`，让每轮多保留实例 560 刻。按每秒 20 刻约半小时。把启动器的 `--` 换成 `--timeout 2700 --`，客户端超时改为 `-PpdClientSelfTestTimeoutSeconds=2400`。

### 对比绘制性能

NeoForge、Forge 和 Fabric 1.20 系列支持 `benchmark`。Fabric 1.21 和 26.x 没有自检帧回调，指定 `benchmark` 会失败。其他[客户端自检](multiversion.md#客户端自检)和 `soak` 不需要该回调。未知模式不会退回 `local`。

在新 PowerShell 会话中用上面的命令，把 `soak` 换成 `benchmark`，不设置 `PD_INSTANCE_BENCHMARK` 和 `PD_REGION_BENCHMARK`。用相同存档、机位、分辨率、限帧、画质、驱动和 JVM 参数各跑一次基准版和待测版，分别保留启动器打印的 `Gradle log`。用各自的游戏日志也可以，每份只保留一次完整运行。

```powershell
python -B tools/recording/drawing_report.py path/to/current.log --baseline path/to/base.log
```

依次测空场、普通 1,024 颗、静态一组、旋转一组和旋转四组，每组 1,024 颗。各预热 150 帧，记录 600 帧。对照日志里的 `center` 和 CSV 的 `p50_ms`、`p95_ms`、`bytes_frame`（渲染线程每帧平均分配字节）。`delta_*_pct` 为相对基准的变化，正数表示增加，基准为零时留空。可加 `--max-regression-pct 10`，任一项增加超过 10% 时打印结果并返回 1。先复测异常项，降低画质或开启 LOD 的数据单列。

要区分短时波动和持续开销，另起会话设 `$env:PD_DRAWING_LONG = '1'`，两版都用同一个测试入口。每场景预热 3,000 帧，记录 12,000 帧。汇总命令加 `--long-run`，不能与默认窗口混用。限帧较低时要延长客户端和启动器超时；单个场景超过粒子寿命（2,400 刻）时计数检查会失败。保留短测结果，交替运行两个版本，分别汇报各项中位数。此选项不能用于实例和区域基准。

### 十万实例回归

使用启用了命令的测试世界，关闭距离 LOD，保留至少十万颗客户端空位。示例以 Windows、NeoForge 26.3 和 JDK 25 为例，`JAVA_HOME` 指向该 JDK。在仓库根目录执行，`$profileDir` 指向专用的开发目录，里面已有 `saves/PDTest`。基准会修改测试角色的朝向，退出时游戏会保存这个世界。使用独立存档副本。

```powershell
$profileDir = (Resolve-Path 'run/neoforge-26.3/instance-test').Path
$env:PD_CAPTURE_DIR = (New-Item -ItemType Directory -Force -Path ("local-examples/recordings/instances-" + [guid]::NewGuid())).FullName
$env:PD_CAPTURE_TIMING = '1'
$env:PD_CAPTURE_STAGES = '1'
$env:PD_INSTANCE_BENCHMARK = '1'
python -B tools/recording/gradle_job.py -- -p platforms/neoforge-26.3 runClient `
  -PpdBackgroundCapture -PpdClientSelfTest=benchmark "-PpdRecordProfile=$profileDir" `
  -PpdQuickPlay=PDTest -PpdClientSelfTestTimeoutSeconds=360 -PpdRecordWidth=1280 -PpdRecordHeight=720
python -B tools/recording/instance_report.py "$env:PD_CAPTURE_DIR" --check
```

请在新的 PowerShell 会话里运行。此用例在游戏内自动控制采集窗口，独立写入 `instances.names` 和 `instances.bin`，不需要截图或 `capture.start`。普通粒子、单组和四组基准使用同一个 Gradle 入口，不设置 `PD_INSTANCE_BENCHMARK` 即可。

- `frame=-1` 是逐刻记录。渲染帧的 `stamp` 为相邻两次渲染的时间差，单位为纳秒。统计每秒客户端游戏刻时去掉阶段首帧。帧间隔包含期间发生的全部游戏刻。
- `parallel_wait` 是主线程自己完成积分后等待其余任务的时间。它已包含在 `core_tick` 中。`worker_time` 是各工作线程的耗时之和，`direct_sync` 是各分段整理端点的累计耗时，两者会与其他计时重叠。

`--check` 核对稳定区间的活跃、批量直写和提交数量。保留同目录的 `instances.version`。启用旧管线或更改预算时，去掉 `--check` 查看实际数量和耗时。

实例与区域报告都支持以下选项：

- `instance_backend` 按实际绘制调用区分 `texel`、`ubo`、`mixed` 和 `none`（无实例提交），不代表 OpenGL 或 Vulkan。`texel_bytes_total`、`texel_bytes_frame`、`texel_bytes_peak` 分别是窗口总量、每帧均值和单帧峰值。`texel_upload_frames` 计有上传的帧，`texel_reuse_frames` 只计有纹素绘制且没有新上传的帧。旧记录缺少对应计数时留空，无法判断的后端标为 `unknown`。
- `--check-uploads` 包含 `--check`，另查上传字节、同刻复用、静止页和运动页。全直绘纹素页更新时每颗 64 字节，复用时为零；通用页按每颗最多 128 字节检查。缺少纹素计数时改用 `--check`。要防止意外回退，用 `--backend texel`（26.3、26.4）或 `--backend ubo`（26.2 等）代替 `--check-uploads`。半透明排序仍可使用 UBO。

| 版本 3 的区间 | 应看到的结果 |
| --- | --- |
| `mixed`，前 100 颗改为半透明 | 直写 99,900 颗，提交 100,000 颗 |
| `rejoined`，恢复不透明 | 全部恢复直写 |
| 从全直写或混合状态各删除 100 颗 | 两个窗口内的在场、直写、提交数均为 99,900 |

测试还涵盖静止、运动、局部冲击、改目标、背对和转回，单颗修改与恢复运动、改色、持续恒等颜色公式、尺寸与 RGB 变化，最后移动整个锚点验证整体移交。版本 2 和缺少版本标记的原始 789 刻数据仍按各自的时序和预期复核。

现场排查可先用 [`/pdperf`](particle-commands.md#查看配方绘制状态)。它保留最近 64 条变化，同一来源同一原因在 20 个客户端刻内合并。日志中搜索 `[PD-routes]` 查看来源 UUID、发生刻、操作、原因、字段、影响数量、直写与桥接数量、模拟路数和可用的实例提交数。日志中的 `-` 表示未采集。正式计时关闭此诊断，保留所需的分阶段计时。

### 区域作用与直绘回归

使用上面的独立世界和环境变量，预留二十万颗空位。启动前再设 `$env:PD_REGION_BENCHMARK = 'matrix'`，将超时改成 `-PpdClientSelfTestTimeoutSeconds=1900`，启动器用 `--timeout 2200 --`。结束时检查日志中的 `[PD-REGION-BENCH] PASS`，用以下命令替换上面的汇总命令。

```powershell
python -B tools/recording/region_report.py "$env:PD_CAPTURE_DIR" --check
python -B tools/recording/region_report.py "$env:PD_CAPTURE_DIR" --check --rounds
```

- `matrix` 比较空场、普通一千颗、单批十万颗和四批各五万颗。静止和动态配方分别测关闭交互、旧冲击、组合冲击、持续加速度、往返硬约束和混合。冲击每 12 刻发一次。只测普通、关闭和旧冲击时用 `controls`。
- 两段预热后正反交替四轮，每段再预热 20 刻、记录 48 刻。用 `PD_REGION_ROUNDS`、`PD_REGION_WARMUP` 和 `PD_REGION_TICKS` 调整。比较时固定驱动、机位、画质、分辨率和工作线程数。在隔离世界里选一处无实体推挤的位置，或提前切到旁观模式。计量时移动或转动视角会中止测试。用日志中的 `center` 比较各轮的起始位置。
- 原始记录为 `regions.names` 和 `regions.bin`。汇总包含帧间隔、模拟、桥接、单次作用耗时的中位数及 P95、P99，单位毫秒。每帧和每刻的主线程分配是两个重叠窗口，不能相加。工作线程单列。混合模式按作用累加命中次数。固定机位下直绘数和实际提交数都应等于目标实例数，普通桥接一千颗不计入实例。

## 正式客户端后台录制

手动控制正式实例的录制时，把 `platforms/<目标>/build/libs/*.jar` 放进实例的
`mods/`，再带上系统属性启动，鼠标抓取会被取消：

```text
-Dpd.backgroundCapture=true
```

需要连续画面时用后台录帧接口：启动时设置环境变量 `PD_CAPTURE_DIR`（可选 `PD_CAPTURE_FPS`，默认 30，填 0 录制每个渲染帧），
游戏会直接读渲染完成的帧缓冲并写原始像素，不依赖窗口是否在前台。在目录里建 `capture.start` 开始录制，
建 `capture.stop` 结束，输出：

| 文件 | 内容 |
| --- | --- |
| `frames.raw` | 逐帧 RGBA 8 位像素，尺寸见 `frames.meta` |
| `frames.index` | 每帧「序号 相对纳秒 宽 高」 |
| `frames.meta` | 宽、高、帧数、首末时间戳与目标帧率 |

等录制结束并写完 `frames.meta` 后，用下面的命令按实际帧时间打包。视频校验并写入目标位置后，工具会删除该目录的 `frames.raw`。

```powershell
python -B tools/recording/record.py --pack-video 'local-examples/recordings/manual-capture' `
  --output local-examples/recordings/manual-capture.mp4
```

窗口不在前台也能渲染，但不要最小化。

自动化视觉测试可用 `tools/recording/hidden_desktop.py` 的 `launch` 在独立的 Windows 桌面上启动客户端。把测试和等待退出放在 `with launch(...)` 内，并为启动和每个测试阶段设置超时。Gradle 命令使用 `runClient --no-daemon`，让客户端留在本次测试的进程树中。离开 `with` 时，Windows 会清理该进程树。
