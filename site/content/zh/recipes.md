# 配方

用区块分开出生、逐刻状态和逐帧外观，用模板复用平铺发射配置。

## 先做一个区块发射器

这段在每颗粒子出生时记录 `start`，每刻累加 `height`，并在渲染时算出旋转位置与透明度。把命令放进 [数据包](datapacks.md) 函数运行。可以先在末尾加 `dryrun` 检查。

```pdraw-function
pdraw particle emitter recipe_orbit at ~ ~1 ~ { emit burst count 48; life 60 ticks; init { let start = math.tau*sample.u; }; state { height = 0; }; tick { height = height + 0.015; }; frame { pos = polar(1,start+time.s,height); color.a = 1-particle.progress; }; look { style soft_dot; size 0.15; }; }
```

把 `emit burst count 48` 改为 `emit stream rate 4 max 80` 可持续生成。结束时执行 `/pdraw particle delete emitter recipe_orbit`。

## 决定状态放在哪里

区块的 `init` 只求值一次，后续区块可读在其中声明的 `let`。`state` 保存可跨刻变化的粒子数值，`tick` 的写入都读取更新前的状态并一并提交。`frame` 读取最近一次模拟结果，在客户端逐帧覆盖位置、颜色或缩放。要按全局时钟旋转用 `time.s`，要每颗粒子独立淡出用 `particle.progress`。带逐帧公式的区块用客户端求值。

## 给平铺配方做模板

下面定义一个默认高度为 1 的模板，播放时把高度改为 2。模板里的相对坐标在 `use` 时解析。`arg` 展开参数，`without` 清除继承字段，然后才应用命令中的覆盖项。修改模板会影响此后新建的配置。

```pdraw-function
pdraw particle template recipe_dot param height 1 sample count 1 spawn vec3(0,{height},0) look color aqua life 40
pdraw particle use recipe_dot as recipe_high arg height 2 look color gold burst
```

## 修改运行中的配置

用 `emitter inspect` 查当前值。`emitter edit` 可热改支持的字段，保留现有粒子、进度和状态。要换采样布局或状态字段，可清理后重建。要改现存粒子的属性，用 `with change` 保存改动再执行 `emitter apply`，可传 `where` 只选择部分粒子。`emitter remove_selected` 用同样的筛选方式移除粒子。

```mcfunction
pdraw particle emitter edit recipe_high with change color.a 0.4
pdraw particle emitter apply recipe_high where "particle.ageTicks < 30"
pdraw particle delete emitter recipe_high
pdraw particle delete template recipe_dot
```

见[区块发射器（中文）](https://github.com/NekoWs/ParticleDrawing/blob/master/doc/emitter-block.md)和[发射器配置](emitters.md)。
