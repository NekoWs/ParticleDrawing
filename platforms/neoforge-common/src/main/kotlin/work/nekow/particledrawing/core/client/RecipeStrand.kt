package work.nekow.particledrawing.core.client

import net.minecraft.world.phys.AABB
import work.nekow.particledrawing.math.Vec3
import work.nekow.particledrawing.render.ParticleOutput
import kotlin.math.abs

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
    val isCenterline: Boolean get() = sectionCount == 0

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

    fun bounds(start: BridgeParticle, partialTick: Float, mitered: Boolean): AABB? {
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
        if (mitered && (!ParticleOutput.position(a) || !ParticleOutput.position(b))) return null
        val width = maxOf(start.sampledHeight(partialTick), end.sampledHeight(partialTick), 0f).toDouble()
        return AABB(minOf(a.x, b.x), minOf(a.y, b.y), minOf(a.z, b.z),
            maxOf(a.x, b.x), maxOf(a.y, b.y), maxOf(a.z, b.z)).inflate(if (mitered) width * 2.0 else width)
    }

    fun append(
        start: BridgeParticle, vertices: RibbonVertices, camera: Vec3, partialTick: Float,
        u0: Float, u1: Float, v0: Float, v1: Float, light: Int, mitered: Boolean,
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
        val aColor: Int
        val bColor: Int
        val before: Vec3
        val after: Vec3
        val endLight: Int
        if (mitered) {
            val alphaA = visibleAlpha(start, a, partialTick)
            val alphaB = visibleAlpha(end, b, partialTick)
            if (!(alphaA > ALPHA_CUTOFF && alphaB > ALPHA_CUTOFF) || !ParticleGeometryBudget.reserve(1)) return
            aColor = start.strandTintAtAlpha(partialTick, alphaA)
            bColor = end.strandTintAtAlpha(partialTick, alphaB)
            before = visiblePosition(previous, partialTick) ?: a
            after = visiblePosition(end.recipeStrand?.next, partialTick) ?: b
            endLight = end.strandLight(partialTick)
        } else {
            aColor = start.strandTint(partialTick, a)
            bColor = end.strandTint(partialTick, b)
            if ((aColor ushr 24 == 0 && bColor ushr 24 == 0) || !ParticleGeometryBudget.reserve(1)) return
            before = previous?.takeUnless(BridgeParticle::formulaPositionHidden)?.strandPosition(partialTick) ?: a
            after = end.recipeStrand?.next?.strandPosition(partialTick) ?: b
            endLight = light
        }
        val radiusA = start.sampledHeight(partialTick).coerceAtLeast(0f)
        val radiusB = end.sampledHeight(partialTick).coerceAtLeast(0f)
        if (vertices.compactScene) {
            vertices.addCenterline(before, a, b, after, camera, radiusA, radiusB, u, v0, v1,
                aColor, bColor, light, endLight, mitered)
            return
        }
        val axisA = if (mitered) miterAxis(before, a, b, camera) else widthAxis(before, a, b, camera)
        val axisB = if (mitered) miterAxis(a, b, after, camera) else widthAxis(a, b, after, camera)
        val widthA = axisA.scale(radiusA.toDouble())
        val widthB = axisB.scale(radiusB.toDouble())
        // Both segments at a node compute the same section, including its vertex light.
        vertices.addVertex(a.subtract(widthA), camera, u, v0, aColor, light)
        vertices.addVertex(a.add(widthA), camera, u, v1, aColor, light)
        vertices.addVertex(b.add(widthB), camera, u, v1, bColor, endLight)
        vertices.addVertex(b.subtract(widthB), camera, u, v0, bColor, endLight)
    }

    private fun visibleAlpha(bridge: BridgeParticle, position: Vec3, partialTick: Float): Float =
        if (bridge.formulaPositionHidden() || !ParticleOutput.position(position)) 0f
        else bridge.strandAlpha(partialTick, position)

    private fun visiblePosition(bridge: BridgeParticle?, partialTick: Float): Vec3? {
        val position = bridge?.strandPosition(partialTick) ?: return null
        return position.takeIf { visibleAlpha(bridge, it, partialTick) > ALPHA_CUTOFF }
    }

    private fun miterAxis(before: Vec3, center: Vec3, after: Vec3, camera: Vec3): Vec3 {
        val view = camera.subtract(center)
        val incoming = miterSide(center.subtract(before), view)
        val outgoing = miterSide(after.subtract(center), view)
        if (incoming == Vec3.ZERO) return outgoing
        if (outgoing == Vec3.ZERO) return incoming
        val bisector = incoming.add(outgoing).normalize()
        if (bisector == Vec3.ZERO) return incoming
        return bisector.scale(1.0 / maxOf(0.5, bisector.dot(outgoing)))
    }

    private fun miterSide(tangent: Vec3, view: Vec3): Vec3 {
        if (tangent.lengthSqr() < 1.0E-8) return Vec3.ZERO
        val across = tangent.cross(view).normalize()
        if (across != Vec3.ZERO) return across
        val basis = if (abs(tangent.y) < abs(tangent.x)) UP else RIGHT
        val fallback = tangent.cross(basis).normalize()
        return if (fallback == Vec3.ZERO) tangent.cross(FORWARD).normalize() else fallback
    }

    private fun widthAxis(before: Vec3, center: Vec3, after: Vec3, camera: Vec3): Vec3 {
        val tangent = tangent(before, center, after)
        val across = tangent.cross(camera.subtract(center)).normalize()
        if (across.lengthSqr() > 0.0) return across
        val basis = if (abs(tangent.y) < abs(tangent.x)) UP else RIGHT
        return tangent.cross(basis).normalize()
    }

    private fun tangent(before: Vec3, center: Vec3, after: Vec3): Vec3 {
        val tangent = after.subtract(before)
        return if (tangent.lengthSqr() < 1.0E-8) center.subtract(before) else tangent
    }

    companion object {
        private val UP = Vec3(0.0, 1.0, 0.0)
        private val RIGHT = Vec3(1.0, 0.0, 0.0)
        private val FORWARD = Vec3(0.0, 0.0, 1.0)
        private const val ALPHA_CUTOFF = 0.001f
    }
}
