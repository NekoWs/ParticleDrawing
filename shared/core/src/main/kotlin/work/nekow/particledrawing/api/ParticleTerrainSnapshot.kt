package work.nekow.particledrawing.api

import work.nekow.particledrawing.math.Vec3
import kotlin.math.ceil
import kotlin.math.cos
import kotlin.math.floor
import kotlin.math.sin

/** A height relative to the capture origin. Discard the result when [complete] is false. */
data class ParticleFloorHit(val y: Double, val complete: Boolean, val hasSurface: Boolean)

/** World-space horizontal bounds and top height of one collision box. */
data class ParticleTerrainTop(
    val minX: Double,
    val minZ: Double,
    val maxX: Double,
    val maxZ: Double,
    val y: Double,
) {
    init {
        require(minX.isFinite() && minZ.isFinite() && maxX.isFinite() && maxZ.isFinite() && y.isFinite())
        require(minX < maxX && minZ < maxZ)
    }
}

/** Supplies collision boxes by source block column. Null marks a column with unavailable data. */
fun interface ParticleTerrainColumns {
    fun read(x: Int, z: Int): List<ParticleTerrainTop>?
}

/** Immutable collision surfaces for placing visuals from above. Queries never read the world. */
class ParticleTerrainSnapshot private constructor(
    val origin: Vec3,
    val reach: Int,
    yaw: Double,
    private val baseX: Int,
    private val baseZ: Int,
    private val columns: Array<Array<ParticleTerrainTop>?>,
) {
    private val cosine = cos(yaw)
    private val sine = sin(yaw)
    private val side = reach * 2 + 5

    /** Highest box intersecting the disk, clamped to at least zero relative to [origin]. */
    fun peak(radius: Double): ParticleFloorHit {
        require(radius.isFinite() && radius in 0.0..MAX_REACH.toDouble()) { "Invalid terrain radius" }
        return query(origin.x, origin.z, radius, 0.0, 0.0, disk = true)
    }

    /**
     * Highest top under the world-aligned horizontal footprint centered at yaw-transformed [local].
     * The outer [feather] band smoothly raises the result from [bottom] toward nearby higher tops.
     */
    @JvmOverloads
    fun floorAt(local: Vec3, halfWidth: Double, bottom: Double, feather: Double = 0.0): ParticleFloorHit {
        require(local.x.isFinite() && local.z.isFinite() && bottom.isFinite()) { "Invalid terrain sample" }
        require(halfWidth.isFinite() && halfWidth >= 0.0 && feather.isFinite() && feather >= 0.0 &&
            halfWidth + feather <= MAX_REACH) { "Invalid terrain footprint" }
        val x = origin.x + local.x * cosine + local.z * sine
        val z = origin.z - local.x * sine + local.z * cosine
        return query(x, z, halfWidth, bottom, feather, disk = false)
    }

    private fun query(x: Double, z: Double, radius: Double, bottom: Double, feather: Double, disk: Boolean): ParticleFloorHit {
        val extent = radius + feather
        if (x - extent < baseX || x + extent > baseX + reach * 2 + 1 ||
            z - extent < baseZ || z + extent > baseZ + reach * 2 + 1 || !x.isFinite() || !z.isFinite()) {
            return ParticleFloorHit(bottom, complete = false, hasSurface = false)
        }

        // Include source columns for shapes protruding by up to one block in either direction.
        val firstX = ceil(x - extent).toInt() - 2
        val firstZ = ceil(z - extent).toInt() - 2
        val lastX = floor(x + extent).toInt() + 1
        val lastZ = floor(z + extent).toInt() + 1
        var highest = bottom
        var hasSurface = false
        for (cx in firstX..lastX) {
            for (cz in firstZ..lastZ) {
                if (disk && !intersectsDisk(x, z, radius, cx - 1.0, cz - 1.0, cx + 2.0, cz + 2.0)) continue
                val column = columns[(cx - baseX + 2) * side + cz - baseZ + 2]
                    ?: return ParticleFloorHit(bottom, complete = false, hasSurface = false)
                for (box in column) {
                    val top = box.y - origin.y
                    if (hasSurface && top <= highest) break
                    if (disk) {
                        if (!intersectsDisk(x, z, radius, box.minX, box.minZ, box.maxX, box.maxZ)) continue
                        hasSurface = true
                        highest = maxOf(highest, top)
                        break
                    }
                    val gap = maxOf(box.minX - x, x - box.maxX, box.minZ - z, z - box.maxZ)
                    if (gap <= radius) {
                        hasSurface = true
                        highest = maxOf(highest, top)
                        break
                    }
                    if (gap < extent) {
                        hasSurface = true
                        if (top > bottom) {
                            val t = (extent - gap) / feather
                            val weight = t * t * (3.0 - 2.0 * t)
                            highest = maxOf(highest, bottom * (1.0 - weight) + top * weight)
                        }
                    }
                }
            }
        }
        return ParticleFloorHit(highest, complete = true, hasSurface)
    }

    private fun intersectsDisk(x: Double, z: Double, radius: Double, minX: Double, minZ: Double, maxX: Double, maxZ: Double): Boolean {
        val dx = maxOf(minX - x, x - maxX, 0.0)
        val dz = maxOf(minZ - z, z - maxZ, 0.0)
        return dx * dx + dz * dz <= radius * radius
    }

    companion object {
        const val MAX_REACH = 32
        const val MAX_BOXES = 262_144

        /**
         * Copies the supplied surfaces. [reach] is a square radius in columns around the origin block.
         * The reader is also called for a two-column border to cover protruding boxes
         * that touch the query boundary.
         */
        @JvmStatic
        fun capture(origin: Vec3, yaw: Double, reach: Int, source: ParticleTerrainColumns): ParticleTerrainSnapshot {
            require(reach in 0..MAX_REACH && yaw.isFinite()) { "Invalid terrain capture range" }
            val coordinateLimit = Int.MAX_VALUE.toDouble() - MAX_REACH - 4
            require(origin.x in -coordinateLimit..coordinateLimit &&
                origin.y in -coordinateLimit..coordinateLimit &&
                origin.z in -coordinateLimit..coordinateLimit) { "Invalid terrain origin" }
            val baseX = floor(origin.x).toInt() - reach
            val baseZ = floor(origin.z).toInt() - reach
            val side = reach * 2 + 5
            var total = 0
            val columns = Array<Array<ParticleTerrainTop>?>(side * side) { i ->
                val x = baseX - 2 + i / side
                val z = baseZ - 2 + i % side
                source.read(x, z)?.let { boxes ->
                    require(boxes.size <= MAX_BOXES - total) { "Terrain capture exceeds $MAX_BOXES boxes" }
                    total += boxes.size
                    require(boxes.all { box ->
                        box.minX >= x - 1.0 && box.maxX <= x + 2.0 &&
                            box.minZ >= z - 1.0 && box.maxZ <= z + 2.0 &&
                            (box.y - origin.y).isFinite()
                    }) { "Invalid terrain collision box extent" }
                    boxes.toTypedArray().apply { sortByDescending(ParticleTerrainTop::y) }
                }
            }
            return ParticleTerrainSnapshot(origin, reach, yaw, baseX, baseZ, columns)
        }
    }
}
