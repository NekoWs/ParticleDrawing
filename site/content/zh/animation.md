# 播放动画文件

安装编辑器导出的 `.pdrawc`，用游戏内命令播放、调整和排查。

## 安装与播放

从 [ParticleEditor](https://nekows.github.io/ParticleEditor/) 导出已签名的 `.pdrawc`，例如 `magic_circle.pdrawc`。放到游戏实例或专服工作目录的 `animations/`，再在有权限的聊天栏中依次检查文件并播放。

```chat
/pdraw animation list
```

```chat
/pdraw animation play magic_circle ~ ~1 ~
```

名称省略扩展名。坐标指定动画原点，此处在执行位置上一格。命令方块要明确给出位置。

## 调整播放

如果动画函数对象声明了数值变量 `radius`，用 `/pdraw animation var radius 4` 更新当前维度正在播放的同名变量。单人世界可用 `/pdraw animation camera <名称>` 预览动画中已有的摄像机，用 `/pdraw animation camera stop` 恢复视角。

```chat
/pdraw animation stop
```

该命令停止当前维度的动画和锚定特效。要精确控制单次播放的暂停、跳转或速度，用[代码特效句柄](effects.md)。

## 联机同步与音频

要在联机世界通过命令或自动同步播放动画，服务器和客户端需要安装匹配的构建。仅客户端安装时，自己的模组也可以通过[本地 API](effects.md) 播放动画。普通动画在服务端发起并同步给玩家，玩家重连或换回维度时可收到仍在播放的动画及其进度。预烘焙的 `.pdg.gz` 关键帧采用资源包，所有接收端都要安装对应资源。

动画音轨的 WAV 或 OGG 由客户端 OpenAL 播放。立体声声像依赖 `AL_SOFT_source_panning`，缺少扩展时可能听不出左右平衡变化。若只听不到声音，先核对设备和游戏音量，再看客户端日志。

## 查找失败原因

若列表里没有文件，先确认放在正在运行的实例或专服目录。能列出但无法播放时，从编辑器重新导出，检查目标版本支持 v18–v23，函数对象和 UV 公式要求 v22 起。文件签名检查数据完整性，公钥随文件携带。

```chat
/pdraw animation debug
```

在单人世界用此命令查看播放状态与最近的脚本、UV 或音频诊断。专服联机时查看客户端日志。循环动画至少设为 100 毫秒，否则可能持续停在首帧。更多时间轴限制见[仓库动画文档（中文）](https://github.com/NekoWs/ParticleDrawing/blob/master/doc/animation.md)。
