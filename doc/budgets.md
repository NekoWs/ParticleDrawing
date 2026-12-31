# 命名空间粒子预算

用 `ParticleBudget` 限制自己的模组在一个关卡里同时占用的资源。档位要显式传入，`ParticleManager.of(level)` 和 `ClientParticles.of(level)` 仍沿用原有全局规则。选择档位不会预留容量，也不会修改全局配置。

## 选档位

| `ParticleBudget` 静态工厂 | 常规粒子含预订 `maxParticles` | 发射器 `maxEmitters` | 每客户端发射存量 `maxEmitterParticles` |
| --- | ---: | ---: | ---: |
| `conservative()` | 1024 | 4 | 1024 |
| `balanced()` | 4096 | 16 | 4096 |
| `high()` | 8192 | 32 | 8192 |
| `unlimited()` | 2147483647 | 2147483647 | 2147483647 |

常规粒子按[绘制对比场景](background-capture.md)每组 1024 颗估算：单组用 `conservative()`，四组并行用 `balanced()`，两批四组在退场时重叠可用 `high()`。发射器另按每组 4 台、每台平均 256 颗存活粒子估算。这是命名空间合计的上限，不按组分配，也不会给单台自动设置 `maxAlive`。

这些数字不是硬件跑分或帧率承诺。普通粒子和发射粒子分开计数，两者都可能占用客户端渲染容量。即使选 `unlimited()`，维度、每玩家、客户端渲染和单台发射器的限制仍然生效。可直接用 `ParticleBudget(1200, 8, 400)` 自定三项上限，每项均可为零。

## 在所属主线程获取管理器

以下类型都在 `work.nekow.particledrawing.api`。共享效果传服务端关卡，本机效果传当前客户端关卡。

```kotlin
val shared = ParticleManager.of(serverLevel, "examplemod", ParticleBudget.balanced())
val snapshot = checkNotNull(shared.budgetSnapshot())
println("常规占用 ${snapshot.usedParticles}/${snapshot.limits.maxParticles}，其中预订 ${snapshot.reservedParticles}")
```

```java
ParticleManager local = ClientParticles.of(clientLevel, "examplemod", ParticleBudget.conservative());
ParticleBudgetSnapshot snapshot = local.budgetSnapshot();
if (snapshot != null) {
    System.out.println("发射器 " + snapshot.getActiveEmitters() + "/" + snapshot.getLimits().getMaxEmitters());
}
```

同一端、同一关卡、同一命名空间的管理器共享额度。重复获取时三项数值必须相同，否则抛出 `IllegalArgumentException`。关卡卸载后重新获取。客户端本机效果与服务端同名预算相互独立，单人游戏也一样。命名和组归属见[按命名空间限制粒子](guide.md#按命名空间限制粒子)。

## 读取占用

`manager.budgetSnapshot()` 返回调用时的只读快照，后续变化要重新查询。未指定命名空间时返回 `null`，不以全局计数代替。查询时才遍历当前关卡的绘制预订表，只合计本命名空间的预订，不扫描全部粒子。

| 属性 | 含义 |
| --- | --- |
| `namespace`、`limits` | 当前命名空间及登记的三项上限 |
| `activeParticles` | 已出生且尚未回收的常规粒子，包括仍在退场的成员 |
| `reservedParticles` | `Draw.place` 已预订但尚未领取的位置。普通 `create().delay(...)` 到点才检查容量，不计入预订 |
| `usedParticles` | `activeParticles + reservedParticles`，与 `limits.maxParticles` 比较 |
| `activeEmitters` | 已登记、尚未停止的发射器声明数，不代表客户端可见或正在发射的数量 |

例如已有 2 颗，`Draw.place` 再预订 1 颗延迟出生，读数为 2 + 1。成功出生后变为 3 + 0；若先移除预订所在的空组，读数回到 2 + 0。要预查包含全局限制的绘制余量，用 `Draw.availableCapacity(manager)`，查询本身不会锁定名额。

停止发射器立即归还声明名额，已经发出的粒子要等各客户端实际回收才释放存量。独立服务端只下发声明和上限，不知道各客户端实际存量。两端的快照都不提供这个读数，不能从 `activeEmitters` 或 `limits.maxEmitterParticles` 推算。

这些计数只涵盖[管理器](api-reference.md#本地绘制与共享绘制)创建的常规粒子、绘制预订和运行时发射器。配方、动画、程序化场景和原子运行时另行管理。
