package work.nekow.particledrawing.core.client

import net.minecraft.world.phys.AABB
import work.nekow.particledrawing.math.Vec3

/** 一对相邻样本的柔边光带。节点的两侧使用同一个切向，段与段共享边。 */
internal class RecipeStrand {
    private var previous: BridgeParticle? = null
    private var following: BridgeParticle? = null
    val next: BridgeParticle?
        get() = following?.takeUnless {
            it.formulaPositionHidden() || rightEdge?.formulaPositionHidden() == true ||
                it.recipeStrand?.rightEdge?.formulaPositionHidden() == true
        }
    private var rightEdge: BridgeParticle? = null
    private var section = 0
    private var sectionCount = 0

    fun connectCenterline(before: BridgeParticle?, after: BridgeParticle?) {
        rightEdge = null
        sectionCount = 0
        previous = before
        following = after
    }

    fun connect(members: Map<Long, BridgeParticle>, index: Long, samples: Int, paired: Boolean) {
        val local = (index % samples).toInt()
        if (!paired) {
            connectCenterline(
                if (local > 0) members[index - 1] else null,
                if (local < samples - 1) members[index + 1] else null,
            )
            return
        }
        previous = null
        section = local / 2
        sectionCount = samples / 2
        val even = local % 2 == 0
        rightEdge = if (even) members[index + 1] else null
        following = if (rightEdge != null && local < samples - 2 && members[index + 3] != null) members[index + 2] else null
    }

    internal data class Endpoint(val position: Vec3, val width: Float, val color: Int, val direction: Float)

    /** One endpoint is shared by both adjacent GPU segments. Quantize its unit tangent to eight bits per axis. */
    internal fun endpoint(bridge: BridgeParticle, partialTick: Float): Endpoint {
        val center = bridge.strandPosition(partialTick)
        val link = checkNotNull(bridge.recipeStrand)
        val before = link.previous?.takeUnless(BridgeParticle::formulaPositionHidden)?.strandPosition(partialTick) ?: center
        val after = link.next?.strandPosition(partialTick) ?: center
        val tangent = tangent(before, center, after).normalize()
        fun component(value: Double) = kotlin.math.round(value.coerceIn(-1.0, 1.0) * 127.0).toInt() + 127
        val direction = (component(tangent.x) shl 16 or (component(tangent.y) shl 8) or component(tangent.z)).toFloat()
        return Endpoint(center, bridge.sampledHeight(partialTick), bridge.strandTint(partialTick, center), direction)
    }

    fun bounds(start: BridgeParticle, partialTick: Float): AABB? {
        val end = next ?: return null
        val a = start.strandPosition(partialTick)
        val b = end.strandPosition(partialTick)
        val ar = rightEdge
        val br = end.recipeStrand?.rightEdge
        if (ar != null && br != null) {
            val c = ar.strandPosition(partialTick)
            val d = br.strandPosition(partialTick)
            return AABB(minOf(a.x, b.x, c.x, d.x), minOf(a.y, b.y, c.y, d.y), minOf(a.z, b.z, c.z, d.z),
                maxOf(a.x, b.x, c.x, d.x), maxOf(a.y, b.y, c.y, d.y), maxOf(a.z, b.z, c.z, d.z))
        }
        val width = maxOf(start.sampledHeight(partialTick), end.sampledHeight(partialTick), 0f).toDouble()
        return AABB(minOf(a.x, b.x), minOf(a.y, b.y), minOf(a.z, b.z),
            maxOf(a.x, b.x), maxOf(a.y, b.y), maxOf(a.z, b.z)).inflate(width)
    }

    fun append(
        start: BridgeParticle, vertices: RibbonVertices, camera: Vec3, partialTick: Float,
        u0: Float, u1: Float, v0: Float, v1: Float, light: Int,
    ) {
        val end = next ?: return
        val startRight = rightEdge
        val endRight = end.recipeStrand?.rightEdge
        if (startRight != null && endRight != null) {
            val au = u0 + (u1 - u0) * (section.toFloat() / (sectionCount - 1))
            val bu = u0 + (u1 - u0) * ((section + 1f) / (sectionCount - 1))
            val a = start.strandPosition(partialTick)
            val b = end.strandPosition(partialTick)
            val c = startRight.strandPosition(partialTick)
            val d = endRight.strandPosition(partialTick)
            val ac = start.strandTint(partialTick, a)
            val bc = end.strandTint(partialTick, b)
            val cc = startRight.strandTint(partialTick, c)
            val dc = endRight.strandTint(partialTick, d)
            if ((ac or bc or cc or dc) ushr 24 == 0 || !ParticleGeometryBudget.reserve(1)) return
            vertices.addVertex(a, camera, au, v1, ac, light)
            vertices.addVertex(c, camera, au, v0, cc, light)
            vertices.addVertex(d, camera, bu, v0, dc, light)
            vertices.addVertex(b, camera, bu, v1, bc, light)
            return
        }
        val u = (u0 + u1) * 0.5f
        val a = start.strandPosition(partialTick)
        val b = end.strandPosition(partialTick)
        if (a.distanceToSqr(b) < 1.0E-8) return
        val aColor = start.strandTint(partialTick, a)
        val bColor = end.strandTint(partialTick, b)
        if ((aColor ushr 24 == 0 && bColor ushr 24 == 0) || !ParticleGeometryBudget.reserve(1)) return

        val before = previous?.takeUnless(BridgeParticle::formulaPositionHidden)?.strandPosition(partialTick) ?: a
        val after = end.recipeStrand?.next?.strandPosition(partialTick) ?: b
        val axisA = widthAxis(before, a, b, camera).scale(start.sampledHeight(partialTick).coerceAtLeast(0f).toDouble())
        val axisB = widthAxis(a, b, after, camera).scale(end.sampledHeight(partialTick).coerceAtLeast(0f).toDouble())
        // The side vector is tangent × view. Emit the front face toward the camera.
        vertices.addVertex(a.subtract(axisA), camera, u, v0, aColor, light)
        vertices.addVertex(a.add(axisA), camera, u, v1, aColor, light)
        vertices.addVertex(b.add(axisB), camera, u, v1, bColor, light)
        vertices.addVertex(b.subtract(axisB), camera, u, v0, bColor, light)
    }

    private fun widthAxis(before: Vec3, center: Vec3, after: Vec3, camera: Vec3): Vec3 {
        val tangent = tangent(before, center, after)
        val across = tangent.cross(camera.subtract(center)).normalize()
        if (across.lengthSqr() > 0.0) return across
        val basis = if (kotlin.math.abs(tangent.y) < kotlin.math.abs(tangent.x)) UP else RIGHT
        return tangent.cross(basis).normalize()
    }

    private fun tangent(before: Vec3, center: Vec3, after: Vec3): Vec3 {
        val tangent = after.subtract(before)
        return if (tangent.lengthSqr() < 1.0E-8) center.subtract(before) else tangent
    }

    companion object {
        private val UP = Vec3(0.0, 1.0, 0.0)
        private val RIGHT = Vec3(1.0, 0.0, 0.0)
    }
}
