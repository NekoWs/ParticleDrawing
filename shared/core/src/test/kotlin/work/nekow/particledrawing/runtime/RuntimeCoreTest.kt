package work.nekow.particledrawing.runtime

import work.nekow.particledrawing.math.ResourceId
import work.nekow.particledrawing.math.Vec3
import java.util.UUID
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** CP-01/02/03/04/05/20 的纯逻辑回归：身份、所有者、帧、成员集合与参数 schema。 */
class RuntimeCoreTest {
    private val overworld = ResourceId.parse("minecraft:overworld")
    private val nether = ResourceId.parse("minecraft:the_nether")

    private fun record(
        name: String?,
        dimension: ResourceId = overworld,
        state: InstanceState = InstanceState.RUNNING,
        tags: Set<String> = emptySet(),
        owner: OwnerRef? = null,
    ) = InstanceRecord(
        id = UUID.randomUUID(),
        name = name,
        definition = null,
        owner = owner,
        anchor = AnchorSpec.Fixed(Vec3.ZERO),
        dimension = dimension,
        state = state,
        mode = InstanceMode.LOGICAL,
        createdTick = 1,
        createdGameTime = 1,
        tags = tags,
    )

    @Test
    fun `实例名字是同维度别名而 ID 永不复用`() {
        val registry = InstanceRegistry()
        val first = record("alpha")
        assertNull(registry.insert(first))
        assertEquals(first.id, registry.find(overworld, "alpha")?.id)
        assertNull(registry.find(nether, "alpha"))

        // 同维度同名拒绝；另一个维度允许同名。
        assertNotNull(registry.insert(record("alpha")))
        val second = record("alpha", nether)
        assertNull(registry.insert(second))
        assertEquals(second.id, registry.find(nether, "alpha")?.id)

        // 重命名后旧别名失效，ID 仍然有效。
        assertNull(registry.rename(first.id, "beta"))
        assertNull(registry.find(overworld, "alpha"))
        assertEquals(first.id, registry.find(overworld, "beta")?.id)
        assertEquals(first.id, registry.get(first.id)?.id)

        // 重命名到已占用的名字失败，旧别名保留。
        assertNull(registry.insert(record("taken")))
        assertNotNull(registry.rename(first.id, "taken"))
        assertEquals(first.id, registry.find(overworld, "beta")?.id)
    }

    @Test
    fun `实例查询按 owner 维度状态标签与通配名过滤`() {
        val registry = InstanceRegistry()
        val owner = OwnerRef.Entity(UUID.randomUUID())
        val a = record("aura_a", tags = setOf("fx", "warm"), owner = owner)
        val b = record("aura_b", state = InstanceState.FINISHED, tags = setOf("fx"))
        val c = record("rain", nether, tags = setOf("weather"))
        listOf(a, b, c).forEach { assertNull(registry.insert(it)) }

        assertEquals(listOf(a.id), registry.query(InstanceQuery(namePattern = "aura_?", owner = owner)).map { it.id })
        assertEquals(listOf(b.id), registry.query(InstanceQuery(states = setOf(InstanceState.FINISHED))).map { it.id })
        assertEquals(listOf(c.id), registry.query(InstanceQuery(dimension = nether)).map { it.id })
        assertEquals(listOf(a.id), registry.query(InstanceQuery(tags = setOf("fx", "warm"))).map { it.id })
        assertEquals(3, registry.query(InstanceQuery(limit = 10)).size)
        assertEquals(1, registry.query(InstanceQuery(limit = 1)).size)

        assertEquals(a.id, registry.remove(a.id)?.id)
        assertNull(registry.find(overworld, "aura_a"))
        assertEquals(2, registry.count())
    }

    @Test
    fun `方块谓词按 ID 或标签命中并要求属性全部满足`() {
        val stone = ResourceId.parse("minecraft:stone")
        val log = ResourceId.parse("minecraft:oak_log")
        val logsTag = ResourceId.parse("minecraft:logs")
        val logTags: (ResourceId) -> Boolean = { it == logsTag }
        val noTags: (ResourceId) -> Boolean = { false }

        assertTrue(BlockMatcher.ANY.matches(stone, emptyMap(), noTags))
        assertTrue(BlockMatcher.id(stone).matches(stone, emptyMap(), noTags))
        assertFalse(BlockMatcher.id(stone).matches(log, emptyMap(), noTags))
        assertTrue(BlockMatcher.tag(logsTag).matches(log, emptyMap(), logTags))
        assertFalse(BlockMatcher.tag(logsTag).matches(stone, emptyMap(), noTags))

        val matcher = BlockMatcher(properties = mapOf("axis" to setOf("y")))
        assertTrue(matcher.matches(log, mapOf("axis" to "y"), noTags))
        assertFalse(matcher.matches(log, mapOf("axis" to "x"), noTags))

        val orMatcher = BlockMatcher(ids = setOf(stone), tags = setOf(logsTag))
        assertTrue(orMatcher.matches(stone, emptyMap(), noTags))
        assertTrue(orMatcher.matches(log, emptyMap(), logTags))

        val negated = BlockMatcher(ids = setOf(stone), negate = true)
        assertFalse(negated.matches(stone, emptyMap(), noTags))
        assertTrue(negated.matches(log, emptyMap(), noTags))
        assertFalse(BlockMatcher.id(stone).matches(null, emptyMap(), noTags))
    }

    @Test
    fun `owner 政策映射到明确动作`() {
        assertEquals(OwnerReaction.KEEP, OwnerPolicy.RETAIN.reaction())
        assertEquals(OwnerReaction.STOP_EMITTING, OwnerPolicy.STOP.reaction())
        assertEquals(OwnerReaction.REMOVE, OwnerPolicy.REMOVE.reaction())
        assertEquals(OwnerReaction.RESTART, OwnerPolicy.RESTART.reaction())
    }

    @Test
    fun `锚点局部偏移按朝向旋转`() {
        val frame = Frame(Vec3(10.0, 20.0, 30.0), yawDegrees = 90.0)
        val moved = frame.apply(Vec3(1.0, 0.0, 0.0), local = true)
        assertEquals(10.0, moved.x, 1e-9)
        assertEquals(20.0, moved.y, 1e-9)
        assertEquals(31.0, moved.z, 1e-9)

        val pitched = Frame(Vec3.ZERO, yawDegrees = 0.0, pitchDegrees = 90.0)
        val up = pitched.apply(Vec3(0.0, 0.0, 1.0), local = true)
        assertEquals(0.0, up.x, 1e-9)
        assertEquals(-1.0, up.y, 1e-9)
        assertEquals(0.0, up.z, 1e-9)

        val world = frame.apply(Vec3(1.0, 0.0, 0.0), local = false)
        assertEquals(Vec3(11.0, 20.0, 30.0), world)
    }

    @Test
    fun `成员集合保持插入顺序且增删不影响其他成员`() {
        val set = KeyedMemberSet()
        val members = (0 until 10_000).map { index ->
            MemberRecord("block_$index", params = mapOf("brightness" to index.toDouble()), seed = index.toLong())
        }
        assertNull(set.addAll(members))
        assertEquals(10_000, set.size)

        val generation = set.generation("block_5000")
        assertNotNull(generation)
        val removed = set.remove("block_5000")
        assertNotNull(removed)
        assertEquals(9_999, set.size)
        assertNull(set.get("block_5000"))
        assertEquals("block_4999", set.records()[4_999].key)
        assertEquals("block_5001", set.records()[5_000].key)
        assertFalse(set.isCurrent("block_5000", generation))

        // 同名重建后旧 generation 仍然失效。
        assertNull(set.add(MemberRecord("block_5000", seed = 1)))
        assertFalse(set.isCurrent("block_5000", generation))
        assertTrue(set.isCurrent("block_5000", requireNotNull(set.generation("block_5000"))))
    }

    @Test
    fun `批量新增要么全生效要么全不生效`() {
        val set = KeyedMemberSet()
        assertNull(set.add(MemberRecord("a")))
        assertNotNull(set.addAll(listOf(MemberRecord("b"), MemberRecord("c"), MemberRecord("b"))))
        assertEquals(1, set.size)
        assertNull(set.get("b"))

        // 非法 key 让整批失败。
        assertNotNull(set.addAll(listOf(MemberRecord("ok"), MemberRecord("bad key"))))
        assertEquals(1, set.size)
        assertNull(set.get("ok"))
    }

    @Test
    fun `upsert 只更新目标成员并保留创建信息`() {
        val set = KeyedMemberSet()
        assertNull(set.add(MemberRecord("k", params = mapOf("x" to 1.0), seed = 7, createdAtTick = 3)))
        val updated = set.upsert(MemberRecord("k", params = mapOf("x" to 2.0), seed = 7, createdAtTick = 99))
        assertEquals(2.0, updated.params["x"])
        assertEquals(3, updated.createdAtTick)
        assertEquals(7, updated.seed)
        assertEquals(1, set.size)

        val added = set.upsert(MemberRecord("j"))
        assertEquals("j", added.key)
        assertEquals(2, set.size)
    }

    @Test
    fun `成员差异只报告变化项`() {
        val set = KeyedMemberSet()
        assertNull(set.add(MemberRecord("a", params = mapOf("v" to 1.0))))
        assertNull(set.add(MemberRecord("b")))
        assertNull(set.add(MemberRecord("gone")))
        val diff = diffMembers(set, listOf(
            MemberRecord("a", params = mapOf("v" to 2.0)),
            MemberRecord("b"),
            MemberRecord("new"),
        ))
        assertEquals(listOf("a"), diff.updated.map { it.key })
        assertEquals(listOf("new"), diff.added.map { it.key })
        assertEquals(listOf("gone"), diff.removed)
        assertEquals(1, diff.unchanged)
        assertTrue(diff.changed == 3)
    }

    @Test
    fun `成员键派生与实例种子稳定`() {
        val position = Vec3(1.0, 64.0, -3.5)
        assertEquals("1,64,-3.5", MemberKeys.derive("{x},{y},{z}", position = position))
        assertEquals("m7", MemberKeys.derive("m{index}", index = 7))
        val uuid = UUID.fromString("00000000-0000-0000-0000-000000000001")
        assertEquals(uuid.toString(), MemberKeys.derive("{uuid}", entity = uuid))
        // 派生失败时退回稳定位置键，不产生空 key。
        assertEquals("1,64,-3.5", MemberKeys.derive("", position = position))

        assertEquals(memberSeed("block_1", 42), memberSeed("block_1", 42))
        assertTrue(memberSeed("block_1", 42) != memberSeed("block_2", 42))
        assertTrue(memberSeed("block_1", 42) != memberSeed("block_1", 43))
    }

    @Test
    fun `参数 schema 校验默认值必填值域与类型`() {
        val schema = ParamSchema(listOf(
            ParamSpec("brightness", ParamType.NUMBER, ParamValue.Number(1.0), min = 0.0, max = 2.0),
            ParamSpec("style", ParamType.ENUM, ParamValue.Text("soft"), values = listOf("soft", "hard")),
            ParamSpec("name", ParamType.KEY, required = true),
            ParamSpec("tint", ParamType.COLOR),
        ))
        assertNull(schema.validate())
        assertEquals(2, schema.defaults().size)

        val ok = schema.resolve(mapOf(
            "name" to ParamValue.Text("aura"),
            "brightness" to ParamValue.Number(1.5),
            "tint" to ParamValue.Color(1f, 0f, 0f, 1f),
        ))
        assertTrue(ok.ok)
        assertEquals(1.5, ok.numbers()["brightness"])
        assertEquals(1.0 / 3.0, ok.numbers()["tint"]!!, 1e-9)

        val outOfRange = schema.resolve(mapOf("name" to ParamValue.Text("aura"), "brightness" to ParamValue.Number(3.0)))
        assertFalse(outOfRange.ok)
        assertEquals(RuntimeErrorCode.INVALID_ARGUMENT, outOfRange.errors.first().code)

        val missing = schema.resolve(emptyMap())
        assertFalse(missing.ok)

        val wrongType = schema.resolve(mapOf("name" to ParamValue.Number(1.0)))
        assertFalse(wrongType.ok)

        val unknown = schema.resolve(mapOf("name" to ParamValue.Text("x"), "nope" to ParamValue.Number(1.0)))
        assertFalse(unknown.ok)

        assertNotNull(ParamSchema(listOf(ParamSpec("a"), ParamSpec("a"))).validate())
        assertNotNull(ParamSchema(listOf(ParamSpec("e", ParamType.ENUM))).validate())
        assertNotNull(ParamSchema(listOf(ParamSpec("r", required = true, defaultValue = ParamValue.Number(1.0)))).validate())
    }
}
