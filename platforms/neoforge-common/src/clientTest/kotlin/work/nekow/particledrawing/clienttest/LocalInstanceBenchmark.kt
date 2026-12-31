package work.nekow.particledrawing.clienttest

import com.sun.management.ThreadMXBean
import net.minecraft.client.Minecraft
import net.minecraft.world.level.Level
import org.apache.logging.log4j.LogManager
import work.nekow.particledrawing.api.ParticleRegion
import work.nekow.particledrawing.api.RegionVector
import work.nekow.particledrawing.api.RegionWeight
import work.nekow.particledrawing.api.ClientSourceHandle
import work.nekow.particledrawing.api.ClientSources
import work.nekow.particledrawing.api.ParticleRecipe
import work.nekow.particledrawing.api.ParticleSampling
import work.nekow.particledrawing.api.ParticleVisual
import work.nekow.particledrawing.api.RecipeAnchor
import work.nekow.particledrawing.core.client.ClientParticleEngine
import work.nekow.particledrawing.math.Vec3
import work.nekow.particledrawing.perf.ParticlePerf
import java.io.DataOutputStream
import java.lang.management.ManagementFactory
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardOpenOption

/** Optional 100k client fixture. Uses the normal API and target-specific renderer, without a render injection. */
internal object LocalInstanceBenchmark {
    private val regions = !System.getenv("PD_REGION_BENCHMARK").isNullOrEmpty()
    private const val COUNT = 100_000
    private const val END = 1170
    private val allocation = ManagementFactory.getThreadMXBean() as ThreadMXBean
    private val stages = LongArray(ParticlePerf.names.size)
    private val instances = LongArray(ParticlePerf.instanceNames.size)
    private val logger = LogManager.getLogger("ParticleDrawing")
    private lateinit var samples: DataOutputStream
    private lateinit var anchor: RecipeAnchor
    private lateinit var source: ClientSourceHandle
    private var time = -1
    private var frames = 0L
    private var previous = 0L
    private var previousBytes = 0L
    private val engine get() = checkNotNull(ClientParticleEngine.instance())

    fun tick(): Boolean {
        if (regions) return LocalRegionBenchmark.tick()
        val minecraft = Minecraft.getInstance()
        val level = minecraft.level ?: return false
        val player = minecraft.player ?: return false
        if (player.tickCount < 120 || minecraft.isPaused) return false
        when (++time) {
            0 -> {
                check(ParticlePerf.enabled && allocation.isThreadAllocatedMemoryEnabled)
                check(engine.activeCount() == 0 && engine.availableCapacity() >= COUNT)
                player.yRot = 0f
                player.xRot = 0f
                anchor = RecipeAnchor(Vec3(player.x, player.y + 7.0, player.z + 32.0))
                val directory = Path.of(System.getenv("PD_CAPTURE_DIR"))
                Files.writeString(directory.resolve("instances.version"), "3", StandardOpenOption.CREATE_NEW)
                val fields = "tick frame stamp bytes active direct " +
                    (ParticlePerf.instanceNames + ParticlePerf.names).joinToString(" ")
                Files.writeString(directory.resolve("instances.names"), fields, StandardOpenOption.CREATE_NEW)
                val stream = Files.newOutputStream(directory.resolve("instances.bin"), StandardOpenOption.CREATE_NEW)
                samples = DataOutputStream(stream.buffered(512 * 1024))
                ParticlePerf.attach()
                previous = System.nanoTime()
                previousBytes = allocation.currentThreadAllocatedBytes
            }
            100 -> start(level, moving = false)
            230 -> release()
            245 -> start(level, moving = true)
            355 -> source.select().local().once(
                ParticleRegion.cylinder(Vec3(0.0, 0.0, -5.0), Vec3(0.0, 0.0, 5.0), 6.0),
                RegionVector.axis(1.2, 0.35), RegionWeight.smooth(1.0))
            400 -> source.variable("east", 1.5)
            450 -> player.yRot = 180f
            480 -> player.yRot = 0f
            510 -> source.motionWhere("i == 0", mapOf("velocity.x" to "0"))
            580 -> source.motionWhere("i == 0", null)
            640 -> source.changeWhere("i == 0", mapOf("color.b" to "0.25"))
            710 -> source.motionWhere("i == 0", mapOf("color.g" to "color.g"))
            780 -> source.motionWhere("i == 0", mapOf(
                "color.r" to "0.5 + 0.25 * sin(time.s)",
                "color.g" to "0.5 + 0.25 * cos(time.s)",
                "color.b" to "0.5 - 0.25 * sin(time.s)",
                "scale" to "0.25 + 0.05 * cos(time.s)",
            ))
            835 -> {
                source.motionWhere("i == 0", null)
                source.changeWhere("i < 0", mapOf("color.a" to "0.5"))
                check(engine.recipeInstances?.count == COUNT)
            }
            845 -> source.changeWhere("i < 100", mapOf("color.a" to "0.5"))
            890 -> {
                source.changeWhere("i < 100", mapOf("color.a" to "1"))
                check(engine.recipeInstances?.count == COUNT - 100)
            }
            930 -> source.removeWhere("i < 100")
            970 -> release(COUNT - 100)
            980 -> start(level, moving = true)
            1000 -> source.changeWhere("i < 100", mapOf("color.a" to "0.5"))
            1025 -> source.removeWhere("i < 100")
            1065 -> release(COUNT - 100)
            1075 -> start(level, moving = true)
            // 改变整个来源的锚点，保留真实的整体移交对照。
            1100 -> source.anchor(RecipeAnchor(anchor.position.add(Vec3(0.0, 0.0, 0.5))))
            1160 -> release()
            END -> {
                samples.close()
                check(engine.activeCount() == 0 && engine.recipeInstances == null)
                logger.info("[PD-INSTANCE-BENCH] PASS ticks={} frames={}", time, frames)
                return true
            }
        }
        if (time in 1 until END) record(-1)
        return false
    }

    private fun start(level: Level, moving: Boolean) {
        val points = ParticleSampling.gridSequence(Vec3(-10.0, -6.0, 0.0), Vec3(9.95, 6.45, 0.0), 0.05)
        check(points.size == COUNT)
        val motion = if (moving) mapOf(
            "velocity.x" to "velocity.x * 0.8 + 0.03 * (seed.pos.x + east - pos.x)",
            "velocity.z" to "velocity.z * 0.8 + 0.03 * (0.8 * sin(time.s + seed.pos.y) - pos.z)",
        ) else emptyMap()
        source = ClientSources.startInstanced(level, ParticleRecipe(
            points, rate = COUNT, maxAlive = COUNT, lifetime = -1, emitUntilTick = 1,
            variables = mapOf("east" to 0.0), birth = mapOf("scale" to "0.28"),
            motion = motion, visual = ParticleVisual().glowing(true),
        ), anchor)
    }

    private fun release(expected: Int = COUNT) {
        check(source.isActive() && engine.activeCount() == expected)
        source.remove()
        check(engine.activeCount() == 0)
    }

    fun onFrame() {
        if (regions) return LocalRegionBenchmark.onFrame()
        if (time !in 0 until END) return
        ParticlePerf.drainInstances(instances)
        ParticlePerf.drainDraws()
        record(frames++)
    }

    private fun record(frame: Long) {
        val stamp = System.nanoTime()
        val bytes = allocation.currentThreadAllocatedBytes
        ParticlePerf.drain(stages)
        samples.writeLong(time.toLong())
        samples.writeLong(frame)
        samples.writeLong(stamp - previous)
        samples.writeLong(bytes - previousBytes)
        samples.writeLong(engine.activeCount().toLong())
        samples.writeLong(engine.recipeInstances?.count?.toLong() ?: 0L)
        for (count in instances) samples.writeLong(if (frame < 0) 0L else count)
        for (nanos in stages) samples.writeLong(nanos)
        if (frame >= 0) {
            previous = stamp
            previousBytes = bytes
        }
    }
}
