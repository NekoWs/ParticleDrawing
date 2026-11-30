package work.nekow.particledrawing.runtime

import work.nekow.particledrawing.api.ParticleMeshUv
import work.nekow.particledrawing.math.ResourceId
import work.nekow.particledrawing.math.Vec3
import java.util.UUID
import kotlin.math.abs
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** CP-09/10/17/18 的回归：定义仓库、快照 JSON 与覆盖采样。 */
class RuntimePersistenceTest {
    private val overworld = ResourceId.parse("minecraft:overworld")

    // ── CP-09 定义仓库 ──────────────────────────────────────────────────────

    private fun definition(
        id: String,
        type: DefinitionType = DefinitionType.COMMAND,
        dependencies: List<ResourceId> = emptyList(),
        command: String = "pdraw particle emitter demo at 0 64 0 start",
    ) = Definition(ResourceId.parse(id), type, DefinitionSource.Command(command), dependencies = dependencies)

    @Test
    fun `定义仓库校验依赖且拒绝成环`() {
        val store = DefinitionStore()
        val base = definition("mymod:base")
        val child = definition("mymod:child", dependencies = listOf(base.id))
        assertNull(store.put(base))
        assertNull(store.put(child))
        assertEquals(2, store.size)
        assertEquals(listOf(base.id, child.id), store.loadOrder().map { it.id })
        assertEquals(1, store.revisionOf(child.id))

        // 缺失依赖整组拒绝。
        assertNotNull(store.put(definition("mymod:orphan", dependencies = listOf(ResourceId.parse("mymod:missing")))))

        // 删除被引用定义被拒绝。
        assertNotNull(store.remove(base.id))
        assertEquals(listOf(child.id), store.dependents(base.id))
        assertNull(store.remove(child.id))
        assertNull(store.remove(base.id))
        assertEquals(0, store.size)
    }

    @Test
    fun `定义原子替换并检测环`() {
        val store = DefinitionStore()
        assertNull(store.put(definition("mymod:a")))
        val base = definition("mymod:a")
        val b = definition("mymod:b", dependencies = listOf(base.id))
        assertNull(store.replaceAll(listOf(base, b)))
        assertEquals(2, store.size)
        assertEquals(1, store.get(base.id)?.revision)

        // 成环整组拒绝，原内容保留。
        val cycleA = definition("mymod:a", dependencies = listOf(ResourceId.parse("mymod:b")))
        assertNotNull(store.replaceAll(listOf(cycleA, b)))
        assertEquals(2, store.size)
        assertNull(store.get(base.id)?.dependencies?.firstOrNull())

        // 替换时 revision 自增。
        assertNull(store.put(definition("mymod:a")))
        assertEquals(2, store.get(base.id)?.revision)
    }

    // ── CP-10 快照 JSON ────────────────────────────────────────────────────

    @Test
    fun `快照 JSON 往返保留 owner 锚点参数与成员`() {
        val owner = OwnerRef.Region(
            overworld, Pos3i(-2, 60, -2), Pos3i(2, 70, 2),
            BlockMatcher(ids = setOf(ResourceId.parse("minecraft:stone")), properties = mapOf("axis" to setOf("y"))),
            128,
        )
        val anchor = AnchorSpec.OwnerAnchor(owner, Vec3(0.0, 1.0, 0.0), local = true)
        val snapshot = InstanceSnapshot(
            id = UUID.randomUUID(),
            name = "aura",
            definition = ResourceId.parse("mymod:aura"),
            owner = owner,
            anchor = anchor,
            dimension = overworld,
            mode = InstanceMode.STANDARD,
            state = InstanceState.RUNNING,
            seed = 99,
            createdTick = 3,
            createdGameTime = 30,
            startTick = 3,
            tags = setOf("shell"),
            params = mapOf(
                "brightness" to ParamValue.Number(1.5),
                "tint" to ParamValue.Color(1f, 0.5f, 0f),
                "label" to ParamValue.Text("hello"),
            ),
            priority = 7,
            ownerPolicy = OwnerPolicy.STOP,
            members = listOf(
                MemberSnapshot("0,64,0", params = mapOf("v" to 1.0), seed = 5, sampleCount = 866, sampleCountBound = 866),
                MemberSnapshot("1,64,0", state = MemberState.RETIRED.name, sampleCount = 12),
            ),
            lastError = RuntimeError(RuntimeErrorCode.INVALID_STATE, "member", "x", "boom"),
        )

        val decoded = RuntimeJson.decodeSnapshots(RuntimeJson.encodeSnapshots(listOf(snapshot))).single()
        assertEquals(snapshot.id, decoded.id)
        assertEquals(owner, decoded.owner)
        assertEquals(anchor, decoded.anchor)
        assertEquals(snapshot.params, decoded.params)
        assertEquals(snapshot.ownerPolicy, decoded.ownerPolicy)
        assertEquals(2, decoded.members.size)
        assertEquals(866, decoded.members[0].sampleCount)
        assertEquals(snapshot.lastError, decoded.lastError)
        assertEquals(backToMembers(snapshot), backToMembers(decoded))
    }

    private fun backToMembers(snapshot: InstanceSnapshot): List<MemberRecord> = snapshot.toMemberRecords()

    @Test
    fun `快照版本不兼容时明确失败`() {
        val json = RuntimeJson.encodeSnapshots(emptyList()).replace("\"version\": 1", "\"version\": 999")
        assertFailsWith<IllegalArgumentException> { RuntimeJson.decodeSnapshots(json) }
        assertFailsWith<IllegalArgumentException> { RuntimeJson.decodeDefinitions("not json") }
    }

    @Test
    fun `定义 JSON 往返保留参数 schema 与依赖`() {
        val definition = Definition(
            ResourceId.parse("mymod:binding"),
            DefinitionType.BINDING,
            DefinitionSource.Reference("region", "arena"),
            dependencies = listOf(ResourceId.parse("mymod:base")),
            tags = setOf("arena"),
            params = ParamSchema(listOf(
                ParamSpec("brightness", ParamType.NUMBER, ParamValue.Number(1.0), min = 0.0, max = 2.0),
                ParamSpec("style", ParamType.ENUM, ParamValue.Text("soft"), values = listOf("soft", "hard")),
            )),
            description = "demo",
        )
        val decoded = RuntimeJson.decodeDefinitions(RuntimeJson.encodeDefinitions(listOf(definition))).single()
        assertEquals(definition, decoded)
    }

    // ── CP-17 采样元数据 ───────────────────────────────────────────────────

    @Test
    fun `样本元数据写进配方样本并被公式读取`() {
        val seed = SampleMetadata(
            localIndex = 7,
            normal = Vec3(0.0, 1.0, 0.0),
            face = 4,
            boundary = SampleBoundaries.EDGE or SampleBoundaries.CORNER,
            area = 0.25,
            uv = ParticleMeshUv(0.5, 0.75),
            member = 3,
        ).toSeed(Vec3(1.0, 2.0, 3.0))
        assertEquals(7, seed.localIndex)
        assertEquals(4, seed.face)
        assertTrue(seed.onEdge && seed.onCorner)
        assertEquals(0.25, seed.area)
        assertEquals(3, seed.member)
        assertEquals(Vec3(0.0, 1.0, 0.0), seed.normal)
        assertTrue(seed.hasNormal)
    }

    // ── CP-18 覆盖采样 ─────────────────────────────────────────────────────

    private fun within(value: Double, target: Double, tolerance: Double = 1e-6) = abs(value - target) <= tolerance

    @Test
    fun `线段覆盖按间距生成并报告覆盖率`() {
        val request = CoverageRequest(
            CoverageShape.Line(Vec3(0.0, 0.0, 0.0), Vec3(10.0, 0.0, 0.0)),
            footprint = 1.0,
            maxGap = 0.5,
            boundary = CoverageBoundary.INCLUDE,
        )
        val result = CoverageSampler.sample(request)
        assertEquals(0.5, result.actualGap, 1e-9)
        assertEquals(21, result.samples.size)
        assertTrue(result.coverage >= 0.999)
        assertEquals(2, result.boundarySamples)
        assertEquals(0.0, result.samples.first().position.x, 1e-9)
        assertEquals(10.0, result.samples.last().position.x, 1e-9)
        assertFalse(result.truncated)

        val interior = CoverageSampler.sample(request.copy(boundary = CoverageBoundary.EXCLUDE))
        assertEquals(19, interior.samples.size)
        assertTrue(interior.samples.all { it.position.x > 0.0 && it.position.x < 10.0 })

        val truncated = CoverageSampler.sample(request.copy(limit = 5))
        assertTrue(truncated.truncated)
        assertEquals(5, truncated.samples.size)
    }

    @Test
    fun `球面覆盖点均匀分布在指定半径`() {
        val result = CoverageSampler.sample(CoverageRequest(CoverageShape.Sphere(Vec3.ZERO, 2.0, surface = true), footprint = 0.5))
        assertTrue(result.samples.size > 10)
        assertTrue(result.samples.all { within(it.position.length(), 2.0, 1e-6) })
        assertTrue(result.samples.all { it.metadata.normal != null })
        assertEquals(result.samples.size, result.samples.map { it.metadata.localIndex }.distinct().size)
        assertTrue(result.coverage in 0.0..1.0)
    }

    @Test
    fun `盒表面覆盖点都在表面且边界可识别`() {
        val low = Vec3(0.0, 0.0, 0.0)
        val high = Vec3(2.0, 2.0, 2.0)
        val request = CoverageRequest(CoverageShape.BoxSurface(low, high), footprint = 0.5, boundary = CoverageBoundary.INCLUDE)
        val result = CoverageSampler.sample(request)
        assertTrue(result.samples.isNotEmpty())
        assertTrue(result.samples.all {
            within(it.position.x, 0.0) || within(it.position.x, 2.0) ||
                within(it.position.y, 0.0) || within(it.position.y, 2.0) ||
                within(it.position.z, 0.0) || within(it.position.z, 2.0)
        })
        assertTrue(result.boundarySamples > 0)
        assertTrue(result.samples.all { it.metadata.normal != null && it.metadata.face in 0..5 })

        // 排除边界后不会生成边/角样本。
        val interior = CoverageSampler.sample(request.copy(boundary = CoverageBoundary.EXCLUDE))
        assertTrue(interior.samples.all { it.metadata.boundary == SampleBoundaries.NONE })
    }

    @Test
    fun `网格覆盖使用面积加权且种子可复现`() {
        val triangles = listOf(
            CoverageTriangle(Vec3(0.0, 0.0, 0.0), Vec3(1.0, 0.0, 0.0), Vec3(0.0, 1.0, 0.0)),
            CoverageTriangle(Vec3(10.0, 0.0, 0.0), Vec3(12.0, 0.0, 0.0), Vec3(10.0, 2.0, 0.0)),
        )
        val request = CoverageRequest(CoverageShape.Mesh(triangles), footprint = 0.2, seed = 3)
        val first = CoverageSampler.sample(request)
        val second = CoverageSampler.sample(request)
        assertTrue(first.samples.isNotEmpty())
        assertEquals(first.samples.map { it.position }, second.samples.map { it.position })
        assertTrue(first.samples.all { it.metadata.normal != null })
        // 大面积三角形拿到更多样本。
        val nearOrigin = first.samples.count { it.position.x < 5.0 }
        assertTrue(nearOrigin < first.samples.size)

        val truncated = CoverageSampler.sample(request.copy(limit = 3))
        assertTrue(truncated.truncated)
        assertEquals(3, truncated.samples.size)
    }

    @Test
    fun `覆盖间距取粒子尺寸与最大间隙的较小值`() {
        assertEquals(0.5, CoverageSampler.spacing(1.0, 0.5))
        assertEquals(1.0, CoverageSampler.spacing(1.0, 2.0))
        assertEquals(1.0, CoverageSampler.spacing(1.0))
        assertFailsWith<IllegalArgumentException> { CoverageSampler.spacing(0.0) }
        assertFailsWith<IllegalArgumentException> { CoverageSampler.spacing(1.0, -1.0) }
    }
}
