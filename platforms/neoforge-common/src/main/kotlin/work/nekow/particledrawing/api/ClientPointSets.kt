package work.nekow.particledrawing.api

import net.minecraft.world.level.Level
import work.nekow.particledrawing.pointset.PointSet
import work.nekow.particledrawing.util.ParticleUtils

/** 当前客户端关卡的命名点集，切换世界后释放。 */
object ClientPointSets {
    private val registry = PointSetRegistry()

    private fun dimension(level: Level): java.util.UUID {
        LocalParticleWorld.requireCurrent(level)
        return ParticleUtils.dimensionUUID(level)
    }

    @JvmStatic fun names(level: Level) = registry.names(dimension(level))
    @JvmStatic fun find(level: Level, name: String) = registry.find(dimension(level), name)
    @JvmStatic fun get(level: Level, name: String) = registry.get(dimension(level), name)
    @JvmStatic fun checkCapacity(level: Level, name: String) = registry.checkCapacity(dimension(level), name)
    @JvmStatic fun define(level: Level, name: String, points: PointSet, source: String) =
        registry.define(dimension(level), name, points, source)

    @JvmStatic fun remove(level: Level, names: List<String>) = registry.remove(dimension(level), names)
    internal fun clear() = registry.clear()
}
