package work.nekow.particledrawing.animation.recipe

import work.nekow.particledrawing.animation.script.Reg
import work.nekow.particledrawing.api.ParticleSeed
import work.nekow.particledrawing.math.ResourceId
import work.nekow.particledrawing.math.Vec3
import work.nekow.particledrawing.render.ParticleOutput

internal data class EventInput(
    val position: Vec3,
    val velocity: Vec3,
    val normal: Vec3 = Vec3.ZERO,
    val material: ResourceId? = null,
    val decalRadius: Double = 0.0,
    val wrapDecal: Boolean = false,
    val liquid: Boolean = false,
)

internal enum class RecipeInput(val key: String, val worldField: ParticleWorldField? = null) {
    WORLD_X("world.pos.x"),
    WORLD_Y("world.pos.y"),
    WORLD_Z("world.pos.z"),
    WORLD_LOADED("world.loaded"),
    BLOCK_LIGHT("world.blockLight", ParticleWorldField.BLOCK_LIGHT),
    SKY_LIGHT("world.skyLight", ParticleWorldField.SKY_LIGHT),
    OPEN_SKY("world.openSky", ParticleWorldField.OPEN_SKY),
    IN_SOLID("world.inSolid", ParticleWorldField.SOLID),
    IN_FLUID("world.inFluid", ParticleWorldField.IN_FLUID),
    FLOW_X("world.flow.x", ParticleWorldField.FLUID_FLOW),
    FLOW_Y("world.flow.y", ParticleWorldField.FLUID_FLOW),
    FLOW_Z("world.flow.z", ParticleWorldField.FLUID_FLOW),
    ENTITY_NEAR("nearestEntity.exists", ParticleWorldField.NEAREST_ENTITY),
    ENTITY_X("nearestEntity.offset.x", ParticleWorldField.NEAREST_ENTITY),
    ENTITY_Y("nearestEntity.offset.y", ParticleWorldField.NEAREST_ENTITY),
    ENTITY_Z("nearestEntity.offset.z", ParticleWorldField.NEAREST_ENTITY),
    FIELD_AX("field.acceleration.x", ParticleWorldField.FORCE_FIELD),
    FIELD_AY("field.acceleration.y", ParticleWorldField.FORCE_FIELD),
    FIELD_AZ("field.acceleration.z", ParticleWorldField.FORCE_FIELD),
    NEIGHBOR_COUNT("neighbor.count"),
    NEIGHBOR_X("neighbor.offset.x"),
    NEIGHBOR_Y("neighbor.offset.y"),
    NEIGHBOR_Z("neighbor.offset.z"),
    NEIGHBOR_VX("neighbor.velocity.x"),
    NEIGHBOR_VY("neighbor.velocity.y"),
    NEIGHBOR_VZ("neighbor.velocity.z"),

    SURFACE_NX("sample.normal.x"),
    SURFACE_NY("sample.normal.y"),
    SURFACE_NZ("sample.normal.z"),
    SURFACE_HAS_UV("sample.hasUv"),
    SURFACE_TEX_U("sample.uv.u"),
    SURFACE_TEX_V("sample.uv.v"),
    SAMPLE_INDEX("sample.index"),
    SAMPLE_FACE("sample.face"),
    SAMPLE_EDGE("sample.edge"),
    SAMPLE_CORNER("sample.corner"),
    SAMPLE_AREA("sample.area"),
    SAMPLE_MEMBER("sample.member"),
    SAMPLE_HAS_NORMAL("sample.hasNormal"),
    EVENT_X("event.pos.x"),
    EVENT_Y("event.pos.y"),
    EVENT_Z("event.pos.z"),
    EVENT_NX("event.normal.x"),
    EVENT_NY("event.normal.y"),
    EVENT_NZ("event.normal.z"),
    EVENT_VX("event.velocity.x"),
    EVENT_VY("event.velocity.y"),
    EVENT_VZ("event.velocity.z");

    val readsNeighbors: Boolean get() = ordinal in NEIGHBOR_COUNT.ordinal..NEIGHBOR_VZ.ordinal

    val needsWorld: Boolean get() = worldField != null || this == WORLD_LOADED
    val readsPosition: Boolean get() = ordinal <= WORLD_Z.ordinal || needsWorld || readsNeighbors

    fun read(
        position: Vec3, sample: ParticleWorldSample, event: EventInput?, seed: ParticleSeed, neighbors: ParticleNeighbors.Sample,
    ): Double = when (this) {
        WORLD_X -> position.x
        WORLD_Y -> position.y
        WORLD_Z -> position.z
        WORLD_LOADED -> sample.loaded.numeric()
        BLOCK_LIGHT -> sample.blockLight.toDouble()
        SKY_LIGHT -> sample.skyLight.toDouble()
        OPEN_SKY -> sample.openSky.numeric()
        IN_SOLID -> sample.solid.numeric()
        IN_FLUID -> sample.inFluid.numeric()
        FLOW_X -> sample.fluidFlow.x
        FLOW_Y -> sample.fluidFlow.y
        FLOW_Z -> sample.fluidFlow.z
        ENTITY_NEAR -> (sample.nearestEntity != null).numeric()
        ENTITY_X -> sample.nearestEntity?.x ?: 0.0
        ENTITY_Y -> sample.nearestEntity?.y ?: 0.0
        ENTITY_Z -> sample.nearestEntity?.z ?: 0.0
        FIELD_AX -> sample.fieldAcceleration.x
        FIELD_AY -> sample.fieldAcceleration.y
        FIELD_AZ -> sample.fieldAcceleration.z
        NEIGHBOR_COUNT -> neighbors.count.toDouble()
        NEIGHBOR_X -> neighbors.offset.x
        NEIGHBOR_Y -> neighbors.offset.y
        NEIGHBOR_Z -> neighbors.offset.z
        NEIGHBOR_VX -> neighbors.velocity.x
        NEIGHBOR_VY -> neighbors.velocity.y
        NEIGHBOR_VZ -> neighbors.velocity.z

        SURFACE_NX -> seed.normal?.x ?: 0.0
        SURFACE_NY -> seed.normal?.y ?: 0.0
        SURFACE_NZ -> seed.normal?.z ?: 0.0
        SURFACE_HAS_UV -> (seed.meshUv != null).numeric()
        SURFACE_TEX_U -> seed.meshUv?.u ?: 0.0
        SURFACE_TEX_V -> seed.meshUv?.v ?: 0.0
        SAMPLE_INDEX -> seed.localIndex.toDouble()
        SAMPLE_FACE -> seed.face.toDouble()
        SAMPLE_EDGE -> (seed.boundary and 1 != 0).numeric()
        SAMPLE_CORNER -> (seed.boundary and 2 != 0).numeric()
        SAMPLE_AREA -> seed.area
        SAMPLE_MEMBER -> seed.member.toDouble()
        SAMPLE_HAS_NORMAL -> (seed.normal != null).numeric()
        EVENT_X -> event?.position?.x ?: 0.0
        EVENT_Y -> event?.position?.y ?: 0.0
        EVENT_Z -> event?.position?.z ?: 0.0
        EVENT_NX -> event?.normal?.x ?: 0.0
        EVENT_NY -> event?.normal?.y ?: 0.0
        EVENT_NZ -> event?.normal?.z ?: 0.0
        EVENT_VX -> event?.velocity?.x ?: 0.0
        EVENT_VY -> event?.velocity?.y ?: 0.0
        EVENT_VZ -> event?.velocity?.z ?: 0.0
    }

    private fun Boolean.numeric() = if (this) 1.0 else 0.0

    companion object {
        val byKey = entries.associateBy(RecipeInput::key)
    }
}

internal class RecipeInputReader(
    expressions: RecipeExpressions,
    private val world: ParticleWorld?,
    private val entities: ParticleEntityQuery,
    probes: List<ParticleProbe>,
) {
    private val inputs = expressions.externalInputs.map { it to expressions.slots.slot(it.key) }
    private val fields = inputs.mapNotNull { (input, _) -> input.worldField }.toSet()
    val readsEntities = ParticleWorldField.NEAREST_ENTITY in fields
    private val needsWorld = inputs.any { (input, _) -> input.needsWorld }
    val readsNeighbors = inputs.any { (input, _) -> input.readsNeighbors }
    private val countOnly = inputs.none { (input, _) -> input.readsNeighbors && input != RecipeInput.NEIGHBOR_COUNT }
    private val readsPosition = probes.isNotEmpty() || inputs.any { (input, _) -> input.readsPosition }
    private val hasInputs = probes.isNotEmpty() || inputs.isNotEmpty()
    private val unavailable = ParticleWorldSample()

    /** 单次探测的结果缓冲：逐粒子遍历复用，避免每组每刻新建数组。 */
    private val probeResult = DoubleArray(PROBE_INPUTS)

    /** 每组探测的输入键与槽位；没有声明探测时为空，热路径多一次空列表遍历。 */
    private val probes = probes.mapIndexed { index, spec ->
        val offset = index * PROBE_INPUTS
        ProbeReader(
            spec,
            expressions.probeKeys.subList(offset, offset + PROBE_INPUTS).toTypedArray(),
            IntArray(PROBE_INPUTS) { i -> expressions.slots.slot(expressions.probeKeys[offset + i]) },
        )
    }

    fun prepare(particle: RecipeRuntime.Particle, frame: RecipeFrame?, neighbors: ParticleNeighbors? = null) =
        sample(particle, frame, neighbors) { _, slot, value -> particle.regs[slot] = value }

    fun readInto(
        particle: RecipeRuntime.Particle, frame: RecipeFrame?, neighbors: ParticleNeighbors?, into: MutableMap<String, Double>,
    ) = sample(particle, frame, neighbors) { key, _, value -> into[key] = value }

    private inline fun sample(
        particle: RecipeRuntime.Particle, frame: RecipeFrame?, neighbors: ParticleNeighbors?,
        store: (String, Int, Double) -> Unit,
    ) {
        if (!hasInputs) return
        val position = if (readsPosition && frame != null) frame.position(particle.x, particle.y, particle.z) else Vec3.ZERO
        val availableFrame = frame?.takeIf { ParticleOutput.position(position) }
        if (inputs.isNotEmpty()) {
            val sample = if (needsWorld && availableFrame != null) world?.sample(position, fields, entities) ?: unavailable else unavailable
            val nearby = if (readsNeighbors && availableFrame != null) neighbors?.at(particle, position, countOnly) ?: ParticleNeighbors.EMPTY
                else ParticleNeighbors.EMPTY
            for ((input, slot) in inputs) {
                store(input.key, slot, input.read(position, sample, particle.event, particle.seed, nearby))
            }
        }
        if (probes.isNotEmpty()) {
            val velocity = Vec3(particle.regs[Reg.VX], particle.regs[Reg.VY], particle.regs[Reg.VZ])
            for (probe in probes) {
                probe.readInto(world, availableFrame?.takeIf { ParticleOutput.position(velocity) }, position, velocity, probeResult)
                for (i in 0 until PROBE_INPUTS) store(probe.keys[i], probe.slots[i], probeResult[i])
            }
        }
    }

    fun copyInputs(particle: RecipeRuntime.Particle, into: MutableMap<String, Double>) {
        for ((input, slot) in inputs) into[input.key] = particle.regs[slot]
    }

    companion object {
        /** 每组探测暴露的输入数量：hit、matches、distance、法线三轴、命中点三轴。 */
        const val PROBE_INPUTS = 9
    }
}

/** 一组探测的结果：命中、材质匹配、距离、法线三轴、命中点三轴。 */
private class ProbeReader(
    private val spec: ParticleProbe,
    val keys: Array<String>,
    val slots: IntArray,
) {
    fun readInto(
        world: ParticleWorld?, frame: RecipeFrame?, position: Vec3, velocity: Vec3, out: DoubleArray,
    ) {
        val reading = spec.read(world, frame, position, velocity)
        val hit = reading.hit
        out[0] = if (hit != null) 1.0 else 0.0
        out[1] = if (reading.matches) 1.0 else 0.0
        out[2] = reading.distance
        out[3] = hit?.normal?.x ?: 0.0
        out[4] = hit?.normal?.y ?: 0.0
        out[5] = hit?.normal?.z ?: 0.0
        out[6] = hit?.position?.x ?: 0.0
        out[7] = hit?.position?.y ?: 0.0
        out[8] = hit?.position?.z ?: 0.0
    }
}
