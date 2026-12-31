package work.nekow.particledrawing.animation.recipe

import work.nekow.particledrawing.animation.script.Reg
import work.nekow.particledrawing.api.RegionKick
import work.nekow.particledrawing.api.RegionVector

/** 描述和几何供多个来源复用。世界速度只受正交基影响，不带锚点的平移量。 */
internal class RegionVelocity(kick: RegionKick) {
    private val vector = kick.vector
    private val weight = kick.weight
    val geometry = RegionGeometry(kick.region, kick.pose)

    // 只需轴向和离轴分量时，将向量项提前解析，避免每次命中再读列表、求法线或转换坐标。
    private val axial = vector.terms.takeIf {
        geometry.unscaledSegment && weight.jitter == 0.0 && it.size == 2 &&
            it[0].kind == RegionVector.Kind.AXIS && it[1].kind == RegionVector.Kind.OFFSET &&
            it[1].jitter == 0.0
    }?.let { Axial(it[0], it[1].amount) }

    private class Axial(val axis: RegionVector.Term, val factor: Double)

    fun apply(
        particles: List<RecipeRuntime.Particle>, world: RecipeRuntime? = null, selected: LongArray? = null,
    ): Int {
        if (geometry.empty || selected?.isEmpty() == true) return 0
        val probe = RegionProbe()
        var hits = 0
        for (i in particles.indices) {
            val p = particles[i]
            if (p.alive && applyTo(p, world?.frameOf(p), selected, probe)) hits++
        }
        return hits
    }

    fun applyTo(p: RecipeRuntime.Particle, frame: RecipeFrame?, selected: LongArray?, probe: RegionProbe): Boolean =
        applyAt(p.index, p.x, p.y, p.z, frame, selected, probe) { p }

    // 标准批、已拆分成员和网格候选共用同一个求值热点，避免给每个大循环复制整段计算。
    fun evaluate(
        index: Long, x: Double, y: Double, z: Double, frame: RecipeFrame?, selected: LongArray?, probe: RegionProbe,
    ): Boolean {
        val pair = axial
        if (pair != null && frame == null && selected == null) {
            val center = geometry.center
            return geometry.segmentAt(x - center.x, y - center.y, z - center.z) { qx, qy, qz, distance ->
                val gain = weight.at(distance, geometry.edge)
                val along = pair.axis.vary(pair.axis.amount, index, probe.random) * gain
                val out = pair.factor * gain
                val dir = geometry.direction
                probe.dx = dir.x * along + qx * out
                probe.dy = dir.y * along + qy * out
                probe.dz = dir.z * along + qz * out
            }
        }
        if (!geometry.sample(frame?.worldX(x, y, z) ?: x, frame?.worldY(x, y, z) ?: y,
                frame?.worldZ(x, y, z) ?: z, probe)) return false
        if (selected != null && selected.binarySearch(index) < 0) return false
        geometry.evaluate(vector, probe, index, geometry.weight(weight, probe, index))
        return true
    }

    /** 只在确认命中后索取独立寄存器，保留未命中行列的状态共享。 */
    inline fun applyAt(
        index: Long, x: Double, y: Double, z: Double, frame: RecipeFrame?, selected: LongArray?,
        probe: RegionProbe, hit: () -> RecipeRuntime.Particle,
    ): Boolean {
        if (!evaluate(index, x, y, z, frame, selected, probe)) return false
        val r = hit().regs
        val a = probe.dx; val b = probe.dy; val c = probe.dz
        r[Reg.VX] += frame?.localX(a, b, c) ?: a
        r[Reg.VY] += frame?.localY(a, b, c) ?: b
        r[Reg.VZ] += frame?.localZ(a, b, c) ?: c
        return true
    }
}
