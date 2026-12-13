package work.nekow.particledrawing.api.procedural

import work.nekow.particledrawing.math.Vec3
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

class ProceduralBudgetTest {
    private val camera = ProceduralCamera(Vec3(0.0, 0.0, 6.0), Vec3(1.0, 0.0, 0.0), Vec3(0.0, 1.0, 0.0))
    private val grid = ProceduralStyle(ProceduralGrid(.5, 1.16, keepThinLines = false))

    @Test
    fun laterLayersReuseWorkingMemoryButKeepVertexCapacityCharged() {
        val frameBudget = ProceduralFrameBudget(ProceduralLimits(temporaryBytes = 40_000))
        var retained = 0
        repeat(4) {
            val result = render(frameBudget.remaining(), grid) { canvas ->
                repeat(50) { square(canvas) }
            }
            assertEquals(25, result.stats.gridPoints)
            assertTrue(result.stats.limits.isEmpty(), result.stats.toString())
            assertTrue(result.memory.scratchPeakBytes >= 20_800)
            assertTrue(result.memory.retainedVertexBytes >= result.stats.uploadBytes)
            retained += result.memory.retainedVertexBytes
            frameBudget.add(result.stats, result.memory)
            assertEquals(40_000 - retained, frameBudget.remaining().temporaryBytes)
            assertEquals(retained, frameBudget.snapshot(1).retainedVertexBytes)
        }
    }

    @Test
    fun refundDropsOnlySubmittedOutputAfterFailure() {
        val limit = ProceduralLimits(temporaryBytes = 80_000)
        val budget = ProceduralFrameBudget(limit)
        val result = render(limit, grid) { square(it) }
        budget.add(result.stats, result.memory)
        budget.discardOutput(result.stats, result.memory)
        assertEquals(limit.temporaryBytes, budget.remaining().temporaryBytes)
        assertEquals(limit.points, budget.remaining().points)
        assertEquals(limit.triangles - 2, budget.remaining().triangles)
        assertEquals(limit.gridCandidates - result.stats.gridCandidates, budget.remaining().gridCandidates)
    }

    @Test
    fun layerGridCeilingKeepsDirectPointsAndCanvasReportsLayerAllowance() {
        val local = ProceduralLayerLimits(6, ProceduralLimits(points = 13, vertices = 84))
        val capped = render(ProceduralLimits.DEFAULT, grid, local) { canvas ->
            val before = assertNotNull(canvas.remainingBudget())
            assertEquals(13, before.points)
            assertEquals(84, before.vertices)
            canvas.point(0.0, 0.0, 0.0, .25, -1)
            val after = assertNotNull(canvas.remainingBudget())
            assertEquals(12, after.points)
            assertEquals(78, after.vertices)
            square(canvas)
        }
        assertTrue(capped.stats.gridPoints in 1..6)
        assertEquals(1, capped.stats.directPoints)
        assertTrue(ProceduralLimit.GRID_POINTS in capped.stats.limits)
        val disabled = render(ProceduralLimits.DEFAULT, grid, ProceduralLayerLimits(0)) {
            square(it)
            it.surface(100, 100, { _, _ -> error("Disabled surfaces must not evaluate") }, { _, _ -> -1 })
            it.point(0.0, 0.0, 0.0, .25, -1)
        }
        assertEquals(0, disabled.stats.gridPoints)
        assertEquals(1, disabled.stats.directPoints)
        assertEquals(0, disabled.memory.scratchPeakBytes)
        assertEquals(setOf(ProceduralLimit.GRID_POINTS), disabled.stats.limits)
    }

    @Test
    fun disabledLayerCannotEvictAnEnabledLayer() {
        for (disabledFirst in listOf(true, false)) {
            val plan = ProceduralFramePlan(0.0, 0, camera, 0, Vec3.ZERO, 1)
            val enabled = { plan.frame.layer("detail", grid, ProceduralPriority.DETAIL) {} }
            val disabled = {
                plan.frame.layer("body", grid, ProceduralPriority.BODY, ProceduralLayerLimits(limits = ProceduralLimits(layers = 0))) {}
            }
            if (disabledFirst) {
                disabled()
                enabled()
            } else {
                enabled()
                disabled()
            }
            assertEquals("detail", plan.layers.single().id)
        }
    }

    @Test
    fun vertexGrowthCountsOverlappingBackingArrays() {
        val result = render(ProceduralLimits(temporaryBytes = 4_000), ProceduralStyle()) { canvas ->
            repeat(50) { canvas.point(0.0, 0.0, 0.0, .25, -1) }
        }
        assertEquals(24, result.stats.directPoints)
        assertEquals(3_840, result.stats.temporaryBytes)
        assertEquals(2_304, result.memory.retainedVertexBytes)
        assertTrue(ProceduralLimit.TEMPORARY_BYTES in result.stats.limits)
    }

    private fun render(
        limits: ProceduralLimits, style: ProceduralStyle, local: ProceduralLayerLimits = ProceduralLayerLimits.DEFAULT,
        draw: ProceduralCanvasDraw,
    ): ProceduralLayerResult {
        val plan = ProceduralFramePlan(0.0, 0, camera, 0, Vec3.ZERO, 1)
        plan.frame.layer("layer", style, local, draw)
        plan.close()
        return ProceduralLayerBuilder(plan, plan.layers.single(), limits, 1.0).build(1)
    }

    private fun square(canvas: ProceduralCanvas) = canvas.quad(
        Vec3(-1.0, -1.0, 0.0), Vec3(1.0, -1.0, 0.0), Vec3(1.0, 1.0, 0.0), Vec3(-1.0, 1.0, 0.0), -1,
    )
}
