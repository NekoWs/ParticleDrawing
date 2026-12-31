package work.nekow.particledrawing.core.client

import net.minecraft.world.phys.Vec3
import work.nekow.particledrawing.animation.UvData
import work.nekow.particledrawing.api.Color
import work.nekow.particledrawing.api.CurveChannel
import work.nekow.particledrawing.api.ParticleLifeCurve
import work.nekow.particledrawing.core.easing.EasingCurve
import work.nekow.particledrawing.api.ExitChannels
import work.nekow.particledrawing.core.easing.EasingType
import work.nekow.particledrawing.core.network.LightShapePart
import work.nekow.particledrawing.light.LightShape
import work.nekow.particledrawing.util.rotateAround
import java.util.UUID
import kotlin.math.abs
import kotlin.math.max
import work.nekow.particledrawing.i18n.requireLocalized
import work.nekow.particledrawing.i18n.translation

private val LINEAR = EasingCurve(0.0, 0.0, 1.0, 1.0)

/** 缓动三元组：当前值 / 目标值 / 缓动起点。 */
private class EaseVar<T>(var cur: T, var tgt: T, var start: T)

/** 缓动计时状态：时刻用引擎毫秒（每 tick +50），关卡暂停时缓动也停住。 */
private class EaseState(
    var active: Boolean = false,
    var startMs: Long = -1L,
    var durationMs: Long = 0L,
    var easing: EasingCurve = LINEAR
)

/** 直写和匀速粒子无需缓动计时器。单个通道在第一次启动时分配，之后重用。 */
private fun EaseState?.begin(now: Long, duration: Long, type: EasingType): EaseState =
    (this ?: EaseState()).also {
        it.startMs = now
        it.durationMs = duration
        it.easing = type.curve
    }

/**
 * 光强目标的热更过渡：在原始亮度上叠加一段逐渐衰减到 0 的偏移。
 *
 * 起点偏移 = 当前实际亮度 − 新目标在当刻的原始亮度，于是更新那一刻画面亮度连续，
 * 不会先跳回满光再开始淡。之后曲线、透明度、尺寸包络照常逐帧变化，偏移只负责平滑接续。
 */
private class LightEase(
    val offset: Float,
    val startMs: Long,
    val durationMs: Long,
    val easing: EasingCurve,
)

/** 在粒子实际走过的两个更新端点间插值。驱动尺寸和光强时共用同一份余量。 */
internal class ParticleExitFade(
    val width: Float, val height: Float, val halfWidth: Float, val halfHeight: Float, val light: Float,
    private val durationTicks: Int, private val easing: EasingType, val channels: ExitChannels,
) {
    private var steps = 0
    private var previous = if (durationTicks == 0) 0f else 1f
    private var current = previous

    fun advance() {
        previous = current
        if (steps >= durationTicks) return
        steps++
        current = if (steps == durationTicks) 0f
            else 1f - easing.evaluate(steps.toFloat() / durationTicks).coerceIn(0f, 1f)
    }

    fun remaining(partialTick: Float): Float =
        previous + (current - previous) * partialTick.coerceIn(0f, 1f)

    // 最后一段仍可能画出非零值，等整个渲染区间都已经归零再回报。
    val complete: Boolean get() = steps == durationTicks && previous == 0f && current == 0f
}

/** 从接手时采样到的光源形状过渡到新目标。 */
private class LightShapeEase(
    val from: LightShape,
    val startMs: Double,
    val durationMs: Long,
    val easing: EasingType,
) {
    fun finished(now: Double): Boolean = now - startMs >= durationMs

    // 保持锥角和俯仰有效，避免带过冲的曲线穿过点光的边界。
    fun fraction(now: Double): Float =
        easing.evaluate(((now - startMs) / durationMs).toFloat()).coerceIn(0f, 1f)
}

/**
 * 渲染粒子：保存可视化状态并支持缓动过渡与速度积分。
 *
 * @param lightLevel 发光粒子向外发出的光照等级 (0-15)，仅在 glowing 为 true 时生效
 * @param lifetimeTicks 存活 tick 数；<=0 表示永久。按引擎 tick 计（关卡暂停时不流逝）
 * @param uv 贴图取景框；null = 纯白方块
 * @param lifeCurve 逐粒子寿命曲线（寿命内的颜色/尺寸/光强乘数）；null = 恒定外观
 * @param prev 上一 tick 的位置，与 [position] 组成插值段；null = 直接出生
 * @param lightIntensity 出生时的对外光强静态乘数（>= 0；1 = 原始亮度）
 */
@Suppress("unused")
class RenderParticle(
    private val id: UUID,
    position: Vec3,
    color: Color,
    scale: Float,
    private var glowing: Boolean,
    private var lightLevel: Int,
    lifetimeTicks: Int,
    var uv: UvData? = null,
    private val lifeCurve: ParticleLifeCurve? = null,
    prev: Vec3? = null,
    lightIntensity: Float = 1f,
    emitsLight: Boolean = false,
    /** 只发光不画外观；光强不随透明度和尺寸衰减。 */
    private val lightOnly: Boolean = false,
    /** 光源形状（射灯锥角、半径、衰减）；null = 点光。 */
    private var lightShape: LightShape? = null,
) {
    @Volatile internal var frameBridge: BridgeParticle? = null
    internal var emitterPopulation: EmitterPopulation? = null
    /** 仅由本机绘制句柄管理时持有，直接复用引擎的运动和寿命结果。 */
    internal var managedData: work.nekow.particledrawing.core.server.ParticleData? = null
    internal var tickSlot = -1
    internal var motionSlot = -1
    internal var curveSlot = -1
    internal var scaleEaseSlot = -1
    internal var takeover = ParticleTakeover.NONE

    internal fun takePosition() {
        if (!takeover.hasPosition) takeover = ParticleTakeover.POSITION
    }

    // 位置 / 颜色 / 缩放（直接缓动）
    private val pos = Position()
    private class Position {
        private var cached: Vec3? = Vec3.ZERO
        private var target: Vec3? = Vec3.ZERO
        var start: Vec3 = Vec3.ZERO
        var x = 0.0
            private set
        var y = 0.0
            private set
        var z = 0.0
            private set

        var cur: Vec3
            get() = cached ?: Vec3(x, y, z).also { cached = it }
            set(value) {
                if (target == null) target = cur
                x = value.x
                y = value.y
                z = value.z
                cached = value
            }

        var tgt: Vec3
            get() = target ?: cur
            set(value) { target = value }

        fun settle(x: Double, y: Double, z: Double) {
            this.x = x
            this.y = y
            this.z = z
            cached = null
            target = null
        }

        fun advanceBy(velocity: Vec3) {
            // 匀速运动通常没有独立目标。仅在缓动中途切换到速度时保留两者的差值。
            val separate = target?.takeUnless { it === cached }
            settle(x + velocity.x, y + velocity.y, z + velocity.z)
            if (separate != null) target = separate.add(velocity)
        }
    }
    private val col = Tint(color)

    private class Tint(color: Color) {
        var r = color.r
        var g = color.g
        var b = color.b
        var a = color.a
        private var startR = r
        private var startG = g
        private var startB = b
        private var startA = a
        private var target = color

        fun set(r: Float, g: Float, b: Float, a: Float) {
            this.r = r
            this.g = g
            this.b = b
            this.a = a
        }

        fun begin(target: Color) {
            startR = r
            startG = g
            startB = b
            startA = a
            this.target = target
        }

        fun finish() = set(target.r, target.g, target.b, target.a)

        fun interpolate(progress: Float) {
            val t = if (progress.isNaN()) 0f else progress.coerceIn(0f, 1f)
            set(startR + (target.r - startR) * t, startG + (target.g - startG) * t,
                startB + (target.b - startB) * t, startA + (target.a - startA) * t)
        }
    }
    private var scaleX = scale

    // 非均匀缩放三分量 [sx, sy, sz]；标量路径写 [s, s, 1]（粒子模型的 Z 恒为 1）
    private var sclArray: FloatArray = floatArrayOf(0f, 0f, 0f)

    // 缩放缓动的起止基准尺寸。每帧按分数刻从 from 插到 to，sclArray 只保存本 tick 的落地值。
    private var scaleFromX: Float = 0f
    private var scaleFromY: Float = 0f
    private var scaleToX: Float = 0f
    private var scaleToY: Float = 0f

    private var posEase: EaseState? = null
    private var colEase: EaseState? = null
    private var scaleEase: EaseState? = null

    /** 最近一次尺寸缓动的名义终点（引擎毫秒）；Long.MIN_VALUE = 从未有尺寸过渡。 */
    private var lastScaleCompletionMs: Long = Long.MIN_VALUE
    // Only rotation, move and set commands use these independent transform channels.
    private var transforms: Transforms? = null

    private class Transforms {
        val rot = EaseVar(DoubleArray(3), DoubleArray(3), DoubleArray(3))
        val trans = EaseVar(Vec3.ZERO, Vec3.ZERO, Vec3.ZERO)
        val off = EaseVar(Vec3.ZERO, Vec3.ZERO, Vec3.ZERO)
        val rotEase = EaseState()
        val transEase = EaseState()
        val offEase = EaseState()
        var pivot = Vec3.ZERO

        fun cancel() {
            rotEase.active = false
            transEase.active = false
            offEase.active = false
        }

        fun advance(now: Long): Vec3? {
            var changed = false
            if (rotEase.active) {
                val elapsed = now - rotEase.startMs
                if (elapsed >= rotEase.durationMs) {
                    rot.cur = rot.tgt.copyOf()
                    rotEase.active = false
                } else {
                    val e = rotEase.easing.evaluate(elapsed.toFloat() / rotEase.durationMs)
                    for (i in 0..2) rot.cur[i] = lerp(rot.start[i], rot.tgt[i], e)
                }
                changed = true
            }
            if (transEase.active) {
                val elapsed = now - transEase.startMs
                if (elapsed >= transEase.durationMs) {
                    trans.cur = trans.tgt
                    transEase.active = false
                } else {
                    trans.cur = lerpVec(trans.start, trans.tgt, transEase.easing.evaluate(elapsed.toFloat() / transEase.durationMs))
                }
                changed = true
            }
            if (offEase.active) {
                val elapsed = now - offEase.startMs
                if (elapsed >= offEase.durationMs) {
                    off.cur = off.tgt
                    offEase.active = false
                } else {
                    off.cur = lerpVec(off.start, off.tgt, offEase.easing.evaluate(elapsed.toFloat() / offEase.durationMs))
                }
                changed = true
            }
            if (!changed) return null
            return pivot.add(trans.cur).add(rotateEuler(off.cur, rot.cur[0], rot.cur[1], rot.cur[2]))
        }
    }

    private fun transforms(): Transforms = transforms ?: Transforms().also { transforms = it }
    private var velocity = Vec3.ZERO

    // 加速度（服务端权威力）：>0 = 还有这么多 tick；<0 = 无限；0 = 无
    private var acceleration = Vec3.ZERO
    private var accelTicks = 0
    private var snapNextSync = false

    /** 存活 tick 数；<=0 = 永久。 */
    private var lifetimeTicks: Int = lifetimeTicks

    /** 已经活过的引擎 tick 数。 */
    private var ticksAlive: Int = 0
    private var syncedAge = -1
    private var previousSyncedAge = 0
    internal var recipeSuspended = false
    internal var formulaPositionHidden = false
    internal val renderSuppressed: Boolean get() = recipeSuspended || formulaPositionHidden

    /** 出生时的引擎 tick 序号。 */
    private var bornSequence: Long = Long.MIN_VALUE

    /** 出生在本 tick 的哪个渲染进度（0..1）；渲染帧内生成的粒子用它把起点对齐到出生那一刻。 */
    private var spawnPartial: Float = 0f

    /** 引擎时钟（毫秒，每 tick +50）：缓动与寿命曲线都按它推进。 */
    private var engineMs: Long = 0L

    internal var exitFade: ParticleExitFade? = null
        private set

    internal fun startExitFade(size: FloatArray, halfWidth: Float, halfHeight: Float,
                               partialTick: Float, durationTicks: Int, easing: EasingType,
                               channels: ExitChannels = ExitChannels.SIZE_AND_LIGHT) {
        // 动态光照收集器以 15 为亮度上限；从它实际投出的亮度接手。
        val light = if (channels.light) lightIntensity(partialTick).coerceAtMost(15f) else 0f
        exitFade = ParticleExitFade(size[0], size[1], halfWidth, halfHeight, light, durationTicks, easing, channels)
    }

    // 上一 game tick 的位置（供动态光照按 partialTick 插值）
    private var prevX: Double
    private var prevY: Double
    private var prevZ: Double

    // 寿命曲线：当前采样出的乘数（同一帧内多路读取只算一次）
    private var curveSampleTicks = Float.NaN
    private var mulR = 1f
    private var mulG = 1f
    private var mulB = 1f
    private var mulA = 1f
    private var mulScale = 1f
    private var mulLight = 1f

    /** 出生时的对外光强乘数；运行时热更改的是它。 */
    private var baseLightIntensity: Float = lightIntensity.coerceAtLeast(0f)

    /** 出生时的视觉尺寸（各向异性取长轴），光强包络用「当前尺寸 ÷ 出生尺寸」。 */
    private var spawnSize: Float = max(abs(scale), 0f)

    /** 是否作为动态光源向外照明；与全亮 [glowing] 分开。 */
    private var emitsLightSource: Boolean = emitsLight

    /** 仅平滑切换光强时需要过渡偏移。 */
    private var lightEase: LightEase? = null

    private var directionEase: LightShapeEase? = null
    private var focusEase: LightShapeEase? = null
    private var lightShapeSampleMs = 0.0

    /** 寿命到点但仍留一帧画零末端（仅当曲线末端确实收到零）。 */
    private var expiring = false

    init {
        pos.cur = position
        pos.tgt = position
        sclArray[0] = scale; sclArray[1] = scale; sclArray[2] = 1f
        val start = prev ?: position
        prevX = start.x
        prevY = start.y
        prevZ = start.z
        scaleFromX = scale
        scaleFromY = scale
        scaleToX = scale
        scaleToY = scale
        this.lightLevel = lightLevel.coerceIn(0, 15)
    }

    fun id(): UUID = id
    fun glowing(): Boolean = glowing
    fun emitsLight(): Boolean = emitsLightSource || lightShape != null

    /** 显式把粒子标记为向外投光（运行时提亮时用，不影响片元全亮）。 */
    fun enableEmitsLight() {
        emitsLightSource = true
    }

    /** 只发光不画外观；见 [ParticleVisual.lightOnly]。 */
    fun lightOnly(): Boolean = lightOnly
    fun lightLevel(): Int = lightLevel

    /** 本帧的光源形状；null 为默认点光。 */
    fun shape(partialTick: Float = 0f): LightShape? {
        lightShapeSampleMs = maxOf(lightShapeSampleMs, engineMs + partialTick.coerceIn(0f, 1f) * 50.0)
        return lightShapeAt(lightShapeSampleMs)
    }

    internal fun setLightShape(shape: LightShape?) {
        lightShape = shape
        directionEase = null
        focusEase = null
    }

    internal fun applyLightShape(shape: LightShape?, part: LightShapePart, durationMs: Long, easing: EasingType) {
        if (part == LightShapePart.ALL || shape == null) {
            setLightShape(shape)
            return
        }

        if (part == LightShapePart.DIRECTION || part == LightShapePart.FOCUS) {
            // 收到更新时可能还在上一渲染帧所在的 tick；从已显示的分数刻接手，避免退回刻边界。
            val now = maxOf(lightShapeSampleMs, engineMs.toDouble())
            val from = if (durationMs > 0L) lightShapeAt(now) else null
            val transition = from?.let { LightShapeEase(it, now, durationMs, easing) }
            if (part == LightShapePart.DIRECTION) directionEase = transition else focusEase = transition
        }
        lightShape = shape
    }

    private fun lightShapeAt(now: Double): LightShape? {
        val target = lightShape ?: return null
        val direction = directionEase?.takeUnless { it.finished(now) }
        val focus = focusEase?.takeUnless { it.finished(now) }
        directionEase = direction
        focusEase = focus
        if (direction == null && focus == null) return target

        var yaw = target.yawDeg
        var pitch = target.pitchDeg
        if (direction != null) {
            val k = direction.fraction(now)
            val from = direction.from
            val startYaw = Math.IEEEremainder(from.yawDeg, 360.0)
            val targetYaw = Math.IEEEremainder(yaw, 360.0)
            yaw = when (k) {
                0f -> from.yawDeg
                1f -> target.yawDeg
                else -> startYaw + Math.IEEEremainder(targetYaw - startYaw, 360.0) * k
            }
            pitch = lerp(from.pitchDeg, pitch, k)
        }

        var outer = target.outerDeg
        var inner = target.innerDeg
        var edge = target.edge
        if (focus != null) {
            val k = focus.fraction(now)
            val from = focus.from
            outer = if (k == 1f) outer else lerp(from.outerDeg, outer, k)
            inner = when (k) {
                0f -> from.innerDeg
                1f -> target.innerDeg
                else -> lerp(from.effectiveInnerDeg, target.effectiveInnerDeg, k).coerceAtMost(outer)
            }
            edge = if (k == 1f) edge else lerp(from.edge, edge, k)
        }
        return target.copy(yawDeg = yaw, pitchDeg = pitch, outerDeg = outer, innerDeg = inner, edge = edge)
    }

    fun setScriptLight(shape: LightShape?, intensity: Float) {
        setLightShape(shape)
        baseLightIntensity = intensity
    }

    /**
     * 生成后经过的 tick 数（引擎时钟：关卡暂停时不增长）。
     *
     * [partialTick] 是渲染帧在上一 tick 与本 tick 之间的进度；曲线与动态光照用分数年龄采样，
     * 短寿命粒子才能在两 tick 之间走到中间值和零末端。
     */
    fun ageTicks(partialTick: Float = 0f): Float {
        val fraction = partialTick.coerceIn(0f, 1f)
        if (syncedAge >= 0) return previousSyncedAge + (syncedAge - previousSyncedAge) * fraction
        return engineMs / 50.0f + fraction - spawnPartial
    }

    /**
     * 当前寿命曲线的乘数，按 [CurveChannel] 顺序写进 [out] = `[r, g, b, a, scale, light]`；
     * 没有曲线时返回 false 且不改动 [out]。数组长度不足 6 时最后一项不写。
     */
    fun curveMultipliers(out: FloatArray, partialTick: Float = 0f): Boolean {
        if (lifeCurve == null) return false
        refreshCurve(partialTick)
        out[0] = mulR
        out[1] = mulG
        out[2] = mulB
        out[3] = mulA
        out[4] = mulScale
        if (out.size > 5) out[5] = mulLight
        return true
    }

    /** 写入曲线调制后的 RGBA。顶点颜色打包前将每个通道限制在 0..1。 */
    internal fun curvedColorInto(out: FloatArray, partialTick: Float): Boolean {
        if (lifeCurve == null) return false
        refreshCurve(partialTick)
        val base = col
        out[0] = (base.r * mulR).coerceIn(0f, 1f)
        out[1] = (base.g * mulG).coerceIn(0f, 1f)
        out[2] = (base.b * mulB).coerceIn(0f, 1f)
        out[3] = (base.a * mulA).coerceIn(0f, 1f)
        return true
    }

    /** 寿命曲线调制后的透明度（发光粒子的可见性判断用；无曲线时就是自身 alpha）。 */
    fun effectiveAlpha(partialTick: Float = 0f): Float {
        if (lifeCurve == null) return col.a
        refreshCurve(partialTick)
        return (col.a * mulA).coerceIn(0f, 1f)
    }

    /**
     * 当前对外光照强度（0-15 的有效值）。
     *
     * 基础等级 × 静态乘数 × 光强曲线 × 透明度 × 尺寸包络，再加运行时热更的接续偏移。
     * 透明度与尺寸来自同一帧的实际外观，所以出生、缩片、淡出与表达式 presence
     * 都会连续收束；显式 remove 或死亡后光源不再被收集。
     */
    fun lightIntensity(partialTick: Float = 0f): Float {
        if (formulaPositionHidden) return 0f
        exitFade?.let { if (it.channels.light) return it.light * it.remaining(partialTick) }
        if ((!emitsLight() && !lightOnly) || lightLevel <= 0) return 0f
        val value = rawLightIntensity(partialTick) + lightTransitionOffset(partialTick)
        return if (value.isFinite()) value.coerceAtLeast(0f) else 0f
    }

    /** 不含运行时热更过渡的亮度：静态乘数、曲线、透明度与尺寸包络。 */
    private fun rawLightIntensity(partialTick: Float): Float {
        if (lifeCurve != null) refreshCurve(partialTick)
        val curveLight = if (lifeCurve != null) mulLight else 1f
        // 只发光的外观没有可见片元，透明度和尺寸不该再参与衰减：
        // 光强只由等级、静态乘数和显式光照曲线决定
        if (lightOnly) {
            val only = lightLevel * baseLightIntensity * curveLight
            return if (only.isFinite()) only.coerceAtLeast(0f) else 0f
        }
        val alpha = (col.a * if (lifeCurve != null) mulA else 1f).coerceIn(0f, 1f)
        val curveScale = if (lifeCurve != null) mulScale else 1f
        // 只收束片元时，光强仍跟随基础动画的尺寸包络。
        val baseSize = max(abs(baseScaleXAt(partialTick)), abs(baseScaleYAt(partialTick)))
        val size = (baseSize / max(spawnSize, 1e-6f)).coerceIn(0f, 1f)
        val value = lightLevel * baseLightIntensity * curveLight * alpha * size * curveScale.coerceIn(0f, 1f)
        return if (value.isFinite()) value.coerceAtLeast(0f) else 0f
    }

    /** 当前视觉尺寸（各向异性取两根渲染轴里较长的一根）。 */
    private fun currentSize(): Float = max(abs(sclArray[0]), abs(sclArray[1]))

    /**
     * 本帧实际视觉尺寸（编辑器单位，已乘寿命曲线）。
     *
     * [applyCurve] = false 时只给基态尺寸。
     * 数组顺序 `[长轴, 短轴, Z]`；Z 只存储，不参与广告牌渲染。
     */
    fun visualScaleAt(partialTick: Float, out: FloatArray, applyCurve: Boolean = true) {
        exitFade?.let {
            if (!it.channels.size) return@let
            val remaining = it.remaining(partialTick)
            out[0] = it.width * remaining
            out[1] = it.height * remaining
            out[2] = sclArray[2]
            return
        }
        out[0] = baseScaleXAt(partialTick)
        out[1] = baseScaleYAt(partialTick)
        out[2] = sclArray[2]
        if (!applyCurve || lifeCurve == null) return
        refreshCurve(partialTick)
        out[0] *= mulScale
        out[1] *= mulScale
    }

    /** 本帧基准尺寸的 X 轴：缩放缓动按分数刻插值，未缓动时就是 [sclArray] 的当前值。 */
    private fun baseScaleXAt(partialTick: Float): Float = baseScaleAt(partialTick, scaleFromX, scaleToX, sclArray[0])

    private fun baseScaleYAt(partialTick: Float): Float = baseScaleAt(partialTick, scaleFromY, scaleToY, sclArray[1])

    private fun baseScaleAt(partialTick: Float, from: Float, to: Float, current: Float): Float {
        val ease = scaleEase ?: return current
        if (ease.startMs < 0L) return current
        if (ease.durationMs <= 0L) return to
        val elapsed = (engineMs - ease.startMs) + partialTick.coerceIn(0f, 1f) * 50f
        val k = (elapsed / ease.durationMs).coerceIn(0f, 1f)
        if (k >= 1f) return to
        val e = ease.easing.evaluate(k)
        return from + (to - from) * e
    }

    /** 运行时热更的过渡偏移；没有过渡或已经走完时为 0。 */
    private fun lightTransitionOffset(partialTick: Float): Float {
        val ease = lightEase ?: return 0f
        val elapsed = (engineMs - ease.startMs) + partialTick.coerceIn(0f, 1f) * 50f
        val k = (elapsed / ease.durationMs).coerceIn(0f, 1f)
        return ease.offset * (1f - ease.easing.evaluate(k))
    }

    /**
     * 把运行时目标乘数缓动到 [multiplier]。
     *
     * 过渡起点取「当前实际亮度 − 新目标在当刻的原始亮度」，所以更新那一刻画面亮度不跳，
     * 目标为 0 时也能从当前亮度平滑淡出；时长 0 直接落地。
     */
    fun applyLightIntensity(multiplier: Float, durationMs: Long, easing: EasingType) {
        requireLocalized(multiplier.isFinite() && multiplier >= 0f) { translation("error.light.intensity") }
        if (durationMs <= 0L) {
            baseLightIntensity = multiplier
            lightEase = null
            return
        }
        val current = lightIntensity(0f)
        baseLightIntensity = multiplier
        val rawStart = rawLightIntensity(0f)
        lightEase = LightEase(current - rawStart, engineMs, durationMs, easing.curve)
    }

    /** 出生后捕获尺寸基准（各向异性在设置三元组之后调用）。 */
    fun captureSpawnSize() {
        spawnSize = currentSize()
    }

    // 寿命曲线在粒子存在期间不变，通道扫描一次就够：逐粒子逐帧问的这两问以前每次都要扫一遍曲线表。
    private val colorCurve: Boolean = lifeCurve?.curves?.any {
        it.channel == CurveChannel.ALPHA || it.channel == CurveChannel.RED ||
            it.channel == CurveChannel.GREEN || it.channel == CurveChannel.BLUE
    } == true

    private val scaleCurve: Boolean = lifeCurve?.curves?.any { it.channel == CurveChannel.SCALE } == true

    /** 曲线是否驱动颜色/透明度（ALPHA 与 RGB 都算颜色通道）。 */
    fun hasColorCurve(): Boolean = colorCurve

    /** 曲线是否驱动尺寸。 */
    fun hasScaleCurve(): Boolean = scaleCurve

    /** 缩放缓动是否还在进行；渲染帧需要按分数刻重写桥接尺寸。 */
    fun isScaleEasing(): Boolean = (scaleEase?.startMs ?: -1L) >= 0L

    /** 当前引擎时钟（毫秒，按 tick 推进）；退场完成判定与尺寸缓动同一时钟。 */
    fun engineTimeMs(): Long = engineMs

    /** 最近一次尺寸过渡的名义终点；没有尺寸过渡时为 null。 */
    fun scaleCompletionAtMs(): Long? =
        if (lastScaleCompletionMs == Long.MIN_VALUE) null else lastScaleCompletionMs

    /** 这套曲线是否改外观；只有 LIGHT 通道时不必每帧重写桥接的颜色/尺寸。 */
    fun hasAppearanceCurve(): Boolean = hasColorCurve() || hasScaleCurve()

    /** 这条曲线在寿命末尾是否确实收到零：只有这种粒子值得多留一帧画零末端。 */
    fun needsFinalFrame(): Boolean {
        if (lifetimeTicks <= 0) return false
        val curve = lifeCurve ?: return false
        val end = lifetimeTicks.toFloat()
        val alpha = curve.valueAt(CurveChannel.ALPHA, end)
        val scale = curve.valueAt(CurveChannel.SCALE, end)
        return alpha <= 1e-4f || scale <= 1e-4f
    }

    fun isExpiring(): Boolean = expiring

    /** 标记为「已到寿命、还留一帧收尾」。 */
    fun markExpiring() {
        expiring = true
        curveSampleTicks = Float.NaN
    }

    /** 一帧内只按当前时刻采样一次曲线。 */
    private fun refreshCurve(partialTick: Float) {
        val curve = lifeCurve ?: return
        val t = ageTicks(partialTick)
        if (t == curveSampleTicks) return
        curveSampleTicks = t
        var r = 1f; var g = 1f; var b = 1f; var a = 1f; var s = 1f; var l = 1f
        for (i in curve.curves.indices) {
            val c = curve.curves[i]
            val v = c.valueAt(t)
            when (c.channel) {
                CurveChannel.ALPHA -> a *= v
                CurveChannel.SCALE -> s *= v
                CurveChannel.RED -> r *= v
                CurveChannel.GREEN -> g *= v
                CurveChannel.BLUE -> b *= v
                CurveChannel.LIGHT -> l *= v
            }
        }
        mulR = r; mulG = g; mulB = b; mulA = a; mulScale = s; mulLight = l
    }

    fun x(): Double = pos.x
    fun y(): Double = pos.y
    fun z(): Double = pos.z
    fun lightColor(partialTick: Float): Int {
        if (lightShape == null) return 0xffffff
        if (lifeCurve != null) refreshCurve(partialTick)
        fun channel(value: Float) = (value.coerceIn(0f, 1f) * 255f).toInt()
        return (channel(col.r * mulR) shl 16) or (channel(col.g * mulG) shl 8) or channel(col.b * mulB)
    }

    fun r(): Float = col.r
    fun g(): Float = col.g
    fun b(): Float = col.b
    fun a(): Float = col.a
    fun scale(): Float = scaleX
    /** 非均匀缩放三分量 [sx, sy, sz]（动画系统使用）。 */
    fun scaleArray(): FloatArray = sclArray

    // 每帧 partialTick 插值后的位置（动态光照用）
    fun interpolatedX(partialTick: Float): Double = prevX + (pos.x - prevX) * partialTick
    fun interpolatedY(partialTick: Float): Double = prevY + (pos.y - prevY) * partialTick
    fun interpolatedZ(partialTick: Float): Double = prevZ + (pos.z - prevZ) * partialTick

    fun isAlive(): Boolean = syncedAge >= 0 || lifetimeTicks <= 0 || ticksAlive < lifetimeTicks
    internal fun syncRecipeAge(age: Int, snap: Boolean) {
        previousSyncedAge = if (snap || syncedAge < 0) age else syncedAge
        syncedAge = age
    }

    internal fun holdRecipeFrame() {
        previousSyncedAge = syncedAge
        setPositionDirect(currentPosition(), snap = true)
    }
    fun lifetimeTicks(): Int = lifetimeTicks
    fun isDead(): Boolean = !isAlive()

    internal fun resumeRecipeAge(age: Int) {
        engineMs = 50L * age
        if (lifetimeTicks > 0) ticksAlive = age
    }

    /** 记下出生时的引擎 tick 序号：出生那一 tick 不推进年龄，先让渲染帧看到 age 0。 */
    fun markBorn(sequence: Long) {
        bornSequence = sequence
    }

    /** 渲染帧内出生：记下出生时的 partialTick，曲线与光照从 age 0 开始。 */
    fun markSpawnedDuringRender(partialTick: Float) {
        spawnPartial = partialTick.coerceIn(0f, 1f)
    }

    /**
     * 这一帧是否该推进年龄。[previousSequence] 是推进前的引擎 tick 序号；
     * 出生在同一序号里的粒子先跳过一帧，下一 tick 才开始计年龄。
     */
    fun shouldAdvance(previousSequence: Long): Boolean =
        bornSequence < previousSequence

    /**
     * 推进一个引擎 tick：寿命与缓动时钟一起走。引擎时钟在关卡暂停时不推进，
     * 所以 `lifetime(40)` 的 40 tick 不会因暂停被一次性判死。
     */
    fun advanceEngine() {
        engineMs += 50L
        exitFade?.advance()
        if (lifetimeTicks > 0) {
            ticksAlive++
            managedData?.tick()
        }
    }

    /** 设置位置/颜色/缩放的缓动目标（标量缩放）。 */
    fun setTarget(position: Vec3, color: Color, scale: Float, easingType: EasingType, durationMs: Long) {
        velocity = Vec3.ZERO
        transforms?.cancel()
        pos.start = pos.cur
        pos.tgt = position
        col.begin(color)
        beginScaleTarget(scale, durationMs, easingType)
        posEase = posEase.begin(engineMs, durationMs, easingType)
        colEase = colEase.begin(engineMs, durationMs, easingType)
        if (durationMs == 0L) {
            snapNextSync = true
            finishColorScale()
        }
    }

    /**
     * 设置颜色与缩放的缓动目标（标量缩放）。
     *
     * [color] = null 表示只改尺寸，[scale] = null 表示只改颜色；没给的通道保持当前缓动，
     * 不会因为一条指令顺手重置另一条通道。缩放为各向异性时按当前两轴比例缩放到长轴目标。
     */
    fun setTargetColorScale(color: Color?, scale: Float?, easingType: EasingType, durationMs: Long) {
        if (color != null) {
            col.begin(color)
            colEase = colEase.begin(engineMs, durationMs, easingType)
        }
        if (scale != null) beginScaleTarget(scale, durationMs, easingType)
    }

    /**
     * 记录缩放缓动的起止基准。
     *
     * 各向异性粒子按当前两轴比例缩放到长轴目标，缩到 0 时两轴同时归零；
     * 目标只写入 [scaleToX]/[scaleToY]，本 tick 的 [sclArray] 仍从当前值开始，
     * 避免设置目标的那一刻就跳到目标尺寸。
     */
    private fun beginScaleTarget(scale: Float?, durationMs: Long, easingType: EasingType) {
        val fromX = baseScaleXAt(0f)
        val fromY = baseScaleYAt(0f)
        scaleFromX = fromX
        scaleFromY = fromY
        if (scale == null) {
            scaleToX = fromX
            scaleToY = fromY
        } else if (abs(fromX - fromY) <= 1e-6f) {
            scaleToX = scale
            scaleToY = scale
        } else {
            val maxFrom = max(abs(fromX), abs(fromY))
            val factor = if (maxFrom > 1e-6f) scale / maxFrom else 1f
            scaleToX = fromX * factor
            scaleToY = fromY * factor
        }
        scaleX = fromX
        lastScaleCompletionMs = engineMs + durationMs.coerceAtLeast(0L)
        if (durationMs <= 0L) {
            applyScaleTarget()
            scaleEase?.startMs = -1L
        } else {
            scaleEase = scaleEase.begin(engineMs, durationMs, easingType)
        }
    }

    /** 设置速度向量。 */
    fun setVelocity(velocity: Vec3) {
        this.velocity = velocity
        transforms?.cancel()
        if (velocity.x != 0.0 || velocity.y != 0.0 || velocity.z != 0.0) {
            posEase?.startMs = -1L
        }
    }

    /** 设置旋转缓动：绕 [pivot] 将 [offset] 旋转到 [targetRot]。 */
    fun setRotation(pivot: Vec3, offset: Vec3, targetRot: DoubleArray, easingType: EasingType, durationMs: Long) {
        val state = transforms()
        state.pivot = pivot
        state.off.cur = offset
        state.rot.start = state.rot.cur.copyOf()
        state.rot.tgt = targetRot.copyOf()
        state.rotEase.easing = easingType.curve
        state.rotEase.startMs = engineMs
        state.rotEase.durationMs = durationMs
        state.rotEase.active = true
        velocity = Vec3.ZERO
        posEase?.startMs = -1L
    }

    /** 设置平移缓动：绕 [pivot] 在 [offset] 基础上叠加 [delta]。 */
    fun setTranslation(pivot: Vec3, offset: Vec3, delta: Vec3, easingType: EasingType, durationMs: Long) {
        val state = transforms()
        state.pivot = pivot
        state.off.cur = offset
        state.trans.start = state.trans.cur
        state.trans.tgt = delta
        state.transEase.easing = easingType.curve
        state.transEase.startMs = engineMs
        state.transEase.durationMs = durationMs
        state.transEase.active = true
        velocity = Vec3.ZERO
        posEase?.startMs = -1L
    }

    /** 设置偏移缓动：把未旋转偏移缓动到 [offset]，清零平移。 */
    fun setPositionSet(pivot: Vec3, offset: Vec3, easingType: EasingType, durationMs: Long) {
        val state = transforms()
        state.pivot = pivot
        state.off.start = state.off.cur
        state.off.tgt = offset
        state.offEase.easing = easingType.curve
        state.offEase.startMs = engineMs
        state.offEase.durationMs = durationMs
        state.offEase.active = true
        state.trans.cur = Vec3.ZERO
        state.trans.start = Vec3.ZERO
        state.trans.tgt = Vec3.ZERO
        state.transEase.active = false
        velocity = Vec3.ZERO
        posEase?.startMs = -1L
    }

    /** 当前速度向量。 */
    fun velocity(): Vec3 = velocity

    /**
     * 设置加速度（服务端权威力）与施加 tick 数：服务端与客户端按同一规则逐 tick 积分
     * （速度 += 加速度，再按速度位移），与 [setVelocity] 叠加。
     *
     * @param ticks >0 = 施加这么多 tick；<0 = 无限；0 = 清除
     */
    fun setAcceleration(acceleration: Vec3, ticks: Int) {
        this.acceleration = acceleration
        this.accelTicks = ticks
        transforms?.cancel()
        if (accelTicks != 0) posEase?.startMs = -1L
    }

    /** 是否还有未结束的施力。 */
    fun hasActiveForce(): Boolean = accelTicks != 0

    /** 位置或实体锚点接管时，和服务端一起结束上一段运动。 */
    internal fun clearMotion() {
        velocity = Vec3.ZERO
        acceleration = Vec3.ZERO
        accelTicks = 0
        transforms?.cancel()
        posEase?.startMs = -1L
    }

    /** 设置位置的缓动目标。 */
    fun setPositionTarget(x: Double, y: Double, z: Double, easingType: EasingType, durationMs: Long) {
        clearMotion()
        pos.start = pos.cur
        pos.tgt = Vec3(x, y, z)
        posEase = posEase.begin(engineMs, durationMs, easingType)
        if (durationMs == 0L) snapNextSync = true
    }

    /** 立即跳变到目标位置。 */
    fun snapPosition(x: Double, y: Double, z: Double) {
        clearMotion()
        pos.settle(x, y, z)
        snapNextSync = true
    }

    /** 当前落地位置；形变等外部控制器读取起点用。 */
    fun currentPosition(): Vec3 = pos.cur

    /** 逐帧位置已在脚本里采样，snap 时光照和粒子都使用该位置。 */
    fun setPositionDirect(position: Vec3, snap: Boolean = false) {
        prepareDirectPosition(position.x, position.y, position.z, snap)
        pos.cur = position
        pos.tgt = position
    }

    internal fun setRecipePositionDirect(x: Double, y: Double, z: Double, snap: Boolean) {
        prepareDirectPosition(x, y, z, snap)
        pos.settle(x, y, z)
    }

    private fun prepareDirectPosition(x: Double, y: Double, z: Double, snap: Boolean) {
        transforms?.cancel()
        prevX = if (snap) x else pos.x
        prevY = if (snap) y else pos.y
        prevZ = if (snap) z else pos.z
        posEase?.startMs = -1L
    }

    /** 直接设置颜色。 */
    fun setColorDirect(color: Color) = setColorDirect(color.r, color.g, color.b, color.a)

    internal fun setColorDirect(r: Float, g: Float, b: Float, a: Float) {
        col.set(r, g, b, a)
        colEase?.startMs = -1L
    }

    /** 直接设置缩放（标量）。 */
    fun setScaleDirect(scale: Float) = setScaleDirect(scale, scale)

    internal fun setScaleDirect(scale: Float, height: Float) {
        scaleEase?.startMs = -1L
        lastScaleCompletionMs = engineMs
        scaleFromX = scale
        scaleFromY = height
        scaleToX = scale
        scaleToY = height
        setScaleTriple(scale, height, 1f)
        scaleX = scale
    }

    /** 直接设置非均匀缩放（三分量数组 [sx, sy, sz]）；就地写入，避免每颗粒子每帧新分配数组。 */
    fun setScaleArrayDirect(scaleArray: FloatArray) {
        scaleEase?.startMs = -1L
        lastScaleCompletionMs = engineMs
        setScaleTriple(scaleArray[0], scaleArray[1], scaleArray[2])
        scaleFromX = sclArray[0]
        scaleFromY = sclArray[1]
        scaleToX = sclArray[0]
        scaleToY = sclArray[1]
        scaleX = sclArray[0]
    }

    /** 就地写三分量缩放，数组实例全程复用。 */
    private fun setScaleTriple(x: Float, y: Float, z: Float) {
        sclArray[0] = x
        sclArray[1] = y
        sclArray[2] = z
    }

    /**
     * 立即完成进行中的颜色/缩放缓动（cur = tgt 并停止计时）。
     * 零时长目标由 [ClientParticleEngine.updateParticle] 调用；等分批轮转落地会让后续缓动包读到旧起点。
     */
    fun finishColorScale(finishColor: Boolean = true, finishScale: Boolean = true) {
        val colEase = this.colEase
        val scaleEase = this.scaleEase
        if (finishColor && colEase != null && colEase.startMs >= 0L) {
            col.finish()
            colEase.startMs = -1L
        }
        if (finishScale && scaleEase != null && scaleEase.startMs >= 0L) {
            applyScaleTarget()
            scaleEase.startMs = -1L
            lastScaleCompletionMs = engineMs
        }
    }

    /** 读取并清除「下一次同步应跳变」标记。 */
    fun consumeSnap(): Boolean {
        val s = snapNextSync
        snapNextSync = false
        return s
    }

    /** 缓动的目标位置。 */
    fun targetPosition(): Vec3 = pos.tgt

    /** 设置发光状态。 */
    fun setGlowing(glowing: Boolean) {
        this.glowing = glowing
    }

    /**
     * 设置发光光照等级，自动钳制到 [0, 15]。
     */
    fun setLightLevel(level: Int) {
        this.lightLevel = level.coerceIn(0, 15)
    }

    /**
     * 重设存活 tick 数，从此刻重新计。
     * @param lifetimeTicks 存活 tick 数；<=0 表示永久。按引擎 tick 计（关卡暂停时不流逝）
     */
    fun setLifetimeTicks(lifetimeTicks: Int) {
        this.lifetimeTicks = lifetimeTicks
        ticksAlive = 0
    }

    /** 每个引擎 tick 推进速度积分与缓动插值（[advanceEngine] 负责推进时钟，这里只用它算值）。 */
    fun tick() {
        val now = engineMs
        // 施力：先改速度，再按速度位移
        if (accelTicks != 0) {
            velocity = velocity.add(acceleration)
            if (accelTicks > 0) accelTicks--
        }

        var posUpdated = false
        val posEase = this.posEase
        val transformed = transforms?.advance(now)
        if (transformed != null) {
            pos.cur = transformed
            pos.tgt = transformed
            posUpdated = true
        } else if (velocity.x != 0.0 || velocity.y != 0.0 || velocity.z != 0.0) {
            pos.advanceBy(velocity)
            posUpdated = true
        } else if (posEase != null && posEase.startMs >= 0L) {
            val elapsed = now - posEase.startMs
            if (elapsed >= posEase.durationMs) {
                pos.cur = pos.tgt
                posEase.startMs = -1L
            } else {
                pos.cur = lerpVec(pos.start, pos.tgt, posEase.easing.evaluate(elapsed.toFloat() / posEase.durationMs))
            }
            posUpdated = true
        }
        if (posUpdated) {
            prevX = pos.x
            prevY = pos.y
            prevZ = pos.z
        }

        val colEase = this.colEase
        if (colEase != null && colEase.startMs >= 0L) {
            val elapsed = now - colEase.startMs
            if (elapsed >= colEase.durationMs) {
                col.finish()
                colEase.startMs = -1L
            } else {
                val e = colEase.easing.evaluate(elapsed.toFloat() / colEase.durationMs)
                col.interpolate(e)
            }
        }

        val scaleEase = this.scaleEase
        if (scaleEase != null && scaleEase.startMs >= 0L) {
            val elapsed = now - scaleEase.startMs
            if (elapsed >= scaleEase.durationMs) {
                applyScaleTarget()
                scaleEase.startMs = -1L
            } else {
                val e = scaleEase.easing.evaluate(elapsed.toFloat() / scaleEase.durationMs)
                val x = lerp(scaleFromX, scaleToX, e)
                val y = lerp(scaleFromY, scaleToY, e)
                setScaleTriple(x, y, sclArray[2])
                scaleX = x
            }
        }
    }

    /** 把缓动终点落到 [sclArray]，并让标量接口读到落地值。 */
    private fun applyScaleTarget() {
        setScaleTriple(scaleToX, scaleToY, sclArray[2])
        scaleX = scaleToX
    }

    companion object {
        /** 按 X→Y→Z 顺序旋转偏移向量。 */
        private fun rotateEuler(v: Vec3, rx: Double, ry: Double, rz: Double): Vec3 {
            var r = v
            if (rx != 0.0) r = r.rotateAround(Vec3(1.0, 0.0, 0.0), rx)
            if (ry != 0.0) r = r.rotateAround(Vec3(0.0, 1.0, 0.0), ry)
            if (rz != 0.0) r = r.rotateAround(Vec3(0.0, 0.0, 1.0), rz)
            return r
        }

        private fun lerp(a: Double, b: Double, t: Float): Double = a + (b - a) * t

        private fun lerp(a: Float, b: Float, t: Float): Float = a + (b - a) * t

        private fun lerpVec(a: Vec3, b: Vec3, t: Float): Vec3 =
            Vec3(a.x + (b.x - a.x) * t, a.y + (b.y - a.y) * t, a.z + (b.z - a.z) * t)
    }
}
