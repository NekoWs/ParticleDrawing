package work.nekow.particledrawing.api

import work.nekow.particledrawing.platform.PlatformCompat
import net.minecraft.server.level.ServerLevel
import net.minecraft.server.level.ServerPlayer
import net.minecraft.world.level.Level
import net.minecraft.world.phys.Vec3
import work.nekow.particledrawing.core.TextureRegistry
import work.nekow.particledrawing.core.client.ClientTextureSyncManager
import work.nekow.particledrawing.core.network.EmitterParams
import work.nekow.particledrawing.core.client.LocalParticleSession
import work.nekow.particledrawing.i18n.requireLocalized
import work.nekow.particledrawing.core.server.NamespaceBudget
import work.nekow.particledrawing.core.server.ServerParticleEngine
import work.nekow.particledrawing.core.server.TextureSyncService
import work.nekow.particledrawing.util.ParticleUtils
import java.util.*
import work.nekow.particledrawing.i18n.LocalizedArgumentException
import work.nekow.particledrawing.i18n.checkLocalized
import work.nekow.particledrawing.i18n.translation

/**
 * 创建和管理粒子的入口点。
 */
@Suppress("unused")
class ParticleManager private constructor(
    /** 效果所属的关卡，服务端和客户端绘制都可使用。 */
    val world: Level,
    namespace: String? = null, limits: ParticleBudget? = null,
    private val session: LocalParticleSession? = null,
) {
    /** 旧版服务端入口。跨端绘制代码使用 [world]。 */
    val level: ServerLevel get() = world as? ServerLevel
        ?: throw LocalizedArgumentException(translation("error.manager.server_level"))

    val isLocal: Boolean get() = session != null
    val dimensionId: UUID = ParticleUtils.dimensionUUID(world)

    private val registeredEngine = if (session == null) ServerParticleEngine.getOrCreate(dimensionId) else null
    private val backend: ParticleActions = session ?: ServerParticleActions(this)
    internal val budget: NamespaceBudget? = namespace?.let {
        (session?.store ?: checkNotNull(registeredEngine).store).budget(it, requireNotNull(limits))
    }
    internal val local: LocalParticleSession? get() = session?.also { it.requireActive() }
    internal val actions: ParticleActions get() {
        session?.requireActive()
        return backend
    }
    internal val tasks get() = actions.tasks
    internal val gameTime get() = actions.gameTime
    internal val store get() = actions.store

    /**
     * 在所属主线程读取同一端、同一关卡、同一命名空间的共享占用；未指定命名空间时返回 null。
     * 只在查询时汇总绘制预订，不预留容量，也不向客户端请求统计。
     */
    fun budgetSnapshot(): ParticleBudgetSnapshot? = budget?.let { store.budgetSnapshot(it) }

    internal fun requireSameWorld(other: ParticleManager) {
        session?.requireActive()
        requireLocalized(world === other.world && session === other.session) { translation("error.manager.world") }
    }

    internal fun requireSameOwner(other: ParticleManager) {
        requireSameWorld(other)
        requireLocalized(budget === other.budget) { translation("error.manager.group_namespace") }
    }

    /**
     * 创建一个新的粒子构建器。
     */
    fun create() = ParticleHandle.Builder(this)

    /**
     * 声明一个运行时发射器：服务端下发一次声明，客户端按渲染帧沿锚点推进并生成粒子。
     *
     * @param anchor 发射锚点（固定点 / 实体 / 可移动）
     */
    fun emitter(anchor: Anchor): ParticleEmitter = ParticleEmitter(this, anchor)

    /** [emitter] 的固定点重载。 */
    fun emitter(x: Number, y: Number, z: Number): ParticleEmitter =
        emitter(Anchor.Fixed(Vec3(x.toDouble(), y.toDouble(), z.toDouble())))

    /**
     * 批量生成一批粒子：内部按现有单包上限自动分段，处理全部输入，不再静默截断。
     * 返回与 [specs] 一一对应的句柄；被维度上限拒绝的为 null。
     *
     * 出生速度/加速度在生成后用现有批量运动载荷补齐，保持与原始下标配对；
     * 需要拒绝原因时用 [spawnAllDetailed]。
     */
    fun spawnAll(specs: List<ParticleSpawnSpec>): List<ParticleHandle?> =
        spawnAllDetailed(specs).map { it.handle }

    /**
     * 批量生成并返回原始下标对应的结果（成功句柄或拒绝原因）。
     *
     * 第 257 条及以后也会处理，不会因为单包上限丢失；速度/加速度只应用到成功生成的成员。
     */
    fun spawnAllDetailed(specs: List<ParticleSpawnSpec>): List<SpawnResult> {
        if (specs.isEmpty()) return emptyList()
        val backend = actions
        val created = backend.spawnAll(budget, specs)
        val handles = created.map { data -> data?.let { ParticleHandle(it.id, this) } }

        // 出生运动与原始规格按成功项配对；每次只发一个批量载荷，不逐颗发。
        val velocityIds = ArrayList<UUID>(specs.size)
        val velocities = ArrayList<Vec3>(specs.size)
        val accelerationByTicks = LinkedHashMap<Int, Pair<MutableList<UUID>, MutableList<Vec3>>>()
        for (i in specs.indices) {
            val data = created[i] ?: continue
            val spec = specs[i]
            spec.velocityPerTick?.let {
                velocityIds.add(data.id)
                velocities.add(it)
            }
            spec.accelerationPerTickSquared?.let {
                val bucket = accelerationByTicks.getOrPut(spec.accelerationTicks) {
                    ArrayList<UUID>() to ArrayList<Vec3>()
                }
                bucket.first.add(data.id)
                bucket.second.add(it)
            }
        }
        if (velocityIds.isNotEmpty()) backend.velocities(velocityIds, velocities)
        for ((ticks, pair) in accelerationByTicks) {
            backend.forces(pair.first, pair.second, ticks)
        }

        return specs.indices.map { i ->
            val handle = handles[i]
            SpawnResult(i, handle, if (handle == null) SpawnRejection.CAPACITY else null)
        }
    }

    // 发射器登记由 ParticleEmitter / EmitterHandle 调用

    internal fun startEmitter(emitter: ParticleEmitter, anchor: Anchor, params: EmitterParams): EmitterHandle {
        val id = actions.startEmitter(anchor, params, budget)
        return EmitterHandle(id, this, emitter).init(anchor)
    }

    internal fun updateEmitterAnchor(id: UUID, anchor: Anchor) {
        actions.updateEmitterAnchor(id, anchor)
    }

    internal fun updateEmitterCadence(id: UUID, mode: EmitMode, spacing: Double, intervalMs: Int) {
        actions.updateEmitterCadence(id, mode, spacing, intervalMs)
    }

    internal fun updateEmitterParams(id: UUID, params: EmitterParams) {
        actions.updateEmitterParams(id, params)
    }

    internal fun stopEmitter(id: UUID) {
        actions.stopEmitter(id)
    }

    internal fun isEmitterActive(id: UUID): Boolean = actions.isEmitterActive(id)

    /**
     * 创建一个新的空白粒子组。
     * @param pivot 组的基准点
     */
    fun createGroup(pivot: Vec3): ParticleGroup {
        val groupId = UUID.randomUUID()
        val engine = store
        val group = ParticleGroup(groupId, pivot, this)
        engine.createGroup(groupId, pivot).handle = group
        return group
    }

    /** [createGroup] 的分量重载。 */
    fun createGroup(x: Number, y: Number, z: Number): ParticleGroup {
        return createGroup(Vec3(x.toDouble(), y.toDouble(), z.toDouble()))
    }

    /**
     * 获取一个已存在的粒子组，保留其当前轴心、待生成成员和组程序；不存在返回 null。
     * @param groupId 粒子组 UUID
     */
    fun getGroup(groupId: UUID): ParticleGroup? {
        val engine = store
        val groupData = engine.getGroup(groupId) ?: return null
        if (groupData.budget !== budget) return null
        return groupData.handle ?: ParticleGroup(groupId, groupData.pivot(), this).also { groupData.handle = it }
    }

    /** 只有服务端管理器提供服务端引擎。 */
    fun getEngine(): ServerParticleEngine {
        checkLocalized(!isLocal) { translation("error.manager.server_level") }
        if (budget == null) return ServerParticleEngine.getOrCreate(dimensionId)
        checkLocalized(ServerParticleEngine.get(dimensionId) === registeredEngine) { translation("error.manager.unloaded") }
        return checkNotNull(registeredEngine)
    }

    /**
     * 批量直设位置（无缓动）：一个包覆盖多颗粒子，语义与 [ParticleHandle.track] 相同，
     * 客户端每个 tick 消费一条，按 partialTick 在相邻两条之间插值。
     * [ids] 与 [positions] 按顺序一一对应，长度不同按短的一方截断，不存在的粒子跳过。
     *
     * @param ids 粒子 ID 列表
     * @param positions 与 [ids] 一一对应的目标位置
     * @return 服务端实际生效的粒子数
     */
    fun trackAll(ids: List<UUID>, positions: List<Vec3>): Int {
        if (ids.isEmpty() || positions.isEmpty()) return 0
        return actions.positions(ids, positions)
    }

    /**
     * 批量设置速度（blocks/tick）：一个包覆盖多颗粒子，语义与 [ParticleHandle.setVelocity] 相同，
     * 速度驱动接管位置、解除实体锚点，之后两端按同一规则逐 tick 积分。
     * [ids] 与 [velocities] 按顺序一一对应，长度不同按短的一方截断，不存在的粒子跳过。
     *
     * @param ids 粒子 ID 列表
     * @param velocities 与 [ids] 一一对应的速度
     * @return 服务端实际生效的粒子数
     */
    fun setVelocityAll(ids: List<UUID>, velocities: List<Vec3>): Int {
        if (ids.isEmpty() || velocities.isEmpty()) return 0
        return actions.velocities(ids, velocities)
    }

    /**
     * 批量施力：一个包覆盖多颗粒子，每颗粒子各自的加速度、共用一个 [ticks]。
     * 语义与 [ParticleHandle.applyForce] 相同，力驱动接管位置、解除实体锚点、两端逐 tick 积分。
     *
     * @param ids 粒子 ID 列表
     * @param accelerations 与 [ids] 一一对应的加速度（blocks/tick²）
     * @param ticks 施力 tick 数：>0 = 这么多 tick；<0 = 无限；0 = 清除
     * @return 服务端实际生效的粒子数
     */
    fun applyForceAll(ids: List<UUID>, accelerations: List<Vec3>, ticks: Int = 1): Int {
        if (ids.isEmpty() || accelerations.isEmpty()) return 0
        return actions.forces(ids, accelerations, ticks)
    }

    internal fun getPlayers(): Collection<ServerPlayer> = level.players()

    companion object {
        /**
         * 单包协议上限，保留给旧的参考代码。
         *
         * [spawnAll] 现在会自动分段处理全部输入，不再按这个常量截断。
         */
        const val MAX_SPAWN_BATCH = 256

        internal fun local(session: LocalParticleSession, namespace: String? = null, budget: ParticleBudget? = null) =
            ParticleManager(session.world, namespace, budget, session)

        @JvmStatic
        fun of(level: ServerLevel) = ParticleManager(level)

        @JvmStatic
        fun of(level: Level): ParticleManager {
            if (level !is ServerLevel) {
                throw LocalizedArgumentException(translation("error.manager.server_level"))
            }
            return ParticleManager(level)
        }

        /**
         * 使用本维度内 [namespace] 的共享预算。重复获取时 [budget] 须相同，维度卸载后解除登记。
         * 只限制通过此入口创建的常规粒子与发射器。不同命名空间的粒子不能编入同一组。
         */
        @JvmStatic
        fun of(level: Level, namespace: String, budget: ParticleBudget): ParticleManager {
            if (level !is ServerLevel) {
                throw LocalizedArgumentException(translation("error.manager.server_level"))
            }
            return ParticleManager(level, namespace, budget)
        }

        /**
         * 登记一张程序化粒子用的贴图（PNG 字节），可随时调用；幂等，同名重复登记按第一次的生效。
         * 登记后按名字引用（`manager.create().texture("mymod:glow")`），子矩形 UV 用 [ParticleHandle.Builder.uv]。
         *
         * 字节会自动同步到客户端：逻辑登记在主线程完成，单机的 GPU 解码排到客户端主线程，
         * 专用服务器在玩家进服时补发。返回 true 只表示逻辑登记已接受，不表示客户端纹理已就绪。
         * 名字未知或没登记过的贴图，客户端渲染成纯白方块。
         *
         * @param name 贴图名，建议带自己的命名空间（≤256 字符）
         * @param pngBytes PNG 字节（≤1 MiB）
         * @return 名字/数据合法且已接受登记为 true；重复登记同名也是 true
         */
        @JvmStatic
        fun registerTexture(name: String, pngBytes: ByteArray): Boolean {
            val duplicate = TextureRegistry.byName(name) != null
            val entry = TextureRegistry.register(name, pngBytes) ?: return false
            // 本机就是客户端（单机 / 自带客户端）：服务端线程只入队，GPU 解码在主线程做。
            // 重复登记时解的也是注册表里第一次的字节，与广播出去的那份一致。
            val bytes = entry.bytes
            if (bytes != null && PlatformCompat.isClientDist) {
                ClientTextureSyncManager.enqueueLocal(entry.name, bytes)
            }
            // 服务端：推给在线玩家；还没进服的玩家由 TextureSyncService.sendAll 在进服时补
            // 重复登记的字节与第一次相同，不必重发
            if (!duplicate) TextureSyncService.broadcast(entry)
            return true
        }

        /**
         * 注册全部内置形状贴图（[ParticleStyle]）。
         *
         * 内置形状在第一次被引用时就地生成（客户端）或按固定 id 引用（两端约定），
         * 只在需要提前确认贴图存在时调用。
         */
        @JvmStatic
        fun registerBuiltinTextures() {
            if (!PlatformCompat.isClientDist) return
            ClientTextureSyncManager.enqueueBuiltins()
        }
    }
}
