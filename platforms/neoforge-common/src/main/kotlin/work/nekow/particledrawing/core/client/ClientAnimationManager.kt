package work.nekow.particledrawing.core.client

import work.nekow.particledrawing.platform.toMinecraft


import work.nekow.particledrawing.platform.PlatformCompat
import net.minecraft.client.Minecraft
import net.minecraft.resources.Identifier
import net.minecraft.world.phys.Vec3
import work.nekow.particledrawing.animation.AnimationLoader
import work.nekow.particledrawing.animation.ClientAnimationPlayer
import work.nekow.particledrawing.animation.ParticleAnimation
import work.nekow.particledrawing.animation.PlaybackClock
import work.nekow.particledrawing.animation.ProcessClock
import work.nekow.particledrawing.animation.TrackPr
import work.nekow.particledrawing.animation.timelineLength
import work.nekow.particledrawing.math.Vec3 as CoreVec3
import work.nekow.particledrawing.animation.PdrawcReader
import work.nekow.particledrawing.api.Anchor
import work.nekow.particledrawing.api.EffectOptions
import work.nekow.particledrawing.api.EffectVarStore
import work.nekow.particledrawing.api.LocalParticleWorld
import work.nekow.particledrawing.api.playbackClock
import work.nekow.particledrawing.core.network.EffectRequestPayload
import work.nekow.particledrawing.core.network.PlayEffectPayload
import work.nekow.particledrawing.i18n.diagnosticSummary
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import kotlin.math.floor

/**
 * 客户端动画管理器：本地播放服务端下发的 .pdrawc 动画。
 * 普通粒子按 game tick 推进（20Hz）；函数对象 process 按渲染帧推进（[frameTick]），派生粒子按帧同步。
 */
object ClientAnimationManager {

    private class MountedParticle(val uuid: UUID = UUID.randomUUID(), var live: Boolean = false, var lastSeen: Long = 0L)

    private class LocalControl {
        val vars = EffectVarStore()
        val finishedCallbacks = mutableListOf<(UUID) -> Unit>()
        val paramCallbacks = mutableListOf<(UUID, String, String) -> Unit>()
    }

    private class Entry(
        val id: UUID,
        val player: ClientAnimationPlayer,
        val mounted: MutableMap<String, MountedParticle>,
        val animation: ParticleAnimation,
        // 播放原点（世界坐标）：摄像机预览姿态需加此偏移才与粒子同处一个世界
        val origin: Vec3,
        // 特效锚点解析器（null = 固定 origin 路径）
        val anchor: EffectAnchorResolver? = null,
        // 特效播放时钟（null = 按 gameTime 推进）
        val clock: PlaybackClock? = null,
        // 音频资产 → 播放器（按资产 id 索引；播放头进出区间时出声/暂停）
        val audioPlayers: MutableMap<String, AudioStreamPlayer> = HashMap(),
        // 渲染帧 process 时刻的单调游标（防止 partialTick 与播放头口径不一致时往回跳）
        val processClock: ProcessClock = ProcessClock(),
        val local: Boolean = false,
    ) {
        val textureNames = animationTextureNames(animation)
        val localControl = if (local) LocalControl() else null
        var resetAtTick = false
        var resetAtFrame = false
        var lastFrameMs = Double.NaN
        var syncPass = 0L
        var retryStaticMounts = anchor == null && player.isStatic() && mounted.values.any { !it.live }

        fun resetRenderHistory() {
            resetAtTick = true
            resetAtFrame = true
            ClientParticleEngine.instance()?.clearDetachedTrails(id)
        }

        fun stepMs(): Double = clock?.effectiveStepMs() ?: 50.0

        fun retire(engine: ClientParticleEngine, ids: Array<UUID>, atMs: Double, reset: Boolean) {
            if (reset) engine.destroyParticles(ids)
            else engine.finishParticles(ids) { partial ->
                ((player.timelineMs + partial.coerceIn(0f, 1f) * stepMs() - atMs) / 50.0).toFloat().coerceAtLeast(0f)
            }
        }
    }

    /** 同时播放的动画上限；恶意服务端可以用空动画刷条目，这里挡住。 */
    private const val MAX_ANIMATIONS = 256
    private const val MAX_EFFECT_CACHE = 64

    private val LOGGER = org.apache.logging.log4j.LogManager.getLogger("ParticleDrawing")

    private val entries = ConcurrentHashMap<UUID, Entry>()

    // 特效资源缓存：key → .pdrawc 字节（服务端下发后驻留，重复播放不再请求）
    private val effectCache = ConcurrentHashMap<Identifier, ByteArray>()

    // 缓存缺失的待播特效：收到 EffectDataPayload 后再真正开播
    private val pendingEffectPlays = PendingEffects()

    /** 一次播放的调试信息快照。 */
    data class DebugInfo(
        val animId: UUID,
        val particleCount: Int,
        val currentMs: Int,
        val maxMs: Int,
        val frameCount: Long,
        val lastAdvanceMillis: Double,
        val avgAdvanceMillis: Double,
    )

    /** 收集当前所有播放中动画的调试信息。 */
    @JvmStatic
    fun debugInfo(): List<DebugInfo> = entries.map { (id, e) ->
        DebugInfo(
            animId = id,
            particleCount = e.player.particleCount,
            currentMs = e.player.currentMsValue,
            maxMs = e.player.maxMsValue,
            frameCount = e.player.frameCount,
            lastAdvanceMillis = e.player.lastAdvanceNanos / 1_000_000.0,
            avgAdvanceMillis = e.player.avgAdvanceNanos / 1_000_000.0,
        )
    }

    /** 当前播放中的动画数量。 */
    @JvmStatic
    fun activeAnimationCount(): Int = entries.size

    /** 一次摄像机匹配结果（/pdraw camera 使用）。 */
    data class CameraTarget(
        val animationId: UUID,
        val cameraId: String,
        val cameraName: String,
        val pose: ClientAnimationPlayer.CameraPose,
        val origin: Vec3,
    )

    /**
     * 在所有播放中的动画里按 id 或 name 匹配一个摄像机，并返回其在当前 tick 的姿态与播放原点。
     * 无匹配或姿态求值失败时返回 null。
     */
    @JvmStatic
    fun findCamera(camIdOrName: String): CameraTarget? {
        for ((animId, e) in entries) {
            val cam = e.animation.cameras.firstOrNull { it.id == camIdOrName || it.name == camIdOrName } ?: continue
            val pose = cameraPose(e, cam.id) ?: continue
            return CameraTarget(animId, cam.id, cam.name, pose, e.origin)
        }
        return null
    }

    /** 列出所有播放中动画的摄像机 id 与 name（供 /pdraw camera 参数补全）。 */
    @JvmStatic
    fun listCameras(): List<String> {
        val out = LinkedHashSet<String>()
        for ((_, e) in entries) {
            for (cam in e.animation.cameras) {
                out.add(cam.id)
                out.add(cam.name)
            }
        }
        return out.toList()
    }

    /** 开始本地播放一个动画（解析 .pdrawc 字节并验签，失败则拒绝播放）。 */
    @JvmStatic
    fun play(animationId: UUID, data: ByteArray, origin: Vec3, startGameTick: Long) {
        val animation = try {
            AnimationLoader.parse(data)
        } catch (error: Exception) {
            LOGGER.warn("[ParticleDrawing] failed to parse animation {}: {}", animationId, error.message)
            return
        }
        play(animationId, animation, origin, startGameTick)
    }

    /** 开始本地播放一个代码生成的 [ParticleAnimation]（结构化载荷，不验签）。 */
    @JvmStatic
    fun play(animationId: UUID, animation: ParticleAnimation, origin: Vec3, startGameTick: Long) {
        if (entries[animationId]?.local == true) return
        if (!entries.containsKey(animationId) && entries.values.count { !it.local } >= MAX_ANIMATIONS) {
            LOGGER.warn("[ParticleDrawing] animation limit reached ({}); dropping {}", MAX_ANIMATIONS, animationId)
            return
        }
        // 服务端在维度切换/重生/重连后会重发同一播放：先清理旧条目与其粒子，再重建
        if (entries.containsKey(animationId)) stopInternal(animationId)

        // 服务端权威进度：以当前维度 gameTime 计算起始帧
        val currentGameTick = Minecraft.getInstance().level?.gameTime ?: startGameTick
        val player: ClientAnimationPlayer
        val mounted = HashMap<String, MountedParticle>()
        try {
            player = ClientAnimationPlayer(animation, origin, startGameTick, currentGameTick)
            preloadTextures(animation)
            for (state in player.currentStates()) {
                // st 门控：未出场粒子不生成（隐藏 = 渲染管线中不存在）
                if (!state.visible) continue
                val member = MountedParticle()
                mounted[state.id] = member
                ClientParticleEngine.instance()?.let { spawnState(it, member, state, animationId) }
            }
        } catch (error: Exception) {
            ClientParticleEngine.instance()?.destroyParticles(mounted.values.map { it.uuid }.toTypedArray())
            releaseUnusedEmbeddedTextures(animationTextureNames(animation))
            // 脚本/资源字段异常（非 OOM）只在这一次播放里失败，不能让客户端主线程抛出。
            LOGGER.warn("[ParticleDrawing] failed to build animation {}: {}", animationId, error.message)
            return
        }
        entries[animationId] = Entry(animationId, player, mounted, animation, origin)
        initAudioPlayers(animationId, animation)
    }

    /** 为一次播放的音频资产建立播放器（解码失败/无资产时为空）。 */
    private fun initAudioPlayers(animId: UUID, animation: ParticleAnimation) {
        val entry = entries[animId] ?: return
        for (a in animation.audioAssets) {
            val ap = AudioStreamPlayer(a)
            if (ap.available()) entry.audioPlayers[a.id] = ap
            else ap.close()
        }
    }

    /** 收到 PlayEffectPayload：缓存命中直接开播，否则请求服务端下发字节并挂起。 */
    @JvmStatic
    fun playEffect(payload: PlayEffectPayload) {
        if (entries[payload.playbackId]?.local == true) return
        if (entries.containsKey(payload.playbackId)) stopInternal(payload.playbackId)
        val cached = effectCache[payload.key]
        if (cached == null) {
            val accepted = pendingEffectPlays.enqueue(payload) { PlatformCompat.sendToServer(EffectRequestPayload(it)) }
            if (!accepted) LOGGER.warn("[ParticleDrawing] pending effect limit reached; dropping {}", payload.playbackId)
            return
        }
        pendingEffectPlays.cancel(payload.playbackId)
        startEffect(payload, cached)
    }

    /** 收到服务端下发的特效字节：验签缓存，并开播所有等待该 key 的挂起播放。 */
    @JvmStatic
    fun onEffectData(key: Identifier, data: ByteArray) {
        val ready = pendingEffectPlays.take(key)
        if (!PdrawcReader.verify(data)) {
            LOGGER.warn("[ParticleDrawing] effect data failed signature verification: {}", key)
            return
        }
        if (effectCache.size < MAX_EFFECT_CACHE || effectCache.containsKey(key)) effectCache[key] = data
        for (pending in ready) startEffect(pending.payload, data, pending)
    }

    /** 纯客户端本地播放入口（ClientEffects 使用）。 */
    @JvmStatic
    fun playLocal(playbackId: UUID, animation: ParticleAnimation, anchor: Anchor, options: EffectOptions) {
        val level = checkNotNull(Minecraft.getInstance().level)
        LocalParticleWorld.requireCurrent(level)
        if (entries.containsKey(playbackId)) return
        playAnchored(playbackId, animation.localPlaybackCopy(playbackId), anchor, options, level.gameTime, local = true)
    }

    /** 更新可移动锚点（锚点更新包逐条调用）。 */
    @JvmStatic
    fun updateAnchor(playbackId: UUID, pos: Vec3, velocity: Vec3) {
        entries[playbackId]?.takeUnless { it.local }?.anchor?.updateMovable(pos, velocity)
            ?: pendingEffectPlays[playbackId]?.move(pos, velocity)
    }

    /** 应用服务端权威时钟同步（seek/暂停/变速）。 */
    @JvmStatic
    fun applyClockSync(playbackId: UUID, position: Double, playing: Boolean, speed: Double, seek: Boolean = false) {
        val entry = entries[playbackId]
        if (entry?.local == true) return
        val clock = entry?.clock ?: pendingEffectPlays[playbackId]?.clock ?: return
        if (seek) entry?.resetRenderHistory()
        clock.position = position
        clock.playing = playing
        clock.speed = speed
    }

    /** 跳转到时间轴毫秒位置（纯本地）。 */
    @JvmStatic
    fun seekLocal(playbackId: UUID, ms: Double) {
        val entry = localEntry(playbackId) ?: return
        val clock = entry.clock ?: return
        clock.position = ms
        entry.resetRenderHistory()
    }

    @JvmStatic
    fun pauseLocal(playbackId: UUID) {
        localEntry(playbackId)?.clock?.playing = false
    }

    @JvmStatic
    fun resumeLocal(playbackId: UUID) {
        localEntry(playbackId)?.clock?.playing = true
    }

    @JvmStatic
    fun setSpeedLocal(playbackId: UUID, speed: Double) {
        localEntry(playbackId)?.clock?.speed = speed
    }

    @JvmStatic
    fun isActive(playbackId: UUID): Boolean = entries.containsKey(playbackId)

    fun isLocalActive(playbackId: UUID): Boolean = entries[playbackId]?.local == true

    private fun localEntry(id: UUID): Entry? {
        val entry = entries[id]?.takeIf { it.local } ?: return null
        LocalParticleWorld.requireCurrent(checkNotNull(Minecraft.getInstance().level))
        return entry
    }

    internal fun updateAnchorLocal(id: UUID, pos: Vec3, velocity: Vec3) {
        localEntry(id)?.anchor?.updateMovable(pos, velocity)
    }

    internal fun updateVariableLocal(id: UUID, name: String, value: String) {
        val entry = localEntry(id) ?: return
        val control = entry.localControl ?: return
        control.vars.set(name, value)
        entry.player.updateVariable(name, value)
        for (callback in control.paramCallbacks.toList()) invokeLocalCallback { callback(id, name, value) }
    }

    internal fun getParamLocal(id: UUID, name: String): Double? = localEntry(id)?.localControl?.vars?.getDouble(name)

    internal fun onFinishedLocal(id: UUID, callback: (UUID) -> Unit) {
        localEntry(id)?.localControl?.finishedCallbacks?.add(callback)
    }

    internal fun onParamChangedLocal(id: UUID, callback: (UUID, String, String) -> Unit) {
        localEntry(id)?.localControl?.paramCallbacks?.add(callback)
    }

    internal fun stopLocal(id: UUID) {
        if (localEntry(id) != null) stopInternal(id, notify = true)
    }

    private fun invokeLocalCallback(action: () -> Unit) {
        try {
            action()
        } catch (error: Exception) {
            LOGGER.warn("[ParticleDrawing] local effect callback failed: {}", error.diagnosticSummary())
        }
    }

    private fun startEffect(payload: PlayEffectPayload, data: ByteArray, pending: PendingEffects.Play? = null) {
        val animation = try {
            AnimationLoader.parse(data)
        } catch (error: Exception) {
            LOGGER.warn("[ParticleDrawing] failed to parse effect {}: {}", payload.key, error.diagnosticSummary())
            return
        }
        val clock = pending?.clock ?: payload.options.playbackClock()
        val duration = animation.timelineLength()
        if (!(payload.options.loop() ?: animation.loop) && duration > 0 && clock.position >= duration) return
        pending?.variables?.replay { name, value ->
            for (fx in animation.functions) fx.vars[name]?.let {
                it.base = value.toDouble()
                it.kf = emptyList()
            }
        }
        playAnchored(payload.playbackId, animation, pending?.anchor ?: payload.anchor,
            payload.options, payload.startGameTick, clock)
    }

    /**
     * 锚定播放：播放器输出本地坐标（origin=ZERO），渲染层每 tick 用锚点解析器映射到世界坐标。
     * 播放器时间轴由 [PlaybackClock] 驱动，支持从指定 tick 开始、暂停、变速与任意 seek。
     */
    private fun playAnchored(
        playbackId: UUID,
        animation: ParticleAnimation,
        anchor: Anchor,
        options: EffectOptions,
        startGameTick: Long,
        clock: PlaybackClock = options.playbackClock(),
        local: Boolean = false,
    ) {
        if (entries[playbackId]?.local == true) return
        if (!entries.containsKey(playbackId) && entries.values.count { it.local == local } >= MAX_ANIMATIONS) {
            LOGGER.warn("[ParticleDrawing] animation limit reached ({}); dropping {}", MAX_ANIMATIONS, playbackId)
            return
        }
        if (entries.containsKey(playbackId)) stopInternal(playbackId)

        val loop = options.loop() ?: animation.loop
        val rawMs = floor(clock.position).toLong()
        val currentGameTick = Minecraft.getInstance().level?.gameTime ?: startGameTick
        val player: ClientAnimationPlayer
        try {
            player = ClientAnimationPlayer(animation, CoreVec3.ZERO, startGameTick, currentGameTick, loop, rawMs)
        } catch (error: Exception) {
            LOGGER.warn("[ParticleDrawing] failed to build effect {}: {}", playbackId, error.message)
            return
        }
        val resolver = EffectAnchorResolver(anchor, options.scale())
        Minecraft.getInstance().level?.let(resolver::resolveEntity)

        val mounted = HashMap<String, MountedParticle>()
        try {
            preloadTextures(animation)
            for (state in player.currentStates()) {
                if (!state.visible) continue
                val member = MountedParticle()
                mounted[state.id] = member
                ClientParticleEngine.instance()?.let { spawnState(it, member, state, playbackId, resolver, clock) }
            }
        } catch (error: Exception) {
            ClientParticleEngine.instance()?.destroyParticles(mounted.values.map { it.uuid }.toTypedArray())
            releaseUnusedEmbeddedTextures(animationTextureNames(animation))
            LOGGER.warn("[ParticleDrawing] failed to mount effect {}: {}", playbackId, error.diagnosticSummary())
            return
        }
        entries[playbackId] = Entry(playbackId, player, mounted, animation, Vec3.ZERO, resolver, clock, local = local)
        initAudioPlayers(playbackId, animation)
    }

    /**
     * 客户端世界卸载（切换维度/重生/退出世界）时清理全部本地播放，之后等服务端重发重建。
     */
    @JvmStatic
    fun onClientLevelUnload() {
        CameraController.clearAllFreeCameras()
        pendingEffectPlays.cancel(null)
        if (entries.isEmpty()) {
            // 即使没有播放条目，也解除可能残留的摄像机预览（姿态属于旧世界）
            CameraController.detach()
            return
        }
        for (id in entries.keys) stopInternal(id)
        CameraController.detach()
    }

    /** 换连接时清掉上一台服务器的特效缓存与待播队列（缓存字节属于旧服）。 */
    @JvmStatic
    fun clearNetworkCaches() {
        pendingEffectPlays.cancel(null)
        effectCache.clear()
    }

    /** 重载所有正在播放动画的内嵌贴图与已登记的程序化贴图（/pdraw reload 使用）。 */
    @JvmStatic
    fun reloadTextures() {
        val mc = Minecraft.getInstance()
        if (mc.isSameThread) reloadTexturesNow() else mc.execute { reloadTexturesNow() }
    }

    private fun reloadTexturesNow() {
        TextureCache.clear()
        for ((_, entry) in entries) {
            preloadTextures(entry.animation)
        }
        // 程序化贴图（registerTexture 登记的）也一并重载
        ClientTextureSyncManager.reloadAll()
    }

    /** 每客户端 tick 推进所有动画并同步渲染。 */
    @JvmStatic
    fun tick() {
        // 玩家死亡/重生阶段退出摄像机预览，否则相机会固定在远离重生点的动画姿态上。
        if (CameraController.isActive()) {
            val mc = Minecraft.getInstance()
            val player = mc.player
            if (player == null || player.isDeadOrDying) CameraController.detach()
        }
        // 服务端权威进度时钟：维度 gameTime
        val level = Minecraft.getInstance().level ?: return
        val gameTick = level.gameTime
        pendingEffectPlays.tick()
        val toStop = mutableListOf<UUID>()
        for ((animId, entry) in entries) {
            val alive = if (entry.clock != null) {
                entry.clock.advanceLongRunning()
                entry.player.tickExternal(floor(entry.clock.position).toLong())
            } else {
                entry.player.tick(gameTick)
            }
            if (alive) {
                entry.anchor?.resolveEntity(level)
                // 静态动画（粒子状态恒定）跳过每刻的渲染同步；锚定播放即使静态也必须同步（锚点会动）
                if (!entry.player.isStatic() || entry.anchor != null) sync(entry)
                else if (entry.retryStaticMounts && (ClientParticleEngine.instance()?.availableCapacity() ?: 0) > 0) {
                    sync(entry)
                    entry.retryStaticMounts = entry.mounted.values.any { !it.live }
                }
                syncAudio(entry)
            } else {
                toStop.add(animId)
            }
        }
        for (id in toStop) stopInternal(id, notify = true)
        updateCameraPreview()
    }

    /**
     * 每渲染帧推进函数对象 process：目标时刻 = 当前权威毫秒 + partialTick 的帧内毫秒，
     * 经 [ProcessClock] 单调化。process 每帧执行；frameSync=true 的派生粒子按帧同步，
     * 普通粒子与其余派生粒子由游戏 tick 推进。
     *
     * partialTick 与播放头不是同一套时钟，frozen 帧、暂停恢复、tickrate 变化都可能给出倒退值；
     * 只有播放头本身回退（循环回卷 / seek）才跟着倒退。
     */
    @JvmStatic
    fun frameTick(partialTick: Float) {
        if (entries.isEmpty()) return
        val p = if (partialTick.isFinite()) partialTick.coerceIn(0f, 1f).toDouble() else 0.0
        for ((_, entry) in entries) {
            val player = entry.player
            if (player.isStatic() || player.isFinished()) continue
            val step = entry.stepMs()
            val t = entry.processClock.next(player.timelineMs, p, step, player.maxMsValue)
            if (step == 0.0 && t == entry.lastFrameMs && !entry.resetAtFrame) continue
            player.advanceFrame(t)
            entry.lastFrameMs = t
            if (player.hasFrameSyncedParticles()) {
                syncDerivedFrame(entry, t)
            } else {
                entry.resetAtFrame = false
            }
        }
    }

    /**
     * 直写桥接粒子时是否关闭 tick 间插值（`xo/yo/zo` 与 `x/y/z` 写同值）。
     *
     * 派生粒子的位置由脚本 process 逐渲染帧整体重写，插值会把相邻两幅图形混成重影，因此一律关闭；
     * 普通粒子的位置来自 tick 量化的轨道求值，保留插值才能按渲染帧率平滑。
     */
    @JvmStatic
    fun snapDirectWrite(derived: Boolean): Boolean = derived

    /** 每渲染帧同步 frameSync=true 的派生粒子。 */
    private fun syncDerivedFrame(entry: Entry, atMs: Double) {
        val engine = ClientParticleEngine.instance() ?: return
        syncStates(engine, entry, atMs, frame = true, reset = entry.resetAtFrame)
        entry.resetAtFrame = false
    }

    private fun updateCameraPreview() {
        val animId = CameraController.activeAnimationId() ?: run { CameraController.updatePose(null); return }
        val entry = entries[animId] ?: run { CameraController.detach(); return }
        val camId = CameraController.activeCameraId() ?: return
        CameraController.updatePose(cameraPose(entry, camId))
    }

    private fun cameraPose(entry: Entry, cameraId: String): ClientAnimationPlayer.CameraPose? {
        val pose = entry.player.cameraPoseAt(cameraId, entry.player.timelineMs.toDouble()) ?: return null
        val resolver = entry.anchor?.takeIf { entry.local } ?: return pose
        fun world(vector: DoubleArray): DoubleArray {
            val position = resolver.apply(Vec3(vector[0], vector[1], vector[2]))
            return doubleArrayOf(position.x, position.y, position.z)
        }
        return pose.copy(pos = world(pose.pos), target = world(pose.target))
    }

    /** 更新某次播放的变量。 */
    @JvmStatic
    fun updateVariable(animationId: UUID, name: String, value: String) {
        entries[animationId]?.takeUnless { it.local }?.player?.updateVariable(name, value)
            ?: pendingEffectPlays[animationId]?.variables?.update(name, value)
    }

    /** 停止一次或全部播放。 */
    @JvmStatic
    fun stop(animationId: UUID?) {
        pendingEffectPlays.cancel(animationId)
        if (animationId == null) {
            for ((id, entry) in entries) if (!entry.local) stopInternal(id)
        } else {
            if (entries[animationId]?.local != true) stopInternal(animationId)
        }
    }

    private fun sync(entry: Entry) {
        if (entry.player.consumeJustLooped()) entry.resetRenderHistory()
        val engine = ClientParticleEngine.instance() ?: return
        syncStates(engine, entry, entry.player.timelineMs.toDouble(), frame = false, reset = entry.resetAtTick)
        entry.resetAtTick = false
    }

    private fun syncStates(engine: ClientParticleEngine, entry: Entry, atMs: Double, frame: Boolean, reset: Boolean) {
        val player = entry.player
        val pass = ++entry.syncPass
        for (state in player.currentStates()) {
            if ((state.derived && player.isFrameSyncDerived(state.id)) != frame) continue
            val member = entry.mounted[state.id]
            if (member == null) {
                if (state.visible) {
                    val created = MountedParticle(lastSeen = pass)
                    entry.mounted[state.id] = created
                    spawnState(engine, created, state, entry.id, entry.anchor, entry.clock)
                }
                continue
            }

            member.lastSeen = pass
            val uuid = member.uuid
            if (!state.visible) {
                if (member.live) {
                    entry.retire(engine, arrayOf(uuid), atMs, reset)
                    member.live = false
                }
            } else if (!member.live) {
                if (engine.availableCapacity() > 0) spawnState(engine, member, state, entry.id, entry.anchor, entry.clock)
            } else {
                val local = state.pos.toMinecraft()
                val pos = entry.anchor?.apply(local) ?: local
                engine.updateParticleDirectArray(
                    uuid, pos, state.color, state.scale, state.glowing, state.lightLevel,
                    snap = snapDirectWrite(state.derived) || reset,
                    billboard = state.billboard, spin = state.spin, spinLocal = state.spinLocal, resetEffects = reset,
                )
                engine.updateScriptLight(uuid, state.lightShape, state.lightIntensity)
                engine.updateParticleUv(uuid, state.uv)
            }
        }

        // 只摘掉由当前时钟负责且已经从求值结果消失的状态。
        val removed = ArrayList<UUID>()
        val iterator = entry.mounted.entries.iterator()
        while (iterator.hasNext()) {
            val (id, particle) = iterator.next()
            if (particle.lastSeen == pass || player.isFrameSyncDerived(id) != frame) continue
            removed.add(particle.uuid)
            iterator.remove()
        }
        if (removed.isNotEmpty()) entry.retire(engine, removed.toTypedArray(), atMs, reset)
    }

    private fun stopInternal(animationId: UUID, notify: Boolean = false) {
        val entry = entries.remove(animationId) ?: return
        if (CameraController.activeAnimationId() == animationId) CameraController.detach()
        ClientParticleEngine.instance()?.let { engine ->
            engine.destroyParticles(entry.mounted.values.map { it.uuid }.toTypedArray())
            engine.clearDetachedTrails(animationId)
        }
        for (ap in entry.audioPlayers.values) ap.close()
        releaseUnusedEmbeddedTextures(entry.textureNames)
        entry.localControl?.let { control ->
            if (notify) for (callback in control.finishedCallbacks) invokeLocalCallback { callback(animationId) }
            control.finishedCallbacks.clear()
            control.paramCallbacks.clear()
        }
    }

    /** 音频播放位置与内容位置的漂移上限（毫秒）：超过就按内容位置 seek 回来。 */
    private const val AUDIO_DRIFT_SEEK_MS = 150.0

    /**
     * 每 tick 同步音频：按内容本地毫秒判断是否出声，算出淡入淡出包络后的音量、声像与倍速；
     * 漂移超阈值时按内容位置 seek。
     */
    private fun syncAudio(entry: Entry) {
        if (entry.audioPlayers.isEmpty()) return
        val player = entry.player
        val t = player.timelineMs.toDouble()
        for (a in entry.animation.audioAssets) {
            val ap = entry.audioPlayers[a.id] ?: continue
            val owner = "a:" + a.id
            val speedProp = player.audioProp(owner, TrackPr.SPEED, a.speed, t)
            val rate = audioSpeedOf(speedProp).coerceIn(0.25, 4.0)
            // 未钳制的内容位置决定是否在窗口内，钳制后的用于查表与淡入淡出
            val localRaw = (t - a.st) * rate
            val local = localRaw.coerceIn(0.0, a.durMs.toDouble())
            val inWindow = localRaw >= 0.0 && localRaw < a.durMs
            var fade = 1.0
            val fadeIn = player.audioProp(owner, TrackPr.FADE_IN, a.fadeIn.toDouble(), t)
            val fadeOut = player.audioProp(owner, TrackPr.FADE_OUT, a.fadeOut.toDouble(), t)
            val dur = a.durMs.toDouble()
            if (fadeIn > 0) fade = minOf(fade, local / fadeIn)
            if (fadeOut > 0 && dur > 0) fade = minOf(fade, (dur - local) / fadeOut)
            fade = fade.coerceIn(0.0, 1.0)
            val gain = player.audioProp(owner, TrackPr.VOL, a.vol, t).coerceIn(0.0, 2.0) * fade
            val pan = player.audioProp(owner, TrackPr.PAN, a.pan, t).coerceIn(-1.0, 1.0)
            var seek: Double? = null
            if (inWindow && Math.abs(ap.positionMs() - local) > AUDIO_DRIFT_SEEK_MS) seek = local
            val playbackRate = entry.stepMs() / 50.0
            ap.update(inWindow && playbackRate > 0.0, seek, gain.toFloat().coerceIn(0f, 2f), pan.toFloat(),
                (rate * playbackRate).toFloat())
        }
    }

    /** 倍速兜底：非有限值或 <=0 一律按 1。 */
    private fun audioSpeedOf(speed: Double): Double = if (speed.isFinite() && speed > 0.0) speed else 1.0

    private fun spawnState(
        engine: ClientParticleEngine,
        member: MountedParticle,
        state: ClientAnimationPlayer.ParticleState,
        owner: UUID,
        resolver: EffectAnchorResolver? = null,
        clock: PlaybackClock? = null,
    ) {
        val uuid = member.uuid
        val pos = resolver?.apply(state.pos.toMinecraft()) ?: state.pos.toMinecraft()
        val emitsLight = state.lightShape != null || state.glowing && state.lightLevel > 0 ||
            state.lightIntensity != 1f
        engine.spawnParticle(
            uuid, pos.x, pos.y, pos.z,
            state.color.r, state.color.g, state.color.b, state.color.a,
            state.scale[0], -1, null, state.glowing, state.lightLevel, state.uv,
            state.billboard, state.spin, state.spinLocal, state.additive, state.scale,
            lightIntensity = state.lightIntensity, lightShape = state.lightShape,
            emitsLight = emitsLight,
        )
        // 达到渲染上限时引擎会拒绝出生。保留同一 UUID，腾出容量后再挂载。
        if (!engine.containsParticle(uuid)) return
        member.live = true
        engine.configureAnimationAppearance(uuid, state.renderOptions)
        engine.configureRenderEffects(uuid, state.renderOptions, trailOwner = owner, clock = clock)
    }

    private fun preloadTextures(animation: ParticleAnimation) {
        val mc = Minecraft.getInstance()
        if (!mc.isSameThread) {
            mc.execute { preloadTextures(animation) }
            return
        }
        for (texName in animation.textures) {
            val bytes = animation.texData[texName] ?: continue
            try {
                TextureCache.loadEmbedded(texName, bytes)
            } catch (error: Exception) {
                LOGGER.warn("[ParticleDrawing] failed to preload texture {}: {}", texName, error.diagnosticSummary())
            }
        }
    }

    private fun releaseUnusedEmbeddedTextures(candidates: Set<String>) {
        if (candidates.isEmpty()) return
        val mc = Minecraft.getInstance()
        if (!mc.isSameThread) {
            mc.execute { releaseUnusedEmbeddedTextures(candidates) }
            return
        }
        val activeNames = HashSet<String>()
        for (entry in entries.values) {
            for (name in candidates) if (name in entry.textureNames) activeNames.add(name)
        }
        TextureCache.releaseUnusedEmbedded(candidates, activeNames)
    }
}

internal fun animationTextureNames(animation: ParticleAnimation): Set<String> = buildSet {
    addAll(animation.textures)
    for (particle in animation.particles) particle.uv?.texture?.let { add(it) }
    for (fx in animation.functions) fx.uv?.texture?.let { add(it) }
    for (uv in animation.groupUV.values) uv.texture?.let { add(it) }
}

