package work.nekow.particledrawing.api.procedural

import work.nekow.particledrawing.api.ParticleMeshSampler
import work.nekow.particledrawing.api.ParticleMeshUv
import work.nekow.particledrawing.api.ParticleTriangle
import work.nekow.particledrawing.api.ParticleTriangleProvider
import work.nekow.particledrawing.math.Vec3
import java.util.SplittableRandom

/** Pure world-space transform for a normalized surface sample. */
fun interface SurfacePose {
    fun at(tick: Double, u: Double, v: Double): Vec3
}

/** Pure world-space position of a stable vertex ID. Null marks an unavailable vertex. */
fun interface MeshPose {
    fun at(tick: Double, vertexId: Int): Vec3?
}

/** Fixed topology, with persistent face and vertex IDs. */
data class BoundTriangle(val id: Int, val a: Int, val b: Int, val c: Int)

/** Mesh weights are [u] at B, [v] at C, and 1 - [u] - [v] at A. */
data class BindingSample(val id: Long, val u: Double, val v: Double, val triangle: BoundTriangle? = null)

data class ReleasedSample(val sample: BindingSample, val position: Vec3, val velocity: Vec3, val lifetime: Int)

/** Client-thread state for samples whose identity stays fixed while the surface deforms. */
class ProceduralBinding private constructor(
    private val samples: List<BindingSample>,
    private val surface: SurfacePose?,
    private val mesh: MeshPose?,
) {
    private val attached = BooleanArray(samples.size) { true }
    private val events = HashSet<String>()
    private var releasing = false
    val size: Int get() = samples.size
    var attachedCount: Int = size
        private set

    /** Visits attached samples in stable ID order. Unavailable positions are skipped. */
    fun forEach(tick: Double, emit: (BindingSample, Vec3) -> Unit) {
        require(tick.isFinite()) { "Binding time must be finite" }
        val frame = PoseFrame(tick)
        samples.forEachIndexed { index, sample ->
            if (attached[index]) frame.position(sample)?.let { emit(sample, it) }
        }
    }

    /** Attached faces with missing vertices at this tick. Rebuild the binding to change topology. */
    fun invalidFaces(tick: Double): Set<Int> {
        require(tick.isFinite()) { "Binding time must be finite" }
        if (mesh == null) return emptySet()
        val frame = PoseFrame(tick)
        val invalid = mutableSetOf<Int>()
        samples.forEachIndexed { index, sample ->
            if (attached[index] && frame.position(sample) == null) invalid += checkNotNull(sample.triangle).id
        }
        return invalid
    }

    /**
     * Consumes an event ID and offers its first [maxCount] available matches to [spawn].
     * Failed spawns stay attached. Missing historical poses omit inheritance. Provide
     * zero [inherit] when the world transform jumps or the previous pose lies outside the clip.
     */
    fun release(
        eventId: String,
        tick: Double,
        inherit: Double,
        lifetime: Int,
        impulse: Vec3,
        maxCount: Int,
        pick: (BindingSample) -> Boolean,
        spawn: (ReleasedSample) -> Boolean,
    ): Int {
        check(!releasing) { "A binding release is already in progress" }
        require(eventId.isNotBlank() && eventId.length <= 256) { "Invalid release event ID" }
        require(tick.isFinite() && inherit.isFinite() && impulse.finite()) { "Invalid release motion" }
        require(lifetime > 0 && maxCount in 0..MAX_SAMPLES) { "Invalid release lifetime or sample count" }
        if (eventId in events) return 0
        check(events.size < MAX_EVENTS) { "Binding release event limit exceeded" }
        events += eventId
        if (maxCount == 0) return 0

        val current = PoseFrame(tick)
        val previous = PoseFrame(tick - 1.0)
        var offered = 0
        var released = 0
        releasing = true
        try {
            for ((index, sample) in samples.withIndex()) {
                if (offered >= maxCount) break
                if (!attached[index] || !pick(sample)) continue
                val position = current.position(sample) ?: continue
                val motion = if (inherit != 0.0) previous.position(sample)?.let { position.subtract(it).scale(inherit) } else null
                val velocity = motion?.add(impulse)?.takeIf { it.finite() } ?: impulse
                offered++
                if (spawn(ReleasedSample(sample, position, velocity, lifetime))) {
                    attached[index] = false
                    attachedCount--
                    released++
                }
            }
        } finally {
            releasing = false
        }
        return released
    }

    /** Restores the initial attachments while preserving the IDs of consumed events. */
    fun reset() {
        check(!releasing) { "Cannot reset during a binding release" }
        attached.fill(true)
        attachedCount = size
    }

    private inner class PoseFrame(private val tick: Double) {
        private val vertices by lazy { HashMap<Int, Vec3?>() }

        fun position(sample: BindingSample): Vec3? {
            val triangle = sample.triangle
            if (triangle == null) return checkNotNull(surface).at(tick, sample.u, sample.v).takeIf { it.finite() }
            val a = vertex(triangle.a) ?: return null
            val b = vertex(triangle.b) ?: return null
            val c = vertex(triangle.c) ?: return null
            return a.scale(1.0 - sample.u - sample.v).add(b.scale(sample.u)).add(c.scale(sample.v))
                .takeIf { it.finite() }
        }

        private fun vertex(id: Int): Vec3? {
            if (id !in vertices) vertices[id] = checkNotNull(mesh).at(tick, id)?.takeIf { it.finite() }
            return vertices[id]
        }
    }

    companion object {
        const val MAX_SAMPLES = 16_384
        const val MAX_EVENTS = 4_096
        private val weights = Triple(ParticleMeshUv(0.0, 0.0), ParticleMeshUv(1.0, 0.0), ParticleMeshUv(0.0, 1.0))

        @JvmStatic
        fun surface(count: Int, seed: Long, pose: SurfacePose): ProceduralBinding {
            require(count in 1..MAX_SAMPLES) { "Invalid binding sample count" }
            val random = SplittableRandom(seed)
            return ProceduralBinding(List(count) { BindingSample(it.toLong(), random.nextDouble(), random.nextDouble()) }, pose, null)
        }

        /**
         * Uses face area at [referenceTick] to select sample IDs once. Subsequent evaluation uses
         * the stored face and barycentric weights regardless of current area or camera position.
         */
        @JvmStatic
        @JvmOverloads
        fun mesh(
            triangles: List<BoundTriangle>, count: Int, seed: Long, pose: MeshPose, referenceTick: Double = 0.0,
        ): ProceduralBinding {
            require(count in 1..MAX_SAMPLES) { "Invalid binding sample count" }
            require(triangles.size in 1..MAX_SAMPLES) { "Invalid binding triangle count" }
            require(referenceTick.isFinite()) { "Binding time must be finite" }
            val topology = triangles.sortedBy { it.id }
            require(topology.zipWithNext().none { (a, b) -> a.id == b.id }) { "Duplicate binding face ID" }
            val vertices = HashMap<Int, Vec3>()
            fun position(id: Int): Vec3 = vertices.getOrPut(id) {
                requireNotNull(pose.at(referenceTick, id)?.takeIf { it.finite() }) { "Missing binding vertex $id at the reference tick" }
            }
            val reference = topology.map { face ->
                ParticleTriangle(position(face.a), position(face.b), position(face.c), uv = weights)
            }
            val points = ParticleMeshSampler.points(ParticleTriangleProvider { reference }, count, seed.hashCode())
            val samples = points.mapIndexed { index, point ->
                val coordinates = checkNotNull(point.uv)
                BindingSample(index.toLong(), coordinates.u, coordinates.v, topology[point.face])
            }
            return ProceduralBinding(samples, null, pose)
        }

        private fun Vec3.finite(): Boolean = x.isFinite() && y.isFinite() && z.isFinite()
    }
}
