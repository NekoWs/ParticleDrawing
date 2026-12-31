package frozen

import net.minecraft.world.level.Level
import net.minecraft.server.level.ServerLevel
import work.nekow.particledrawing.animation.recipe.RecipeSegmentImpulse
import work.nekow.particledrawing.api.*
import work.nekow.particledrawing.math.Vec3

fun impulse(): RecipeSegmentImpulse {
    val kick = RecipeSegmentImpulse(Vec3.ZERO, Vec3(1.0,0.0,0.0), 2.0, 0.0, 0.5, 0.75, 0.1)
    val (a, b, r, i, s, j, q) = kick.copy()
    check(kick == RecipeSegmentImpulse(a, b, r, i, s, j, q))
    check(kick.copy(radial = 0.3).radial == 0.3)
    return kick
}

fun local(level: Level, r: ParticleRecipe, at: RecipeAnchor): ClientSourceHandle {
    val h = ClientSources.startInstanced(level, r, at)
    ClientSources.impulse(level, listOf(h,h), impulse())
    return h.impulse(impulse())
}

fun shared(level: ServerLevel, r: ParticleRecipe, at: RecipeAnchor): ParticleSourceHandle {
    val h = ParticleSources.startInstanced(level, r, at)
    ParticleSources.impulse(level, listOf(h,h), impulse())
    return h.impulse(impulse())
}

fun exit(g: ParticleGroup, duration: Time): ParticleGroup = g.pulse(1.2f, 5).shrinkAndRemove(duration)
