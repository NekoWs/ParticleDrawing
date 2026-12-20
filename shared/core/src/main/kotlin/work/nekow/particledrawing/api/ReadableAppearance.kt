package work.nekow.particledrawing.api

import work.nekow.particledrawing.light.LightShape
import work.nekow.particledrawing.math.ResourceId
import work.nekow.particledrawing.i18n.requireLocalized
import work.nekow.particledrawing.i18n.translation

/** 世界格尺寸上限：防止 Double→Float 溢出成 Infinity。 */
private const val MAX_WORLD_SIZE = 256.0

// 命名外观门面：把“世界尺寸 / 全亮 / 对外照明 / 混合 / 朝向”一次写清，
// 单颗、批量、Draw 与发射器都还是同一份 ParticleVisual，不新增渲染模型。

/** 对外照明；与全亮无关。 */
class Light private constructor(
    val level: Int,
    val intensity: Float,
    val emits: Boolean,
    /** 只发光、不画外观：光强不随透明度和尺寸衰减。 */
    val only: Boolean = false,
    val shape: LightShape? = null,
) {

    /** 附加射灯或点光的形状，沿用等级、强度和可见性。 */
    fun withShape(shape: LightShape?): Light = Light(level, intensity, emits, only, shape?.validated())

    override fun toString(): String = when {
        only -> "Light(level=$level, intensity=$intensity, only=true)"
        !emits -> "Light.none"
        else -> "Light(level=$level, intensity=$intensity)"
    }

    companion object {
        @JvmStatic
        fun none(): Light = Light(0, 1f, false)

        /** 向外照明；[level] 为 0 时等价 none。 */
        @JvmStatic
        @JvmOverloads
        fun level(level: Int, intensity: Float = 1f): Light {
            requireLocalized(level in 0..15) { translation("error.light.level") }
            requireLocalized(intensity.isFinite() && intensity >= 0f) { translation("error.light.intensity") }
            return Light(level, intensity, level > 0)
        }

        /** 只发光不画外观（腰灯、饰品灯）：外观由物品模型表达，这里只提供照明。 */
        @JvmStatic
        @JvmOverloads
        fun only(level: Int, intensity: Float = 1f): Light {
            // 只发光不画外观，等级 0 等于既看不见又不亮，直接拒绝。
            requireLocalized(level in 1..15) { translation("error.light.level") }
            requireLocalized(intensity.isFinite() && intensity >= 0f) { translation("error.light.intensity") }
            return Light(level, intensity, true, true)
        }
    }
}

/** 混合方式。 */
enum class Blend {
    ALPHA,
    ADDITIVE,
}

/** 片元朝向。 */
enum class Facing {
    BILLBOARD,
    FIXED,
}

/**
 * 外观构建器。Kotlin 用 [particleVisual]，Java 用 [ParticleAppearance.builder]。
 *
 * 默认值保持旧 API：不发光、不投光、广告牌、普通 alpha 混合。
 */
class ParticleVisualBuilder {

    var style: ParticleStyle? = null
    var texture: String? = null
    var uv: FloatArray? = null
    var worldWidth: Length? = null
    var worldHeight: Length? = null
    var fullBright: Boolean = false
    var light: Light = Light.none()
    var blend: Blend = Blend.ALPHA
    var orderedAlpha: Boolean = false
    var throughBlocks: Boolean = false
    var facing: Facing = Facing.BILLBOARD
    var spin: Angle = Angle.radians(0.0)
    var spinLocal: Boolean = true
    var alignVelocity: Boolean = false
    var velocityAxis: VelocityStretch.Axis = VelocityStretch.Axis.X
    var stretch: Double = 0.6
    var softFade: Length = Length.blocks(0.0)
    var sceneMaterial: ParticleSceneMaterial = ParticleSceneMaterial.NONE
    var trailTicks: Int = 0
    var trailSides: Int = 0
    var trailStyle: ParticleTrailStyle = ParticleTrailStyle.DEFAULT
    var model: ResourceId? = null

    fun velocityStretch(gain: Double): ParticleVisualBuilder {
        return velocityStretch(velocityAxis, gain)
    }

    fun velocityStretch(axis: VelocityStretch.Axis, gain: Double): ParticleVisualBuilder {
        alignVelocity = true
        velocityAxis = axis
        stretch = gain
        return this
    }

    fun softFade(distance: Length): ParticleVisualBuilder {
        softFade = distance
        return this
    }

    fun trail(ticks: Int): ParticleVisualBuilder {
        trailTicks = ticks
        return this
    }

    /** 世界格尺寸；只给宽度时高度同宽。 */
    fun worldSize(width: Length, height: Length = width): ParticleVisualBuilder {
        width.requirePositive(translation("field.width").resolve())
        height.requirePositive(translation("field.height").resolve())
        requireLocalized(width.blocks <= MAX_WORLD_SIZE && height.blocks <= MAX_WORLD_SIZE) {
            translation("error.parameter.length_limit", MAX_WORLD_SIZE.toInt())
        }
        worldWidth = width
        worldHeight = height
        return this
    }

    /** 贴图 / 子矩形 UV。 */
    fun texture(name: String): ParticleVisualBuilder {
        texture = name
        style = null
        return this
    }

    /** 按年龄与寿命播放资源包中的粒子贴图序列。 */
    fun particleTexture(particle: String): ParticleVisualBuilder = texture(ParticleTextures.of(particle))

    fun particleTexture(particle: String, frame: Int): ParticleVisualBuilder = texture(ParticleTextures.of(particle, frame))

    fun animatedParticleTexture(particle: String, fps: Double): ParticleVisualBuilder = texture(ParticleTextures.animated(particle, fps))

    fun uv(u0: Float, v0: Float, u1: Float, v1: Float): ParticleVisualBuilder {
        uv = floatArrayOf(u0, v0, u1, v1)
        return this
    }

    fun style(style: ParticleStyle): ParticleVisualBuilder {
        this.style = style
        texture = null
        return this
    }

    fun fullBright(enabled: Boolean): ParticleVisualBuilder {
        fullBright = enabled
        return this
    }

    fun light(light: Light): ParticleVisualBuilder {
        this.light = light
        return this
    }

    fun blend(blend: Blend): ParticleVisualBuilder {
        this.blend = blend
        return this
    }

    fun orderedAlpha(enabled: Boolean): ParticleVisualBuilder = apply { orderedAlpha = enabled }

    fun throughBlocks(enabled: Boolean): ParticleVisualBuilder = apply { throughBlocks = enabled }

    fun facing(facing: Facing): ParticleVisualBuilder {
        this.facing = facing
        return this
    }

    fun spin(angle: Angle, local: Boolean = true): ParticleVisualBuilder {
        this.spin = angle
        this.spinLocal = local
        return this
    }

    fun build(): ParticleVisual {
        requireLocalized(style == null || texture == null) { translation("error.visual.style_texture") }
        val visual = ParticleVisual()
        style?.let { visual.style(it) }
        texture?.let { visual.texture(it) }
        uv?.let { visual.uv(it[0], it[1], it[2], it[3]) }
        val w = worldWidth
        val h = worldHeight
        if (w != null && h != null) {
            visual.anisoWorld(w.blocks.toFloat(), h.blocks.toFloat())
        }
        visual.glowing = fullBright
        visual.lightLevel = light.level
        visual.lightIntensity = light.intensity
        visual.emitsLight = light.emits || light.only
        visual.lightOnly = light.only
        visual.lightShape = light.shape
        visual.additive = blend == Blend.ADDITIVE
        visual.orderedAlpha = orderedAlpha
        visual.throughBlocks = throughBlocks
        visual.billboard = facing == Facing.BILLBOARD
        visual.spinXDeg = 0.0
        visual.spinYDeg = 0.0
        visual.spinZDeg = Math.toDegrees(spin.radians)
        visual.spinLocal = spinLocal
        visual.alignVelocity = alignVelocity
        visual.velocityAxis = velocityAxis
        visual.stretch = stretch
        visual.softFade = softFade.requireNonNegative(translation("field.length").resolve()).blocks
        visual.sceneMaterial = sceneMaterial
        visual.trailTicks = trailTicks
        visual.trailSides = trailSides
        visual.trailStyle = trailStyle
        visual.model = model
        return visual
    }
}

fun particleVisual(block: ParticleVisualBuilder.() -> Unit): ParticleVisual =
    ParticleVisualBuilder().apply(block).build()

/** Java 静态入口。 */
object ParticleAppearance {
    @JvmStatic
    fun builder(): ParticleVisualBuilder = ParticleVisualBuilder()

    @JvmStatic
    fun create(): ParticleVisual = ParticleVisual()

    @JvmStatic
    fun lightNone(): Light = Light.none()

    @JvmStatic
    @JvmOverloads
    fun light(level: Int, intensity: Float = 1f): Light = Light.level(level, intensity)
}
