package work.nekow.particledrawing.clienttest

import net.minecraft.world.level.Level
import net.minecraft.world.phys.Vec3
import work.nekow.particledrawing.api.*
import work.nekow.particledrawing.core.client.ClientAnimationManager
import work.nekow.particledrawing.core.client.ClientAnimationProgramManager
import work.nekow.particledrawing.core.client.ClientParticleEngine
import java.util.UUID

/** Exercise rejection and recovery without changing the user's render limits. */
internal object LocalIsolationSmoke {
    private val engine get() = checkNotNull(ClientParticleEngine.instance())
    private lateinit var localAnimation: ClientEffectHandle
    private val remoteAnimation = UUID.randomUUID()
    private lateinit var short: ParticleGroup
    private lateinit var anchor: ParticleGroup
    private var cancelledCallback = false
    private var base = 0

    fun tick(level: Level, age: Int, origin: Vec3) {
        when (age) {
            0 -> {
                val manager = ClientParticles.of(level)
                short = Draw.dot(manager, origin, lifetime = 2).move(0, 1, 0, 30)
                    .onAnimationComplete { cancelledCallback = true }
                anchor = manager.createGroup(origin)
                anchor.anchor(Anchor.Movable(origin, Vec3.ZERO, Orient.WORLD))
                    .updateAnchor(origin, origin.add(0.0, 0.0, 2.0))
                    .setVariable("height", 0.0)
                    .setVariableInterpolated("height", "2", 3)
                Draw.dot(manager, origin, group = anchor)
                anchor.expressionLocal("pos.x=0;pos.y=height;pos.z=0;", 12)
            }
            7 -> {
                check(short.size() == 0)
                short.remove() // Cancels a fallback, even when automatic pruning already ran.
                val id = anchor.manager.store.getGroup(anchor.id)!!.memberIds().single()
                val pos = checkNotNull(engine.positionOf(id))
                check(pos.distanceTo(origin.add(0.0, 2.0, 2.0)) < 0.01) { "Pre-arm updates lost: $pos" }
                anchor.remove()
            }
            61 -> {
                check(!cancelledCallback)
                val manager = ClientParticles.of(level)
                base = engine.activeCount()
                val reserved = manager.createGroup(origin)
                manager.store.reserveDraw(reserved.id, Draw.availableCapacity(manager))
                check(engine.availableCapacity() == 0)
                check(manager.create().position(origin).spawn() == null)
                val animation = Animation.create {
                    particle { id = "retry"; pos = Vec3.ZERO; scale = 1f; color = Color.CYAN; life = 2000 }
                }
                localAnimation = checkNotNull(ClientEffects.play(animation, Anchor.Fixed(origin), EffectOptions()))
                ClientAnimationManager.play(remoteAnimation, animation.animationModel, origin, level.gameTime)
                check(engine.activeCount() == base)
                reserved.remove()
            }
            65 -> {
                check(engine.activeCount() == base + 2) { "Animation particles did not retry capacity admission" }
                localAnimation.stop()
                ClientAnimationManager.stop(remoteAnimation)
                check(engine.activeCount() == base)
            }
            69 -> programLimits(level, origin)
        }
    }

    private fun programLimits(level: Level, origin: Vec3) {
        val manager = ClientParticles.of(level)
        val groups = List(512) { Draw.dot(manager, origin).fadeIn(4) }
        val over = Draw.dot(manager, origin)
        check(runCatching { over.fadeIn(4) }.exceptionOrNull() is IllegalStateException)
        check(!over.hasDeliveredProgram())
        // Use the same group UUID in both directions while all local slots are occupied.
        val sharedId = groups.first().id
        val member = UUID.randomUUID()
        engine.spawnParticle(member, origin.x, origin.y, origin.z, 1f, 1f, 1f, 1f, 1f, -1, sharedId, false, 0)
        ClientAnimationProgramManager.arm(sharedId, listOf(member), level.gameTime, level.gameTime, origin,
            emptyList(), emptyMap(), emptyList())
        groups.first().remove()
        check(engine.containsParticle(member))
        ClientAnimationProgramManager.stop(sharedId, destroyParticles = true)
        check(!engine.containsParticle(member)) { "Local stop cancelled the remote program with the same UUID" }
        over.fadeIn(4)
        check(over.hasDeliveredProgram())
        over.remove()
        groups.drop(1).forEach { it.remove() }
        check(engine.activeCount() == base)
    }
}
