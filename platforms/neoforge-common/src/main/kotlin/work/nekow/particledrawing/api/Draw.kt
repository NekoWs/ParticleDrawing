package work.nekow.particledrawing.api

import work.nekow.particledrawing.render.ParticleOutput

import net.minecraft.world.phys.Vec3
import java.awt.Font
import java.util.UUID
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.sin
import kotlin.math.sqrt
import work.nekow.particledrawing.animation.recipe.RecipeExpressions
import work.nekow.particledrawing.core.runtime.RuntimeServer
import work.nekow.particledrawing.core.server.AnimationScheduler
import work.nekow.particledrawing.i18n.requireLocalized
import work.nekow.particledrawing.i18n.requireNotNullLocalized
import work.nekow.particledrawing.i18n.translation

// 颜色来源：按形状参数 t ∈ [0,1] 返回颜色（线段起点→终点、圆周一周、球面顶→底等）。可用 lambda 直接构造。
@Suppress("unused")
fun interface ColorSource {
    fun colorAt(t: Double): Color

    companion object {
        /** 固定颜色。 */
        @JvmStatic
        fun of(color: Color): ColorSource = ColorSource { color }

        /** 彩虹渐变：色相随 t 扫过一圈的 2/3。 */
        @JvmStatic
        @JvmOverloads
        fun rainbow(alpha: Float = 1f): ColorSource =
            ColorSource { t -> Color.ofHsb((t * 2.0 / 3.0).toFloat() % 1f, 0.9f, 0.9f, alpha) }

        /** 从 [from] 到 [to] 线性插值。 */
        @JvmStatic
        fun gradient(from: Color, to: Color): ColorSource = ColorSource { t -> from.lerp(to, t.toFloat()) }
    }
}

// 创建粒子形状的绘图工具，每个方法返回 ParticleGroup，可立即链式动画（fadeIn / spin / movePath 等）。
// 通用参数：colorFn 渐变着色、scale 缩放、stagger 逐粒子入场延迟、group 复用已有组、
// visual 外观规格（见 ParticleVisual）、lifeCurve 逐粒子寿命曲线。
@Suppress("unused")
object Draw {

    private const val DEFAULT_SCALE = 1f

    /** 两端细/渐隐时的端部尺寸系数（1 = 不细）。 */
    private const val TAPER_MIN = 0.25

    // 低级绘制：单粒子 / 自由曲线

    /**
     * 正多边形轮廓编写入口；形状、部件与坐标基见 [PolygonSpec]。
     */
    @JvmStatic
    fun polygon(manager: ParticleManager, spec: PolygonSpec): Shape = spec.build(manager)

    /** Kotlin DSL 版本。 */
    @JvmStatic
    fun polygon(manager: ParticleManager, block: PolygonSpec.() -> Unit): Shape =
        PolygonSpec().apply(block).build(manager)

    /**
     * 在指定位置放置单个粒子并加入 [group]（为 null 时自动创建新组）。
     */
    @JvmStatic
    @JvmOverloads
    fun dot(
        manager: ParticleManager, pos: Vec3,
        colorFn: ColorSource = ColorSource.of(Color.WHITE), scale: Float = DEFAULT_SCALE,
        group: ParticleGroup? = null, visual: ParticleVisual = ParticleVisual(),
        lifeCurve: ParticleLifeCurve? = null, lifetime: Int = -1
    ): ParticleGroup {
        val g = group ?: manager.createGroup(pos)
        placePrepared(manager, g, Placement(pos, colorFn.colorAt(0.0), scale, visual, lifeCurve, lifetime, 0))
        return g
    }

    /**
     * 两点之间绘制一条由粒子组成的线段。
     *
     * @param start   起点
     * @param end     终点
     * @param count   线段上的粒子数量
     */
    @JvmStatic
    @JvmOverloads
    fun line(
        manager: ParticleManager, start: Vec3, end: Vec3, count: Int,
        colorFn: ColorSource = ColorSource.of(Color.WHITE), scale: Float = DEFAULT_SCALE,
        stagger: Int = 0, group: ParticleGroup? = null,
        visual: ParticleVisual = ParticleVisual(), taper: Boolean = false,
        lifeCurve: ParticleLifeCurve? = null, lifetime: Int = -1
    ): ParticleGroup {
        val g = group ?: manager.createGroup(start.add(end).scale(0.5))
        val dir = end.subtract(start)
        if (dir.length() < 0.0001) return g

        for (i in 0 until count) {
            val t = if (count > 1) i.toDouble() / (count - 1) else 0.5
            place(manager, g, start.add(dir.scale(t)), colorFn.colorAt(t), scale, t, visual, taper, i, stagger, lifeCurve, lifetime)
        }
        return g
    }

    /**
     * 沿由位置函数定义的参数曲线生成粒子。
     *
     * @param posFunc 接收 t ∈ [0, 1] 并返回世界坐标的函数
     * @param steps   采样点数
     */
    @JvmStatic
    @JvmOverloads
    fun curve(
        manager: ParticleManager, posFunc: (Double) -> Vec3, steps: Int,
        colorFn: ColorSource = ColorSource.of(Color.WHITE), scale: Float = DEFAULT_SCALE,
        stagger: Int = 0, group: ParticleGroup? = null,
        visual: ParticleVisual = ParticleVisual(), taper: Boolean = false,
        lifeCurve: ParticleLifeCurve? = null, lifetime: Int = -1
    ): ParticleGroup {
        val first = posFunc(0.0)
        val last = posFunc(1.0)
        val g = group ?: manager.createGroup(first.add(last).scale(0.5))
        for (i in 0 until steps) {
            val t = i.toDouble() / steps.coerceAtLeast(1)
            place(manager, g, posFunc(t), colorFn.colorAt(t), scale, t, visual, taper, i, stagger, lifeCurve, lifetime)
        }
        return g
    }

    /** 绕世界 Y 轴采样螺旋，[turns] 可为负。第 i 个点的曲线参数为 `i / count`。 */
    @JvmStatic
    @JvmOverloads
    fun helix(
        manager: ParticleManager, center: Vec3, radius: Double, height: Double, turns: Double, count: Int,
        colorFn: ColorSource = ColorSource.of(Color.WHITE), scale: Float = DEFAULT_SCALE,
        stagger: Int = 0, group: ParticleGroup? = null, visual: ParticleVisual = ParticleVisual(),
        taper: Boolean = false, lifeCurve: ParticleLifeCurve? = null, lifetime: Int = -1,
    ): ParticleGroup {
        val g = group ?: manager.createGroup(center)
        return curve(manager, { t ->
            val angle = t * turns * PI * 2.0
            center.add(cos(angle) * radius, (t - 0.5) * height, sin(angle) * radius)
        }, count, colorFn, scale, stagger, g, visual, taper, lifeCurve, lifetime)
    }

    /**
     * 折线 / 光束：每段一颗沿线段躺好的贴图四边形，一条调用画完一条丝。
     * 丝的观感来自贴图，默认用内置 [ParticleStyle.LINE]（两端渐隐、上下柔边）。
     *
     * 每段：长轴 = 段长（世界格）、短轴 = [thickness]（世界格），朝向由线段方向定（非广告牌）。
     *
     * @param points    折线顶点（至少 2 个；相邻重合的点自动跳过）
     * @param thickness 线粗（世界格整宽）
     * @param texture   贴图名（[ParticleManager.registerTexture] 登记过或 [ParticleStyle] 内置名）；null = 按 [taper] 选用内置线段贴图
     * @param additive  加法混合（辉光溢出）
     * @param glowing   免光照（全亮）
     */
    @JvmStatic
    @JvmOverloads
    fun polyline(
        manager: ParticleManager, points: List<Vec3>,
        thickness: Float = 0.1f, taper: Boolean = true, texture: String? = null,
        additive: Boolean = false, glowing: Boolean = false,
        colorFn: ColorSource = ColorSource.of(Color.WHITE),
        stagger: Int = 0, group: ParticleGroup? = null,
        lifeCurve: ParticleLifeCurve? = null, lifetime: Int = -1
    ): ParticleGroup {
        val visual = ParticleVisual().additive(additive).glowing(glowing)
        texture?.let { visual.texture(it) }
        return polyline(manager, points, thickness, taper, visual, colorFn, stagger, group, lifeCurve, lifetime)
    }

    /** 每段复制 [visual]，再按线段方向和世界尺寸放置。相邻重合点不消耗错峰序号。 */
    @JvmStatic
    @JvmOverloads
    fun polyline(
        manager: ParticleManager, points: List<Vec3>, visual: ParticleVisual,
        thickness: Float = 0.1f, taper: Boolean = true, colorFn: ColorSource = ColorSource.of(Color.WHITE),
        stagger: Int = 0, group: ParticleGroup? = null, lifeCurve: ParticleLifeCurve? = null, lifetime: Int = -1,
    ): ParticleGroup = polyline(manager, points, thickness, taper, visual, colorFn, stagger, group, lifeCurve, lifetime)

    internal fun polyline(
        manager: ParticleManager, points: List<Vec3>, thickness: Float, taper: Boolean,
        template: ParticleVisual, colorFn: ColorSource, stagger: Int, group: ParticleGroup?,
        lifeCurve: ParticleLifeCurve?, lifetime: Int,
    ): ParticleGroup {
        val first = points.firstOrNull() ?: return manager.createGroup(Vec3.ZERO)
        val last = points.last()
        val g = group ?: manager.createGroup(first.add(last).scale(0.5))
        if (points.size < 2) return g

        // 累计弧长：taper 的端部收细按整条折线的位置算，不是每段各自算
        var total = 0.0
        for (i in 0 until points.size - 1) total += points[i].distanceTo(points[i + 1])

        var arc = 0.0
        var index = 0
        for (i in 0 until points.size - 1) {
            val a = points[i]
            val b = points[i + 1]
            val len = a.distanceTo(b)
            if (len < 1.0000E-4) continue
            val mid = arc + len / 2.0
            val t = if (total > 0.0) mid / total else 0.0
            arc += len

            val width = (thickness * taperFactor(taper, sin(PI * t.coerceIn(0.0, 1.0)))).toFloat()
            val look = template.copy()
            if (look.texture == null && taper) look.style(ParticleStyle.LINE)
            look.anisoWorld(len.toFloat(), width)
            look.alignTo(a, b)

            placeVisual(manager, g, a.add(b).scale(0.5), colorFn.colorAt(t), look, index++, stagger, lifeCurve, lifetime)
        }
        return g
    }

    /** 生成文字的世界坐标，可直接交给 [ParticleGroup.morph]。文字在 XY 平面，从 +Z 一侧阅读。 */
    @JvmStatic
    @JvmOverloads
    fun textPoints(
        text: String, center: Vec3, count: Int, height: Double,
        font: Font = Font(Font.SANS_SERIF, Font.BOLD, 1),
    ): List<Vec3> = textPoints(text, center, Vec3(1.0, 0.0, 0.0), count, height, font)

    /** [right] 给出读者右方的水平向量，字形的上方始终沿世界 +Y。 */
    @JvmStatic
    @JvmOverloads
    fun textPoints(
        text: String, center: Vec3, right: Vec3, count: Int, height: Double,
        font: Font = Font(Font.SANS_SERIF, Font.BOLD, 1),
    ): List<Vec3> {
        requireLocalized(center.x.isFinite() && center.y.isFinite() && center.z.isFinite()) { translation("error.text.center") }
        val length = hypot(right.x, right.z)
        require(right.y == 0.0 && length.isFinite() && length > 0.0) { "Text right vector must be horizontal, finite and nonzero" }
        val rightX = right.x / length
        val rightZ = right.z / length
        return sampleText(text, count, height, font) { x, y -> center.add(rightX * x, y, rightZ * x) }
    }

    /** 在 [frame] 的局部 XY 平面排字，返回采样时的世界坐标快照。 */
    @JvmStatic
    @JvmOverloads
    fun textPoints(
        text: String, frame: CoordinateFrame, count: Int, height: Double,
        font: Font = Font(Font.SANS_SERIF, Font.BOLD, 1),
    ): List<Vec3> {
        val origin = frame.origin
        requireLocalized(origin.x.isFinite() && origin.y.isFinite() && origin.z.isFinite()) { translation("error.text.center") }
        val r = frame.right
        val u = frame.up
        return sampleText(text, count, height, font) { x, y ->
            origin.add(r.x * x + u.x * y, r.y * x + u.y * y, r.z * x + u.z * y)
        }
    }

    private inline fun sampleText(
        text: String, count: Int, height: Double, font: Font, place: (Double, Double) -> Vec3,
    ): List<Vec3> = ParticleTextSampler.sample(text, count, height, font).map {
        val point = place(it.x, it.y)
        requireLocalized(point.x.isFinite() && point.y.isFinite() && point.z.isFinite()) { translation("error.text.coordinates") }
        point
    }

    /**
     * 把一组世界坐标点铺成粒子组（文字点阵、自定义点云用）。
     * 点集为空时抛出本地化错误；[center] 只作为自动建组的轴心。
     */
    @JvmStatic
    @JvmOverloads
    fun points(
        manager: ParticleManager, center: Vec3, points: List<Vec3>,
        colorFn: ColorSource = ColorSource.of(Color.WHITE), scale: Float = DEFAULT_SCALE,
        stagger: Int = 0, group: ParticleGroup? = null, visual: ParticleVisual = ParticleVisual(),
        lifeCurve: ParticleLifeCurve? = null, lifetime: Int = -1,
    ): ParticleGroup {
        requireLocalized(points.isNotEmpty()) { translation("error.text.points") }
        return plotPoints(manager, group ?: manager.createGroup(center), points.size, colorFn, scale, stagger,
            visual, lifeCurve, lifetime) { index, _ -> points[index] }
    }

    // 2D 图形（axis 选择所在平面）

    /** 沿 [axis] 绘制正弦波。[width] 是跨度，[amplitude] 是振幅。[count] 大于 1 时包含两端。 */
    @JvmStatic
    @JvmOverloads
    fun sineWave(
        manager: ParticleManager, center: Vec3, width: Double, amplitude: Double, cycles: Double, count: Int,
        axis: Axis = Axis.XY, colorFn: ColorSource = ColorSource.of(Color.WHITE), scale: Float = DEFAULT_SCALE,
        stagger: Int = 0, group: ParticleGroup? = null, visual: ParticleVisual = ParticleVisual(),
        lifeCurve: ParticleLifeCurve? = null, lifetime: Int = -1,
    ): ParticleGroup {
        require(count > 0) { "Sine wave point count must be positive" }
        return plotPoints(manager, group ?: manager.createGroup(center), count, colorFn, scale, stagger,
            visual, lifeCurve, lifetime) { _, t ->
            axisPoint(center, axis, (t - 0.5) * width, sin(t * 2 * PI * cycles) * amplitude)
        }
    }

    /**
     * 绘制一个由粒子组成的圆周。
     *
     * @param radius 圆半径
     * @param count  粒子数量
     */
    @JvmStatic
    @JvmOverloads
    fun circle(
        manager: ParticleManager, center: Vec3,
        radius: Double, count: Int, axis: Axis = Axis.XZ,
        colorFn: ColorSource = ColorSource.of(Color.WHITE), scale: Float = DEFAULT_SCALE,
        stagger: Int = 0, group: ParticleGroup? = null, visual: ParticleVisual = ParticleVisual(),
        lifeCurve: ParticleLifeCurve? = null, lifetime: Int = -1
    ): ParticleGroup {
        val g = group ?: manager.createGroup(center)
        for (i in 0 until count) {
            val angle = 2.0 * PI * i / count
            val u = cos(angle) * radius
            val v = sin(angle) * radius
            val t = i.toDouble() / count
            place(manager, g, axisPoint(center, axis, u, v), colorFn.colorAt(t), scale, t, visual, false, i, stagger, lifeCurve, lifetime)
        }
        return g
    }

    /**
     * 通过叠加同心圆绘制实心圆盘。
     *
     * @param perimeterCount 最外层圆周的粒子数（内层按半径比例递减）
     * @param layers         从圆心到边缘的同心环层数
     */
    @JvmStatic
    @JvmOverloads
    fun disc(
        manager: ParticleManager, center: Vec3,
        radius: Double, perimeterCount: Int, layers: Int, axis: Axis = Axis.XZ,
        colorFn: ColorSource = ColorSource.of(Color.WHITE), scale: Float = DEFAULT_SCALE,
        stagger: Int = 0, group: ParticleGroup? = null, visual: ParticleVisual = ParticleVisual(),
        lifeCurve: ParticleLifeCurve? = null, lifetime: Int = -1
    ): ParticleGroup {
        val g = group ?: manager.createGroup(center)
        var placed = 0
        for (layer in 0..layers) {
            val r = radius * layer / maxOf(1, layers)
            val n = maxOf(if (layer == 0) 1 else 0, (perimeterCount * r / maxOf(0.001, radius)).toInt())
            for (i in 0 until n) {
                val angle = 2.0 * PI * i / n
                val u = cos(angle) * r
                val v = sin(angle) * r
                place(manager, g, axisPoint(center, axis, u, v),
                    colorFn.colorAt(layer.toDouble() / maxOf(1, layers)), scale,
                    layer.toDouble() / maxOf(1, layers), visual, false, placed++, stagger, lifeCurve, lifetime)
            }
        }
        return g
    }

    /**
     * 绘制正三角形轮廓。
     *
     * @param segmentsPerEdge 每条边细分的粒子数
     * @param rotationOffset  整体旋转偏移（弧度）
     */
    @JvmStatic
    @JvmOverloads
    fun triangle(
        manager: ParticleManager, center: Vec3, radius: Double, segmentsPerEdge: Int = 30,
        rotationOffset: Double = 0.0, axis: Axis = Axis.XZ,
        colorFn: ColorSource = ColorSource.of(Color.WHITE), scale: Float = DEFAULT_SCALE,
        stagger: Int = 0, group: ParticleGroup? = null, visual: ParticleVisual = ParticleVisual(),
        lifeCurve: ParticleLifeCurve? = null, lifetime: Int = -1
    ): ParticleGroup {
        val g = group ?: manager.createGroup(center)
        var placed = 0
        for (v in 0..2) {
            val a1 = rotationOffset + 2.0 * PI * v / 3.0
            val a2 = rotationOffset + 2.0 * PI * (v + 1) / 3.0
            for (j in 0 until segmentsPerEdge) {
                val t = j.toDouble() / segmentsPerEdge
                val x = (cos(a1) * (1 - t) + cos(a2) * t) * radius
                val z = (sin(a1) * (1 - t) + sin(a2) * t) * radius
                val prog = placed.toDouble() / (segmentsPerEdge * 3)
                place(manager, g, axisPoint(center, axis, x, z),
                    colorFn.colorAt(prog), scale, prog, visual, false, placed++, stagger, lifeCurve, lifetime)
            }
        }
        return g
    }

    /**
     * 绘制六芒星（两个正三角形旋转 60° 叠加）。
     *
     * @param colorFn1 第一个三角形的颜色来源
     * @param colorFn2 第二个（旋转 60°）三角形的颜色来源
     */
    @JvmStatic
    @JvmOverloads
    fun hexagram(
        manager: ParticleManager, center: Vec3, radius: Double, segmentsPerEdge: Int = 40,
        axis: Axis = Axis.XZ,
        colorFn1: ColorSource = ColorSource.of(Color.WHITE),
        colorFn2: ColorSource = ColorSource.of(Color.WHITE),
        scale: Float = DEFAULT_SCALE,
        stagger: Int = 0, group: ParticleGroup? = null, visual: ParticleVisual = ParticleVisual(),
        lifeCurve: ParticleLifeCurve? = null, lifetime: Int = -1
    ): ParticleGroup {
        val g = group ?: manager.createGroup(center)
        triangle(manager, center, radius, segmentsPerEdge, 0.0, axis, colorFn1, scale, stagger, g, visual, lifeCurve, lifetime)
        triangle(manager, center, radius, segmentsPerEdge, PI / 3.0, axis, colorFn2, scale, stagger, g, visual, lifeCurve, lifetime)
        return g
    }

    /**
     * 2D 矩形网格。
     *
     * @param particlesPerAxis 每条边期望的粒子数（推导网格间距）
     * @param hollow 为 true 时只绘制边框，否则填充内部
     */
    @JvmStatic
    @JvmOverloads
    fun rect(
        manager: ParticleManager, center: Vec3,
        width: Double, height: Double, particlesPerAxis: Int = 15,
        hollow: Boolean = false, axis: Axis = Axis.XZ,
        colorFn: ColorSource = ColorSource.of(Color.WHITE), scale: Float = DEFAULT_SCALE,
        stagger: Int = 0, group: ParticleGroup? = null, visual: ParticleVisual = ParticleVisual(),
        lifeCurve: ParticleLifeCurve? = null, lifetime: Int = -1
    ): ParticleGroup {
        val g = group ?: manager.createGroup(center)
        val sp = maxOf(width, height) / (particlesPerAxis.coerceAtLeast(2) - 1)
        val nu = (width / sp).toInt() + 1
        val nv = (height / sp).toInt() + 1
        var placed = 0
        val total = ((nu + 1.0) * (nv + 1.0)).coerceAtLeast(1.0)
        for (iu in 0..nu) {
            val stride = if (hollow && iu in 1 until nu) maxOf(1, nv) else 1
            for (iv in 0..nv step stride) {
                val u = center.x - width / 2 + iu * sp
                val v = center.y - height / 2 + iv * sp
                val t = placed.toDouble() / total
                val pos = when (axis) {
                    Axis.XZ -> Vec3(u, center.y, center.z - height / 2 + iv * sp)
                    Axis.XY -> Vec3(u, v, center.z)
                    Axis.YZ -> Vec3(center.x, center.y - width / 2 + iu * sp, center.z - height / 2 + iv * sp)
                }
                place(manager, g, pos, colorFn.colorAt(t), scale, t, visual, false, placed++, stagger, lifeCurve, lifetime)
            }
        }
        return g
    }

    // 3D 图形

    /**
     * 斐波那契球面分布的粒子球体。
     *
     * @param count 粒子数量
     */
    @JvmStatic
    @JvmOverloads
    fun sphere(
        manager: ParticleManager, center: Vec3, radius: Double, count: Int,
        colorFn: ColorSource = ColorSource.of(Color.WHITE), scale: Float = DEFAULT_SCALE,
        stagger: Int = 0, group: ParticleGroup? = null, visual: ParticleVisual = ParticleVisual(),
        lifeCurve: ParticleLifeCurve? = null, lifetime: Int = -1
    ): ParticleGroup {
        val g = group ?: manager.createGroup(center)
        val phi = PI * (3.0 - sqrt(5.0))
        for (i in 0 until count) {
            val y = 1.0 - (i.toDouble() / maxOf(1, count - 1)) * 2.0
            val r = sqrt(1.0 - y * y)
            val theta = phi * i
            val x = cos(theta) * r * radius
            val z = sin(theta) * r * radius
            place(manager, g, Vec3(center.x + x, center.y + y * radius, center.z + z),
                colorFn.colorAt((1.0 - y) / 2.0), scale, (1.0 - y) / 2.0, visual, false, i, stagger, lifeCurve, lifetime)
        }
        return g
    }

    /**
     * 3D 长方体粒子网格。
     *
     * @param particlesPerAxis 每条边期望的粒子数（推导网格间距）
     * @param hollow 为 true 时只绘制表面，否则填充内部
     */
    @JvmStatic
    @JvmOverloads
    fun cuboid(
        manager: ParticleManager, center: Vec3,
        width: Double, height: Double, depth: Double,
        particlesPerAxis: Int = 12, hollow: Boolean = true,
        colorFn: ColorSource = ColorSource.of(Color.WHITE), scale: Float = DEFAULT_SCALE,
        stagger: Int = 0, group: ParticleGroup? = null, visual: ParticleVisual = ParticleVisual(),
        lifeCurve: ParticleLifeCurve? = null, lifetime: Int = -1
    ): ParticleGroup {
        val g = group ?: manager.createGroup(center)
        val step = particlesPerAxis.coerceAtLeast(2)
        val sp = maxOf(width, height, depth) / (step - 1)
        val nx = (width / sp).toInt() + 1
        val ny = (height / sp).toInt() + 1
        val nz = (depth / sp).toInt() + 1
        var placed = 0
        val total = ((nx + 1.0) * (ny + 1.0) * (nz + 1.0)).coerceAtLeast(1.0)
        for (ix in 0..nx) {
            val x = center.x - width / 2 + ix * sp
            for (iy in 0..ny) {
                val y = center.y - height / 2 + iy * sp
                val stride = if (hollow && ix in 1 until nx && iy in 1 until ny) maxOf(1, nz) else 1
                for (iz in 0..nz step stride) {
                    val z = center.z - depth / 2 + iz * sp
                    val t = placed.toDouble() / total
                    place(manager, g, Vec3(x, y, z), colorFn.colorAt(t), scale, t, visual, false, placed++, stagger, lifeCurve, lifetime)
                }
            }
        }
        return g
    }

    /** 依次采样底面、竖棱和顶面的棱线。共享角点只放入首条经过它的棱，跳过无新点的棱。 */
    @JvmStatic
    fun cuboidEdgePoints(
        center: Vec3, width: Double, height: Double, depth: Double, particlesPerEdge: Int,
    ): List<List<Vec3>> {
        require(width.isFinite() && width > 0.0 && height.isFinite() && height > 0.0 && depth.isFinite() && depth > 0.0) {
            "Cuboid edge dimensions must be finite and positive"
        }
        require(particlesPerEdge >= 2) { "Cuboid edges require at least two points per edge" }
        val x = width / 2.0
        val y = height / 2.0
        val z = depth / 2.0
        val corners = listOf(
            center.add(-x, -y, -z), center.add(x, -y, -z), center.add(x, -y, z), center.add(-x, -y, z),
            center.add(-x, y, -z), center.add(x, y, -z), center.add(x, y, z), center.add(-x, y, z),
        )
        val seen = BooleanArray(corners.size)
        return buildList(12) {
            fun addEdge(from: Int, to: Int) {
                val points = buildList {
                    if (!seen[from]) add(corners[from])
                    for (i in 1 until particlesPerEdge - 1) {
                        add(corners[from].lerp(corners[to], i.toDouble() / (particlesPerEdge - 1)))
                    }
                    if (!seen[to]) add(corners[to])
                }
                seen[from] = true
                seen[to] = true
                if (points.isNotEmpty()) add(points)
            }
            for (i in 0..3) addEdge(i, (i + 1) % 4)
            for (i in 0..3) addEdge(i, i + 4)
            for (i in 0..3) addEdge(i + 4, (i + 1) % 4 + 4)
        }
    }

    /** One draw member, including its spawn delay and optional initial motion. */
    data class Placement @JvmOverloads constructor(
        val position: Vec3,
        val color: Color = Color.WHITE,
        val scale: Float = 1f,
        val visual: ParticleVisual = ParticleVisual(),
        val lifeCurve: ParticleLifeCurve? = null,
        val lifetime: Int = -1,
        val delay: Int = 0,
        val velocity: Vec3? = null,
        val force: Vec3? = null,
        val forceTicks: Int = -1,
    )

    /** Compile a draw formula with sample index, count, and normalized progress as inputs. */
    @JvmStatic
    @JvmOverloads
    fun vectorFormula(formula: String, curve: Boolean = false): (Int, Int, Double) -> Vec3 {
        val evaluate = RecipeExpressions(ParticleRecipe(ParticleSampling.count(1))).drawVector(formula, curve)
        return { index, count, progress ->
            val point = evaluate(index, count, progress)
            Vec3(point.x, point.y, point.z)
        }
    }

    @JvmStatic
    @JvmOverloads
    fun formulaPoints(origin: Vec3, count: Int, formula: String, curve: Boolean = false): List<Vec3> {
        val evaluate = vectorFormula(formula, curve)
        return List(count) { index -> origin.add(evaluate(index, count, sampleProgress(index, count))) }
    }

    /** Sample an arc, with angles measured in turns and both endpoints included. */
    @JvmStatic
    @JvmOverloads
    fun arcPoints(
        origin: Vec3, radius: Double, count: Int, fromTurns: Double = 0.0, toTurns: Double = 1.0,
        axis: Axis = Axis.XZ,
    ): List<Vec3> = List(count) { index ->
        val angle = 2 * PI * (fromTurns + (toTurns - fromTurns) * sampleProgress(index, count))
        axisPoint(origin, axis, radius * cos(angle), radius * sin(angle))
    }

    /** Translate relative points by the origin and preserve world-space points. */
    @JvmStatic
    fun sourcePoints(context: PointSourceContext, source: PointSource, origin: Vec3, fallbackCount: Int): List<Vec3> =
        source.prepare(context, fallbackCount).worldPoints(context, origin)

    /** 按点序叠加错峰和分段间隔，颜色公式只替换 RGB。 */
    @JvmStatic
    @JvmOverloads
    fun stylePlacements(
        particles: List<Placement>, stagger: Int = 0, colorFormula: String? = null,
        sectionSizes: List<Int> = emptyList(), sectionGap: Int = 0,
    ): List<Placement> {
        require(stagger >= 0 && sectionGap >= 0)
        require(sectionSizes.isEmpty() || sectionSizes.all { it > 0 } && sectionSizes.sumOf { it.toLong() } == particles.size.toLong())
        if (stagger == 0 && sectionGap == 0 && colorFormula == null) return particles
        val color = colorFormula?.let { vectorFormula(it) }
        var section = 0
        var sectionEnd = sectionSizes.firstOrNull() ?: particles.size
        return particles.mapIndexed { index, particle ->
            if (index == sectionEnd) {
                section++
                sectionEnd += sectionSizes[section]
            }
            val delay = particle.delay.toLong() + index.toLong() * stagger + section.toLong() * sectionGap
            requireLocalized(delay in 0 until Int.MAX_VALUE.toLong()) { translation("error.command.v2.draw_range") }
            val resolved = color?.invoke(index, particles.size, sampleProgress(index, particles.size))?.let {
                val r = ParticleOutput.finiteAppearance(it.x, 1.0)
                val g = ParticleOutput.finiteAppearance(it.y, 1.0)
                val b = ParticleOutput.finiteAppearance(it.z, 1.0)
                requireLocalized(r in 0.0..1.0 && g in 0.0..1.0 && b in 0.0..1.0) {
                    translation("error.command.v2.color_range")
                }
                Color.of(r.toFloat(), g.toFloat(), b.toFloat(), particle.color.a)
            } ?: particle.color
            particle.copy(color = resolved, delay = delay.toInt())
        }
    }

    @JvmStatic
    @JvmOverloads
    fun availableCapacity(manager: ParticleManager, replacing: ParticleGroup? = null): Int {
        replacing?.let { manager.requireSameOwner(it.manager) }
        return manager.store.availableDrawCapacity(replacing?.id, manager.budget)
    }

    @JvmStatic
    fun pendingCount(group: ParticleGroup): Int =
        group.manager.store.pendingDrawCount(group.id)

    /** 校验粒子的容量、范围，以及它们是否能存活到组程序开始。 */
    @JvmStatic
    @JvmOverloads
    fun validate(
        manager: ParticleManager, particles: List<Placement>, replacing: ParticleGroup? = null, withProgram: Boolean = false,
    ) = validate(manager, particles, replacing, withProgram, 0L)

    private fun validate(
        manager: ParticleManager, particles: List<Placement>, replacing: ParticleGroup?,
        withProgram: Boolean, pendingTicks: Long, existingMembers: Long = 0,
    ) {
        val capacity = availableCapacity(manager, replacing)
        requireLocalized(particles.size <= capacity) { translation("error.command.v2.draw_capacity", particles.size, capacity) }
        validatePlacements(particles, withProgram, pendingTicks, existingMembers)
    }

    internal fun validatePlacements(
        particles: List<Placement>, withProgram: Boolean = false, pendingTicks: Long = 0, existingMembers: Long = 0,
    ) {
        if (withProgram) {
            val limit = ParticleGroup.MAX_MEMBERS_PER_PROGRAM
            requireLocalized(existingMembers + particles.size <= limit) { translation("error.group.capacity_unnamed", limit) }
        }
        val maxDelay = particles.maxOfOrNull { it.delay } ?: 0
        val readyDelay = maxOf(pendingTicks, if (maxDelay == 0) 0L else maxDelay + 1L)
        for (particle in particles) {
            requireLocalized(
                particle.delay in 0 until Int.MAX_VALUE && particle.lifetime >= -1 && particle.forceTicks >= -1 &&
                    particle.position.hasFiniteCoordinates() && particle.scale.isFinite() &&
                    particle.velocity?.hasFiniteCoordinates() != false && particle.force?.hasFiniteCoordinates() != false,
            ) { translation("error.command.v2.draw_range") }
            if (withProgram) {
                requireLocalized(particle.lifetime == -1 || particle.lifetime > readyDelay - particle.delay) {
                    translation("error.command.v2.draw_life")
                }
            }
        }
    }

    private fun Vec3.hasFiniteCoordinates() = x.isFinite() && y.isFinite() && z.isFinite()

    /** Reserve capacity for the whole draw. Removing the group cancels its scheduled members. */
    @JvmStatic
    fun place(group: ParticleGroup, particles: List<Placement>) {
        place(group, particles, onError = AnimationScheduler::reportFailure)
    }

    /** 生成粒子并在全部成员进入时间线后开始组程序。 */
    @JvmStatic
    fun place(group: ParticleGroup, particles: List<Placement>, program: java.util.function.Consumer<ParticleGroup>) {
        place(group, particles, AnimationScheduler::reportFailure, withProgram = true)
        group.program(actions = program)
    }

    internal fun place(
        group: ParticleGroup, particles: List<Placement>, onError: (Throwable) -> Unit, withProgram: Boolean = false,
    ) {
        if (particles.isEmpty()) return
        requireLocalized(!group.hasDeliveredProgram()) { translation("error.group.members_after_delivery") }
        val manager = group.manager
        val existingMembers = if (withProgram) group.size().toLong() + pendingCount(group) else 0L
        validate(manager, particles, null, withProgram, group.ticksUntilDrawReady(), existingMembers)
        val engine = manager.store
        if (engine.getGroup(group.id) == null) engine.createGroup(group.id, group.pivot).handle = group
        engine.reserveDraw(group.id, particles.size)
        group.markDrawDelay(particles.maxOf { it.delay })
        fun spawn(particle: Placement) {
            if (!engine.claimDraw(group.id)) {
                if (!manager.isLocal) RuntimeServer.metrics.increment("global", "draw_claims_missing")
                return
            }
            val handle = requireNotNullLocalized(spawnPlacement(manager, group, particle)) {
                translation("error.command.v2.spawn_capacity")
            }
            particle.velocity?.let(handle::setVelocity)
            particle.force?.let { handle.applyForce(it, particle.forceTicks) }
        }
        for (particle in particles) {
            if (particle.delay == 0) spawn(particle)
            else {
                val scheduled = particle.copy(visual = particle.visual.copy())
                manager.tasks.scheduleOwned(manager.dimensionId, scheduled.delay, group.id) {
                    try {
                        spawn(scheduled)
                    } catch (error: Throwable) {
                        onError(error)
                    }
                }
            }
        }
    }

    internal fun collect(
        manager: ParticleManager, pivot: Vec3, limit: Int, limitError: Int, draw: (ParticleGroup) -> Unit,
    ): List<Placement> = buildList {
        val scratch = ParticleGroup(UUID(0, 0), pivot, manager)
        scratch.drawCollector = {
            requireLocalized(size < limit) { translation("error.group.capacity_unnamed", limitError) }
            add(it)
        }
        draw(scratch)
    }

    internal fun sampleProgress(index: Int, count: Int) = if (count <= 1) 0.0 else index.toDouble() / (count - 1)

    // 内部工具

    /** 端部收细系数：taper 时取 `[TAPER_MIN], 1`。 */
    private fun taperFactor(taper: Boolean, shape: Double): Double =
        if (taper) TAPER_MIN + (1.0 - TAPER_MIN) * shape.coerceIn(0.0, 1.0) else 1.0

    private inline fun plotPoints(
        manager: ParticleManager, group: ParticleGroup, count: Int, colorFn: ColorSource, scale: Float,
        stagger: Int, visual: ParticleVisual, lifeCurve: ParticleLifeCurve?, lifetime: Int,
        positionAt: (Int, Double) -> Vec3,
    ): ParticleGroup {
        for (i in 0 until count) {
            val t = if (count > 1) i.toDouble() / (count - 1) else 0.0
            place(manager, group, positionAt(i, t), colorFn.colorAt(t), scale, t, visual, false, i, stagger, lifeCurve, lifetime)
        }
        return group
    }

    /**
     * 放置一个粒子；[index] × [stagger] 大于 0 时调度延迟出现。
     * [taper] 打开时按 [t] 从细到粗（同时作用于标量 scale 与外观里的各向异性尺寸）。
     */
    private fun place(
        manager: ParticleManager, group: ParticleGroup, pos: Vec3,
        color: Color, scale: Float, t: Double, visual: ParticleVisual,
        taper: Boolean, index: Int, stagger: Int, lifeCurve: ParticleLifeCurve?, lifetime: Int
    ) {
        val f = taperFactor(taper, if (taper) t else 1.0).toFloat()
        val look = if (taper && visual.hasAniso()) {
            visual.copy().also { it.scaleW *= f; it.scaleH *= f }
        } else {
            visual
        }
        placePrepared(manager, group, Placement(pos, color, scale * f, look, lifeCurve, lifetime, index * stagger))
    }

    /** 不需要 taper 的图元走的简写。 */
    private fun placeVisual(
        manager: ParticleManager, group: ParticleGroup, pos: Vec3,
        color: Color, visual: ParticleVisual, index: Int, stagger: Int,
        lifeCurve: ParticleLifeCurve?, lifetime: Int
    ) {
        placePrepared(manager, group, Placement(pos, color, 1f, visual, lifeCurve, lifetime, index * stagger))
    }

    private fun placePrepared(manager: ParticleManager, group: ParticleGroup, placement: Placement) {
        if (group.manager !== manager) manager.requireSameOwner(group.manager)
        group.drawCollector?.let { it(placement); return }
        if (placement.delay <= 0) {
            spawnPlacement(manager, group, placement)
        } else {
            group.markDrawDelay(placement.delay)
            manager.tasks.scheduleOwned(manager.dimensionId, placement.delay, group.id) {
                spawnPlacement(manager, group, placement)
            }
        }
    }

    internal fun spawnPlacement(manager: ParticleManager, group: ParticleGroup, placement: Placement): ParticleHandle? {
        val (pos, color, scale, visual, lifeCurve, lifetime) = placement
        val builder = manager.create()
            .position(pos)
            .color(color)
            .scale(scale)
            .lifetime(lifetime)
            .group(group.id)
            .offsetFromPivot(pos.subtract(group.pivot)) // 组变换（旋转/缩放）依赖该偏移
        // 默认外观（纯白方块、不发光）不带 specs：省掉每颗粒子一份对象拷贝
        if (!visual.isPristine()) {
            builder.visual(visual).glowing(visual.glowing).lightLevel(visual.lightLevel)
        }
        // 入场淡入淡出走逐粒子寿命曲线，避免为了入场去缩整个组（那会把形状间距一起缩）
        if (lifeCurve != null) builder.lifeCurve(lifeCurve)
        return builder.spawn()
    }

    /** 平面坐标 → 世界坐标：把平面内 (u, v) 放到以 [c] 为中心的对应平面。 */
    private fun axisPoint(c: Vec3, axis: Axis, u: Double, v: Double): Vec3 = when (axis) {
        Axis.XZ -> Vec3(c.x + u, c.y, c.z + v)
        Axis.XY -> Vec3(c.x + u, c.y + v, c.z)
        Axis.YZ -> Vec3(c.x, c.y + u, c.z + v)
    }

    /**
     * 2D 图形所绘制的平面。
     */
    enum class Axis {
        /** 水平面（Y 为法线，图形铺在 XZ 平面） */
        XZ,
        /** 朝 Z 方向的垂直面（图形铺在 XY 平面） */
        XY,
        /** 朝 X 方向的垂直面（图形铺在 YZ 平面） */
        YZ
    }
}
