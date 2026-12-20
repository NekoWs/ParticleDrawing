package work.nekow.particledrawing.core.client

import it.unimi.dsi.fastutil.objects.Object2IntOpenHashMap
import net.minecraft.client.Minecraft
import net.minecraft.client.multiplayer.ClientLevel
import net.minecraft.util.Mth
import work.nekow.particledrawing.animation.emitter.DistanceAdvance
import work.nekow.particledrawing.animation.emitter.EmitterSampling
import work.nekow.particledrawing.animation.emitter.TimeAdvance
import work.nekow.particledrawing.api.Anchor
import work.nekow.particledrawing.api.EmitMode
import work.nekow.particledrawing.core.network.EmitterParams
import work.nekow.particledrawing.core.network.EmitterLimit
import work.nekow.particledrawing.core.network.EmitterSpawnPayload
import work.nekow.particledrawing.core.network.EmitterUpdatePayload
import work.nekow.particledrawing.platform.toCore
import java.util.UUID
import kotlin.math.sqrt

/** 停发只移走发射器。尾粒子保留计数器，直到引擎真正回收，包括曲线的零末帧。 */
internal class EmitterPopulation(
    private val shared: Shared?,
    private val onEmpty: (EmitterPopulation) -> Unit = {},
) {
    class Shared(val limit: EmitterLimit) {
        var alive = 0
    }

    private var alive = 0
    val hasAlive: Boolean get() = alive > 0

    fun available(maxAlive: Int): Int {
        val local = (maxAlive - alive).coerceAtLeast(0)
        return if (shared == null) local else minOf(local, shared.limit.maxParticles - shared.alive)
    }

    fun attach(particle: RenderParticle) {
        check(particle.emitterPopulation == null && available(Int.MAX_VALUE) > 0)
        particle.emitterPopulation = this
        alive++
        if (shared != null) shared.alive++
    }

    fun detach(particle: RenderParticle) {
        check(particle.emitterPopulation === this)
        particle.emitterPopulation = null
        alive--
        if (shared != null) shared.alive--
        if (alive == 0) onEmpty(this)
    }
}

/** 只保存仍有尾粒子的已停发发射器；回到视距后复用原计数器。 */
internal class EmitterTailPopulations {
    private val stopped = HashMap<UUID, EmitterPopulation>()

    fun resume(id: UUID, shared: EmitterPopulation.Shared?): EmitterPopulation =
        stopped.remove(id) ?: EmitterPopulation(shared) { population -> stopped.remove(id, population) }

    fun stop(id: UUID, population: EmitterPopulation) {
        if (population.hasAlive) stopped[id] = population
    }

    fun clear() = stopped.clear()
}

// 客户端发射器运行时：服务端声明一次锚点、口径与粒子外观，之后由这里按渲染帧推进里程/时间并就地生成粒子，
// 锚点位置取相邻两个服务器样本的插值。
internal object ClientEmitterManager {

    /** 单帧距离采样上限，限制锚点瞬移时的临时缓冲区。 */
    private const val MAX_DISTANCE_EMISSIONS_PER_FRAME = 4096

    private class Active(
        val id: UUID,
        val seed: Long,
        var params: EmitterParams,
        var visual: ResolvedVisual,
        var anchor: Anchor,
        val population: EmitterPopulation,
    ) {
        var distance: DistanceAdvance? = null
        var time: TimeAdvance? = null

        /** 移动锚点的相邻样本；Fixed / Entity 锚点不用。 */
        val samples = MovableAnchorSamples()

        /** 上一帧的锚点位置，即里程口径的段起点。 */
        var hasLastPos = false
        var lastPos = DoubleArray(3)

        /** 上一帧的运动方向，时间口径的抖动平面用它。 */
        var dirX = 0.0
        var dirY = 0.0
        var dirZ = 1.0
        var velocity = params.velocity.toCore()

        /** 已发射的颗数，逐颗抖动的确定性哈希用它。 */
        var emissionIndex: Long = 0L
    }

    // 生命周期消息已排入客户端线程。UUID 索引只在消息入口使用。
    private val emitters = ArrayList<Active>()
    private val populations = HashMap<String, EmitterPopulation.Shared>()
    private val localPopulations = HashMap<String, EmitterPopulation.Shared>()
    private val tails = EmitterTailPopulations()
    private val emitterSlots = Object2IntOpenHashMap<UUID>().apply { defaultReturnValue(-1) }
    private var anchorPosition = DoubleArray(3)
    private val offset = DoubleArray(3)
    private val distancePoints by lazy { DoubleArray(MAX_DISTANCE_EMISSIONS_PER_FRAME * 3) }
    private val frameClock = EmitterFrameClock()

    fun spawn(payload: EmitterSpawnPayload, local: Boolean = false) {
        val p = payload.params
        val slot = emitterSlots.getInt(payload.emitterId)
        val shared = payload.limit?.let { limit ->
            (if (local) localPopulations else populations).getOrPut(limit.namespace) { EmitterPopulation.Shared(limit) }
        }
        val active = Active(
            payload.emitterId,
            EmitterSampling.seedOf(payload.emitterId),
            p,
            ResolvedVisual.of(p.visual, p.scale),
            payload.anchor,
            if (slot >= 0) emitters[slot].population else tails.resume(payload.emitterId, shared),
        )
        (payload.anchor as? Anchor.Movable)?.let {
            active.samples.onSample(it.pos, System.nanoTime())
        }
        if (slot >= 0) {
            emitters[slot] = active
        } else {
            emitterSlots.put(active.id, emitters.size)
            emitters.add(active)
        }
    }

    /** 运行期变更：只应用载荷里带了的段（锚点 / 口径 / 整份静态参数）。 */
    fun update(payload: EmitterUpdatePayload) {
        val slot = emitterSlots.getInt(payload.emitterId)
        if (slot < 0) return
        val active = emitters[slot]
        val now = System.nanoTime()

        payload.anchor?.let { anchor ->
            active.anchor = anchor
            if (anchor is Anchor.Movable) {
                if (active.samples.onSample(anchor.pos, now) && active.params.mode == EmitMode.DISTANCE) {
                    active.hasLastPos = false
                    active.distance = null
                }
            }
        }

        payload.cadence?.let { c ->
            val old = active.params
            if (old.mode != c.mode || old.spacing != c.spacing || old.intervalMs != c.intervalMs) {
                active.params = old.copy(mode = c.mode, spacing = c.spacing, intervalMs = c.intervalMs)
                // 口径变了推进器重建，攒了一半的里程/时间不再沿用
                active.distance = null
                active.time = null
            }
        }

        payload.params?.let { p ->
            val cadenceChanged = p.mode != active.params.mode || p.spacing != active.params.spacing || p.intervalMs != active.params.intervalMs
            active.params = p
            active.velocity = p.velocity.toCore()
            active.visual = ResolvedVisual.of(p.visual, p.scale)
            if (cadenceChanged) {
                active.distance = null
                active.time = null
            }
        }
    }

    fun stop(emitterId: UUID) {
        val slot = emitterSlots.removeInt(emitterId)
        if (slot < 0) return
        tails.stop(emitterId, emitters[slot].population)
        val last = emitters.removeAt(emitters.lastIndex)
        if (slot < emitters.size) {
            emitters[slot] = last
            emitterSlots.put(last.id, slot)
        }
    }

    /** 维度卸载 / 断线：全部清掉；已生成的粒子由粒子引擎自己走完寿命。 */
    fun clearAll() {
        emitters.clear()
        populations.clear()
        localPopulations.clear()
        tails.clear()
        emitterSlots.clear()
        frameClock.reset()
    }

    /**
     * 每渲染帧推进一次，由 `ParticleRenderHandler.onRenderFrame` 调用。
     * 暂停时不推进：单人 Esc 暂停时世界不走，尾迹也不该继续长。
     */
    fun frameTick(partialTick: Float) {
        if (emitters.isEmpty()) {
            frameClock.reset()
            return
        }
        val mc = Minecraft.getInstance()
        if (mc.isPaused) {
            frameClock.reset()
            return
        }
        val level = mc.level ?: return
        val engine = ClientParticleEngine.instance() ?: return

        val now = System.nanoTime()
        val deltaMs = frameClock.advance(now)

        for (slot in emitters.indices) emitFrame(emitters[slot], engine, level, partialTick, deltaMs, now)
    }

    private fun emitFrame(active: Active, engine: ClientParticleEngine, level: ClientLevel,
                          partialTick: Float, deltaMs: Double, now: Long) {
        val pos = anchorPosition
        if (!resolveAnchor(active, level, partialTick, now, pos)) return
        val prev = active.lastPos
        active.lastPos = pos
        anchorPosition = prev
        if (!active.hasLastPos) {
            active.hasLastPos = true
            return
        }

        val available = active.population.available(active.params.maxAlive)
        updateDirection(active, pos, prev)
        if (active.params.mode == EmitMode.DISTANCE) {
            val advance = active.distance
                ?: DistanceAdvance(active.params.spacing).also { active.distance = it }
            val limit = minOf(MAX_DISTANCE_EMISSIONS_PER_FRAME, available)
            val points = distancePoints
            val count = advance.advanceInto(prev, pos, points, limit)
            for (i in 0 until count) {
                val at = i * 3
                emitOne(active, engine, points[at], points[at + 1], points[at + 2], partialTick)
            }
        } else {
            val advance = active.time
                ?: TimeAdvance(active.params.intervalMs.toDouble(), Int.MAX_VALUE).also { active.time = it }
            val count = minOf(advance.advance(deltaMs), available)
            for (i in 0 until count) emitOne(active, engine, pos[0], pos[1], pos[2], partialTick)
        }
    }

    /** 本帧的运动方向：优先用锚点这一帧的位移，位移退化时沿用上一帧，原地发射也要有稳定的抖动平面。 */
    private fun updateDirection(active: Active, pos: DoubleArray, prev: DoubleArray) {
        val x = pos[0] - prev[0]
        val y = pos[1] - prev[1]
        val z = pos[2] - prev[2]
        val lengthSq = x * x + y * y + z * z
        if (!(lengthSq > 1e-10)) return
        val length = sqrt(lengthSq)
        active.dirX = x / length
        active.dirY = y / length
        active.dirZ = z / length
    }

    /**
     * 锚点本帧的位置：
     * - Fixed 恒定；
     * - Entity 取实体的插值位置，实体不在场返回 null，这一帧不推进；
     * - Movable 用相邻两个服务器样本插值，瞬移与断流的语义见 [MovableAnchorSamples]。
     */
    private fun resolveAnchor(active: Active, level: ClientLevel, partialTick: Float, now: Long, out: DoubleArray): Boolean {
        when (val anchor = active.anchor) {
            is Anchor.Fixed -> {
                out[0] = anchor.pos.x; out[1] = anchor.pos.y; out[2] = anchor.pos.z
            }
            is Anchor.Entity -> {
                val entity = level.getEntity(anchor.entityId) ?: return false
                val f = partialTick.toDouble()
                out[0] = Mth.lerp(f, entity.xo, entity.x) + anchor.offset.x
                out[1] = Mth.lerp(f, entity.yo, entity.y) + anchor.offset.y
                out[2] = Mth.lerp(f, entity.zo, entity.z) + anchor.offset.z
            }
            is Anchor.Movable -> return active.samples.resolveInto(partialTick, now, out)
        }
        return true
    }

    private fun emitOne(
        active: Active,
        engine: ClientParticleEngine,
        x: Double,
        y: Double,
        z: Double,
        partialTick: Float,
    ) {
        val p = active.params

        val index = active.emissionIndex++
        EmitterSampling.offsetInto(active.seed, index, active.dirX, active.dirY, active.dirZ, p.jitter, p.offsetAlong, offset)
        val ox = offset[0]; val oy = offset[1]; val oz = offset[2]
        val moved = ox * ox + oy * oy + oz * oz != 0.0

        engine.spawnLocalEmitterParticle(
            if (moved) x + ox else x, if (moved) y + oy else y, if (moved) z + oz else z,
            active.velocity, p.r, p.g, p.b, p.a, p.scale, p.lifetimeTicks,
            p.glowing, p.lightLevel, active.visual, p.lifeCurve, partialTick, active.population,
        )
    }
}

/** 帧时钟：暂停/停发时重置，长卡顿最多补偿 250ms。 */
internal class EmitterFrameClock {
    private var lastFrameNanos = 0L

    fun advance(nowNanos: Long): Double {
        val previous = lastFrameNanos
        lastFrameNanos = nowNanos
        return if (previous == 0L) 0.0 else ((nowNanos - previous) / 1_000_000.0).coerceIn(0.0, 250.0)
    }

    fun reset() {
        lastFrameNanos = 0L
    }
}
