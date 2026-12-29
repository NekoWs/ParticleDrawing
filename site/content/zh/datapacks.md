# 创建数据包

把一个圆环做成可重复播放的函数。这个包有两个入口，分别用于播放和清理。

## 创建文件和目录

在世界的 `datapacks/` 新建 `pd_demo/`。单人世界通常在 `saves/<存档名>/`，专用服务器使用 `server.properties` 中 `level-name` 对应的世界目录。用 UTF-8 保存。1.20 系列用复数目录 `functions`，从 1.21 起用下图的单数 `function`。

```text
pd_demo/
├── pack.mcmeta
└── data/
    └── pd_demo/
        └── function/
            └── ring/
                ├── start.mcfunction
                └── stop.mcfunction
```

## 按游戏版本填写 pack.mcmeta

以下是 Minecraft 26.3 的完整文件。1.21.9 及更新版本，把两个数组都替换为表里的目标值。1.20 到 1.21.8 将两个数组字段改成一个整数 `"pack_format"` 字段。

```json
{"pack":{"description":"ParticleDrawing ring","min_format":[121,0],"max_format":[121,0]}}
```

想先体验效果？下载对应版本的 ZIP，直接放进世界的 `datapacks/`，跳到「重载、重播和检查」。压缩包和解压后的目录只放一份，避免重复加载。

{{ring-packs}}

联机时客户端和服务端都需要安装与 Minecraft 版本匹配的 ParticleDrawing。参见[安装指南](install.md)。

## 写播放和清理函数

将第一段保存到 `start.mcfunction`，第二段保存到 `stop.mcfunction`。函数内省略开头的斜杠。1.20 至 1.20.2 删去每行开头的 `return run `，直接从 `pdraw` 开始。1.20.3 起可用 `return run` 将命令结果返回给调用者。

```mcfunction
return run pdraw particle draw circle as pd_demo:ring at ~ ~1 ~ radius 1.5 count 32 look color aqua style soft_dot size 0.12 glow normal life 80
```

```mcfunction
return run pdraw particle delete group pd_demo:ring
```

## 重载、重播和检查

使用有权限的账号运行 `/reload`，再用 `/datapack list enabled` 确认已启用。执行下列播放命令后，脚下上方一格会出现 32 点的圆环，约 4 秒后自然消失。走到另一处重新执行会替换同维度的旧圆环。要提前删除，请在绘制所在维度执行清理命令。

```chat
/function pd_demo:ring/start
```

```chat
/function pd_demo:ring/stop
```

修改函数后再次 `/reload`。如果函数未加载，在 `logs/latest.log` 查函数 ID、行号和解析错误。用 `execute as <玩家> at @s run function pd_demo:ring/start` 可以从指定玩家的位置和维度播放；计划执行的函数可用 `execute in … positioned …` 固定落点。专用服务器若通过加载或计划函数调用 `pdraw particle`，需将 `function-permission-level` 设为至少 `2`。分发 ZIP 时让 `pack.mcmeta` 和 `data/` 直接位于压缩包根目录。
