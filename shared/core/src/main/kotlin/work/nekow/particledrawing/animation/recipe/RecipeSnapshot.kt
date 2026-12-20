package work.nekow.particledrawing.animation.recipe

import work.nekow.particledrawing.animation.script.Reg
import work.nekow.particledrawing.api.Color
import work.nekow.particledrawing.api.ParticleLifeCurve
import work.nekow.particledrawing.api.ParticleRecipe
import work.nekow.particledrawing.api.ParticleVisual
import work.nekow.particledrawing.i18n.requireLocalized
import work.nekow.particledrawing.i18n.translation
import work.nekow.particledrawing.math.Vec3
import work.nekow.particledrawing.render.RibbonHistory
import work.nekow.particledrawing.render.ParticleOutput

internal data class RecipeLook(val visual: ParticleVisual, val curve: ParticleLifeCurve?)

internal data class RecipeDecal(
    val position: Vec3, val normal: Vec3, val radius: Double, val wrap: Boolean, val liquid: Boolean = false,
)

internal data class RecipeParticleSample(
    val id: Long, val look: RecipeLook, val position: Vec3, val color: Color, val scale: Float,
    val age: Int, val lifetime: Int, val glowing: Boolean, val light: Int, val decal: RecipeDecal?,
    val history: List<Vec3> = emptyList(),
    val trailAge: Int = -1,
)

internal data class RecipeSnapshot(val tick: Long, val particles: List<RecipeParticleSample>)

/** 保留仍在播放的主粒子、事件子粒子与刻级尾迹。快照可在本刻任意时机读取。 */
internal class SyncedRecipe(recipe: ParticleRecipe, burst: Boolean, world: ParticleWorld) {
    val runtime = RecipeRuntime(recipe, burst, world = world)
    private val children = RecipeChildren(world)
    private val orbit = DoubleArray(3)
    private val members = linkedMapOf<RecipeRuntime.Particle, Member>()
    private val detached = linkedMapOf<Long, Detached>()
    private var nextId = 0L
    val finished get() = runtime.finished && children.active.isEmpty() && detached.isEmpty()

    private class Member(
        val id: Long, val look: RecipeLook, val decal: RecipeDecal?, val history: RibbonHistory?,
        var position: Vec3, var invalidPosition: Boolean = false,
    )

    private class Detached(val sample: RecipeParticleSample, val history: RibbonHistory, val tick: Long)

    init { validate(recipe) }

    fun tick(anchor: RecipeFrame?) {
        runtime.tickInFrame(anchor, MAX_PARENT, orbit)
        detached.values.removeIf { runtime.ticks - it.tick >= it.sample.look.visual.trailStyle.lingerTicks }
        children.tick(runtime.events, MAX_CHILDREN, MAX_CHILDREN)
        updateMembers(runtime)
        for (child in children.active) updateMembers(child)
        children.prune()
    }

    fun edit(predicate: String, changes: Map<String, String>, remove: Boolean) {
        runtime.edit(predicate, changes, remove)
        for (dead in runtime.removedParticles) members.remove(dead)
    }

    private fun updateMembers(source: RecipeRuntime) {
        for (dead in source.removedParticles) {
            val member = members.remove(dead) ?: continue
            val history = member.history
            if (!member.invalidPosition && history?.hasPath() == true && member.look.visual.trailStyle.lingerTicks > 0) {
                if (detached.size == MAX_DETACHED) detached.remove(detached.keys.first())
                detached[member.id] = Detached(sample(dead, member, hidden = false), history, runtime.ticks)
            }
        }
        val hidden = source.recipe.follow && source.frame == null
        val look = RecipeLook(source.recipe.visual, source.recipe.lifeCurve)
        for (particle in source.particles) {
            val member = members[particle]
            if (hidden && member?.invalidPosition != false) continue
            val position = if (hidden) checkNotNull(member).position else source.frameOf(particle).position(particle.x, particle.y, particle.z)
            val validPosition = ParticleOutput.position(position)
            if (member == null) {
                val event = particle.event
                val decal = event?.takeIf { it.decalRadius > 0.0 }?.let {
                    RecipeDecal(it.position, it.normal, it.decalRadius, it.wrapDecal, it.liquid)
                }
                val initial = if (validPosition) position else Vec3.ZERO
                val history = look.visual.trailTicks.takeIf { it > 0 }?.let { RibbonHistory(it, initial) }
                members[particle] = Member(nextId++, look, decal, history, initial, invalidPosition = !validPosition)
            } else if (validPosition) {
                member.position = position
                if (member.invalidPosition) member.history?.reset(position) else member.history?.record(position)
                member.invalidPosition = false
            } else {
                member.invalidPosition = true
            }
        }
    }

    fun snapshot(includeHistory: Boolean): RecipeSnapshot {
        val hidden = runtime.recipe.follow && runtime.frame == null
        val samples = ArrayList<RecipeParticleSample>(members.size + detached.size)
        for ((particle, member) in members) {
            if (!particle.alive || member.invalidPosition) continue
            val row = sample(particle, member, hidden && particle.event == null)
            samples += if (includeHistory) row.copy(history = member.history?.oldestFirst().orEmpty()) else row
        }
        for (tail in detached.values) {
            samples += tail.sample.copy(light = 0, history = if (includeHistory) tail.history.oldestFirst() else emptyList(),
                trailAge = (runtime.ticks - tail.tick).toInt())
        }
        return RecipeSnapshot(runtime.ticks, samples)
    }

    private fun sample(particle: RecipeRuntime.Particle, member: Member, hidden: Boolean): RecipeParticleSample {
        val r = particle.regs
        val alpha = if (hidden) 0f else r[Reg.A].toFloat()
        val age = if (particle.lifetime > 0) minOf(particle.age, particle.lifetime - 1) else particle.age
        return RecipeParticleSample(
            member.id, member.look, member.position, Color.of(r[Reg.R].toFloat(), r[Reg.G].toFloat(), r[Reg.B].toFloat(), alpha),
            r[Reg.SC].toFloat(), age, particle.lifetime, r[Reg.GLOW] != 0.0, r[Reg.LIGHT].toInt(), member.decal,
        )
    }

    /** 服务端投递首帧时按需读取。历史仍归当前模拟线程所有。 */
    fun activeTrails(): Map<Long, RibbonHistory> = buildMap {
        for ((particle, member) in members) {
            if (particle.alive && !member.invalidPosition && member.history != null) put(member.id, member.history)
        }
        for ((id, tail) in detached) put(id, tail.history)
    }

    companion object {
        /** 同步模式的逐帧状态行上限。首帧含完整尾迹，单包预算约 192 KB，不能随意放大。 */
        const val MAX_SOURCES = 8192
        const val MAX_PARENT = 256
        // 一次事件的全部子样本必须能放进单刻预算。
        const val MAX_CHILDREN = work.nekow.particledrawing.api.RecipeEmission.MAX_CHILD_SEEDS
        const val MAX_DETACHED = 256
        const val MAX_PARTICLES = MAX_PARENT + MAX_CHILDREN + MAX_DETACHED

        fun validate(recipe: ParticleRecipe) {
            requireLocalized(recipe.maxAlive <= MAX_PARENT && recipe.rate <= MAX_PARENT) {
                translation("error.recipe.synced_limit", MAX_PARENT)
            }
            requireLocalized(recipe.phases?.frame.isNullOrEmpty() && recipe.emissions.all { it.child.phases?.frame.isNullOrEmpty() }) {
                translation("error.recipe.synced_frame")
            }
            requireLocalized(recipe.subEmit == null) { translation("error.recipe.synced_subemit") }
            requireLocalized(recipe.simulationRange == 0.0) { translation("error.recipe.synced_range") }
        }
    }
}
