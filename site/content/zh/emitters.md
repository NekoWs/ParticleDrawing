# 发射器

用采样决定从哪里生成，用节奏和寿命决定场上同时有多少粒子。

## 保存配置并启动

把三行依次复制到游戏聊天栏，每行前加斜杠。第一行保存一个向上吐出柔边点的发射器，第二行启动，第三行查看配置。增大 `rate` 会提高每次发射尝试数，增大 `interval` 会拉开发射间隔。`max` 限制同时存活的粒子数，满额后等空位再继续。

```pdraw-function
pdraw particle emitter lift at ~ ~1 ~ sample count 1 move vec3(0,0.04,0) look style soft_dot life 20 rate 1 interval 3 max 12
pdraw particle start lift
pdraw particle emitter inspect lift
```

## 改用一批样本

`sample count` 给出候选数量，`sample range` 给公式提供一串数值，`sample grid` 按格距铺点。用 `sample curve` 从曲线取点，可以指定 `count` 或 `adaptive max_gap`，加 `live` 后会随时间更新。曲线使用自己的 `duration`，按整条曲线播放。也可取文字、图片、模型和命名点集。见[素材](assets.md)。

```pdraw
/pdraw particle emitter seed_ring at ~ ~1 ~ sample count 24 spawn polar(1,math.tau*sample.ordinal/sample.count) look style soft_dot life 40 rate all burst
```

## 限定发射时段

`start` 持续遍历样本，`burst` 遍历一轮，点很多时可分多刻完成。`window 20 for 1` 表示只在第 20 刻发射，结束边界不包含在内。要在这个窗口放完一整批，令 `rate all` 和 `max all` 能容纳整批。粒子出生后的时间由 `life` 另算。

## 换锚点和发射方式

省略 `at` 时用命令位置。`at @s offset 0 1 0 local` 可让单实体绑定按其朝向计算偏移，`follow true` 可让已出生粒子也跟随当前锚点。沿移动路径留尾迹时，用 `spacing 0.2` 按距离发射，已有粒子保持默认的 `follow false`。`at emitter <名字>` 可复用同维度的锚点，删除前先解除外部引用。

## 停止与清理

`/pdraw particle stop lift` 停止出生，已有粒子走完寿命。要立刻清掉实例并保留配置，用 `/pdraw particle clear emitter lift`。要连配置一起移除，用 `/pdraw particle delete emitter lift`。新声明成功覆盖同名配置时会清理旧实例。
