package work.nekow.particledrawing.api.procedural

import work.nekow.particledrawing.math.Vec3
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertSame
import kotlin.test.assertTrue

class ProceduralPathsTest {
    @Test
    fun revealUsesDistanceAndReducedDensityKeepsEndpoints() {
        val path = ProceduralPath.curve(Path3 { u -> Vec3(10 * u * u, 0.0, 0.0) })
        val emitted = mutableListOf<Vec3>()
        assertEquals(PathSampling(21, false), path.sample(0.25, 100, 0.5) { _, point -> emitted += point })
        assertEquals(5.0, emitted.last().x, 1e-10)
        emitted.zipWithNext().forEach { (a, b) -> assertEquals(0.25, a.distanceTo(b), 1e-10) }

        emitted.clear()
        assertEquals(PathSampling(2, true), path.sample(0.25, 2, 0.5) { _, point -> emitted += point })
        assertEquals(0.0, emitted.first().x)
        assertEquals(5.0, emitted.last().x, 1e-10)
    }

    @Test
    fun ribbonKeepsSharpCornersAndRepetitionKeepsTheCrossSection() {
        val corner = Vec3(2.0, 0.0, 0.0)
        val path = ProceduralPath.polyline(listOf(Vec3.ZERO, corner, corner, Vec3(2.0, 3.0, 0.0)))
        val sections = mutableListOf<RibbonSection>()
        assertEquals(PathSampling(3, false), path.ribbon(
            4.0, 16, reveal = 0.9, width = { 0.2 + it }, color = { 0xff001234.toInt() },
        ) { start, end ->
            if (sections.isEmpty()) sections += start
            sections += end
        })
        assertEquals(corner, sections[1].center)
        assertEquals(0.4, sections[1].progress, 1e-10)
        assertEquals(0.9, sections.last().progress)
        assertEquals(2.5, sections.last().center.y, 1e-10)
        sections.forEach { assertEquals(0.2 + it.progress, it.left.distanceTo(it.right), 1e-10) }
        sections.zipWithNext().forEach { (a, b) ->
            assertTrue(a.left.subtract(a.right).dot(b.left.subtract(b.right)) > 0.0)
        }
    }

    @Test
    fun closedRibbonReusesSeamAndSamplesDoNotDuplicateOrigin() {
        val path = ProceduralPath.curve(Path3 { u ->
            val angle = u * 2.0 * PI
            if (u == 1.0) Vec3(1.0, 0.0, 0.0) else Vec3(cos(angle), sin(angle), 0.4 * sin(3 * angle))
        }, closed = true)
        val progress = mutableListOf<Double>()
        path.sample(0.2, 128) { u, _ -> progress += u }
        assertEquals(0.0, progress.first())
        assertTrue(progress.last() < 1.0)
        val pairs = mutableListOf<Pair<RibbonSection, RibbonSection>>()
        val result = path.ribbon(0.2, 128, width = { 0.4 }, twistRad = { it * 2.0 * PI }, color = { -1 }) { a, b ->
            pairs += a to b
        }
        assertEquals(pairs.size, result.count)
        assertSame(pairs.first().first, pairs.last().second)
        pairs.forEach { (a, b) -> assertTrue(a.left.subtract(a.right).dot(b.left.subtract(b.right)) > 0.0) }
    }

    @Test
    fun boundedInputsAndDegeneratePathsAreHandled() {
        val point = Vec3(2.0, 0.0, 0.0)
        val path = ProceduralPath.polyline(listOf(point, point), closed = true)
        assertEquals(point, path.at(0.5))
        assertEquals(PathSampling(1, false), path.sample(0.5, 8) { _, p -> assertEquals(point, p) })
        assertEquals(PathSampling(0, false), path.ribbon(0.5, 8, width = { 1.0 }, color = { 0 }) { _, _ -> error("Empty path") })
        assertFailsWith<IllegalArgumentException> { path.sample(Double.NaN, 1) { _, _ -> } }
        assertFailsWith<IllegalArgumentException> { path.sample(1.0, Int.MAX_VALUE) { _, _ -> } }
        assertFailsWith<IllegalArgumentException> { path.at(Double.NaN) }

        var evaluations = 0
        val limited = ProceduralPath.curve(Path3 { u ->
            evaluations++
            Vec3(u, u * u, 0.0)
        }, maxGap = 1e-9, limit = 8)
        assertTrue(limited.resolutionLimited)
        assertTrue(evaluations < 100)
        assertEquals(PathSampling(0, true), limited.ribbon(0.5, 1, width = { 1.0 }, color = { 0 }) { _, _ -> error("Over budget") })
    }

    @Test
    fun transformingTheBakedPathRecalculatesLengthBeforeApplyingWidths() {
        val path = ProceduralPath.polyline(listOf(Vec3.ZERO, Vec3(1.0, 0.0, 0.0), Vec3(1.0, 1.0, 0.0)))
            .transformed { it.multiply(3.0, 0.5, 2.0).add(10.0, 2.0, 0.0) }
        assertEquals(3.5, path.length)
        assertEquals(Vec3(11.75, 2.0, 0.0), path.at(0.5))
        path.ribbon(0.25, 100, width = { 0.32 }, color = { -1 }) { a, b ->
            assertEquals(0.32, a.left.distanceTo(a.right), 1e-10)
            assertEquals(0.32, b.left.distanceTo(b.right), 1e-10)
        }
    }
}
