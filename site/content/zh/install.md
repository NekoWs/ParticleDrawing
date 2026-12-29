# 安装与联机

下载时先选 Minecraft Java 版的游戏版本，再选加载器。两项都要和启动器中的实例一致。

## 选择文件

| Minecraft | Java | 加载器 |
| --- | --- | --- |
| 1.20 | 17 | Forge 或 Fabric |
| 1.20.1 至 1.20.4 | 17 | Forge、NeoForge 或 Fabric |
| 1.20.5 | 21 | NeoForge 或 Fabric |
| 1.20.6 | 21 | Forge、NeoForge 或 Fabric |
| 1.21 至 1.21.11 | 21 | NeoForge 或 Fabric |
| 26.2、26.3、26.4 | 25 | NeoForge 或 Fabric |

从 [Modrinth 版本列表](https://modrinth.com/mod/particledrawing/versions) 按游戏版本和加载器筛选。也可打开 [GitHub Releases](https://github.com/NekoWs/ParticleDrawing/releases) 的附件，选择名称含游戏版本和加载器的主 JAR。跳过以 `-sources.jar` 结尾的源码包。

1.20.1 的 Forge 和 NeoForge 共用文件名含 `-forge-` 的主包。1.20.2 起请按加载器分别选包。

1.20 至 1.20.4 的 Forge、NeoForge 主包自带 Kotlin。如果实例装有 Kotlin for Forge 4，请使用 4.10.0 或更新的 4.x，并用 `-kff.jar` 替换主包。每个实例只保留一个 PD 文件。

## 装入实例

1. 关闭游戏，在启动器里打开这个实例的游戏目录。
2. 把 JAR 放进 `mods/`。升级时移出旧版，避免同时加载两份。如果用 Fabric，还要装同游戏版本的 [Fabric API](https://modrinth.com/mod/fabric-api)。
3. 启动对应实例。测试时选一个允许命令的单人世界，输入下面的命令。看到入门帮助就可以[开始画圆](start.md)了。

```chat
/pdraw
```

## 多人服务器

服主把相同版本的模组放进服务端 `mods/`，按加载器补齐依赖并重启。每位玩家在自己的游戏实例完成同样的安装。切换版本时两边一起换。

服务端负责创建效果，客户端负责显示。只有执行绘图的账号需要相应的命令权限。想让其他玩家触发预设效果，可以由服主提供[数据包函数](datapacks.md)。

## 仅在客户端安装

可以连接未安装 ParticleDrawing 的服务器。客户端模组可通过[本地 API](api.md) 绘制粒子、启动发射器和播放动画，效果只在本机显示。世界命令、数据包函数和动画目录自动同步需要服务端支持。若服务端安装了 ParticleDrawing，客户端仍需安装匹配的构建。

## 检查安装

在单人世界或安装了 ParticleDrawing 的服务器聊天栏输入 `/pdraw ` 后按 Tab。看不到提示时，先查账号权限和服务端 `logs/latest.log`，再确认装的是独立模组。其他模组内嵌的 [API 库](api.md) 可能只提供绘图能力。
