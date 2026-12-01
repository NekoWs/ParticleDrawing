package work.nekow.particledrawing.lighting

import net.minecraft.core.BlockPos
import net.minecraft.world.phys.Vec3

internal object FabricTerrainLighting {
    @JvmStatic
    fun shade(quad: FabricTerrainQuad, pos: BlockPos, offset: Vec3) {
        for (i in 0..3) {
            val lit = DynamicLightManager.shadeTerrainVertex(
                quad.color(i), quad.lightmap(i),
                pos.x + offset.x + quad.x(i),
                pos.y + offset.y + quad.y(i),
                pos.z + offset.z + quad.z(i),
            )
            quad.color(i, (lit ushr 32).toInt())
            quad.lightmap(i, lit.toInt())
        }
    }
}
