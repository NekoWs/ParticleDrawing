package work.nekow.particledrawing.animation.recipe

import work.nekow.particledrawing.animation.script.Reg
import work.nekow.particledrawing.api.RegionKick

/** 描述和几何供多个来源复用。世界速度只受正交基影响，不带锚点的平移量。 */
internal class RegionVelocity(val kick: RegionKick) {
    val geometry = RegionGeometry(kick.region, kick.pose)

    fun apply(
        particles: List<RecipeRuntime.Particle>, world: RecipeRuntime? = null, selected: LongArray? = null,
    ): Int {
        val probe = RegionProbe()
        var hits = 0
        for (i in particles.indices) {
            val p = particles[i]
            if (p.alive && applyAt(p.index, p.x, p.y, p.z, world?.frameOf(p), selected, probe) { p }) hits++
        }
        return hits
    }

    /** 只在确认命中后索取独立寄存器，保留未命中行列的状态共享。 */
    inline fun applyAt(
        index: Long, x: Double, y: Double, z: Double, frame: RecipeFrame?, selected: LongArray?,
        probe: RegionProbe, hit: () -> RecipeRuntime.Particle,
    ): Boolean {
        if (!geometry.sample(frame?.worldX(x, y, z) ?: x, frame?.worldY(x, y, z) ?: y,
                frame?.worldZ(x, y, z) ?: z, probe)) return false
        if (selected != null && selected.binarySearch(index) < 0) return false
        geometry.evaluate(kick.vector, probe, index, kick.weight.at(probe.distance, geometry.edge))
        val r = hit().regs
        val a = probe.dx; val b = probe.dy; val c = probe.dz
        r[Reg.VX] += frame?.localX(a, b, c) ?: a
        r[Reg.VY] += frame?.localY(a, b, c) ?: b
        r[Reg.VZ] += frame?.localZ(a, b, c) ?: c
        return true
    }
}
