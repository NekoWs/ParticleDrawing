package work.nekow.particledrawing.core.client

import net.minecraft.client.Minecraft
import net.minecraft.client.multiplayer.ClientLevel
import net.minecraft.client.particle.ParticleRenderType
import net.minecraft.client.renderer.state.level.QuadParticleRenderState
import net.minecraft.client.renderer.texture.TextureAtlasSprite
import net.minecraft.data.AtlasIds
import net.minecraft.resources.Identifier
import net.minecraft.util.Mth
import net.minecraft.world.phys.Vec3
import org.joml.Quaternionf
import org.joml.Vector4f
import work.nekow.particledrawing.api.ParticleRenderOptions
import work.nekow.particledrawing.animation.PlaybackClock
import work.nekow.particledrawing.animation.UvData
import work.nekow.particledrawing.api.Color
import work.nekow.particledrawing.api.ParticleVisual
import work.nekow.particledrawing.config.ParticleDrawingConfig
import work.nekow.particledrawing.lighting.DynamicLightManager
import work.nekow.particledrawing.util.VisualMath
import work.nekow.particledrawing.render.RibbonHistory
import java.util.UUID

// 连接渲染粒子与 Minecraft 粒子系统的桥接粒子，把自定义粒子的位置/颜色/缩放同步进原版渲染管线。
// 无贴图时染成纯色方块；有贴图（uv 非 null 且已注册）时按 UV 像素坐标（静态/填充/flipbook）采样 TextureCache 的 DynamicTexture。
@Suppress("unused")
class BridgeParticle(
    val particleId: UUID,
    level: ClientLevel,
    x: Double, y: Double, z: Double,
    color: Color,
    scale: Float,
    private var isGlowing: Boolean,
    private var uv: UvData? = null,
    private val additive: Boolean = false,
    private val textureClock: RenderParticle? = null,
    /** 只发光不画外观：不提交任何顶点，粒子本身仍在引擎里走时钟与光照收集。 */
    private val lightOnly: Boolean = false,
    orderedAlpha: Boolean = false,
) : ParticleBridgeBase(level, x, y, z, defaultSprite()) {

    internal fun belongsTo(world: ClientLevel): Boolean = level === world

    // 贴图解析结果（贴图已注册时才非 null）：Identifier + 尺寸
    @Volatile
    private var texEntry: TextureCache.Entry? = resolveTexture()

    // flipbook 计时起点（墙钟）
    private val animStartNanos: Long = System.nanoTime()
    private val textureSample = ParticleTextureSample()
    private val uvRegion get() = textureSample.region

    private fun updateTextureRegion(entry: TextureCache.Entry, partialTick: Float): Boolean =
        textureSample.update(entry, uv, animStartNanos, textureClock, age, frameFactor(partialTick))

    private fun textureSamplesAlpha(partialTick: Float): Boolean {
        val entry = texEntry ?: return false
        if (!entry.translucent) return false
        updateTextureRegion(entry, partialTick)
        return textureSample.samplesAlpha(uvGridCell)
    }

    // 贴图大小缩放因子：取景框最长边 / 16（基准 16px）。
    // 贴图可能晚于粒子到货（运行时登记），重解析时要跟着更新，所以是 var。
    private var texScale: Float = texScaleFor()

    // 上次解析时的贴图表版本：版本一变（有新贴图注册/缓存被清）就重解析
    private var seenTexVersion: Int = TextureCache.version()

    // 非均匀缩放：局部 X 轴（长）/ Y 轴（宽）两个半宽，单位 Minecraft 块
    private var scaleW: Float = 0f
    private var scaleH: Float = 0f

    // 未乘 texScale 的编辑器单位尺寸：贴图到货后重算渲染尺寸要用它
    private var baseScaleW: Float = 0f
    private var baseScaleH: Float = 0f

    // 外观插值端点（尺寸 / 颜色 / 透明度）：渲染帧按 partialTick 在「上一 tick → 本 tick」间插值；
    // 出生后第一次同步原子落地（见 AppearanceBlend）。
    private val blend = AppearanceBlend()
    internal var instanced = false
    private var recipeFrameHeld = false

    // 非广告牌朝向：billboard=false 时四边形静止朝世界 +Z，再按 spin 旋转（spinLocal=局部轴）
    private var billboard = true
    private var spinDeg = ZERO_ANGLES
    private var spinLocal = true

    // 朝向四元数与自转角一起缓存：顶点生成是每渲染帧每颗粒子都跑的热路径，
    // 自转只在同步时变，不能在那里现算三角函数
    private var orientQ: Quaternionf? = null
    private var orientDirty = true
    private var morphOrientation: MorphOrientation? = null

    internal fun yawAt(partialTick: Float): Double =
        morphOrientation?.yawAt(frameFactor(partialTick)) ?: if (billboard) 0.0 else spinDeg[1]

    internal fun pitchAt(partialTick: Float): Double =
        morphOrientation?.pitchAt(frameFactor(partialTick)) ?: if (billboard) 0.0 else spinDeg[0]

    internal fun syncMorphOrientation(yaw: Double?, pitch: Double?, snap: Boolean) {
        // 始终推进已有端点，未指定的轴保持当前位置。
        val orientation = morphOrientation ?: run {
            if (yaw == null && pitch == null) return
            MorphOrientation(yawAt(1f), pitchAt(1f)).also { morphOrientation = it }
        }
        orientation.set(yaw, pitch, snap)
    }

    /** 同步朝向（广告牌/自转；billboard=true 时自转被忽略）。 */
    fun syncOrientation(billboard: Boolean, spin: DoubleArray, spinLocal: Boolean) {
        if (this.billboard != billboard || this.spinLocal != spinLocal) orientDirty = true
        morphOrientation = null
        this.billboard = billboard
        this.spinLocal = spinLocal
        if (spin.size >= 3 && !spinDeg.contentEqualsFirstThree(spin)) {
            if (spinDeg === ZERO_ANGLES) spinDeg = spin.copyOf(3)
            else spin.copyInto(spinDeg, endIndex = 3)
            orientDirty = true
        }
    }

    /** 自转欧拉（度）→ 四元数（复用实例，只在自转变化后重算一次）。 */
    private fun orientationQuaternion(): Quaternionf {
        val rotation = orientQ ?: Quaternionf().also { orientQ = it }
        if (orientDirty) {
            orientationQuaternion(spinDeg, spinLocal, rotation)
            orientDirty = false
        }
        return rotation
    }

    /**
     * 贴图晚于粒子到货（运行时登记）时就地重解析。
     */
    private fun refreshTextureIfStale() {
        val entry = texEntry
        if (entry?.animation != null) TextureCache.touchSheet(entry)
        val version = TextureCache.version()
        if (version == seenTexVersion) return
        seenTexVersion = version
        texEntry = resolveTexture()
        val scale = texScaleFor()
        if (scale != texScale) {
            texScale = scale
            // 尺寸系数变了：按同一份编辑器单位尺寸重算，跳变落地避免插值出一次缩放
            applyScale(snap = true)
        }
        layerCache = null
    }

    init {
        xo = x
        yo = y
        zo = z

        setColor(color.r, color.g, color.b)
        alpha = color.a
        // 纳入贴图大小缩放：取景框越大粒子越大
        baseScaleW = scale
        baseScaleH = scale
        scaleW = baseScaleW * EDITOR_TO_MC_SCALE * texScale
        scaleH = baseScaleH * EDITOR_TO_MC_SCALE * texScale
        quadSize = scaleW  // 兼容原版字段（getQuadSize 回退）
        lifetime = Int.MAX_VALUE
        gravity = 0f
        hasPhysics = false

        // 出生状态两端同值，出生后第一次同步会把两端原子写成新值
        blend.initialize(rCol, gCol, bCol, alpha, scaleW, scaleH)
    }

    fun isGlowing(): Boolean = isGlowing

    // 世界坐标只读口：Particle.x/y/z 是 protected，渲染分组做视锥剔除读不到
    fun renderX(): Double = x
    fun renderY(): Double = y
    fun renderZ(): Double = z

    /** 更新 UV 参数（动画粒子 UV 通常只在 spawn 时设置一次）。 */
    fun setUv(uv: UvData?) {
        this.uv = uv
        textureSample.invalidate()
        this.texEntry = resolveTexture()
        this.texScale = texScaleFor()
        this.seenTexVersion = TextureCache.version()
        this.layerCache = null
        applyScale(snap = true)
    }

    /** 解析当前 UV 指向的贴图（贴图在 spawn 前已由动画管理器预加载）。 */
    private fun resolveTexture(): TextureCache.Entry? {
        val tex = uv?.texture ?: return TextureCache.defaultWhite()
        return TextureCache.get(tex) ?: TextureCache.defaultWhite()
    }

    /** 更新发光状态（本地动画逐 tick 求值时同步）；发光与非发光走不同光照路径，缓存立即失效。 */
    fun setGlowing(glowing: Boolean) {
        if (isGlowing != glowing) cachedLight = -1
        isGlowing = glowing
    }

    private var effects: ParticleRenderEffects? = null

    internal var model: ParticleModelRenderer.Model? = null
    internal var uvGridCell = 0
    internal var bloomRoute = BloomRoute.OFF
    internal var sceneMaterial = work.nekow.particledrawing.api.ParticleSceneMaterial.NONE
        get() = if (bloomRoute == BloomRoute.OFF) field
            else bloomRoute.resolve(field, ShaderCompat.bloomMode, ShaderCompat.shaderpackActive())
    internal fun nativeBloomPass(): Boolean = bloomRoute != BloomRoute.OFF &&
        bloomRoute.nativePass(ShaderCompat.bloomMode, ShaderCompat.shaderpackActive())
    internal var throughBlocks = false

    internal fun enableRenderEffects(visual: ParticleRenderOptions, previous: Vec3?, clock: PlaybackClock?) {
        val state = ParticleRenderEffects(visual, previous ?: Vec3(x, y, z), clock)
        effects = state
        if (previous != null) {
            state.syncPosition(previous.x, previous.y, previous.z, x, y, z, snap = false)
            state.record(x, y, z)
        }
    }

    internal var trailOwner: UUID? = null

    internal fun detachTrail(age: Int = 0, elapsedTicks: ((Float) -> Float)? = null): Boolean {
        if (effects?.detach(age, elapsedTicks) != true) return false
        xo = x; yo = y; zo = z
        blend.hold()
        return true
    }

    internal fun tickDetachedTrail() = effects?.tickDetached() == true
    internal fun setDetachedTrailPaused(paused: Boolean) { effects?.setDetachedPaused(paused) }

    internal fun recordTrail() {
        if (formulaPositionHidden()) return
        effects?.record(x, y, z)
    }

    internal fun syncTrail(history: RibbonHistory) {
        effects?.syncTrail(history)
    }

    internal fun holdRecipeFrame() {
        holdFrame()
        recipeFrameHeld = true
    }

    internal fun holdFrame() {
        xo = x; yo = y; zo = z
        blend.hold()
    }

    /**
     * 同步粒子位置。
     * @param snap true = 跳变到目标位置，false = 保留上一 tick 位置作为插值起点
     */
    fun syncPosition(x: Double, y: Double, z: Double, snap: Boolean = false, resetEffects: Boolean = snap) {
        recipeFrameHeld = false
        effects?.syncPosition(this.x, this.y, this.z, x, y, z, resetEffects)
        if (snap) {
            this.xo = x
            this.yo = y
            this.zo = z
        } else {
            this.xo = this.x
            this.yo = this.y
            this.zo = this.z
        }
        this.x = x
        this.y = y
        this.z = z
    }

    /**
     * 同步粒子颜色与透明度。
     *
     * 写入的是本 tick 的权威值；渲染帧上的中间值由 [extract] 按 partialTick 在上一 tick 与本 tick 之间插值。
     */
    fun syncColor(r: Float, g: Float, b: Float, a: Float, snap: Boolean = false) {
        blend.setColor(r, g, b, a, snap)
        rCol = r
        gCol = g
        bCol = b
        alpha = a
    }

    /**
     * 同步粒子缩放（标量，均匀）。
     */
    fun syncScale(scale: Float, snap: Boolean = false) = syncScale(scale, scale, snap)

    internal fun syncScale(width: Float, height: Float, snap: Boolean) {
        baseScaleW = width
        baseScaleH = height
        applyScale(snap)
    }

    /**
     * 同步粒子非均匀缩放（三分量数组 [sx, sy, sz]）。
     * sx → quad 长边（局部 X 轴），sy → quad 短边（局部 Y 轴），sz 暂存不参与渲染。
     */
    fun syncScaleArray(scaleArray: FloatArray, snap: Boolean = false) {
        baseScaleW = scaleArray[0]
        baseScaleH = scaleArray[1]
        applyScale(snap)
    }

    /** 按当前 texScale 把编辑器单位尺寸落到渲染尺寸与插值两端点上。 */
    private fun applyScale(snap: Boolean) {
        val w = baseScaleW * EDITOR_TO_MC_SCALE * texScale
        val h = baseScaleH * EDITOR_TO_MC_SCALE * texScale
        blend.setScale(w, h, snap)
        scaleW = w
        scaleH = h
        quadSize = w  // 兼容原版字段
    }

    internal fun syncRecipeAppearance(r: Float, g: Float, b: Float, a: Float, size: FloatArray, glow: Boolean) {
        baseScaleW = size[0]
        baseScaleH = size[1]
        val w = baseScaleW * EDITOR_TO_MC_SCALE * texScale
        val h = baseScaleH * EDITOR_TO_MC_SCALE * texScale
        blend.setRecipeAppearance(r, g, b, a, w, h)
        rCol = r; gCol = g; bCol = b; alpha = a
        scaleW = w; scaleH = h; quadSize = w
        setGlowing(glow)
    }

    /** 贴图尺寸系数：取景框已知按取景框，整图且贴图未到货按已到货贴图的尺寸，都没有按 16 计。 */
    private fun texScaleFor(): Float {
        val entry = uv?.texture?.let { TextureCache.get(it) }
        return ParticleVisual.texScaleOf(uv, entry?.width ?: 0, entry?.height ?: 0)
    }

    /** 本帧的插值权重（渲染帧在相邻两个 tick 之间的进度）。 */
    private fun frameFactor(partialTick: Float): Float = if (recipeFrameHeld) 1f else partialTick.coerceIn(0f, 1f)

    /** 本帧实际渲染的世界坐标（含相邻 tick 插值与同步跳变），只读观察用。 */
    fun sampledX(partialTick: Float): Double {
        val f = frameFactor(partialTick).toDouble()
        return xo + (x - xo) * f
    }

    fun sampledY(partialTick: Float): Double {
        val f = frameFactor(partialTick).toDouble()
        return yo + (y - yo) * f
    }

    fun sampledZ(partialTick: Float): Double {
        val f = frameFactor(partialTick).toDouble()
        return zo + (z - zo) * f
    }

    internal fun instanceSample(partialTick: Float, out: ParticleInstanceDraws.Sample) {
        out.strand = recipeStrand
        refreshTextureIfStale()
        val entry = texEntry ?: TextureCache.defaultWhite()
        updateTextureRegion(entry, partialTick)
        val start = frameFactor(0f)
        val end = frameFactor(1f)
        val effect = effects
        fun color(f: Float, destination: Vector4f) {
            destination.set(blend.redAt(f), blend.greenAt(f), blend.blueAt(f),
                blend.alphaAt(f) * (effect?.alpha(x, y, z, f) ?: 1f))
        }
        color(start, out.color0)
        color(end, out.color1)
        out.texture = entry.id
        out.model = model
        out.uvGridCell = uvGridCell
        out.throughBlocks = throughBlocks
        out.blend = when {
            additive -> ParticleInstanceDraws.Blend.ADDITIVE
            !throughBlocks && out.color0.w >= 1f && out.color1.w >= 1f &&
                out.strand?.next?.let { end ->
                    end.sampledAlpha(0f) >= 1f && end.sampledAlpha(1f) >= 1f && end.effects?.translucent != true
                } != false &&
                !textureSample.samplesAlpha(uvGridCell, centerColumn = out.strand != null) -> ParticleInstanceDraws.Blend.OPAQUE
            else -> ParticleInstanceDraws.Blend.ALPHA
        }
        out.from.set(sampledX(0f), sampledY(0f), sampledZ(0f))
        out.to.set(sampledX(1f), sampledY(1f), sampledZ(1f))
        out.width0 = frameWidth(0f)
        out.height0 = frameHeight(0f)
        out.width1 = frameWidth(1f)
        out.height1 = frameHeight(1f)
        out.light = when {
            isGlowing -> -1
            out.lights.enabled -> lightCoords(partialTick, out.lights)
            else -> getLightCoords(partialTick)
        }
        out.orientation = effect?.orientation() ?: if (billboard) null else orientationQuaternion()
        out.uv.set(getU0(), getV0(), getU1(), getV1())
    }

    /** 本帧实际渲染的透明度（含相邻 tick 插值与曲线乘数），只读观察用。 */
    internal var recipeStrand: RecipeStrand? = null

    internal fun hasOverRibbon(): Boolean = recipeStrand?.requiresScenePass(additive) == true

    internal fun formulaPositionHidden(): Boolean = textureClock?.formulaPositionHidden == true

    private fun strandDefinitelyInvisible(partialTick: Float): Boolean =
        effects?.translucent != true && sampledAlpha(partialTick) <= PARTICLE_ALPHA_CUTOFF

    internal fun strandTint(partialTick: Float, x: Double, y: Double, z: Double): Int {
        val f = frameFactor(partialTick)
        val opacity = effects?.alpha(x, y, z, f) ?: 1f
        return RibbonVertices.color(blend.redAt(f), blend.greenAt(f), blend.blueAt(f), blend.alphaAt(f) * opacity)
    }

    internal fun strandAlpha(partialTick: Float, x: Double, y: Double, z: Double): Float {
        val f = frameFactor(partialTick)
        return blend.alphaAt(f) * (effects?.alpha(x, y, z, f) ?: 1f)
    }

    internal fun strandTintAtAlpha(partialTick: Float, alpha: Float): Int {
        val f = frameFactor(partialTick)
        // The vertex format uses an alpha byte. Keep samples above the shader cutoff nonzero.
        return RibbonVertices.color(blend.redAt(f), blend.greenAt(f), blend.blueAt(f), alpha.coerceAtLeast(1f / 255f))
    }

    internal fun strandLight(partialTick: Float): Int = getLightCoords(frameFactor(partialTick))

    internal fun opaqueSample(partialTick: Float): Boolean =
        sampledAlpha(partialTick) >= 1f && effects?.translucent != true

    fun sampledAlpha(partialTick: Float): Float = blend.alphaAt(frameFactor(partialTick))

    fun sampledWidth(partialTick: Float): Float =
        blend.widthAt(frameFactor(partialTick), effects?.widthStretchFactor ?: 1f, textureClock?.exitFade)

    fun sampledHeight(partialTick: Float): Float =
        blend.heightAt(frameFactor(partialTick), effects?.widthStretchFactor ?: 1f, textureClock?.exitFade)

    /**
     * 返回 quad 高度（原版唯一的尺寸口）。宽度由 OrientedQuadRenderState 单独记着，
     * 顶点生成时按 (长, 宽) 各自缩放。
     *
     * 按 partialTick 在上一 tick → 本 tick 之间插值。
     */
    override fun getQuadSize(partialTick: Float): Float = sampledHeight(partialTick)

    /** 本帧插值后的长轴/短轴半宽（渲染用，不写回字段）。 */
    private fun frameWidth(partialTick: Float): Float = sampledWidth(partialTick)

    private fun frameHeight(partialTick: Float): Float = sampledHeight(partialTick)

    internal fun inFrustum(frustum: net.minecraft.client.renderer.culling.Frustum, partialTick: Float): Boolean {
        if (textureClock?.renderSuppressed == true) return false
        if (usesInstancePipeline()) return true
        recipeStrand?.let { strand ->
            if (strand.isCenterline && strandDefinitelyInvisible(partialTick) &&
                strand.next?.strandDefinitelyInvisible(partialTick) == true) return false
            return strand.visible(this, partialTick, mitered = !additive, frustum = frustum) == true
        }
        val visual = effects
        if (visual?.trail == null) return frustum.pointInFrustum(renderX(), renderY(), renderZ())
        val half = maxOf(sampledWidth(partialTick), sampledHeight(partialTick), 0.5f)
        return visual.visibleInFrustum(frustum, sampledX(partialTick), sampledY(partialTick), sampledZ(partialTick), half)
    }

    /**
     * 顶点生成前的最后一站：把颜色/透明度换成帧插值后的值再交给原版。
     * MC 在 `extract` 里直接读 `rCol/alpha`，没有 partialTick 口，所以只能临时替换、读完还原。
     */
    override fun extract(
        state: QuadParticleRenderState,
        camera: net.minecraft.client.Camera,
        partialTick: Float
    ) = extractGeometry(state, camera, partialTick, forceScene = false)

    internal fun extractGeometry(
        state: QuadParticleRenderState, camera: net.minecraft.client.Camera, partialTick: Float, forceScene: Boolean,
    ) {
        if (!isAlive || lightOnly || textureClock?.renderSuppressed == true || effects?.trailPaused == true) return
        val f = frameFactor(partialTick)
        val cam = camera.position()
        if (!ParticleRenderEffects.visible(particleId, cam, x, y, z)) return
        refreshTextureIfStale()
        val link = recipeStrand
        if (link != null && link.next == null) return
        val submitInstances = !forceScene && usesInstancePipeline()
        if (link != null && !submitInstances) {
            texEntry?.let { updateTextureRegion(it, partialTick) }
            if (state is OrientedQuadRenderState) {
                link.append(this, state.ribbonVertices(getLayer()), cam.x, cam.y, cam.z, partialTick,
                    getU0(), getU1(), getV0(), getV1(), strandLight(partialTick), mitered = !additive)
            }
            return
        }
        val entry = texEntry
        val effect = effects
        val trail = effect?.trail
        val hideHead = effect?.hideHead == true
        if (submitInstances && !hideHead) {
            val animated = entry?.animatedUv(uv) == true
            val uvChanged = animated && updateTextureRegion(checkNotNull(entry), partialTick)
            val curved = textureClock?.hasAppearanceCurve() == true || textureClock?.exitFade?.complete == false
            ParticleInstanceDraws.offer(this, animated || curved, uvChanged || curved)
            if (trail == null) return
        }
        entry?.let { updateTextureRegion(it, partialTick) }
        if (!submitInstances && f <= 0f && effect == null && model == null) {
            if (alpha > PARTICLE_ALPHA_CUTOFF) extractQuad(state, camera, partialTick)
            return
        }
        val cr = rCol
        val cg = gCol
        val cb = bCol
        val ca = alpha
        if (f > 0f) {
            rCol = blend.redAt(f)
            gCol = blend.greenAt(f)
            bCol = blend.blueAt(f)
            alpha = blend.alphaAt(f)
        }
        alpha *= effect?.alpha(x, y, z, f) ?: 1f
        try {
            if (!submitInstances && !hideHead && alpha > PARTICLE_ALPHA_CUTOFF) extractQuad(state, camera, partialTick)
            if (trail != null && state is OrientedQuadRenderState) {
                val vertices = state.ribbonVertices(getLayer())
                vertices.append(
                    trail, sampledX(f), sampledY(f), sampledZ(f),
                    vertices.cameraPosition(cam), frameHeight(f), effect.trailFrame(f),
                    getU0(), getU1(), getV0(), getV1(), RibbonVertices.color(rCol, gCol, bCol, alpha), getLightCoords(f),
                    effect.trailSides, effect.trailStyle, effect.trailOpacity(if (recipeFrameHeld) 0f else partialTick),
                )
            }
        } finally {
            rCol = cr
            gCol = cg
            bCol = cb
            alpha = ca
        }
    }

    private fun extractQuad(state: QuadParticleRenderState, camera: net.minecraft.client.Camera, partialTick: Float) {
        // Match SingleQuadParticle.extract while reusing its temporary rotation on this thread.
        val rotation = extractRotation.get().identity()
        facingCameraMode.setRotation(rotation, camera, partialTick)
        if (roll != 0f) rotation.rotateZ(Mth.lerp(partialTick, oRoll, roll))
        extractRotatedQuad(state, camera, rotation, partialTick)
    }

    /**
     * 重写 extractRotatedQuad：非广告牌时把相机朝向换成自转朝向；非等宽时把宽度交给渲染状态，
     * 顶点生成阶段再按 (长, 宽) 各自缩放。
     */
    override fun extractRotatedQuad(
        state: QuadParticleRenderState,
        camera: net.minecraft.client.Camera,
        rotation: Quaternionf,
        partialTick: Float
    ) {
        // 非广告牌：用自转四元数替换相机朝向旋转（四边形固定朝世界 +Z）
        val q = effects?.orientation() ?: morphOrientation?.rotationAt(
            frameFactor(partialTick), if (billboard) 0.0 else spinDeg[2], billboard || spinLocal,
            if (billboard) rotation else null,
        ) ?: if (billboard) rotation else orientationQuaternion()
        // 非等宽：把宽度交给渲染状态，顶点生成时按 (长, 宽) 各自缩放（add() 里消费掉）
        if (state is OrientedQuadRenderState) {
            val w = frameWidth(partialTick)
            val h = frameHeight(partialTick)
            state.pendingWidth = if (w != h) w else -1f
            state.pendingModel = model?.let { ParticleModelRenderer.withUvCell(it, uvGridCell) }
        }
        super.extractRotatedQuad(state, camera, q, partialTick)
    }

    override fun tick() {
        if (textureClock?.recipeSuspended == true || effects?.trailOnly == true) return
        age++
        if (age >= lifetime) {
            remove()
        }
    }

    /**
     * 渲染分组缓存：混合模式与贴图没变时复用同一个 Layer 实例（顶点生成每帧都要取一次分组）。
     */
    private var layerCache: Layer? = null
    private var layerTranslucent = false
    private var layerCustomBlend = false

    internal val sceneAdditive: Boolean get() = additive
    internal val usesOrderedAlpha: Boolean = orderedAlpha && !additive

    private fun usesInstancePipeline(): Boolean =
        instanced && !usesOrderedAlpha && effects?.hideLiveHead != true && !ShaderCompat.legacyPipelines()

    internal fun postShaderAdditive(): Boolean = additive && ShaderCompat.postShaderParticles() &&
        ParticleDrawingConfig.CLIENT.customAdditivePipeline.get() && !usesInstancePipeline()

    internal fun weightedAlpha(partialTick: Float): Boolean {
        if (additive || usesOrderedAlpha || usesInstancePipeline()) return false
        refreshTextureIfStale()
        return !opaqueSample(partialTick) || hasOverRibbon() && recipeStrand?.opaqueEndpoints(partialTick) == false ||
            textureSamplesAlpha(partialTick)
    }

    internal fun opaqueWorld(partialTick: Float): Boolean =
        !additive && !usesOrderedAlpha && !weightedAlpha(partialTick) && !getLayer().translucent()

    internal fun sortedAlpha(partialTick: Float): Boolean =
        !usesInstancePipeline() && (additive || weightedAlpha(partialTick))

    override fun getLayer(): Layer {
        refreshTextureIfStale()
        val translucent = additive || alpha < 1.0f || effects?.translucent == true || textureSamplesAlpha(ClientGpuParticles.partialTick)
        // 光影包兼容：关掉自定义加法管线后，加法粒子退回原版半透明管线（没有加法混合和 OIT 加法阶段）。
        val customBlend = additive && ParticleDrawingConfig.CLIENT.customAdditivePipeline.get() &&
            !ShaderCompat.legacyPipelines()
        val cached = layerCache
        if (cached != null && translucent == layerTranslucent && customBlend == layerCustomBlend) return cached
        val built = if (additive) {
            // 加法混合：默认走半透明通道 + ADDITIVE_PARTICLE 管线。
            // texEntry 恒非空（无贴图回退 defaultWhite），取它的 atlas id。
            particleLayer(texEntry!!.id, true, customBlend)
        } else {
            val entry = texEntry
            if (entry != null) {
                particleLayer(entry.id, translucent, false)
            } else if (translucent) {
                Layer.TRANSLUCENT
            } else {
                Layer.OPAQUE
            }
        }
        layerCache = built
        layerTranslucent = translucent
        layerCustomBlend = customBlend
        return built
    }

    // 使用自定义分组（无 16384 上限），绕过原版 SINGLE_QUADS 的粒子数限制
    override fun getGroup(): ParticleRenderType = BATCHED_QUADS

    // UV 采样：贴图像素坐标 → 归一化 [0,1]。GPU 纹理第 0 行 = PNG 顶部（NativeImage 自然顺序），
    // 与编辑器 scene.js 的 flipY=false 同一口径：像素行与纹理 v 都自顶向下，不做翻转；
    // 原版 quad 上边缘取 v0、下边缘取 v1（QuadParticleRenderState.renderRotatedQuad）。

    override fun getU0(): Float = if (texEntry == null) super.getU0() else uvRegion.u0
    override fun getU1(): Float = if (texEntry == null) super.getU1() else uvRegion.u1
    override fun getV0(): Float = if (texEntry == null) super.getV0() else uvRegion.v0
    override fun getV1(): Float = if (texEntry == null) super.getV1() else uvRegion.v1

    // 光照查询缓存：原版 getLightCoords 每渲染帧都要查世界光照，粒子在同一方块内可复用缓存。
    //
    // 缓存的是「方块光 + 动态光」合并结果，所以除坐标外还要跟动态光版本与分摊的兜底超时
    // （见 LightCachePolicy）。
    private var cachedLight = -1
    private var cacheBX = Int.MIN_VALUE
    private var cacheBY = Int.MIN_VALUE
    private var cacheBZ = Int.MIN_VALUE
    private var cacheLightVersion = Int.MIN_VALUE
    private var lightDueNanos = 0L

    override fun getLightCoords(partialTick: Float): Int {
        if (isGlowing) {
            return 0x00F000F0
        }
        return lightCoords(partialTick, null)
    }

    private fun lightCoords(partialTick: Float, lights: InstanceBlockLights?): Int {
        val bx = Mth.floor(this.x)
        val by = Mth.floor(this.y)
        val bz = Mth.floor(this.z)
        val now = System.nanoTime()
        val lightVersion = DynamicLightManager.version()
        val query = LightCachePolicy.shouldQuery(
            hasCache = cachedLight >= 0,
            blockChanged = bx != cacheBX || by != cacheBY || bz != cacheBZ,
            lightVersionChanged = lightVersion != cacheLightVersion,
            dueNanos = lightDueNanos,
            nowNanos = now,
        )
        if (query) {
            val current = lights?.takeIf { it.version == lightVersion }
            val shared = current?.get(level, bx, by, bz) ?: -1
            cachedLight = if (shared >= 0) shared else super.getLightCoords(partialTick).also {
                current?.put(level, bx, by, bz, it)
            }
            cacheBX = bx
            cacheBY = by
            cacheBZ = bz
            cacheLightVersion = lightVersion
            lightDueNanos = LightCachePolicy.nextDueNanos(now, particleId.hashCode())
        }
        return cachedLight
    }

    companion object {
        // 零自旋时只读共享角度，首次更改时再复制到粒子自身。
        private val ZERO_ANGLES = DoubleArray(3)

        private val extractRotation = ThreadLocal.withInitial { Quaternionf() }

        /**
         * 编辑器 → Minecraft 世界单位的缩放因子：原版 quad 顶点把 scale 当半宽用（±scale），
         * 编辑器 aSize 是整宽，取 PARTICLE_SIZE_FACTOR 的一半。
         */
        const val EDITOR_TO_MC_SCALE: Float = VisualMath.EDITOR_TO_MC_SCALE

        /**
         * 自转欧拉（度）→ 四元数写入 [out]。local = intrinsic XYZ（Rx·Ry·Rz）；world = extrinsic（Rz·Ry·Rx）。
         */
        @JvmStatic
        fun orientationQuaternion(spinDeg: DoubleArray, spinLocal: Boolean, out: Quaternionf) =
            particleOrientationQuaternion(spinDeg, spinLocal, out)

        /**
         * 无贴图粒子使用的默认精灵（原版粒子图集 generic_0），渲染时由颜色染色为纯色方块。
         */
        private val DEFAULT_SPRITE_ID = Identifier.withDefaultNamespace("generic_0")

        private fun defaultSprite(): TextureAtlasSprite {
            val atlas = Minecraft.getInstance()
                .atlasManager
                .getAtlasOrThrow(AtlasIds.PARTICLES)
            return atlas.getSprite(DEFAULT_SPRITE_ID)
        }
    }
}

