package work.nekow.particledrawing.api.procedural

import work.nekow.particledrawing.api.Color
import work.nekow.particledrawing.api.ParticleLifeCurve
import work.nekow.particledrawing.api.ParticleVisual
import work.nekow.particledrawing.core.client.ClientParticleEngine
import work.nekow.particledrawing.core.client.ResolvedVisual
import work.nekow.particledrawing.math.Vec3
import java.util.UUID

fun interface ProceduralSampleFilter { fun accepts(sample: BindingSample): Boolean }

data class ProceduralRelease(
    val tick: Int,
    val inherit: Double,
    val lifetime: Int,
    val impulse: Vec3,
    val maxCount: Int,
) {
    init {
        require(tick >= 0 && inherit.isFinite() && lifetime > 0 && impulse.finite())
        require(maxCount in 0..ProceduralBinding.MAX_SAMPLES)
    }
}

class ProceduralFragmentStyle @JvmOverloads constructor(
    val scale: Float,
    val argb: Int,
    visual: ParticleVisual = ParticleVisual(),
    val lifeCurve: ParticleLifeCurve? = null,
) {
    init { require(scale.isFinite() && scale > 0f) }
    internal val visual = visual.copy()
}

class ProceduralAttachment internal constructor(
    internal val playback: ProceduralPlayback,
    internal val binding: ProceduralBinding,
) {
    internal data class Event(
        val id: String, val rule: ProceduralRelease, val style: ProceduralFragmentStyle, val pick: ProceduralSampleFilter,
    )

    internal val events = LinkedHashMap<String, Event>()
    val size get() = binding.size
    val attachedCount get() = binding.attachedCount

    fun forEach(age: Double, emit: (BindingSample, Vec3) -> Unit) = binding.forEach(age, emit)
    fun invalidFaces(age: Double): Set<Int> = binding.invalidFaces(age)

    fun detach(eventId: String, rule: ProceduralRelease, style: ProceduralFragmentStyle, pick: ProceduralSampleFilter) {
        ClientProceduralScenes.checkMutable()
        require(playback.active && rule.tick < playback.clip.durationTicks)
        require(eventId.isNotBlank() && eventId.length <= 128 && events.size < 128)
        require(events.putIfAbsent(eventId, Event(eventId, rule, style, pick)) == null) { "Release already scheduled: $eventId" }
    }
}

private const val MAX_WORLD_SAMPLES = 65_536
private const val MAX_NAMESPACE_SAMPLES = 32_768
private const val MAX_SCENE_SAMPLES = 16_384
private const val MAX_FRAGMENTS = 4_096
private const val MAX_NAMESPACE_FRAGMENTS = 2_048
private const val MAX_SCENE_FRAGMENTS = 1_024
private const val MAX_RELEASES_PER_TICK = 256
private val attachments = LinkedHashMap<ProceduralPlayback, MutableMap<String, ProceduralAttachment>>()
private val fragments = LinkedHashMap<ProceduralPlayback, MutableSet<UUID>>()
private var remainingReleases = MAX_RELEASES_PER_TICK

internal fun attachBinding(playback: ProceduralPlayback, id: String, binding: ProceduralBinding): ProceduralAttachment? {
    ClientProceduralScenes.checkMutable()
    require(playback.active && id.isNotBlank() && id.length <= 128)
    val existing = attachments[playback]
    require(existing?.containsKey(id) != true) { "Duplicate binding: $id" }
    require(attachments.values.none { group -> group.values.any { it.binding === binding } }) { "Binding already attached" }
    val count = binding.size
    val namespace = playback.clip.effect.namespace
    if (count + (existing?.values?.sumOf { it.size } ?: 0) > MAX_SCENE_SAMPLES ||
        count + attachments.values.sumOf { group -> group.values.sumOf { it.size } } > MAX_WORLD_SAMPLES ||
        count + attachments.entries.sumOf { (scene, group) ->
            if (scene.clip.effect.namespace == namespace) group.values.sumOf { it.size } else 0
        } > MAX_NAMESPACE_SAMPLES || (existing?.size ?: 0) >= 64) return null
    return ProceduralAttachment(playback, binding).also { attachments.getOrPut(playback, ::LinkedHashMap)[id] = it }
}

internal fun bindingEvents(playback: ProceduralPlayback, a: Double, b: Double): List<Pair<Int, () -> Unit>> =
    attachments[playback]?.values.orEmpty().flatMap { attachment ->
        attachment.events.values.filter { it.rule.tick > a && it.rule.tick <= b }.map { event ->
            val action = { playback.invokeSafely(event.id) { release(attachment, event) } }
            event.rule.tick to action
        }
    }

private fun release(attachment: ProceduralAttachment, event: ProceduralAttachment.Event) {
    val playback = attachment.playback
    val rule = event.rule
    val engine = ClientParticleEngine.instance() ?: return
    val namespace = playback.clip.effect.namespace
    val room = minOf(
        MAX_SCENE_FRAGMENTS - (fragments[playback]?.size ?: 0),
        MAX_FRAGMENTS - fragments.values.sumOf { it.size },
        MAX_NAMESPACE_FRAGMENTS - fragments.entries.sumOf { (scene, ids) -> if (scene.clip.effect.namespace == namespace) ids.size else 0 },
        remainingReleases,
        rule.maxCount,
    )
    if (room <= 0) return
    val options = event.style
    val resolved = ResolvedVisual.of(options.visual, options.scale)
    val color = options.argb
    val tint = Color.ofInt((color ushr 16) and 255, (color ushr 8) and 255, color and 255, color ushr 24)
    attachment.binding.release(
        event.id, rule.tick.toDouble(), if (rule.tick == 0) 0.0 else rule.inherit, rule.lifetime, rule.impulse,
        room, event.pick::accepts,
    ) { released ->
        if (!playback.active) return@release false
        val id = UUID.randomUUID()
        val p = released.position
        val velocity = released.velocity
        engine.spawnParticle(id, p.x, p.y, p.z, tint.r, tint.g, tint.b, tint.a, options.scale, rule.lifetime,
            null, options.visual.glowing, options.visual.lightLevel, resolved, options.lifeCurve)
        if (engine.positionOf(id) == null) return@release false
        engine.setVelocity(id, velocity.x, velocity.y, velocity.z)
        fragments.getOrPut(playback, ::LinkedHashSet).add(id)
        remainingReleases--
        true
    }
}

internal fun beginFragmentTick() {
    remainingReleases = MAX_RELEASES_PER_TICK
    val engine = ClientParticleEngine.instance() ?: return
    val iterator = fragments.values.iterator()
    while (iterator.hasNext()) {
        val ids = iterator.next()
        ids.removeIf { engine.positionOf(it) == null }
        if (ids.isEmpty()) iterator.remove()
    }
}

internal fun resetBindings(playback: ProceduralPlayback) {
    attachments[playback]?.values?.forEach { it.binding.reset() }
    clearFragments(playback)
}

internal fun finishBindings(playback: ProceduralPlayback, natural: Boolean) {
    attachments.remove(playback)?.values?.forEach { it.events.clear() }
    if (!natural) clearFragments(playback)
}

private fun clearFragments(playback: ProceduralPlayback) {
    fragments.remove(playback)?.let { ClientParticleEngine.instance()?.destroyParticles(it.toTypedArray()) }
}

internal fun clearFragments() {
    for (playback in fragments.keys.toList()) clearFragments(playback)
}
