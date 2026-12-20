# 常见问题

先在开阔地运行一个短命令。它只用内置样式，不依赖贴图、数据包或动画文件。

```pdraw
/pdraw draw sphere at ^ ^1 ^4 radius 0.8 count 64 look color gold life 200
```

## 没有命令，或参数变红

- 仅客户端安装时，未安装 ParticleDrawing 的服务器没有 `/pdraw` 世界命令。此时可以通过自己的模组调用[本地 API](api.md)。
- 若要使用世界命令，确认[双端安装](install.md)、服务端加载了独立模组，而且账号有权限。
- 只有某段变红时，从报错位置往前看一个参数。先检查缺失的数值、重复字段、引号和顺序。用 `/pdraw help cmd draw` 查绘图语法。
- 聊天栏粘贴不完整时，把长命令放到[函数](datapacks.md)里。一行一条，不带开头的 `/`。

## 命令成功却看不见

在平地上平视运行本页的金色球体示例。出现球体后，给原命令显式加 `at ^ ^1 ^4` 和 `life 200`，再逐项恢复原值。省略 `at` 的圆环在脚下，平面图形从侧面看很薄。命令方块要检查执行位置和维度。

只有部分玩家看不到时，检查距离、客户端粒子上限和资源包。光影开启时才消失，见[渲染兼容](performance.md)。粒子很亮但地面没亮，见[照明](lighting.md)。

## 重播叠在一起，或停不下来

用 `/pdraw particle group list` 找到绘图组名。重复绘制时加 `as` 并使用固定名称。发射器的 `stop` 会让已出生粒子继续运动，要立即清理请用 `clear emitter`。删除对象要回到创建它的维度。参见[清理命令](reference.md)。

## 文件加载失败

- 文字缺字时，在服务端安装包含目标字形的字体并重启。图片和模型先核对[命名空间与目录](assets.md)。
- 函数找不到时，检查 `pack.mcmeta`、单数 `function/` 目录和 `/reload` 后的第一条错误。
- [动画文件](animation.md)必须是导出的 `.pdrawc`。`.pdraw` 是编辑工程。

仍有问题时，可在 [GitHub Issues](https://github.com/NekoWs/ParticleDrawing/issues) 提供游戏、加载器和模组版本，附一条能复现的命令、预期效果与日志中相关的几行。
