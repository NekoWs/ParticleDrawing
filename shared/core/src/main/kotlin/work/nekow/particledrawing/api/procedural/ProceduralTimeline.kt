package work.nekow.particledrawing.api.procedural

import work.nekow.particledrawing.math.ResourceId
import work.nekow.particledrawing.math.Vec3

data class ProceduralCue(val name: String, val tick: Int)

class ProceduralClip @JvmOverloads constructor(
    val effect: ResourceId,
    val instance: String,
    val origin: Vec3,
    val seed: Long,
    val durationTicks: Int,
    val startGameTick: Long,
    cues: List<ProceduralCue> = emptyList(),
) {
    val cues: List<ProceduralCue>

    init {
        require(origin.finite() && instance.isNotBlank() && instance.length <= 128)
        require(durationTicks > 0)
        require(cues.size <= 256 && cues.all { it.name.isNotBlank() && it.name.length <= 128 && it.tick in 0 until durationTicks })
        require(cues.map { it.name }.toSet().size == cues.size)
        this.cues = java.util.Collections.unmodifiableList(cues.sortedBy { it.tick })
    }
}

fun interface ProceduralCueAction { fun run(tick: Int) }
fun interface ProceduralStopAction { fun stop() }

enum class ProceduralPlayRejection { NO_CLIENT_WORLD, UNSUPPORTED_BACKEND, EXPIRED, WORLD_LIMIT, NAMESPACE_LIMIT }

data class ProceduralCapabilities(
    val passes: Set<ProceduralPass>,
    val orderedAlpha: Boolean,
    val depthWrite: Boolean,
    val environmentalLighting: Boolean,
    val materialFields: Set<String>,
    val maxViewVertices: Int,
)

internal class ProceduralClock(private val start: Long, initialGameTick: Long) {
    private var gameTick = initialGameTick
    private var position = tickDelta(gameTick, start)
    private var skippedThrough = if (position > 0.0) position else Double.NEGATIVE_INFINITY
    private var rate = 1.0
    private var freezeAt: Double? = null

    val speed get() = rate
    val paused get() = freezeAt != null

    fun frame(gameTick: Long, partialTick: Float): Double {
        val extrapolation = tickDelta(gameTick, this.gameTick).coerceAtLeast(0.0)
        val partial = if (partialTick.isFinite()) partialTick.coerceIn(0f, 1f) else 0f
        return freezeAt ?: (position + (extrapolation + partial) * rate)
    }

    fun advance(now: Long, fire: (Double, Double) -> Unit) {
        val elapsed = tickDelta(now, gameTick)
        if (elapsed <= 0.0) {
            if (elapsed < 0.0) gameTick = now
            return
        }
        gameTick = now
        if (paused) return
        position += elapsed * rate
        if (position >= 0.0 && position > skippedThrough) {
            val previous = skippedThrough
            skippedThrough = position
            fire(previous, skippedThrough)
        }
    }

    fun pause() {
        if (!paused) freezeAt = position
    }

    fun resume() {
        val frozen = freezeAt ?: return
        position = frozen
        freezeAt = null
    }

    fun seek(age: Double) {
        require(age.isFinite() && age >= 0.0)
        position = age
        if (paused) freezeAt = age
        skippedThrough = maxOf(skippedThrough, age)
    }

    fun speed(factor: Double) {
        require(factor.isFinite() && factor > 0.0 && factor <= 1e6)
        rate = factor
    }

    fun age() = freezeAt ?: position

    companion object {
        fun tickDelta(a: Long, b: Long): Double =
            if ((a xor b) >= 0) (a - b).toDouble() else a.toDouble() - b.toDouble()
    }
}
