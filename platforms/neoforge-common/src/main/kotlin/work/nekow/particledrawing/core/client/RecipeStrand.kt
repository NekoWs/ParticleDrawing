package work.nekow.particledrawing.core.client

import net.minecraft.client.renderer.culling.Frustum
import net.minecraft.world.phys.AABB
import org.joml.Vector3d
import work.nekow.particledrawing.render.ParticleOutput
import kotlin.math.abs
import kotlin.math.sqrt

internal interface ParticleFrustumBounds {
    fun `pd$intersectBounds`(minX: Double, minY: Double, minZ: Double, maxX: Double, maxY: Double, maxZ: Double): Int
}

internal fun Frustum.visibleBounds(
    minX: Double, minY: Double, minZ: Double, maxX: Double, maxY: Double, maxZ: Double,
): Boolean {
    val fast = this as? ParticleFrustumBounds ?: return isVisible(AABB(minX, minY, minZ, maxX, maxY, maxZ))
    if (minX.isInfinite() && minY.isInfinite() && minZ.isInfinite() &&
        maxX.isInfinite() && maxY.isInfinite() && maxZ.isInfinite()) return true
    val intersection = fast.`pd$intersectBounds`(minX, minY, minZ, maxX, maxY, maxZ)
    return intersection == -2 || intersection == -1
}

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

    // Edge-pair sheets have arbitrary winding, so they also need the two-sided scene pass.
    internal fun requiresScenePass(additive: Boolean): Boolean = !additive

    internal fun opaqueEndpoints(partialTick: Float): Boolean {
        val end = next ?: return true
        return end.opaqueSample(partialTick) && rightEdge?.opaqueSample(partialTick) != false &&
            end.recipeStrand?.rightEdge?.opaqueSample(partialTick) != false
    }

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

    internal class Endpoint {
        var x = 0.0
        var y = 0.0
        var z = 0.0
        var width = 0f
        var color = 0
        var direction = 0f
    }

    /** One endpoint is shared by adjacent GPU segments. Quantize its unit tangent to eight bits per axis. */
    internal fun endpoint(bridge: BridgeParticle, partialTick: Float, out: Endpoint) {
        val work = scratch.get()
        val center = work.a.sample(bridge, partialTick)
        val link = checkNotNull(bridge.recipeStrand)
        val before = link.previous?.takeUnless(BridgeParticle::formulaPositionHidden)
        work.before.sampleOr(before, center, partialTick)
        work.after.sampleOr(link.next, center, partialTick)
        val tangent = unit(tangent(work.before, center, work.after, work.delta))
        fun component(value: Double) = kotlin.math.round(value.coerceIn(-1.0, 1.0) * 127.0).toInt() + 127
        out.x = center.x
        out.y = center.y
        out.z = center.z
        out.width = bridge.sampledHeight(partialTick)
        out.color = bridge.strandTint(partialTick, center.x, center.y, center.z)
        out.direction = (component(tangent.x) shl 16 or (component(tangent.y) shl 8) or component(tangent.z)).toFloat()
    }

    fun bounds(start: BridgeParticle, partialTick: Float, mitered: Boolean): AABB? {
        val work = scratch.get()
        if (!sampleBounds(start, partialTick, mitered, work)) return null
        val lo = work.before
        val hi = work.after
        return AABB(lo.x, lo.y, lo.z, hi.x, hi.y, hi.z)
    }

    fun visible(start: BridgeParticle, partialTick: Float, mitered: Boolean, frustum: Frustum): Boolean? {
        val work = scratch.get()
        if (!sampleBounds(start, partialTick, mitered, work)) return null
        val lo = work.before
        val hi = work.after
        return frustum.visibleBounds(lo.x, lo.y, lo.z, hi.x, hi.y, hi.z)
    }

    private fun sampleBounds(start: BridgeParticle, partialTick: Float, mitered: Boolean, work: Scratch): Boolean {
        val end = next ?: return false
        val a = work.a.sample(start, partialTick)
        val b = work.b.sample(end, partialTick)
        val lo = work.before.set(minOf(a.x, b.x), minOf(a.y, b.y), minOf(a.z, b.z))
        val hi = work.after.set(maxOf(a.x, b.x), maxOf(a.y, b.y), maxOf(a.z, b.z))
        val ar = rightEdge
        val br = end.recipeStrand?.rightEdge
        if (ar != null && br != null) {
            val c = work.c.sample(ar, partialTick)
            val d = work.d.sample(br, partialTick)
            lo.set(minOf(lo.x, c.x, d.x), minOf(lo.y, c.y, d.y), minOf(lo.z, c.z, d.z))
            hi.set(maxOf(hi.x, c.x, d.x), maxOf(hi.y, c.y, d.y), maxOf(hi.z, c.z, d.z))
        } else {
            if (mitered && (!valid(a) || !valid(b))) return false
            val width = maxOf(start.sampledHeight(partialTick), end.sampledHeight(partialTick), 0f).toDouble()
            val pad = if (mitered) width * 2.0 else width
            lo.sub(pad, pad, pad)
            hi.add(pad, pad, pad)
        }
        return true
    }

    fun append(
        start: BridgeParticle, vertices: RibbonVertices, cameraX: Double, cameraY: Double, cameraZ: Double, partialTick: Float,
        u0: Float, u1: Float, v0: Float, v1: Float, light: Int, mitered: Boolean,
    ) {
        val end = next ?: return
        val work = scratch.get()
        val a = work.a.sample(start, partialTick)
        val b = work.b.sample(end, partialTick)
        val startRight = rightEdge
        val endRight = end.recipeStrand?.rightEdge
        if (startRight != null && endRight != null) {
            val au = u0 + (u1 - u0) * (section.toFloat() / (sectionCount - 1))
            val bu = u0 + (u1 - u0) * ((section + 1f) / (sectionCount - 1))
            val c = work.c.sample(startRight, partialTick)
            val d = work.d.sample(endRight, partialTick)
            val ac = start.strandTint(partialTick, a.x, a.y, a.z)
            val bc = end.strandTint(partialTick, b.x, b.y, b.z)
            val cc = startRight.strandTint(partialTick, c.x, c.y, c.z)
            val dc = endRight.strandTint(partialTick, d.x, d.y, d.z)
            if ((ac or bc or cc or dc) ushr 24 == 0 || !ParticleGeometryBudget.reserve(1)) return
            vertices.addVertex(a.x - cameraX, a.y - cameraY, a.z - cameraZ, au, v1, ac, light)
            vertices.addVertex(c.x - cameraX, c.y - cameraY, c.z - cameraZ, au, v0, cc, light)
            vertices.addVertex(d.x - cameraX, d.y - cameraY, d.z - cameraZ, bu, v0, dc, light)
            vertices.addVertex(b.x - cameraX, b.y - cameraY, b.z - cameraZ, bu, v1, bc, light)
            return
        }
        val u = (u0 + u1) * 0.5f
        if (squared(a.x - b.x, a.y - b.y, a.z - b.z) < 1.0E-8) return
        val aColor: Int
        val bColor: Int
        val before = work.before
        val after = work.after
        val endLight: Int
        if (mitered) {
            val alphaA = visibleAlpha(start, a, partialTick)
            val alphaB = visibleAlpha(end, b, partialTick)
            if (!(alphaA > ALPHA_CUTOFF && alphaB > ALPHA_CUTOFF) || !ParticleGeometryBudget.reserve(1)) return
            aColor = start.strandTintAtAlpha(partialTick, alphaA)
            bColor = end.strandTintAtAlpha(partialTick, alphaB)
            before.visibleOr(previous, a, partialTick)
            after.visibleOr(end.recipeStrand?.next, b, partialTick)
            endLight = end.strandLight(partialTick)
        } else {
            aColor = start.strandTint(partialTick, a.x, a.y, a.z)
            bColor = end.strandTint(partialTick, b.x, b.y, b.z)
            if ((aColor ushr 24 == 0 && bColor ushr 24 == 0) || !ParticleGeometryBudget.reserve(1)) return
            before.sampleOr(previous?.takeUnless(BridgeParticle::formulaPositionHidden), a, partialTick)
            after.sampleOr(end.recipeStrand?.next, b, partialTick)
            endLight = light
        }
        val radiusA = start.sampledHeight(partialTick).coerceAtLeast(0f)
        val radiusB = end.sampledHeight(partialTick).coerceAtLeast(0f)
        if (vertices.compactScene) {
            vertices.addCenterline(before, a, b, after, cameraX, cameraY, cameraZ, radiusA, radiusB, u, v0, v1,
                aColor, bColor, light, endLight, mitered)
            return
        }
        val widthA = work.c
        val widthB = work.d
        work.axis(before, a, b, cameraX, cameraY, cameraZ, mitered, widthA).mul(radiusA.toDouble())
        work.axis(a, b, after, cameraX, cameraY, cameraZ, mitered, widthB).mul(radiusB.toDouble())
        vertices.addVertex(a.x - widthA.x - cameraX, a.y - widthA.y - cameraY, a.z - widthA.z - cameraZ, u, v0, aColor, light)
        vertices.addVertex(a.x + widthA.x - cameraX, a.y + widthA.y - cameraY, a.z + widthA.z - cameraZ, u, v1, aColor, light)
        vertices.addVertex(b.x + widthB.x - cameraX, b.y + widthB.y - cameraY, b.z + widthB.z - cameraZ, u, v1, bColor, endLight)
        vertices.addVertex(b.x - widthB.x - cameraX, b.y - widthB.y - cameraY, b.z - widthB.z - cameraZ, u, v0, bColor, endLight)
    }

    private fun Vector3d.sample(bridge: BridgeParticle, partialTick: Float): Vector3d =
        set(bridge.sampledX(partialTick), bridge.sampledY(partialTick), bridge.sampledZ(partialTick))

    private fun Vector3d.sampleOr(bridge: BridgeParticle?, fallback: Vector3d, partialTick: Float) {
        if (bridge == null) set(fallback) else sample(bridge, partialTick)
    }

    private fun Vector3d.visibleOr(bridge: BridgeParticle?, fallback: Vector3d, partialTick: Float) {
        if (bridge == null || !(visibleAlpha(bridge, sample(bridge, partialTick), partialTick) > ALPHA_CUTOFF)) set(fallback)
    }

    private fun visibleAlpha(bridge: BridgeParticle, p: Vector3d, partialTick: Float): Float =
        if (bridge.formulaPositionHidden() || !valid(p)) 0f else bridge.strandAlpha(partialTick, p.x, p.y, p.z)

    private class Scratch {
        val a = Vector3d()
        val b = Vector3d()
        val c = Vector3d()
        val d = Vector3d()
        val before = Vector3d()
        val after = Vector3d()
        val delta = Vector3d()
        private val incoming = Vector3d()
        private val outgoing = Vector3d()

        fun axis(
            before: Vector3d, center: Vector3d, after: Vector3d, cameraX: Double, cameraY: Double, cameraZ: Double,
            mitered: Boolean, out: Vector3d,
        ): Vector3d {
            val x = cameraX - center.x
            val y = cameraY - center.y
            val z = cameraZ - center.z
            if (!mitered) {
                tangent(before, center, after, delta)
                unit(cross(delta, x, y, z, out))
                return if (squared(out.x, out.y, out.z) > 0.0) out else basisSide(delta, out)
            }
            delta.set(center).sub(before)
            miterSide(delta, x, y, z, incoming)
            delta.set(after).sub(center)
            miterSide(delta, x, y, z, outgoing)
            if (zero(incoming)) return out.set(outgoing)
            if (zero(outgoing)) return out.set(incoming)
            unit(out.set(incoming).add(outgoing))
            if (zero(out)) return out.set(incoming)
            val dot = out.x * outgoing.x + out.y * outgoing.y + out.z * outgoing.z
            return out.mul(1.0 / maxOf(0.5, dot))
        }

        private fun miterSide(delta: Vector3d, x: Double, y: Double, z: Double, out: Vector3d) {
            if (squared(delta.x, delta.y, delta.z) < 1.0E-8) {
                out.zero()
            } else if (zero(unit(cross(delta, x, y, z, out))) && zero(basisSide(delta, out))) {
                unit(cross(delta, 0.0, 0.0, 1.0, out))
            }
        }

        private fun basisSide(tangent: Vector3d, out: Vector3d): Vector3d =
            unit(if (abs(tangent.y) < abs(tangent.x)) cross(tangent, 0.0, 1.0, 0.0, out)
            else cross(tangent, 1.0, 0.0, 0.0, out))
    }

    companion object {
        private const val ALPHA_CUTOFF = 0.001f
        private val scratch = ThreadLocal.withInitial(::Scratch)

        private fun valid(p: Vector3d) = ParticleOutput.position(p.x, p.y, p.z)
        private fun squared(x: Double, y: Double, z: Double) = x * x + y * y + z * z
        private fun zero(p: Vector3d) = p.x == 0.0 && p.y == 0.0 && p.z == 0.0

        private fun tangent(before: Vector3d, center: Vector3d, after: Vector3d, out: Vector3d): Vector3d {
            out.set(after).sub(before)
            return if (squared(out.x, out.y, out.z) < 1.0E-8) out.set(center).sub(before) else out
        }

        private fun unit(p: Vector3d): Vector3d {
            val length = sqrt(squared(p.x, p.y, p.z))
            return if (length < 1.0E-4) p.zero() else p.set(p.x / length, p.y / length, p.z / length)
        }

        private fun cross(p: Vector3d, x: Double, y: Double, z: Double, out: Vector3d): Vector3d =
            out.set(p.y * z - p.z * y, p.z * x - p.x * z, p.x * y - p.y * x)
    }
}
