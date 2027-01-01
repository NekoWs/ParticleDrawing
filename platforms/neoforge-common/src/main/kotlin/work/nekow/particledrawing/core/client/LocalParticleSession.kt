package work.nekow.particledrawing.core.client

import net.minecraft.world.level.Level
import net.minecraft.world.phys.Vec3
import work.nekow.particledrawing.api.Anchor
import work.nekow.particledrawing.api.Color
import work.nekow.particledrawing.api.EmitMode
import work.nekow.particledrawing.api.LocalParticleWorld
import work.nekow.particledrawing.api.ParticleActions
import work.nekow.particledrawing.api.ParticleLifeCurve
import work.nekow.particledrawing.api.ParticleSpawnSpec
import work.nekow.particledrawing.api.ParticleVisual
import work.nekow.particledrawing.api.ExitChannels
import work.nekow.particledrawing.core.easing.EasingType
import work.nekow.particledrawing.core.network.EmitterLimit
import work.nekow.particledrawing.core.network.EmitterParams
import work.nekow.particledrawing.core.network.EmitterSpawnPayload
import work.nekow.particledrawing.core.network.EmitterUpdatePayload
import work.nekow.particledrawing.core.network.LightShapePart
import work.nekow.particledrawing.core.server.NamespaceBudget
import work.nekow.particledrawing.core.server.ParticleData
import work.nekow.particledrawing.core.server.ParticleStore
import work.nekow.particledrawing.core.server.ParticleTasks
import work.nekow.particledrawing.core.server.ProgramCompletions
import work.nekow.particledrawing.i18n.checkLocalized
import work.nekow.particledrawing.i18n.requireLocalized
import work.nekow.particledrawing.i18n.translation
import work.nekow.particledrawing.light.LightShape
import work.nekow.particledrawing.util.ParticleUtils
import java.util.UUID

/** 当前客户端关卡的绘制状态。渲染、运动、程序和发射器沿用接收远端效果的同一套实现。 */
internal class LocalParticleSession private constructor(
    val world: Level, private val engine: ClientParticleEngine,
) : ParticleActions {
    private val dimension = ParticleUtils.dimensionUUID(world)
    override val tasks = ParticleTasks()
    override val gameTime get() = tasks.currentTick()
    override val store = ParticleStore(tasks, ::isShrinking) {
        // 总容量中还包括网络粒子、配方、发射器和脱离的尾迹。
        engine.unusedCapacity()
    }

    override val completions = ProgramCompletions(tasks) { id, _ ->
        if (!isShrinking(id)) destroyGroup(id)
    }
    private val emitters = hashMapOf<UUID, NamespaceBudget?>()
    private val exits = hashMapOf<UUID, Exit>()
    private class Exit(val shrink: Boolean, val onEnd: (() -> Unit)?)
    private val watches = engine.createLocalExitWatches { id, _ -> exits.remove(id)?.onEnd?.invoke() }
    private var version = 0

    fun requireActive() {
        LocalParticleWorld.requireCurrent(world)
        checkLocalized(this === active) { translation("error.manager.unloaded") }
    }

    override fun entityId(uuid: UUID) = ClientAnimationProgramManager.findEntity(uuid)?.id

    override fun spawn(
        budget: NamespaceBudget?, id: UUID, position: Vec3, color: Color, scale: Float, lifetime: Int,
        groupId: UUID?, glowing: Boolean, lightLevel: Int, offset: Vec3?, visual: ParticleVisual?,
        curve: ParticleLifeCurve?, prev: Vec3?,
    ): ParticleData? {
        val group = store.pendingGroups[id] ?: groupId
        if (group != null) store.requireOwner(group, budget)
        if (budget?.available == 0) {
            store.cancelPending(id)
            return null
        }
        val data = ParticleData.create(id, position, color, scale, lifetime, group, glowing, lightLevel, offset, visual, curve)
        if (!engine.spawnManaged(data, prev)) {
            store.cancelPending(id)
            return null
        }
        store.pendingGroups.remove(id)
        store.add(data, budget)
        if (group != null) ClientAnimationProgramManager.onParticleSpawned(group, id, this)
        return data
    }

    override fun spawnAll(budget: NamespaceBudget?, specs: List<ParticleSpawnSpec>): List<ParticleData?> {
        val capacity = store.availableDrawCapacity(null, budget).coerceAtLeast(0)
        val created = ArrayList<ParticleData?>(specs.size)
        try {
            for (spec in specs) {
                // 与服务端一样，超出可用容量的规格只返回拒绝结果，不再展开寿命曲线。
                if (created.size >= capacity) {
                    if (budget?.available != 0) engine.noteRenderCapDrop()
                    created.add(null)
                    continue
                }
                created.add(spawn(budget, UUID.randomUUID(), spec.position, spec.color, spec.scale, spec.lifetime, null,
                    spec.glowing, spec.lightLevel, null, spec.resolvedVisual(), spec.resolvedLifeCurve(), spec.prev))
            }
        } catch (failure: Exception) {
            // 本地逐条在引擎落地。未能返回句柄时走正常回收路径，同时释放桥接和预算。
            for (data in created) if (data != null) remove(data.id)
            throw failure
        }
        return created
    }

    override fun update(data: ParticleData, duration: Int, easing: EasingType, position: Vec3?, color: Color?, scale: Float?) {
        if (position != null) data.takePosition(position)
        if (color != null) data.setColor(color)
        if (scale != null) data.setScale(scale)
        val p = data.position()
        val c = data.color()
        engine.updateParticle(data.id, p.x, p.y, p.z, c.r, c.g, c.b, c.a, data.scale(),
            position != null, color != null, scale != null, duration, easing)
    }

    private fun ParticleData.takePosition(position: Vec3) {
        setVelocity(Vec3.ZERO)
        setAcceleration(Vec3.ZERO, 0)
        setPosition(position)
    }

    override fun velocity(id: UUID, value: Vec3) {
        store.getParticle(id)?.setVelocity(value) ?: return
        engine.setVelocity(id, value.x, value.y, value.z)
    }

    override fun track(id: UUID, position: Vec3) {
        store.getParticle(id)?.takePosition(position) ?: return
        engine.trackParticle(id, position.x, position.y, position.z)
    }

    override fun force(id: UUID, acceleration: Vec3, ticks: Int) {
        store.getParticle(id)?.setAcceleration(acceleration, ticks) ?: return
        engine.setAcceleration(id, acceleration.x, acceleration.y, acceleration.z, ticks)
    }

    private inline fun batch(ids: List<UUID>, values: List<Vec3>, apply: (UUID, Vec3) -> Unit): Int {
        val count = minOf(ids.size, values.size)
        val changed = HashSet<UUID>(count)
        for (index in 0 until count) {
            val id = ids[index]
            if (store.getParticle(id) == null) continue
            apply(id, values[index])
            changed.add(id)
        }
        return changed.size
    }

    override fun velocities(ids: List<UUID>, values: List<Vec3>) = batch(ids, values, ::velocity)
    override fun positions(ids: List<UUID>, values: List<Vec3>) = batch(ids, values, ::track)
    override fun forces(ids: List<UUID>, values: List<Vec3>, ticks: Int) =
        batch(ids, values) { id, value -> force(id, value, ticks) }

    override fun attach(id: UUID, entityId: Int, uuid: UUID?, offset: Vec3, local: Boolean) {
        store.getParticle(id)?.attach(entityId, uuid, offset, local) ?: return
        engine.attachParticle(id, entityId, uuid, offset.x, offset.y, offset.z, local)
    }

    override fun lightLevel(id: UUID, level: Int) {
        val data = store.getParticle(id) ?: return
        data.setLightLevel(level)
        engine.setLightLevel(id, data.lightLevel())
    }

    override fun lightIntensity(id: UUID, multiplier: Float, durationTicks: Int, easing: EasingType) {
        requireLocalized(multiplier.isFinite() && multiplier >= 0f) { translation("error.light.intensity") }
        store.getParticle(id)?.setLightIntensity(multiplier) ?: return
        engine.setLightIntensity(id, multiplier, durationTicks, easing)
    }

    override fun lightShape(id: UUID, shape: LightShape?, part: LightShapePart, durationTicks: Int, easing: EasingType) {
        store.getParticle(id)?.setLightShape(shape) ?: return
        engine.setLightShape(id, shape, part, durationTicks, easing)
    }

    override fun remove(id: UUID) {
        if (store.getParticle(id) != null) engine.removeManaged(id)
    }

    override fun reassignGroup(id: UUID, group: UUID) {
        store.reassignGroup(id, group)
    }

    override fun destroyGroup(id: UUID) {
        cancelExit(id)
        completions.cancel(id)
        tasks.cancelOwned(id)
        ClientAnimationProgramManager.stop(id, destroyParticles = false, local = this)
        val group = store.removeGroup(id) ?: return
        store.clearPendingGroup(id)
        for (member in group.memberIds()) remove(member)
    }

    override fun startEmitter(anchor: Anchor, params: EmitterParams, budget: NamespaceBudget?): UUID {
        val id = UUID.randomUUID()
        if (budget != null && !budget.startEmitter()) return id
        try {
            val limit = budget?.let { EmitterLimit(it.namespace, it.limits.maxEmitterParticles) }
            ClientEmitterManager.spawn(EmitterSpawnPayload(id, anchor, params, limit), local = true)
            emitters[id] = budget
        } catch (error: Exception) {
            budget?.stopEmitter()
            throw error
        }
        return id
    }

    override fun updateEmitterAnchor(id: UUID, anchor: Anchor) {
        if (id in emitters) ClientEmitterManager.update(EmitterUpdatePayload(id, anchor = anchor))
    }

    override fun updateEmitterCadence(id: UUID, mode: EmitMode, spacing: Double, intervalMs: Int) {
        if (id !in emitters) return
        val cadence = EmitterUpdatePayload.EmitterCadence(mode, spacing, intervalMs)
        ClientEmitterManager.update(EmitterUpdatePayload(id, cadence = cadence))
    }

    override fun updateEmitterParams(id: UUID, params: EmitterParams) {
        if (id in emitters) ClientEmitterManager.update(EmitterUpdatePayload(id, params = params))
    }

    override fun stopEmitter(id: UUID) {
        if (id !in emitters) return
        emitters.remove(id)?.stopEmitter()
        ClientEmitterManager.stop(id)
    }

    override fun isEmitterActive(id: UUID) = id in emitters

    override fun watchExit(
        id: UUID, ids: List<UUID>, duration: Int, shrink: EasingType?, channels: ExitChannels, onEnd: (() -> Unit)?,
    ) {
        cancelExit(id)
        exits[id] = Exit(shrink != null, onEnd)
        watches.receive(id, ++version, duration, ids, last = true, shrinkAndDim = shrink, append = false, channels = channels)
    }

    override fun isExiting(id: UUID) = id in exits
    override fun isShrinking(id: UUID) = exits[id]?.shrink == true
    override fun cancelExit(id: UUID) {
        exits.remove(id)
        watches.cancel(id)
    }

    /** 引擎真正回收时才释放额度，寿命曲线的最后一帧也算在内。 */
    private fun release(data: ParticleData) {
        if (!store.particles.remove(data.id, data)) return
        data.budget?.release()
        data.groupId?.let { store.getGroup(it)?.removeMember(data.id) }
    }

    /** 延至遍历程序之后调用用户代码。若其间延长了时间线，旧终点不生效。 */
    fun programCompleted(id: UUID) {
        if (!completions.isDue(id, dimension)) return
        tasks.scheduleOwned(dimension, 1, id) {
            if (completions.isDue(id, dimension)) completions.complete(id)
        }
    }

    private fun advance() {
        tasks.tick()
        watches.tick()
        store.groups.entries.removeIf { (id, group) ->
            if (!store.readyToPrune(group)) return@removeIf false
            ClientAnimationProgramManager.stop(id, destroyParticles = false, local = this)
            group.handle?.releaseReplay()
            true
        }
    }

    companion object {
        private var active: LocalParticleSession? = null

        fun pendingDrawCount(): Int = active?.store?.reservedDrawCount ?: 0

        fun of(world: Level): LocalParticleSession {
            LocalParticleWorld.requireCurrent(world)
            val old = active
            if (old != null) {
                old.requireActive()
                return old
            }
            ClientParticleEngine.init()
            val engine = checkNotNull(ClientParticleEngine.instance())
            return LocalParticleSession(world, engine).also { active = it }
        }

        fun tick() { active?.advance() }
        fun onRemoved(data: ParticleData) { active?.release(data) }

        fun clear() {
            val session = active ?: return
            active = null
            session.tasks.clearAll()
            session.completions.clearAll()
            session.watches.clear()
            session.exits.clear()
            session.emitters.clear()
            session.store.clear()
        }
    }
}
