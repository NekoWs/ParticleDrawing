# 后台截图与录像

可以将已有数据包的启动入口写成单行 `function <命名空间>:<路径>` 作为录制场景。包和依赖的准备方法见[编写数据包](datapacks.md)，取景命令见[自由镜头](particle-commands.md#自由镜头-pdraw-camera)。

## 一键录制

在 Windows 下从仓库根目录运行。需要 Python 3.9 或更新版本、PATH 上的 FFmpeg 和 FFprobe，以及对应目标的 JDK（1.21.1 用 JDK 21，26.x 用 JDK 25）。

```powershell
python -B tools/recording/record.py `
  --world 'run/neoforge-26.3/client/saves/PD Command v2 Smoke' `
  --setup path/to/setup.mcfunction `
  --scene path/to/scene.mcfunction `
  --output build/recordings/cube-entrance.mp4
```

`--world` 指向任意已保存的单人存档。工具在临时开发配置中打开副本，使用独立的 Windows 桌面，不显示游戏窗口，也不抓取鼠标。`--java-home` 可指定 JDK，依赖已缓存时可加 `--offline`。

`--setup` 可指定拍摄前执行的命令，用于布景和设定视角。`--scene` 可指定预录后执行的命令，用于触发动画。两者都按文件顺序以本地玩家为执行实体，每行一条命令，支持注释。cube 取景脚本适用于空旷测试存档。

默认分辨率为 1280×720，进入场景后等待 3 秒，再预录 0.5 秒并在触发后录 7 秒。`--width`、`--height`、`--warmup`、`--preroll`、`--seconds` 可分别调整。每个渲染帧都会录入，成片以可变帧率保留帧间时间。实际帧率取决于游戏渲染、显卡读回与磁盘吞吐，工具结束后会打印实测帧率。MP4 为无声视频，录制期间需要额外磁盘空间存放原始帧。用 `--help` 查看完整参数。

## 用启动器实例跑测试

先通过启动器运行一次 NeoForge 实例，下载所需资源。用 `--instance` 指向 Prism 实例目录（含 `mmc-pack.json`），或 PCL、HMCL 等启动器的游戏目录（含 `mods/` 和 `config/`）。工具使用实例现有的 ParticleDrawing，或用 `--mod-jar` 给副本换上同一加载器和 Minecraft 版本的新构建。录制需要含后台录制功能的 ParticleDrawing JAR。

```powershell
$instance = Join-Path $env:APPDATA 'PrismLauncher/instances/26.3'

python -B tools/recording/record.py `
  --instance $instance `
  --world (Join-Path $instance 'minecraft/saves/pdlights') `
  --setup path/to/setup.mcfunction `
  --output build/recordings/lights.png --diagnostics
```

输出扩展名决定截图或录像。PNG 在执行 `--setup` 和 `--scene` 后等待 `--warmup`，再保存一帧。MP4 使用上文的预录和触发时序。工具在隐藏桌面启动临时单人实例，复制存档、已启用的模组、游戏选项、配置、资源包、光影包和动画，直接读取启动器缓存的游戏库与资源。

- 游戏目录内有同名版本 JSON 时直接读取，支持 `inheritsFrom`。共用游戏目录或自定义目录用 `--version-json` 指向安装好的版本 JSON。版本 JSON 在 `versions/` 体系之外时，用 `--minecraft-root` 指定包含 `assets/`、`libraries/` 和 `versions/` 的目录。
- Prism 默认读取缓存的 Minecraft、LWJGL 和 NeoForge 组件，并尝试使用实例配置的 Java。Prism 实例与缓存分开存放时，用 `--minecraft-root` 指向包含 `meta/`、`libraries/` 和 `assets/` 的目录。需要指定 Java 时用 `--java-home`。
- 自定义启动器布局或带自定义组件的实例可用 `--launch-args` 提供启动描述。文件是 JSON 字符串数组，按原顺序写入 JVM 参数、主类和游戏参数，每个参数独立一项。将 `--gameDir` 的值写成 `${game_directory}`，类路径与资源路径使用绝对路径，原生库提取目录可用 `${natives_directory}`。移除已有的分辨率与 Quick Play 参数，让工具按本次测试补上。账户字段可使用 `${auth_player_name}`、`${auth_uuid}` 和 `${auth_access_token}`，测试使用离线身份。
- 默认沿用实例的光影配置。需要指定光影时，加 `--shader-pack '包名.zip'`。Iris 确认光影生效后才开始截图或录制。

## 单帧截图

`-PpdCaptureDir` 启用开发客户端的截图通道，同时关闭鼠标抓取。26.3 启动时也关闭 SDL 的窗口自动激活。
需要空闲时继续推进场景的验收存档，在开发客户端的 `options.txt` 中保留 `pauseOnLostFocus:false`。
常规构建不编译截图工具。

在仓库目录启动测试存档。

```powershell
$captureDir = (New-Item -ItemType Directory -Path 'build/visual-checks/frames' -Force).FullName
.\gradlew.bat -p platforms/neoforge-26.3 jar runClient -PpdQuickPlay=pdspotlight "-PpdCaptureDir=$captureDir"
```

在第二个终端用临时文件提交截图请求。文件内容使用字母、数字、连字符或下划线，不能与已有截图同名。
客户端在下一帧完成后把 PNG 写入同一目录。

```powershell
$captureDir = (Resolve-Path -LiteralPath 'build/visual-checks/frames').Path
$pending = Join-Path $captureDir 'capture.next'
[IO.File]::WriteAllText($pending, 'particle-demo')
Move-Item -LiteralPath $pending -Destination (Join-Path $captureDir 'capture.request')
```

只需保留自由鼠标时，可单独用 `-PpdBackgroundCapture` 启动开发客户端。

## 连续截帧与录像

轮询默认每 250ms 一次，适合抽查单帧。要录一段连续动作，用 `-PpdCaptureIntervalMs` 调小轮询间隔，
再按顺序快速提交请求；客户端每帧最多处理一张，实际帧率受 PNG 编码和磁盘写入限制。

```powershell
$captureDir = (Resolve-Path -LiteralPath 'build/visual-checks/frames').Path
.\gradlew.bat -p platforms/neoforge-26.3 runClient -PpdQuickPlay=pdlights "-PpdCaptureDir=$captureDir" -PpdCaptureIntervalMs=20
```

下面的循环在请求被取走时立刻提交下一张，文件按序号命名，方便之后用 ffmpeg 按日志时间戳合成视频。

```powershell
$captureDir = (Resolve-Path -LiteralPath 'build/visual-checks/frames').Path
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

合成视频时用 `frames.meta` 的帧数除以首末时间差得到实际帧率，再用 ffmpeg 按这个帧率读 `frames.raw`。
窗口不在前台也能渲染，但不要最小化。

为了完全不影响正在用电脑的人，可以把客户端放到一个不可见的 Windows 桌面上启动：
`CreateDesktopW` 建桌面，`CreateProcessW` 的 `STARTUPINFO.lpDesktop` 指向它，窗口从创建起就不在交互桌面，
不抢焦点也不出现在任务栏。录帧走 `PD_CAPTURE_DIR`，录完直接结束进程即可。
