package work.nekow.particledrawing.core.client

import work.nekow.particledrawing.platform.PlatformCompat
import work.nekow.particledrawing.platform.LoaderPlatform
import net.minecraft.client.Minecraft
import net.minecraft.client.multiplayer.ClientLevel
import net.minecraft.client.particle.ParticleEngine
import net.minecraft.world.phys.Vec3
import work.nekow.particledrawing.animation.morph.MorphParticle
import work.nekow.particledrawing.math.Vec3 as CoreVec3
import work.nekow.particledrawing.platform.toCore
import work.nekow.particledrawing.animation.UvData
import work.nekow.particledrawing.api.Color
import work.nekow.particledrawing.api.ParticleRenderOptions
import work.nekow.particledrawing.api.ParticleSceneMaterial
import work.nekow.particledrawing.animation.PlaybackClock
import work.nekow.particledrawing.api.ParticleLifeCurve
import work.nekow.particledrawing.config.ParticleDrawingConfig
import work.nekow.particledrawing.api.ExitChannels
import work.nekow.particledrawing.core.easing.EasingType
import work.nekow.particledrawing.core.server.ParticleData
import work.nekow.particledrawing.light.LightShape
import work.nekow.particledrawing.core.network.LightShapePart
import work.nekow.particledrawing.core.network.ParticleExitCompletePayload
import work.nekow.particledrawing.core.network.ParticleExitChannelsPayload
import work.nekow.particledrawing.util.AttachMath
import java.util.*
import java.util.concurrent.ConcurrentHashMap
import work.nekow.particledrawing.i18n.translation
import work.nekow.particledrawing.render.ParticleOutput

/**
 * 客户端粒子引擎，管理渲染粒子的生命周期、桥接与逐 tick 同步（缓动与寿命走引擎 tick，[frameSyncCurves] 例外）。
 */
@Suppress("unused")
class ClientParticleEngine {
    private val deferBridgeAdmission by lazy { LoaderPlatform.isModLoaded("asyncparticles") }
    private val pendingBridges = ArrayDeque<BridgeParticle>()
    internal var bridgeAdmissionEpoch = 0L
        private set

    internal var recipeInstances: RecipeInstanceSet? = null
        private set

    internal fun attachInstances(batch: RecipeInstances) {
        (recipeInstances ?: RecipeInstanceSet().also { recipeInstances = it }).attach(batch)
    }

    internal fun detachInstances(batch: RecipeInstances) {
        val active = checkNotNull(recipeInstances)
        active.detach(batch)
        if (active.batches.isEmpty() && active.pending.isEmpty()) recipeInstances = null
    }

    fun completeBridgeAdmission() {
        recipeInstances?.let {
            it.admitted(bridgeAdmissionEpoch)
            if (it.batches.isEmpty()) recipeInstances = null
        }
        bridgeAdmissionEpoch++
    }

    /** 只读观察直接读端点。单颗写操作必须先恢复原有的控制、寿命和索引。 */
    private fun mutableParticle(id: UUID): RenderParticle? {
        particles[id]?.let {
            recipeInstances?.pin(id)
            return it
        }
        val batch = recipeInstances?.find(id) ?: return null
        return ClientParticleSources.restoreOne(this, batch, batch.indexOf(id))
    }

    private val particles: MutableMap<UUID, RenderParticle> = ConcurrentHashMap()
    private val deadIds = ArrayList<UUID>()

    private val tickParticles = ParticleTickList()

    // 会发光的粒子索引（lightLevel > 0）：增量维护，规则与集合在 ParticleLightIndex 里。
    // 动态光照每帧只扫这一批，不再遍历全部粒子；别和「全亮渲染」混淆。
    private val lightIndex = ParticleLightIndex()

    // 客户端主线程维护。运动积分与尾迹记录每刻各走一次，直接访问当前代的对象。
    private val motionParticles = ArrayList<RenderParticle>()
    private val trailParticles = linkedSetOf<BridgeParticle>()
    private val detachedTrails = linkedMapOf<UUID, BridgeParticle>()
    private val bloomIds = Array(BloomRoute.entries.size) { HashSet<UUID>() }

    // track 的逐 tick 插值缓冲（网络线程写、客户端主线程每 tick 消费一条）
    private val trackBuffers: MutableMap<UUID, TrackBuffer> = ConcurrentHashMap()

    private val exitWatches = ClientExitWatches(particles::get, ::startExitFade) { id, version ->
        PlatformCompat.sendToServer(ParticleExitCompletePayload(id, version))
    }

    // 带寿命曲线的粒子：每渲染帧刷新颜色/缩放（淡出/收缩逐帧才连续）。
    // 位置不在这里动：每帧改写 xo/x 会把插值端点折叠成同值对，破坏 partialTick 扫掠。
    private val curveParticles = ArrayList<RenderParticle>()

    // 正在做缩放缓动的粒子：每渲染帧按分数刻重写桥接尺寸，和观察入口用同一套采样。
    private val scaleEaseParticles = ArrayList<RenderParticle>()

    // 实体锚点：客户端每 tick 本地解析（服务端只在挂载时下发一次）
    private val attachments: MutableMap<UUID, Attachment> = ConcurrentHashMap()

    /** 一条实体锚点记录：uuid 是主身份，网络 id 只是解析兜底。 */
    private class Attachment(val entityId: Int, val uuid: UUID?, val offset: Vec3, val local: Boolean)

    /**
     * 生成一个新粒子并注册到原版粒子系统。
     * @param scaleArray 非均匀缩放 [sx, sy, sz]；给了就用它，否则用标量 [scale]
     * @param lifeCurve 逐粒子寿命曲线（寿命内的颜色/尺寸乘数）；null = 恒定外观
     * @param prev 上一 tick 的位置：给了就让首帧从 [prev] 插值到当前位置；null = 直接在当前位置出生
     */
    fun spawnParticle(id: UUID, x: Double, y: Double, z: Double,
                      r: Float, g: Float, b: Float, a: Float, scale: Float,
                      lifetimeTicks: Int, groupId: UUID?, glowing: Boolean, lightLevel: Int,
                      uv: UvData? = null, billboard: Boolean = true,
                      spin: DoubleArray = ZERO_SPIN, spinLocal: Boolean = true,
                      additive: Boolean = false, scaleArray: FloatArray? = null,
                      lifeCurve: ParticleLifeCurve? = null, prev: Vec3? = null,
                      lightIntensity: Float = 1f, emitsLight: Boolean = false,
                      lightOnly: Boolean = false, lightShape: LightShape? = null) {
        if (!canSpawn()) return
        addParticle(id, Vec3(x, y, z), Color.of(r, g, b, a), scale, lifetimeTicks, groupId, glowing, lightLevel,
            uv, billboard, spin, spinLocal, additive, scaleArray, lifeCurve, prev, lightIntensity, emitsLight, lightOnly, lightShape, orderedAlpha = false)
    }

    internal fun spawnManaged(data: ParticleData, prev: Vec3?): Boolean {
        val lifetime = if (data.lifetime() == 0) 1 else data.lifetime()
        val particle = spawnWithVisual(
            data.id, data.position(), data.color(), data.scale(), lifetime, data.groupId,
            data.glowing(), data.lightLevel(), ResolvedVisual.of(data.visual(), data.scale()), data.lifeCurve(), prev, null,
        ) ?: return false
        particle.managedData = data
        return true
    }

    internal fun removeManaged(id: UUID) {
        if (particles[id]?.managedData != null) removeOne(id)
    }

    internal fun createLocalExitWatches(onComplete: (UUID, Int) -> Unit) =
        ClientExitWatches(particles::get, ::startExitFade, onComplete)

    internal fun unusedCapacity(): Int = ParticleDrawingConfig.CLIENT.maxRenderParticles.get() - activeCount()

    // Draw.place 的每个延迟成员会在出生前归还自己的预订。所有来源都要为其余预订留位。
    internal fun availableCapacity(): Int = unusedCapacity() - LocalParticleSession.pendingDrawCount()

    private fun canSpawn(): Boolean {
        if (availableCapacity() > 0) return true
        noteRenderCapDrop()
        return false
    }

    private fun addParticle(id: UUID, position: Vec3, color: Color, scale: Float,
                            lifetimeTicks: Int, groupId: UUID?, glowing: Boolean, lightLevel: Int,
                            uv: UvData?, billboard: Boolean, spin: DoubleArray, spinLocal: Boolean,
                            additive: Boolean, scaleArray: FloatArray?, lifeCurve: ParticleLifeCurve?, prev: Vec3?,
                            lightIntensity: Float, emitsLight: Boolean, lightOnly: Boolean, lightShape: LightShape?,
                            orderedAlpha: Boolean): RenderParticle {
        // 同一个 id 重新 spawn（服务端重发、迟到同步）：先把旧的整条状态摘掉
        if (particles.containsKey(id)) removeOne(id)

        // lightOnly 的粒子一定是光源，免得调用方漏设 emitsLight 就完全没光
        val emits = emitsLight || lightOnly
        val rp = RenderParticle(id, position,
            color, scale, glowing, lightLevel, lifetimeTicks, uv, lifeCurve, prev, lightIntensity,
            emits, lightOnly, lightShape)
        if (scaleArray != null) rp.setScaleArrayDirect(scaleArray)
        rp.captureSpawnSize()
        rp.markBorn(tickSequence)
        particles[id] = rp
        tickParticles.add(rp)
        if (lightsUp(emits || lightShape != null, lightLevel)) lightIndex.add(id)

        val client = Minecraft.getInstance()
        val level = client.level
        if (level != null) {
            // 有 prev 就先把桥接粒子放在 prev，再按非跳变写当前位置，
            // 于是 xo/x 是一对「上一 tick → 本 tick」的端点，原版渲染按 partialTick 扫掠
            val start = prev ?: position
            val bp = BridgeParticle(id, level, start.x, start.y, start.z,
                color, scale, glowing, uv, additive, rp, lightOnly, orderedAlpha)
            if (scaleArray != null) bp.syncScaleArray(scaleArray)
            bp.syncOrientation(billboard, spin, spinLocal)
            if (prev != null) bp.syncPosition(position.x, position.y, position.z, snap = false)
            admitBridge(client.particleEngine, bp)
            rp.frameBridge = bp
            if (rp.hasAppearanceCurve()) {
                rp.curveSlot = curveParticles.size
                curveParticles.add(rp)
            }
        }
        return rp
    }

    /**
     * 渲染帧内生成的粒子（发射器与 process 派生粒子）：下一次 frameUpdate 就计年龄。
     *
     * 它们已经在当前渲染帧里出生，不需要再跳过一整 tick；同时记下出生时的 partialTick，
     * 曲线与光照从 age 0 起算，不会一出生就落在曲线中段。
     */
    fun markSpawnedDuringRender(id: UUID, partialTick: Float) {
        val rp = mutableParticle(id) ?: return
        rp.markBorn(tickSequence - 1)
        rp.markSpawnedDuringRender(partialTick)
    }

    private fun admitBridge(engine: ParticleEngine, bridge: BridgeParticle) {
        if (deferBridgeAdmission) pendingBridges.addLast(bridge) else engine.add(bridge)
    }

    /**
     * 原版重载资源时会清空已入队及待入队的粒子。按出生顺序重新提交当前关卡的存活对象，
     * 保留 ID、当前年龄、插值端点和脱离后的尾迹。直写批次从未入队，不用重复提交。
     */
    fun restoreClearedBridges(engine: ParticleEngine, level: ClientLevel) {
        val client = Minecraft.getInstance()
        if (client.particleEngine !== engine || client.level !== level) return
        pendingBridges.clear()
        fun restore(bridge: BridgeParticle) {
            if (bridge.isAlive && bridge.belongsTo(level)) admitBridge(engine, bridge)
        }
        tickParticles.forEach { particle -> particle.frameBridge?.let { restore(it) } }
        for (trail in detachedTrails.values) restore(trail)
        ParticleInstanceDraws.invalidate()
    }

    /** AsyncParticles 会丢弃追帧期间的待加队列。等粒子引擎实际消费队列的那一刻再交付。 */
    fun submitPendingBridges(engine: ParticleEngine) {
        val active = recipeInstances
        if (active != null && ParticleDrawingConfig.CLIENT.forceLegacyPipelines.get()) {
            while (active.batches.isNotEmpty()) {
                ClientParticleSources.restoreBridges(this, active.batches.last(), RouteCause.LEGACY, RouteAction.LEGACY)
            }
        }
        while (pendingBridges.isNotEmpty()) {
            val bridge = pendingBridges.removeFirst()
            if (bridge.isAlive) engine.add(bridge)
        }
    }

    /** [spawnParticle] 的外观规格版本：网络 spawn 包与客户端本地发射器都走这里。 */
    internal fun spawnParticle(id: UUID, x: Double, y: Double, z: Double,
                      r: Float, g: Float, b: Float, a: Float, scale: Float,
                      lifetimeTicks: Int, groupId: UUID?, glowing: Boolean, lightLevel: Int,
                      visual: ResolvedVisual, lifeCurve: ParticleLifeCurve? = null, prev: Vec3? = null, decal: ParticleModelRenderer.Model? = null) {
        spawnParticle(id, Vec3(x, y, z), Color.of(r, g, b, a), scale,
            lifetimeTicks, groupId, glowing, lightLevel, visual, lifeCurve, prev, decal)
    }

    internal fun spawnParticle(id: UUID, position: Vec3, color: Color, scale: Float,
                               lifetimeTicks: Int, groupId: UUID?, glowing: Boolean, lightLevel: Int,
                               visual: ResolvedVisual, lifeCurve: ParticleLifeCurve? = null, prev: Vec3? = null,
                               decal: ParticleModelRenderer.Model? = null) {
        spawnWithVisual(id, position, color, scale, lifetimeTicks, groupId, glowing, lightLevel, visual, lifeCurve, prev, decal)
    }

    private fun spawnWithVisual(
        id: UUID, position: Vec3, color: Color, scale: Float, lifetimeTicks: Int, groupId: UUID?,
        glowing: Boolean, lightLevel: Int, visual: ResolvedVisual, lifeCurve: ParticleLifeCurve?,
        prev: Vec3?, decal: ParticleModelRenderer.Model?, sceneGeometry: Boolean = false, reserved: Boolean = false,
    ): RenderParticle? {
        val model = if (visual.lightOnly) null else decal ?: visual.model?.let(ParticleModelRenderer::model)
        if (!reserved && !canSpawn()) return null
        val particle = addParticle(
            id, position, color, scale, lifetimeTicks, groupId, glowing, lightLevel,
            visual.uv, visual.billboard, visual.spin, visual.spinLocal, visual.additive,
            visual.scaleArray, lifeCurve, prev, visual.lightIntensity, visual.emitsLight,
            visual.lightOnly, visual.lightShape, visual.orderedAlpha,
        )
        val bridge = particle.frameBridge
        if (bridge != null) {
            if (model != null) bridge.model = model
            configureSceneAppearance(bridge, visual.sceneMaterial, visual.throughBlocks, visual.lightOnly, sceneGeometry)
            if (visual.renderOptions.active) configureRenderEffects(bridge, visual.renderOptions, prev, null, null)
        }
        return particle
    }

    private fun configureSceneAppearance(
        bridge: BridgeParticle, material: ParticleSceneMaterial, throughBlocks: Boolean, lightOnly: Boolean,
        sceneGeometry: Boolean = false,
    ) {
        bridge.sceneMaterial = material
        bridge.throughBlocks = throughBlocks
        if (material.emission <= 0f && bridge.bloomRoute == BloomRoute.OFF) return
        val route = if (lightOnly) BloomRoute.OFF else BloomRoute.of(material,
            sceneGeometry || throughBlocks || bridge.sceneAdditive || bridge.usesOrderedAlpha)
        if (route == bridge.bloomRoute) return
        if (bridge.bloomRoute != BloomRoute.OFF) bloomIds[bridge.bloomRoute.ordinal].remove(bridge.particleId)
        bridge.bloomRoute = route
        if (route != BloomRoute.OFF) bloomIds[route.ordinal].add(bridge.particleId)
    }

    internal fun configureAnimationAppearance(id: UUID, options: ParticleRenderOptions) {
        val bridge = mutableParticle(id)?.frameBridge ?: return
        configureSceneAppearance(bridge, options.sceneMaterial, throughBlocks = false, lightOnly = false)
        if (options.model != null) bridge.model = ParticleModelRenderer.animationModel(options.model)
    }

    internal fun configureRenderEffects(id: UUID, options: ParticleRenderOptions, previous: Vec3? = null,
                                        trailOwner: UUID? = null, clock: PlaybackClock? = null) {
        if (!options.active) return
        val bridge = mutableParticle(id)?.frameBridge ?: return
        configureRenderEffects(bridge, options, previous, trailOwner, clock)
    }

    private fun configureRenderEffects(
        bridge: BridgeParticle, options: ParticleRenderOptions, previous: Vec3?, trailOwner: UUID?, clock: PlaybackClock?,
    ) {
        bridge.enableRenderEffects(options, previous, clock)
        if (options.trailLingerMs > 0) bridge.trailOwner = trailOwner
        if (options.trailTicks > 0) trailParticles.add(bridge) else trailParticles.remove(bridge)
    }

    internal fun spawnLocalEmitterParticle(
        pos: CoreVec3, velocity: CoreVec3, r: Float, g: Float, b: Float, a: Float, scale: Float,
        lifetime: Int, glowing: Boolean, lightLevel: Int, visual: ResolvedVisual,
        lifeCurve: ParticleLifeCurve? = null, partialTick: Float = 0f,
    ): Boolean = spawnLocalEmitterParticle(pos.x, pos.y, pos.z, velocity, r, g, b, a, scale,
        lifetime, glowing, lightLevel, visual, lifeCurve, partialTick)

    internal fun spawnLocalEmitterParticle(
        x: Double, y: Double, z: Double, velocity: CoreVec3, r: Float, g: Float, b: Float, a: Float, scale: Float,
        lifetime: Int, glowing: Boolean, lightLevel: Int, visual: ResolvedVisual,
        lifeCurve: ParticleLifeCurve?, partialTick: Float,
        population: EmitterPopulation? = null,
    ): Boolean {
        val id = UUID.randomUUID()
        spawnParticle(id, x, y, z, r, g, b, a, scale, lifetime, null, glowing, lightLevel, visual, lifeCurve)
        val particle = mutableParticle(id) ?: return false
        population?.attach(particle)
        markSpawnedDuringRender(id, partialTick)
        if (velocity != CoreVec3.ZERO) setVelocity(id, velocity.x, velocity.y, velocity.z)
        return true
    }

    /**
     * 更新现有粒子的属性并设置缓动过渡目标；只处理 hasPos / hasColor / hasScale 标记的分量。
     *
     * @param durationTicks 过渡时长（tick）；0 = 立即落地
     */
    fun updateParticle(id: UUID, x: Double, y: Double, z: Double,
                       r: Float, g: Float, b: Float, a: Float, scale: Float,
                       hasPos: Boolean, hasColor: Boolean, hasScale: Boolean,
                       durationTicks: Int, easing: EasingType) {
        val rp = mutableParticle(id) ?: return
        rp.takeover = ParticleTakeover.NONE
        if (hasPos) {
            untrackMotion(rp) // 位置更新会把速度清零
            trackBuffers.remove(id) // 缓动接管位置，丢开 track 缓冲
            attachments.remove(id)
            if (durationTicks == 0) {
                rp.snapPosition(x, y, z)
            } else {
                rp.setPositionTarget(x, y, z, easing, durationTicks * 50L)
            }
        }

        if (hasColor || hasScale) {
            val color = if (hasColor) Color.of(r, g, b, a) else null
            rp.setTargetColorScale(color, if (hasScale) scale else null, easing, durationTicks * 50L)
            if (hasScale) {
                if (durationTicks > 0) trackScaleEase(rp) else untrackScaleEase(rp)
            }
            if (durationTicks <= 0) {
                // 零时长目标立即落地，不等分批轮转，否则紧随其后的缓动包会把起点读成旧值；
                // 只写这次真正改了的通道，别把另一条正在跑的缓动打断
                rp.finishColorScale(finishColor = hasColor, finishScale = hasScale)
                rp.frameBridge?.let { bp ->
                    if (hasColor) bp.syncColor(rp.r(), rp.g(), rp.b(), rp.a(), snap = true)
                    if (hasScale) bp.syncScaleArray(rp.scaleArray(), snap = true)
                }
            }
        }
    }

    /**
     * 直接同步粒子的完整可视化状态（绕过缓动状态机与分批轮转），供客户端本地动画播放使用。
     * 位置以 snap=false 写入，保留 xo 与 x 的差值，原版渲染按 partialTick 在两者间插值。
     *
     * @param lightLevel 发光粒子向外发出的光照等级 (0-15)
     */
    fun updateParticleDirect(id: UUID, x: Double, y: Double, z: Double,
                             r: Float, g: Float, b: Float, a: Float, scale: Float,
                             glowing: Boolean, lightLevel: Int,
                              snap: Boolean = false) {
        updateParticleDirect(id, Vec3(x, y, z), Color.of(r, g, b, a), scale, glowing, lightLevel, snap)
    }

    /** 直接同步粒子状态（接收 Vec3/Color 引用，避免逐 tick 重复分配对象）。 */
    fun updateParticleDirect(id: UUID, pos: Vec3, color: Color, scale: Float,
                             glowing: Boolean, lightLevel: Int, snap: Boolean = false) {
        applyDirect(id, pos, color, glowing, lightLevel, snap, scale, null)
    }

    /**
     * 直接同步粒子状态（非均匀缩放三分量版本）。
     * scaleArray [sx, sy, sz] 中 sx → quad 宽度，sy → quad 高度，sz 存储但不参与 billboard。
     */
    fun updateParticleDirectArray(id: UUID, pos: Vec3, color: Color, scaleArray: FloatArray,
                                  glowing: Boolean, lightLevel: Int, snap: Boolean = false,
                                  billboard: Boolean = true, spin: DoubleArray = ZERO_SPIN,
                                  spinLocal: Boolean = true, resetEffects: Boolean = snap) {
        applyDirect(id, pos, color, glowing, lightLevel, snap, 0f, scaleArray, billboard, spin, spinLocal, resetEffects)
    }

    fun updateScriptLight(id: UUID, shape: LightShape?, intensity: Float) {
        val particle = mutableParticle(id) ?: return
        val wasLight = lightsUp(particle)
        particle.setScriptLight(shape, intensity)
        lightIndex.refresh(id, wasLight, lightsUp(particle))
    }

    /** 动画求值后的 UV 同步到已有粒子，保留当前的出生与换帧时钟。 */
    fun updateParticleUv(id: UUID, uv: UvData?) {
        val particle = mutableParticle(id) ?: return
        if (particle.uv === uv) return
        particle.uv = uv
        particle.frameBridge?.setUv(uv)
    }

    private fun applyDirect(id: UUID, pos: Vec3, color: Color,
                            glowing: Boolean, lightLevel: Int, snap: Boolean,
                            scale: Float, scaleArray: FloatArray?,
                            billboard: Boolean = true, spin: DoubleArray = ZERO_SPIN,
                            spinLocal: Boolean = true, resetEffects: Boolean = snap) {
        val rp = mutableParticle(id) ?: return
        rp.takeover = ParticleTakeover.APPEARANCE
        untrackScaleEase(rp) // 直写尺寸接管缓动
        trackBuffers.remove(id) // 动画直写接管位置，丢开 track 缓冲
        attachments.remove(id)
        val bridge = rp.frameBridge
        writeDirectState(rp, bridge, pos, color, glowing, lightLevel, snap, scale, scaleArray, resetEffects)
        bridge?.syncOrientation(billboard, spin, spinLocal)
    }

    private fun writeDirectState(rp: RenderParticle, bridge: BridgeParticle?, pos: Vec3, color: Color,
                                 glowing: Boolean, lightLevel: Int, snap: Boolean,
                                 scale: Float, scaleArray: FloatArray?, resetEffects: Boolean) {
        rp.setPositionDirect(pos, snap)
        writeDirectAppearance(rp, color, glowing, lightLevel, scale, scaleArray)
        bridge?.let {
            it.syncPosition(pos.x, pos.y, pos.z, snap, resetEffects)
            it.syncColor(color.r, color.g, color.b, color.a)
            if (scaleArray != null) it.syncScaleArray(scaleArray) else it.syncScale(scale)
            it.setGlowing(glowing)
        }
    }

    private fun writeDirectAppearance(rp: RenderParticle, color: Color, glowing: Boolean, lightLevel: Int,
                                      scale: Float, scaleArray: FloatArray?) =
        writeDirectAppearance(rp, color.r, color.g, color.b, color.a, glowing, lightLevel, scale, scaleArray)

    private fun writeDirectAppearance(rp: RenderParticle, r: Float, g: Float, b: Float, a: Float,
                                      glowing: Boolean, lightLevel: Int, scale: Float, scaleArray: FloatArray?) {
        rp.setColorDirect(r, g, b, a)
        if (scaleArray != null) rp.setScaleArrayDirect(scaleArray) else rp.setScaleDirect(scale)
        rp.setGlowing(glowing)
        if (lightLevel != 0 || rp.lightLevel() != 0) {
            val wasLight = lightsUp(rp)
            rp.setLightLevel(lightLevel)
            // 动画/编辑器语义：glow + 光照等级 > 0 即向外投光；等级曲线后起亮时补开标记
            if (lightLevel > 0 && glowing) rp.enableEmitsLight()
            lightIndex.refresh(rp.id(), wasLight, lightsUp(rp))
        }
    }

    /**
     * 设置粒子的加速度（服务端权威力）：客户端按同一规则逐 tick 积分（速度 += 加速度，位置 += 速度）。
     *
     * @param ticks >0 = 施加这么多 tick；<0 = 无限；0 = 清除
     */
    fun setAcceleration(id: UUID, ax: Double, ay: Double, az: Double, ticks: Int) {
        trackBuffers.remove(id)
        attachments.remove(id)
        val rp = mutableParticle(id) ?: return
        rp.takeover = ParticleTakeover.NONE
        rp.setAcceleration(Vec3(ax, ay, az), ticks)
        if (ticks != 0) {
            trackMotion(rp)
        } else if (rp.velocity().lengthSqr() == 0.0) {
            untrackMotion(rp)
        }
    }

    /**
     * 把粒子挂到实体锚点上：位置由客户端每 tick 本地解析（实体位置 + 偏移，[local] 时偏移随实体朝向）。
     * 锚点接管位置，track 缓冲与速度积分一并让位；实体不在场时保持上次位置。
     *
     * @param entityUuid 非 null 时优先按它解析
     */
    fun attachParticle(id: UUID, entityId: Int, entityUuid: UUID?, ox: Double, oy: Double, oz: Double, local: Boolean) {
        val rp = mutableParticle(id) ?: return
        rp.clearMotion()
        rp.takePosition()
        untrackMotion(rp)
        rp.frameBridge?.let(trailParticles::remove)
        trackBuffers.remove(id)
        attachments[id] = Attachment(entityId, entityUuid, Vec3(ox, oy, oz), local)
    }

    /** 每 tick 解析全部实体锚点，把结果写进渲染粒子与桥接粒子（原版按 partialTick 插值）。 */
    private fun resolveAttachments() {
        if (attachments.isEmpty()) return
        val level = Minecraft.getInstance().level ?: return
        for ((id, att) in attachments) {
            val entity = att.uuid?.let { ClientAnimationProgramManager.findEntity(it) }
                ?: level.getEntity(att.entityId)?.takeIf { att.uuid == null || it.uuid == att.uuid }
                ?: continue // 实体不在场：保持上次位置
            val pos = AttachMath.resolve(entity.position(), entity.yRot, entity.xRot, att.offset, att.local)
            val particle = particles[id] ?: continue
            particle.setPositionDirect(pos)
            particle.managedData?.setPosition(pos)
            particle.frameBridge?.syncPosition(pos.x, pos.y, pos.z, snap = false)
        }
    }

    /**
     * 设置粒子的速度向量（blocks/tick）：速度驱动接管位置。
     */
    fun setVelocity(id: UUID, vx: Double, vy: Double, vz: Double) {
        trackBuffers.remove(id) // 速度驱动接管位置，丢开 track 缓冲
        attachments.remove(id)  // 速度驱动位置，留着锚点会覆盖它
        val rp = mutableParticle(id) ?: return
        rp.takeover = ParticleTakeover.NONE
        rp.setVelocity(Vec3(vx, vy, vz))
        if (vx != 0.0 || vy != 0.0 || vz != 0.0 || rp.hasActiveForce()) trackMotion(rp) else untrackMotion(rp)
    }

    /**
     * 直设粒子位置（无缓动）：目标进入该粒子的插值缓冲，之后每个客户端 tick 消费一条。
     * 某 tick 没收到新位置时端点原地保持，见 [TrackBuffer]。
     */
    fun trackParticle(id: UUID, x: Double, y: Double, z: Double) {
        // 未装载或已回收的粒子没有插值端点（例如出生包因客户端容量被拒绝）。
        if (mutableParticle(id) == null) return
        trackBuffers.computeIfAbsent(id) { TrackBuffer() }.offer(Vec3(x, y, z))
    }

    /**
     * 设置粒子的旋转目标（绕轴心做圆弧运动）。
     */
    fun rotateParticle(id: UUID, px: Double, py: Double, pz: Double,
                       ox: Double, oy: Double, oz: Double,
                       rx: Double, ry: Double, rz: Double,
                       durationTicks: Int, easing: EasingType) {
        trackBuffers.remove(id)
        val rp = mutableParticle(id) ?: return
        untrackMotion(rp) // 旋转指令会把速度清零
        rp.takeover = ParticleTakeover.NONE
        rp.setRotation(
            Vec3(px, py, pz), Vec3(ox, oy, oz),
            doubleArrayOf(rx, ry, rz), easing, durationTicks * 50L
        )
    }

    /**
     * 设置粒子的平移目标（绕轴心叠加世界空间增量）。
     */
    fun translateParticle(id: UUID, px: Double, py: Double, pz: Double,
                          ox: Double, oy: Double, oz: Double,
                          tx: Double, ty: Double, tz: Double,
                          durationTicks: Int, easing: EasingType) {
        trackBuffers.remove(id)
        val rp = mutableParticle(id) ?: return
        untrackMotion(rp) // 平移指令会把速度清零
        rp.takeover = ParticleTakeover.NONE
        rp.setTranslation(
            Vec3(px, py, pz), Vec3(ox, oy, oz),
            Vec3(tx, ty, tz), easing, durationTicks * 50L
        )
    }

    /**
     * 设置粒子的位置（组 set 位置轨道）：缓动未旋转偏移，保留旋转。
     */
    fun setPosition(id: UUID, px: Double, py: Double, pz: Double,
                    ox: Double, oy: Double, oz: Double,
                    durationTicks: Int, easing: EasingType) {
        trackBuffers.remove(id)
        val rp = mutableParticle(id) ?: return
        untrackMotion(rp) // 组 set 位置轨道会把速度清零
        rp.takeover = ParticleTakeover.NONE
        rp.setPositionSet(
            Vec3(px, py, pz), Vec3(ox, oy, oz), easing, durationTicks * 50L
        )
    }

    /**
     * 动态修改粒子的发光光照等级。
     * @param level 目标等级，自动钳制到 [0, 15]
     */
    fun setLightLevel(id: UUID, level: Int) {
        val rp = mutableParticle(id) ?: return
        val wasLight = lightsUp(rp)
        rp.setLightLevel(level)
        if (level > 0) rp.enableEmitsLight()
        lightIndex.refresh(id, wasLight, lightsUp(rp))
    }


    internal fun setLightShape(
        id: UUID, shape: LightShape?, part: LightShapePart, durationTicks: Int, easing: EasingType,
    ) {
        val rp = mutableParticle(id) ?: return
        val wasLight = lightsUp(rp)
        rp.applyLightShape(shape, part, durationTicks * 50L, easing)
        lightIndex.refresh(id, wasLight, lightsUp(rp))
    }

    /**
     * 运行时改对外光强乘数。时长 > 0 时从当前实际亮度接续，不重置成满光；
     * 0 = 立即生效。只影响动态光照，不动片元透明度与全亮标志。
     */
    fun setLightIntensity(id: UUID, multiplier: Float, durationTicks: Int, easing: EasingType) {
        mutableParticle(id)?.applyLightIntensity(multiplier, durationTicks.coerceAtLeast(0) * 50L, easing)
    }

    /**
     * 销毁指定粒子。
     */
    fun destroyParticles(ids: Array<UUID>) {
        for (id in ids) removeOne(id)
    }

    internal fun finishParticles(ids: Array<UUID>, elapsedTicks: ((Float) -> Float)? = null) {
        for (id in ids) removeOne(id, keepTrail = true, elapsedTicks = elapsedTicks)
    }

    /**
     * 摘掉一个粒子：桥接粒子、各索引与 track 缓冲一并清掉。
     */
    private fun removeOne(
        id: UUID, keepTrail: Boolean = false, elapsedTicks: ((Float) -> Float)? = null, rejoining: Boolean = false,
    ) {
        val removed = particles.remove(id) ?: if (recipeInstances != null && mutableParticle(id) != null) {
            particles.remove(id)
        } else null
        val bridge = removed?.frameBridge
        removed?.let { particle ->
            particle.emitterPopulation?.detach(particle)
            particle.managedData?.let(LocalParticleSession::onRemoved)
            tickParticles.remove(particle)
            untrackMotion(particle)
            val slot = particle.curveSlot
            if (slot >= 0) {
                val last = curveParticles.removeAt(curveParticles.lastIndex)
                if (slot < curveParticles.size) {
                    curveParticles[slot] = last
                    last.curveSlot = slot
                }
                particle.curveSlot = -1
            }
            untrackScaleEase(particle)
            particle.frameBridge = null
        }
        if (!rejoining) ClientAnimationProgramManager.onParticleRemoved(id, local = removed?.managedData != null)
        if (!keepTrail) detachedTrails.remove(id)?.remove()
        if (bridge != null) {
            ParticleRoutes.session?.bridges?.remove(bridge)
            if (trailParticles.isNotEmpty()) trailParticles.remove(bridge)
            if (keepTrail && bridge.detachTrail(elapsedTicks = elapsedTicks)) detachedTrails[id] = bridge
            else bridge.remove()
        }
        lightIndex.remove(id)
        if (bridge != null && bridge.bloomRoute != BloomRoute.OFF) bloomIds[bridge.bloomRoute.ordinal].remove(id)
        trackBuffers.remove(id)
        attachments.remove(id)
    }

    internal fun clearDetachedTrails(owner: UUID) {
        detachedTrails.values.removeIf { bridge ->
            if (bridge.trailOwner != owner) false else { bridge.remove(); true }
        }
    }

    internal fun suspendDetachedTrails(owner: UUID, suspend: Boolean) {
        for (bridge in detachedTrails.values) if (bridge.trailOwner == owner) bridge.setDetachedTrailPaused(suspend)
    }

    /** 引擎 tick 序号，每次 [frameUpdate] 自增；桥接粒子据此记录外观端点。 */
    @Volatile
    private var tickSequenceCounter: Long = 0L

    /**
     * 每个引擎 tick 更新一次：驱动粒子缓动并同步到桥接粒子。
     */
    fun frameUpdate() {
        // 抬 tick 序号：桥接粒子据此把「上一 tick 的外观端点」记下来，供渲染帧插值
        val previousSequence = tickSequenceCounter
        tickSequenceCounter++
        tickSequence = tickSequenceCounter
        detachedTrails.values.removeIf { bridge ->
            if (bridge.isAlive && bridge.tickDetachedTrail()) false else { bridge.remove(); true }
        }
        // 先推进 track 粒子的插值端点（每 tick 一段，没收到新位置就原地保持）
        advanceTrackedParticles()
        // 实体锚点：本地解析位置（无逐 tick 带宽）
        resolveAttachments()
        // 再确定性推进带速度/力的运动粒子（每 tick 一次，不参与缓动轮转）
        syncMotionParticles()
        // 其余粒子走公平轮转的缓动同步
        syncParticlesInBatches()

        deadIds.clear()
        tickParticles.forEach { rp ->
            if (rp.recipeSuspended) return@forEach
            // 寿命与缓动都按引擎时钟（这里每 tick 推一次）：关卡暂停时不流逝。
            // 出生在本 tick 的粒子先跳过一帧，让渲染先看到 age 0；否则 1～2t 尾迹会在第一次
            // frameUpdate 里直接到点，中间值和零末端都没机会出现。
            if (rp.shouldAdvance(previousSequence)) rp.advanceEngine()
            if (!rp.isDead()) return@forEach
            if (rp.needsFinalFrame() && !rp.isExpiring()) {
                // 曲线末端确实收到零：多留一 tick，让下一帧按 age = lifetime 采到零末端。
                // 只对末端为零的粒子这样做，普通粒子仍按原寿命移除。
                rp.markExpiring()
            } else {
                deadIds.add(rp.id())
            }
        }
        for (id in deadIds) removeOne(id, keepTrail = true)
        deadIds.clear()
        exitWatches.tick()
        ClientParticleFields.refresh()
        ClientParticleSources.tick()
        ClientSyncedRecipes.tick(this)
        ClientGpuParticles.tick()
        for (bridge in trailParticles) bridge.recordTrail()
    }

    /** 接收一段退场观察；同一版本的分段合并，[last] 到达后才开始判定。 */
    fun handleExitWatch(
        exitId: UUID,
        version: Int,
        durationTicks: Int,
        ids: Collection<UUID>,
        last: Boolean,
        shrinkAndDim: EasingType? = null,
        append: Boolean = false,
    ) {
        exitWatches.receive(exitId, version, durationTicks, ids, last, shrinkAndDim, append)
    }

    internal fun handleExitChannels(payload: ParticleExitChannelsPayload) {
        val p = payload.watch
        exitWatches.receive(p.exitId, p.version, p.durationTicks, p.particleIds, p.last, p.shrinkAndDim, p.append, payload.channels)
    }

    private fun startExitFade(rp: RenderParticle, durationTicks: Int, easing: EasingType, channels: ExitChannels) {
        val partialTick = ClientGpuParticles.partialTick
        val bridge = rp.frameBridge
        rp.visualScaleAt(partialTick, curveScaleBuf, !rp.takeover.hasAppearance)
        // 顶点半宽高含贴图倍率、帧插值和速度拉伸，采样后按同一余量收束。
        rp.startExitFade(curveScaleBuf, bridge?.sampledWidth(partialTick) ?: 0f,
            bridge?.sampledHeight(partialTick) ?: 0f, partialTick, durationTicks, easing, channels)
    }

    /**
     * 每客户端 tick 推进 track 粒子的插值端点：缓冲里有新位置就前进一段
     * （xo = 上一条权威位置、x = 新位置），没有就把端点原地保持（xo = x = 上次位置）。
     */
    private fun advanceTrackedParticles() {
        if (trackBuffers.isEmpty()) return
        val it = trackBuffers.entries.iterator()
        while (it.hasNext()) {
            val entry = it.next()
            val rp = particles[entry.key]
            if (rp == null) {
                it.remove()
                continue
            }
            val buffer = entry.value
            if (buffer.advance()) {
                val pos = buffer.current ?: continue
                applyTrackPosition(rp, pos, snap = false)
            } else {
                val pos = buffer.current ?: continue
                applyTrackPosition(rp, pos, snap = true)
            }
        }
    }

    /** 把 track 位置写进渲染粒子与桥接粒子：直接定位，跳过缓动轮转与运动积分。 */
    private fun applyTrackPosition(rp: RenderParticle, pos: Vec3, snap: Boolean) {
        val id = rp.id()
        rp.takePosition()
        untrackMotion(rp)
        attachments.remove(id)
        // 位置接管：丢掉速度与力，否则下一 tick 又会自己走
        rp.clearMotion()
        rp.setPositionDirect(pos)
        rp.frameBridge?.syncPosition(pos.x, pos.y, pos.z, snap)
    }

    private fun trackMotion(rp: RenderParticle) {
        if (rp.motionSlot >= 0) return
        rp.motionSlot = motionParticles.size
        motionParticles.add(rp)
    }

    private fun untrackMotion(rp: RenderParticle) {
        val slot = rp.motionSlot
        if (slot < 0) return
        val last = motionParticles.removeAt(motionParticles.lastIndex)
        if (slot < motionParticles.size) {
            motionParticles[slot] = last
            last.motionSlot = slot
        }
        rp.motionSlot = -1
    }

    /** 积分顺序不影响独立运动。移除后在同一位置继续，处理换入的末项。 */
    private fun syncMotionParticles() {
        var slot = 0
        while (slot < motionParticles.size) {
            val rp = motionParticles[slot]
            if (!rp.takeover.hasPosition) {
                if (rp.velocity().lengthSqr() == 0.0 && !rp.hasActiveForce()) {
                    untrackMotion(rp)
                    continue
                }
                val wasSnap = rp.consumeSnap()
                rp.tick()
                rp.managedData?.acceptMotion(rp.currentPosition(), rp.velocity())
                syncStateToBridge(rp, wasSnap)
            }
            slot++
        }
    }

    /**
     * 按轮转顺序分批推进非运动粒子的缓动同步。
     *
     * 位置已接管和已积分的粒子仍占轮转额度。
     */
    private fun syncParticlesInBatches() {
        if (tickParticles.size == 0) return
        val batch = ParticleDrawingConfig.CLIENT.particleBatchSize.get().coerceAtLeast(1)
        tickParticles.batch(batch) { rp ->
            if (rp.takeover.hasPosition || rp.motionSlot >= 0) return@batch

            val wasSnap = rp.consumeSnap()
            rp.tick()
            syncStateToBridge(rp, wasSnap)
        }
    }

    /** 曲线外观复用缓冲。 */
    private val curveColorBuf = FloatArray(4)
    private val curveScaleBuf = FloatArray(3)

    /**
     * 把渲染粒子的当前位置/颜色/缩放写进桥接粒子；带寿命曲线的粒子在这里乘上曲线乘数。
     */
    private fun syncStateToBridge(rp: RenderParticle, snap: Boolean) {
        val bp = rp.frameBridge ?: return
        bp.syncPosition(rp.x(), rp.y(), rp.z(), snap)
        syncAppearanceToBridge(rp, bp)
    }

    /**
     * 颜色/缩放同步（含寿命曲线乘数）；位置不动，所以渲染帧也能安全调用。
     *
     * [partialTick] 用于曲线采样；[snap] = true 时两端写成同一个值，渲染帧直接拿到
     * 按分数年龄算出的外观，不再在相邻 tick 端点之间线性猜测。
     */
    private fun syncAppearanceToBridge(
        rp: RenderParticle,
        bp: BridgeParticle,
        partialTick: Float = 0f,
        snap: Boolean = false,
        snapColor: Boolean = snap,
    ) {
        if (rp.curvedColorInto(curveColorBuf, partialTick)) {
            bp.syncColor(
                curveColorBuf[0], curveColorBuf[1], curveColorBuf[2], curveColorBuf[3],
                snapColor,
            )
            // 尺寸 = 当前缓动基准（按分数刻） × SCALE 曲线；不能直接读 setTarget 时写下的目标值
            rp.visualScaleAt(partialTick, curveScaleBuf, applyCurve = true)
            bp.syncScaleArray(curveScaleBuf, snap)
            return
        }
        bp.syncColor(rp.r(), rp.g(), rp.b(), rp.a(), snapColor)
        rp.visualScaleAt(partialTick, curveScaleBuf, applyCurve = false)
        if (curveScaleBuf[0] != curveScaleBuf[1]) {
            bp.syncScaleArray(curveScaleBuf, snap)
        } else {
            bp.syncScale(curveScaleBuf[0], snap)
        }
    }

    /**
     * 每渲染帧刷新带寿命曲线的粒子外观。
     *
     * 只动颜色/缩放、不动位置：位置每帧改写会把桥接粒子的 xo/x 折叠成同值对，
     * 破坏原版按 partialTick 的扫掠。
     */
    fun frameSyncCurves(partialTick: Float) {
        for (slot in curveParticles.indices) {
            val rp = curveParticles[slot]
            if (rp.recipeSuspended) continue
            if (rp.takeover.hasAppearance) continue // 动画直写路径提供最终外观
            val bp = rp.frameBridge ?: continue
            // 曲线用分数年龄采样。只有尺寸曲线的粒子继续插值颜色。
            syncAppearanceToBridge(rp, bp, partialTick, snap = true, snapColor = rp.hasColorCurve())
        }
    }

    /**
     * 每渲染帧把正在缩放缓动的粒子尺寸按分数刻写进桥接粒子。
     *
     * 没有寿命曲线的粒子原本只在 tick 端点插值，EASE_IN_OUT 这类缓动在帧间会走形；
     * 这里让 Bridge 上屏尺寸和 [forEachParticleSample] 的 `visualScaleAt` 用同一套采样。
     */
    fun frameSyncScaleEases(partialTick: Float) {
        var slot = 0
        while (slot < scaleEaseParticles.size) {
            val rp = scaleEaseParticles[slot]
            val bp = rp.frameBridge
            if (bp != null && !rp.takeover.hasAppearance) {
                rp.visualScaleAt(partialTick, curveScaleBuf, applyCurve = true)
                if (curveScaleBuf[0] != curveScaleBuf[1]) {
                    bp.syncScaleArray(curveScaleBuf, snap = true)
                } else {
                    bp.syncScale(curveScaleBuf[0], snap = true)
                }
            }
            if (rp.isScaleEasing()) slot++ else untrackScaleEase(rp)
        }
    }

    private fun trackScaleEase(particle: RenderParticle) {
        if (particle.scaleEaseSlot >= 0) return
        particle.scaleEaseSlot = scaleEaseParticles.size
        scaleEaseParticles.add(particle)
    }

    private fun untrackScaleEase(particle: RenderParticle) {
        val slot = particle.scaleEaseSlot
        if (slot < 0) return
        val last = scaleEaseParticles.removeAt(scaleEaseParticles.lastIndex)
        if (slot < scaleEaseParticles.size) {
            scaleEaseParticles[slot] = last
            last.scaleEaseSlot = slot
        }
        particle.scaleEaseSlot = -1
    }

    /**
     * 客户端世界卸载（切维度/重生/退出世界）时清空全部本地状态。
     */
    fun clearAll() {
        recipeInstances?.let { ParticleInstanceDraws.releaseDirect(it) }
        recipeInstances = null
        ClientParticleSources.clear()
        ClientSyncedRecipes.clear()
        ClientGpuParticles.clear()
        ClientParticleFields.clear()
        for (particle in particles.values) particle.emitterPopulation?.detach(particle)
        particles.clear()
        pendingBridges.clear()
        deadIds.clear()
        tickParticles.clear()
        lightIndex.clear()
        for (particle in motionParticles) particle.motionSlot = -1
        motionParticles.clear()
        trailParticles.clear()
        for (bridge in detachedTrails.values) bridge.remove()
        detachedTrails.clear()
        bloomIds.forEach { it.clear() }
        trackBuffers.clear()
        attachments.clear()
        curveParticles.clear()
        scaleEaseParticles.clear()
        exitWatches.clear()
    }

    /**
     * 当前活跃粒子数量。
     */
    fun activeCount(): Int = particles.size + detachedTrails.size + ClientGpuParticles.reserved + (recipeInstances?.count ?: 0)

    /** 渲染线程按存活槽位快速判定整帧是否只含普通不透明粒子。 */
    internal fun allBridgesMatch(test: (BridgeParticle) -> Boolean): Boolean {
        if (detachedTrails.isNotEmpty()) return false
        tickParticles.forEach { particle ->
            val bridge = particle.frameBridge
            if (bridge != null && bridge.isAlive && !test(bridge)) return false
        }
        return true
    }

    /** 1.21.1 的透明通道直接访问桥接对象，包括已脱离发射器的尾迹。 */
    internal fun forEachBridgeParticle(action: (BridgeParticle) -> Unit) {
        for (particle in particles.values) {
            val bridge = particle.frameBridge ?: continue
            if (bridge.isAlive) action(bridge)
        }
        for (bridge in detachedTrails.values) if (bridge.isAlive) action(bridge)
    }

    /** 发光需要在同一排序阶段绘制半透明遮挡物。 */
    internal fun hasBloomEmitter(): Boolean {
        // 原生泛光不需要 PD 的透明排序，也不必逐帧扫描这些粒子。
        for (route in BloomRoute.entries) {
            val ids = bloomIds[route.ordinal]
            if (ids.isEmpty() || route.native(ShaderCompat.bloomMode, ShaderCompat.shaderpackActive())) continue
            if (ids.any { particles[it]?.frameBridge?.isAlive == true }) return true
        }
        return detachedTrails.values.any { it.isAlive && it.sceneMaterial.emission > 0f }
    }

    internal fun bridgeForKeyframes(id: UUID): BridgeParticle? {
        val particle = mutableParticle(id) ?: return null
        particle.takePosition()
        return particle.frameBridge
    }

    internal class RecipeBinding(val particle: RenderParticle, val bridge: BridgeParticle?, val visual: ResolvedVisual)

    internal fun releaseRecipeParticle(binding: RecipeBinding, keepTrail: Boolean, rejoining: Boolean = false) {
        val particle = binding.particle
        // 引擎先于配方推进寿命。自然到期的成员已经从全部索引中移除，强制销毁仍须清理残留拖尾。
        if (particle.tickSlot >= 0) removeOne(particle.id(), keepTrail, rejoining = rejoining)
        else if (!keepTrail && binding.bridge != null && detachedTrails.remove(particle.id(), binding.bridge)) {
            binding.bridge.remove()
        }
    }

    /** 正在移交的 ID 已经占用过额度。容量下调时也要让现存成员正常过完寿命。 */
    internal fun restoreRecipeParticle(
        id: UUID, position: Vec3, color: Color, scale: Float, lifetime: Int, age: Int, visual: ResolvedVisual,
    ): RecipeBinding {
        val particle = checkNotNull(spawnWithVisual(id, position, color, scale, lifetime, null, true, 0,
            visual, null, null, null, sceneGeometry = true, reserved = true))
        particle.resumeRecipeAge(age)
        return bindRecipeParticle(particle, visual)
    }

    internal fun spawnRecipeParticle(
        id: UUID, position: Vec3, color: Color, scale: Float, lifetime: Int, glow: Boolean, light: Int,
        visual: ResolvedVisual, lifeCurve: ParticleLifeCurve?, decal: ParticleModelRenderer.Model?, sceneGeometry: Boolean,
    ): RecipeBinding? {
        val particle = spawnWithVisual(id, position, color, scale, lifetime, null, glow, light, visual, lifeCurve, null, decal, sceneGeometry)
            ?: return null
        return bindRecipeParticle(particle, visual)
    }

    /** 配方从出生起拥有粒子位置，寿命曲线仍由外观同步负责。 */
    private fun bindRecipeParticle(particle: RenderParticle, visual: ResolvedVisual): RecipeBinding {
        particle.takePosition()
        particle.markBorn(tickSequence - 1)
        particle.markSpawnedDuringRender(0f)
        return RecipeBinding(particle, particle.frameBridge, visual)
    }

    internal fun bindSyncedRecipeParticle(id: UUID, visual: ResolvedVisual): RecipeBinding? {
        val binding = bindRecipeParticle(particles[id] ?: return null, visual)
        binding.bridge?.let(trailParticles::remove)
        return binding
    }

    internal fun holdSyncedRecipeFrame(binding: RecipeBinding) {
        binding.particle.holdRecipeFrame()
        binding.bridge?.holdRecipeFrame()
    }

    internal fun setRecipeSuspended(binding: RecipeBinding, suspend: Boolean) {
        val particle = binding.particle
        if (particles[particle.id()] !== particle || particle.recipeSuspended == suspend) return
        particle.recipeSuspended = suspend
        if (suspend) {
            lightIndex.remove(particle.id())
            binding.bridge?.let(trailParticles::remove)
            holdSyncedRecipeFrame(binding)
        } else {
            if (lightsUp(particle)) lightIndex.add(particle.id())
            if (binding.visual.trailTicks > 0 && binding.bridge != null) trailParticles.add(binding.bridge)
        }
    }

    internal fun applyRecipeFrame(
        binding: RecipeBinding, pos: Vec3, color: Color, scale: Float, glow: Boolean, light: Int, direct: Boolean = false,
    ) = applyRecipeFrame(binding, pos.x, pos.y, pos.z, color, scale, glow, light, direct)

    internal fun applyRecipeFrame(
        binding: RecipeBinding, x: Double, y: Double, z: Double, color: Color, scale: Float,
        glow: Boolean, light: Int, direct: Boolean = false,
    ) = applyRecipeFrame(binding, x, y, z, color.r, color.g, color.b, color.a, scale, glow, light, direct)

    internal fun applyRecipeFrame(
        binding: RecipeBinding, x: Double, y: Double, z: Double, r: Float, g: Float, b: Float, a: Float,
        scale: Float, glow: Boolean, light: Int, direct: Boolean = false,
    ) {
        val bridge = binding.bridge
        // 已注销的桥接粒子不会再更新位置、外观或光照索引。
        if (bridge != null && !bridge.isAlive) return
        val rp = binding.particle
        if (!ParticleOutput.position(x, y, z)) {
            rp.formulaPositionHidden = true
            return
        }
        val recovered = rp.formulaPositionHidden
        rp.formulaPositionHidden = false
        val snap = direct || recovered
        val base = binding.visual.scaleArray
        val sizes = frameSizes
        if (base == null) {
            sizes[0] = scale; sizes[1] = scale
        } else {
            sizes[0] = ParticleOutput.scale(base[0].toDouble() * scale)
            sizes[1] = ParticleOutput.scale(base[1].toDouble() * scale)
        }
        sizes[2] = 1f
        rp.setRecipePositionDirect(x, y, z, snap)
        writeDirectAppearance(rp, r, g, b, a, glow, light, scale = 0f, scaleArray = sizes)
        if (bridge != null) {
            bridge.syncPosition(x, y, z, snap, resetEffects = recovered)
            bridge.syncRecipeAppearance(r, g, b, a, sizes, glow)
            if (rp.hasAppearanceCurve()) syncAppearanceToBridge(rp, bridge)
            if (snap) bridge.holdRecipeFrame()
        }
    }

    /** 逐粒子同步复用的尺寸缓冲：setScaleArrayDirect / syncScaleArray 都只读不存。 */
    private val frameSizes = FloatArray(3)

    /** 粒子是否还在；比 [snapshot] 便宜，不构造快照。 */
    fun containsParticle(id: UUID): Boolean = particles.containsKey(id) || recipeInstances?.find(id) != null

    /** 粒子当前落地位置；不存在返回 null。 */
    fun positionOf(id: UUID): Vec3? = particles[id]?.currentPosition()
        ?: recipeInstances?.find(id)?.let { it.position(it.indexOf(id)) }

    /** 读取本刻落地的状态，供形变中途换目标。 */
    internal fun morphParticle(id: UUID, order: Int, velocity: CoreVec3): MorphParticle? {
        val particle = mutableParticle(id) ?: return null
        val bridge = particle.frameBridge
        return MorphParticle(
            id, particle.currentPosition().toCore(), velocity, order,
            bridge?.yawAt(1f) ?: 0.0, bridge?.pitchAt(1f) ?: 0.0, particle.scaleArray()[0].toDouble(),
        )
    }

    /** 粒子当前视觉快照（动画程序 arm 时初始化基态用）。 */
    class Snapshot @JvmOverloads constructor(
        val position: Vec3, val r: Float, val g: Float, val b: Float, val a: Float, val scale: Float,
        val height: Float = scale,
    )

    /** 读取粒子当前视觉状态；不存在时返回 null。 */
    fun snapshot(id: UUID): Snapshot? {
        val rp = particles[id] ?: return recipeInstances?.find(id)?.let { it.snapshot(it.indexOf(id)) }
        return Snapshot(rp.targetPosition(), rp.r(), rp.g(), rp.b(), rp.a(), rp.scaleArray()[0], rp.scaleArray()[1])
    }

    /**
     * 只读遍历当前全部粒子，按本帧的分数年龄给出实际外观，不构造整份列表。
     *
     * [ParticleSample] 会在回调之间复用，只在回调期间有效；观察方不得保存或修改它，
     * 也不得在回调里增删粒子。这里只读引擎状态，不新增光源、不提交顶点、不影响寿命。
     *
     * @param partialTick 渲染帧在上一 tick 与本 tick 之间的进度
     * @param action 每颗粒子调用一次；普通全亮（lightLevel = 0）粒子同样会返回
     */
    fun forEachParticleSample(partialTick: Float, action: (ParticleSample) -> Unit) {
        val streams = recipeInstances
        if (particles.isEmpty() && streams == null) return
        val sample = ParticleSample()
        if (streams != null) {
            for (batch in streams.batches) batch.visit(partialTick, sample, action)
            if (particles.isEmpty()) return
        }
        val scale = FloatArray(3)
        for (rp in particles.values) {
            if (rp.formulaPositionHidden) continue
            val id = rp.id()
            val bridge = rp.frameBridge
            val curveApplies = !rp.takeover.hasAppearance
            sample.id = id
            // 桥接粒子记着真实的相邻 tick 端点与跳变；没有桥接（离屏/测试）时退回渲染粒子求值
            sample.x = bridge?.sampledX(partialTick) ?: rp.interpolatedX(partialTick)
            sample.y = bridge?.sampledY(partialTick) ?: rp.interpolatedY(partialTick)
            sample.z = bridge?.sampledZ(partialTick) ?: rp.interpolatedZ(partialTick)
            sample.alpha = bridge?.sampledAlpha(partialTick)
                ?: if (curveApplies) rp.effectiveAlpha(partialTick) else rp.a()
            rp.visualScaleAt(partialTick, scale, curveApplies)
            sample.scaleX = scale[0]
            sample.scaleY = scale[1]
            sample.scaleZ = scale[2]
            sample.glowing = rp.glowing()
            sample.lightLevel = rp.lightLevel()
            sample.lightIntensity = rp.lightIntensity(partialTick)
            action(sample)
        }
    }

    /**
     * 应用动画程序的一帧输出（客户端自驱模式）：直写渲染粒子与桥接粒子，并标记为 direct 同步。
     *
     * 首次接管时桥接位置走跳变，避免出生布局到公式布局的迁移被拉长成整 tick 的交叉扫掠。
     *
     * @param snap 这一帧强制跳变（轴心瞬移 / 断流恢复）
     */
    @JvmOverloads
    fun applyProgramFrame(id: UUID, pos: Vec3, r: Float, g: Float, b: Float, a: Float, scale: Float,
                          snap: Boolean = false, height: Float = scale, yaw: Double? = null, pitch: Double? = null) {
        val rp = mutableParticle(id) ?: return
        val firstTakeover = !rp.takeover.hasPosition
        rp.takeover = ParticleTakeover.POSITION
        untrackScaleEase(rp) // 程序直写尺寸接管缓动
        trackBuffers.remove(id) // 程序接管位置，丢开 track 缓冲
        if (!ParticleOutput.position(pos.x, pos.y, pos.z)) {
            rp.formulaPositionHidden = true
            return
        }
        val recovered = rp.formulaPositionHidden
        rp.formulaPositionHidden = false
        val color = Color.of(r, g, b, a)
        val width = ParticleOutput.scale(scale.toDouble())
        val outputHeight = ParticleOutput.scale(height.toDouble())
        rp.setPositionDirect(pos, snap = recovered)
        rp.setColorDirect(color)
        rp.setScaleDirect(width, outputHeight)
        val atomic = firstTakeover || snap || recovered
        rp.frameBridge?.let {
            // 首次接管与显式瞬移必须原子：位置、宽高、颜色/透明度一起落地
            it.syncPosition(pos.x, pos.y, pos.z, atomic)
            if (rp.hasAppearanceCurve()) {
                syncAppearanceToBridge(rp, it, snap = atomic)
            } else {
                it.syncColor(color.r, color.g, color.b, color.a, atomic)
                it.syncScale(width, outputHeight, atomic)
            }
            it.syncMorphOrientation(yaw, pitch, atomic)
        }
    }

    /** 让到期程序的渲染端点停在当前值，保留尾迹和粒子年龄。 */
    internal fun holdProgramFrame(id: UUID) {
        val rp = mutableParticle(id) ?: return
        if (!rp.takeover.hasPosition) return
        rp.setPositionDirect(rp.currentPosition(), snap = true)
        rp.frameBridge?.holdFrame()
    }

    /** 当前有没有会发光的粒子；动态光照据此整段跳过，别为没有光的场面付收集成本。 */
    fun hasLightEmitters(): Boolean = !lightIndex.isEmpty

    /**
     * 所有发光粒子的列表（增量维护，不遍历全部粒子）。
     *
     * 每渲染帧都要用的话改用 [lightEmittersInto]：它写进调用方的列表，不再每帧新建。
     */
    fun getGlowingParticles(): List<RenderParticle> {
        if (lightIndex.isEmpty) return emptyList()
        val glowing = ArrayList<RenderParticle>(lightIndex.size)
        lightEmittersInto(glowing)
        return glowing
    }

    /**
     * 把发光粒子填进 [out]（先清空），复用调用方的列表，避免逐帧分配。
     *
     * 收尾那一帧（expiring）仍要参与采样，直到曲线末端真正到零；也不在这里按 alpha 预筛，
     * 出生淡入的中间值要在本帧按分数年龄算出来。
     */
    fun lightEmittersInto(out: MutableList<RenderParticle>) {
        out.clear()
        if (lightIndex.isEmpty) return
        lightIndex.forEach { id ->
            val p = particles[id]
            if (p != null && (p.isAlive() || p.isExpiring())) out.add(p)
        }
    }

    // 到渲染上限被拒的粒子：按时间窗汇总提示，避免每颗粒子刷一条日志
    private var capDropCount = 0
    private var capDropWarnedAt = 0L

    /**
     * 记录一次「渲染粒子上限已满」。每 10 秒最多提示一次并带上被丢的颗数——
     * 效果被截断时用户要能看到原因，而不是只看到半截画面。
     */
    internal fun noteRenderCapDrop() {
        capDropCount++
        val now = System.nanoTime()
        if (capDropWarnedAt != 0L && now - capDropWarnedAt < CAP_DROP_WARN_INTERVAL_NANOS) return
        val dropped = capDropCount
        capDropCount = 0
        capDropWarnedAt = now
        LOGGER.warn(
            translation("log.render.particle_limit").resolve(),
            ParticleDrawingConfig.CLIENT.maxRenderParticles.get(), dropped,
        )
    }

    companion object {
        private val LOGGER = org.apache.logging.log4j.LogManager.getLogger("ParticleDrawing")

        /** 上限提示的最小间隔（纳秒）。 */
        private const val CAP_DROP_WARN_INTERVAL_NANOS = 10_000_000_000L

        @Volatile
        private var INSTANCE: ClientParticleEngine? = null

        /**
         * 引擎 tick 序号：每次 [frameUpdate] 自增。桥接粒子用它把「上一 tick 的外观端点」
         * 只记一次，同一 tick 内被同步多次时 prev 仍是上一 tick 的值。
         */
        @Volatile
        private var tickSequence: Long = 0L

        /** 当前引擎 tick 序号。 */
        @JvmStatic
        fun tickSequence(): Long = tickSequence

        /** 零自转向量（缺省参数复用，避免每次分配）。 */
        val ZERO_SPIN = DoubleArray(3)

        fun init() { if (INSTANCE == null) INSTANCE = ClientParticleEngine() }
        @JvmStatic
        fun instance(): ClientParticleEngine? = INSTANCE
        @JvmStatic
        fun dispose() { INSTANCE = null }
    }
}

/**
 * 一颗粒子的只读观察快照，由 [ClientParticleEngine.forEachParticleSample] 填充并在回调间复用。
 *
 * 字段都是本渲染帧的实际值：位置按 partialTick 插值，alpha 来自桥接粒子的当前端点，
 * 尺寸已乘寿命曲线（动画/程序接管外观时不再叠乘）。观察方只读，不要保存这个对象。
 */
class ParticleSample internal constructor() {
    var id: UUID = UUID(0L, 0L)
        internal set
    var x: Double = 0.0
        internal set
    var y: Double = 0.0
        internal set
    var z: Double = 0.0
        internal set

    /** 实际透明度（含相邻 tick 插值与曲线乘数）。 */
    var alpha: Float = 1f
        internal set

    /** 视觉尺寸（编辑器单位；[scaleX]/[scaleY] 是四边形的两根渲染轴，Z 只存储）。 */
    var scaleX: Float = 1f
        internal set
    var scaleY: Float = 1f
        internal set
    var scaleZ: Float = 1f
        internal set

    /** 是否免光照（全亮）。 */
    var glowing: Boolean = false
        internal set

    /** 向外发出的光照等级（0-15）。 */
    var lightLevel: Int = 0
        internal set

    /** 当前有效光强（0-15；含透明度、尺寸与曲线包络）。 */
    var lightIntensity: Float = 0f
        internal set
}
