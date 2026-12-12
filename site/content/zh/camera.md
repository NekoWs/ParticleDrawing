# 取景与录制

用自由镜头固定机位、对准效果，再重播同一条命令或函数录制。

## 对准效果

在开阔处用 F3 查看坐标，选择上下都留有空间的效果中心。下面的示例以 `0.0 72 0.0` 为中心，镜头在南侧 10 格。将两条命令的坐标改到你的场地，留在近处让相关区块保持加载。

```pdraw
/pdraw particle draw circle as camera_demo at 0.0 72 0.0 radius 2 count 64 axis xy look color aqua style soft_dot size 0.14 glow normal life 200
```

```chat
/pdraw camera look 0.0 72 10.0 0.0 72 0.0 55 0
```

## 改机位、朝向和景别

`camera look` 依次填写机位和注视点。已知偏航与俯仰时用 `camera pos`。偏航 `0` 朝 +Z，`90` 朝 −X，正俯仰向下。FOV 取 `1..179`，默认 `70`，数值越小画面越窄。平滑速率取 `0..60`，默认 `12`，设 `0` 立即切镜，用正数平滑过渡。

```text
/pdraw camera look <x y z> <target_x target_y target_z> [FOV] [smoothing]
/pdraw camera pos <x y z> <yaw> <pitch> [FOV] [smoothing]
```

## 保持构图并录制

先检查效果最大时也能放进画面，再按 F1 隐藏界面。用系统或常用录屏工具开始录制，重跑绘制命令即可重播。录制多人场景时，可让另一位玩家触发效果，摄像玩家保持取景。需要定点重播时，把效果写成[数据包函数](datapacks.md)，让触发者在固定位置执行。函数里给摄像玩家设置镜头可用 `execute as @p run pdraw camera …`，绝对坐标便于重复使用。

## 恢复玩家视角

拍完后恢复镜头。如果 F1 隐藏了界面，再按一次恢复。用 `/pdraw particle delete group camera_demo` 清理练习组。

```chat
/pdraw camera stop
```
