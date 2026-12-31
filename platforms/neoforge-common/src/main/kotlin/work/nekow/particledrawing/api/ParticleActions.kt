package work.nekow.particledrawing.api

import net.minecraft.world.phys.Vec3
import work.nekow.particledrawing.core.easing.EasingType
import work.nekow.particledrawing.core.network.EmitterParams
import work.nekow.particledrawing.core.network.LightShapePart
import work.nekow.particledrawing.core.server.AnimationScheduler
import work.nekow.particledrawing.core.server.NamespaceBudget
import work.nekow.particledrawing.core.server.ParticleData
import work.nekow.particledrawing.core.server.ParticleStore
import work.nekow.particledrawing.core.server.ParticleTasks
import work.nekow.particledrawing.core.server.ProgramCompletions
import work.nekow.particledrawing.core.server.ServerProgramCompletion
import work.nekow.particledrawing.core.server.ServerEmitterManager
import work.nekow.particledrawing.core.server.ServerExitCompletion
import work.nekow.particledrawing.light.LightShape
import java.util.UUID

/** 每个管理器在创建时选定执行端。服务端的接收人列表和客户端的渲染对象不进入效果定义。 */
internal interface ParticleActions {
    val store: ParticleStore
    val tasks: ParticleTasks
    val completions: ProgramCompletions
    val gameTime: Long
    fun entityId(uuid: UUID): Int?
    fun spawn(
        budget: NamespaceBudget?, id: UUID, position: Vec3, color: Color, scale: Float, lifetime: Int,
        groupId: UUID?, glowing: Boolean, lightLevel: Int, offset: Vec3?, visual: ParticleVisual?,
        curve: ParticleLifeCurve?, prev: Vec3?,
    ): ParticleData?
    fun spawnAll(budget: NamespaceBudget?, specs: List<ParticleSpawnSpec>): List<ParticleData?>
    fun update(data: ParticleData, duration: Int, easing: EasingType, position: Vec3? = null,
               color: Color? = null, scale: Float? = null)
    fun velocity(id: UUID, value: Vec3)
    fun track(id: UUID, position: Vec3)
    fun force(id: UUID, acceleration: Vec3, ticks: Int)
    fun velocities(ids: List<UUID>, values: List<Vec3>): Int
    fun positions(ids: List<UUID>, values: List<Vec3>): Int
    fun forces(ids: List<UUID>, values: List<Vec3>, ticks: Int): Int
    fun attach(id: UUID, entityId: Int, uuid: UUID?, offset: Vec3, local: Boolean)
    fun lightLevel(id: UUID, level: Int)
    fun lightIntensity(id: UUID, multiplier: Float, durationTicks: Int, easing: EasingType)
    fun lightShape(id: UUID, shape: LightShape?, part: LightShapePart = LightShapePart.ALL,
                   durationTicks: Int = 0, easing: EasingType = EasingType.LINEAR)
    fun remove(id: UUID)
    fun reassignGroup(id: UUID, group: UUID)
    fun destroyGroup(id: UUID)
    fun startEmitter(anchor: Anchor, params: EmitterParams, budget: NamespaceBudget?): UUID
    fun updateEmitterAnchor(id: UUID, anchor: Anchor)
    fun updateEmitterCadence(id: UUID, mode: EmitMode, spacing: Double, intervalMs: Int)
    fun updateEmitterParams(id: UUID, params: EmitterParams)
    fun stopEmitter(id: UUID)
    fun isEmitterActive(id: UUID): Boolean
    fun watchExit(id: UUID, ids: List<UUID>, duration: Int, shrink: EasingType?, onEnd: (() -> Unit)?) =
        watchExit(id, ids, duration, shrink, ExitChannels.SIZE_AND_LIGHT, onEnd)
    fun watchExit(id: UUID, ids: List<UUID>, duration: Int, shrink: EasingType?, channels: ExitChannels, onEnd: (() -> Unit)?)
    fun isExiting(id: UUID): Boolean
    fun isShrinking(id: UUID): Boolean
    fun cancelExit(id: UUID)
}

internal class ServerParticleActions(private val manager: ParticleManager) : ParticleActions {
    private val engine get() = manager.getEngine()
    private val players get() = manager.getPlayers()
    override val store get() = engine.store
    override val tasks get() = AnimationScheduler.tasks
    override val completions get() = ServerProgramCompletion.completions
    override val gameTime get() = manager.level.gameTime
    override fun entityId(uuid: UUID) = manager.level.getEntity(uuid)?.id

    override fun spawn(
        budget: NamespaceBudget?, id: UUID, position: Vec3, color: Color, scale: Float, lifetime: Int,
        groupId: UUID?, glowing: Boolean, lightLevel: Int, offset: Vec3?, visual: ParticleVisual?,
        curve: ParticleLifeCurve?, prev: Vec3?,
    ) = engine.spawnParticle(budget, id, position, color, scale, lifetime, groupId, glowing, lightLevel,
        offset, players, visual, curve, prev)

    override fun spawnAll(budget: NamespaceBudget?, specs: List<ParticleSpawnSpec>) =
        engine.spawnParticles(budget, specs, players)

    override fun update(data: ParticleData, duration: Int, easing: EasingType, position: Vec3?, color: Color?, scale: Float?) =
        engine.updateParticle(data.id, position ?: data.position(), color ?: data.color(), scale ?: data.scale(),
            position != null, color != null, scale != null, duration, easing, players)

    override fun velocity(id: UUID, value: Vec3) = engine.setVelocity(id, value, players)
    override fun track(id: UUID, position: Vec3) = engine.trackParticle(id, position, players)
    override fun force(id: UUID, acceleration: Vec3, ticks: Int) = engine.applyForce(id, acceleration, ticks, players)
    override fun velocities(ids: List<UUID>, values: List<Vec3>) = engine.setVelocities(ids, values, players)
    override fun positions(ids: List<UUID>, values: List<Vec3>) = engine.trackParticles(ids, values, players)
    override fun forces(ids: List<UUID>, values: List<Vec3>, ticks: Int) = engine.applyForces(ids, values, ticks, players)
    override fun attach(id: UUID, entityId: Int, uuid: UUID?, offset: Vec3, local: Boolean) =
        engine.attachParticle(id, entityId, uuid, offset, local, players)
    override fun lightLevel(id: UUID, level: Int) = engine.setLightLevel(id, level, players)
    override fun lightIntensity(id: UUID, multiplier: Float, durationTicks: Int, easing: EasingType) =
        engine.setLightIntensity(id, multiplier, durationTicks, easing, players)
    override fun lightShape(id: UUID, shape: LightShape?, part: LightShapePart, durationTicks: Int, easing: EasingType) =
        engine.setLightShape(id, shape, players, part, durationTicks, easing)
    override fun remove(id: UUID) = engine.destroyParticle(id, players)
    override fun reassignGroup(id: UUID, group: UUID) { engine.reassignGroup(id, group) }
    override fun destroyGroup(id: UUID) = engine.destroyGroup(id, players)

    override fun startEmitter(anchor: Anchor, params: EmitterParams, budget: NamespaceBudget?) =
        ServerEmitterManager.start(engine.dimensionId, anchor, params, players, budget)
    override fun updateEmitterAnchor(id: UUID, anchor: Anchor) = ServerEmitterManager.updateAnchor(id, anchor, players)
    override fun updateEmitterCadence(id: UUID, mode: EmitMode, spacing: Double, intervalMs: Int) =
        ServerEmitterManager.updateCadence(id, mode, spacing, intervalMs, players)
    override fun updateEmitterParams(id: UUID, params: EmitterParams) = ServerEmitterManager.updateParams(id, params, players)
    override fun stopEmitter(id: UUID) = ServerEmitterManager.stop(id, players)
    override fun isEmitterActive(id: UUID) = ServerEmitterManager.isActive(id)

    override fun watchExit(
        id: UUID, ids: List<UUID>, duration: Int, shrink: EasingType?, channels: ExitChannels, onEnd: (() -> Unit)?,
    ) = ServerExitCompletion.start(id, manager.dimensionId, ids, duration, players, shrink, channels, onEnd)

    override fun isExiting(id: UUID) = ServerExitCompletion.isPending(id)
    override fun isShrinking(id: UUID) = ServerExitCompletion.isShrinking(id)
    override fun cancelExit(id: UUID) = ServerExitCompletion.cancel(id)
}
