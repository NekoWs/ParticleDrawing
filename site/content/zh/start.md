# 画出第一个圆环

不用安装模组就能试画。用 ParticleViewer 调好圆环，再把命令复制进 Minecraft。

## 调整半径和粒子数

```ring
/pdraw draw circle radius 1.5 count 48 look color aqua size 0.1
```

拖动画面可以换个角度，也可以直接修改下面的命令。试着把半径从 1.5 拉到 3，点之间的空隙也会变大。把粒子数加到 96，就能恢复原来的疏密。

## 在游戏里看效果

1. [安装 ParticleDrawing](install.md)，进入允许使用命令的单人世界或已安装 ParticleDrawing 的服务器。仅客户端安装时，可从自己的模组调用[本地 API](api.md)。
2. 站在平地上，打开聊天栏，粘贴上面的命令并回车。
3. 低头看脚下。青色圆环会停留 100 刻，正常速度下约 5 秒。走出去看看，圆心还在刚才站的位置。

没看到圆环？输入 `/pdraw` 检查模组是否加载，再看[常见问题](troubleshooting.md)。

## 让圆环转起来

把圆心抬高一格，沿倾斜的轴旋转。`life 160` 把寿命延长到约 8 秒。把最后的 `2` 改成 `-2`，旋转方向就会反过来。

```pdraw
/pdraw draw circle at ~ ~1 ~ radius 1.5 count 48 look gradient aqua gold life 160 then spin 1 1 0 2
```

## 接下来做什么

- **改一条命令**　学会[定位和命名](commands.md)，再挑一个[形状](geometry.md)。
- **写一段动画**　让粒子[按顺序运动](motion.md)，再[变成文字或新图案](morph.md)。
- **给地图做特效**　把命令收进[数据包](datapacks.md)，用[发射器](emitters.md)持续生成粒子。
- **写自己的模组**　从 [Kotlin 或 Java](api.md) 创建粒子组，或[播放动画文件](animation.md)。
- **查参数**　打开[命令速查](reference.md)，或搜索命令中的关键字。
