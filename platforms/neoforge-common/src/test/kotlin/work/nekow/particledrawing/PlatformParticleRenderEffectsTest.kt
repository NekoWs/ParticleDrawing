package work.nekow.particledrawing

import net.minecraft.core.BlockPos
import net.minecraft.world.phys.Vec3
import net.minecraft.world.phys.shapes.Shapes
import org.joml.Vector3f
import work.nekow.particledrawing.api.ParticleRenderOptions
import work.nekow.particledrawing.api.ParticleVisual
import work.nekow.particledrawing.api.VelocityStretch
import work.nekow.particledrawing.api.ParticleTrailStyle
import work.nekow.particledrawing.animation.PlaybackClock
import work.nekow.particledrawing.animation.ParticleUvRegion
import work.nekow.particledrawing.render.TextureAlpha
import work.nekow.particledrawing.api.ParticleTriangle
import work.nekow.particledrawing.core.client.ClientParticleWorld
import work.nekow.particledrawing.core.client.ParticleInstanceGeometry
import work.nekow.particledrawing.core.client.ParticleRenderEffects
import work.nekow.particledrawing.core.client.AppearanceBlend
import work.nekow.particledrawing.core.client.ResolvedVisual
import work.nekow.particledrawing.api.ParticleMeshUv
import work.nekow.particledrawing.api.ParticleUvGrid
import work.nekow.particledrawing.core.client.ParticleModelRenderer
import work.nekow.particledrawing.core.client.TransparentInstanceRuns
import work.nekow.particledrawing.math.ResourceId
import java.nio.ByteBuffer
import kotlin.test.Test
import work.nekow.particledrawing.math.Vec3 as CoreVec3
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class PlatformParticleRenderEffectsTest {
    @Test
    fun cubeTransparencyUsesTheUnionOfItsFaceTiles() {
        val region = ParticleUvRegion()
        val alpha = TextureAlpha.read(16, 16, false) { x, y -> if (x == 11 && y == 11) 0 else 255 }
        val grid = ParticleUvGrid(2, 2, 2)
        assertFalse(ParticleModelRenderer.cellSamplesAlpha(alpha, region, grid.cell(2)))
        assertTrue(ParticleModelRenderer.cellSamplesAlpha(alpha, region, grid.cell(0)))
    }

    @Test
    fun cubeGridTilesEveryFaceInParentCoordinates() {
        val grid = ParticleUvGrid(4, 2, 5)
        val cell = grid.cell(18)
        assertEquals(cell, grid.cell(18 + 40))
        assertEquals(0, ParticleUvGrid(1, 1, 1).cell(0))
        val normalToTile = listOf(
            CoreVec3(1.0, 0.0, 0.0) to (1.0 / 5 to 0.0),
            CoreVec3(-1.0, 0.0, 0.0) to (3.0 / 5 to 0.0),
            CoreVec3(0.0, 1.0, 0.0) to (1.0 / 4 to 3.0 / 5),
            CoreVec3(0.0, -1.0, 0.0) to (1.0 / 4 to 1.0 / 5),
            CoreVec3(0.0, 0.0, 1.0) to (1.0 / 4 to 0.0),
            CoreVec3(0.0, 0.0, -1.0) to (2.0 / 4 to 0.0),
        )
        for ((normal, tile) in normalToTile) {
            assertEquals(ParticleMeshUv(tile.first, tile.second), ParticleModelRenderer.cellUv(cell, normal, ParticleMeshUv(0.0, 0.0)))
        }
        val seam = CoreVec3(0.0, 0.0, 1.0)
        assertEquals(
            ParticleModelRenderer.cellUv(cell, seam, ParticleMeshUv(1.0, 0.0)),
            ParticleModelRenderer.cellUv(grid.cell(18 + 10), seam, ParticleMeshUv(0.0, 0.0)),
        )
    }

    @Test
    fun `播放暂停超过拖尾长度后保留全部采样，再播放才继续推进`() {
        val clock = PlaybackClock()
        val effects = ParticleRenderEffects(ParticleRenderOptions(trailTicks = 4), Vec3.ZERO, clock)
        for (x in 1..3) effects.record(x.toDouble(), 0.0, 0.0)
        val trail = assertNotNull(effects.trail)
        val moving = trail.oldestFirst()
        effects.trailFrame(0.75f)
        clock.playing = false
        repeat(6) {
            effects.record(3.0, 0.0, 0.0)
            assertEquals(0.75f, effects.trailFrame(0.2f))
        }
        assertEquals(moving, trail.oldestFirst())
        clock.playing = true
        effects.record(4.0, 0.0, 0.0)
        assertEquals(moving + CoreVec3(4.0, 0.0, 0.0), trail.oldestFirst())
        assertEquals(0.25f, effects.trailFrame(0.25f))
    }

    @Test
    fun `动画粒子结束后冻结路径并随播放时钟淡出`() {
        val style = ParticleTrailStyle(4, 0.25f, 2f)
        val effects = ParticleRenderEffects(ParticleRenderOptions(trailTicks = 8, trailStyle = style), Vec3.ZERO)
        assertFalse(effects.detach())
        effects.record(1.0, 0.0, 0.0)
        var time = 0f
        assertTrue(effects.detach { time + it })
        assertEquals(style, effects.trailStyle)
        assertEquals(1f, effects.trailOpacity(0f))
        effects.record(8.0, 0.0, 0.0)
        assertEquals(2, assertNotNull(effects.trail).size)
        repeat(4) { assertTrue(effects.tickDetached()) }
        assertEquals(1f, effects.trailOpacity(0f))
        time = 2f
        assertEquals(0.375f, effects.trailOpacity(0.5f))
        time = 4f
        assertFalse(effects.tickDetached())
    }

    @Test
    fun `同刻重复同步仍按整刻位移定向拉长且瞬移重置`() {
        val options = ParticleRenderOptions(alignVelocity = true, stretch = 1.0, trailTicks = 4)
        val effects = ParticleRenderEffects(options, Vec3.ZERO)
        effects.syncPosition(0.0, 0.0, 0.0, 0.0, 2.0, 0.0, snap = false)
        effects.syncPosition(0.0, 2.0, 0.0, 0.0, 2.0, 0.0, snap = false)
        assertEquals(3f, effects.stretchFactor)
        effects.record(0.0, 2.0, 0.0)
        assertEquals(2, assertNotNull(effects.trail).size)
        val axis = assertNotNull(effects.orientation()).transform(Vector3f(1f, 0f, 0f))
        assertEquals(1f, axis.y, 1e-6f)
        effects.syncPosition(0.0, 2.0, 0.0, 20.0, 0.0, 0.0, snap = true)
        assertEquals(1f, effects.stretchFactor)
        assertNull(effects.orientation())
        assertEquals(1, assertNotNull(effects.trail).size)
    }

    @Test
    fun `竖纹理使用局部 Y 定向并拉长高边且保留面积`() {
        val visual = ResolvedVisual.of(ParticleVisual().velocityStretch(VelocityStretch.Axis.Y, 1.0), 1f)
        val effects = ParticleRenderEffects(visual.renderOptions, Vec3.ZERO)
        val blend = AppearanceBlend().apply { initialize(1f, 1f, 1f, 1f, 0.5f, 2f) }
        effects.syncPosition(0.0, 0.0, 0.0, 0.0, 0.0, 2.0, snap = false)
        assertEquals(3f, effects.stretchFactor)
        val axis = assertNotNull(effects.orientation()).transform(Vector3f(0f, 1f, 0f))
        assertEquals(0f, axis.x, 1e-6f)
        assertEquals(0f, axis.y, 1e-6f)
        assertEquals(1f, axis.z, 1e-6f)
        val width = blend.widthAt(1f, effects.widthStretchFactor)
        val height = blend.heightAt(1f, effects.widthStretchFactor)
        assertEquals(0.5f / 3f, width, 1e-6f)
        assertEquals(6f, height, 1e-6f)
        assertEquals(1f, width * height, 1e-6f)
        // Same-tick displacement returning to the origin drops stretch and preserves orientation.
        effects.syncPosition(0.0, 0.0, 2.0, 0.0, 0.0, 0.0, snap = false)
        assertEquals(1f, effects.widthStretchFactor)
        assertEquals(axis, assertNotNull(effects.orientation()).transform(Vector3f(0f, 1f, 0f)))
        effects.syncPosition(0.0, 0.0, 0.0, 9.0, 0.0, 0.0, snap = true)
        assertNull(effects.orientation())
        assertEquals(1f, effects.widthStretchFactor)
    }

    @Test
    fun `实际台阶只挡下半格且包括线段端点`() {
        val slab = Shapes.box(0.0, 0.0, 0.0, 1.0, 0.5, 1.0)
        fun sweep(from: CoreVec3, to: CoreVec3) = ClientParticleWorld.trace(from, to) {
            if (it == BlockPos.ZERO) slab else Shapes.empty()
        }
        assertNull(sweep(CoreVec3(-1.0, 0.75, 0.5), CoreVec3(2.0, 0.75, 0.5)))
        val start = CoreVec3(0.5, 1.0, 0.5)
        val surface = CoreVec3(0.5, 0.5, 0.5)
        val hitAtEnd = assertNotNull(sweep(start, surface))
        assertEquals(surface.y, hitAtEnd.position.y, 1e-9)
        assertEquals(CoreVec3(0.0, 1.0, 0.0), hitAtEnd.normal)
        val hitAtStart = assertNotNull(sweep(surface, CoreVec3(0.5, 0.2, 0.5)))
        assertFalse(hitAtStart.inside)
        assertEquals(surface.y, hitAtStart.position.y, 1e-9)
        assertNull(sweep(surface, start))
    }

    @Test
    fun `扫掠半宽能碰到中心线相邻的台阶方块`() {
        val slab = Shapes.box(0.0, 0.0, 0.0, 1.0, 0.5, 1.0)
        val start = CoreVec3(1.2, 1.0, 0.5)
        val end = CoreVec3(1.2, 0.0, 0.5)
        val (block, hit) = assertNotNull(ClientParticleWorld.traceExpanded(start, end, 0.25) {
            if (it == BlockPos.ZERO) slab else Shapes.empty()
        })
        assertEquals(BlockPos.ZERO, block)
        assertEquals(CoreVec3(1.0, 0.5, 0.5), hit.position)
        assertEquals(CoreVec3(1.2, 0.75, 0.5), hit.center)
    }

    @Test
    fun liquidSweepKeepsTheHitCellAtShorelineEdges() {
        val fluid = Shapes.box(0.0, 0.0, 0.0, 1.0, 0.875, 1.0)
        for (x in listOf(-4, -1, 0, 3)) {
            val block = BlockPos(x, 0, 0)
            val start = CoreVec3(x + 1.1, 2.0, 0.5)
            val end = CoreVec3(x + 1.1, 0.0, 0.5)
            val (cell, hit) = assertNotNull(ClientParticleWorld.traceExpanded(start, end, 0.2) {
                if (it == block) fluid else Shapes.empty()
            })
            val point = ClientParticleWorld.liquidContact(hit.position, hit.normal, cell)
            assertEquals(block, BlockPos.containing(point.x, point.y, point.z))
            assertEquals(x + 1.0, point.x, 1e-9)
            assertEquals(0.875, point.y)
        }
    }

    @Test
    fun `网格粒子保留三维表面并把资源坐标归一化到渲染半径`() {
        val shift = CoreVec3(8.0, 4.0, -20.0)
        val a = shift.add(3.0, 0.0, 0.0)
        val b = shift.add(0.0, 3.0, 0.0)
        val c = shift.add(0.0, 0.0, 3.0)
        val d = shift.add(-3.0, -3.0, -3.0)
        val model = ParticleModelRenderer.normalize(listOf(
            ParticleTriangle(a, b, c), ParticleTriangle(a, d, b), ParticleTriangle(b, d, c), ParticleTriangle(c, d, a),
        ))
        assertEquals(4, model.faces.size)
        val vertices = model.faces.flatMap { listOf(it.triangle.a, it.triangle.b, it.triangle.c) }
        assertEquals(1.0, vertices.maxOf { it.length() }, 1e-9)
        assertTrue(vertices.map { it.z }.distinct().size > 1)
    }

    @Test
    fun `立方体六面按图像左上角映射完整纹理`() {
        val cube = ParticleModelRenderer.model(ResourceId.parse("particledrawing:builtin/cube"))
        val count = ParticleInstanceGeometry.count(cube)
        val data = ByteBuffer.allocate(count * ParticleInstanceGeometry.STRIDE)
        ParticleInstanceGeometry.write(cube, data)
        assertEquals(36, count)
        val corners = setOf(0f to 0f, 0f to 1f, 1f to 0f, 1f to 1f)
        for ((normal, faces) in cube.faces.groupBy { it.normal }) {
            assertEquals(2, faces.size)
            val faceCorners = mutableSetOf<Pair<Float, Float>>()
            for (face in faces) {
                val (a, b, c) = face.triangle
                val (uvA, uvB, uvC) = face.uv
                for ((point, uv) in listOf(a to uvA, b to uvB, c to uvC)) {
                    val right = when {
                        normal.x > 0 -> point.z < 0
                        normal.x < 0 -> point.z > 0
                        normal.z < 0 -> point.x < 0
                        else -> point.x > 0
                    }
                    val bottom = when {
                        normal.y > 0 -> point.z > 0
                        normal.y < 0 -> point.z < 0
                        else -> point.y < 0
                    }
                    val expected = (if (right) 1f else 0f) to (if (bottom) 1f else 0f)
                    assertEquals(expected, uv.u.toFloat() to uv.v.toFloat())
                    data.position(data.position() + 6 * Float.SIZE_BYTES)
                    val actual = data.float to data.float
                    assertEquals(expected, actual)
                    faceCorners.add(actual)
                }
            }
            assertEquals(corners, faceCorners)
        }
        assertFalse(data.hasRemaining())
    }

    @Test
    fun `透明立方体的交错源页可压页，预算不足时保留原绘制`() {
        val runs = TransparentInstanceRuns(128)
        repeat(256) { index ->
            runs.add(newSource = true, newKey = index == 0, geometry = 12)
        }
        assertEquals(256, runs.source)
        assertEquals(2, runs.packed)
        assertTrue(runs.shouldPack(3072))
        assertFalse(runs.shouldPack(3071))
    }

    @Test
    fun `透明实例压页不跨材质和空间原点`() {
        val runs = TransparentInstanceRuns(128)
        repeat(10) { index ->
            runs.add(newSource = true, newKey = index % 2 == 0, geometry = if (index % 4 < 2) 12 else 0)
        }
        assertEquals(10, runs.source)
        assertEquals(5, runs.packed)
        assertFalse(runs.shouldPack(200_000))
    }
}
