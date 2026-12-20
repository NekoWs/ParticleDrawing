package work.nekow.particledrawing.core.network

import net.minecraft.network.FriendlyByteBuf
import net.minecraft.network.codec.StreamCodec
import net.minecraft.network.protocol.common.custom.CustomPacketPayload
import net.minecraft.resources.Identifier
import work.nekow.particledrawing.animation.recipe.ParticleEntityQuery
import work.nekow.particledrawing.animation.recipe.ParticleProbe
import work.nekow.particledrawing.animation.recipe.RecipeCollision
import work.nekow.particledrawing.api.*
import work.nekow.particledrawing.math.ResourceId
import work.nekow.particledrawing.math.Vec3
import work.nekow.particledrawing.platform.toCore
import work.nekow.particledrawing.platform.toMinecraft
import java.util.UUID
import work.nekow.particledrawing.i18n.LocalizedArgumentException
import work.nekow.particledrawing.i18n.requireLocalized
import work.nekow.particledrawing.i18n.translation
import work.nekow.particledrawing.perf.ParticlePerf

/** 命令生成器的声明、锚点更新和现存成员操作。操作码只追加。 */
enum class RecipeOperation { START, UPDATE, ANCHOR, STOP, REMOVE, EDIT, VARIABLE, MOTION, RESET_MOTION, START_REPLACING }

internal const val MAX_REPLACEMENT_TARGETS = 65_536

data class ParticleRecipePayload(
    val id: UUID,
    val operation: RecipeOperation,
    val recipe: ParticleRecipe? = null,
    val anchor: RecipeAnchor? = null,
    val burst: Boolean = false,
    val predicate: String = "true",
    val changes: Map<String, String> = emptyMap(),
    val deleteSelected: Boolean = false,
    val variables: Map<String, Double> = emptyMap(),
    val mode: ParticleRecipeMode = ParticleRecipeMode.STANDARD,
    val curveElapsed: Int = 0,
    val replacementTargets: List<UUID> = emptyList(),
) : CustomPacketPayload {
    override fun type(): CustomPacketPayload.Type<out CustomPacketPayload> = TYPE

    companion object {
        @JvmField val TYPE = CustomPacketPayload.Type<ParticleRecipePayload>(Identifier.fromNamespaceAndPath("particledrawing", "particle_recipe"))
        @JvmField val STREAM_CODEC: StreamCodec<FriendlyByteBuf, ParticleRecipePayload> = object : StreamCodec<FriendlyByteBuf, ParticleRecipePayload> {
            override fun encode(buf: FriendlyByteBuf, p: ParticleRecipePayload) {
                buf.writeUUID(p.id); buf.writeVarInt(p.operation.ordinal)
                when (p.operation) {
                    RecipeOperation.START, RecipeOperation.START_REPLACING -> {
                        val recipe = requireNotNull(p.recipe)
                        RecipeCodec.write(buf, recipe)
                        RecipeCodec.writeAnchor(buf, requireNotNull(p.anchor))
                        buf.writeBoolean(p.burst)
                        buf.writeVarInt(p.mode.ordinal)
                        if (recipe.seeds is ProceduralSamples.Curve) buf.writeVarInt(p.curveElapsed)
                        if (p.operation == RecipeOperation.START_REPLACING) {
                            require(p.replacementTargets.size <= MAX_REPLACEMENT_TARGETS)
                            buf.writeVarInt(p.replacementTargets.size)
                            p.replacementTargets.forEach(buf::writeUUID)
                            buf.writeUtf(p.predicate, ParticleRecipe.MAX_EXPRESSION)
                        }
                    }
                    RecipeOperation.UPDATE -> ParticlePerf.measure(ParticlePerf.DECLARATION_WRITE) { RecipeCodec.write(buf, requireNotNull(p.recipe)) }
                    RecipeOperation.ANCHOR -> RecipeCodec.writeAnchor(buf, requireNotNull(p.anchor))
                    RecipeOperation.EDIT -> { buf.writeUtf(p.predicate, ParticleRecipe.MAX_EXPRESSION); RecipeCodec.writeStrings(buf, p.changes); buf.writeBoolean(p.deleteSelected) }
                    RecipeOperation.MOTION, RecipeOperation.RESET_MOTION -> {
                        buf.writeUtf(p.predicate, ParticleRecipe.MAX_EXPRESSION)
                        if (p.operation == RecipeOperation.MOTION) RecipeCodec.writeStrings(buf, p.changes)
                    }
                    RecipeOperation.VARIABLE -> RecipeCodec.writeNumbers(buf, p.variables)
                    RecipeOperation.STOP, RecipeOperation.REMOVE -> Unit
                }
            }

            override fun decode(buf: FriendlyByteBuf): ParticleRecipePayload {
                val id = buf.readUUID()
                val operation = RecipeOperation.entries.getOrNull(buf.readVarInt()) ?: throw LocalizedArgumentException(translation("error.packet.recipe_operation"))
                return when (operation) {
                    RecipeOperation.START, RecipeOperation.START_REPLACING -> {
                        val recipe = ParticlePerf.measure(ParticlePerf.DECLARATION_READ) { RecipeCodec.read(buf) }
                        val anchor = RecipeCodec.readAnchor(buf)
                        val burst = buf.readBoolean()
                        val mode = ParticleRecipeMode.entries.getOrNull(buf.readVarInt())
                            ?: throw LocalizedArgumentException(translation("error.packet.recipe_operation"))
                        val curve = (recipe.seeds as? ProceduralSamples.Curve)?.sampling
                        val elapsed = if (curve == null) 0 else buf.readVarInt().also {
                            requireLocalized(it in 0 until curve.duration) { translation("error.packet.recipe_size") }
                        }
                        if (operation == RecipeOperation.START_REPLACING) {
                            val count = buf.readVarInt()
                            requireLocalized(count in 0..MAX_REPLACEMENT_TARGETS) { translation("error.packet.recipe_size") }
                            val targets = List(count) { buf.readUUID() }
                            val predicate = buf.readUtf(ParticleRecipe.MAX_EXPRESSION)
                            ParticleRecipePayload(id, operation, recipe, anchor, burst, predicate = predicate, mode = mode,
                                curveElapsed = elapsed, replacementTargets = targets)
                        } else ParticleRecipePayload(id, operation, recipe, anchor, burst, mode = mode, curveElapsed = elapsed)
                    }
                    RecipeOperation.UPDATE -> ParticleRecipePayload(id, operation, recipe = RecipeCodec.read(buf))
                    RecipeOperation.ANCHOR -> ParticleRecipePayload(id, operation, anchor = RecipeCodec.readAnchor(buf))
                    RecipeOperation.EDIT -> ParticleRecipePayload(id, operation, predicate = buf.readUtf(ParticleRecipe.MAX_EXPRESSION), changes = RecipeCodec.readStrings(buf), deleteSelected = buf.readBoolean())
                    RecipeOperation.MOTION, RecipeOperation.RESET_MOTION -> ParticleRecipePayload(
                        id, operation, predicate = buf.readUtf(ParticleRecipe.MAX_EXPRESSION),
                        changes = if (operation == RecipeOperation.MOTION) RecipeCodec.readStrings(buf) else emptyMap(),
                    )
                    RecipeOperation.VARIABLE -> ParticleRecipePayload(id, operation, variables = RecipeCodec.readNumbers(buf))
                    RecipeOperation.STOP, RecipeOperation.REMOVE -> ParticleRecipePayload(id, operation)
                }
            }
        }
    }
}

internal object RecipeCodec {
    fun write(buf: FriendlyByteBuf, r: ParticleRecipe) = writeLevel(buf, r, allowChildren = true)

    private fun writeSeeds(buf: FriendlyByteBuf, seeds: List<ParticleSeed>, allowChildren: Boolean) {
        when (seeds) {
            is ProceduralSamples.Count -> { buf.writeVarInt(COUNT_SEQUENCE); buf.writeVarInt(seeds.size); return }
            is ProceduralSamples.Range -> {
                buf.writeVarInt(RANGE_SEQUENCE)
                buf.writeDouble(seeds.begin); buf.writeDouble(seeds.end); buf.writeDouble(seeds.step)
                return
            }
            is ProceduralSamples.Curve -> {
                val curve = seeds.sampling
                buf.writeVarInt(CURVE_SEQUENCE)
                buf.writeUtf(curve.expression, ParticleRecipe.MAX_EXPRESSION)
                buf.writeBoolean(curve.live)
                buf.writeVarInt(curve.duration)
                buf.writeVarInt(curve.strategy.limit)
                val adaptive = curve.strategy as? CurveSampling.Adaptive
                buf.writeBoolean(adaptive != null)
                adaptive?.let { buf.writeDouble(it.maxGap) }
                return
            }
            is ProceduralSamples.Grid -> {
                buf.writeVarInt(GRID_SEQUENCE)
                StreamCodecs.writeVec(buf, seeds.min); StreamCodecs.writeVec(buf, seeds.max); buf.writeDouble(seeds.step)
                return
            }
            is ProceduralSamples.Selection -> {
                if (!allowChildren && seeds.source is ProceduralSamples.AdaptiveCopies) {
                    writeAdaptiveSubset(buf, seeds)
                    return
                }
                buf.writeVarInt(SELECTION_SEQUENCE)
                writeSeeds(buf, seeds.source, allowChildren)
                buf.writeVarInt(seeds.candidates)
                buf.writeVarInt(seeds.size)
                // An unfiltered/tiled source needs no mask. The bitset bounds even dense
                // selections to one bit per candidate, leaving positions procedural.
                if (seeds.size < seeds.candidates) buf.writeBytes(checkNotNull(seeds.mask()))
                return
            }
            is ProceduralSamples.AdaptiveSubset -> {
                writeAdaptiveSubset(buf, seeds)
                return
            }
            is ProceduralSamples.AdaptiveCopies -> {
                buf.writeVarInt(ADAPTIVE_COPY_SEQUENCE)
                buf.writeVarInt(seeds.size)
                buf.writeVarInt(seeds.parameters.size)
                for (row in seeds.parameters) {
                    buf.writeVarInt(row.size)
                    row.forEach { buf.writeDouble(it) }
                }
                return
            }
            is ProceduralSamples.Geometry -> {
                buf.writeVarInt(GEOMETRY_SEQUENCE)
                buf.writeVarInt(seeds.size)
                buf.writeVarInt(seeds.samples)
                buf.writeVarInt(seeds.points.size)
                seeds.points.forEach { StreamCodecs.writeVec(buf, it) }
                return
            }
        }
        buf.writeVarInt(seeds.size)
        for (seed in seeds) {
            StreamCodecs.writeVec(buf, seed.position)
            buf.writeFloat(seed.color.r); buf.writeFloat(seed.color.g); buf.writeFloat(seed.color.b); buf.writeFloat(seed.color.a)
            buf.writeDouble(seed.u)
            buf.writeBoolean(seed.normal != null)
            seed.normal?.let { StreamCodecs.writeVec(buf, it) }
            buf.writeBoolean(seed.meshUv != null)
            seed.meshUv?.let { uv -> buf.writeDouble(uv.u); buf.writeDouble(uv.v) }
            // 采样元数据按需写入：没有几何来源的样本只多一个 0 字节标志。
            val metadata = (if (seed.localIndex >= 0) 1 else 0) or (if (seed.face >= 0) 2 else 0) or
                (if (seed.boundary != 0) 4 else 0) or (if (seed.area != 0.0) 8 else 0) or
                (if (seed.member >= 0) 16 else 0)
            buf.writeByte(metadata)
            if (metadata and 1 != 0) buf.writeVarInt(seed.localIndex)
            if (metadata and 2 != 0) buf.writeVarInt(seed.face)
            if (metadata and 4 != 0) buf.writeByte(seed.boundary)
            if (metadata and 8 != 0) buf.writeDouble(seed.area)
            if (metadata and 16 != 0) buf.writeVarInt(seed.member)
        }
    }

    private fun writeAdaptiveSubset(buf: FriendlyByteBuf, seeds: List<ParticleSeed>) {
        buf.writeVarInt(ADAPTIVE_SUBSET_SEQUENCE)
        buf.writeVarInt(seeds.size)
        for (seed in seeds) {
            buf.writeDouble(seed.u)
            buf.writeVarInt(seed.localIndex)
            buf.writeVarInt(seed.area.toInt())
            buf.writeVarInt(seed.face)
            buf.writeVarInt(seed.member)
        }
    }

    private fun writeLevel(buf: FriendlyByteBuf, r: ParticleRecipe, allowChildren: Boolean) {
        writeSeeds(buf, r.seeds, allowChildren)
        buf.writeVarInt(r.rate); buf.writeVarInt(r.interval); buf.writeVarInt(r.lifetime); buf.writeVarInt(r.maxAlive)
        buf.writeVarInt(r.emitFromTick); buf.writeVarInt(r.emitUntilTick)
        buf.writeBoolean(r.follow)
        writeNumbers(buf, r.variables); writeNumbers(buf, r.state)
        writeStrings(buf, r.lets); writeStrings(buf, r.birth); writeStrings(buf, r.motion)
        writeStrings(buf, r.emitterUpdate)
        buf.writeBoolean(r.phases != null)
        r.phases?.let {
            writeStrings(buf, it.initLets); writeStrings(buf, it.tickLets)
            writeStrings(buf, it.frameLets); writeStrings(buf, it.frame)
        }
        buf.writeUtf(r.where, ParticleRecipe.MAX_EXPRESSION); buf.writeUtf(r.kill, ParticleRecipe.MAX_EXPRESSION)
        ParticleVisualCodec.write(buf, r.visual)
        buf.writeByte(r.visual.lightLevel or if (r.visual.glowing) 16 else 0)
        ParticleCurveCodec.write(buf, r.lifeCurve)
        buf.writeUtf(r.orbit, ParticleRecipe.MAX_EXPRESSION)
        buf.writeVarInt(r.collision.ordinal)
        buf.writeDouble(r.bounce); buf.writeDouble(r.friction)
        buf.writeBoolean(r.subEmit != null)
        r.subEmit?.let {
            buf.writeVarInt(it.count); buf.writeVarInt(it.lifetime)
            buf.writeDouble(it.speed); buf.writeDouble(it.scale)
        }
        buf.writeDouble(r.spacing)
        buf.writeDouble(r.collisionHalfSize)
        buf.writeVarInt(r.collisionSteps)
        buf.writeDouble(r.entityQuery.radius)
        buf.writeBoolean(r.entityQuery.type != null)
        r.entityQuery.type?.let { buf.writeUtf(it.toString(), MAX_MATERIAL_LENGTH) }
        buf.writeDouble(r.neighborRadius)
        buf.writeDouble(r.simulationRange)
        buf.writeBoolean(r.preserveSimulation)
        buf.writeVarInt(r.strandSamples)
        buf.writeBoolean(r.strandEdgePairs)
        buf.writeVarInt(r.probes.size)
        for (probe in r.probes) {
            buf.writeDouble(probe.range)
            buf.writeVarInt(probe.mode.ordinal)
            buf.writeBoolean(probe.direction != null)
            probe.direction?.let { StreamCodecs.writeVec(buf, it.toMinecraft()) }
            buf.writeBoolean(probe.material != null)
            probe.material?.let { buf.writeUtf(it.toString(), MAX_MATERIAL_LENGTH) }
            StreamCodecs.writeVec(buf, probe.origin.toMinecraft())
            buf.writeDouble(probe.halfSize)
        }
        requireLocalized(allowChildren || r.emissions.isEmpty()) { translation("error.packet.recipe_size") }
        buf.writeVarInt(r.emissions.size)
        for (rule in r.emissions) {
            buf.writeVarInt(rule.event.ordinal)
            buf.writeBoolean(rule.material != null)
            rule.material?.let { buf.writeUtf(it.toString(), MAX_MATERIAL_LENGTH) }
            buf.writeBoolean(rule.once)
            buf.writeBoolean(rule.removeParent)
            buf.writeDouble(rule.decalRadius)
            buf.writeBoolean(rule.wrapDecal)
            buf.writeBoolean(rule.stopPropagation)
            buf.writeVarInt(rule.surface?.ordinal ?: RecipeCollision.NONE.ordinal)
            writeLevel(buf, rule.child, allowChildren = false)
        }
    }

    fun read(buf: FriendlyByteBuf): ParticleRecipe = readLevel(buf, allowChildren = true)

    private fun readSeeds(buf: FriendlyByteBuf, allowChildren: Boolean, selectionSource: Boolean = false): List<ParticleSeed> {
        val kind = buf.readVarInt()
        if (selectionSource) requireLocalized(
            kind == COUNT_SEQUENCE || kind == GRID_SEQUENCE || kind == GEOMETRY_SEQUENCE || kind == ADAPTIVE_COPY_SEQUENCE,
        ) { translation("error.packet.recipe_size") }
        val max = if (allowChildren) ParticleRecipe.MAX_SEEDS else RecipeEmission.MAX_CHILD_SEEDS
        val sequence = when (kind) {
            COUNT_SEQUENCE -> ParticleSampling.countSequence(buf.readVarInt())
            RANGE_SEQUENCE -> ParticleSampling.rangeSequence(buf.readDouble(), buf.readDouble(), buf.readDouble())
            GRID_SEQUENCE -> ParticleSampling.gridSequence(StreamCodecs.readVec(buf).toCore(), StreamCodecs.readVec(buf).toCore(), buf.readDouble())
            CURVE_SEQUENCE -> {
                requireLocalized(allowChildren) { translation("error.packet.recipe_size") }
                val expression = buf.readUtf(ParticleRecipe.MAX_EXPRESSION)
                val live = buf.readBoolean()
                val duration = buf.readVarInt()
                val limit = buf.readVarInt()
                val strategy = if (buf.readBoolean()) CurveSampling.Adaptive(buf.readDouble(), limit)
                    else CurveSampling.Fixed(limit)
                ProceduralSamples.Curve(CurveSampling(expression, strategy, live, duration))
            }
            SELECTION_SEQUENCE -> {
                requireLocalized(allowChildren) { translation("error.packet.recipe_size") }
                val source = readSeeds(buf, allowChildren, selectionSource = true) as ProceduralSamples
                val candidates = count(buf, ParticleRecipe.MAX_RATE)
                val size = count(buf, candidates)
                requireLocalized(size > 0 && candidates % source.size == 0 &&
                    (source !is ProceduralSamples.AdaptiveCopies || candidates == source.size)) {
                    translation("error.packet.recipe_size")
                }
                if (size == candidates) ProceduralSamples.Selection(source, candidates)
                else {
                    val bytes = ProceduralSamples.Selection.maskSize(candidates)
                    requireLocalized(bytes <= buf.readableBytes()) { translation("error.packet.recipe_size") }
                    val mask = ByteArray(bytes)
                    buf.readBytes(mask)
                    ProceduralSamples.Selection.fromMask(source, candidates, size, mask)
                }
            }
            ADAPTIVE_SUBSET_SEQUENCE -> readAdaptiveSubset(buf)
            ADAPTIVE_COPY_SEQUENCE -> {
                val size = count(buf, if (allowChildren) ParticleRecipe.MAX_RATE else max)
                val copies = count(buf, minOf(size / 2, buf.readableBytes() / (1 + 2 * Double.SIZE_BYTES)))
                requireLocalized(copies > 0) { translation("error.packet.recipe_size") }
                var remaining = size
                val parameters = List(copies) { copy ->
                    val rowSize = count(buf, minOf(remaining - 2 * (copies - copy - 1), buf.readableBytes() / Double.SIZE_BYTES))
                    requireLocalized(rowSize >= 2) { translation("error.packet.recipe_size") }
                    remaining -= rowSize
                    val row = DoubleArray(rowSize) { buf.readDouble() }
                    requireLocalized(row.first() == 0.0 && row.last() == 1.0 &&
                        (1 until rowSize).all { row[it - 1] < row[it] }) { translation("error.packet.recipe_size") }
                    row
                }
                requireLocalized(remaining == 0) { translation("error.packet.recipe_size") }
                ProceduralSamples.AdaptiveCopies(parameters)
            }
            GEOMETRY_SEQUENCE -> {
                val size = count(buf, if (allowChildren) ParticleRecipe.MAX_RATE else max)
                val samples = count(buf, size)
                val points = count(buf, minOf(samples, buf.readableBytes() / (3 * Double.SIZE_BYTES)))
                ProceduralSamples.Geometry(List(points) { StreamCodecs.readVec(buf).toCore() }, samples, size)
            }
            else -> null
        }
        if (sequence != null) {
            requireLocalized(allowChildren || sequence.size <= max) { translation("error.packet.recipe_size") }
            return sequence
        }
        // A seed always contains a position, a color, u, and three flags.
        val minSeedBytes = 3 * Double.SIZE_BYTES + 4 * Float.SIZE_BYTES + Double.SIZE_BYTES + 3
        requireLocalized(kind in 0..minOf(max, buf.readableBytes() / minSeedBytes)) { translation("error.packet.recipe_size") }
        return List(kind) {
            val position = StreamCodecs.readVec(buf).toCore()
            val color = Color.of(buf.readFloat(), buf.readFloat(), buf.readFloat(), buf.readFloat())
            val u = buf.readDouble()
            val normal = if (buf.readBoolean()) StreamCodecs.readVec(buf).toCore() else null
            val uv = if (buf.readBoolean()) ParticleMeshUv(buf.readDouble(), buf.readDouble()) else null
            val metadata = buf.readUnsignedByte().toInt()
            val localIndex = if (metadata and 1 != 0) buf.readVarInt() else -1
            val face = if (metadata and 2 != 0) buf.readVarInt() else -1
            val boundary = if (metadata and 4 != 0) buf.readByte().toInt() else 0
            val area = if (metadata and 8 != 0) buf.readDouble() else 0.0
            val member = if (metadata and 16 != 0) buf.readVarInt() else -1
            ParticleSeed(position, color, u, normal, uv, localIndex, face, boundary, area, member)
        }
    }

    private fun readAdaptiveSubset(buf: FriendlyByteBuf): ProceduralSamples.AdaptiveSubset {
        val size = count(buf, minOf(RecipeEmission.MAX_CHILD_SEEDS, buf.readableBytes() / (Double.SIZE_BYTES + 4)))
        requireLocalized(size > 0) { translation("error.packet.recipe_size") }
        var previous = -1
        val seeds = List(size) {
            val u = buf.readDouble()
            val localIndex = count(buf, ParticleRecipe.MAX_RATE - 1)
            val localCount = count(buf, ParticleRecipe.MAX_RATE)
            val ordinal = count(buf, ParticleRecipe.MAX_RATE - 1)
            val copy = count(buf, ParticleRecipe.MAX_RATE / 2 - 1)
            requireLocalized(u in 0.0..1.0 && localCount >= 2 && localIndex < localCount &&
                ordinal > previous && ordinal >= localIndex) { translation("error.packet.recipe_size") }
            previous = ordinal
            ParticleSeed(Vec3.ZERO, u = u, localIndex = localIndex, face = ordinal, area = localCount.toDouble(), member = copy)
        }
        return ProceduralSamples.AdaptiveSubset(seeds)
    }

    private fun readLevel(buf: FriendlyByteBuf, allowChildren: Boolean): ParticleRecipe {
        val seeds = readSeeds(buf, allowChildren)
        val rate = buf.readVarInt()
        val interval = buf.readVarInt()
        val lifetime = buf.readVarInt()
        val maxAlive = buf.readVarInt()
        val emitFromTick = buf.readVarInt()
        val emitUntilTick = buf.readVarInt()
        val follow = buf.readBoolean()
        val variables = readNumbers(buf)
        val state = readNumbers(buf)
        val lets = readStrings(buf)
        val birth = readStrings(buf)
        val motion = readStrings(buf)
        val emitterUpdate = readStrings(buf)
        val phases = if (buf.readBoolean()) {
            ParticleEmitterPhases(readStrings(buf), readStrings(buf), readStrings(buf), readStrings(buf))
        } else null
        val recipe = ParticleRecipe(seeds, rate, interval, lifetime, maxAlive, follow,
            variables, state, lets, birth, motion,
            buf.readUtf(ParticleRecipe.MAX_EXPRESSION), buf.readUtf(ParticleRecipe.MAX_EXPRESSION),
            readVisual(buf), ParticleCurveCodec.read(buf),
            buf.readUtf(ParticleRecipe.MAX_EXPRESSION),
            emitFromTick = emitFromTick, emitUntilTick = emitUntilTick, emitterUpdate = emitterUpdate, phases = phases)
        val modeOrdinal = buf.readVarInt()
        requireLocalized(modeOrdinal in RecipeCollision.entries.indices) { translation("error.packet.recipe_size") }
        val bounce = buf.readDouble()
        val friction = buf.readDouble()
        val subEmit = if (buf.readBoolean()) {
            SubEmit(buf.readVarInt(), buf.readVarInt(), buf.readDouble(), buf.readDouble())
        } else {
            null
        }
        val spacing = buf.readDouble()
        val collisionHalfSize = buf.readDouble()
        val collisionSteps = buf.readVarInt()
        val entityRange = buf.readDouble()
        val entityType = if (buf.readBoolean()) ResourceId.parse(buf.readUtf(MAX_MATERIAL_LENGTH)) else null
        val neighborRadius = buf.readDouble()
        val simulationRange = buf.readDouble()
        val preserveSimulation = buf.readBoolean()
        val strandSamples = count(buf, ParticleRecipe.MAX_RATE)
        val strandEdgePairs = buf.readBoolean()
        val probes = List(count(buf, ParticleRecipe.MAX_PROBES)) {
            val range = buf.readDouble()
            val mode = RecipeCollision.entries[count(buf, RecipeCollision.entries.lastIndex)]
            val direction = if (buf.readBoolean()) StreamCodecs.readVec(buf).toCore() else null
            val material = if (buf.readBoolean()) ResourceId.parse(buf.readUtf(MAX_MATERIAL_LENGTH)) else null
            val origin = StreamCodecs.readVec(buf).toCore()
            val halfSize = buf.readDouble()
            ParticleProbe(range, mode, direction, material, origin, halfSize)
        }
        val maxRules = if (allowChildren) RecipeEmission.MAX_RULES else 0
        val emissions = List(count(buf, maxRules)) {
            val event = ParticleEvent.entries[count(buf, ParticleEvent.entries.lastIndex)]
            val material = if (buf.readBoolean()) ResourceId.parse(buf.readUtf(MAX_MATERIAL_LENGTH)) else null
            val once = buf.readBoolean()
            val removeParent = buf.readBoolean()
            val decalRadius = buf.readDouble()
            val wrapDecal = buf.readBoolean()
            val stopPropagation = buf.readBoolean()
            val surface = RecipeCollision.entries[count(buf, RecipeCollision.entries.lastIndex)]
                .takeUnless { it == RecipeCollision.NONE }
            RecipeEmission(event, readLevel(buf, allowChildren = false), material, once, removeParent,
                decalRadius, wrapDecal, stopPropagation, surface)
        }
        return recipe.copy(
            collision = RecipeCollision.entries[modeOrdinal],
            bounce = bounce,
            friction = friction,
            subEmit = subEmit,
            emissions = emissions,
            spacing = spacing,
            collisionHalfSize = collisionHalfSize,
            collisionSteps = collisionSteps,
            entityQuery = ParticleEntityQuery(entityRange, entityType),
            neighborRadius = neighborRadius,
            simulationRange = simulationRange,
            preserveSimulation = preserveSimulation,
            strandSamples = strandSamples,
            strandEdgePairs = strandEdgePairs,
            probes = probes,
        )
    }

    private fun readVisual(buf: FriendlyByteBuf): ParticleVisual {
        val visual = ParticleVisualCodec.read(buf) ?: ParticleVisual()
        val light = buf.readUnsignedByte().toInt()
        requireLocalized(light in 0..31) { translation("error.packet.recipe_size") }
        return visual.glowing(light and 16 != 0).lightLevel(light and 15)
    }

    fun writeAnchor(buf: FriendlyByteBuf, a: RecipeAnchor) {
        StreamCodecs.writeVec(buf, a.position); buf.writeBoolean(a.entity != null)
        a.entity?.let(buf::writeUUID); buf.writeVarInt(a.entityId)
        StreamCodecs.writeVec(buf, a.offset); buf.writeBoolean(a.local)
    }

    fun readAnchor(buf: FriendlyByteBuf) = RecipeAnchor(StreamCodecs.readVec(buf), if (buf.readBoolean()) buf.readUUID() else null,
        buf.readVarInt(), StreamCodecs.readVec(buf), buf.readBoolean())

    fun writeStrings(buf: FriendlyByteBuf, values: Map<String, String>) {
        buf.writeVarInt(values.size)
        values.forEach { (k, v) -> buf.writeUtf(k, 48); buf.writeUtf(v, ParticleRecipe.MAX_EXPRESSION) }
    }

    fun readStrings(buf: FriendlyByteBuf): Map<String, String> = linkedMapOf<String, String>().apply {
        repeat(mapCount(buf, minEntryBytes = 2)) { val k = buf.readUtf(48); require(k !in this); put(k, buf.readUtf(ParticleRecipe.MAX_EXPRESSION)) }
    }

    fun writeNumbers(buf: FriendlyByteBuf, values: Map<String, Double>) {
        buf.writeVarInt(values.size); values.forEach { (k, v) -> buf.writeUtf(k, 48); buf.writeDouble(v) }
    }

    fun readNumbers(buf: FriendlyByteBuf): Map<String, Double> = linkedMapOf<String, Double>().apply {
        repeat(mapCount(buf, minEntryBytes = 1 + Double.SIZE_BYTES)) { val k = buf.readUtf(48); require(k !in this); put(k, buf.readDouble()) }
    }

    private fun mapCount(buf: FriendlyByteBuf, minEntryBytes: Int): Int {
        val size = buf.readVarInt()
        requireLocalized(size in 0..buf.readableBytes() / minEntryBytes) { translation("error.packet.recipe_size") }
        return size
    }

    private const val MAX_MATERIAL_LENGTH = 256
    private const val COUNT_SEQUENCE = -1
    private const val RANGE_SEQUENCE = -2
    private const val GRID_SEQUENCE = -3
    private const val CURVE_SEQUENCE = -4
    private const val GEOMETRY_SEQUENCE = -5
    private const val SELECTION_SEQUENCE = -6
    private const val ADAPTIVE_COPY_SEQUENCE = -7
    private const val ADAPTIVE_SUBSET_SEQUENCE = -8

    private fun count(buf: FriendlyByteBuf, max: Int) = buf.readVarInt().also { requireLocalized(it in 0..max) { translation("error.packet.recipe_size") } }
}
