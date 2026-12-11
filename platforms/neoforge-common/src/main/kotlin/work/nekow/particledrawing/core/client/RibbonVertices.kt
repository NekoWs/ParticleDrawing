package work.nekow.particledrawing.core.client

import com.mojang.blaze3d.vertex.VertexConsumer
import org.joml.Vector3d
import work.nekow.particledrawing.api.Color
import work.nekow.particledrawing.api.ParticleTrailStyle
import work.nekow.particledrawing.math.Vec3
import work.nekow.particledrawing.render.RibbonHistory

/** 将同一份带状几何写入旧版即时渲染或新版分层缓冲。 */
internal class RibbonVertices(val compactScene: Boolean = false) {
    private var geometry = FloatArray(256 * STRIDE)
    private var colors = IntArray(256)
    private var lights = IntArray(256)
    private var size = 0
    private var sections = IntArray(16 * CENTERLINE_WORDS)
    private var sectionWords = 0
    val isEmpty get() = size == 0 && sectionWords == 0

    fun clear() {
        size = 0
        sectionWords = 0
    }

    fun append(
        history: RibbonHistory, head: Vec3, camera: Vec3, width: Float, partialTick: Float,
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
        history.forEachSegment(head, camera, width, partialTick, style) { a, b ->
            val au = u0 + (u1 - u0) * a.progress
            val bu = u0 + (u1 - u0) * b.progress
            val ac = tint(a.progress); val bc = tint(b.progress)
            vertex(a.left, au, v1, ac)
            vertex(a.right, au, v0, ac)
            vertex(b.right, bu, v0, bc)
            vertex(b.left, bu, v1, bc)
        }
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

    fun addCenterline(
        before: Vector3d, a: Vector3d, b: Vector3d, after: Vector3d,
        cameraX: Double, cameraY: Double, cameraZ: Double,
        widthA: Float, widthB: Float, u: Float, v0: Float, v1: Float,
        colorA: Int, colorB: Int, lightA: Int, lightB: Int, mitered: Boolean,
    ) {
        val at = sectionWords
        if (at == sections.size) sections = sections.copyOf(at * 2)
        sectionWords += CENTERLINE_WORDS
        sections[at] = size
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
        for (at in 0 until sectionWords step CENTERLINE_WORDS) {
            val next = sections[at]
            writeVertices(builder, first, next)
            instances.centerline(sections, at + 1)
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
        private const val CENTERLINE_WORDS = 29
        private const val STRIDE = 5

        fun color(r: Float, g: Float, b: Float, a: Float): Int =
            (a.coerceIn(0f, 1f) * 255).toInt().shl(24) or
                (r.coerceIn(0f, 1f) * 255).toInt().shl(16) or
                (g.coerceIn(0f, 1f) * 255).toInt().shl(8) or
                (b.coerceIn(0f, 1f) * 255).toInt()
    }
}
