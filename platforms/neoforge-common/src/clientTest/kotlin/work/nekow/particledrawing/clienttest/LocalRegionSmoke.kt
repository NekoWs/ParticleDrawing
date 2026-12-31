package work.nekow.particledrawing.clienttest

import net.minecraft.client.Minecraft
import net.minecraft.world.level.Level
import org.apache.logging.log4j.LogManager
import work.nekow.particledrawing.api.*
import work.nekow.particledrawing.core.client.ClientParticleEngine
import work.nekow.particledrawing.core.client.ClientParticleSources
import work.nekow.particledrawing.core.network.ParticleRegionPayload
import work.nekow.particledrawing.math.Vec3
import java.util.UUID
import kotlin.math.abs

/** 同样的配方各跑一次标准桥接和实例绘制，检查首刻、重复来源、拒绝路径和可见插值。 */
internal object LocalRegionSmoke {
    private val engine get() = checkNotNull(ClientParticleEngine.instance())
    private lateinit var origin: Vec3
    private lateinit var standard: ClientSourceHandle
    private lateinit var instanced: ClientSourceHandle
    private lateinit var selection: SourceRegion
    private lateinit var wall: RegionBinding
    private lateinit var lift: RegionBinding
    private var ids = setOf<UUID>()
    private var samples = 0
    private val emptyFirst = ArrayList<ClientSourceHandle>()
    private val kick = RegionKick(
        ParticleRegion.cylinder(Vec3.ZERO, Vec3(8.0,0.0,0.0), 2.0),
        RegionVector.axis(1.0), RegionWeight.smooth(),
    )

    fun tick(level: Level, age: Int) {
        when (age) {
            20 -> {
                samples = 0
                ids = emptySet()
                val player = checkNotNull(Minecraft.getInstance().player)
                origin = Vec3(player.x, player.y + 10.0, player.z + 9.0)
                val anchor = RecipeAnchor(origin)
                val recipe = ParticleRecipe(listOf(ParticleSeed(Vec3.ZERO)), rate = 1, maxAlive = 1,
                    lifetime = -1, emitUntilTick = 1, birth = mapOf("scale" to "0.15625"),
                    visual = ParticleVisual().glowing(true))
                val launch = SourceLaunch.automatic()
                check(ClientSources.checkLaunch(level, recipe, anchor, launch) == ParticleRecipeMode.INSTANCED)
                check(runCatching { ClientSources.launch(level, recipe, anchor, SourceLaunch.synced()) }.isFailure)
                instanced = ClientSources.launch(level, recipe, anchor, launch)
                standard = ClientSources.start(level, recipe, anchor)
                val group = ClientSources.select(level, listOf(standard, instanced, standard))
                selection = group.world()
                check(group.local().once(kick).hits == 0L)
                val gpu = ClientSources.burstGpu(level, recipe.copy(lifetime = 15, emitUntilTick = -1,
                    visual = ParticleVisual().glowing(true).additive(true)), anchor)
                val mixed = ClientSources.select(level, listOf(standard, gpu)).local()
                check(mixed.support() == RegionSupport.GPU)
                check(runCatching { mixed.once(kick) }.isFailure)
                gpu.remove()
                check(mixed.support() == RegionSupport.ENDED)
                check(runCatching { mixed.once(kick) }.isFailure)
                startEmptyAttempts(level, recipe)
                // 远端即使使用本地来源 ID，也不能改写它。
                ClientParticleSources.region(ParticleRegionPayload.Once(listOf(standard.id, UUID.randomUUID()),
                    RegionSpace.LOCAL, null, kick))
            }
            21 -> {
                // 后续出生的来源都应保持初速度。缺失的锚点现在可用，两个远处来源回到范围内。
                for (i in 1 until emptyFirst.size) emptyFirst[i].anchor(RecipeAnchor(origin.add(0.0, i + 1.0, 0.0)))
            }
            22 -> {
                verify(1f, 1.0)
                val impulse = RegionVector.fixed(Vec3(2.0, 0.0, 0.0))
                val sphere = ParticleRegion.sphere(origin, 8.0)
                check(selection.where("i == 0").once(sphere, impulse).hits == 2L)
                val solid = RegionField(ParticleRegion.box(Vec3(-0.5,-1.0,-1.0), Vec3(0.5,1.0,1.0)),
                    RegionAction.KeepOutside())
                wall = selection.bind(solid) { samples++; RegionPose(origin.add(2.5,0.0,0.0)) }
            }
            23 -> {
                check(samples == 1 && wall.stats.hits == 2L && wall.stats.unresolved == 0L)
                verify(0f, 1.0)
                verify(1f, 2.0 - 0.015625 * kotlin.math.sqrt(2.0))
                wall.move(RegionPose(origin.add(2.25,0.0,0.0))).pause().resume()
                lift = selection.bind(RegionField(ParticleRegion.sphere(origin, 8.0),
                    RegionAction.Advect(RegionVector.fixed(Vec3(0.0, 0.25, 0.0))), durationTicks = 2))
            }
            24 -> {
                for (t in listOf(0f, 0.5f, 1f)) verify(t, 1.75 - 0.015625 * kotlin.math.sqrt(2.0), t * 0.25)
                check(samples == 1 && lift.stats.hits == 2L)
                wall.pause()
            }
            25 -> {
                check(!lift.active && wall.paused)
                verifyEmptyAttempts()
                standard.stop()
                check(wall.active)
                standard.remove()
                check(wall.active)
                instanced.remove()
                check(!wall.active)
                wall.close()
                lift.close()
                LogManager.getLogger("ParticleDrawing").info("[PD-REGION] PASS local targets, queue, empty/missing/suspended, sweep, endpoints and release")
            }
        }
    }

    @Suppress("DEPRECATION")
    private fun startEmptyAttempts(level: Level, template: ParticleRecipe) {
        emptyFirst.clear()
        val marker = template.copy(emitUntilTick = -1, birth = mapOf("scale" to "0.0849609375"))
        val near = RecipeAnchor(origin.add(0.0, 1.0, 0.0))
        emptyFirst.add(ClientSources.start(level, marker.copy(emitFromTick = 2), near))
        emptyFirst.add(ClientSources.start(level, marker, near.copy(entity = UUID.randomUUID())))
        for (keep in listOf(false, true)) {
            val far = RecipeAnchor(origin.add(400.0, 0.0, 0.0))
            emptyFirst.add(ClientSources.start(level, marker.copy(simulationRange = 64.0, preserveSimulation = keep), far))
        }
        val legacy = work.nekow.particledrawing.animation.recipe.RecipeSegmentImpulse(
            Vec3.ZERO, Vec3(4.0, 0.0, 0.0), 1.0, 0.0, 2.0, 0.0, 0.0)
        ClientSources.impulse(level, emptyFirst, legacy)
        check(ClientSources.select(level, emptyFirst).local().once(kick).hits == 0L)
    }

    private fun verifyEmptyAttempts() {
        val seen = hashSetOf<Int>()
        engine.forEachParticleSample(1f) { p ->
            if (p.scaleX == 0.0849609375f && abs(p.z - origin.z) < 1e-6) {
                check(abs(p.x - origin.x) < 1e-6) { "unexpected delayed impulse at ${p.x}" }
                check(seen.add(kotlin.math.round(p.y - origin.y).toInt()))
            }
        }
        check(seen == setOf(1, 2, 3, 4)) { "missing later births: $seen" }
        emptyFirst.forEach { it.remove() }
        emptyFirst.clear()
    }

    private fun verify(partial: Float, expected: Double, dy: Double = 0.0) {
        val seen = mutableSetOf<UUID>()
        engine.forEachParticleSample(partial) { p ->
            if (p.scaleX == 0.15625f && abs(p.z - origin.z) < 1e-6) {
                check(abs(p.x - origin.x - expected) < 3e-6 && abs(p.y - origin.y - dy) < 3e-6) {
                    "region t=$partial expected=$expected,$dy actual=${p.x - origin.x},${p.y - origin.y}"
                }
                check(seen.add(p.id))
            }
        }
        check(seen.size == 2 && (ids.isEmpty() || ids == seen)) { "region members $ids -> $seen" }
        ids = seen
    }
}
