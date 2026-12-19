package work.nekow.particledrawing.core.server

import net.minecraft.network.protocol.common.custom.CustomPacketPayload
import net.minecraft.server.level.ServerLevel
import net.minecraft.world.level.Level
import net.minecraft.server.level.ServerPlayer
import net.minecraft.world.entity.Entity
import net.minecraft.world.phys.Vec3
import work.nekow.particledrawing.platform.LoaderPlatform
import work.nekow.particledrawing.api.Color
import work.nekow.particledrawing.api.ParticleBudget
import work.nekow.particledrawing.api.ParticleLifeCurve
import work.nekow.particledrawing.api.ParticleSpawnSpec
import work.nekow.particledrawing.api.ParticleVisual
import work.nekow.particledrawing.config.ParticleDrawingConfig
import work.nekow.particledrawing.core.easing.EasingType
import work.nekow.particledrawing.core.network.BatchChunking
import work.nekow.particledrawing.core.network.ParticleDestroyPayload
import work.nekow.particledrawing.core.network.ParticleAttachPayload
import work.nekow.particledrawing.core.network.ParticleForcePayload
import work.nekow.particledrawing.core.network.ParticleForceBatchPayload
import work.nekow.particledrawing.core.network.ParticleLightIntensityPayload
import work.nekow.particledrawing.core.network.ParticleLightLevelPayload
import work.nekow.particledrawing.core.network.LightShapePart
import work.nekow.particledrawing.core.network.ParticleLightShapePayload
import work.nekow.particledrawing.core.network.ParticleRotationPayload
import work.nekow.particledrawing.core.network.ParticleSetPositionPayload
import work.nekow.particledrawing.core.network.ParticleSpawnBatchPayload
import work.nekow.particledrawing.core.network.ParticleSpawnPayload
import work.nekow.particledrawing.core.network.ParticleTrackBatchPayload
import work.nekow.particledrawing.core.network.ParticleTrackPayload
import work.nekow.particledrawing.core.network.ParticleTranslatePayload
import work.nekow.particledrawing.core.network.ParticleUpdatePayload
import work.nekow.particledrawing.core.network.ParticleVelocityPayload
import work.nekow.particledrawing.core.network.ParticleVelocityBatchPayload
import work.nekow.particledrawing.util.AttachMath
import work.nekow.particledrawing.light.LightShape
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import org.apache.logging.log4j.LogManager
import org.apache.logging.log4j.Logger
import work.nekow.particledrawing.i18n.requireLocalized
import work.nekow.particledrawing.i18n.checkLocalized
import work.nekow.particledrawing.i18n.translation

private val LOGGER: Logger = LogManager.getLogger("ParticleDrawing")

// 服务端权威粒子引擎：每个维度一个实例（经 [ServerParticleEngine.getOrCreate] 获取），
// 负责粒子与粒子组的生命周期与网络同步。
@Suppress("unused")
class ServerParticleEngine(
    val dimensionId: UUID
) {

    private val particles: MutableMap<UUID, ParticleData> = ConcurrentHashMap()
    private val groups: MutableMap<UUID, ParticleGroupData> = ConcurrentHashMap()

    // 粒子 -> 已同步的玩家集合，以及反查用的玩家 -> 已同步的粒子集合（每玩家粒子数限制与可见性重检）
    private val visibleTo: MutableMap<UUID, MutableSet<UUID>> = ConcurrentHashMap()
    private val playerParticles: MutableMap<UUID, MutableSet<UUID>> = ConcurrentHashMap()
    /** playerId → groupId → 已追踪成员数；程序投递只靠计数判断，避免大组逐个扫集合。 */
    private val playerGroupCounts: MutableMap<UUID, MutableMap<UUID, Int>> = ConcurrentHashMap()
    /** 延迟生成、尚未落到 [particles] 的成员 → 已通过 `ParticleGroup.add` 指定的组。 */
    private val pendingGroups: MutableMap<UUID, UUID> = ConcurrentHashMap()
    private val drawReservations = hashMapOf<UUID, Int>()
    private var reservedDrawCount = 0
    private val budgets = hashMapOf<String, NamespaceBudget>()

    internal fun budget(namespace: String, limits: ParticleBudget): NamespaceBudget {
        val current = budgets.getOrPut(namespace) {
            ParticleBudget.validateNamespace(namespace)
            NamespaceBudget(namespace, limits)
        }
        requireLocalized(current.limits == limits) { translation("error.manager.budget_conflict", namespace) }
        return current
    }

    private fun requireOwner(groupId: UUID, budget: NamespaceBudget?) {
        requireLocalized(groups[groupId]?.budget === budget) { translation("error.manager.group_namespace") }
    }

    internal fun availableDrawCapacity(replacing: UUID?, budget: NamespaceBudget? = null): Int {
        val freed = replacing?.let { id ->
            val group = groups[id] ?: return@let 0
            requireOwner(id, budget)
            group.memberIds().count { particles.containsKey(it) } + (drawReservations[id] ?: 0)
        } ?: 0
        val global = ParticleDrawingConfig.SERVER.maxParticlesPerDimension.get() - particles.size - reservedDrawCount
        return minOf(global, budget?.available ?: Int.MAX_VALUE) + freed
    }

    internal fun reserveDraw(groupId: UUID, count: Int) {
        groups[groupId]?.budget?.occupy(count)
        drawReservations[groupId] = (drawReservations[groupId] ?: 0) + count
        reservedDrawCount += count
    }

    internal fun claimDraw(groupId: UUID): Boolean {
        val remaining = drawReservations[groupId] ?: return false
        if (remaining == 1) drawReservations.remove(groupId) else drawReservations[groupId] = remaining - 1
        reservedDrawCount--
        groups[groupId]?.budget?.release()
        return true
    }

    internal fun pendingDrawCount(groupId: UUID) = drawReservations[groupId] ?: 0
    private var visibilityTickCounter = 0
    private var lastCapacityWarnNanos = 0L

    /**
     * 生成粒子并广播到视野内可见的玩家；达到维度上限时返回 null。
     *
     * [id] 由调用方给（[work.nekow.particledrawing.api.ParticleHandle.Builder] 先生成 id，可能延迟发射）；
     * [visual] 是生成时定死的外观规格，[lifeCurve] 是寿命曲线，[prev] 是首帧插值端点（可为 null）。
     */
    @Suppress("DataFlowIssue")
    fun spawnParticle(id: UUID, position: Vec3, color: Color,
                      scale: Float, lifetime: Int, groupId: UUID?,
                      glowing: Boolean, lightLevel: Int, offsetFromPivot: Vec3?,
                      playersInDimension: Collection<ServerPlayer>,
                      visual: ParticleVisual? = null,
                      lifeCurve: ParticleLifeCurve? = null,
                      prev: Vec3? = null): ParticleData? =
        spawnParticle(null, id, position, color, scale, lifetime, groupId, glowing, lightLevel, offsetFromPivot,
            playersInDimension, visual, lifeCurve, prev)

    internal fun spawnParticle(budget: NamespaceBudget?, id: UUID, position: Vec3, color: Color,
                               scale: Float, lifetime: Int, groupId: UUID?,
                               glowing: Boolean, lightLevel: Int, offsetFromPivot: Vec3?,
                               playersInDimension: Collection<ServerPlayer>,
                               visual: ParticleVisual? = null, lifeCurve: ParticleLifeCurve? = null,
                               prev: Vec3? = null): ParticleData? {
        val effectiveGroupId = pendingGroups[id] ?: groupId
        if (effectiveGroupId != null) requireOwner(effectiveGroupId, budget)
        val maxTotal = ParticleDrawingConfig.SERVER.maxParticlesPerDimension.get()
        if (budget?.available == 0 || particles.size + reservedDrawCount >= maxTotal) {
            cancelPending(id)
            if (budget?.available != 0) warnWhenOverCapacity()
            return null
        }

        pendingGroups.remove(id)
        val data = ParticleData.create(id, position, color, scale,
            lifetime, effectiveGroupId, glowing, lightLevel, offsetFromPivot, visual, lifeCurve)
        data.budget = budget
        budget?.occupy()
        particles[id] = data

        if (effectiveGroupId != null) {
            groups[effectiveGroupId]?.addMember(id)
        }

        val payload = ParticleSpawnPayload(
            id, position.x, position.y, position.z,
            color.r, color.g, color.b, color.a,
            scale, lifetime, effectiveGroupId, glowing, lightLevel, visual, lifeCurve, prev,
        )

        broadcastSpawn(playersInDimension, position, id, payload, effectiveGroupId)
        return data
    }

    /**
     * 批量生成：先逐条登记（超出维度上限的给 null），再逐玩家按可见性裁剪成一包下发。
     * 每条记录的字段布局与 [spawnParticle] 一致，客户端落地走同一条路径。
     *
     * @return 与 [specs] 一一对应的粒子数据，被拒绝的为 null
     */
    fun spawnParticles(specs: List<ParticleSpawnSpec>,
                       playersInDimension: Collection<ServerPlayer>,
                       groupId: UUID? = null): List<ParticleData?> =
        spawnParticles(null, specs, playersInDimension, groupId)

    internal fun spawnParticles(budget: NamespaceBudget?, specs: List<ParticleSpawnSpec>,
                                playersInDimension: Collection<ServerPlayer>,
                                groupId: UUID? = null): List<ParticleData?> {
        if (specs.isEmpty()) return emptyList()
        if (groupId != null) requireOwner(groupId, budget)
        val maxTotal = ParticleDrawingConfig.SERVER.maxParticlesPerDimension.get()

        val created = ArrayList<ParticleData?>(specs.size)
        val hasPlayers = playersInDimension.isNotEmpty()
        val payloads = ArrayList<ParticleSpawnPayload>(if (hasPlayers) specs.size else 0)
        for (spec in specs) {
            if (budget?.available == 0 || particles.size + reservedDrawCount >= maxTotal) {
                if (budget?.available != 0) warnWhenOverCapacity()
                created.add(null)
                continue
            }
            val id = UUID.randomUUID()
            val visual = spec.resolvedVisual()
            val data = ParticleData.create(
                id, spec.position, spec.color, spec.scale, spec.lifetime,
                groupId, spec.glowing, spec.lightLevel, null, visual, spec.resolvedLifeCurve(),
            )
            data.budget = budget
            budget?.occupy()
            particles[id] = data
            if (groupId != null) groups[groupId]?.addMember(id)
            created.add(data)
            if (!hasPlayers) continue
            payloads.add(
                ParticleSpawnPayload(
                    id, spec.position.x, spec.position.y, spec.position.z,
                    spec.color.r, spec.color.g, spec.color.b, spec.color.a,
                    spec.scale, spec.lifetime, groupId, spec.glowing, spec.lightLevel,
                    visual, data.lifeCurve(), spec.prev,
                )
            )
        }

        // 逐玩家裁剪：可见性与每玩家上限都和单发同一套判定，再按 MAX_BATCH 拆包
        val maxPerPlayer = ParticleDrawingConfig.SERVER.maxParticlesPerPlayer.get()
        for (player in playersInDimension) {
            val remaining = maxPerPlayer - (playerParticles[player.uuid]?.size ?: 0)
            if (remaining <= 0) continue
            val firstForGroup = groupId != null && !playerTracksGroup(player.uuid, groupId)
            val view = ParticleVisibilityManager.snapshot(player)
            val exitIds = if (groupId != null && ServerExitCompletion.isShrinking(groupId)) ArrayList<UUID>() else null
            val sender = ParticleSpawnBatchPayload.Sender { packet ->
                LoaderPlatform.sendToPlayer(player, packet)
                for (payload in packet.entries) track(player.uuid, payload.particleId, groupId)
            }
            var sent = 0
            for (payload in payloads) {
                if (!view.contains(payload.x, payload.y, payload.z)) continue
                sender.add(payload)
                exitIds?.add(payload.particleId)
                if (++sent == remaining) break
            }
            sender.flush()
            if (groupId != null && sent != 0) {
                ServerProgramDelivery.onTracked(groupId, player, firstForGroup)
                if (exitIds != null) deliverExitMembers(groupId, player, exitIds)
            }
        }
        return created
    }

    /**
     * 更新粒子属性（位置、颜色、缩放）并广播。
     *
     * @param updatePos 是否更新位置
     * @param updateColor 是否更新颜色
     * @param updateScale 是否更新缩放
     * @param durationTicks 过渡持续 tick 数
     * @param easing 过渡缓动类型
     */
    fun updateParticle(id: UUID, position: Vec3, color: Color, scale: Float,
                       updatePos: Boolean, updateColor: Boolean, updateScale: Boolean,
                       durationTicks: Int, easing: EasingType,
                       playersInDimension: Collection<ServerPlayer>) {
        val data = particles[id] ?: return

        if (updatePos) takeOverPosition(data, position)
        if (updateColor) data.setColor(color)
        if (updateScale) data.setScale(scale)

        val payload: ParticleUpdatePayload = when {
            updatePos && updateColor && updateScale -> ParticleUpdatePayload.full(id,
                position.x, position.y, position.z,
                color.r, color.g, color.b, color.a,
                scale, durationTicks, easing)
            updatePos -> ParticleUpdatePayload.positionOnly(id,
                position.x, position.y, position.z, durationTicks, easing)
            updateColor -> ParticleUpdatePayload.colorOnly(id,
                color.r, color.g, color.b, color.a, durationTicks, easing)
            else -> ParticleUpdatePayload.scaleOnly(id, scale, durationTicks, easing)
        }

        sendToVisible(playersInDimension, data.position(), payload)
    }

    /**
     * 设置粒子的速度向量并广播。
     * @param velocity 速度向量（blocks/tick）
     */
    fun setVelocity(id: UUID, velocity: Vec3, playersInDimension: Collection<ServerPlayer>) {
        val data = particles[id] ?: return
        data.setVelocity(velocity)

        val payload = ParticleVelocityPayload(id, velocity.x, velocity.y, velocity.z)
        sendToVisible(playersInDimension, data.position(), payload)
    }

    /**
     * 批量设置速度并广播：一个包覆盖多颗粒子，语义与 [setVelocity] 相同。
     * 逐玩家按可见性裁剪后再发，不因为合并成包就放松坐标可见性。
     *
     * @param velocities 与 [ids] 按顺序一一对应的速度（blocks/tick）
     * @return 服务端实际生效的粒子数
     */
    fun setVelocities(ids: List<UUID>, velocities: List<Vec3>,
                      playersInDimension: Collection<ServerPlayer>): Int {
        val applied = LinkedHashMap<UUID, Vec3>()
        for (i in 0 until minOf(ids.size, velocities.size)) {
            val data = particles[ids[i]] ?: continue
            data.setVelocity(velocities[i])
            applied[ids[i]] = velocities[i]
        }
        sendMotionBatch(playersInDimension, applied, ParticleVelocityBatchPayload.MAX_BATCH) { visible ->
            ParticleVelocityBatchPayload(visible.map { (id, v) ->
                ParticleVelocityBatchPayload.Update(id, v.x, v.y, v.z)
            })
        }
        return applied.size
    }

    /**
     * 批量施力并广播：一个包覆盖多颗粒子，语义与 [applyForce] 相同，每颗粒子各自的加速度共用一个 [ticks]。
     * 逐玩家按可见性裁剪后再发。
     *
     * @param accelerations 与 [ids] 按顺序一一对应的加速度（blocks/tick²）
     * @param ticks >0 = 施加这么多 tick；<0 = 无限；0 = 清除
     * @return 服务端实际生效的粒子数
     */
    fun applyForces(ids: List<UUID>, accelerations: List<Vec3>, ticks: Int,
                    playersInDimension: Collection<ServerPlayer>): Int {
        val applied = LinkedHashMap<UUID, Vec3>()
        for (i in 0 until minOf(ids.size, accelerations.size)) {
            val data = particles[ids[i]] ?: continue
            data.setAcceleration(accelerations[i], ticks)
            applied[ids[i]] = accelerations[i]
        }
        sendMotionBatch(playersInDimension, applied, ParticleForceBatchPayload.MAX_BATCH) { visible ->
            ParticleForceBatchPayload(ticks, visible.map { (id, a) ->
                ParticleForceBatchPayload.Update(id, a.x, a.y, a.z)
            })
        }
        return applied.size
    }

    /**
     * 批量运动指令（速度/力）的下发：逐玩家按可见性裁剪后按 [maxBatch] 拆包。
     * 与 [trackParticles] 同口径，包里的坐标同样敏感，不可见的玩家一颗都不发。
     *
     * 拆包是硬要求：载荷的 `MAX_BATCH` 是协议上限，超限的包会让客户端解码失败掉线，
     * 而调用方交过来的成员数没有上限。
     */
    private fun sendMotionBatch(playersInDimension: Collection<ServerPlayer>,
                                values: Map<UUID, Vec3>,
                                maxBatch: Int,
                                payloadOf: (List<Pair<UUID, Vec3>>) -> CustomPacketPayload) {
        if (values.isEmpty()) return
        for (player in playersInDimension) {
            val visible = ArrayList<Pair<UUID, Vec3>>(values.size)
            for ((id, value) in values) {
                val data = particles[id] ?: continue
                if (!ParticleVisibilityManager.isWithinViewDistance(player, data.position())) continue
                visible.add(id to value)
            }
            for (chunk in BatchChunking.chunks(visible, maxBatch)) {
                LoaderPlatform.sendToPlayer(player, payloadOf(chunk))
            }
        }
    }

    /**
     * 直设粒子位置并广播（无缓动）：客户端每个 tick 消费一条，用 partialTick 在相邻两条之间插值。
     * 位置指令接管运动，速度与力一并清零。用于每 tick 跟随非实体点的粒子，如投射物本体。
     */
    fun trackParticle(id: UUID, position: Vec3, playersInDimension: Collection<ServerPlayer>) {
        val data = particles[id] ?: return
        takeOverPosition(data, position)

        val payload = ParticleTrackPayload(id, position.x, position.y, position.z)
        sendToVisible(playersInDimension, data.position(), payload)
    }

    /**
     * 批量直设位置并广播：一个包覆盖多颗粒子，语义与 [trackParticle] 相同。
     * 逐玩家按可见性裁剪后再发。
     *
     * @return 服务端实际生效的粒子数
     */
    fun trackParticles(ids: List<UUID>, positions: List<Vec3>,
                       playersInDimension: Collection<ServerPlayer>): Int {
        val count = minOf(ids.size, positions.size)
        if (count == 0) return 0

        val moved = HashSet<UUID>(count)
        for (i in 0 until count) {
            val data = particles[ids[i]] ?: continue
            takeOverPosition(data, positions[i])
            moved.add(ids[i])
        }
        if (moved.isEmpty()) return 0

        for (player in playersInDimension) {
            val visible = ArrayList<ParticleTrackBatchPayload.Track>(moved.size)
            for (i in 0 until count) {
                val id = ids[i]
                if (id !in moved) continue
                val data = particles[id] ?: continue
                if (!ParticleVisibilityManager.isWithinViewDistance(player, data.position())) continue
                val p = positions[i]
                visible.add(ParticleTrackBatchPayload.Track(id, p.x, p.y, p.z))
            }
            // 与速度/力同口径拆包，协议上限由这里兜住
            for (chunk in BatchChunking.chunks(visible, ParticleTrackBatchPayload.MAX_BATCH)) {
                LoaderPlatform.sendToPlayer(player, ParticleTrackBatchPayload(chunk))
            }
        }
        return moved.size
    }

    /**
     * 设置粒子的加速度（服务端权威力）并广播一次：之后两端按同一规则逐 tick 积分
     * （速度 += 加速度，位置 += 速度），中途不再发包。
     *
     * @param ticks >0 = 施加这么多 tick；<0 = 无限（直到被下一次力/速度/位置指令覆盖）；0 = 清除
     */
    fun applyForce(id: UUID, acceleration: Vec3, ticks: Int,
                   playersInDimension: Collection<ServerPlayer>) {
        val data = particles[id] ?: return
        data.setAcceleration(acceleration, ticks)

        val payload = ParticleForcePayload(id, acceleration.x, acceleration.y, acceleration.z, ticks)
        sendToVisible(playersInDimension, data.position(), payload)
    }

    /**
     * 把粒子挂到实体锚点上并广播一次：客户端按实体身份本地解析位置（[local] 为 true 时连朝向），
     * 服务端只在这里更新锚点，之后不再为它发位置包。
     *
     * @param entityId 当拍解析到的网络 id；未解析到时给 [AttachMath.noEntity]
     * @param entityUuid 实体 UUID（主身份）；客户端优先按它解析，网络 id 只是兜底
     */
    fun attachParticle(id: UUID, entityId: Int, entityUuid: UUID?, offset: Vec3, local: Boolean,
                       playersInDimension: Collection<ServerPlayer>) {
        val data = particles[id] ?: return
        data.attach(entityId, entityUuid, offset, local)

        val payload = ParticleAttachPayload(id, entityId, entityUuid, offset.x, offset.y, offset.z, local)
        sendToVisible(playersInDimension, data.position(), payload)
    }

    /** 只按网络 id 挂载。 */
    fun attachParticle(id: UUID, entityId: Int, offset: Vec3, local: Boolean,
                       playersInDimension: Collection<ServerPlayer>) {
        attachParticle(id, entityId, null, offset, local, playersInDimension)
    }

    /** 解析锚点实体：优先按 uuid（网络 id 会随实体重载、换维度变化），解析到就刷新 id 缓存。 */
    private fun resolveAttached(level: Level?, data: ParticleData): Entity? {
        if (level == null) return null
        val uuid = data.attachedUuid()
        if (uuid != null) {
            val byUuid = (level as? ServerLevel)?.getEntity(uuid)
            if (byUuid != null) {
                data.refreshAttachedEntityId(byUuid.id)
                return byUuid
            }
        }
        val id = data.attachedEntityId()
        return if (id == AttachMath.noEntity()) null else level.getEntity(id)?.takeIf { uuid == null || it.uuid == uuid }
    }

    /** 位置指令接管：解除实体锚点，清零速度与力，口径与服务端 tick、客户端渲染粒子一致。 */
    private fun takeOverPosition(data: ParticleData, position: Vec3) {
        data.setVelocity(Vec3.ZERO) // 速度指令接管位置，锚点随之解除
        data.setAcceleration(Vec3.ZERO, 0)
        data.setPosition(position)
    }

    /**
     * 设置粒子的旋转（绕轴心做圆弧运动）并广播。
     * @param pivot 旋转轴心（绝对世界坐标）
     * @param rot 目标欧拉角（弧度，X→Y→Z）
     */
    fun rotateParticle(id: UUID, pivot: Vec3, offset: Vec3, rot: DoubleArray,
                       durationTicks: Int, easing: EasingType,
                       playersInDimension: Collection<ServerPlayer>) {
        val data = particles[id] ?: return
        val payload = ParticleRotationPayload.of(id, pivot, offset, rot, durationTicks, easing)
        sendToVisible(playersInDimension, data.position(), payload)
    }

    /**
     * 设置粒子的平移（绕轴心叠加世界空间增量）并广播。
     * @param pivot 轴心（绝对世界坐标）
     * @param offset 粒子相对轴心的偏移向量
     * @param delta 目标平移增量
     */
    fun translateParticle(id: UUID, pivot: Vec3, offset: Vec3, delta: Vec3,
                          durationTicks: Int, easing: EasingType,
                          playersInDimension: Collection<ServerPlayer>) {
        val data = particles[id] ?: return
        val payload = ParticleTranslatePayload.of(id, pivot, offset, delta, durationTicks, easing)
        sendToVisible(playersInDimension, data.position(), payload)
    }

    /**
     * 设置粒子的位置（组 set 位置轨道）并广播：缓动未旋转偏移，保留旋转。
     * @param pivot 旋转轴心（绝对世界坐标）
     * @param offset 目标未旋转偏移（相对轴心）
     */
    fun setPosition(id: UUID, pivot: Vec3, offset: Vec3,
                    durationTicks: Int, easing: EasingType,
                    playersInDimension: Collection<ServerPlayer>) {
        val data = particles[id] ?: return
        val payload = ParticleSetPositionPayload.of(id, pivot, offset, durationTicks, easing)
        sendToVisible(playersInDimension, data.position(), payload)
    }

    /**
     * 动态修改粒子的发光光照等级并广播。
     * @param lightLevel 目标光照等级（0-15）
     */
    fun setLightLevel(id: UUID, lightLevel: Int, playersInDimension: Collection<ServerPlayer>) {
        val data = particles[id] ?: return
        data.setLightLevel(lightLevel)

        val payload = ParticleLightLevelPayload(id, data.lightLevel())
        sendToVisible(playersInDimension, data.position(), payload)
    }

    /**
     * 运行时改对外光强乘数并广播；[durationTicks] > 0 时客户端从当前实际亮度接续。
     *
     * @param multiplier 目标乘数（>= 0；1 = 原始亮度）
     */
    fun setLightIntensity(id: UUID, multiplier: Float, durationTicks: Int,
                          easing: EasingType, playersInDimension: Collection<ServerPlayer>) {
        requireLocalized(multiplier.isFinite() && multiplier >= 0f) { translation("error.light.intensity") }
        requireLocalized(durationTicks >= 0) { translation("error.light.duration") }
        val data = particles[id] ?: return
        data.setLightIntensity(multiplier)

        val payload = ParticleLightIntensityPayload(id, multiplier, durationTicks, easing)
        sendToVisible(playersInDimension, data.position(), payload)
    }

    internal fun setLightShape(
        id: UUID, shape: LightShape?, playersInDimension: Collection<ServerPlayer>,
        part: LightShapePart = LightShapePart.ALL, durationTicks: Int = 0, easing: EasingType = EasingType.LINEAR,
    ) {
        val data = particles[id] ?: return
        data.setLightShape(shape)
        sendToTracked(playersInDimension, listOf(id), ParticleLightShapePayload(id, shape, part, durationTicks, easing))
    }

    /**
     * 链式调用更新粒子属性。
     *
     * @param id 要更新的粒子 ID
     */
    inner class UpdateBuilder(private val id: UUID) {
        private var pos: Vec3? = null
        private var col: Color? = null
        private var scl: Float? = null
        private var lvl: Int? = null
        private var intensity: Float? = null
        private var dur: Int = 0
        private var ease: EasingType = EasingType.LINEAR

        fun position(x: Double, y: Double, z: Double): UpdateBuilder {
            pos = Vec3(x, y, z); return this
        }
        fun position(v: Vec3): UpdateBuilder { pos = v; return this }
        fun color(c: Color): UpdateBuilder { col = c; return this }
        fun scale(s: Float): UpdateBuilder { scl = s; return this }
        fun lightLevel(level: Int): UpdateBuilder { lvl = level; return this }
        fun lightIntensity(multiplier: Float): UpdateBuilder { intensity = multiplier; return this }
        fun easing(e: EasingType, durationTicks: Int): UpdateBuilder { ease = e; dur = durationTicks; return this }
        fun duration(ticks: Int): UpdateBuilder { dur = ticks; return this }

        fun send(players: Collection<ServerPlayer>) {
            val data = particles[id] ?: return
            val p = pos ?: data.position()
            val c = col ?: data.color()
            val s = scl ?: data.scale()
            if (lvl != null) {
                setLightLevel(id, lvl!!, players)
            }
            if (intensity != null) {
                setLightIntensity(id, intensity!!, dur, ease, players)
            }
            updateParticle(id, p, c, s,
                updatePos = pos != null,
                updateColor = col != null,
                updateScale = scl != null,
                durationTicks = dur, easing = ease,
                playersInDimension = players)
        }
    }

    /** 创建粒子的链式更新构建器。 */
    fun update(id: UUID) = UpdateBuilder(id)

    /** 销毁单个粒子并通知所有维度内玩家。 */
    fun destroyParticle(id: UUID, playersInDimension: Collection<ServerPlayer>) {
        val data = particles.remove(id) ?: return
        data.budget?.release()

        val groupId = data.groupId
        if (groupId != null) {
            groups[groupId]?.removeMember(id)
        }

        val payload = ParticleDestroyPayload.single(id)
        sendToTracked(playersInDimension, listOf(id), payload)
        val previouslyTracking = visibleTo[id]?.toList() ?: emptyList()
        untrackParticle(id, groupId)
        if (groupId != null) {
            for (playerId in previouslyTracking) {
                if (!playerTracksGroup(playerId, groupId)) ServerProgramDelivery.onUntracked(groupId, playerId)
            }
        }
    }

    /** 销毁整个粒子组及其所有成员。 */
    fun destroyGroup(groupId: UUID, playersInDimension: Collection<ServerPlayer>) {
        ServerExitCompletion.cancel(groupId)
        ServerProgramCompletion.cancel(groupId)
        ServerProgramDelivery.clear(groupId)
        AnimationScheduler.cancelOwned(groupId)
        val group = groups.remove(groupId) ?: return
        group.handle?.releaseReplay()
        val reserved = drawReservations.remove(groupId) ?: 0
        reservedDrawCount -= reserved
        group.budget?.release(reserved)

        val ids = ArrayList(group.memberIds())
        for (id in ids) {
            particles.remove(id)?.budget?.release()
        }

        // 大组按上限拆包，一个包塞不下几百上千个 id
        for (payload in ParticleDestroyPayload.chunked(ids, groupId)) {
            sendToTracked(playersInDimension, payload.particleIds.toList(), payload)
        }
        untrackParticles(ids, groupId)
        clearPendingGroup(groupId)
    }

    /** 每 tick 更新：推进生命周期、移除过期粒子。 */
    fun tick(playersInDimension: Collection<ServerPlayer>) {
        // 实体锚点：位置每 tick 由锚点解析，不逐 tick 发包。无玩家在线时没有关卡可查，
        // 保持上次位置即可，没有玩家也就没有渲染。
        val level = playersInDimension.firstOrNull()?.level()
        val expiredByPlayer = HashMap<UUID, MutableList<UUID>>()
        val it = particles.entries.iterator()
        while (it.hasNext()) {
            val entry = it.next()
            val data = entry.value
            if (data.isAttached()) {
                val entity = resolveAttached(level, data)
                if (entity != null) {
                    data.setPosition(AttachMath.resolve(
                        entity.position(), entity.yRot, entity.xRot, data.attachOffset(), data.attachLocal()))
                }
            } else {
                data.stepMotion()
            }
            data.tick()
            if (data.isExpired()) {
                data.budget?.release()
                val groupId = data.groupId
                if (groupId != null) {
                    groups[groupId]?.removeMember(entry.key)
                }
                val previouslyTracking = visibleTo.remove(entry.key)
                if (previouslyTracking != null) {
                    for (playerId in previouslyTracking) {
                        expiredByPlayer.getOrPut(playerId) { ArrayList() }.add(entry.key)
                        playerParticles[playerId]?.remove(entry.key)
                        if (groupId == null) continue
                        releaseGroupCount(playerId, groupId)
                        if (!playerTracksGroup(playerId, groupId)) {
                            ServerProgramDelivery.onUntracked(groupId, playerId)
                        }
                    }
                }
                it.remove()
            }
        }
        if (expiredByPlayer.isNotEmpty()) {
            for (player in playersInDimension) {
                val ids = expiredByPlayer[player.uuid] ?: continue
                sendDestroyed(player, ids)
            }
        }

        pruneEmptyGroups()

        // 周期性可见性重检：补发新进入范围的粒子，回收已越界的粒子
        visibilityTickCounter++
        if (visibilityTickCounter >= ParticleDrawingConfig.SERVER.visibilityCheckInterval.get().coerceAtLeast(1)) {
            visibilityTickCounter = 0
            recheckVisibility(playersInDimension)
        }

        // 清理已离开维度的玩家追踪记录
        pruneStalePlayers(playersInDimension)
    }

    internal fun pruneEmptyGroups() {
        // 普通错峰图元不预订容量，前一批可能在下一批出生前就已到期。
        val maintain = AnimationScheduler.currentTick() % 20L == 0L
        groups.entries.removeIf { (id, group) ->
            if (!group.isEmpty() || id in drawReservations || (group.handle?.ticksUntilDrawReady() ?: 0L) > 0L) {
                if (maintain) group.handle?.maintainReplay()
                return@removeIf false
            }
            // 自然到期不会经过 destroyGroup。全量投递闭包不能继续持有已回收的组。
            ServerProgramDelivery.clear(id)
            group.handle?.releaseReplay()
            true
        }
    }

    /** @return 当前活跃粒子总数 */
    fun particleCount(): Int = particles.size
    /** @return 当前组总数 */
    fun groupCount(): Int = groups.size

    /** @return 指定 ID 的组，不存在则返回 null */
    fun getGroup(groupId: UUID): ParticleGroupData? = groups[groupId]

    /** 创建粒子组（[work.nekow.particledrawing.api.ParticleManager.createGroup] 的引擎侧实现）。 */
    fun createGroup(groupId: UUID, pivot: Vec3): ParticleGroupData {
        val group = ParticleGroupData.create(groupId, pivot)
        groups[groupId] = group
        return group
    }

    /** @return 指定 ID 的粒子数据，不存在则返回 null */
    fun getParticle(id: UUID): ParticleData? = particles[id]

    /** 设置粒子相对轴心的偏移。 */
    fun setOffsetFromPivot(id: UUID, offset: Vec3) {
        particles[id]?.setOffsetFromPivot(offset)
    }

    /**
     * 清除维度内所有粒子和组，按载荷上限分批发送销毁通知。
     *
     * @return 清除的粒子数量
     */
    fun clearAll(playersInDimension: Collection<ServerPlayer>): Int {
        val count = particles.size

        if (particles.isNotEmpty()) {
            val allIds = particles.keys.toList()
            for (payload in ParticleDestroyPayload.chunked(allIds)) {
                sendToTracked(playersInDimension, payload.particleIds.toList(), payload)
            }
        }

        particles.clear()
        for (budget in budgets.values) budget.clearParticles()
        AnimationScheduler.cancelOwned(pendingGroups.keys)
        AnimationScheduler.cancelOwned(groups.keys)
        for (group in groups.values) group.handle?.releaseReplay()
        groups.clear()
        drawReservations.clear()
        reservedDrawCount = 0
        playerParticles.clear()
        visibleTo.clear()
        playerGroupCounts.clear()
        pendingGroups.clear()
        ServerProgramDelivery.clearDimension(dimensionId)
        ServerProgramCompletion.clearDimension(dimensionId)
        ServerExitCompletion.clearDimension(dimensionId)
        return count
    }

    internal fun trackedMembers(playerId: UUID, ids: Collection<UUID>): List<UUID> {
        val tracked = playerParticles[playerId] ?: return emptyList()
        return ids.filter(tracked::contains)
    }

    /** 同时追踪 [ids] 全部成员的玩家。 */
    fun playersTrackingAll(ids: Collection<UUID>): Set<UUID> {
        if (ids.isEmpty()) return emptySet()
        val first = visibleTo[ids.first()]?.toMutableSet() ?: return emptySet()
        first.retainAll { playerId ->
            ids.all { visibleTo[it]?.contains(playerId) == true }
        }
        return first
    }

    /** 至少追踪 [ids] 中一个成员的玩家；程序只投递给这些玩家。 */
    fun playersTrackingAny(ids: Collection<UUID>): Set<UUID> {
        val recipients = HashSet<UUID>()
        for (id in ids) visibleTo[id]?.let { recipients.addAll(it) }
        return recipients
    }

    /**
     * 延迟生成阶段把成员预挂到组：出生时 [spawnParticle] 会采用这里的组，
     * 让 `ParticleGroup.add(existingHandle)` 对尚未落地的成员也生效。
     */
    fun associatePending(particleId: UUID, groupId: UUID) = associatePending(particleId, groupId, null)

    internal fun cancelPending(particleId: UUID) {
        val groupId = pendingGroups.remove(particleId) ?: return
        groups[groupId]?.removeMember(particleId)
    }

    internal fun associatePending(particleId: UUID, groupId: UUID, budget: NamespaceBudget?) {
        requireOwner(groupId, budget)
        val oldGroupId = pendingGroups[particleId]
        if (oldGroupId == groupId) return
        checkGroupTransfer(oldGroupId, groupId)
        if (oldGroupId != null) groups[oldGroupId]?.removeMember(particleId)
        pendingGroups[particleId] = groupId
        groups[groupId]?.addMember(particleId)
    }

    private fun checkGroupTransfer(from: UUID?, to: UUID) {
        checkLocalized(!ServerExitCompletion.isShrinking(to) && (from == null || !ServerExitCompletion.isShrinking(from))) {
            translation("error.exit.shrinking")
        }
    }

    /** 既有粒子改挂到新组：同步组清单与每个玩家的组计数，后续出生/可见性钩子才能找到它。 */
    fun reassignGroup(particleId: UUID, groupId: UUID): Boolean {
        val data = particles[particleId] ?: return false
        requireOwner(groupId, data.budget)
        val oldGroupId = data.groupId
        if (oldGroupId == groupId) {
            groups[groupId]?.addMember(particleId)
            return false
        }
        checkGroupTransfer(oldGroupId, groupId)
        if (oldGroupId != null) groups[oldGroupId]?.removeMember(particleId)
        data.groupId = groupId
        groups[groupId]?.addMember(particleId)
        visibleTo[particleId]?.forEach { playerId ->
            if (oldGroupId != null) releaseGroupCount(playerId, oldGroupId)
            addGroupCount(playerId, groupId)
        }
        return true
    }

    /** 组已移除：丢掉尚未出生成员的预挂关系。 */
    fun clearPendingGroup(groupId: UUID) {
        val pendingIds = pendingGroups.entries.filter { it.value == groupId }.map { it.key }
        pendingGroups.entries.removeIf { it.value == groupId }
        if (pendingIds.isNotEmpty()) {
            // 已排程的延迟出生任务必须一起撤销，否则到点仍会生出没有组归属的粒子。
            AnimationScheduler.cancelOwned(pendingIds.toHashSet())
            val group = groups[groupId]
            if (group != null) pendingIds.forEach { group.removeMember(it) }
        }
    }

    internal fun track(playerId: UUID, particleId: UUID, groupId: UUID? = null) {
        if (!playerParticles.computeIfAbsent(playerId) { ConcurrentHashMap.newKeySet() }.add(particleId)) return
        visibleTo.computeIfAbsent(particleId) { ConcurrentHashMap.newKeySet(1) }.add(playerId)
        if (groupId != null) addGroupCount(playerId, groupId)
    }

    private fun addGroupCount(playerId: UUID, groupId: UUID) {
        playerGroupCounts.computeIfAbsent(playerId) { ConcurrentHashMap() }
            .merge(groupId, 1, Int::plus)
    }

    private fun untrackParticle(particleId: UUID, groupId: UUID? = null) {
        val playerIds = visibleTo.remove(particleId) ?: return
        for (playerId in playerIds) {
            playerParticles[playerId]?.remove(particleId)
            if (groupId != null) releaseGroupCount(playerId, groupId)
        }
    }

    private fun releaseGroupCount(playerId: UUID, groupId: UUID) {
        val counts = playerGroupCounts[playerId] ?: return
        val remaining = (counts[groupId] ?: 0) - 1
        if (remaining <= 0) counts.remove(groupId) else counts[groupId] = remaining
        if (counts.isEmpty()) playerGroupCounts.remove(playerId, counts)
    }

    /** 玩家是否还追踪该组的任一成员；用于决定程序是否需要在重新进入视距时补发。 */
    internal fun playerTracksGroup(playerId: UUID, groupId: UUID): Boolean =
        (playerGroupCounts[playerId]?.get(groupId) ?: 0) > 0

    private fun untrackParticles(particleIds: Collection<UUID>, groupId: UUID? = null) {
        for (particleId in particleIds) untrackParticle(particleId, groupId)
    }

    private fun broadcastSpawn(players: Collection<ServerPlayer>, position: Vec3,
                               particleId: UUID, payload: CustomPacketPayload,
                               groupId: UUID? = null) {
        val maxPerPlayer = ParticleDrawingConfig.SERVER.maxParticlesPerPlayer.get()

        for (player in players) {
            if (!ParticleVisibilityManager.isWithinViewDistance(player, position)) continue

            val trackedCount = playerParticles[player.uuid]?.size ?: 0
            if (trackedCount >= maxPerPlayer) continue

            val firstForGroup = groupId != null && !playerTracksGroup(player.uuid, groupId)
            LoaderPlatform.sendToPlayer(player, payload)
            track(player.uuid, particleId, groupId)
            if (groupId != null) {
                ServerProgramDelivery.onTracked(groupId, player, firstForGroup)
                if (ServerExitCompletion.isShrinking(groupId)) deliverExitMembers(groupId, player, listOf(particleId))
            }
        }
    }

    private fun deliverExitMembers(groupId: UUID, player: ServerPlayer, ids: List<UUID>) {
        ServerExitCompletion.onTracked(groupId, player.uuid, ids) { LoaderPlatform.sendToPlayer(player, it) }
    }

    private fun recheckVisibility(players: Collection<ServerPlayer>) {
        if (players.isEmpty()) return
        val maxPerPlayer = ParticleDrawingConfig.SERVER.maxParticlesPerPlayer.get()

        for (player in players) {
            val playerId = player.uuid
            val view = ParticleVisibilityManager.snapshot(player)
            // 没有追踪记录不等于「不用管」：后进服、传送进维度、或者刚从视距外走回来的玩家
            // 都没有记录，他们正是需要首次补发的人。按空集合处理，让下面的补发循环正常跑。
            val tracked = playerParticles[playerId]

            if (tracked != null) {
                val toRemove = ArrayList<UUID>()
                val iterator = tracked.iterator()
                while (iterator.hasNext()) {
                    val particleId = iterator.next()
                    val data = particles[particleId]
                    if (data != null && view.contains(data.position())) continue
                    toRemove.add(particleId)
                    iterator.remove()
                    val watchers = visibleTo[particleId]
                    if (watchers != null && watchers.remove(playerId) && watchers.isEmpty()) {
                        visibleTo.remove(particleId, watchers)
                    }
                    val groupId = data?.groupId
                    if (groupId != null) {
                        releaseGroupCount(playerId, groupId)
                        if (!playerTracksGroup(playerId, groupId)) {
                            ServerProgramDelivery.onUntracked(groupId, playerId)
                        }
                    }
                }
                sendDestroyed(player, toRemove)
            }

            var count = tracked?.size ?: 0
            // 上面已剔除失效的追踪项；全部可见时无需再遍历一遍维度内的粒子。
            if (count < maxPerPlayer && count < particles.size) {
                val sender = ParticleSpawnBatchPayload.Sender { LoaderPlatform.sendToPlayer(player, it) }
                val enteredGroups = LinkedHashMap<UUID, Boolean>()
                val exitMembers = HashMap<UUID, MutableList<UUID>>()
                var enteredMoving: MutableList<ParticleData>? = null
                for ((particleId, data) in particles) {
                    if (count >= maxPerPlayer) break
                    if (tracked?.contains(particleId) == true) continue
                    if (!view.contains(data.position())) continue

                    val groupId = data.groupId
                    sender.add(spawnPayload(data))
                    if (groupId != null) {
                        enteredGroups.putIfAbsent(groupId, !playerTracksGroup(playerId, groupId))
                        if (ServerExitCompletion.isShrinking(groupId)) {
                            exitMembers.getOrPut(groupId) { ArrayList() }.add(particleId)
                        }
                    }
                    track(playerId, particleId, groupId)
                    if (data.isAttached() || data.hasActiveForce() || data.velocity() != Vec3.ZERO) {
                        val moving = enteredMoving ?: ArrayList<ParticleData>().also { enteredMoving = it }
                        moving.add(data)
                    }
                    count++
                }
                sender.flush()
                enteredMoving?.let { moving ->
                    sendMotionSnapshot(moving) { LoaderPlatform.sendToPlayer(player, it) }
                }
                for ((groupId, firstForGroup) in enteredGroups) {
                    ServerProgramDelivery.onTracked(groupId, player, firstForGroup)
                }
                for ((groupId, ids) in exitMembers) deliverExitMembers(groupId, player, ids)
            }
        }
    }

    private fun sendDestroyed(player: ServerPlayer, ids: List<UUID>) {
        var start = 0
        while (start < ids.size) {
            val end = minOf(start + ParticleDestroyPayload.MAX_BATCH, ids.size)
            LoaderPlatform.sendToPlayer(player, ParticleDestroyPayload.batch(ids.subList(start, end)))
            start = end
        }
    }

    private fun spawnPayload(data: ParticleData): ParticleSpawnPayload {
        return ParticleSpawnPayload(
            data.id,
            data.position().x, data.position().y, data.position().z,
            data.color().r, data.color().g, data.color().b, data.color().a,
            data.scale(), data.lifetime(), data.groupId, data.glowing(), data.lightLevel(),
            data.visual(), data.lifeCurve(), null,   // 迟到补发不带上一次的插值端点：按当前位置出生
        )
    }

    /** 出生包之后恢复运动。施力包共用持续时间，因此按剩余刻数分批。 */
    internal fun sendMotionSnapshot(moving: List<ParticleData>, send: (CustomPacketPayload) -> Unit) {
        val velocities = ArrayList<ParticleVelocityBatchPayload.Update>()
        val forces = LinkedHashMap<Int, MutableList<ParticleForceBatchPayload.Update>>()
        for (data in moving) {
            if (data.isAttached()) {
                val offset = data.attachOffset()
                send(ParticleAttachPayload(
                    data.id, data.attachedEntityId(), data.attachedUuid(),
                    offset.x, offset.y, offset.z, data.attachLocal(),
                ))
                continue
            }
            val velocity = data.velocity()
            if (velocity != Vec3.ZERO) {
                velocities.add(ParticleVelocityBatchPayload.Update(data.id, velocity.x, velocity.y, velocity.z))
            }
            if (data.hasActiveForce()) {
                val force = data.acceleration()
                forces.getOrPut(data.remainingForceTicks()) { ArrayList() }
                    .add(ParticleForceBatchPayload.Update(data.id, force.x, force.y, force.z))
            }
        }
        for (chunk in BatchChunking.chunks(velocities, ParticleVelocityBatchPayload.MAX_BATCH)) {
            send(ParticleVelocityBatchPayload(chunk))
        }
        for ((ticks, updates) in forces) {
            for (chunk in BatchChunking.chunks(updates, ParticleForceBatchPayload.MAX_BATCH)) {
                send(ParticleForceBatchPayload(ticks, chunk))
            }
        }
    }

    /** 客户端离开这个世界时即丢失粒子。不能等到下一刻再根据在线列表推断离开。 */
    internal fun forgetPlayer(playerId: UUID) {
        ServerProgramDelivery.clearPlayer(playerId, dimensionId)
        playerGroupCounts.remove(playerId)
        val ids = playerParticles.remove(playerId) ?: return
        for (particleId in ids) {
            val watchers = visibleTo[particleId] ?: continue
            if (watchers.remove(playerId) && watchers.isEmpty()) visibleTo.remove(particleId, watchers)
        }
    }

    private fun pruneStalePlayers(players: Collection<ServerPlayer>) {
        if (players.isEmpty()) {
            // 维度暂时没人也要清组计数与投递账本，否则玩家回来时程序不会重新补发。
            for (playerId in playerParticles.keys.toList()) ServerProgramDelivery.clearPlayer(playerId, dimensionId)
            for (playerId in playerGroupCounts.keys.toList()) ServerProgramDelivery.clearPlayer(playerId, dimensionId)
            playerGroupCounts.clear()
            playerParticles.clear()
            visibleTo.clear()
            return
        }
        val active = HashSet<UUID>(players.size)
        for (player in players) active.add(player.uuid)

        val it = playerParticles.keys.iterator()
        while (it.hasNext()) {
            val playerId = it.next()
            if (playerId !in active) forgetPlayer(playerId)
        }
    }

    private fun warnWhenOverCapacity() {
        val now = System.nanoTime()
        if (now - lastCapacityWarnNanos > 1_000_000_000L) {
            lastCapacityWarnNanos = now
            LOGGER.warn(translation("log.world.capacity").resolve(),
                dimensionId, ParticleDrawingConfig.SERVER.maxParticlesPerDimension.get())
        }
    }

    private fun sendToVisible(players: Collection<ServerPlayer>, position: Vec3,
                              payload: CustomPacketPayload) {
        for (player in players) {
            if (ParticleVisibilityManager.isWithinViewDistance(player, position)) {
                LoaderPlatform.sendToPlayer(player, payload)
            }
        }
    }

    /**
     * 仅向已追踪了指定粒子的玩家发送数据包。
     *
     * 组变换与运动指令携带世界坐标（轴心），只发给实际拥有这些粒子的玩家，
     * 否则会向看不到这些粒子的玩家泄露坐标信息。
     */
    private fun sendToTracked(players: Collection<ServerPlayer>, particleIds: Collection<UUID>, payload: CustomPacketPayload) {
        val recipients = HashSet<UUID>()
        for (id in particleIds) {
            visibleTo[id]?.let { recipients.addAll(it) }
        }
        if (recipients.isEmpty()) return

        for (player in players) {
            if (player.uuid in recipients) {
                LoaderPlatform.sendToPlayer(player, payload)
            }
        }
    }

    companion object {
        /** 全局维度引擎映射表。 */
        private val DIMENSION_ENGINES: MutableMap<UUID, ServerParticleEngine> = ConcurrentHashMap()

        /** 获取或创建指定维度的引擎实例。 */
        @JvmStatic
        fun getOrCreate(dimensionId: UUID): ServerParticleEngine {
            return DIMENSION_ENGINES.computeIfAbsent(dimensionId) { ServerParticleEngine(it) }
        }

        /** @return 指定维度的引擎，不存在则返回 null */
        @JvmStatic
        fun get(dimensionId: UUID): ServerParticleEngine? = DIMENSION_ENGINES[dimensionId]

        /** 清除指定维度的引擎实例 */
        @JvmStatic
        fun clearDimension(dimensionId: UUID) {
            DIMENSION_ENGINES.remove(dimensionId)
        }
    }
}
