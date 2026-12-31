package work.nekow.particledrawing.clienttest

import com.sun.management.ThreadMXBean
import net.minecraft.client.Minecraft
import net.minecraft.world.phys.Vec3
import org.apache.logging.log4j.LogManager
import work.nekow.particledrawing.api.ClientParticles
import work.nekow.particledrawing.api.Draw
import work.nekow.particledrawing.api.ParticleGroup
import work.nekow.particledrawing.core.client.ClientParticleEngine
import java.lang.management.ManagementFactory
import java.util.UUID
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin

/** Opt-in measurement. Fixed camera, radius, point density, lifetime, texture and blend. */
internal object LocalDrawingBenchmark {
    private val instances = System.getenv("PD_INSTANCE_BENCHMARK").orEmpty()
    private val regions = System.getenv("PD_REGION_BENCHMARK").orEmpty()
    private val measureInstances = instances == "1"
    private const val POINTS = 1024
    private val longRun = when (val option = System.getenv("PD_DRAWING_LONG")) {
        null, "", "0" -> false
        "1" -> true
        else -> error("Unknown PD_DRAWING_LONG=$option")
    }
    private val WARMUP = if (longRun) 3000 else 150
    private val SAMPLES = if (longRun) 12000 else 600
    private val labels = listOf("empty", "ordinary", "local-static", "local-spin", "local-spin-x4")
    private val groups = mutableListOf<ParticleGroup>()
    private val ordinary = mutableListOf<UUID>()
    private val allocation = ManagementFactory.getThreadMXBean() as ThreadMXBean
    private val timings = LongArray(SAMPLES)
    private val allocations = LongArray(SAMPLES)
    private var phase = -1
    private var frame = 0
    private var lastTime = 0L
    private var lastAllocation = 0L
    private lateinit var center: Vec3
    private val engine get() = checkNotNull(ClientParticleEngine.instance())

    fun tick(): Boolean {
        require(instances.isEmpty() || instances == "0" || measureInstances) { "Unknown PD_INSTANCE_BENCHMARK=$instances" }
        require(regions.isEmpty() || measureInstances && (regions == "matrix" || regions == "controls")) {
            "PD_REGION_BENCHMARK=$regions requires matrix or controls and PD_INSTANCE_BENCHMARK=1"
        }
        require(!longRun || !measureInstances) { "PD_DRAWING_LONG only applies to drawing benchmarks" }
        if (measureInstances) return LocalInstanceBenchmark.tick()
        val client = Minecraft.getInstance()
        val level = client.level ?: return false
        val player = client.player ?: return false
        if (player.tickCount < 80 || client.isPaused) return false
        if (phase < 0) {
            check(allocation.isThreadAllocatedMemorySupported)
            if (!allocation.isThreadAllocatedMemoryEnabled) allocation.isThreadAllocatedMemoryEnabled = true
            center = player.position().add(0.0, 2.0, 7.0)
            player.yRot = 0f
            player.xRot = 0f
            LogManager.getLogger("ParticleDrawing").info("[PD-CLIENT-BENCH] center={} warmup={}", center, WARMUP)
        } else {
            check(kotlin.math.abs(player.x - center.x) < 1e-5 &&
                kotlin.math.abs(player.y + 2.0 - center.y) < 1e-5 &&
                kotlin.math.abs(player.z + 7.0 - center.z) < 1e-5 &&
                player.xRot == 0f && player.yRot == 0f) { "benchmark camera moved" }
            if (frame < SAMPLES) return false
            val count = if (phase == 0) 0 else if (phase == 4) POINTS * 4 else POINTS
            check(engine.activeCount() == count) { "Unexpected particle count in ${labels[phase]}" }
            var bridges = 0
            engine.forEachBridgeParticle { bridges++ }
            check(bridges == count) { "Expected $count bridges, got $bridges" }
            timings.sort()
            check(timings.first() > 0 && allocations.all { it >= 0L } && lastAllocation >= 0L)
            LogManager.getLogger("ParticleDrawing").info(
                "[PD-CLIENT-BENCH] {} particles={} frames={} medianMs={} p95Ms={} bytesPerFrame={}",
                labels[phase], count, SAMPLES, timings[SAMPLES / 2] / 1e6, timings[SAMPLES * 95 / 100 - 1] / 1e6,
                allocations.sum() / SAMPLES,
            )
            groups.forEach { it.remove() }
            groups.clear()
            if (ordinary.isNotEmpty()) engine.destroyParticles(ordinary.toTypedArray())
            ordinary.clear()
            check(engine.activeCount() == 0)
        }
        phase++
        if (phase == labels.size) return true
        frame = -WARMUP
        if (phase == 1) {
            repeat(POINTS) { i ->
                val angle = 2 * PI * i / POINTS
                val id = UUID.randomUUID()
                ordinary += id
                engine.spawnParticle(id, center.x + cos(angle), center.y + sin(angle), center.z,
                    1f, 1f, 1f, 1f, 1f, 2400, null, false, 0)
            }
        } else if (phase > 1) {
            val manager = ClientParticles.of(level)
            repeat(if (phase == 4) 4 else 1) { index ->
                val pos = if (phase == 4) center.add(if (index % 2 == 0) -1.25 else 1.25,
                    if (index < 2) -1.25 else 1.25, 0.0) else center
                val group = Draw.circle(manager, pos, 1.0, POINTS, Draw.Axis.XY, scale = 1f, lifetime = 2400)
                if (phase >= 3) group.spin(Vec3(0.0, 0.0, 1.0), 0.04)
                groups += group
            }
        }
        return false
    }

    fun onFrame() {
        if (measureInstances) return LocalInstanceBenchmark.onFrame()
        if (phase !in labels.indices || frame >= SAMPLES) return
        val now = System.nanoTime()
        val bytes = allocation.currentThreadAllocatedBytes
        if (frame >= 0) {
            timings[frame] = now - lastTime
            allocations[frame] = bytes - lastAllocation
        }
        lastTime = now
        lastAllocation = bytes
        frame++
    }
}
