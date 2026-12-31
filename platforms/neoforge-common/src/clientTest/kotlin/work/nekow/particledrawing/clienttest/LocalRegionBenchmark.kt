@file:Suppress("DEPRECATION")

package work.nekow.particledrawing.clienttest

import com.sun.management.ThreadMXBean
import net.minecraft.client.Minecraft
import net.minecraft.world.level.Level
import org.apache.logging.log4j.LogManager
import work.nekow.particledrawing.animation.recipe.RecipeSegmentImpulse
import work.nekow.particledrawing.api.*
import work.nekow.particledrawing.core.client.ClientParticleEngine
import work.nekow.particledrawing.math.Vec3
import work.nekow.particledrawing.perf.ParticlePerf
import java.io.DataOutputStream
import java.lang.management.ManagementFactory
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardOpenOption
import kotlin.math.PI
import kotlin.math.sin

/** 固定机位，在同一路线交替测空场、常规桥接、单批和四批。仅在开发客户端主动开启。 */
internal object LocalRegionBenchmark {
    private enum class Mode { OFF, LEGACY, ONCE, FIELD, SOLID, MIXED, STANDARD }
    private data class Trial(val round: Int, val count: Int, val moving: Boolean, val mode: Mode)
    private val log = LogManager.getLogger("ParticleDrawing")
    private val engine get() = checkNotNull(ClientParticleEngine.instance())
    private val bean = ManagementFactory.getThreadMXBean() as ThreadMXBean
    private val stages = LongArray(ParticlePerf.names.size)
    private val submitted = LongArray(ParticlePerf.instanceNames.size)
    private val handles = ArrayList<ClientSourceHandle>()
    private lateinit var center: Vec3
    private lateinit var samples: DataOutputStream
    private var frameStamp = 0L
    private var frameBytes = 0L
    private var previousWorkers = 0L
    private var workers = LongArray(0)
    private var frameCount = 0L
    private var trial = -1
    private var age = 0
    private var actionNs = 0L
    private var candidates = 0L
    private var hits = 0L
    private var unresolved = 0L
    private var trialHits = 0L
    private var tickBytes = 0L
    private val warm = steps("WARMUP", 20, 6..120)
    private val measured = steps("TICKS", 48, 10..240)
    private val rounds = steps("ROUNDS", 4, 1..8)
    private val controls = System.getenv("PD_REGION_BENCHMARK") == "controls"

    private fun steps(name: String, default: Int, range: IntRange): Int =
        (System.getenv("PD_REGION_$name")?.toInt() ?: default).also { require(it in range) }

    private val trials = buildList {
        val modes = if (controls) listOf(Mode.OFF, Mode.LEGACY)
            else listOf(Mode.OFF, Mode.LEGACY, Mode.ONCE, Mode.FIELD, Mode.SOLID, Mode.MIXED)
        // 不计入汇总的预热。每种测量组合的前 warm 刻也单独排除。
        add(Trial(-1, 100_000, true, Mode.OFF))
        add(Trial(-1, 200_000, true, modes.last()))
        repeat(rounds) { r ->
            val reverse = r % 4 == 1 || r % 4 == 2
            add(Trial(r, 1_000, false, Mode.STANDARD))
            for (count in listOf(0, 100_000, 200_000)) {
                for (moving in listOf(false, true)) {
                    for (mode in if (reverse) modes.asReversed() else modes) add(Trial(r, count, moving, mode))
                }
            }
        }
    }

    fun tick(): Boolean {
        val mc = Minecraft.getInstance()
        val player = mc.player ?: return false
        val level = mc.level ?: return false
        if (player.tickCount < 100 || mc.isPaused) return false
        if (trial < 0) {
            check(ParticlePerf.enabled && bean.isThreadAllocatedMemoryEnabled)
            check(engine.activeCount() == 0 && engine.availableCapacity() >= 200_000)
            player.yRot = 0f
            player.xRot = 0f
            center = Vec3(player.x, player.y + 7.0, player.z + 32.0)
            val dir = Path.of(System.getenv("PD_CAPTURE_DIR"))
            val fields = "trial round count moving mode age frame ns bytes tickBytes workerBytes workers " +
                "alive direct actionNs candidates hits unresolved " +
                (ParticlePerf.instanceNames + ParticlePerf.names).joinToString(" ")
            Files.writeString(dir.resolve("regions.names"), fields, StandardOpenOption.CREATE_NEW)
            samples = DataOutputStream(Files.newOutputStream(dir.resolve("regions.bin"),
                StandardOpenOption.CREATE_NEW).buffered(512 * 1024))
            ParticlePerf.attach()
            log.info("[PD-REGION-BENCH] start={} warm={} ticks={} rounds={} center={} modes={}", trials.size, warm,
                measured, rounds, center, Mode.entries)
        } else {
            check(kotlin.math.abs(player.x - center.x) < 1e-5 &&
                kotlin.math.abs(player.y + 7.0 - center.y) < 1e-5 &&
                kotlin.math.abs(player.z + 32.0 - center.z) < 1e-5 &&
                player.xRot == 0f && player.yRot == 0f) { "benchmark camera moved" }
            if (age == warm - 1) {
                workers = bean.allThreadIds.filter { bean.getThreadInfo(it)?.threadName?.startsWith("PD-Recipe-") == true }
                    .toLongArray()
            }
            collect()
            ParticlePerf.drain(stages)
            val bytes = bean.currentThreadAllocatedBytes
            var workerTotal = 0L
            for (id in workers) {
                val allocated = bean.getThreadAllocatedBytes(id)
                // 静止组的空闲工作线程可能在计量途中退出，此时 JVM 报 -1。
                if (allocated < 0L) {
                    check(!trials[trial].moving || trials[trial].count == 0) { "worker exited during motion" }
                } else workerTotal += allocated
            }
            if (age >= warm) {
                val t = trials[trial]
                check(engine.activeCount() == t.count) { "$t has ${engine.activeCount()} live particles" }
                check(unresolved == 0L) { "$t has $unresolved unresolved constraints" }
                trialHits += hits
                record(-1L, 0, 0, bytes - tickBytes, (workerTotal - previousWorkers).coerceAtLeast(0))
            }
            tickBytes = bytes
            previousWorkers = workerTotal
            age++
        }
        if (trial < 0 || age == warm + measured) {
            if (trial >= 0) {
                close()
                for (source in handles) source.remove()
                handles.clear()
                check(engine.activeCount() == 0)
                samples.flush()
                log.info("[PD-REGION-BENCH] {} {} hits={} frames={} workers={}", trial, trials[trial], trialHits, frameCount, workers.size)
            }
            if (++trial >= trials.size) {
                samples.close()
                log.info("[PD-REGION-BENCH] PASS trials={} frames={}", trial, frameCount)
                return true
            }
            age = 0
            trialHits = 0
            start(level, trials[trial])
        }
        candidates = 0
        hits = 0
        unresolved = 0
        actionNs = 0
        interact(trials[trial])
        return false
    }

    fun onFrame() {
        if (trial !in trials.indices) return
        val now = System.nanoTime()
        val bytes = bean.currentThreadAllocatedBytes
        ParticlePerf.drainInstances(submitted)
        ParticlePerf.drainDraws()
        if (age >= warm && frameStamp != 0L) record(frameCount++, now - frameStamp, bytes - frameBytes, 0, 0)
        frameStamp = now
        frameBytes = bytes
    }

    private fun record(frame: Long, ns: Long, bytes: Long, delta: Long, workerBytes: Long) {
        val t = trials[trial]
        samples.writeLong(trial.toLong())
        samples.writeLong(t.round.toLong())
        samples.writeLong(t.count.toLong())
        samples.writeLong(if (t.moving) 1L else 0L)
        samples.writeLong(t.mode.ordinal.toLong())
        samples.writeLong((age - warm).toLong())
        samples.writeLong(frame)
        samples.writeLong(ns)
        samples.writeLong(bytes)
        samples.writeLong(delta)
        samples.writeLong(workerBytes)
        samples.writeLong(workers.size.toLong())
        samples.writeLong(engine.activeCount().toLong())
        samples.writeLong(engine.recipeInstances?.count?.toLong() ?: 0L)
        samples.writeLong(actionNs)
        samples.writeLong(candidates)
        samples.writeLong(hits)
        samples.writeLong(unresolved)
        for (n in submitted) samples.writeLong(if (frame >= 0) n else 0L)
        for (n in stages) samples.writeLong(if (frame < 0) n else 0L)
    }

    private fun start(level: Level, t: Trial) {
        val groups = if (t.count == 200_000) 4 else 1
        if (t.count == 0 && t.mode == Mode.OFF) return
        repeat(groups) { index ->
            val points = when (t.count) {
                0 -> ParticleSampling.countSequence(1)
                1_000 -> ParticleSampling.gridSequence(Vec3(-5.0, -3.0, 0.0), Vec3(4.75, 3.0, 0.0), 0.25)
                100_000 -> ParticleSampling.gridSequence(Vec3(-10.0, -6.0, 0.0), Vec3(9.95, 6.45, 0.0), 0.05)
                else -> {
                    val x = -10.0 + (index % 2) * 10.0
                    val z = if (index < 2) -0.1 else 0.1
                    ParticleSampling.gridSequence(Vec3(x, -6.0, z), Vec3(x + 9.95, 6.45, z), 0.05)
                }
            }
            check(points.size == maxOf(1, t.count / groups))
            val motion = if (t.moving) mapOf(
                "velocity.x" to "velocity.x * 0.8 + 0.03 * (seed.pos.x - pos.x)",
                "velocity.z" to "velocity.z * 0.8 + 0.03 * (seed.pos.z + 0.8 * sin(time.s + seed.pos.y) - pos.z)",
            ) else emptyMap()
            val first = if (t.count == 0) 90_000 else 0
            val recipe = ParticleRecipe(points, rate = points.size, maxAlive = points.size, lifetime = -1,
                emitFromTick = first, emitUntilTick = first + 1, birth = mapOf("scale" to "0.28"),
                motion = motion, visual = ParticleVisual().glowing(true))
            val anchor = RecipeAnchor(center)
            handles.add(if (t.mode == Mode.STANDARD) ClientSources.start(level, recipe, anchor)
                else ClientSources.startInstanced(level, recipe, anchor))
        }
        prepare(level, t.mode)
    }

    private val impulse = RecipeSegmentImpulse(Vec3(0.0, 0.0, -5.0), Vec3(0.0, 0.0, 5.0),
        3.0, 0.6, 0.12, 0.035, 0.002)

    private fun interact(t: Trial) {
        if (t.mode == Mode.OFF || t.mode == Mode.STANDARD) return
        val strike = age >= warm && (age - warm) % 12 == 0
        if (t.mode == Mode.LEGACY) {
            if (strike) {
                val start = System.nanoTime()
                ClientSources.impulse(checkNotNull(Minecraft.getInstance().level), handles, impulse)
                actionNs = System.nanoTime() - start
            }
        } else applyFields(t.mode, strike)
    }

    private var selection: SourceRegion? = null
    private val fields = arrayListOf<RegionBinding>()
    private val kick = RegionKick(
        ParticleRegion.cylinder(impulse.start, impulse.end, impulse.outer),
        RegionVector.axis(impulse.speed, impulse.jitter) + RegionVector.perpendicularOffset(impulse.radial),
        RegionWeight.smooth(impulse.inner),
    )

    private fun prepare(level: Level, mode: Mode) {
        if (mode == Mode.OFF || mode == Mode.LEGACY || mode == Mode.STANDARD) return
        val group = ClientSources.select(level, handles)
        selection = group.local()
        val world = group.world()
        if (mode == Mode.FIELD || mode == Mode.MIXED) {
            fields.add(world.bind(RegionField(ParticleRegion.sphere(Vec3.ZERO, 3.0),
                RegionAction.Acceleration(RegionVector.fixed(Vec3(0.0005, 0.0002, 0.0)), RegionWeight.smooth(0.4))), pose()))
        }
        if (mode == Mode.SOLID || mode == Mode.MIXED) {
            fields.add(world.bind(RegionField(ParticleRegion.box(Vec3(-0.35, -1.0, -0.3), Vec3(0.35, 1.0, 0.3)),
                RegionAction.KeepOutside()), pose()))
        }
    }

    private fun pose(): RegionPose {
        val turn = 2 * PI * (age - warm) / measured
        return RegionPose(center.add(4.5 * sin(turn), 0.0, 0.9 * sin(2 * turn)))
    }

    private fun applyFields(mode: Mode, strike: Boolean) {
        if (fields.isNotEmpty()) {
            val pose = pose()
            for (i in fields.indices) fields[i].move(pose)
        }
        if (strike && (mode == Mode.ONCE || mode == Mode.MIXED)) {
            val start = System.nanoTime()
            val result = checkNotNull(selection).once(kick)
            actionNs = System.nanoTime() - start
            candidates += result.candidates
            hits += result.hits
        }
    }

    private fun collect() {
        for (i in fields.indices) {
            val stats = fields[i].stats
            candidates += stats.candidates
            hits += stats.hits
            unresolved += stats.unresolved
        }
    }

    private fun close() {
        selection = null
        fields.forEach { it.close() }
        fields.clear()
    }
}
