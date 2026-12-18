package work.nekow.particledrawing.runtime

import work.nekow.particledrawing.math.ResourceId
import work.nekow.particledrawing.math.Vec3
import java.util.UUID
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** CP-06/07/08/11/12/13/14/15/16/19 的纯逻辑回归。 */
class RuntimeServicesTest {
    private val overworld = ResourceId.parse("minecraft:overworld")
    private val nether = ResourceId.parse("minecraft:the_nether")

    // ── CP-06 世界查询 ──────────────────────────────────────────────────────

    @Test
    fun `查询缓存同刻命中换刻失效`() {
        var calls = 0
        val backend = object : WorldQueryBackend {
            override fun point(dimension: ResourceId, position: Vec3, fields: Set<QueryField>): PointQueryResult {
                calls++
                return PointQueryResult(loaded = true, blockLight = 7, blockId = ResourceId.parse("minecraft:stone"))
            }

            override fun region(spec: RegionQuerySpec): RegionQueryResult {
                calls++
                return RegionQueryResult(emptyList(), 0, 0, false)
            }
        }
        val cache = WorldQueryCache(backend)
        cache.beginTick(10)
        val first = cache.point(overworld, Vec3(1.0, 2.0, 3.0))
        assertEquals(7, first.blockLight)
        assertEquals(first, cache.point(overworld, Vec3(1.0, 2.0, 3.0)))
        assertEquals(1, calls)

        cache.beginTick(11)
        cache.point(overworld, Vec3(1.0, 2.0, 3.0))
        assertEquals(2, calls)
        assertEquals(1, cache.stats().pointCacheHits)

        // 区域查询也走同刻缓存。
        val spec = RegionQuerySpec(overworld, RuntimeBox.between(Pos3i(0, 0, 0), Pos3i(3, 3, 3)))
        cache.region(spec)
        cache.region(spec)
        assertEquals(3, calls)
        assertEquals(1, cache.stats().regionCacheHits)
    }

    @Test
    fun `方块谓词通过查询结果判定`() {
        val stone = ResourceId.parse("minecraft:stone")
        val result = PointQueryResult(loaded = true, blockId = stone, blockLight = 15)
        assertTrue(result.matches(BlockMatcher.id(stone)))
        assertFalse(result.matches(BlockMatcher.id(ResourceId.parse("minecraft:dirt"))))
        assertFalse(PointQueryResult().matches(BlockMatcher.id(stone)))
        assertTrue(PointQueryResult().matches(BlockMatcher.ANY))
    }

    @Test
    fun `区域范围钳制方块数量上限`() {
        val box = RuntimeBox.between(Pos3i(-1000, 0, -1000), Pos3i(1000, 255, 1000))
        assertEquals(RuntimeBox.MAX_BLOCKS, box.blockCount())
        assertEquals(64, RuntimeBox.between(Pos3i(0, 0, 0), Pos3i(3, 3, 3)).blockCount())
        assertTrue(box.intersects(RuntimeBox.around(Vec3.ZERO, 1.0)))
        assertFalse(box.intersect(RuntimeBox.around(Vec3(5000.0, 0.0, 0.0), 1.0)).volume > 0.0)
    }

    // ── CP-07 事件通道 ──────────────────────────────────────────────────────

    private fun event(type: WorldEventType, position: Vec3 = Vec3.ZERO) =
        WorldEvent(type, overworld, 1, position = position)

    @Test
    fun `事件订阅按类型优先派发且 once 只触发一次`() {
        val channel = EventChannel()
        val order = mutableListOf<String>()
        val low = channel.subscribe(EventFilter(), priority = 0) { order += "low" }
        val high = channel.subscribe(EventFilter(types = setOf(WorldEventType.BLOCK_BREAK)), priority = 10) { order += "high" }
        val once = channel.subscribe(EventFilter(), once = true) { order += "once" }
        assertNotNull(low); assertNotNull(high); assertNotNull(once)

        val report = channel.emit(event(WorldEventType.BLOCK_BREAK))
        assertEquals(3, report.delivered)
        assertEquals(listOf("high", "low", "once"), order)

        order.clear()
        channel.emit(event(WorldEventType.BLOCK_BREAK))
        assertEquals(listOf("high", "low"), order)
        assertEquals(2, channel.size)
    }

    @Test
    fun `事件过滤按维度半径与自定义键生效`() {
        val channel = EventChannel()
        var hits = 0
        channel.subscribe(EventFilter(dimension = nether)) { hits++ }
        channel.emit(event(WorldEventType.CHUNK_LOAD))
        assertEquals(0, hits)

        channel.subscribe(EventFilter(center = Vec3(0.0, 0.0, 0.0), radius = 5.0)) { hits++ }
        channel.emit(event(WorldEventType.BLOCK_BREAK, Vec3(3.0, 0.0, 0.0)))
        channel.emit(event(WorldEventType.BLOCK_BREAK, Vec3(30.0, 0.0, 0.0)))
        assertEquals(1, hits)

        val key = ResourceId.parse("mymod:signal")
        var custom = 0
        channel.subscribe(EventFilter(types = setOf(WorldEventType.CUSTOM), customKeys = setOf(key))) { custom++ }
        channel.emit(WorldEvent(WorldEventType.CUSTOM, overworld, 1, customKey = key))
        channel.emit(WorldEvent(WorldEventType.CUSTOM, overworld, 1, customKey = ResourceId.parse("mymod:other")))
        assertEquals(1, custom)
    }

    @Test
    fun `事件处理器异常隔离且重入事件排队`() {
        val channel = EventChannel()
        val seen = mutableListOf<WorldEventType>()
        channel.subscribe(EventFilter(types = setOf(WorldEventType.BLOCK_BREAK))) {
            seen += it.type
            if (it.gameTick == 1L) channel.emit(WorldEvent(WorldEventType.BLOCK_BREAK, overworld, 2, position = Vec3(1.0, 0.0, 0.0)))
        }
        channel.subscribe(EventFilter()) { throw IllegalStateException("boom") }
        channel.subscribe(EventFilter(types = setOf(WorldEventType.BLOCK_BREAK))) { seen += it.type }

        val report = channel.emit(event(WorldEventType.BLOCK_BREAK))
        assertEquals(2, report.errors.size)
        assertEquals(4, seen.size)
        assertTrue(channel.size > 0)

        // 自定义事件必须带 key。
        assertFailsWith<IllegalArgumentException> {
            WorldEvent(WorldEventType.CUSTOM, overworld, 1)
        }
    }

    @Test
    fun `事件派发快照跳过已替换的订阅并在下一事件按新顺序调用`() {
        val channel = EventChannel()
        val order = mutableListOf<String>()
        lateinit var replaced: UUID
        channel.subscribe(EventFilter(), priority = 10) {
            order += "first:${it.gameTick}"
            if (it.gameTick == 1L) {
                assertTrue(channel.unsubscribe(replaced))
                // 公开入口每次生成随机 UUID；这里模拟身份碰撞以验证快照记的是原订阅对象。
                val field = EventChannel::class.java.getDeclaredField("subscriptions").also { it.isAccessible = true }
                @Suppress("UNCHECKED_CAST")
                val live = field.get(channel) as MutableMap<UUID, EventSubscription>
                live[replaced] = EventSubscription(replaced, EventFilter(), false, 5, "replacement", 100L) {
                    order += "replacement:${it.gameTick}"
                }
                channel.emit(it.copy(gameTick = 2L))
            }
        }
        replaced = requireNotNull(channel.subscribe(EventFilter()) { order += "replaced:${it.gameTick}" })
        channel.subscribe(EventFilter()) { order += "last:${it.gameTick}" }

        val report = channel.emit(event(WorldEventType.BLOCK_BREAK))
        assertEquals(6, report.matched)
        assertEquals(5, report.delivered)
        assertEquals(1, report.queued)
        assertEquals(listOf("first:1", "last:1", "first:2", "replacement:2", "last:2"), order)
    }

    @Test
    fun `大量重入事件保留报告计数和错误顺序`() {
        val channel = EventChannel()
        val total = 4096
        channel.subscribe(EventFilter(), priority = 10) {
            if (it.gameTick == 1L) {
                for (tick in 2..total) channel.emit(it.copy(gameTick = tick.toLong()))
            }
        }
        channel.subscribe(EventFilter()) { throw IllegalStateException("error-${it.gameTick}") }
        channel.subscribe(EventFilter(), once = true) {}

        val report = channel.emit(event(WorldEventType.BLOCK_BREAK))
        assertEquals(2 * total + 1, report.matched)
        assertEquals(report.matched, report.delivered)
        assertEquals(total - 1, report.queued)
        assertEquals(1, report.removed)
        assertEquals((1..total).map { "error-$it" }, report.errors.map { it.message })
    }

    @Test
    fun `事件条件表达式可读事件字段`() {
        val condition = CompiledCondition.compile("event.pos.y > 60 && event.pos.x >= 0")
        val input = RuntimeInputs.ofEvent(WorldEvent(WorldEventType.BLOCK_PLACE, overworld, 1, position = Vec3(1.0, 64.0, 2.0)))
        assertTrue(condition.test(input))
        assertFalse(condition.test(RuntimeInputs.ofEvent(WorldEvent(WorldEventType.BLOCK_PLACE, overworld, 1, position = Vec3(-1.0, 64.0, 2.0)))))
        assertNull(CompiledCondition.tryCompile("event.pos.y +"))
        assertNull(CompiledCondition.tryCompile("unknown_name > 0"))
    }

    // ── CP-08 条件守卫 ──────────────────────────────────────────────────────

    @Test
    fun `守卫条件求值与错误策略`() {
        val instance = UUID.randomUUID()
        val spec = GuardSpec(
            id = UUID.randomUUID(),
            scope = GuardScope.INSTANCE,
            target = GuardTarget.Instance(instance),
            keepWhile = CompiledCondition.compile("owner.valid == 1"),
            cadenceTicks = 20,
            onError = GuardErrorPolicy.STOP,
        )
        assertFalse(GuardEvaluator.evaluate(spec, mapOf("owner.valid" to 1.0)).retire)
        assertTrue(GuardEvaluator.evaluate(spec, mapOf("owner.valid" to 0.0)).retire)

        val failing = spec.copy(keepWhile = CompiledCondition.compile("members > 0"))
        val evaluation = GuardEvaluator.evaluate(failing, emptyMap())
        assertNotNull(evaluation.error)
        assertEquals(GuardErrorPolicy.STOP, evaluation.errorPolicy)
        assertFalse(evaluation.retire)
    }

    @Test
    fun `成员存在性可作为条件输入`() {
        val condition = CompiledCondition.compile("member.present == 0")
        assertTrue(condition.test(mapOf(RuntimeInputs.MEMBER_PRESENT to 0.0)))
        assertFalse(condition.test(mapOf(RuntimeInputs.MEMBER_PRESENT to 1.0)))
    }

    @Test
    fun `消退期只允许成员级守卫`() {
        val instance = UUID.randomUUID()
        val condition = CompiledCondition.compile("member.present == 0")
        assertFailsWith<IllegalArgumentException> {
            GuardSpec(
                UUID.randomUUID(), GuardScope.INSTANCE, GuardTarget.Instance(instance),
                retireWhen = condition, cadenceTicks = 1, fadeTicks = 2,
            )
        }
        val member = GuardSpec(
            UUID.randomUUID(), GuardScope.MEMBER, GuardTarget.Member(instance, "*"),
            retireWhen = condition, cadenceTicks = 1, fadeTicks = 2,
        )
        assertEquals(2, member.fadeTicks)
    }

    @Test
    fun `全表面采样规格可随快照往返`() {
        val sampling = SampleSpec(
            mode = SampleMode.SURFACE,
            footprint = 0.12,
            boundary = CoverageBoundary.INCLUDE,
            faces = SampleFaces.ALL,
        )
        val decoded = RuntimeJson.sampleSpecFromJson(RuntimeJson.sampleSpecToJson(sampling))
        assertEquals(sampling, decoded)
    }

    @Test
    fun `守卫簿按事件与周期取到期项`() {
        val book = GuardBook()
        val instance = UUID.randomUUID()
        val periodic = GuardSpec(
            UUID.randomUUID(), GuardScope.MEMBER, GuardTarget.Member(instance, "block_*"),
            retireWhen = CompiledCondition.compile("member.bound == 0"), cadenceTicks = 10,
        )
        val eventDriven = GuardSpec(
            UUID.randomUUID(), GuardScope.INSTANCE, GuardTarget.Instance(instance),
            retireWhen = CompiledCondition.compile("event.pos.x > 0"), onEvents = setOf(WorldEventType.BLOCK_BREAK),
        )
        assertNull(book.add(periodic))
        assertNull(book.add(eventDriven))
        assertEquals(2, book.size)

        assertEquals(listOf(periodic.id), book.due(0).map { it.id })
        assertTrue(book.due(5).isEmpty())
        assertEquals(listOf(periodic.id), book.due(10).map { it.id })

        assertEquals(listOf(eventDriven.id), book.matchingEvent(event(WorldEventType.BLOCK_BREAK)).map { it.id })
        assertTrue(book.matchingEvent(event(WorldEventType.CHUNK_LOAD)).isEmpty())

        assertNotNull(book.add(periodic))
        assertEquals(2, book.removeForInstance(instance))
        assertEquals(0, book.size)
    }

    // ── CP-13 事务 ──────────────────────────────────────────────────────────

    @Test
    fun `事务在校验失败时不提交任何步骤`() {
        var committed = false
        val result = TransactionBuilder()
            .step("first", { 1 }, { committed = true })
            .step("second", { throw RuntimeValidationException(RuntimeError.invalid("value")) }, { })
            .execute()
        assertFalse(result.ok)
        assertFalse(committed)
        assertEquals(RuntimeErrorCode.INVALID_ARGUMENT, result.errors.single().code)
        assertEquals("second", result.errors.single().target)
    }

    @Test
    fun `提交阶段异常按逆序回滚`() {
        val undone = mutableListOf<String>()
        val result = TransactionBuilder()
            .step("a", { "a" }, { }, { undone += "a" })
            .step("b", { "b" }, { }, { undone += "b" })
            .step("c", { "c" }, { throw IllegalStateException("commit failed") }, { undone += "c" })
            .execute()
        assertFalse(result.ok)
        assertTrue(result.rolledBack)
        assertEquals(listOf("b", "a"), undone)
    }

    @Test
    fun `dryrun 只统计不改变状态`() {
        var committed = false
        val result = TransactionBuilder(dryRun = true)
            .step("one", { 1 }, { committed = true })
            .step("two", { 2 }, { committed = true })
            .execute()
        assertTrue(result.ok)
        assertTrue(result.dryRun)
        assertEquals(2, result.affected)
        assertFalse(committed)
    }

    // ── CP-12 调度 ──────────────────────────────────────────────────────────

    @Test
    fun `维度调度按 order 稳定执行并隔离异常`() {
        val scheduler = DimensionScheduler()
        val order = mutableListOf<String>()
        scheduler.add(overworld, 10, "late") { order += "late" }
        scheduler.add(overworld, 0, "first") { order += "first" }
        scheduler.add(overworld, 5, "boom") { throw IllegalStateException("boom") }
        scheduler.add(nether, 0, "nether") { order += "nether" }

        val report = scheduler.dispatch(TickContext(overworld, 1))
        assertEquals(3, report.invoked)
        assertEquals(1, report.failures.size)
        assertEquals(listOf("first", "late"), order)

        order.clear()
        scheduler.dispatch(TickContext(nether, 1))
        assertEquals(listOf("nether"), order)
        assertEquals(3, scheduler.count(overworld))
        assertEquals(3, scheduler.removeDimension(overworld))
        assertEquals(0, scheduler.count(overworld))
    }

    // ── CP-14 预算 ──────────────────────────────────────────────────────────

    @Test
    fun `预算按优先级分档并按权重降级`() {
        val ledger = BudgetLedger()
        ledger.configure(BudgetScope.GLOBAL, BudgetLedger.GLOBAL_OWNER, RuntimeResource.BIRTHS_PER_TICK, 10)
        ledger.configure(BudgetScope.INSTANCE, "high", RuntimeResource.BIRTHS_PER_TICK, 10, priority = 10)
        ledger.configure(BudgetScope.INSTANCE, "low", RuntimeResource.BIRTHS_PER_TICK, 10, priority = 1)
        ledger.configure(BudgetScope.INSTANCE, "equal_a", RuntimeResource.BIRTHS_PER_TICK, 10, priority = 5)
        ledger.configure(BudgetScope.INSTANCE, "equal_b", RuntimeResource.BIRTHS_PER_TICK, 10, priority = 5)

        ledger.beginTick()
        assertEquals(0L, ledger.request(BudgetScope.INSTANCE, "low", RuntimeResource.BIRTHS_PER_TICK, 5))
        assertEquals(5L, ledger.request(BudgetScope.INSTANCE, "high", RuntimeResource.BIRTHS_PER_TICK, 5))
        // 同档权重相同：各拿一半。
        val equalA = ledger.request(BudgetScope.INSTANCE, "equal_a", RuntimeResource.BIRTHS_PER_TICK, 10)
        val equalB = ledger.request(BudgetScope.INSTANCE, "equal_b", RuntimeResource.BIRTHS_PER_TICK, 10)
        assertTrue(equalA + equalB <= 10L)
        assertFalse(equalA == 10L && equalB == 10L)

        ledger.beginTick()
        assertEquals(0L, ledger.used(BudgetScope.INSTANCE, "high", RuntimeResource.BIRTHS_PER_TICK))
        assertEquals(5L, ledger.request(BudgetScope.INSTANCE, "high", RuntimeResource.BIRTHS_PER_TICK, 5))
    }

    @Test
    fun `常驻资源不随换刻清零`() {
        val ledger = BudgetLedger()
        ledger.configure(BudgetScope.GLOBAL, BudgetLedger.GLOBAL_OWNER, RuntimeResource.PARTICLES, 100)
        ledger.beginTick()
        assertEquals(40L, ledger.request(BudgetScope.GLOBAL, BudgetLedger.GLOBAL_OWNER, RuntimeResource.PARTICLES, 40))
        ledger.beginTick()
        assertEquals(60L, ledger.request(BudgetScope.GLOBAL, BudgetLedger.GLOBAL_OWNER, RuntimeResource.PARTICLES, 100))
    }

    // ── CP-15 LOD ───────────────────────────────────────────────────────────

    @Test
    fun `LOD 分级带滞回避免边界抖动`() {
        val policy = LodPolicy(fullDistance = 10.0, reducedDistance = 20.0, frozenDistance = 40.0, hysteresis = 2.0)
        val tracker = LodTracker(policy)
        assertEquals(LodTier.FULL, tracker.update(9.0))
        assertEquals(LodTier.FULL, tracker.update(11.0))
        assertEquals(LodTier.REDUCED, tracker.update(13.0))
        assertEquals(LodTier.REDUCED, tracker.update(19.0))
        assertEquals(LodTier.FROZEN, tracker.update(23.0))
        assertEquals(LodTier.FROZEN, tracker.update(19.0))
        assertEquals(LodTier.REDUCED, tracker.update(17.0))
        assertEquals(LodTier.FULL, tracker.update(7.0))
        assertEquals(0.0, policy.interpolatedReducedFactor(100.0))
        assertEquals(1.0, policy.interpolatedReducedFactor(1.0))
    }

    // ── CP-16 指标 ──────────────────────────────────────────────────────────

    @Test
    fun `指标计数与计时可快照且可关闭`() {
        val metrics = MetricsRegistry()
        metrics.increment("instance:a", "births", 3)
        metrics.increment("instance:a", "births")
        metrics.gauge("instance:a", "members", 10)
        metrics.timing("instance:a", "sim", 100)
        metrics.timing("instance:a", "sim", 300)
        val snapshot = metrics.snapshot("instance:a")
        assertEquals(4, snapshot.counters["births"])
        assertEquals(10, snapshot.gauges["members"])
        assertEquals(2, snapshot.timings["sim"]?.count)
        assertEquals(200, snapshot.timings["sim"]?.averageNanos)
        assertEquals(300, snapshot.timings["sim"]?.maxNanos)
        assertEquals(listOf("instance:a"), metrics.scopes())

        metrics.enabled = false
        metrics.increment("instance:a", "births")
        assertEquals(4, metrics.snapshot("instance:a").counters["births"])
        metrics.drop("instance:a")
        assertTrue(metrics.scopes().isEmpty())
    }

    // ── CP-19 可见性 ────────────────────────────────────────────────────────

    @Test
    fun `可见性策略过滤维度距离队伍与名单`() {
        val position = Vec3(0.0, 64.0, 0.0)
        val player = UUID.randomUUID()
        val viewer = VisibilityPolicy.Viewer(player, overworld, Vec3(10.0, 64.0, 0.0), team = "red")
        assertTrue(VisibilityPolicy.allows(VisibilityPolicy.All, viewer, nether, null))
        assertTrue(VisibilityPolicy.allows(VisibilityPolicy.Dimension, viewer, overworld, null))
        assertFalse(VisibilityPolicy.allows(VisibilityPolicy.Dimension, viewer, nether, null))
        assertTrue(VisibilityPolicy.allows(VisibilityPolicy.Range(20.0), viewer, overworld, position))
        assertFalse(VisibilityPolicy.allows(VisibilityPolicy.Range(5.0), viewer, overworld, position))
        assertTrue(VisibilityPolicy.allows(VisibilityPolicy.Team("red"), viewer, overworld, null))
        assertFalse(VisibilityPolicy.allows(VisibilityPolicy.Team("blue"), viewer, overworld, null))
        assertTrue(VisibilityPolicy.allows(VisibilityPolicy.Players(setOf(player)), viewer, nether, null))
        assertFalse(VisibilityPolicy.allows(VisibilityPolicy.Players(emptySet()), viewer, overworld, null))
        assertNotNull(VisibilityPolicy.parse("range(8)"))
        assertNotNull(VisibilityPolicy.parse("team(red)"))
        assertNull(VisibilityPolicy.parse("nope"))
    }

    // ── CP-11 对账 ──────────────────────────────────────────────────────────

    private fun view(
        state: InstanceState = InstanceState.RUNNING,
        active: Boolean = true,
        instantiated: Boolean = true,
        owner: OwnerRef? = null,
        policy: OwnerPolicy = OwnerPolicy.RETAIN,
    ) = ReconcileInstanceView(UUID.randomUUID(), overworld, owner, state, policy, instantiated, active)

    @Test
    fun `对账在维度卸载时暂停并在恢复时回到活动`() {
        val running = view()
        assertEquals(
            ReconcileActionKind.PAUSE,
            Reconciler.plan(listOf(running), ReconcileScope(ReconcileTrigger.LEVEL_UNLOAD, overworld)).single().kind,
        )
        // 已经在跑的不重复恢复。
        assertEquals(
            ReconcileActionKind.SKIP,
            Reconciler.plan(listOf(running), ReconcileScope(ReconcileTrigger.SERVER_START, overworld)).single().kind,
        )
        val paused = view(active = false)
        assertEquals(
            ReconcileActionKind.RESUME,
            Reconciler.plan(listOf(paused), ReconcileScope(ReconcileTrigger.LEVEL_LOAD, overworld), ownerStatus = { OwnerStatus.VALID }).single().kind,
        )
        // 只存在于快照里的实例走 RESTORE。
        val snapshotOnly = view(active = false, instantiated = false)
        assertEquals(
            ReconcileActionKind.RESTORE,
            Reconciler.plan(listOf(snapshotOnly), ReconcileScope(ReconcileTrigger.SERVER_START, overworld)).single().kind,
        )
        assertEquals(
            ReconcileActionKind.SKIP,
            Reconciler.plan(listOf(running.copy(state = InstanceState.FINISHED)), ReconcileScope(ReconcileTrigger.LEVEL_LOAD, overworld)).single().kind,
        )
    }

    @Test
    fun `对账按 owner 政策处理失效与区块范围`() {
        val block = OwnerRef.Block(overworld, Pos3i(1, 64, 1))
        val scoped = view(owner = block, policy = OwnerPolicy.STOP, active = false)
        assertEquals(
            ReconcileActionKind.PAUSE,
            Reconciler.plan(listOf(scoped), ReconcileScope(ReconcileTrigger.LEVEL_LOAD, overworld), ownerStatus = { OwnerStatus.INVALID }).single().kind,
        )
        val removable = view(owner = block, policy = OwnerPolicy.REMOVE, active = false)
        assertEquals(
            ReconcileActionKind.REMOVE,
            Reconciler.plan(listOf(removable), ReconcileScope(ReconcileTrigger.LEVEL_LOAD, overworld), ownerStatus = { OwnerStatus.INVALID }).single().kind,
        )

        // 区块卸载只影响该区块内的方块 owner。
        val otherChunk = view(owner = OwnerRef.Block(overworld, Pos3i(100, 64, 100)), policy = OwnerPolicy.STOP)
        assertEquals(
            ReconcileActionKind.PAUSE,
            Reconciler.plan(listOf(scoped.copy(active = true)), scope = ReconcileScope(ReconcileTrigger.CHUNK_UNLOAD, overworld, ChunkRef(0, 0)))
                .single().kind,
        )
        assertTrue(
            Reconciler.plan(listOf(otherChunk), scope = ReconcileScope(ReconcileTrigger.CHUNK_UNLOAD, overworld, ChunkRef(0, 0))).isEmpty(),
        )
        // RETAIN 政策不参与区块暂停。
        assertTrue(
            Reconciler.plan(
                listOf(scoped.copy(active = true, ownerPolicy = OwnerPolicy.RETAIN)),
                ReconcileScope(ReconcileTrigger.CHUNK_UNLOAD, overworld, ChunkRef(0, 0)),
            ).all { it.kind == ReconcileActionKind.SKIP },
        )
    }
}
