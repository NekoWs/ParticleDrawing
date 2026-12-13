package work.nekow.particledrawing.api.procedural

import work.nekow.particledrawing.api.ParticleSceneMaterial
import work.nekow.particledrawing.math.ResourceId
import work.nekow.particledrawing.math.Vec3

enum class ProceduralPass { OPAQUE, ALPHA, ADDITIVE }
enum class ProceduralGridPlane { VIEW, LOCAL_XZ }
enum class ProceduralPriority { BODY, OUTLINE, DETAIL }

data class ProceduralGrid @JvmOverloads constructor(
    val pitch: Double,
    val diameterRatio: Double,
    val plane: ProceduralGridPlane = ProceduralGridPlane.VIEW,
    val jitterCells: Double = 0.0,
    val keepThinLines: Boolean = true,
) {
    init {
        require(pitch.isFinite() && pitch >= 1e-4 && pitch <= 1e6)
        require(diameterRatio in 0.001..8.0)
        require(jitterCells in 0.0..0.5)
    }
}

data class ProceduralStyle @JvmOverloads constructor(
    val grid: ProceduralGrid? = null,
    val pass: ProceduralPass = ProceduralPass.OPAQUE,
    val depthWrite: Boolean = pass == ProceduralPass.OPAQUE,
    val fullBright: Boolean = true,
    val doubleSided: Boolean = true,
    val material: ParticleSceneMaterial = ParticleSceneMaterial.NONE,
    val materialKey: ProceduralMaterialKey? = null,
) {
    init { require(pass != ProceduralPass.ADDITIVE || !depthWrite) }
}

data class ProceduralMaterialKey(val id: ResourceId)

/** Per-instance ceilings. The client also applies shared world and namespace ceilings. */
data class ProceduralLimits @JvmOverloads constructor(
    val layers: Int = 32,
    val points: Int = 12_000,
    val vertices: Int = 84_000,
    val triangles: Int = 24_000,
    val gridCandidates: Int = 240_000,
    /** Estimated retained vertex capacity plus the current layer's working memory. */
    val temporaryBytes: Int = 10 * 1024 * 1024,
) {
    init {
        require(layers >= 0 && points >= 0 && vertices >= 0 && triangles >= 0 && gridCandidates >= 0 && temporaryBytes >= 0)
    }

    internal fun capped(other: ProceduralLimits) = ProceduralLimits(
        minOf(layers, other.layers), minOf(points, other.points), minOf(vertices, other.vertices),
        minOf(triangles, other.triangles), minOf(gridCandidates, other.gridCandidates),
        minOf(temporaryBytes, other.temporaryBytes),
    )

    companion object {
        @JvmField val DEFAULT = ProceduralLimits()
        internal val MAX_VIEW = ProceduralLimits(256, 64_000, 400_000, 100_000, 1_200_000, 64 * 1024 * 1024)
        internal val MAX_NAMESPACE = ProceduralLimits(128, 32_000, 220_000, 55_000, 650_000, 32 * 1024 * 1024)
    }
}

/** Optional ceilings local to a layer. Direct points do not count toward [maxGridPoints]. */
data class ProceduralLayerLimits @JvmOverloads constructor(
    val maxGridPoints: Int = Int.MAX_VALUE,
    val limits: ProceduralLimits? = null,
) {
    init { require(maxGridPoints >= 0) }

    companion object { @JvmField val DEFAULT = ProceduralLayerLimits() }
}

/** Remaining capacity at the end of a view, including its still-retained vertex arrays. */
data class ProceduralBudgetSnapshot(val view: Long, val remaining: ProceduralLimits, val retainedVertexBytes: Int)

/** Estimated workspace peak and the backing vertex array held for subsequent upload. */
data class ProceduralLayerMemory(val scratchPeakBytes: Int, val retainedVertexBytes: Int)

/** A fixed pitch multiplier, or distance bands with hysteresis per playback. */
data class ProceduralQuality @JvmOverloads constructor(
    val pitchMultiplier: Double = 1.0,
    val lodDistance: Double? = null,
    val hysteresis: Double = 0.15,
) {
    init {
        require(pitchMultiplier in 1.0..16.0)
        require(lodDistance == null || lodDistance.isFinite() && lodDistance > 0.0)
        require(hysteresis in 0.0..0.45)
    }

    companion object { @JvmField val FIXED = ProceduralQuality() }
}

data class ProceduralCamera(val position: Vec3, val right: Vec3, val up: Vec3) {
    init { require(position.finite() && right.finite() && up.finite() && right.cross(up).lengthSqr() > 1e-12) }
}

fun interface ProceduralFrameDraw { fun draw(frame: ProceduralFrame) }
fun interface ProceduralCanvasDraw { fun draw(canvas: ProceduralCanvas) }
fun interface ProceduralSurface { fun at(u: Double, v: Double): Vec3 }
fun interface ProceduralSurfaceColor { fun argb(u: Double, v: Double): Int }
fun interface ProceduralPathValue { fun at(progress: Double): Double }
fun interface ProceduralPathColor { fun argb(progress: Double): Int }

interface ProceduralFrame {
    val age: Double
    val seed: Long
    val cameraWorld: Vec3
    val cameraLocal: Vec3
    val lod: Int
    /** Grid pitch multiplier after quality settings and distance LOD. */
    val qualityScale: Double get() = (1 shl lod).toDouble()

    fun local(translation: Vec3, draw: ProceduralFrameDraw) =
        local(translation, 0.0, 0.0, UNIT_SCALE, draw)

    fun local(translation: Vec3, yaw: Double, pitch: Double, scale: Vec3, draw: ProceduralFrameDraw)

    fun layer(id: String, style: ProceduralStyle, draw: ProceduralCanvasDraw) =
        layer(id, style, ProceduralPriority.BODY, draw)

    fun layer(id: String, style: ProceduralStyle, priority: ProceduralPriority, draw: ProceduralCanvasDraw)

    fun layer(id: String, style: ProceduralStyle, limits: ProceduralLayerLimits, draw: ProceduralCanvasDraw) =
        layer(id, style, ProceduralPriority.BODY, limits, draw)

    fun layer(
        id: String, style: ProceduralStyle, priority: ProceduralPriority, limits: ProceduralLayerLimits, draw: ProceduralCanvasDraw,
    ) {
        require(limits == ProceduralLayerLimits.DEFAULT) { "This frame does not support layer limits" }
        layer(id, style, priority, draw)
    }
}

interface ProceduralCanvas {
    /** Current layer allowance. A queued mesh is sampled after this callback returns. */
    fun remainingBudget(): ProceduralLimits? = null

    /** A camera-facing square with a world-space diameter. */
    fun point(x: Double, y: Double, z: Double, diameter: Double, argb: Int)
    fun triangle(a: Vec3, b: Vec3, c: Vec3, ca: Int, cb: Int, cc: Int)

    fun quad(a: Vec3, b: Vec3, c: Vec3, d: Vec3, argb: Int) = quad(a, b, c, d, argb, argb, argb, argb)
    fun quad(a: Vec3, b: Vec3, c: Vec3, d: Vec3, ca: Int, cb: Int, cc: Int, cd: Int)

    fun line(a: Vec3, b: Vec3, width: Double, argb: Int) = line(a, b, width, argb, width, argb)
    fun line(a: Vec3, b: Vec3, width: Double, start: Int, endWidth: Double, end: Int)
    fun surface(uSteps: Int, vSteps: Int, at: ProceduralSurface, color: ProceduralSurfaceColor)

    fun ribbon(
        path: ProceduralPath, maxGap: Double, limit: Int, reveal: Double,
        width: ProceduralPathValue, twistRad: ProceduralPathValue, color: ProceduralPathColor,
    ): PathSampling

    fun pathPoints(
        path: ProceduralPath, spacing: Double, limit: Int, reveal: Double,
        diameter: ProceduralPathValue, color: ProceduralPathColor,
    ): PathSampling
}

enum class ProceduralLimit { LAYERS, POINTS, VERTICES, TRIANGLES, GRID_CANDIDATES, PATH, TEMPORARY_BYTES, INVALID_GEOMETRY, CALLBACK, MATERIAL, GRID_POINTS }

data class ProceduralFrameStats(
    val view: Long,
    val lod: Int,
    val triangles: Int,
    val gridCandidates: Int,
    val gridPoints: Int,
    val directPoints: Int,
    val vertices: Int,
    val batches: Int,
    val samplingNanos: Long,
    val uploadBytes: Int,
    val temporaryBytes: Int,
    val limits: Set<ProceduralLimit>,
)

internal val UNIT_SCALE = Vec3(1.0, 1.0, 1.0)
internal fun Vec3.finite() = x.isFinite() && y.isFinite() && z.isFinite()

/** Affine basis in world units. The vectors include the accumulated parent scale. */
internal class ProceduralTransform(val origin: Vec3, val x: Vec3, val y: Vec3, val z: Vec3) {
    fun position(p: Vec3) = Vec3(worldX(p.x, p.y, p.z), worldY(p.x, p.y, p.z), worldZ(p.x, p.y, p.z))
    fun worldX(a: Double, b: Double, c: Double) = origin.x + x.x * a + y.x * b + z.x * c
    fun worldY(a: Double, b: Double, c: Double) = origin.y + x.y * a + y.y * b + z.y * c
    fun worldZ(a: Double, b: Double, c: Double) = origin.z + x.z * a + y.z * b + z.z * c

    fun local(world: Vec3): Vec3 {
        val p = world.subtract(origin)
        val det = x.dot(y.cross(z))
        if (kotlin.math.abs(det) < 1e-20) return Vec3.ZERO
        return Vec3(p.dot(y.cross(z)) / det, p.dot(z.cross(x)) / det, p.dot(x.cross(y)) / det)
    }

    fun child(translation: Vec3, yaw: Double, pitch: Double, scale: Vec3): ProceduralTransform {
        require(translation.finite() && scale.finite() && yaw.isFinite() && pitch.isFinite())
        val cosY = kotlin.math.cos(yaw)
        val sinY = kotlin.math.sin(yaw)
        val cosX = kotlin.math.cos(pitch)
        val sinX = kotlin.math.sin(pitch)
        return ProceduralTransform(
            position(translation),
            direction(cosY, 0.0, -sinY).scale(scale.x),
            direction(sinY * sinX, cosX, cosY * sinX).scale(scale.y),
            direction(sinY * cosX, -sinX, cosY * cosX).scale(scale.z),
        ).also { require(it.origin.finite() && it.x.finite() && it.y.finite() && it.z.finite()) }
    }

    private fun direction(a: Double, b: Double, c: Double) =
        Vec3(x.x * a + y.x * b + z.x * c, x.y * a + y.y * b + z.y * c, x.z * a + y.z * b + z.z * c)

    companion object {
        fun at(origin: Vec3) = ProceduralTransform(origin, Vec3(1.0, 0.0, 0.0), Vec3(0.0, 1.0, 0.0), Vec3(0.0, 0.0, 1.0))
    }
}
