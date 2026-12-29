package work.nekow.particledrawing.api

import work.nekow.particledrawing.math.ResourceId
import work.nekow.particledrawing.light.LightFalloff
import work.nekow.particledrawing.light.LightShape

import work.nekow.particledrawing.math.Vec3
import work.nekow.particledrawing.animation.UvData
import work.nekow.particledrawing.util.BuiltinTextures
import work.nekow.particledrawing.util.VisualMath
import kotlin.math.max
import kotlin.math.roundToInt
import work.nekow.particledrawing.i18n.requireLocalized
import work.nekow.particledrawing.i18n.translation

/**
 * 逐粒子外观规格：贴图 / 子矩形 UV / 各向异性尺寸 / 朝向 / 加法混合 / 免光照。
 *
 * 外观在生成时同步给客户端。对外光强和光源形状可在运行期通过单粒子句柄修改。
 *
 * 尺寸口径二选一：编辑器单位（默认，渲染整宽 = 值 × 0.2 格 × 贴图尺寸系数）或世界格（[anisoWorld]）。
 *
 * 可变对象加链式方法：[copy] 一份改局部，避免多颗粒子共用同一个实例。
 */
class ParticleVisual {

    /** 贴图名：`ParticleManager.registerTexture` 注册的名字，或 [ParticleStyle] 的内置名；null = 纯白方块。 */
    var texture: String? = null

    /** 子矩形 UV（贴图像素，顺序 u0, v0, u1, v1）；null = 整图。写入请走 [uv]。 */
    var uvRect: FloatArray? = null
        set(value) {
            if (value != null) {
                requireLocalized(value.size >= 4 && value[0].isFinite() && value[1].isFinite() &&
                    value[2].isFinite() && value[3].isFinite() && value[2] > value[0] && value[3] > value[1]) {
                    translation("error.visual.uv_rect")
                }
            }
            field = value
        }

    /** 各向异性长轴（四边形局部 X）尺寸；<=0 表示该轴沿用粒子的 `scale`。 */
    var scaleW: Float = 0f

    /** 各向异性短轴（四边形局部 Y）尺寸；<=0 表示该轴沿用粒子的 `scale`。 */
    var scaleH: Float = 0f

    /** 尺寸口径：false = 编辑器单位（同 `scale`）；true = 世界格整宽/整高。 */
    var worldUnits: Boolean = false

    /** 广告牌：true = 永远面向相机；false = 朝向固定（世界 +Z 起算），此时下面的自转角生效。 */
    var billboard: Boolean = true

    /** 自转角（度；X→Y→Z 内旋，与渲染层同一约定）。链式入口收弧度，见 [spin]。 */
    var spinXDeg: Double = 0.0
    var spinYDeg: Double = 0.0
    var spinZDeg: Double = 0.0

    /** 自转轴系：true = 局部轴（内旋）；false = 世界轴（外旋）。 */
    var spinLocal: Boolean = true

    /** 加法混合：亮部叠亮、有溢出感。与 [glowing] 不同，后者只免光照。 */
    var additive: Boolean = false

    /** Back-to-front source-over blending. Additive blending takes precedence. */
    var orderedAlpha: Boolean = false

    /** 忽略场景深度，允许从方块后方看到粒子。 */
    var throughBlocks: Boolean = false

    /** 免光照（全亮，不受世界光照影响）。只影响片元，不会自动向外投光。 */
    var glowing: Boolean = false

    /** 向外发出的光照等级 (0-15)，越界自动夹取；只有 [emitsLight] 为 true 时生效。默认 0 = 不投光。 */
    var lightLevel: Int = 0
        set(value) {
            field = value.coerceIn(0, 15)
        }

    /**
     * 是否作为动态光源向外照明。
     *
     * 与 [glowing]（片元免光照/全亮）分开：旧 API 用 `glowing = true` 同时承担两件事，
     * 现在 `glow` 只免光照；需要照亮世界必须显式打开本标志（命令写法 `look light <0..15>`）。
     */
    var emitsLight: Boolean = false

    /** 只发光、不画外观；见 [lightOnly]。打开时自动打开 [emitsLight]。 */
    var lightOnly: Boolean = false
        set(value) {
            field = value
            if (value) emitsLight = true
        }

    /**
     * 对外光强的静态乘数（缺省 1）。
     *
     * 与 [lightLevel] 分开：等级决定基础亮度，本值在生命周期包络之外再乘一次，
     * 便于同一套发光外观按法术调暗或调亮。运行时改它用
     * [ParticleHandle.lightIntensity]，不会改片元透明度或全亮标志。
     */
    var lightIntensity: Float = 1f

    /**
     * 光源形状：半径、锥角、朝向、衰减曲线；null = 老行为（点光、线性、全局半径）。
     *
     * 只影响「向世界投光」，不影响片元本身的颜色，[lightOnly] 的粒子靠它决定光斑形状。
     */
    var lightShape: LightShape? = null
        set(value) {
            field = value?.validated()
        }

    /**
     * 长轴自动对齐速度并按速度拉长，用于火花、雨线、彗尾这类「拉丝」效果。
     *
     * 对齐必须关掉广告牌：四边形的朝向由速度决定，不能再被相机覆盖。
     * 需要各向异性尺寸才有「长轴」，所以打开时同时保证有一颗可写尺寸。
     */
    var alignVelocity: Boolean = false

    /** 对齐和拉长的纹理局部正轴，缺省为 X（宽度）。Y 对应高度。 */
    var velocityAxis: VelocityStretch.Axis = VelocityStretch.Axis.X

    /** 拉丝强度：长度系数 = 1 + stretch × 速度（格/刻），0 表示只对齐不拉长。 */
    var stretch: Double = 0.6
        set(value) {
            ParticleRenderOptions.validateStretch(value)
            field = value
        }

    /** 开启速度对齐，指定纹理局部正轴和拉丝强度。 */
    fun velocityStretch(axis: VelocityStretch.Axis, stretch: Double): ParticleVisual = apply {
        this.stretch = stretch
        velocityAxis = axis
        alignVelocity = true
    }

    /** 软粒子采样半径（格）：>0 时粒子贴近方块会淡出，消除插进地面的硬边。 */
    var softFade: Double = 0.0
        set(value) {
            ParticleRenderOptions.validateSoftFade(value)
            field = value
        }

    /** 逐像素深度淡出、场景折射与泛光。 */
    var sceneMaterial: ParticleSceneMaterial = ParticleSceneMaterial.NONE

    /** 拖尾历史长度（刻），0 关闭。 */
    var trailTicks: Int = 0
        set(value) {
            ParticleRenderOptions.validateTrail(value)
            field = value
        }

    /** 客户端资源包中的粒子模型。 */
    var model: ResourceId? = null
        set(value) {
            requireLocalized(value == null || value.toString().length <= MAX_MODEL_ID) { translation("error.mesh.model_id", MAX_MODEL_ID) }
            field = value
        }

    /** 0 使用面向镜头的丝带；3..12 使用指定边数的管状截面。 */
    var trailSides: Int = 0
        set(value) {
            ParticleRenderOptions.validateTrailSides(value)
            field = value
        }

    /** 仅用于拖尾。历史长度仍由 [trailTicks] 控制。 */
    var trailStyle: ParticleTrailStyle = ParticleTrailStyle.DEFAULT

    fun trailStyle(style: ParticleTrailStyle): ParticleVisual = apply { trailStyle = style }

    /** 配置对外照明的形状。null 清除显式形状。 */
    fun lightShape(shape: LightShape?): ParticleVisual = apply { lightShape = shape?.validated() }

    /** 设成射灯：半径、外锥半角、内锥半角（0 = 自动 60%）、边缘锐度。 */
    @JvmOverloads
    fun spotlight(range: Double, outerDeg: Double, innerDeg: Double = 0.0, edge: Double = 1.0): ParticleVisual =
        lightShape((lightShape ?: LightShape.POINT).copy(range = range, outerDeg = outerDeg, innerDeg = innerDeg, edge = edge))

    /** 设射灯朝向（度）：偏航绕 Y，俯仰向下为负。 */
    fun lightDirection(yawDeg: Double, pitchDeg: Double): ParticleVisual =
        lightShape((lightShape ?: LightShape.POINT).withDirection(yawDeg, pitchDeg))

    /** 设衰减曲线；[range] 不传就保持现状（0 = 沿用全局半径）。 */
    @JvmOverloads
    fun lightFalloff(falloff: LightFalloff, range: Double = lightShape?.range ?: 0.0): ParticleVisual =
        lightShape((lightShape ?: LightShape.POINT).withFalloff(falloff, range))

    /** 用整张贴图（[name] 见 [texture]）；会清掉之前设的子矩形 UV。 */
    fun texture(name: String): ParticleVisual {
        // 贴图名随生成包内联下发，长度上限与 TextureRegistry 的登记上限一致
        requireLocalized(name.length <= MAX_TEXTURE_NAME) { translation("error.texture.name_length", name.length, MAX_TEXTURE_NAME) }
        ParticleTextures.parse(name)
        texture = name
        uvRect = null
        return this
    }

    /** 复用原版或模组粒子的动态贴图，按粒子的年龄与寿命换帧。 */
    fun particleTexture(particle: String): ParticleVisual = texture(ParticleTextures.of(particle))

    /** 显式选择静态帧。 */
    fun particleTexture(particle: String, frame: Int): ParticleVisual = texture(ParticleTextures.of(particle, frame))

    fun animatedParticleTexture(particle: String, fps: Double): ParticleVisual = texture(ParticleTextures.animated(particle, fps))

    /** 用内置形状（[ParticleStyle.SQUARE] 等价于「无贴图」）。 */
    fun style(style: ParticleStyle): ParticleVisual {
        texture = style.textureName
        uvRect = null
        return this
    }

    /** 取贴图的子矩形（贴图像素，顺序 u0, v0, u1, v1）。 */
    fun uv(u0: Float, v0: Float, u1: Float, v1: Float): ParticleVisual {
        uvRect = floatArrayOf(u0, v0, u1, v1)
        return this
    }

    private fun requireFiniteScale(value: Float, key: String) {
        requireLocalized(value.isFinite() && kotlin.math.abs(value) <= 1024f) { translation(key) }
    }

    /** 各向异性尺寸（编辑器单位）：长轴 [w]、短轴 [h]。 */
    fun aniso(w: Float, h: Float): ParticleVisual {
        requireFiniteScale(w, "error.visual.aniso")
        requireFiniteScale(h, "error.visual.aniso")
        scaleW = w
        scaleH = h
        worldUnits = false
        return this
    }

    /** 各向异性尺寸（世界格整宽/整高），与贴图尺寸无关。 */
    fun anisoWorld(w: Float, h: Float): ParticleVisual {
        requireFiniteScale(w, "error.visual.aniso")
        requireFiniteScale(h, "error.visual.aniso")
        scaleW = w
        scaleH = h
        worldUnits = true
        return this
    }

    /** 广告牌开关；false 时朝向固定，需要自己给 [spin] 或 [alignTo]。 */
    fun billboard(enabled: Boolean): ParticleVisual {
        billboard = enabled
        return this
    }

    /** 绕四边形法线（局部 Z）旋转 [radians] 弧度。 */
    @JvmOverloads
    fun spin(radians: Double, spinLocal: Boolean = true): ParticleVisual =
        spin(0.0, 0.0, radians, spinLocal)

    /** 三轴自转（弧度）。[spinLocal] = false 时按世界轴外旋。 */
    @JvmOverloads
    fun spin(radiansX: Double, radiansY: Double, radiansZ: Double, spinLocal: Boolean = true): ParticleVisual {
        requireLocalized(radiansX.isFinite() && radiansY.isFinite() && radiansZ.isFinite()) { translation("error.visual.spin") }
        spinXDeg = Math.toDegrees(radiansX)
        spinYDeg = Math.toDegrees(radiansY)
        spinZDeg = Math.toDegrees(radiansZ)
        this.spinLocal = spinLocal
        return this
    }

    /**
     * 把长轴（四边形局部 X）对齐到 `to - from` 方向，用于「一条丝沿线段躺好」。
     *
     * 会一并关掉广告牌（广告牌下自转不生效）。方向为零向量时保持默认朝向。
     */
    fun alignTo(from: Vec3, to: Vec3): ParticleVisual {
        val dx = to.x - from.x
        val dy = to.y - from.y
        val dz = to.z - from.z
        // 零长度方向没有「长轴」可言：保持默认朝向，不要关掉广告牌。
        if (dx * dx + dy * dy + dz * dz < 1e-12) return this
        val e = VisualMath.longAxisEulerDegrees(dx, dy, dz)
        spinXDeg = e[0]
        spinYDeg = e[1]
        spinZDeg = e[2]
        spinLocal = true
        billboard = false
        return this
    }

    /** 加法混合开关。 */
    fun additive(enabled: Boolean): ParticleVisual {
        additive = enabled
        return this
    }

    fun orderedAlpha(enabled: Boolean): ParticleVisual = apply { orderedAlpha = enabled }

    fun throughBlocks(enabled: Boolean): ParticleVisual = apply { throughBlocks = enabled }

    /** 免光照开关（只让片元全亮，不改变是否向外投光）。 */
    fun glowing(enabled: Boolean): ParticleVisual {
        glowing = enabled
        return this
    }

    /** 向外照明等级 (0-15)；显式调用本方法即打开 [emitsLight]，0 关闭照明。 */
    fun lightLevel(level: Int): ParticleVisual {
        lightLevel = level.coerceIn(0, 15)
        emitsLight = lightLevel > 0
        return this
    }

    /** 是否作为动态光源向外照明；与 [glowing] 独立。 */
    fun emitsLight(enabled: Boolean): ParticleVisual {
        emitsLight = enabled
        return this
    }

    /**
     * 只当光源、不画外观。
     *
     * 开启后不再提交任何片元，地面照明只由 [lightLevel]、[lightIntensity] 和显式光照曲线决定，
     * 不受透明度和尺寸影响；锚定、插值、视距同步与移除流程照常。适合挂在外观已由物品模型
     * 表达的对象上（腰灯、饰品灯）。默认关闭，普通特效仍随透明度和大小淡出。
     *
     * 开启会一并把 [emitsLight] 置为 true，否则这个粒子不会照亮任何东西。
     */
    fun lightOnly(enabled: Boolean): ParticleVisual {
        lightOnly = enabled
        if (enabled) emitsLight = true
        return this
    }

    /** 对外光强乘数（>= 0；1 = 原始亮度）。只影响动态光照。 */
    fun lightIntensity(multiplier: Float): ParticleVisual {
        requireLocalized(multiplier.isFinite() && multiplier >= 0f) { translation("error.light.intensity") }
        lightIntensity = multiplier
        return this
    }

    var uvGrid: ParticleUvGrid? = null

    /** 复制一份（含 [uvRect] 数组本身），供同一份外观加局部微调的场景用。 */
    fun copy(): ParticleVisual {
        val c = ParticleVisual()
        c.texture = texture
        c.uvRect = uvRect?.copyOf()
        c.scaleW = scaleW
        c.scaleH = scaleH
        c.worldUnits = worldUnits
        c.billboard = billboard
        c.spinXDeg = spinXDeg
        c.spinYDeg = spinYDeg
        c.spinZDeg = spinZDeg
        c.spinLocal = spinLocal
        c.additive = additive
        c.orderedAlpha = orderedAlpha
        c.throughBlocks = throughBlocks
        c.glowing = glowing
        c.lightLevel = lightLevel
        c.emitsLight = emitsLight
        c.lightOnly = lightOnly
        c.lightIntensity = lightIntensity
        c.lightShape = lightShape
        c.alignVelocity = alignVelocity
        c.velocityAxis = velocityAxis
        c.stretch = stretch
        c.softFade = softFade
        c.sceneMaterial = sceneMaterial
        c.trailTicks = trailTicks
        c.trailSides = trailSides
        c.trailStyle = trailStyle
        c.model = model
        c.uvGrid = uvGrid
        return c
    }

    /** 是否给了各向异性尺寸（任一轴 > 0）。 */
    fun hasAniso(): Boolean = scaleW > 0f || scaleH > 0f

    /**
     * 是否一个字都没设过（默认外观，渲染成纯白方块）。
     * [lightLevel] 只在 [emitsLight] 为 true 时生效，已由 [emitsLight] 覆盖，这里不再单独判。
     */
    fun isPristine(): Boolean = texture == null && uvRect == null && !hasAniso() &&
        billboard && spinXDeg == 0.0 && spinYDeg == 0.0 && spinZDeg == 0.0 && spinLocal &&
        !additive && !orderedAlpha && !throughBlocks && !glowing && !emitsLight && !lightOnly && lightIntensity == 1f && lightShape == null &&
        !alignVelocity && softFade == 0.0 && !sceneMaterial.active && trailTicks == 0 && trailSides == 0 &&
        trailStyle == ParticleTrailStyle.DEFAULT && model == null && uvGrid == null

    /**
     * 解析成渲染用的 UV，由客户端调用。[texW]/[texH] 是已注册贴图的像素尺寸，未知传 0。
     * 无贴图返回 null。
     *
     * 整图取景框在贴图未知时不写死尺寸（[UvData.texSize] 记 0），晚到的贴图才能按实际尺寸
     * 重算尺寸系数，见 [texScaleOf]。
     */
    fun toUvData(texW: Int, texH: Int): UvData? {
        val name = texture ?: return null
        val rect = uvRect
        val x0: Int
        val y0: Int
        val w: Int
        val h: Int
        if (rect != null) {
            // 公开数组可能被直接写坏（NaN/反转）；这里不抛异常，退回整图渲染。
            if (rect.size < 4 || !rect[0].isFinite() || !rect[1].isFinite() ||
                !rect[2].isFinite() || !rect[3].isFinite() || rect[2] <= rect[0] || rect[3] <= rect[1]
            ) return null
            x0 = rect[0].roundToInt()
            y0 = rect[1].roundToInt()
            w = max(1, (rect[2] - rect[0]).roundToInt())
            h = max(1, (rect[3] - rect[1]).roundToInt())
        } else {
            x0 = 0
            y0 = 0
            // 资源引用始终取当前整图，资源包换分辨率后不沿用旧像素取景框。
            val resourceTexture = name.startsWith("particle:") || ParticleSheets.isReference(name)
            w = if (texW > 0 && !resourceTexture) texW else 0
            h = if (texH > 0 && !resourceTexture) texH else 0
        }
        // STATIC：始终取 (x0, y0) 起的 w×h 像素；texSize 决定渲染尺寸系数
        return UvData(
            name, UvData.Mode.STATIC,
            intArrayOf(w, h), intArrayOf(x0, y0),
            intArrayOf(w, h), intArrayOf(w, h),
            1f, 0, true,
        )
    }

    /**
     * 解析成渲染用的各向异性缩放三元组，由客户端调用。[fallbackScale] 是粒子自身的 `scale`，
     * [texScale] 是贴图尺寸系数。返回 `[长轴, 短轴, 1]`；未给各向异性时返回 null。
     */
    fun resolvedAniso(fallbackScale: Float, texScale: Float): FloatArray? {
        if (!hasAniso()) return null
        val w = if (scaleW > 0f) scaleW else fallbackScale
        val h = if (scaleH > 0f) scaleH else fallbackScale
        if (!worldUnits) return floatArrayOf(w, h, 1f)
        // 沿用的轴本来就是编辑器单位的 fallbackScale，不能再按「世界整宽」换算一次。
        return floatArrayOf(
            if (scaleW > 0f) VisualMath.editorUnitsForWorldWidth(w, texScale) else w,
            if (scaleH > 0f) VisualMath.editorUnitsForWorldWidth(h, texScale) else h,
            1f,
        )
    }

    companion object {
        const val MAX_TRAIL_TICKS = 32
        const val MAX_MODEL_ID = 256
        /** 贴图名长度上限（与 TextureRegistry 的登记上限一致）。 */
        const val MAX_TEXTURE_NAME = 256

        /**
         * 贴图尺寸系数：UV 取景框（[UvData.texSize]）最长边 / 16，基准 16px 时为 1。
         * 取景框未定时（整图且出生时贴图尺寸未知）用 [texW]/[texH]；两者都没有时按 16 计（系数 1）。
         * [worldUnits] 口径换算世界格时也用它。
         */
        @JvmStatic
        fun texScaleOf(uv: UvData?, texW: Int, texH: Int): Float {
            val size = uv?.texSize
            val box = if (size != null) max(size[0], size[1]) else 0
            if (uv?.texture == BuiltinTextures.SOFT_DOT_HD) {
                return if (box > 0) box.toFloat() / BuiltinTextures.SOFT_DOT_HD_SIZE else 1f
            }
            if (box > 0) return box / 16f
            // 整张资源贴图按一张标准图标计，资源包像素密度不改变粒子的世界尺寸。
            if (uv?.texture?.let { it.startsWith("particle:") || ParticleSheets.isReference(it) } == true) return 1f
            val dim = max(texW, texH)
            return if (dim > 0) dim / 16f else 1f
        }

        /** [texScaleOf] 的简写：贴图尺寸未知时按整图 16px 计。 */
        @JvmStatic
        fun texScale(uv: UvData?): Float = texScaleOf(uv, 0, 0)
    }
}
