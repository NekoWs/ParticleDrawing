package work.nekow.particledrawing.animation.recipe

import work.nekow.particledrawing.animation.script.Reg
import work.nekow.particledrawing.api.*
import work.nekow.particledrawing.math.Vec3
import work.nekow.particledrawing.util.VisualMath
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sqrt

internal class RegionUse(val step: RegionStep, val indices: LongArray? = null) {
    fun accepts(index: Long) = indices == null || indices.binarySearch(index) >= 0
}

internal fun ParticleRecipe.regionSupport(field: RegionField): RegionSupport {
    val rule = field.action as? RegionAction.KeepOutside ?: return RegionSupport.SUPPORTED
    return when {
        field.region is ParticleRegion.Cylinder || field.region is ParticleRegion.Capsule -> RegionSupport.SHAPE
        collision != RecipeCollision.NONE -> RegionSupport.COLLISION
        !phases?.frame.isNullOrEmpty() || strandSamples != 0 ||
            (seeds as? ProceduralSamples.Curve)?.sampling?.live == true -> RegionSupport.FRAME_POSITION
        rule.includeVisualExtent && (visual.hasAniso() || visual.alignVelocity || visual.model != null ||
            visual.texture != null || lifeCurve != null || visual.trailTicks != 0) -> RegionSupport.VISUAL_EXTENT
        else -> RegionSupport.SUPPORTED
    }
}

/** 只在有持续作用的来源上存在。更新、计数汇总及插值起点发布均在工作线程栅栏外。 */
internal class RegionBatch {
    // 最后一份只供主线程处理网格的共享行列。工作分片各自按发射序号追加修正。
    val lanes = Array(RecipeMotionWorkers.lanes + 1) { RegionLane(this) }
    var uses: List<RegionUse> = emptyList()
        private set
    var previousFrame: RecipeFrame? = null
        private set
    var accelerates = false
        private set
    var advects = false
        private set
    var constrains = false
        private set
    var extent = false
        private set
    var local: RegionBounds? = null
        private set
    var world: RegionBounds? = null
        private set

    fun configure(next: List<RegionUse>) {
        require(next.size in 1..MAX_BINDINGS)
        uses = next
        accelerates = false; advects = false; constrains = false; extent = false
        local = null; world = null
        for (use in next) {
            val step = use.step
            when (val action = step.field.action) {
                is RegionAction.Acceleration -> accelerates = true
                is RegionAction.Advect -> advects = true
                is RegionAction.KeepOutside -> {
                    constrains = true
                    if (action.includeVisualExtent) extent = true
                }
            }
            if (step.space == RegionSpace.LOCAL) local = local.union(step.bounds)
            else world = world.union(step.bounds)
        }
    }

    fun begin(previous: RecipeFrame?) {
        previousFrame = previous
        for (lane in lanes) lane.clear()
    }

    fun stats(i: Int, nanos: Long) = RegionStats(
        lanes.sumOf { it.candidates[i].toLong() },
        lanes.sumOf { it.hits[i].toLong() },
        lanes.sumOf { it.unresolved[i].toLong() }, nanos,
    )

    val hasCorrections get() = lanes.any { it.count != 0 }

    inline fun correctStart(index: Long, write: (Double, Double, Double) -> Unit) {
        for (lane in lanes) {
            if (lane.count == 0 || index < lane.indices[0] || index > lane.indices[lane.count - 1]) continue
            val found = lane.indices.binarySearch(index, toIndex = lane.count)
            if (found < 0) continue
            val offset = 3 * found
            val p = lane.positions
            write(p[offset], p[offset + 1], p[offset + 2])
            return
        }
    }

    inline fun forEachCorrection(write: (Long, Double, Double, Double) -> Unit) {
        for (lane in lanes) {
            for (i in 0 until lane.count) {
                val from = lane.positions
                write(lane.indices[i], from[i * 3], from[i * 3 + 1], from[i * 3 + 2])
            }
        }
    }

    fun inFrame(frame: RecipeFrame): RegionBounds {
        val bounds = world ?: return checkNotNull(local)
        return local.union(bounds.inFrame(frame))
    }

    private fun RegionBounds?.union(other: RegionBounds): RegionBounds {
        if (this == null) return other
        return RegionBounds(
            Vec3(min(min.x,other.min.x), min(min.y,other.min.y), min(min.z,other.min.z)),
            Vec3(max(max.x,other.max.x), max(max.y,other.max.y), max(max.z,other.max.z)),
        )
    }

    companion object { const val MAX_BINDINGS = 16 }
}

/** 沿用模拟分片。临时量和稀疏起点表不跨线程写入。 */
internal class RegionLane(private val batch: RegionBatch) {
    private val probe = RegionProbe()
    private val contact = RegionContact()
    val candidates = IntArray(RegionBatch.MAX_BINDINGS)
    val hits = IntArray(RegionBatch.MAX_BINDINGS)
    val unresolved = IntArray(RegionBatch.MAX_BINDINGS)
    var priorSize = 0.0
    var projectedBirths: java.util.BitSet? = null
        private set
    var count = 0
    var indices = LongArray(8)
    var positions = DoubleArray(24)
    val accelerates get() = batch.accelerates
    val constrains get() = batch.constrains

    fun clear() {
        projectedBirths?.clear()
        candidates.fill(0)
        hits.fill(0)
        unresolved.fill(0)
        count = 0
    }

    fun accelerate(p: RecipeRuntime.Particle, frame: RecipeFrame, x: Double, y: Double, z: Double) {
        accumulate(p, frame, x,y,z, false)
    }

    private fun accumulate(
        p: RecipeRuntime.Particle, frame: RecipeFrame, x: Double, y: Double, z: Double, advect: Boolean,
    ) {
        val r = p.regs
        var dx = 0.0; var dy = 0.0; var dz = 0.0
        for (i in batch.uses.indices) {
            val use = batch.uses[i]
            val step = use.step
            if (step.barrier != null || (step.field.action is RegionAction.Advect) != advect) continue
            val world = step.space == RegionSpace.WORLD
            val u = if (world) frame.worldX(x,y,z) else x
            if (u < step.bounds.min.x || u > step.bounds.max.x) continue
            val w = if (world) frame.worldZ(x,y,z) else z
            if (w < step.bounds.min.z || w > step.bounds.max.z) continue
            val v = if (world) frame.worldY(x,y,z) else y
            if (v < step.bounds.min.y || v > step.bounds.max.y || !use.accepts(p.index)) continue
            candidates[i]++
            if (!step.vectorAt(u,v,w,p.index,probe)) continue
            hits[i]++
            val a = if (world) frame.localX(probe.dx,probe.dy,probe.dz) else probe.dx
            val b = if (world) frame.localY(probe.dx,probe.dy,probe.dz) else probe.dy
            val c = if (world) frame.localZ(probe.dx,probe.dy,probe.dz) else probe.dz
            val transfer = if (advect) step.transfer else 1.0
            r[Reg.VX] += a * transfer; r[Reg.VY] += b * transfer; r[Reg.VZ] += c * transfer
            if (advect) { dx += a; dy += b; dz += c }
        }
        if (advect) {
            r[Reg.X] += dx; r[Reg.Y] += dy; r[Reg.Z] += dz
        }
    }

    fun finish(
        p: RecipeRuntime.Particle, runtime: RecipeRuntime,
        x: Double, y: Double, z: Double, birth: Boolean = false,
    ) {
        if (!batch.advects && !batch.constrains) return
        val frame = runtime.frameOf(p)
        val previous = if (runtime.recipe.follow && !birth) batch.previousFrame ?: frame else frame
        val pad = if (batch.extent) max(if (birth) 0.0 else priorSize, p.regs[Reg.SC]).toFloat() *
            VisualMath.EDITOR_TO_MC_SCALE * HALF_DIAGONAL else 0.0
        // 先合并整批区域的包围盒。落在外部的粒子不遍历历史样本和约束列表。
        val local = batch.local
        val world = batch.world
        if (local == null || !local.intersects(x, y, z, p.x, p.y, p.z, pad)) {
            if (world == null || !world.intersects(previous.worldX(x,y,z), previous.worldY(x,y,z), previous.worldZ(x,y,z),
                    frame.worldX(p.x,p.y,p.z), frame.worldY(p.x,p.y,p.z), frame.worldZ(p.x,p.y,p.z), pad)) return
        }
        if (batch.advects && !birth) accumulate(p, frame, p.x, p.y, p.z, true)
        if (batch.constrains) solve(p, frame, previous, x,y,z, pad, birth)
    }

    private fun solve(
        p: RecipeRuntime.Particle, frame: RecipeFrame, previous: RecipeFrame, x: Double, y: Double, z: Double,
        pad: Double, birth: Boolean,
    ) {
        val r = p.regs
        var ax = x; var ay = y; var az = z
        var shifted = false
        var seen = 0
        var changed = 0
        val c = contact
        for (pass in 0..MAX_PASSES) {
            var touched = false
            for (i in batch.uses.indices) {
                val use = batch.uses[i]
                val step = use.step
                val barrier = (if (birth) step.birthBarrier else step.barrier) ?: continue
                val world = step.space == RegionSpace.WORLD
                val sx = if (world) previous.worldX(ax,ay,az) else ax
                val sy = if (world) previous.worldY(ax,ay,az) else ay
                val sz = if (world) previous.worldZ(ax,ay,az) else az
                val ex = if (world) frame.worldX(p.x,p.y,p.z) else p.x
                val ey = if (world) frame.worldY(p.x,p.y,p.z) else p.y
                val ez = if (world) frame.worldZ(p.x,p.y,p.z) else p.z
                if (!step.bounds.intersects(sx,sy,sz,ex,ey,ez,pad) || !use.accepts(p.index)) continue
                val mask = 1 shl i
                if (seen and mask == 0) { seen = seen or mask; candidates[i]++ }
                val vx = r[Reg.VX]; val vy = r[Reg.VY]; val vz = r[Reg.VZ]
                val mx = if (world) frame.worldX(ax + vx, ay + vy, az + vz) - sx else vx
                val my = if (world) frame.worldY(ax + vx, ay + vy, az + vz) - sy else vy
                val mz = if (world) frame.worldZ(ax + vx, ay + vy, az + vz) - sz else vz
                c.reset(sx,sy,sz, ex,ey,ez, mx,my,mz)
                if (!barrier.solve(c,p.index,pad,checkOnly = pass == MAX_PASSES)) continue
                if (pass == MAX_PASSES) { unresolved[i]++; continue }
                touched = true
                if (changed and mask == 0) { changed = changed or mask; hits[i]++ }
                if (c.shifted) {
                    shifted = true
                    ax += if (world) previous.localX(c.ax-sx,c.ay-sy,c.az-sz) else c.ax-sx
                    ay += if (world) previous.localY(c.ax-sx,c.ay-sy,c.az-sz) else c.ay-sy
                    az += if (world) previous.localZ(c.ax-sx,c.ay-sy,c.az-sz) else c.az-sz
                }
                if (world) {
                    r[Reg.X] += frame.localX(c.bx-ex,c.by-ey,c.bz-ez)
                    r[Reg.Y] += frame.localY(c.bx-ex,c.by-ey,c.bz-ez)
                    r[Reg.Z] += frame.localZ(c.bx-ex,c.by-ey,c.bz-ez)
                    r[Reg.VX] += frame.localX(c.vx-mx,c.vy-my,c.vz-mz)
                    r[Reg.VY] += frame.localY(c.vx-mx,c.vy-my,c.vz-mz)
                    r[Reg.VZ] += frame.localZ(c.vx-mx,c.vy-my,c.vz-mz)
                } else {
                    r[Reg.X] = c.bx; r[Reg.Y] = c.by; r[Reg.Z] = c.bz
                    r[Reg.VX] = c.vx; r[Reg.VY] = c.vy; r[Reg.VZ] = c.vz
                }
                if (birth) { ax = p.x; ay = p.y; az = p.z }
            }
            if (!touched) break
        }
        if (birth && changed != 0 && p.index in 0L until ParticleRecipe.MAX_RATE.toLong()) {
            (projectedBirths ?: java.util.BitSet().also { projectedBirths = it }).set(p.index.toInt())
        }
        if (shifted && !birth) {
            if (count == indices.size) {
                indices = indices.copyOf(indices.size * 2)
                positions = positions.copyOf(positions.size * 2)
            }
            indices[count] = p.index
            positions[count * 3] = previous.worldX(ax,ay,az)
            positions[count * 3 + 1] = previous.worldY(ax,ay,az)
            positions[count * 3 + 2] = previous.worldZ(ax,ay,az)
            count++
        }
    }

    companion object {
        private val HALF_DIAGONAL = sqrt(2.0)
        private const val MAX_PASSES = 4
    }
}

/** 从世界 AABB 转为网格坐标轴上的保守界限。误差余量只影响初筛。 */
internal fun RegionBounds.inFrame(frame: RecipeFrame): RegionBounds {
    val center = frame.localPosition(min.add(max).scale(0.5))
    val half = max.subtract(min).scale(0.5)
    val size = Vec3(
        kotlin.math.abs(frame.localX(half.x, 0.0, 0.0)) + kotlin.math.abs(frame.localX(0.0, half.y, 0.0)) +
            kotlin.math.abs(frame.localX(0.0, 0.0, half.z)) + 1e-6,
        kotlin.math.abs(frame.localY(half.x, 0.0, 0.0)) + kotlin.math.abs(frame.localY(0.0, half.y, 0.0)) +
            kotlin.math.abs(frame.localY(0.0, 0.0, half.z)) + 1e-6,
        kotlin.math.abs(frame.localZ(half.x, 0.0, 0.0)) + kotlin.math.abs(frame.localZ(0.0, half.y, 0.0)) +
            kotlin.math.abs(frame.localZ(0.0, 0.0, half.z)) + 1e-6,
    )
    return RegionBounds(center.subtract(size), center.add(size))
}
