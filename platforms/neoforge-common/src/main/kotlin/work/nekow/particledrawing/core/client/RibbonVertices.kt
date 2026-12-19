package work.nekow.particledrawing.core.client

import com.mojang.blaze3d.vertex.VertexConsumer
import org.joml.Vector3d
import work.nekow.particledrawing.api.Color
import work.nekow.particledrawing.api.ParticleTrailStyle
import work.nekow.particledrawing.api.ParticleVisual
import work.nekow.particledrawing.math.Vec3
import work.nekow.particledrawing.render.RibbonHistory

/** 将同一份带状几何写入旧版即时渲染或新版分层缓冲。 */
internal class RibbonVertices(val compactScene: Boolean = false) {
    private var geometry = FloatArray(INITIAL_VERTICES * STRIDE)
    private var colors = IntArray(INITIAL_VERTICES)
    private var lights = IntArray(INITIAL_VERTICES)
    // 同一图层串行写入所有拖尾。按弧长着色时复用首遍求出的段长。
    private val distances = DoubleArray(ParticleVisual.MAX_TRAIL_TICKS + 1)
    private var view = Vec3.ZERO
    private var size = 0
    private var sections = IntArray(0)
    private var sectionWords = 0
    private val sectionUsage = SceneBufferUsage()
    private val vertexUsage = SceneBufferUsage()
    val isEmpty get() = size == 0 && sectionWords == 0

    fun clear() {
        // 同一材质可能一直有少量粒子，层本身不会进入闲置池。两种记录按各自的峰值回收。
        if (sections.size > SceneBufferUsage.SMALL_WORDS) {
            val frame = TextureCache.renderFrameSequence()
            sectionUsage.record(sectionWords.toLong(), sections.size.toLong(), frame)
            if (sectionUsage.expired(frame)) sections = IntArray(0)
        }
        if (colors.size > SceneBufferUsage.SMALL_WORDS / VERTEX_WORDS) {
            val frame = TextureCache.renderFrameSequence()
            vertexUsage.record(size * VERTEX_WORDS.toLong(), colors.size * VERTEX_WORDS.toLong(), frame)
            if (vertexUsage.expired(frame)) {
                geometry = FloatArray(INITIAL_VERTICES * STRIDE)
                colors = IntArray(INITIAL_VERTICES)
                lights = IntArray(INITIAL_VERTICES)
            }
        }
        size = 0
        sectionWords = 0
    }

    /** 同一机位共用一次坐标转换，切换视图时立即更新。 */
    fun cameraPosition(camera: net.minecraft.world.phys.Vec3): Vec3 {
        if (view.x != camera.x || view.y != camera.y || view.z != camera.z) {
            view = Vec3(camera.x, camera.y, camera.z)
        }
        return view
    }

    fun append(
        history: RibbonHistory, headX: Double, headY: Double, headZ: Double, camera: Vec3, width: Float, partialTick: Float,
        u0: Float, u1: Float, v0: Float, v1: Float, color: Int, light: Int, sides: Int = 0,
        style: ParticleTrailStyle = ParticleTrailStyle.DEFAULT, opacity: Float = 1f,
    ) {
        val alpha = color ushr 24
        val customColor = style.tailColor != null || style.headColor != null
        if ((!customColor && alpha == 0) || history.size < 2 || width <= 0f || opacity <= 0f || style.maxWidth <= 0f) return
        val profile = RibbonHistory.profile(sides, style)
        val cost = (history.size - 1) * (profile?.edges ?: 1)
        if (!ParticleGeometryBudget.reserve(cost)) return
        val rgb = color and 0xFFFFFF
        val original = if (customColor) Color.ofInt(rgb shr 16, rgb shr 8 and 255, rgb and 255, alpha) else null
        fun tint(progress: Float): Int {
            if (original == null) return (alpha * progress * opacity).toInt().shl(24) or rgb
            val gradient = style.colorAt(original, progress)
            return color(gradient.r, gradient.g, gradient.b, gradient.a * opacity)
        }
        fun vertex(position: Vec3, u: Float, v: Float, tint: Int) =
            addVertex(position, camera, u, v, tint, light)

        if (profile != null) {
            val head = Vec3(headX, headY, headZ)
            history.forEachProfileSegment(head, width, partialTick, profile, style) { a, b ->
                val au = u0 + (u1 - u0) * a.progress
                val bu = u0 + (u1 - u0) * b.progress
                val ac = tint(a.progress); val bc = tint(b.progress)
                for (i in 0 until profile.edges) {
                    val next = (i + 1) % profile.points.size
                    val low = v0 + (v1 - v0) * profile.textureV[i]
                    val high = v0 + (v1 - v0) * profile.textureV[i + 1]
                    vertex(a.vertices[next], au, high, ac)
                    vertex(a.vertices[i], au, low, ac)
                    vertex(b.vertices[i], bu, low, bc)
                    vertex(b.vertices[next], bu, high, bc)
                }
            }
            return
        }
        // 只保留上一条边的相机相对坐标。重复点不出面，但仍会推进宽度、UV 和透明度。
        var lx = 0.0
        var ly = 0.0
        var lz = 0.0
        var rx = 0.0
        var ry = 0.0
        var rz = 0.0
        var lastU = 0f
        var lastColor = 0
        history.forEachEdge(headX, headY, headZ, camera, width, partialTick, style, distances) { x, y, z, ox, oy, oz, progress, moved ->
            val section = if (compactScene && moved) reserveSection(STRIP_WORDS) else -1
            if (section >= 0) {
                // 四个 texel 各存一角的 xyz。w 依次存类型、两端色和整段光照，最后一个 texel 存 UV。
                writeCorner(section + 1, lx, ly, lz, STRIP)
                writeCorner(section + 5, rx, ry, rz, lastColor)
                sections[section + 17] = lastU.toRawBits()
            } else if (moved) {
                addVertex(lx, ly, lz, lastU, v1, lastColor, light)
                addVertex(rx, ry, rz, lastU, v0, lastColor, light)
            }
            lx = x + ox - camera.x
            ly = y + oy - camera.y
            lz = z + oz - camera.z
            rx = x - ox - camera.x
            ry = y - oy - camera.y
            rz = z - oz - camera.z
            lastU = u0 + (u1 - u0) * progress
            lastColor = tint(progress)
            if (section >= 0) {
                writeCorner(section + 9, rx, ry, rz, lastColor)
                writeCorner(section + 13, lx, ly, lz, light)
                sections[section + 18] = lastU.toRawBits()
                sections[section + 19] = v0.toRawBits()
                sections[section + 20] = v1.toRawBits()
            } else if (moved) {
                addVertex(rx, ry, rz, lastU, v0, lastColor, light)
                addVertex(lx, ly, lz, lastU, v1, lastColor, light)
            }
        }
    }

    private fun writeCorner(at: Int, x: Double, y: Double, z: Double, extra: Int) {
        sections[at] = x.toFloat().toRawBits()
        sections[at + 1] = y.toFloat().toRawBits()
        sections[at + 2] = z.toFloat().toRawBits()
        sections[at + 3] = extra
    }

    internal fun addVertex(position: Vec3, camera: Vec3, u: Float, v: Float, tint: Int, light: Int) =
        addVertex(position.x - camera.x, position.y - camera.y, position.z - camera.z, u, v, tint, light)

    internal fun addVertex(x: Double, y: Double, z: Double, u: Float, v: Float, tint: Int, light: Int) {
        if (size == colors.size) {
            val capacity = colors.size * 2
            geometry = geometry.copyOf(capacity * STRIDE)
            colors = colors.copyOf(capacity)
            lights = lights.copyOf(capacity)
        }
        val i = size * STRIDE
        geometry[i] = x.toFloat()
        geometry[i + 1] = y.toFloat()
        geometry[i + 2] = z.toFloat()
        geometry[i + 3] = u
        geometry[i + 4] = v
        colors[size] = tint
        lights[size++] = light
    }

    // 每条实例记录前保存插入点，和普通顶点混排时保留原提交顺序。
    private fun reserveSection(words: Int): Int {
        val at = sectionWords
        sectionWords += 1 + words
        if (sectionWords > sections.size) sections = sections.copyOf(maxOf(512, sections.size * 2))
        sections[at] = size
        return at
    }

    fun addCenterline(
        before: Vector3d, a: Vector3d, b: Vector3d, after: Vector3d,
        cameraX: Double, cameraY: Double, cameraZ: Double,
        widthA: Float, widthB: Float, u: Float, v0: Float, v1: Float,
        colorA: Int, colorB: Int, lightA: Int, lightB: Int, mitered: Boolean,
    ) {
        val at = reserveSection(CENTERLINE_WORDS)
        writeDifference(at + 1, a, cameraX, cameraY, cameraZ)
        sections[at + 4] = if (mitered) 3 else 2
        writeDifference(at + 5, b, cameraX, cameraY, cameraZ)
        sections[at + 8] = widthB.toRawBits()
        writeDifference(at + 9, a, before.x, before.y, before.z)
        sections[at + 12] = widthA.toRawBits()
        writeDifference(at + 13, b, a.x, a.y, a.z)
        writeDifference(at + 17, after, b.x, b.y, b.z)
        sections[at + 21] = u.toRawBits()
        sections[at + 22] = v0.toRawBits()
        sections[at + 23] = v1.toRawBits()
        sections[at + 25] = colorA
        sections[at + 26] = colorB
        sections[at + 27] = lightA
        sections[at + 28] = lightB
    }

    private fun writeDifference(at: Int, a: Vector3d, x: Double, y: Double, z: Double) {
        sections[at] = (a.x - x).toFloat().toRawBits()
        sections[at + 1] = (a.y - y).toFloat().toRawBits()
        sections[at + 2] = (a.z - z).toFloat().toRawBits()
    }

    fun writeTo(builder: VertexConsumer) {
        if (sectionWords == 0) {
            writeVertices(builder, 0, size)
            return
        }
        val instances = checkNotNull((builder as? SceneParticleVertices)?.instances)
        var first = 0
        var at = 0
        while (at < sectionWords) {
            val next = sections[at]
            writeVertices(builder, first, next)
            instances.ribbon(sections, at + 1)
            at += 1 + recordWords(sections[at + 4])
            first = next
        }
        writeVertices(builder, first, size)
    }

    private fun writeVertices(builder: VertexConsumer, first: Int, end: Int) {
        for (vertex in first until end) {
            val i = vertex * STRIDE
            builder.addVertex(geometry[i], geometry[i + 1], geometry[i + 2])
                .setUv(geometry[i + 3], geometry[i + 4]).setColor(colors[vertex]).setLight(lights[vertex])
        }
    }

    companion object {
        const val STRIP = 4
        private const val STRIP_WORDS = 20
        private const val CENTERLINE_WORDS = 28
        fun recordWords(kind: Int) = if (kind == STRIP) STRIP_WORDS else CENTERLINE_WORDS
        private const val STRIDE = 5
        private const val VERTEX_WORDS = STRIDE + 2
        private const val INITIAL_VERTICES = 256

        fun color(r: Float, g: Float, b: Float, a: Float): Int =
            (a.coerceIn(0f, 1f) * 255).toInt().shl(24) or
                (r.coerceIn(0f, 1f) * 255).toInt().shl(16) or
                (g.coerceIn(0f, 1f) * 255).toInt().shl(8) or
                (b.coerceIn(0f, 1f) * 255).toInt()
    }
}
