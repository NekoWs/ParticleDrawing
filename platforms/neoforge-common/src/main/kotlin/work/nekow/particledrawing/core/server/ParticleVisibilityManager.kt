package work.nekow.particledrawing.core.server

import net.minecraft.server.level.ServerPlayer
import work.nekow.particledrawing.platform.playerViewDistance
import net.minecraft.world.phys.Vec3

/**
 * 粒子可见性判定：按玩家当前的渲染距离判断粒子是否可见，渲染距离下限按 2 个区块（32 格）计。
 */
object ParticleVisibilityManager {

    internal class View(
        private val x: Double, private val y: Double, private val z: Double, private val radiusSquared: Double,
    ) {
        fun contains(pos: Vec3): Boolean = contains(pos.x, pos.y, pos.z)

        fun contains(x: Double, y: Double, z: Double): Boolean {
            val dx = this.x - x
            val dy = this.y - y
            val dz = this.z - z
            return dx * dx + dy * dy + dz * dz <= radiusSquared
        }
    }

    internal fun snapshot(player: ServerPlayer): View {
        val radius = radius(player)
        return View(player.x, player.y, player.z, radius * radius)
    }

    private fun radius(player: ServerPlayer): Double = playerViewDistance(player).coerceAtLeast(2) * 16.0

    /**
     * 判断粒子与玩家的欧氏距离是否在玩家渲染距离内。
     * @param particlePos 粒子世界坐标
     * @return 在渲染距离内返回 true
     */
    @JvmStatic
    fun isWithinViewDistance(player: ServerPlayer, particlePos: Vec3): Boolean =
        isWithinViewDistance(player, particlePos.x, particlePos.y, particlePos.z)

    internal fun isWithinViewDistance(player: ServerPlayer, x: Double, y: Double, z: Double): Boolean {
        val radius = radius(player)
        val dx = player.x - x
        val dy = player.y - y
        val dz = player.z - z
        return dx * dx + dy * dy + dz * dz <= radius * radius
    }
}
