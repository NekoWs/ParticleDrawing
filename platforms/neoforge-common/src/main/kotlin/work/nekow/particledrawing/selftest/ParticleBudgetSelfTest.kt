package work.nekow.particledrawing.selftest

import net.minecraft.server.level.ServerLevel
import net.minecraft.world.phys.Vec3
import work.nekow.particledrawing.api.Draw
import work.nekow.particledrawing.api.Ease
import work.nekow.particledrawing.api.ParticleBudget
import work.nekow.particledrawing.api.ParticleManager
import work.nekow.particledrawing.api.ParticleSpawnSpec
import work.nekow.particledrawing.api.SpawnRejection
import work.nekow.particledrawing.api.ticks
import work.nekow.particledrawing.api.ExitChannels
import work.nekow.particledrawing.api.ExitState
import work.nekow.particledrawing.api.Exits
import work.nekow.particledrawing.api.exit
import work.nekow.particledrawing.config.ParticleDrawingConfig
import work.nekow.particledrawing.core.server.AnimationScheduler

/** 在已加载服务端配置的真实关卡中检查公开入口与额度回收。 */
internal object ParticleBudgetSelfTest {
    fun verify(level: ServerLevel) {
        val config = ParticleDrawingConfig.SERVER
        val global = config.maxParticlesPerDimension.get() to config.maxParticlesPerPlayer.get()
        val limits = ParticleBudget(maxParticles = 3, maxEmitters = 1, maxEmitterParticles = 2)
        val a = ParticleManager.of(level, "pd_test_a", limits)
        val same = ParticleManager.of(level, "pd_test_a", limits.copy())
        val b = ParticleManager.of(level, "pd_test_b", limits.copy(maxParticles = 1))
        val plain = ParticleManager.of(level)
        val group = a.createGroup(Vec3.ZERO)
        val other = b.createGroup(Vec3.ZERO)
        val emitter = a.emitter(0, 0, 0).interval(1).spawn()
        val second = b.emitter(0, 0, 0).interval(1).spawn()
        try {
            check(plain.budgetSnapshot() == null)
            check(emitter.isActive() && second.isActive())
            check(!same.emitter(0, 0, 0).spawn().isActive())
            check(same.budgetSnapshot()?.activeEmitters == 1)
            emitter.stop()
            check(a.budgetSnapshot()?.activeEmitters == 0 && b.budgetSnapshot()?.activeEmitters == 1)
            val replacement = same.emitter(0, 0, 0).spawn()
            check(replacement.isActive())
            replacement.stop()
            check(same.getGroup(group.id) === group && b.getGroup(group.id) == null)
            Draw.place(group, listOf(Draw.Placement(Vec3.ZERO, delay = 2)))
            check(Draw.availableCapacity(same) == 2)
            val count = a.getEngine().particleCount()
            val invalid = listOf(ParticleSpawnSpec(), ParticleSpawnSpec().fadeOut(1))
            check(runCatching { same.spawnAllDetailed(invalid) }.exceptionOrNull() is IllegalArgumentException)
            val occupied = checkNotNull(a.budgetSnapshot())
            check(occupied.activeParticles == 0 && occupied.reservedParticles == 1 && a.getEngine().particleCount() == count) {
                "Invalid batch left particles or budget allocations behind"
            }
            val batch = same.spawnAllDetailed(listOf(ParticleSpawnSpec(), ParticleSpawnSpec(), invalid.last()))
            check(batch.map { it.success } == listOf(true, true, false))
            check(batch.last().rejection == SpawnRejection.CAPACITY)
            batch.forEach { group.add(it.handle) }
            check(Draw.availableCapacity(a, group) == 3 && Draw.availableCapacity(a) == 0)
            check(a.create().spawn() == null)
            check(runCatching { other.add(batch.first().handle) }.exceptionOrNull() is IllegalArgumentException)
            check(runCatching { plain.create().group(group.id).spawn() }.exceptionOrNull() is IllegalArgumentException)
            checkNotNull(b.create().group(other.id).spawn())
            check(b.create().spawn() == null)
            checkNotNull(plain.create().spawn()).remove()
            val delayed = checkNotNull(a.create().delay(1).spawn())
            group.add(delayed)
            val before = checkNotNull(same.budgetSnapshot())
            check(before.activeParticles == 2 && before.reservedParticles == 1 && before.usedParticles == 3)
            check(b.budgetSnapshot()?.reservedParticles == 0)
            AnimationScheduler.tick()
            check(delayed.data() == null && group.size() == 2)
            AnimationScheduler.tick()
            check(group.size() == 3 && Draw.pendingCount(group) == 0)
            val after = checkNotNull(a.budgetSnapshot())
            check(after.activeParticles == 3 && after.reservedParticles == 0 && after.usedParticles == 3)
            check(before.reservedParticles == 1)
            val empty = a.createGroup(Vec3.ZERO)
            var completions = 0
            empty.exit {
                fade(ExitChannels.LIGHT, 2.ticks).removeWhenComplete().onComplete { completions++ }
            }
            check(completions == 1 && a.getGroup(empty.id) == null)
            check(runCatching { group.exit { fade(ExitChannels.SIZE, 3.ticks) } }.isFailure)
            val capture = Exits.group(group)
            check(capture.state == ExitState.NOT_STARTED)
            capture.fade(ExitChannels.SIZE_AND_LIGHT, 16.ticks, Ease.IN_OUT).removeWhenComplete().onComplete {
                error("superseded exit completed")
            }
            Exits.apply(capture)
            check(capture.preservesMotion && capture.state == ExitState.RUNNING)
            check(runCatching { group.exit { particleSize.to(1.0, 5.ticks) } }.exceptionOrNull() is IllegalStateException)
            val redirected = Exits.group(group)
                .fade(ExitChannels.SIZE, 6.ticks).removeWhenComplete().onComplete {
                    check(a.getGroup(group.id) == null)
                    completions++
                }
            Exits.apply(redirected)
            Exits.apply(redirected)
            check(a.create().spawn() == null)
            repeat(46) { AnimationScheduler.tick() }
            check(a.getGroup(group.id) == null && Draw.availableCapacity(a) == 3)
            check(completions == 2 && redirected.state == ExitState.COMPLETED)
            check(other.size() == 1 && Draw.availableCapacity(b) == 0)
            checkNotNull(a.create().lifetime(1).spawn())
            a.getEngine().tick(emptyList())
            check(Draw.availableCapacity(a) == 3)
            val staggered = Draw.line(a, Vec3.ZERO, Vec3(1.0, 0.0, 0.0), count = 2, stagger = 3, lifetime = 1)
            repeat(3) {
                a.getEngine().tick(emptyList())
                AnimationScheduler.tick()
            }
            check(staggered.size() == 1 && Draw.availableCapacity(a) == 2)
            staggered.remove()
            val cancelled = a.createGroup(Vec3.ZERO)
            Draw.place(cancelled, List(3) { Draw.Placement(Vec3.ZERO, delay = 1) })
            check(same.budgetSnapshot()?.reservedParticles == 3)
            cancelled.remove()
            check(a.budgetSnapshot()?.usedParticles == 0)
            AnimationScheduler.tick()
            check(Draw.availableCapacity(a) == 3)
            check(global == (config.maxParticlesPerDimension.get() to config.maxParticlesPerPlayer.get()))
        } finally {
            emitter.stop()
            second.stop()
            group.remove()
            other.remove()
        }
    }
}
