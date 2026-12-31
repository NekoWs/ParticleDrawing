package work.nekow.particledrawing.api

import work.nekow.particledrawing.platform.toMinecraft


import net.minecraft.world.phys.Vec3
import work.nekow.particledrawing.core.easing.EasingType
import work.nekow.particledrawing.light.LightShape
import work.nekow.particledrawing.i18n.requireLocalized
import work.nekow.particledrawing.i18n.translation

/**
 * 一次批量生成里的一颗粒子。
 *
 * 纯数据：一次可攒一批交给 [ParticleManager.spawnAll] / [ParticleBatch.spawnAll] 用一个包发完，
 * 逐颗控制仍用 [ParticleHandle.Builder]。字段含义与 Builder 的对应方法一致。
 */
class ParticleSpawnSpec {

    var position: Vec3 = Vec3.ZERO
    var color: Color = Color.WHITE
    var scale: Float = 1f
    var lifetime: Int = -1
    var glowing: Boolean = false
    var lightLevel: Int = 0
    /** 是否向外投光；与 [glowing]（片元全亮）独立，`lightLevel` 只在为 true 时生效。 */
    var emitsLight: Boolean = false
    var visual: ParticleVisual? = null
    var lifeCurve: ParticleLifeCurve? = null

    /** 出生速度（blocks/tick）；null = 静止。由 [velocity] 设置。 */
    var velocityPerTick: Vec3? = null

    /** 出生加速度（blocks/tick²）；null = 不受力。由 [acceleration] 设置。 */
    var accelerationPerTickSquared: Vec3? = null

    /** 加速度施加 tick 数；-1 = 无限（既有运动规则）。 */
    var accelerationTicks: Int = -1

    /** 上一 tick 的位置（与 [position] 组成首帧插值段）；null = 直接在当前位置出生。 */
    var prev: Vec3? = null

    fun position(pos: Vec3): ParticleSpawnSpec = apply { this.position = pos }

    fun position(x: Number, y: Number, z: Number): ParticleSpawnSpec =
        apply { this.position = Vec3(x.toDouble(), y.toDouble(), z.toDouble()) }

    fun color(color: Color): ParticleSpawnSpec = apply { this.color = color }

    fun color(r: Int, g: Int, b: Int, a: Int = 255): ParticleSpawnSpec =
        apply { this.color = Color.ofInt(r, g, b, a) }

    /** 缩放（编辑器单位：渲染整宽 = 值 × 0.2 格 × 贴图尺寸系数）。 */
    fun scale(scale: Float): ParticleSpawnSpec = apply { this.scale = scale }

    /** 寿命（tick）；-1 = 永存。 */
    fun lifetime(ticks: Int): ParticleSpawnSpec = apply { this.lifetime = ticks }

    /** 寿命；无限寿命映射到既有 -1。 */
    fun lifetime(lifetime: Lifetime): ParticleSpawnSpec = apply { this.lifetime = lifetime.toTicksOrInfinite() }

    /** 出生速度（blocks/tick）。 */
    fun velocity(velocity: Velocity): ParticleSpawnSpec = apply { this.velocityPerTick = velocity.toVec3().toMinecraft() }

    fun velocity(x: Number, y: Number, z: Number): ParticleSpawnSpec =
        velocity(Velocity.blocksPerTick(x.toDouble(), y.toDouble(), z.toDouble()))

    /** 出生速度向量（blocks/tick）。 */
    fun velocity(velocity: Vec3): ParticleSpawnSpec = apply { this.velocityPerTick = velocity }

    /** 出生加速度（blocks/tick²）；[ticks] <0 = 无限，0 = 不受力。 */
    fun acceleration(acceleration: Acceleration, ticks: Int = -1): ParticleSpawnSpec = apply {
        requireLocalized(ticks >= -1) { translation("error.particle.acceleration_ticks") }
        this.accelerationPerTickSquared = acceleration.toVec3().toMinecraft()
        this.accelerationTicks = ticks
    }

    fun acceleration(x: Number, y: Number, z: Number, ticks: Int = -1): ParticleSpawnSpec =
        acceleration(Acceleration.blocksPerTickSquared(x.toDouble(), y.toDouble(), z.toDouble()), ticks)

    fun acceleration(acceleration: Vec3, ticks: Int = -1): ParticleSpawnSpec = apply {
        requireLocalized(ticks >= -1) { translation("error.particle.acceleration_ticks") }
        this.accelerationPerTickSquared = acceleration
        this.accelerationTicks = ticks
    }

    fun glowing(glowing: Boolean): ParticleSpawnSpec = apply { this.glowing = glowing }

    fun lightLevel(level: Int): ParticleSpawnSpec = apply {
        this.lightLevel = level.coerceIn(0, 15)
        this.emitsLight = this.lightLevel > 0
    }

    /** 显式开关向外照明；等级沿用 [lightLevel]（默认 0，需配合 [lightLevel] 提亮）。 */
    fun emitsLight(enabled: Boolean = true): ParticleSpawnSpec = apply { this.emitsLight = enabled }

    private fun spec(): ParticleVisual = visual ?: ParticleVisual().also { visual = it }

    /** 对外光强静态乘数（>= 0；1 = 原始亮度）。只影响动态光照，不改片元外观。 */
    fun lightIntensity(multiplier: Float): ParticleSpawnSpec = apply { spec().lightIntensity(multiplier) }

    /** 配置对外照明的形状。 */
    fun lightShape(shape: LightShape?): ParticleSpawnSpec = apply { spec().lightShape(shape) }

    /** 只向外照明，隐藏粒子外观。 */
    fun lightOnly(enabled: Boolean): ParticleSpawnSpec = apply { spec().lightOnly(enabled) }

    /** 外观规格（贴图 / UV / 各向异性 / 朝向 / 加色）；按拷贝存。 */
    fun throughBlocks(enabled: Boolean): ParticleSpawnSpec = apply { spec().throughBlocks(enabled) }

    fun visual(visual: ParticleVisual): ParticleSpawnSpec = apply {
        this.visual = visual.copy()
        this.glowing = visual.glowing
        this.lightLevel = visual.lightLevel
        this.emitsLight = visual.emitsLight
    }

    /** 直接给一条寿命曲线。 */
    fun curve(curve: ParticleCurve): ParticleSpawnSpec =
        apply { lifeCurve = (lifeCurve ?: ParticleLifeCurve.EMPTY).plus(curve) }

    /** 给某个通道的关键帧。 */
    fun curve(channel: CurveChannel, keys: List<CurveKey>): ParticleSpawnSpec =
        apply { lifeCurve = (lifeCurve ?: ParticleLifeCurve.EMPTY).plus(ParticleCurve(channel, keys)) }

    /** 直接给整套寿命曲线。 */
    fun lifeCurve(curve: ParticleLifeCurve): ParticleSpawnSpec = apply { this.lifeCurve = curve }

    /** 出生包用的外观：显式照明要写成外观标记，否则客户端不会向世界投光。 */
    internal fun resolvedVisual(): ParticleVisual? {
        if (!emitsLight) return visual
        val v = visual?.copy() ?: ParticleVisual()
        v.emitsLight = true
        return v
    }

    /** 透明度曲线（乘数）。 */
    fun alphaCurve(vararg keys: CurveKey): ParticleSpawnSpec = curve(ParticleCurve.alpha(*keys))

    /** 尺寸曲线（乘数；>1 变大、<1 缩小）。 */
    fun sizeCurve(vararg keys: CurveKey): ParticleSpawnSpec = curve(ParticleCurve.scale(*keys))

    /** 对外光强曲线（乘数；只影响动态光照，不改片元外观）。 */
    fun lightCurve(vararg keys: CurveKey): ParticleSpawnSpec = curve(ParticleCurve.light(*keys))

    /** RGB 三条颜色曲线（乘数，逐通道给关键帧）。 */
    fun colorCurve(red: List<CurveKey>, green: List<CurveKey>, blue: List<CurveKey>): ParticleSpawnSpec = apply {
        curve(ParticleCurve(CurveChannel.RED, red))
        curve(ParticleCurve(CurveChannel.GREEN, green))
        curve(ParticleCurve(CurveChannel.BLUE, blue))
    }

    /** 寿命最后 [ticks] tick 内 alpha 淡到 0（需要有限寿命）。 */
    fun fadeOut(ticks: Int, easing: EasingType = EasingType.EASE_IN): ParticleSpawnSpec = apply {
        fadeOutTicks = ticks
        fadeOutEasing = easing
    }

    /** 寿命最后 [ticks] tick 内缩到 [factor] 倍（需要有限寿命）。 */
    fun shrinkTo(factor: Float, ticks: Int, easing: EasingType = EasingType.EASE_IN): ParticleSpawnSpec = apply {
        shrinkTarget = factor
        shrinkTicks = ticks
        shrinkEasing = easing
    }

    /**
     * 首帧插值端点：第一帧从 [prev] 渲染到 [position]，与 `track` 的段同语义。
     */
    fun prevPosition(prev: Vec3): ParticleSpawnSpec = apply { this.prev = prev }

    internal var fadeOutTicks: Int = 0
    internal var fadeOutEasing: EasingType = EasingType.EASE_IN
    internal var shrinkTarget: Float = 1f
    internal var shrinkTicks: Int = 0
    internal var shrinkEasing: EasingType = EasingType.EASE_IN

    /** 展开 [fadeOut] / [shrinkTo] 后的最终曲线（需要寿命已知）。 */
    internal fun resolvedLifeCurve(): ParticleLifeCurve? = lifeCurve.withLifeEnd(
        lifetime, fadeOutTicks, fadeOutEasing, shrinkTarget, shrinkTicks, shrinkEasing,
    )

    /** 复制一份（含曲线引用；曲线不可变，可共享）。 */
    fun copy(): ParticleSpawnSpec {
        val c = ParticleSpawnSpec()
        c.position = position
        c.color = color
        c.scale = scale
        c.lifetime = lifetime
        c.glowing = glowing
        c.lightLevel = lightLevel
        c.emitsLight = emitsLight
        c.visual = visual?.copy()
        c.lifeCurve = lifeCurve
        c.velocityPerTick = velocityPerTick
        c.accelerationPerTickSquared = accelerationPerTickSquared
        c.accelerationTicks = accelerationTicks
        c.prev = prev
        c.fadeOutTicks = fadeOutTicks
        c.fadeOutEasing = fadeOutEasing
        c.shrinkTarget = shrinkTarget
        c.shrinkTicks = shrinkTicks
        c.shrinkEasing = shrinkEasing
        return c
    }

    companion object {
        @JvmStatic
        fun at(x: Number, y: Number, z: Number): ParticleSpawnSpec =
            ParticleSpawnSpec().position(x, y, z)

        @JvmStatic
        fun at(position: Vec3): ParticleSpawnSpec = ParticleSpawnSpec().position(position)
    }
}

/** 寿命确定后按淡出、缩放顺序追加，同一通道仍与显式曲线相乘。 */
internal fun ParticleLifeCurve?.withLifeEnd(
    lifetime: Int, fadeTicks: Int, fadeEasing: EasingType, factor: Float, shrinkTicks: Int, shrinkEasing: EasingType,
): ParticleLifeCurve? {
    if (fadeTicks <= 0 && shrinkTicks <= 0) return this
    var out = this ?: ParticleLifeCurve.EMPTY
    if (fadeTicks > 0) out = out.plus(LifeCurveSugar.fadeOut(lifetime, fadeTicks, fadeEasing))
    if (shrinkTicks > 0) out = out.plus(LifeCurveSugar.shrinkTo(lifetime, factor, shrinkTicks, shrinkEasing))
    return out
}
