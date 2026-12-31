package work.nekow.particledrawing.animation.recipe

import work.nekow.particledrawing.animation.script.Reg
import work.nekow.particledrawing.api.RegionKick

/** 描述和几何供多个来源复用。世界速度只受正交基影响，不带锚点的平移量。 */
internal class RegionVelocity(val kick: RegionKick) {
    private val geometry = RegionGeometry(kick.region, kick.pose)

    fun apply(
        particles: List<RecipeRuntime.Particle>, world: RecipeRuntime? = null, selected: LongArray? = null,
    ): Int {
        val probe = RegionProbe()
        var hits = 0
        for (i in particles.indices) {
            val p = particles[i]
            if (!p.alive) continue
            val frame = world?.frameOf(p)
            val x = frame?.worldX(p.x, p.y, p.z) ?: p.x
            val y = frame?.worldY(p.x, p.y, p.z) ?: p.y
            val z = frame?.worldZ(p.x, p.y, p.z) ?: p.z
            if (!geometry.sample(x, y, z, probe)) continue
            if (selected != null && selected.binarySearch(p.index) < 0) continue
            geometry.evaluate(kick.vector, probe, p.index, kick.weight.at(probe.distance, geometry.edge))
            val r = p.regs
            val a = probe.dx; val b = probe.dy; val c = probe.dz
            r[Reg.VX] += frame?.localX(a, b, c) ?: a
            r[Reg.VY] += frame?.localY(a, b, c) ?: b
            r[Reg.VZ] += frame?.localZ(a, b, c) ?: c
            hits++
        }
        return hits
    }
}
