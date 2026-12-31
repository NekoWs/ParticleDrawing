package work.nekow.particledrawing.clienttest

import net.minecraft.client.Minecraft
import net.minecraft.world.phys.Vec3
import org.apache.logging.log4j.LogManager
import work.nekow.particledrawing.api.*
import work.nekow.particledrawing.core.client.ClientGpuParticles
import work.nekow.particledrawing.core.client.ClientParticleEngine
import work.nekow.particledrawing.platform.toCore

/** 在同一关卡重复移交、清队列和销毁，下一轮不重建客户端引擎。 */
internal object LocalDrawingSoak {
    private val cycles = System.getenv("PD_SOAK_CYCLES")?.toInt() ?: 10
    private val hold = System.getenv("PD_SOAK_HOLD_TICKS")?.toInt() ?: 0
    private val engine get() = checkNotNull(ClientParticleEngine.instance())
    private var sequence = -1L
    private var age = 0
    private var completed = 0
    private var capacity = 0
    private lateinit var manager: ParticleManager
    private lateinit var origin: Vec3
    private lateinit var anchor: RecipeAnchor
    private lateinit var group: ParticleGroup
    private lateinit var burst: ClientSourceHandle

    fun tick(): Boolean {
        val client = Minecraft.getInstance()
        val level = client.level ?: return false
        val player = client.player ?: return false
        if (player.tickCount < 80 || client.isPaused || level.getEntity(player.id) !== player) return false
        val now = ClientParticleEngine.tickSequence()
        if (sequence == now) return false
        sequence = now
        if (completed == 0 && age == 0) {
            require(cycles > 0 && hold in 0..1_728_000) { "Invalid PD_SOAK_CYCLES or PD_SOAK_HOLD_TICKS" }
            manager = ClientParticles.of(level)
            capacity = engine.availableCapacity()
            check(capacity >= LocalInstanceSmoke.SIZE)
            player.yRot = 0f
            player.xRot = 0f
            origin = player.position().add(0.0, 2.0, 7.0)
            anchor = RecipeAnchor(player.position().toCore())
            checkReleased()
        }
        check(manager.world === level) { "World changed during soak" }
        // 在配方完成首次求值后延长驻留时间，其余步骤沿用实例自检的刻序。
        val step = when {
            age < 6 -> age
            age < 6 + hold -> {
                check(engine.activeCount() == LocalInstanceSmoke.SIZE) { "Lost instances in cycle $completed at $age" }
                age++
                return false
            }
            else -> age - hold
        }
        if (step <= 21) LocalInstanceSmoke.tick(level, step + 26, anchor)
        when (step) {
            24 -> {
                checkReleased()
                group = Draw.circle(manager, origin, 1.0, 128, Draw.Axis.XY).spin(Vec3(0.0, 0.0, 1.0), 0.04)
                burst = ClientSources.burstGpu(level, ParticleRecipe(
                    ParticleSampling.countSequence(257), rate = 257, maxAlive = 257, lifetime = 7,
                    visual = ParticleVisual().glowing(true).additive(true),
                ), RecipeAnchor(origin.toCore()))
            }
            27 -> {
                check(group.size() == 128 && burst.isActive() && ClientGpuParticles.reserved == 257)
                group.remove()
            }
            39 -> {
                check(!burst.isActive() && manager.getGroup(group.id) == null)
                checkReleased()
                completed++
                val heap = Runtime.getRuntime()
                LogManager.getLogger("ParticleDrawing").info(
                    "[PD-SOAK] cycle={}/{} holdTicks={} freeSlots={} heapUsedBytes={}",
                    completed, cycles, hold, capacity, heap.totalMemory() - heap.freeMemory(),
                )
                age = 0
                return completed == cycles
            }
        }
        age++
        return false
    }

    private fun checkReleased() {
        check(engine.activeCount() == 0 && engine.availableCapacity() == capacity && engine.recipeInstances == null &&
            ClientGpuParticles.localCount() == 0 && ClientGpuParticles.reserved == 0 &&
            manager.store.groups.isEmpty() && manager.store.particles.isEmpty() &&
            manager.store.reservedDrawCount == 0 && manager.tasks.pendingCount() == 0) {
            "Cycle $completed tick $age: active=${engine.activeCount()}, free=${engine.availableCapacity()}/$capacity, " +
                "direct=${engine.recipeInstances?.count}, GPU=${ClientGpuParticles.reserved}, " +
                "groups=${manager.store.groups.size}, tasks=${manager.tasks.pendingCount()}"
        }
    }
}
