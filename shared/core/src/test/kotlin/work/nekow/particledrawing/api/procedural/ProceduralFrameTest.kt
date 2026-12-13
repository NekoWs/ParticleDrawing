package work.nekow.particledrawing.api.procedural

import work.nekow.particledrawing.math.Vec3
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue
import kotlin.test.assertFailsWith

class ProceduralFrameTest {
    private val camera = ProceduralCamera(Vec3(0.0, 0.0, 30.0), Vec3(1.0, 0.0, 0.0), Vec3(0.0, 1.0, 0.0))
    private val gold = 0xffffcd74.toInt()
    private val night = 0xff030313.toInt()
    private val white = -1

    @Test
    fun dustHasFiveThousandDeterministicDirectPointsPerView() {
        val plan = ProceduralFramePlan(96.25, 921L, camera, 0, Vec3.ZERO, 32)
        plan.frame.layer("dust", ProceduralStyle()) { canvas ->
            repeat(5_000) { i ->
                val u = (i * .61803399 + plan.age * .017) % 1.0
                val a = i * 2.399963 + plan.age * .006
                val r = 13.0 + 4.0 * u
                canvas.point(r * cos(a), 12.6 + r * sin(a), .2, .19 * sin(PI * u), gold)
            }
        }
        plan.close()
        val first = ProceduralLayerBuilder(plan, plan.layers.single(), ProceduralLimits.DEFAULT, 1.0).build(1)
        val second = ProceduralLayerBuilder(plan, plan.layers.single(), ProceduralLimits.DEFAULT, 1.0).build(2)
        assertEquals(5_000, first.stats.directPoints)
        assertEquals(30_000, first.stats.vertices)
        assertEquals(first.stats.vertices, second.stats.vertices)
        assertEquals(snapshot(assertNotNull(first.layer)), snapshot(assertNotNull(second.layer)))
    }

    @Test
    fun nestedTransformAndSurfaceReuseVerticesAndKeepWorldSizes() {
        val origin = Vec3(24_000_000.0, 5.0, -30_000_000.0)
        val eye = camera.copy(position = origin.add(0.0, 0.0, 20.0))
        val plan = ProceduralFramePlan(0.0, 0L, eye, 0, origin, 4)
        var samples = 0
        plan.frame.local(Vec3(1.25, 0.0, 0.0), PI / 2, 0.0, Vec3(2.0, 3.0, 1.0)) { frame ->
            frame.layer("surface", ProceduralStyle()) { canvas ->
                canvas.quad(Vec3.ZERO, Vec3(1.0, 0.0, 0.0), Vec3(1.0, 0.0, 1.0), Vec3(0.0, 0.0, 1.0), night, gold, white, night)
                canvas.quad(Vec3.ZERO, Vec3.ZERO, Vec3(1.0, 0.0, 0.0), Vec3(0.0, 0.0, 1.0), white)
                canvas.line(Vec3.ZERO, Vec3(0.0, 1.0, 0.0), 0.2, white, 0.4, gold)
                canvas.surface(4, 3, { u, v -> samples++; Vec3(u, 0.0, v) }, { _, _ -> gold })
            }
        }
        plan.frame.layer("point", ProceduralStyle()) { it.point(0.0, 0.0, 0.0, 0.5, white) }
        plan.close()
        val face = ProceduralLayerBuilder(plan, plan.layers[0], ProceduralLimits.DEFAULT, 1.0).build(1)
        val dust = ProceduralLayerBuilder(plan, plan.layers[1], ProceduralLimits.DEFAULT, 1.0).build(1)
        assertEquals(20, samples)
        assertEquals(30, face.stats.triangles)
        assertEquals(29 * 3, face.stats.vertices)
        val shape = assertNotNull(face.layer)
        assertEquals(1.25f, shape.x(0))
        assertEquals(-22f, shape.z(1))
        assertEquals(gold, shape.color(1))
        val point = assertNotNull(dust.layer)
        assertEquals(-.25f, point.x(0))
        assertEquals(.25f, point.x(1))
    }

    @Test
    fun nearestGridSampleIsIndependentOfTriangleOrder() {
        val style = ProceduralStyle(ProceduralGrid(0.5, 1.16, keepThinLines = false))
        fun grid(reverse: Boolean): ProceduralLayerResult = layer(style) { canvas ->
            for (i in if (reverse) listOf(2, 0) else listOf(0, 2)) {
                val z = i.toDouble()
                canvas.quad(Vec3(-1.0, -1.0, z), Vec3(1.0, -1.0, z),
                    Vec3(1.0, 1.0, z), Vec3(-1.0, 1.0, z), if (i == 2) night else gold)
            }
            canvas.point(0.0, 0.0, -1.0, .2, white)
        }
        val a = grid(false)
        val b = grid(true)
        val points = assertNotNull(a.layer)
        assertEquals(25, a.stats.gridPoints)
        assertEquals(1, a.stats.directPoints)
        assertEquals(26 * 6, points.vertexCount)
        assertTrue((6 until points.vertexCount).all { points.color(it) == night })
        assertEquals(snapshot(points), snapshot(assertNotNull(b.layer)))
    }

    @Test
    fun singleSidedLineFacesCamera() {
        val result = layer(ProceduralStyle(doubleSided = false)) {
            it.line(Vec3(-1.0, 0.0, 0.0), Vec3(1.0, 0.0, 0.0), .2, white)
        }
        val line = assertNotNull(result.layer)
        val ab = Vec3((line.x(1) - line.x(0)).toDouble(), (line.y(1) - line.y(0)).toDouble(), 0.0)
        val ac = Vec3((line.x(2) - line.x(0)).toDouble(), (line.y(2) - line.y(0)).toDouble(), 0.0)
        assertTrue(ab.cross(ac).z > 0)
    }

    @Test
    fun verticalGridCoarsensAndPathologicalInputIsBounded() {
        val top = camera.copy(position = Vec3(0.0, 30.0, 0.0), up = Vec3(0.0, 0.0, -1.0))
        val budget = ProceduralLimits(points = 16, gridCandidates = 80, triangles = 4)
        val style = ProceduralStyle(ProceduralGrid(.0001, 1.16))
        val result = layer(style, budget, top) {
            it.surface(Int.MAX_VALUE, Int.MAX_VALUE, { _, _ -> error("must not sample") }, { _, _ -> white })
            it.point(Double.NaN, 0.0, 0.0, 1.0, white)
            it.quad(Vec3(-15.0, 0.0, -15.0), Vec3(15.0, 0.0, -15.0),
                Vec3(15.0, 0.0, 15.0), Vec3(-15.0, 0.0, 15.0), white)
        }
        assertTrue(result.stats.gridCandidates <= budget.gridCandidates)
        assertTrue(result.stats.gridPoints in 1..budget.points)
        assertTrue(result.stats.limits.containsAll(listOf(ProceduralLimit.TRIANGLES, ProceduralLimit.INVALID_GEOMETRY, ProceduralLimit.GRID_CANDIDATES)))
        assertFailsWith<IllegalArgumentException> { ProceduralGrid(Double.NaN, 1.0) }
    }

    @Test
    fun callbackFailureDiscardsPartialOutputAndPriorityKeepsBody() {
        val plan = ProceduralFramePlan(0.0, 0L, camera, 0, Vec3.ZERO, 1)
        val style = ProceduralStyle()
        plan.frame.layer("dust", style, ProceduralPriority.DETAIL) { error("decoration should be dropped") }
        plan.frame.layer("body", style, ProceduralPriority.BODY) {
            it.point(0.0, 0.0, 0.0, 1.0, white)
            error("broken body")
        }
        plan.close()
        assertTrue(plan.layerLimitHit)
        assertEquals("body", plan.layers.single().id)
        val failed = ProceduralLayerBuilder(plan, plan.layers.single(), ProceduralLimits.DEFAULT, 1.0).build(1)
        assertEquals(null, failed.layer)
        assertEquals("broken body", failed.error?.message)
        assertEquals(0, failed.stats.vertices)
        assertFailsWith<IllegalStateException> { plan.frame.layer("late", style) {} }
    }

    @Test
    fun clockSeparatesViewSamplingFromCuesAndKeepsSeekHistory() {
        val beats = listOf(0, 106, 124, 148)
        val fired = mutableListOf<Int>()
        val clock = ProceduralClock(0, 0)
        val fire = { a: Double, b: Double -> fired.addAll(beats.filter { it > a && it <= b }); Unit }
        clock.advance(105, fire)
        assertEquals(105.5, clock.frame(105, .5f))
        clock.advance(124, fire)
        assertEquals(124.5, clock.frame(124, .5f))
        assertEquals(124.75, clock.frame(124, .75f))
        clock.pause()
        clock.advance(125, fire)
        assertEquals(124.0, clock.frame(125, .19f))
        clock.seek(100.0)
        clock.resume()
        clock.advance(174, fire)
        assertEquals(listOf(0, 106, 124, 148), fired)
        assertEquals(149.0, clock.age())
        val late = ProceduralClock(100, 224)
        fired.clear()
        late.advance(249, fire)
        assertEquals(listOf(148), fired)
    }

    private fun layer(
        style: ProceduralStyle, budget: ProceduralLimits = ProceduralLimits.DEFAULT,
        eye: ProceduralCamera = camera, draw: ProceduralCanvasDraw,
    ): ProceduralLayerResult {
        val plan = ProceduralFramePlan(0.0, 0L, eye, 0, Vec3.ZERO, 1)
        plan.frame.layer("fixture", style, draw)
        plan.close()
        return ProceduralLayerBuilder(plan, plan.layers.single(), budget, 1.0).build(1)
    }

    private fun snapshot(layer: ProceduralLayer) =
        (0 until layer.vertexCount).map { listOf(layer.x(it).toRawBits(), layer.y(it).toRawBits(), layer.z(it).toRawBits(), layer.color(it)) }
}
