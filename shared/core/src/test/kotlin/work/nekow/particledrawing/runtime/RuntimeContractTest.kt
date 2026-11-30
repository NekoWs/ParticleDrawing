package work.nekow.particledrawing.runtime

import work.nekow.particledrawing.api.ParticleRecipe
import work.nekow.particledrawing.api.ParticleSeed
import work.nekow.particledrawing.api.Color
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

/** 审查回归：成员 key 原子失败、CUSTOM 过滤、守卫维度、patch 清空、定义成环、可见性、预算、采样上界、JSON 严格性。 */
class RuntimeContractTest {
    private val overworld = ResourceId.parse("minecraft:overworld")
    private val nether = ResourceId.parse("minecraft:the_nether")

    // ── CP-04/CP-05 成员 key ────────────────────────────────────────────────

    @Test
    fun `成员构建遇到重复或非法 key 时整体失败`() {
        val duplicate = listOf(SourceElement("a", Vec3.ZERO), SourceElement("a", Vec3.ZERO))
        val error = assertNotNull(buildMembers(duplicate).error)
        assertEquals(RuntimeErrorCode.INVALID_ARGUMENT, error.code)
        assertTrue(buildMembers(duplicate).members.isEmpty())

        val invalid = buildMembers(listOf(SourceElement("bad key", Vec3.ZERO))).error
        assertNotNull(invalid)
        assertFailsWith<RuntimeValidationException> { sourceElementsToMembers(listOf(SourceElement("bad key", Vec3.ZERO))) }
    }

    @Test
    fun `批量成员保持插入顺序且种子稳定`() {
        val build = buildMembers(
            listOf(
                SourceElement("a", Vec3.ZERO, blockId = ResourceId.parse("minecraft:stone")),
                SourceElement("b", Vec3.ZERO),
            ),
            instanceSeed = 7,
        )
        assertNull(build.error)
        assertEquals(listOf("a", "b"), build.members.map { it.key })
        assertEquals(ResourceId.parse("minecraft:stone"), build.members[0].blockId)
        assertNull(build.members[1].blockId)
        assertEquals(build.members[0].seed, buildMembers(listOf(SourceElement("a", Vec3.ZERO)), instanceSeed = 7).members[0].seed)
    }

    // ── CP-07 自定义事件 ────────────────────────────────────────────────────

    @Test
    fun `未显式声明 custom key 的过滤器不接收自定义事件`() {
        val channel = EventChannel()
        var defaultHits = 0
        var keyedHits = 0
        val key = ResourceId.parse("mymod:signal")
        channel.subscribe(EventFilter()) { defaultHits++ }
        channel.subscribe(EventFilter(types = setOf(WorldEventType.CUSTOM), customKeys = setOf(key))) { keyedHits++ }
        channel.emit(WorldEvent(WorldEventType.CUSTOM, overworld, 1, customKey = key))
        channel.emit(WorldEvent(WorldEventType.CUSTOM, overworld, 1, customKey = ResourceId.parse("mymod:other")))
        assertEquals(0, defaultHits)
        assertEquals(1, keyedHits)
    }

    // ── CP-08 守卫 ──────────────────────────────────────────────────────────

    @Test
    fun `守卫必须至少有巡检周期或事件触发并拒绝自定义事件`() {
        val instance = UUID.randomUUID()
        val condition = CompiledCondition.compile("members >= 0")
        assertFailsWith<IllegalArgumentException> {
            GuardSpec(UUID.randomUUID(), GuardScope.INSTANCE, GuardTarget.Instance(instance), keepWhile = condition)
        }
        assertFailsWith<IllegalArgumentException> {
            GuardSpec(
                UUID.randomUUID(), GuardScope.INSTANCE, GuardTarget.Instance(instance),
                keepWhile = condition, cadenceTicks = 20, onEvents = setOf(WorldEventType.CUSTOM),
            )
        }
    }

    @Test
    fun `周期守卫按维度推进互不抢占`() {
        val instance = UUID.randomUUID()
        val book = GuardBook()
        val main = GuardSpec(
            UUID.randomUUID(), GuardScope.INSTANCE, GuardTarget.Instance(instance),
            keepWhile = CompiledCondition.compile("members >= 0"), cadenceTicks = 10, dimension = overworld,
        )
        val netherGuard = GuardSpec(
            UUID.randomUUID(), GuardScope.INSTANCE, GuardTarget.Instance(instance),
            keepWhile = CompiledCondition.compile("members >= 0"), cadenceTicks = 10, dimension = nether,
        )
        assertNull(book.add(main))
        assertNull(book.add(netherGuard))
        assertEquals(listOf(main.id), book.due(10, overworld).map { it.id })
        assertEquals(listOf(netherGuard.id), book.due(10, nether).map { it.id })
        assertTrue(book.due(10, overworld).isEmpty())
        assertEquals(listOf(main.id), book.due(20, overworld).map { it.id })
    }

    // ── CP-04 成员 patch 清空 ───────────────────────────────────────────────

    @Test
    fun `成员 patch 可显式清空错误与绑定`() {
        val set = KeyedMemberSet()
        val record = MemberRecord(
            "a", params = mapOf("v" to 1.0), tags = setOf("t"), seed = 1,
            binding = "handle", lastError = RuntimeError.limit("sources"),
        )
        assertNull(set.add(record))
        val patched = assertNotNull(set.patch("a", MemberPatch(clearLastError = true, clearBinding = true)))
        assertNull(patched.lastError)
        assertNull(patched.binding)
        assertEquals(record.params, patched.params)
        assertEquals(record.tags, patched.tags)
    }

    // ── CP-09 定义仓库 ──────────────────────────────────────────────────────

    @Test
    fun `定义替换制造依赖环时拒绝并保留旧内容`() {
        val store = DefinitionStore()
        val a = definition("mymod:a")
        assertNull(store.put(a))
        assertNull(store.put(definition("mymod:b", dependencies = listOf(a.id))))
        val cyclic = a.copy(dependencies = listOf(ResourceId.parse("mymod:b")))
        assertNotNull(store.put(cyclic))
        assertNull(store.get(a.id)?.dependencies?.firstOrNull())
        assertEquals(2, store.size)
    }

    // ── CP-19 可见性 ────────────────────────────────────────────────────────

    @Test
    fun `距离可见性要求同维度且位置已知`() {
        val policy = VisibilityPolicy.Range(10.0)
        val viewer = VisibilityPolicy.Viewer(UUID.randomUUID(), overworld, Vec3(0.0, 0.0, 0.0))
        assertFalse(VisibilityPolicy.allows(policy, viewer, overworld, null))
        assertFalse(VisibilityPolicy.allows(policy, viewer, nether, Vec3(0.0, 0.0, 0.0)))
        assertTrue(VisibilityPolicy.allows(policy, viewer, overworld, Vec3(3.0, 0.0, 0.0)))
        assertFalse(VisibilityPolicy.allows(policy, viewer, overworld, Vec3(30.0, 0.0, 0.0)))
    }

    // ── CP-14 预算 ──────────────────────────────────────────────────────────

    @Test
    fun `运行期改预算在本刻重新分配配额`() {
        val ledger = BudgetLedger()
        ledger.configure(BudgetScope.GLOBAL, BudgetLedger.GLOBAL_OWNER, RuntimeResource.BIRTHS_PER_TICK, 100)
        ledger.configure(BudgetScope.INSTANCE, "a", RuntimeResource.BIRTHS_PER_TICK, 100)
        ledger.beginTick()
        assertEquals(100L, ledger.request(BudgetScope.INSTANCE, "a", RuntimeResource.BIRTHS_PER_TICK, 100))
        ledger.configure(BudgetScope.INSTANCE, "a", RuntimeResource.BIRTHS_PER_TICK, 3)
        assertEquals(0L, ledger.request(BudgetScope.INSTANCE, "a", RuntimeResource.BIRTHS_PER_TICK, 10))

        val weighted = BudgetLedger()
        weighted.configure(BudgetScope.GLOBAL, BudgetLedger.GLOBAL_OWNER, RuntimeResource.BIRTHS_PER_TICK, 10)
        weighted.configure(BudgetScope.INSTANCE, "x", RuntimeResource.BIRTHS_PER_TICK, 10, priority = 1)
        weighted.configure(BudgetScope.INSTANCE, "y", RuntimeResource.BIRTHS_PER_TICK, 10, priority = 1)
        weighted.beginTick()
        assertEquals(5L, weighted.status().first { it.key.id == "x" }.quota)
        assertEquals(5L, weighted.status().first { it.key.id == "y" }.quota)
    }

    // ── CP-15 LOD ───────────────────────────────────────────────────────────

    @Test
    fun `超过冻结距离标记为剔除`() {
        val policy = LodPolicy(fullDistance = 10.0, reducedDistance = 20.0, frozenDistance = 40.0)
        assertEquals(LodTier.REDUCED, policy.tierFor(15.0))
        assertFalse(policy.isCulled(15.0))
        assertTrue(policy.isCulled(41.0))
        assertFalse(policy.isCulled(40.0))
    }

    // ── CP-18 采样上界 ──────────────────────────────────────────────────────

    @Test
    fun `圆盘与实心球在大半径比下仍快速返回并标记截断`() {
        val hugeDisc = CoverageSampler.sample(
            CoverageRequest(CoverageShape.Disc(Vec3.ZERO, Vec3(0.0, 1.0, 0.0), 1000.0), footprint = 1.0, limit = 16),
        )
        assertEquals(16, hugeDisc.samples.size)
        assertTrue(hugeDisc.truncated)

        val hugeSphere = CoverageSampler.sample(
            CoverageRequest(CoverageShape.Sphere(Vec3.ZERO, 1000.0, surface = false), footprint = 1.0, limit = 16),
        )
        assertEquals(16, hugeSphere.samples.size)
        assertTrue(hugeSphere.truncated)
    }

    @Test
    fun `网格样本的面编号对应真实三角面`() {
        val triangles = listOf(
            CoverageTriangle(Vec3(0.0, 0.0, 0.0), Vec3(1.0, 0.0, 0.0), Vec3(0.0, 1.0, 0.0)),
            CoverageTriangle(Vec3(2.0, 0.0, 0.0), Vec3(3.0, 0.0, 0.0), Vec3(2.0, 0.0, 1.0)),
        )
        val result = CoverageSampler.sample(CoverageRequest(CoverageShape.Mesh(triangles), footprint = 0.5, limit = 64))
        assertFalse(result.truncated)
        assertTrue(result.samples.all { it.metadata.face in 0..1 })
        assertTrue(result.samples.any { it.metadata.face == 0 })
        assertTrue(result.samples.any { it.metadata.face == 1 })
        assertTrue(result.samples.all { it.metadata.area > 0.0 })
    }

    // ── CP-17 采样元数据 ────────────────────────────────────────────────────

    @Test
    fun `新增采样元数据参与配方校验`() {
        fun recipe(seed: ParticleSeed) = work.nekow.particledrawing.api.ParticleRecipe(
            seeds = listOf(seed), rate = 1, lifetime = 20,
        )
        assertFailsWith<Exception> {
            recipe(ParticleSeed(Vec3.ZERO, color = Color.WHITE, area = Double.NaN)).validate()
        }
        assertFailsWith<Exception> {
            recipe(ParticleSeed(Vec3.ZERO, color = Color.WHITE, boundary = 4)).validate()
        }
        assertFailsWith<Exception> {
            recipe(ParticleSeed(Vec3.ZERO, color = Color.WHITE, localIndex = ParticleRecipe.MAX_SEEDS + 1)).validate()
        }
        recipe(ParticleSeed(Vec3.ZERO, color = Color.WHITE, localIndex = 3, boundary = 3, area = 0.25)).validate()
    }

    // ── CP-10 JSON 严格性 ───────────────────────────────────────────────────

    @Test
    fun `快照 JSON 往返保留 scope 与成员 frame`() {
        val frame = Frame(Vec3(1.0, 2.0, 3.0), yawDegrees = 45.0, pitchDegrees = 10.0, scale = 1.5)
        val snapshot = InstanceSnapshot(
            id = UUID.randomUUID(),
            name = "s",
            definition = ResourceId.parse("mymod:def"),
            owner = null,
            anchor = null,
            dimension = overworld,
            mode = InstanceMode.STANDARD,
            state = InstanceState.RUNNING,
            scope = RuntimeScope(namespace = "mymod", dimension = overworld),
            members = listOf(MemberSnapshot("m", frame = frame, position = Vec3(1.0, 2.0, 3.0))),
        )
        val text = RuntimeJson.encodeSnapshots(listOf(snapshot))
        val decoded = RuntimeJson.decodeSnapshots(text).single()
        assertEquals(snapshot, decoded)
    }

    @Test
    fun `快照版本为零或未知枚举时拒绝加载`() {
        val snapshot = InstanceSnapshot(
            id = UUID.randomUUID(), name = null, definition = null, owner = null, anchor = null,
            dimension = overworld, mode = InstanceMode.STANDARD, state = InstanceState.RUNNING,
        )
        val text = RuntimeJson.encodeSnapshots(listOf(snapshot))
        assertFailsWith<Exception> { RuntimeJson.decodeSnapshots(text.replace("\"version\": 1", "\"version\": 0")) }
        assertFailsWith<Exception> { RuntimeJson.decodeSnapshots(text.replace("\"mode\": \"STANDARD\"", "\"mode\": \"NOPE\"")) }
    }

    @Test
    fun `采样面模式未知值拒绝加载`() {
        val sampling = SampleSpec(mode = SampleMode.SURFACE, faces = SampleFaces.ALL)
        val json = RuntimeJson.sampleSpecToJson(sampling)
        assertEquals(SampleFaces.ALL, RuntimeJson.sampleSpecFromJson(json).faces)
        val malformed = com.google.gson.JsonParser.parseString(
            json.toString().replace("\"ALL\"", "\"BOGUS\""),
        ).asJsonObject
        assertFailsWith<Exception> { RuntimeJson.sampleSpecFromJson(malformed) }
    }

    @Test
    fun `数字参数只接受 JSON 数字`() {
        val objectJson = com.google.gson.JsonParser.parseString("{\"type\":\"number\",\"value\":\"42\"}").asJsonObject
        assertFailsWith<Exception> { RuntimeJson.paramValueFromJson(objectJson) }
        val ok = com.google.gson.JsonParser.parseString("{\"type\":\"number\",\"value\":42}").asJsonObject
        assertEquals(ParamValue.Number(42.0), RuntimeJson.paramValueFromJson(ok))
    }

    // ── CP-13 事务 ──────────────────────────────────────────────────────────

    @Test
    fun `提交失败按逆序回滚且报告已执行步骤`() {
        val order = mutableListOf<String>()
        val builder = TransactionBuilder()
        builder.step("first", prepare = { "first" }, commit = { order += "commit:first" }, revert = { order += "revert:first" })
        builder.step(
            "second",
            prepare = { "second" },
            commit = { order += "commit:second"; throw IllegalStateException("boom") },
            revert = { order += "revert:second" },
        )
        val result = builder.execute()
        assertFalse(result.ok)
        assertEquals(listOf("commit:first", "commit:second", "revert:first"), order)
        assertTrue(result.rolledBack)
        assertEquals(listOf("first"), result.applied)
        assertEquals(RuntimeErrorCode.INTERNAL, result.errors.last().code)
    }

    private fun definition(id: String, dependencies: List<ResourceId> = emptyList()): Definition =
        Definition(
            ResourceId.parse(id), DefinitionType.RECIPE, DefinitionSource.Reference("emitter", "test"),
            dependencies = dependencies,
        )
}
