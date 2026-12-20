package work.nekow.particledrawing

import io.netty.buffer.Unpooled
import net.minecraft.network.FriendlyByteBuf
import net.minecraft.world.phys.Vec3
import work.nekow.particledrawing.animation.recipe.ParticleComposition
import work.nekow.particledrawing.animation.recipe.ParticleEntityQuery
import work.nekow.particledrawing.animation.recipe.ParticleProbe
import work.nekow.particledrawing.animation.recipe.RecipeCollision
import work.nekow.particledrawing.api.*
import work.nekow.particledrawing.core.network.*
import work.nekow.particledrawing.math.ResourceId
import work.nekow.particledrawing.math.Vec3 as CoreVec3
import java.util.UUID
import kotlin.test.*

class ParticleRecipeCodecTest {
    @Test fun velocityStretchYRoundTripsForInstancedRecipe() {
        val recipe = ParticleRecipe(ParticleSampling.countSequence(1),
            visual = ParticleVisual().velocityStretch(VelocityStretch.Axis.Y, 1.5))
        val original = ParticleRecipePayload(UUID.randomUUID(), RecipeOperation.START, recipe,
            RecipeAnchor(CoreVec3.ZERO), mode = ParticleRecipeMode.INSTANCED)
        val decoded = roundTrip(original)
        val visual = assertNotNull(decoded.recipe).visual
        assertEquals(ParticleRecipeMode.INSTANCED, decoded.mode)
        assertTrue(visual.alignVelocity)
        assertEquals(VelocityStretch.Axis.Y, visual.velocityAxis)
        assertEquals(1.5, visual.stretch)
    }

    @Test fun replacementStartRoundTripsItsTargetOrderAndPredicate() {
        val targets = List(3) { UUID.randomUUID() }
        val recipe = ParticleRecipe(ParticleSampling.countSequence(2), rate = 2, maxAlive = 2, emitUntilTick = 1)
        val original = ParticleRecipePayload(UUID.randomUUID(), RecipeOperation.START_REPLACING,
            recipe, RecipeAnchor(CoreVec3.ZERO), predicate = "seed.pos.y == 2",
            mode = ParticleRecipeMode.INSTANCED, replacementTargets = targets)
        val decoded = roundTrip(original)
        assertEquals(original.id, decoded.id)
        assertEquals(original.operation, decoded.operation)
        assertEquals(original.mode, decoded.mode)
        assertEquals(original.predicate, decoded.predicate)
        assertEquals(targets, decoded.replacementTargets)
        assertEquals(2, decoded.recipe?.seeds?.size)
    }

    @Test fun largeFormulaAndVariableMapsRoundTripInDeclarationOrder() {
        val lets = (0 until 700).associate { i -> "v$i" to if (i == 0) "0" else "v${i - 1}+1" }
        val variables = (0 until 120).associate { i -> "parameter$i" to i.toDouble() }
        val recipe = ParticleRecipe(ParticleSampling.countSequence(1), lets = lets, variables = variables,
            motion = mapOf("pos.x" to "v699"))
        val decoded = assertNotNull(roundTrip(ParticleRecipePayload(UUID.randomUUID(), RecipeOperation.UPDATE, recipe)).recipe)
        assertEquals(lets.entries.toList(), decoded.lets.entries.toList())
        assertEquals(variables.entries.toList(), decoded.variables.entries.toList())
        decoded.validate()
    }

    @Test fun formulaAndVariableCountsMustFitInPayload() {
        for (operation in listOf(RecipeOperation.EDIT, RecipeOperation.VARIABLE)) {
            for (count in listOf(-1, Int.MAX_VALUE)) {
                val buf = FriendlyByteBuf(Unpooled.buffer())
                try {
                    buf.writeUUID(UUID.randomUUID())
                    buf.writeVarInt(operation.ordinal)
                    if (operation == RecipeOperation.EDIT) buf.writeUtf("true")
                    buf.writeVarInt(count)
                    assertFailsWith<IllegalArgumentException> { ParticleRecipePayload.STREAM_CODEC.decode(buf) }
                } finally { buf.release() }
            }
        }
    }

    @Test fun phasedEmitterRecipeRoundTrips() {
        val recipe = ParticleRecipe(
            ParticleSampling.countSequence(3),
            state = linkedMapOf("counter" to 0.0, "second" to 0.0),
            birth = mapOf("counter" to "__pd_init_0.x"),
            motion = mapOf("counter" to "__pd_tick_0", "second" to "counter"),
            phases = ParticleEmitterPhases(
                initLets = mapOf("__pd_init_0" to "vec3(0.25,0.5,0.75)"),
                tickLets = mapOf("__pd_tick_0" to "counter+1"),
                frameLets = mapOf("__pd_frame_0" to "t/1000"),
                frame = mapOf("pos" to "vec3(__pd_frame_0,counter,__pd_init_0.z)"),
            ),
        )
        val payload = ParticleRecipePayload(UUID.randomUUID(), RecipeOperation.START, recipe, RecipeAnchor(Vec3.ZERO))
        val decoded = assertNotNull(roundTrip(payload).recipe)
        assertEquals(recipe.phases, decoded.phases)
        assertEquals(recipe.state.keys.toList(), decoded.state.keys.toList())
        assertEquals(recipe.birth, decoded.birth)
        assertEquals(recipe.motion, decoded.motion)
        decoded.validate()
    }

    @Test fun `大采样序列的三种描述保持常量大小并可索引取样`() {
        val sequences = listOf(
            ParticleSampling.countSequence(Int.MAX_VALUE),
            ParticleSampling.rangeSequence(-1.0, 99_999.0, 0.5),
            ParticleSampling.gridSequence(CoreVec3.ZERO, CoreVec3(99.0, 0.0, 99.0), 1.0),
        )
        for (seeds in sequences) {
            val recipe = ParticleRecipe(seeds, rate = ParticleRecipe.MAX_RATE, maxAlive = Int.MAX_VALUE)
            val payload = ParticleRecipePayload(UUID.randomUUID(), RecipeOperation.START, recipe, RecipeAnchor(Vec3.ZERO))
            val buf = FriendlyByteBuf(Unpooled.buffer())
            try {
                ParticleRecipePayload.STREAM_CODEC.encode(buf, payload)
                assertTrue(buf.readableBytes() < 256)
                val decoded = assertNotNull(ParticleRecipePayload.STREAM_CODEC.decode(buf).recipe)
                assertEquals(0, buf.readableBytes())
                decoded.validate()
                assertEquals(recipe.rate, decoded.rate)
                assertEquals(Int.MAX_VALUE, decoded.maxAlive)
                assertEquals(seeds.size, decoded.seeds.size)
                assertEquals(seeds.last(), decoded.seeds.last())
            } finally { buf.release() }
        }
    }

    @Test fun `光带分组随声明往返并拒绝不完整的分组`() {
        val visual = ParticleVisual().apply { sceneMaterial = ParticleSceneMaterial(0.5f, 5f, 0.8f, 0.2f, 1.5f) }
        val source = ParticleRecipe(ParticleSampling.count(12), visual = visual, strandSamples = 4, strandEdgePairs = true)
        val payload = roundTrip(ParticleRecipePayload(UUID.randomUUID(), RecipeOperation.START, source,
            RecipeAnchor(Vec3.ZERO), burst = true))
        val decoded = assertNotNull(payload.recipe)
        decoded.validate()
        assertTrue(payload.burst)
        assertEquals(4, decoded.strandSamples)
        assertTrue(decoded.strandEdgePairs)
        assertEquals(visual.sceneMaterial, decoded.visual.sceneMaterial)
        assertFailsWith<IllegalArgumentException> { source.copy(strandSamples = 3).validate() }
        assertFailsWith<IllegalArgumentException> { source.copy(strandSamples = 5).validate() }
    }

    @Test fun adaptiveComposeRoundTripsItsNonuniformParametersAndFilteredIndices() {
        val plan = ParticleComposition.parse(
            "{ draw curve vec3(8 * sample.u * sample.u, 0, 0) where (sample.index >= 1) render points max_gap 0.25 }",
        )
        val batch = plan.batches.single()
        val seeds = batch.resolveSeeds { error("Unexpected point set") }
        val recipe = assertNotNull(batch.toRecipe(plan.lifetime, seeds))
        val payload = ParticleRecipePayload(UUID.randomUUID(), RecipeOperation.START, recipe, RecipeAnchor(Vec3.ZERO), burst = true)
        val decoded = assertNotNull(roundTrip(payload).recipe)
        decoded.validate()
        assertEquals(seeds, decoded.seeds)
        assertEquals(recipe.lets, decoded.lets)
        assertEquals(recipe.motion, decoded.motion)
    }

    @Test fun adaptiveEmissionChildrenKeepOriginalMetadataWithoutSendingDiscardedCandidates() {
        val row = DoubleArray(33) { it / 32.0 }
        val source = ProceduralSamples.AdaptiveCopies(List(30_304) { row })
        val mask = ByteArray(ProceduralSamples.Selection.maskSize(source.size))
        val last = source.lastIndex
        mask[last ushr 3] = (1 shl (last and 7)).toByte()
        val sparse = ProceduralSamples.Selection.fromMask(source, source.size, 1, mask)
        assertTrue(sparse.single().face > 1_000_000)
        for (seeds in listOf(ProceduralSamples.AdaptiveCopies(listOf(row)), sparse)) {
            val child = ParticleRecipe(seeds)
            val recipe = ParticleRecipe(ParticleSampling.count(1), emissions = listOf(RecipeEmission(ParticleEvent.BIRTH, child)))
            recipe.validate()
            val buf = FriendlyByteBuf(Unpooled.buffer())
            try {
                val payload = ParticleRecipePayload(UUID.randomUUID(), RecipeOperation.UPDATE, recipe)
                ParticleRecipePayload.STREAM_CODEC.encode(buf, payload)
                assertTrue(buf.readableBytes() < 2_048)
                val decoded = assertNotNull(ParticleRecipePayload.STREAM_CODEC.decode(buf).recipe)
                assertEquals(0, buf.readableBytes())
                decoded.validate()
                assertEquals(seeds, decoded.emissions.single().child.seeds)
            } finally { buf.release() }
        }
    }

    @Test fun largeComposeGeometrySendsOnePositionTableAndPreservesSeedIndices() {
        val batch = ParticleComposition.parse(
            "{ repeat 1024 as row { draw line from 0 0 0 to 2 0 0 render ribbon samples 1024 } }",
        ).batches.single()
        val seeds = assertNotNull(batch.figure).seeds(batch.samples, batch.count) { error("Unexpected point set") }
        val recipe = ParticleRecipe(seeds, rate = batch.count, maxAlive = batch.count, strandSamples = batch.strand,
            lets = batch.lets, motion = batch.outputs)
        val payload = ParticleRecipePayload(UUID.randomUUID(), RecipeOperation.START, recipe, RecipeAnchor(Vec3.ZERO), burst = true)
        val buf = FriendlyByteBuf(Unpooled.buffer())
        try {
            ParticleRecipePayload.STREAM_CODEC.encode(buf, payload)
            assertTrue(buf.readableBytes() < 32 * 1024)
            val decoded = assertNotNull(ParticleRecipePayload.STREAM_CODEC.decode(buf).recipe)
            decoded.validate()
            assertEquals(1_048_576, decoded.seeds.size)
            assertEquals(1024, decoded.strandSamples)
            for (i in listOf(0, 1023, 1024, 65_536, decoded.seeds.lastIndex)) {
                assertEquals(seeds[i], decoded.seeds[i])
                assertEquals(i, decoded.seeds[i].localIndex)
            }
            assertEquals(CoreVec3(2.0, 0.0, 0.0), decoded.seeds[1023].position)
            assertEquals(CoreVec3.ZERO, decoded.seeds[1024].position)
            assertEquals(1.0, decoded.seeds.last().u)
        } finally { buf.release() }
    }

    @Test fun composeWhereSendsBakedIndicesWithTheProceduralGrid() {
        val batch = ParticleComposition.parse(
            "{ repeat 2 as row { draw grid from 0 0 0 to 100000 0 0 step 1 " +
                "where (sample.index == 7 || sample.index == 8 || sample.index == 65536 || sample.index == 100000) render points } }",
        ).batches.single()
        val seeds = batch.resolveSeeds { error("Unexpected point set") }
        val recipe = ParticleRecipe(seeds, rate = seeds.size, maxAlive = seeds.size,
            lets = batch.lets, motion = batch.outputs)
        val payload = ParticleRecipePayload(UUID.randomUUID(), RecipeOperation.START, recipe, RecipeAnchor(Vec3.ZERO), burst = true)
        val buf = FriendlyByteBuf(Unpooled.buffer())
        try {
            ParticleRecipePayload.STREAM_CODEC.encode(buf, payload)
            assertTrue(buf.readableBytes() < 32 * 1024)
            val decoded = assertNotNull(ParticleRecipePayload.STREAM_CODEC.decode(buf).recipe)
            assertEquals(0, buf.readableBytes())
            decoded.validate()
            assertTrue(decoded.seeds is ProceduralSamples.Selection)
            assertEquals(seeds, decoded.seeds)
            assertEquals(listOf(7, 8, 65536, 100000, 100008, 100009, 165537, 200001),
                decoded.seeds.map { it.localIndex })
            assertEquals(1.0, decoded.seeds.last().u)
        } finally { buf.release() }

        val unfiltered = ParticleComposition.parse(
            "{ repeat 2 as row { draw grid from 0 0 0 to 1 0 0 step 1 render points } }",
        ).batches.single().resolveSeeds { error("Unexpected point set") }
        val tiled = assertNotNull(roundTrip(payload.copy(recipe = recipe.copy(seeds = unfiltered, rate = 4, maxAlive = 4))).recipe)
        assertEquals(unfiltered, tiled.seeds)
    }

    @Test fun curveDescriptorAndElapsedTimeRoundTrip() {
        val curve = CurveSampling("vec3(u,t/100,0)", CurveSampling.Adaptive(0.08, 2048), live = true, duration = 200)
        val seeds = ProceduralSamples.Curve(curve)
        val packet = roundTrip(ParticleRecipePayload(UUID.randomUUID(), RecipeOperation.START, ParticleRecipe(seeds),
            RecipeAnchor(Vec3.ZERO), curveElapsed = 199))
        assertEquals(199, packet.curveElapsed)
        val decoded = assertNotNull(packet.recipe)
        decoded.validate()
        assertEquals(curve, (decoded.seeds as ProceduralSamples.Curve).sampling)
        assertEquals(seeds.toList(), decoded.seeds.toList())
        assertFailsWith<IllegalArgumentException> { roundTrip(packet.copy(curveElapsed = 200)) }
    }

    private fun roundTrip(p: ParticleRecipePayload): ParticleRecipePayload {
        val buf = FriendlyByteBuf(Unpooled.buffer())
        try {
            ParticleRecipePayload.STREAM_CODEC.encode(buf, p)
            val result = ParticleRecipePayload.STREAM_CODEC.decode(buf)
            assertEquals(0, buf.readableBytes())
            return result
        } finally { buf.release() }
    }

    @Test fun `完整声明保留图片颜色公式顺序与锚点身份`() {
        val source = ParticleRecipe(listOf(ParticleSeed(Vec3(1.0, 2.0, 3.0), Color.CYAN, 0.7)), rate = 20, interval = 2,
            lifetime = 40, maxAlive = 100, follow = true, variables = linkedMapOf("radius" to 2.0), state = mapOf("phase" to 0.0),
            lets = linkedMapOf("a1" to "radius*2", "a2" to "a1+1"),
            birth = mapOf("pos.x" to "u", "color" to "vec3(u,0.5,1-u)"), motion = mapOf("velocity.x" to "-pos.x*0.1"),
            where = "pos.x>0", kill = "age>30",
            visual = ParticleVisual().texture("particle:minecraft:end_rod").anisoWorld(0.1f, 0.2f).glowing(true).lightLevel(7),
            lifeCurve = ParticleLifeCurve.EMPTY.plus(ParticleCurve.alpha(CurveKey(0f, 1f), CurveKey(40f, 0f))),
            emitFromTick = 12, emitUntilTick = 240, emitterUpdate = mapOf("radius" to "radius + dt"))
        val id = UUID.randomUUID(); val entity = UUID.randomUUID()
        val result = roundTrip(ParticleRecipePayload(id, RecipeOperation.START, source, RecipeAnchor(Vec3.ZERO, entity, 42, Vec3(0.0, 2.0, 0.0), true), true,
            mode = ParticleRecipeMode.INSTANCED))
        val r = assertNotNull(result.recipe)
        r.validate()
        assertEquals(id, result.id); assertTrue(result.burst)
        assertEquals(ParticleRecipeMode.INSTANCED, result.mode)
        assertEquals(source.birth, r.birth)
        assertEquals(source.emitterUpdate, r.emitterUpdate)
        assertEquals(source.seeds, r.seeds); assertEquals(source.motion, r.motion); assertEquals(source.lets.keys.toList(), r.lets.keys.toList())
        assertEquals(40, r.lifetime); assertEquals(2, r.interval); assertTrue(r.follow)
        assertEquals(12, r.emitFromTick); assertEquals(240, r.emitUntilTick)
        assertEquals(entity, result.anchor?.entity); assertEquals(42, result.anchor?.entityId)
        assertEquals("particle:minecraft:end_rod", r.visual.texture)
        assertTrue(r.visual.glowing)
        assertEquals(7, r.visual.lightLevel)
        assertEquals(1, r.lifeCurve?.curves?.size)
    }

    @Test fun `操作类型和筛选修改都独立往返`() {
        val id = UUID.randomUUID()
        for (op in listOf(RecipeOperation.STOP, RecipeOperation.REMOVE)) assertEquals(op, roundTrip(ParticleRecipePayload(id, op)).operation)
        val edit = roundTrip(ParticleRecipePayload(id, RecipeOperation.EDIT, predicate = "age>20", changes = linkedMapOf("velocity.x" to "-pos.x", "velocity.y" to "-pos.y")))
        assertEquals("age>20", edit.predicate); assertEquals(listOf("velocity.x", "velocity.y"), edit.changes.keys.toList())
        assertTrue(roundTrip(ParticleRecipePayload(id, RecipeOperation.EDIT, deleteSelected = true)).deleteSelected)
        val motion = ParticleRecipePayload(id, RecipeOperation.MOTION, predicate = "age>5", changes = mapOf("velocity.y" to "0.5"))
        assertEquals(motion, roundTrip(motion))
        val reset = ParticleRecipePayload(id, RecipeOperation.RESET_MOTION, predicate = "age>5")
        assertEquals(reset, roundTrip(reset))
        val anchor = RecipeAnchor(Vec3(40.0, -58.0, 20.0))
        assertEquals(anchor, roundTrip(ParticleRecipePayload(id, RecipeOperation.ANCHOR, anchor = anchor)).anchor)
    }

    @Test fun `声明超限在分配大列表前拒绝`() {
        val buf = FriendlyByteBuf(Unpooled.buffer())
        try {
            buf.writeUUID(UUID.randomUUID()); buf.writeVarInt(RecipeOperation.START.ordinal); buf.writeVarInt(ParticleRecipe.MAX_SEEDS + 1)
            assertFailsWith<IllegalArgumentException> { ParticleRecipePayload.STREAM_CODEC.decode(buf) }
        } finally { buf.release() }
    }

    @Test fun `变量热更新只发送变量不重发采样点`() {
        val p = ParticleRecipePayload(UUID.randomUUID(), RecipeOperation.VARIABLE, variables = mapOf("radius" to 3.5))
        val buf = FriendlyByteBuf(Unpooled.buffer())
        try {
            ParticleRecipePayload.STREAM_CODEC.encode(buf, p)
            assertTrue(buf.readableBytes() < 64)
        } finally { buf.release() }
        val result = roundTrip(p)
        assertEquals(mapOf("radius" to 3.5), result.variables)
        assertNull(result.recipe)
    }
    @Test fun `碰撞配置随配方往返`() {
        val source = ParticleRecipe(listOf(ParticleSeed(Vec3.ZERO)), collision = RecipeCollision.SOLID, bounce = 0.25, friction = 0.8)
        val result = roundTrip(ParticleRecipePayload(UUID.randomUUID(), RecipeOperation.START, source, RecipeAnchor(Vec3.ZERO)))
        val r = assertNotNull(result.recipe)
        assertEquals(RecipeCollision.SOLID, r.collision)
        assertEquals(0.25, r.bounce, 1e-9)
        assertEquals(0.8, r.friction, 1e-9)
    }

    @Test fun `默认配方保持不碰撞`() {
        val source = ParticleRecipe(listOf(ParticleSeed(Vec3.ZERO)))
        val result = roundTrip(ParticleRecipePayload(UUID.randomUUID(), RecipeOperation.START, source, RecipeAnchor(Vec3.ZERO)))
        val r = assertNotNull(result.recipe)
        assertEquals(RecipeCollision.NONE, r.collision)
    }
    @Test fun `子发射配置随配方往返`() {
        val source = ParticleRecipe(listOf(ParticleSeed(Vec3.ZERO)), subEmit = SubEmit(count = 12, lifetime = 8, speed = 0.3, scale = 0.4))
        val result = roundTrip(ParticleRecipePayload(UUID.randomUUID(), RecipeOperation.START, source, RecipeAnchor(Vec3.ZERO)))
        val sub = assertNotNull(assertNotNull(result.recipe).subEmit)
        assertEquals(12, sub.count)
        assertEquals(8, sub.lifetime)
        assertEquals(0.3, sub.speed, 1e-9)
        assertEquals(0.4, sub.scale, 1e-9)
    }

    @Test fun `没有子发射时往返也是空`() {
        val source = ParticleRecipe(listOf(ParticleSeed(Vec3.ZERO)))
        val result = roundTrip(ParticleRecipePayload(UUID.randomUUID(), RecipeOperation.START, source, RecipeAnchor(Vec3.ZERO)))
        assertEquals(null, assertNotNull(result.recipe).subEmit)
    }

    @Test fun `接触规则与子配方随声明往返`() {
        val seeds = ParticleSampling.count(3).map { it.copy(normal = CoreVec3(0.0, 1.0, 0.0), meshUv = ParticleMeshUv(0.2, 0.65)) }
        val child = ParticleRecipe(seeds, lifetime = 13, birth = mapOf("velocity.y" to "event.normal.y * abs(event.velocity.y)"))
        val rule = RecipeEmission(ParticleEvent.CONTACT, child, ResourceId.parse("minecraft:iron_block"),
            removeParent = true, decalRadius = 0.5, wrapDecal = true,
            stopPropagation = true, surface = RecipeCollision.SOLID)
        val source = ParticleRecipe(
            seeds, collision = RecipeCollision.ALL, collisionHalfSize = 0.5, collisionSteps = 3,
            emissions = listOf(rule), spacing = 1.25, entityQuery = ParticleEntityQuery(6.0, ResourceId.parse("minecraft:bee")),
            neighborRadius = 1.5, probes = listOf(ParticleProbe(
                6.0, RecipeCollision.SOLID, CoreVec3(1.0, 0.0, 0.0), ResourceId.parse("minecraft:iron_block"))),
            simulationRange = 20.0, preserveSimulation = true,
        )
        val payload = roundTrip(ParticleRecipePayload(UUID.randomUUID(), RecipeOperation.START, source, RecipeAnchor(Vec3.ZERO)))
        val recipe = assertNotNull(payload.recipe)
        recipe.validate()
        val decoded = recipe.emissions.single()
        assertEquals(RecipeCollision.ALL, recipe.collision)
        assertEquals(0.5, recipe.collisionHalfSize)
        assertEquals(3, recipe.collisionSteps)
        assertEquals(source.entityQuery, recipe.entityQuery)
        assertEquals(source.neighborRadius, recipe.neighborRadius)
        assertEquals(source.probes, recipe.probes)
        assertEquals(source.simulationRange, recipe.simulationRange)
        assertTrue(recipe.preserveSimulation)
        assertEquals(1.25, recipe.spacing)
        assertEquals(rule.material, decoded.material)
        assertEquals(rule.event, decoded.event)
        assertTrue(decoded.removeParent)
        assertEquals(0.5, decoded.decalRadius)
        assertEquals(RecipeCollision.SOLID, decoded.surface)
        assertTrue(decoded.stopPropagation)
        assertTrue(decoded.wrapDecal)
        assertEquals(child.birth, decoded.child.birth)
        assertEquals(child.seeds, decoded.child.seeds)
    }
}
