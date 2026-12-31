package work.nekow.particledrawing.clienttest

import net.minecraft.client.Minecraft
import net.minecraft.world.level.Level
import org.apache.logging.log4j.LogManager
import work.nekow.particledrawing.api.ClientSourceHandle
import work.nekow.particledrawing.api.ClientSources
import work.nekow.particledrawing.api.ParticleRecipe
import work.nekow.particledrawing.api.ParticleSampling
import work.nekow.particledrawing.api.ParticleVisual
import work.nekow.particledrawing.api.RecipeAnchor
import work.nekow.particledrawing.core.client.ClientParticleEngine
import work.nekow.particledrawing.core.client.ParticleInstanceDraws
import work.nekow.particledrawing.core.client.ShaderCompat
import work.nekow.particledrawing.util.VisualMath
import work.nekow.particledrawing.math.Vec3
import java.util.UUID
import kotlin.math.abs

/** 跨越多个小页，观察客户端实际采用的实例路径和移交后的同一批粒子。 */
internal object LocalInstanceSmoke {
    const val SIZE = 20_003
    private lateinit var source: ClientSourceHandle
    private lateinit var origin: Vec3
    private lateinit var ids: List<UUID>
    private val engine get() = checkNotNull(ClientParticleEngine.instance())

    private fun queuedParticles(): Int {
        val counts = Minecraft.getInstance().particleEngine.countParticles()
        // 1.20 和 1.21 只报告总数，26.x 另列出每一组（如 "PD 20003 T 20003"）。
        return counts.toIntOrNull() ?: counts.substringAfter("PD ", "").substringBefore(' ').toInt()
    }

    fun tick(level: Level, age: Int, anchor: RecipeAnchor) {
        when (age) {
            26 -> {
                origin = anchor.position.add(Vec3(-4.0, 7.0, 13.0))
                val recipe = ParticleRecipe(
                    ParticleSampling.countSequence(SIZE), rate = SIZE, maxAlive = SIZE, lifetime = -1, emitUntilTick = 1,
                    variables = mapOf("rise" to 0.0), birth = mapOf("pos.x" to "8 * u", "scale" to "0.1875"),
                    motion = mapOf("pos.y" to "rise"), visual = ParticleVisual().glowing(true),
                )
                source = ClientSources.startInstanced(level, recipe, RecipeAnchor(origin))
            }
            31 -> {
                val direct = engine.recipeInstances?.batches?.any { it.owner == source.id } == true
                check(direct == !ShaderCompat.legacyPipelines())
                val found = mutableMapOf<UUID, Double>()
                engine.forEachParticleSample(1f) { p ->
                    if (p.scaleX == 0.1875f && abs(p.z - origin.z) < 1e-6 && abs(p.y - origin.y) < 1e-6) {
                        check(found.put(p.id, p.x) == null)
                    }
                }
                check(found.size == SIZE) { "Missing instances: ${found.size}/$SIZE" }
                ids = found.keys.sortedBy(found::getValue)
                source.variable("rise", 2.0)
                LogManager.getLogger("ParticleDrawing").info("[PD-INSTANCE] count={} direct={}", found.size, direct)
            }
            34 -> {
                for (id in ids) check(abs(checkNotNull(engine.positionOf(id)).y - origin.y - 2.0) < 1e-6)
                source.changeWhere("i < 0", mapOf("color.b" to "0.5"))
                source.removeWhere("i < 0")
                source.anchor(RecipeAnchor(origin))
                source.changeWhere("i == 1", mapOf("pos.y" to "4"))
                check(abs(checkNotNull(engine.positionOf(ids[1])).y - origin.y - 4.0) < 1e-6)
                source.motionWhere("i == 1", mapOf("pos.y" to "5"))
            }
            37 -> {
                check(abs(checkNotNull(engine.positionOf(ids[1])).y - origin.y - 5.0) < 1e-6)
                check(abs(checkNotNull(engine.positionOf(ids[2])).y - origin.y - 2.0) < 1e-6)
                check((engine.recipeInstances?.batches?.any { it.owner == source.id } == true) == !ShaderCompat.legacyPipelines())
                source.motionWhere("i == 1", null)
            }
            40 -> {
                check(abs(checkNotNull(engine.positionOf(ids[1])).y - origin.y - 2.0) < 1e-6)
                source.changeWhere("i == 0", mapOf("color.b" to "0.75", "scale" to "0.125"))
                source.changeWhere("i == 0", mapOf("color.b" to "0.25", "scale" to "0.375"))
                val direct = engine.recipeInstances?.batches?.any { it.owner == source.id } == true
                check(direct == !ShaderCompat.legacyPipelines())
                source.removeWhere("i == 1")
                if (direct) {
                    val batch = checkNotNull(engine.recipeInstances).batches.single { it.owner == source.id }
                    check(batch.directCount == SIZE - 1 && batch.size == SIZE - 1)
                    check(batch.indexOf(ids[2]) == 1 && batch.ids[1] == ids[2])
                    check(checkNotNull(engine.snapshot(ids.first())).b == 0.25f)
                    // 在改色的同一刻移交，仍须从最初的颜色和尺寸插值到最后一次修改的结果。
                    val bridge = checkNotNull(engine.bridgeForKeyframes(ids.first()))
                    val sample = ParticleInstanceDraws.Sample()
                    bridge.instanceSample(1f, sample)
                    check(sample.color0.z == 1f && sample.color1.z == 0.25f)
                    check(sample.width0 == 0.1875f * VisualMath.EDITOR_TO_MC_SCALE)
                    check(sample.width1 == 0.375f * VisualMath.EDITOR_TO_MC_SCALE)
                    check(batch.directCount == SIZE - 2 && batch.indexOf(ids.first()) == -1)
                    // 真正的全局变化仍要保留刚才接管的桥接。
                    source.anchor(RecipeAnchor(origin.add(Vec3(0.0, 0.0, 0.125))))
                    check(engine.recipeInstances?.batches?.none { it.owner == source.id } != false)
                    check(engine.bridgeForKeyframes(ids.first()) === bridge)
                }
                check(!engine.containsParticle(ids[1]))
                check(checkNotNull(engine.snapshot(ids.first())).b == 0.25f)
            }
            43 -> {
                check(ids.count(engine::containsParticle) == SIZE - 1)
                // 逐颗接管后，模拟数量和原版实际持有的数量都要超过每层 16,384 的旧上限。
                val queued = queuedParticles()
                check(queued >= SIZE - 1) { "Particle queue truncated: $queued < ${SIZE - 1}" }
                LogManager.getLogger("ParticleDrawing").info("[PD-INSTANCE] queued={} required={}", queued, SIZE - 1)
                // setLevel 与资源重载共用原版的清队列逻辑。连续清两次也只能恢复同一份。
                val mc = Minecraft.getInstance()
                repeat(2) { mc.particleEngine.setLevel(mc.level) }
            }
            47 -> {
                val after = queuedParticles()
                check(after >= SIZE - 1 && after < 2 * (SIZE - 1)) { "Particle queue not restored once: $after" }
                check(ids.count(engine::containsParticle) == SIZE - 1)
                check(checkNotNull(engine.snapshot(ids.first())).b == 0.25f)
                LogManager.getLogger("ParticleDrawing").info("[PD-INSTANCE] restored={} required={}", after, SIZE - 1)
                val remaining = engine.availableCapacity()
                source.remove()
                check(!source.isActive())
                check(engine.availableCapacity() - remaining == SIZE - 1 && ids.none(engine::containsParticle))
                ids = emptyList()
            }
        }
    }
}
