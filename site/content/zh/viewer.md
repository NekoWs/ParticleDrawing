# 在浏览器里试画

[ParticleViewer](https://nekows.github.io/ParticleViewer/) 为本文档提供命令编辑器和实时渲染。点「预览」或直接改动示例就能试画。

## 观察一条螺旋线

```pdraw
/pdraw draw helix at ~ ~1 ~ radius 1 height 3 turns 2 count 80 look gradient aqua gold size 0.12 life 160 then spin 0 1 0 2
```

拖动画面绕螺旋线转一圈。把 `turns 2` 改成 `turns 4`，再把 `count` 加倍，观察点间距。点击「ParticleViewer」把改好的命令带到完整编辑器。用滚轮或双指缩放，点暂停，拖动时间轴，对比第 0 刻和第 40 刻的起点。

## 改好再带回游戏

- 点击颜色调整色相或透明度。点进公式查看曲线。想从现成效果改起，打开编辑器工具栏的星光图标。
- 聊天栏一次粘贴一条带 `/` 的短命令。多条命令可以从 `.mcfunction` 文件拖入预览，保存回[数据包](datapacks.md)时每行一条，去掉开头的 `/`。
- 分享链接会把命令放进网址。要分享画面，可从预览工具栏导出 MP4 或连续帧图片。

## 哪些效果需要进游戏看

浏览器适合核对几何、时序和颜色。真实的实体选择器、方块碰撞、光照和服务端权限要在目标世界确认。文字字形与资源包也可能影响结果。

做带音轨或摄像机的时间轴动画时，用 [ParticleEditor](https://nekows.github.io/ParticleEditor/) 导出 [`.pdrawc`](animation.md)。
