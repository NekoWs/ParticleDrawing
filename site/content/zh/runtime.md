# 原子运行时

为方块或实体创建可查询、可清理的实例。

## 保存定义并生成成员

站在完整方块上，从 [数据包函数](datapacks.md) 执行下面的命令。实例为脚下的方块建立成员，并在碰撞面上铺点。调小 `footprint` 可加密采样。

```mcfunction
pdraw particle emitter runtime_surface sample count 1 look style soft_dot size 0.08 life 20 rate 4
pdraw runtime definition save pd_demo:runtime_surface from emitter runtime_surface
pdraw runtime instantiate pd_demo:runtime_surface as runtime_demo at ~ ~-1 ~ from block ~ ~-1 ~ bind per_member sample surface footprint 0.35
pdraw runtime instance inspect runtime_demo
```

定义随存档保存。`from emitter` 在实例化时读取当前维度的发射配置。若要在重启后自动重建配置，另存一条带 `command <创建命令>` 的定义，再用 `depends` 声明加载顺序。成员也可来自区域、点集或附近实体。`bind per_member` 给成员独立来源，`bind merged` 合并点或表面样本，成员变化时重建来源。

## 用守卫关联方块寿命

下面每刻检查方块。挖成空气后，成员退休。区块未加载或查询预算用尽时会保留成员。用周期守卫可以读到破坏后的方块状态。

```chat
/pdraw runtime guard add runtime_demo member "*" retire when "member.present == 0" cadence 1
```

## 限制投递和开销

用 `runtime visibility runtime_demo range 24` 限制同维度投递距离。用 `runtime lod runtime_demo full 16 reduced 24 frozen 32` 随距离降低开销。冻结后恢复会重新绑定，粒子可能重新出生。用 `runtime metrics instance runtime_demo` 查看开销，再针对实例设置 `queries_per_tick` 或 `births_per_tick` 预算。后者按绑定来源的样本数扣减。

## 停止与删除

`runtime instance stop runtime_demo` 停发并等待粒子到期。下面立即移除实例和成员，再删除定义和发射配置。有依赖者时，先移除引用该定义的定义。

```mcfunction
pdraw runtime instance remove runtime_demo
pdraw runtime definition delete pd_demo:runtime_surface
pdraw particle delete emitter runtime_surface
```

见[完整运行时参考（中文）](https://github.com/NekoWs/ParticleDrawing/blob/master/doc/atomic-runtime.md)。
