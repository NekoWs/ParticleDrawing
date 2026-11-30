package work.nekow.particledrawing.core.client

import work.nekow.particledrawing.platform.PlatformCompat
import net.minecraft.client.Minecraft
import net.minecraft.client.multiplayer.ClientLevel
import net.neoforged.api.distmarker.Dist
import net.neoforged.bus.api.SubscribeEvent
import net.neoforged.fml.common.EventBusSubscriber
import net.neoforged.neoforge.client.event.ClientTickEvent
import net.neoforged.neoforge.client.event.RenderFrameEvent
import net.neoforged.neoforge.client.event.ViewportEvent
import net.neoforged.neoforge.event.level.LevelEvent
import net.neoforged.neoforge.event.tick.PlayerTickEvent
import work.nekow.particledrawing.ParticleDrawing
import work.nekow.particledrawing.config.ParticleDrawingConfig
import work.nekow.particledrawing.lighting.DynamicLightManager

// 客户端粒子渲染处理器：每 game tick 更新粒子引擎缓动，速度积分与缓动轮转对时间敏感，不能按渲染帧推进；
// 每渲染帧推进函数对象 process、同步帧级同步派生粒子并刷新动态光照；
// 普通粒子与编排动画程序仍按 game tick 推进，避免按渲染帧全量重算。
@EventBusSubscriber(modid = ParticleDrawing.MODID, value = [Dist.CLIENT])
@Suppress("unused")
object ParticleRenderHandler {
    private val diagnosticLogTimes = java.util.concurrent.ConcurrentHashMap<String, Long>()
    private const val DIAGNOSTIC_LOG_INTERVAL_NANOS = 5_000_000_000L

    init {
        // 把 core 的动画/脚本/音频诊断接到客户端日志；同一错误 5 秒内只落一行，环形缓冲供 debug 命令读取。
        work.nekow.particledrawing.diagnostics.Diagnostics.sink = sink@{ record ->
            val key = "${record.level}:${record.source}:${record.message}"
            val now = System.nanoTime()
            var shouldLog = false
            diagnosticLogTimes.compute(key) { _, previous ->
                if (previous == null || now - previous >= DIAGNOSTIC_LOG_INTERVAL_NANOS) {
                    shouldLog = true
                    now
                } else previous
            }
            if (diagnosticLogTimes.size > 512) {
                diagnosticLogTimes.entries.removeIf { now - it.value >= DIAGNOSTIC_LOG_INTERVAL_NANOS }
            }
            if (!shouldLog) return@sink
            when (record.level) {
                work.nekow.particledrawing.diagnostics.DiagnosticLevel.ERROR ->
                    LOGGER.error("[PD-diag:{}] {} ({})", record.source, record.message, record.detail ?: "")
                work.nekow.particledrawing.diagnostics.DiagnosticLevel.WARN ->
                    LOGGER.warn("[PD-diag:{}] {} ({})", record.source, record.message, record.detail ?: "")
                work.nekow.particledrawing.diagnostics.DiagnosticLevel.INFO ->
                    LOGGER.info("[PD-diag:{}] {} ({})", record.source, record.message, record.detail ?: "")
            }
        }
    }

    private val LOGGER = org.apache.logging.log4j.LogManager.getLogger("ParticleDrawing")

    private var engineInitialized = false

    // 上次推进引擎时的关卡 gameTime：还是同一个值就说明这一 tick 关卡没走，引擎也不许动
    private var lastLevelGameTime = Long.MIN_VALUE

    // —— 性能日志（配置 debugLogFps，默认关）——
    // 帧时间只在渲染帧口径上量：renderFrame 每帧一次，比客户端 tick 更接近玩家体感。
    private var perfWindowStartNanos = 0L
    private var perfLastFrameNanos = 0L
    private var perfFrames = 0
    private var perfSumMs = 0.0
    private var perfWorstMs = 0.0
    private val PERF_WINDOW_NANOS = 5_000_000_000L

    /**
     * 客户端 game tick 事件处理（约 20Hz）：粒子引擎的延迟初始化与缓动同步。
     * 速度积分与缓动轮转只能按 game tick 推进，不能按渲染帧重写桥接粒子的 xo/x，
     * 否则每帧改写会把插值端点折叠成同值对，破坏 partialTick 扫掠。
     *
     * 只在该 tick 关卡真的走过时推进：单人按 Esc 暂停时关卡不 tick（原版 particleEngine.tick
     * 同样被跳过），引擎若照跑，速度与力驱动的粒子会在服务端冻结期间沿最后速度继续外推。
     */
    @SubscribeEvent
    @JvmStatic
    @Suppress("UNUSED_PARAMETER")
    fun onClientTick(event: ClientTickEvent.Post) {
        if (!engineInitialized) {
            ClientParticleEngine.init()
            engineInitialized = true
        }

        val level = Minecraft.getInstance().level ?: return
        val gameTime = level.gameTime
        if (gameTime == lastLevelGameTime) return
        lastLevelGameTime = gameTime

        val engine = ClientParticleEngine.instance() ?: return
        val t0 = System.nanoTime()
        engine.frameUpdate()
        // 单刻推进超时就留一行：巨量粒子卡顿时，这行直接指到引擎推进而不是渲染
        val ms = (System.nanoTime() - t0) / 1_000_000.0
        if (ParticleDrawingConfig.CLIENT.debugLogFps.get() && ms > 50.0) {
            LOGGER.info("[PD-perf] tick={}ms particles={}", String.format("%.1f", ms), engine.activeCount())
        }
    }

    /**
     * 每渲染帧推进函数对象 process 并同步帧级同步派生粒子，再刷新动态光照，
     * 使光源位置取本帧最新的粒子位置。普通粒子不在此路径推进。
     */
    @SubscribeEvent
    @JvmStatic
    @Suppress("UNUSED_PARAMETER")
    fun onRenderFrame(event: RenderFrameEvent.Pre) {
        ParticleGeometryBudget.beginFrame()
        val partialTick = event.partialTick.getGameTimeDeltaPartialTick(false)
        ClientGpuParticles.partialTick = partialTick
        ClientAnimationManager.frameTick(partialTick)
        ClientParticleKeyframes.advance()
        // 运行时发射器：按渲染帧而不是 tick 推进里程/时间
        ClientEmitterManager.frameTick(partialTick)

        val engine = ClientParticleEngine.instance() ?: return
        ShaderCompat.refreshFrame()
        // 带寿命曲线的粒子：按本帧分数年龄刷新颜色与缩放，只改外观，不动位置插值端点
        engine.frameSyncCurves(partialTick)
        // 正在 resize 的粒子：尺寸也按分数刻采样，Bridge 与观察入口保持一致
        engine.frameSyncScaleEases(partialTick)
        DynamicLightManager.renderDynamicLights(engine, partialTick)
        sampleFrameTime(engine)
    }

    /**
     * 性能日志：窗口内统计帧数与帧时间，每 5 秒打一行。
     *
     * 只量「渲染帧到渲染帧」的墙钟间隔，含渲染、引擎推进与 GC；`worst` 是最长那一帧，
     * 粘帧从这里看，不看平均。开关是配置项，默认关，正常游玩不产生任何日志。
     */
    private fun sampleFrameTime(engine: ClientParticleEngine) {
        if (!ParticleDrawingConfig.CLIENT.debugLogFps.get()) {
            perfWindowStartNanos = 0L
            perfLastFrameNanos = 0L
            return
        }
        val now = System.nanoTime()
        val last = perfLastFrameNanos
        perfLastFrameNanos = now
        if (last == 0L) {
            perfWindowStartNanos = now
            return
        }
        val ms = (now - last) / 1_000_000.0
        perfFrames++
        perfSumMs += ms
        if (ms > perfWorstMs) perfWorstMs = ms
        val elapsed = now - perfWindowStartNanos
        if (elapsed < PERF_WINDOW_NANOS) return

        val seconds = elapsed / 1e9
        LOGGER.info(
            "[PD-perf] fps={} frames={} avg={}ms worst={}ms | particles={} lights={}",
            String.format("%.1f", perfFrames / seconds),
            perfFrames,
            String.format("%.2f", perfSumMs / perfFrames),
            String.format("%.2f", perfWorstMs),
            engine.activeCount(),
            DynamicLightManager.sourceCount(),
        )
        perfWindowStartNanos = now
        perfFrames = 0
        perfSumMs = 0.0
        perfWorstMs = 0.0
    }

    // 玩家 game tick 事件（约 20Hz）：只在本地玩家的 tick 里推进一次，PlayerTickEvent 对每个在场玩家各触发一次。
    // 编排动画程序在实体本 tick 移动完成后取值，写一对干净的桥接插值端点交给渲染端用 partialTick 平滑扫掠，同时推进本地动画时间轴。
    @SubscribeEvent
    @JvmStatic
    @Suppress("UNUSED_PARAMETER")
    fun onPlayerTick(event: PlayerTickEvent.Post) {
        if (!event.entity.level().isClientSide) return
        val mc = Minecraft.getInstance()
        if (event.entity !== mc.player) return
        ClientAnimationManager.tick()
        ClientAnimationProgramManager.tick()
    }

    /**
     * 客户端世界卸载（切换维度 / 重生 / 退出）：旧 ClientLevel 的 ParticleEngine 随之销毁，
     * 本地动画播放的桥接粒子不可恢复，清空播放条目，等服务端在玩家到达新世界后
     * 重发 PlayAnimationPayload 再重建。
     */
    @SubscribeEvent
    @JvmStatic
    @Suppress("UNUSED_PARAMETER")
    fun onClientLevelUnload(event: LevelEvent.Unload) {
        if (event.level is ClientLevel) {
            // 换关卡后 gameTime 从新世界重新计，旧值留着会误判成本 tick 没走
            lastLevelGameTime = Long.MIN_VALUE
            ClientAnimationManager.onClientLevelUnload()
            ClientParticleKeyframes.clear()
            // 发射器声明随旧关卡一起作废，服务端会在新维度补发
            ClientEmitterManager.clearAll()
            // 旧关卡的粒子桥接已随 ParticleEngine 销毁，编排程序留着只会空转
            ClientAnimationProgramManager.clearAll()
            ClientParticleEngine.instance()?.clearAll()
            // 旧世界的光源表与受光缓存不能带到新维度
            DynamicLightManager.clear()
        }
    }

    /**
     * FOV 覆盖：摄像机预览模式下把玩家相机的视场角设为摄像机关键帧值。
     * `ComputeFov` 在 `Camera.update` 的 `calculateFov` 内触发，结果写入 `camera.fov`，
     * 早于 `prepareCullFrustum` / `setupPerspective`，所以覆盖能作用于投影矩阵。
     */
    @SubscribeEvent
    @JvmStatic
    @Suppress("UNUSED_PARAMETER")
    fun onComputeFov(event: ViewportEvent.ComputeFov) {
        // 没有姿态覆盖能力的版本（1.21.1）连 FOV 也不该改，否则只有视场角变、位置不动。
        if (!PlatformCompat.supportsCameraOverride) return
        CameraController.freeCameraFov()?.let { fov ->
            PlatformCompat.applyFov(event, fov)
            return
        }
        // 与 CameraMixin 的姿态插值同规则：按渲染 partialTick 在相邻 tick 之间插值，FOV 不逐 tick 跳变
        // 26.3 返回 Float，旧版返回 Double。
        @Suppress("REDUNDANT_CALL_OF_CONVERSION_METHOD")
        val fov = CameraController.currentFov(event.partialTick.toDouble()) ?: return
        PlatformCompat.applyFov(event, fov)
    }
}
